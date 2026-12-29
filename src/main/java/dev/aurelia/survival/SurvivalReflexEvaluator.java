package dev.aurelia.survival;

/**
 * Pure-Java priority decision model for 20 TPS survival reflexes.
 * Priority ordering:
 * <ol>
 *   <li>Lava escape (plus Fire Resistance potion if carried and inactive)</li>
 *   <li>Suffocation escape</li>
 *   <li>Drowning escape (air supply &lt;= 30% max)</li>
 *   <li>Extinguish fire (when on fire without Fire Resistance)</li>
 *   <li>Powder snow escape (when trapped in freezing powder snow)</li>
 *   <li>Emergency Totem of Undying equip (when HP ratio &lt;= retreat threshold)</li>
 *   <li>Emergency Healing/Regeneration potion (when HP ratio &lt;= retreat threshold or critical)</li>
 *   <li>Emergency retreat (from imminent creeper or hostile threat at low HP)</li>
 *   <li>Auto-eat food (when hungry or recovering HP)</li>
 * </ol>
 * Free of Minecraft class references so priority ordering can be unit-tested offline.
 */
public final class SurvivalReflexEvaluator {

    public static final double DROWNING_AIR_RATIO = 0.30;
    public static final int SUFFOCATION_CONFIRM_TICKS = 4;
    public static final int SUFFOCATION_STUCK_TICKS = 8;
    public static final double SUFFOCATION_PROGRESS_DISTANCE = 0.35;
    private static final float NATURAL_REGEN_HEALTH_THRESHOLD = 0.90f;
    private static final int NATURAL_REGEN_FOOD_THRESHOLD = 18;
    private static final float CRITICAL_POTION_HEALTH_RATIO = 0.50f;

    private SurvivalReflexEvaluator() {
    }

    /**
     * Triggers suffocation escape ONLY on actual in-wall suffocation damage or sustained interior
     * eye-center overlap inside a genuinely suffocating full-obstruction block shape — never on
     * brief {@code Entity.isInWall()} wall, cable, glass-pane, or stair-corner grazing.
     */
    public static boolean shouldTriggerSuffocation(
            boolean takingSuffocationDamage,
            boolean eyeCenterInsideSuffocatingShape,
            int consecutiveEyeOverlapTicks
    ) {
        if (takingSuffocationDamage) {
            return true;
        }
        return eyeCenterInsideSuffocatingShape && consecutiveEyeOverlapTicks >= SUFFOCATION_CONFIRM_TICKS;
    }

    /**
     * Determines when suffocation escape should fall back to breaking the colliding block.
     */
    public static boolean shouldBreakSuffocatingBlock(boolean hasOpenSpot, int stuckEscapeTicks) {
        return !hasOpenSpot || stuckEscapeTicks >= SUFFOCATION_STUCK_TICKS;
    }

    /**
     * Returns {@code true} when horizontal displacement from the suffocation anchor position is
     * still below {@link #SUFFOCATION_PROGRESS_DISTANCE}. Ignoring Y ensures jumping in place
     * does not reset stuck detection.
     */
    public static boolean isHorizontallyStuck(double anchorX, double anchorZ, double currentX, double currentZ) {
        double dx = currentX - anchorX;
        double dz = currentZ - anchorZ;
        return (dx * dx + dz * dz) < (SUFFOCATION_PROGRESS_DISTANCE * SUFFOCATION_PROGRESS_DISTANCE);
    }

    /**
     * Evaluates the current survival state snapshot and returns the highest-priority reflex decision
     * along with simultaneous emergency side-actions (totem swap, fire-res/heal potion).
     */
    public static ReflexDecision evaluate(SurvivalSnapshot s) {
        if (s == null || !s.enabled()) {
            return ReflexDecision.none();
        }

        float maxHp = Math.max(1.0f, s.maxHealth());
        float hpRatio = Math.max(0.0f, s.health() / maxHp);
        float retreatRatio = clamp(s.retreatHealthRatio(), 0.05f, 0.95f);
        boolean lowHp = hpRatio <= retreatRatio;
        boolean criticalHpForPotion = lowHp || (hpRatio < CRITICAL_POTION_HEALTH_RATIO && s.hasHostileThreat());

        boolean wantTotem = lowHp && s.hasTotemInInventory() && !s.hasTotemInOffhand();
        boolean wantFireRes = (s.inLava() || s.onFire()) && !s.hasFireResistanceEffect() && s.hasFireResistancePotion();
        boolean wantHealPotion = criticalHpForPotion && s.hasHealingPotion();
        boolean wantRegenPotion = criticalHpForPotion && !wantHealPotion && !s.hasRegenerationEffect() && s.hasRegenerationPotion();
        boolean lowAir = s.submergedInWater()
                && s.maxAirSupply() > 0
                && s.airSupply() <= (int) Math.ceil(s.maxAirSupply() * DROWNING_AIR_RATIO);
        boolean shouldRetreat = s.imminentCreeper() || (lowHp && s.hasHostileThreat());

        // 1. Lava escape (highest priority)
        if (s.inLava()) {
            return new ReflexDecision(
                    ReflexType.ESCAPE_LAVA,
                    true,
                    true,
                    wantFireRes,
                    wantTotem,
                    wantHealPotion,
                    wantRegenPotion,
                    shouldRetreat,
                    "escaping",
                    "in_lava"
            );
        }

        // 2. Suffocation escape
        if (s.suffocating()) {
            return new ReflexDecision(
                    ReflexType.ESCAPE_SUFFOCATION,
                    true,
                    true,
                    false,
                    wantTotem,
                    wantHealPotion,
                    wantRegenPotion,
                    shouldRetreat,
                    "escaping",
                    "suffocating"
            );
        }

        // 3. Drowning escape
        if (lowAir) {
            return new ReflexDecision(
                    ReflexType.ESCAPE_DROWNING,
                    true,
                    true,
                    false,
                    wantTotem,
                    wantHealPotion,
                    wantRegenPotion,
                    shouldRetreat,
                    "escaping",
                    "low_air"
            );
        }

        // 4. Fire extinguish / fire-resistance
        if (s.onFire() && !s.hasFireResistanceEffect()) {
            return new ReflexDecision(
                    ReflexType.EXTINGUISH_FIRE,
                    true,
                    true,
                    wantFireRes,
                    wantTotem,
                    wantHealPotion,
                    wantRegenPotion,
                    shouldRetreat,
                    "escaping",
                    "on_fire"
            );
        }

        // 5. Powder snow escape (freezing hazard)
        if (s.inPowderSnow()) {
            return new ReflexDecision(
                    ReflexType.ESCAPE_POWDER_SNOW,
                    true,
                    true,
                    false,
                    wantTotem,
                    wantHealPotion,
                    wantRegenPotion,
                    shouldRetreat,
                    "escaping",
                    "in_powder_snow"
            );
        }

        // 6. Emergency Totem equip
        if (wantTotem) {
            return new ReflexDecision(
                    ReflexType.EQUIP_TOTEM,
                    shouldRetreat,
                    true,
                    false,
                    true,
                    wantHealPotion,
                    wantRegenPotion,
                    shouldRetreat,
                    shouldRetreat ? "retreating" : "surviving",
                    "low_hp_equip_totem"
            );
        }

        // 7. Emergency Healing / Regeneration potion
        if (wantHealPotion || wantRegenPotion) {
            return new ReflexDecision(
                    ReflexType.DRINK_HEAL_POTION,
                    shouldRetreat,
                    true,
                    false,
                    false,
                    wantHealPotion,
                    wantRegenPotion,
                    shouldRetreat,
                    shouldRetreat ? "retreating" : "healing",
                    wantHealPotion ? "low_hp_heal_potion" : "low_hp_regen_potion"
            );
        }

        // 8. Emergency retreat from lethal threat or imminent creeper explosion
        if (shouldRetreat) {
            return new ReflexDecision(
                    ReflexType.RETREAT,
                    true,
                    true,
                    false,
                    false,
                    false,
                    false,
                    true,
                    "retreating",
                    s.imminentCreeper() ? "imminent_creeper" : "low_hp_retreat"
            );
        }

        // 9. Auto-eat when continuing an eat cycle, below hunger threshold, or recovering HP
        boolean hungry = s.foodLevel() <= s.eatHungerThreshold();
        boolean needsRegenFood = hpRatio < NATURAL_REGEN_HEALTH_THRESHOLD && s.foodLevel() < NATURAL_REGEN_FOOD_THRESHOLD;
        if (s.hasEdibleFood() && (s.currentlyEating() || hungry || needsRegenFood)) {
            boolean preempt = !s.combatActive() || hpRatio < 0.70f;
            return new ReflexDecision(
                    ReflexType.EAT_FOOD,
                    preempt,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    "eating",
                    s.currentlyEating() ? "continue_eating" : (hungry ? "low_hunger" : "recover_health")
            );
        }

        return ReflexDecision.none();
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    public enum ReflexType {
        NONE,
        ESCAPE_LAVA,
        ESCAPE_SUFFOCATION,
        ESCAPE_DROWNING,
        EXTINGUISH_FIRE,
        ESCAPE_POWDER_SNOW,
        EQUIP_TOTEM,
        DRINK_HEAL_POTION,
        RETREAT,
        EAT_FOOD
    }

    public record SurvivalSnapshot(
            boolean enabled,
            boolean inLava,
            boolean onFire,
            boolean suffocating,
            boolean inPowderSnow,
            boolean submergedInWater,
            int airSupply,
            int maxAirSupply,
            float health,
            float maxHealth,
            int foodLevel,
            int eatHungerThreshold,
            float retreatHealthRatio,
            boolean hasFireResistanceEffect,
            boolean hasRegenerationEffect,
            boolean hasFireResistancePotion,
            boolean hasHealingPotion,
            boolean hasRegenerationPotion,
            boolean hasTotemInInventory,
            boolean hasTotemInOffhand,
            boolean hasEdibleFood,
            boolean hasHostileThreat,
            boolean imminentCreeper,
            boolean combatActive,
            boolean currentlyEating
    ) {
        /**
         * Backwards-compatible overload defaulting {@code inPowderSnow} to {@code false}.
         */
        public SurvivalSnapshot(
                boolean enabled,
                boolean inLava,
                boolean onFire,
                boolean suffocating,
                boolean submergedInWater,
                int airSupply,
                int maxAirSupply,
                float health,
                float maxHealth,
                int foodLevel,
                int eatHungerThreshold,
                float retreatHealthRatio,
                boolean hasFireResistanceEffect,
                boolean hasRegenerationEffect,
                boolean hasFireResistancePotion,
                boolean hasHealingPotion,
                boolean hasRegenerationPotion,
                boolean hasTotemInInventory,
                boolean hasTotemInOffhand,
                boolean hasEdibleFood,
                boolean hasHostileThreat,
                boolean imminentCreeper,
                boolean combatActive,
                boolean currentlyEating
        ) {
            this(
                    enabled,
                    inLava,
                    onFire,
                    suffocating,
                    false,
                    submergedInWater,
                    airSupply,
                    maxAirSupply,
                    health,
                    maxHealth,
                    foodLevel,
                    eatHungerThreshold,
                    retreatHealthRatio,
                    hasFireResistanceEffect,
                    hasRegenerationEffect,
                    hasFireResistancePotion,
                    hasHealingPotion,
                    hasRegenerationPotion,
                    hasTotemInInventory,
                    hasTotemInOffhand,
                    hasEdibleFood,
                    hasHostileThreat,
                    imminentCreeper,
                    combatActive,
                    currentlyEating
            );
        }

        /**
         * Backwards-compatible overload inferring submersion from reduced air supply.
         */
        public SurvivalSnapshot(
                boolean enabled,
                boolean inLava,
                boolean onFire,
                boolean suffocating,
                int airSupply,
                int maxAirSupply,
                float health,
                float maxHealth,
                int foodLevel,
                int eatHungerThreshold,
                float retreatHealthRatio,
                boolean hasFireResistanceEffect,
                boolean hasRegenerationEffect,
                boolean hasFireResistancePotion,
                boolean hasHealingPotion,
                boolean hasRegenerationPotion,
                boolean hasTotemInInventory,
                boolean hasTotemInOffhand,
                boolean hasEdibleFood,
                boolean hasHostileThreat,
                boolean imminentCreeper,
                boolean combatActive,
                boolean currentlyEating
        ) {
            this(
                    enabled,
                    inLava,
                    onFire,
                    suffocating,
                    false,
                    maxAirSupply > 0 && airSupply < maxAirSupply,
                    airSupply,
                    maxAirSupply,
                    health,
                    maxHealth,
                    foodLevel,
                    eatHungerThreshold,
                    retreatHealthRatio,
                    hasFireResistanceEffect,
                    hasRegenerationEffect,
                    hasFireResistancePotion,
                    hasHealingPotion,
                    hasRegenerationPotion,
                    hasTotemInInventory,
                    hasTotemInOffhand,
                    hasEdibleFood,
                    hasHostileThreat,
                    imminentCreeper,
                    combatActive,
                    currentlyEating
            );
        }
    }

    public record ReflexDecision(
            ReflexType type,
            boolean preemptsActions,
            boolean critical,
            boolean drinkFireResistance,
            boolean equipTotem,
            boolean drinkHealPotion,
            boolean drinkRegenPotion,
            boolean retreating,
            String hudStatus,
            String reason
    ) {
        public static ReflexDecision none() {
            return new ReflexDecision(
                    ReflexType.NONE,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    "",
                    "none"
            );
        }

        public boolean active() {
            return type != ReflexType.NONE;
        }
    }
}
