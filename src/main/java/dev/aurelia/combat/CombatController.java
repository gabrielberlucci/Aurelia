package dev.aurelia.combat;

import dev.aurelia.action.ActionRunner;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.CompanionCoopHandler;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.SpellProvider;
import dev.aurelia.provider.SpellRegistry;
import dev.aurelia.survival.SurvivalReflexController;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TridentItem;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/**
 * 20 TPS real-attribute combat engine: evaluates nearby hostiles and attackers, selects optimal
 * weapons/armor/shields via {@link GearEvaluator}, performs cooldown-timed melee attacks, shield
 * blocking, bow/crossbow shooting, tactical strafing/creeper dodging, and real-time {@link SpellRegistry}
 * spell casting.
 */
public final class CombatController {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-combat");
    private static final double MELEE_REACH = CombatTactics.MELEE_REACH;
    private static final double CREEPER_ABORT_DISTANCE = 5.5;
    private static final double CREEPER_IMMINENT_DISTANCE = 7.0;
    private static final int RECENT_ATTACKER_TTL_TICKS = 200; // 10 seconds
    private static final int SPELL_CHECK_INTERVAL_TICKS = 10;
    private static final int SPELL_CAST_COOLDOWN_TICKS = 15;

    private final BridgeState bridgeState;
    private final SpellRegistry spellRegistry;
    private final BooleanSupplier survivalEnabledSupplier;
    private final BooleanSupplier autoCombatSupplier;
    private final DoubleSupplier combatRadiusSupplier;
    private final DoubleSupplier retreatHealthRatioSupplier;

    private final Map<Integer, Long> recentAttackers = new HashMap<>();
    private final Set<Integer> engagedEntityIds = new HashSet<>();

    private long tickCounter = 0L;
    private boolean combatActive = false;
    private long combatStartTick = 0L;
    private int currentTargetId = -1;
    @Nullable
    private String currentTargetName = null;
    private boolean bowCharging = false;
    private boolean shieldRaising = false;
    private int unreachableMeleeTicks = 0;
    private int targetLostLosTicks = 0;
    private int reengageCooldownTicks = 0;
    private int spellCooldownTicks = 0;
    private int strafeDir = 1;
    private int strafeSwitchTicks = 30;
    private int gearRefreshCooldown = 0;

    public CombatController(
            BridgeState bridgeState,
            SpellRegistry spellRegistry,
            BooleanSupplier survivalEnabledSupplier,
            BooleanSupplier autoCombatSupplier,
            DoubleSupplier combatRadiusSupplier,
            DoubleSupplier retreatHealthRatioSupplier
    ) {
        this.bridgeState = Objects.requireNonNull(bridgeState, "bridgeState");
        this.spellRegistry = Objects.requireNonNull(spellRegistry, "spellRegistry");
        this.survivalEnabledSupplier = Objects.requireNonNull(survivalEnabledSupplier, "survivalEnabledSupplier");
        this.autoCombatSupplier = Objects.requireNonNull(autoCombatSupplier, "autoCombatSupplier");
        this.combatRadiusSupplier = Objects.requireNonNull(combatRadiusSupplier, "combatRadiusSupplier");
        this.retreatHealthRatioSupplier = Objects.requireNonNull(retreatHealthRatioSupplier, "retreatHealthRatioSupplier");
    }

    public boolean isCombatActive() {
        return combatActive;
    }

    public int currentTargetId() {
        return combatActive ? currentTargetId : -1;
    }

    @Nullable
    public String currentTargetName() {
        return combatActive ? currentTargetName : null;
    }

    /**
     * Records a direct attacker so self-defense engages even when {@code survival.autoCombat} is false.
     */
    public void recordAttacker(@Nullable Entity attacker) {
        if (attacker instanceof LivingEntity living && living.isAlive()) {
            recentAttackers.put(living.getId(), tickCounter + RECENT_ATTACKER_TTL_TICKS);
        }
    }

    public void reset(@Nullable SyntheticPlayer companion) {
        stopCombatItemUse(companion);
        combatActive = false;
        currentTargetId = -1;
        currentTargetName = null;
        recentAttackers.clear();
        engagedEntityIds.clear();
        unreachableMeleeTicks = 0;
        targetLostLosTicks = 0;
        reengageCooldownTicks = 0;
        spellCooldownTicks = 0;
        gearRefreshCooldown = 0;
    }

    /**
     * Scans nearby threats without executing attacks so {@link SurvivalReflexController} knows
     * whether to trigger low-HP retreat or imminent-creeper evasion on the same tick.
     */
    public ThreatScan scanThreats(SyntheticPlayer companion) {
        if (companion == null || !companion.isAlive() || companion.isRemoved() || !survivalEnabledSupplier.getAsBoolean()) {
            return ThreatScan.none();
        }
        recentAttackers.entrySet().removeIf(e -> e.getValue() <= tickCounter);

        double radius = Math.max(4.0, combatRadiusSupplier.getAsDouble());
        double scanRadius = combatActive ? radius + CombatTactics.DISENGAGE_RADIUS_MARGIN : radius;
        boolean autoCombat = autoCombatSupplier.getAsBoolean();
        ServerLevel level = companion.serverLevel();
        AABB box = companion.getBoundingBox().inflate(scanRadius);

        List<LivingEntity> threats = new ArrayList<>();
        boolean hasRetreatThreat = false;
        boolean imminentCreeper = false;
        LivingEntity bestTarget = null;
        double bestPriority = -Double.MAX_VALUE;
        LivingEntity nearestRetreatThreat = null;
        double nearestRetreatDistSq = Double.MAX_VALUE;
        LivingEntity nearestThreat = null;
        double nearestDistSq = Double.MAX_VALUE;

        for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (entity == companion || !entity.isAlive() || entity.isSpectator() || entity instanceof SyntheticPlayer) {
                continue;
            }
            if (entity instanceof ServerPlayer) {
                continue;
            }
            boolean isCurrentTarget = combatActive && entity.getId() == currentTargetId;
            double maxAllowedRadius = isCurrentTarget ? scanRadius : radius;
            double distSq = companion.distanceToSqr(entity);
            if (distSq > maxAllowedRadius * maxAllowedRadius) {
                continue;
            }

            boolean recentAttacker = recentAttackers.containsKey(entity.getId());
            boolean targetingCompanion = entity instanceof Mob mob && mob.getTarget() == companion;
            boolean targetingRealPlayer = entity instanceof Mob mob
                    && mob.getTarget() instanceof ServerPlayer sp
                    && !(sp instanceof SyntheticPlayer);
            boolean isHostile = entity instanceof Enemy;
            boolean activelyHostile = entity instanceof Mob mob
                    && (mob.isAggressive() || mob.getTarget() != null);

            if (!isCurrentTarget && !recentAttacker && !targetingCompanion && (!autoCombat || (!isHostile && !targetingRealPlayer))) {
                continue;
            }

            boolean hasLineOfSight = companion.hasLineOfSight(entity);
            boolean physicallyClear = hasLineOfSight && hasUnobstructedPhysicalLine(companion, entity);
            double dist = Math.sqrt(distSq);
            boolean keepCurrent = CombatTactics.shouldKeepCurrentTarget(
                    combatActive,
                    isCurrentTarget,
                    dist,
                    radius,
                    hasLineOfSight && physicallyClear,
                    targetLostLosTicks
            );
            boolean freshThreat = dist <= radius && CombatTactics.shouldConsiderThreat(
                    recentAttacker,
                    targetingCompanion,
                    targetingRealPlayer,
                    isHostile && (activelyHostile || dist <= 6.0),
                    autoCombat,
                    hasLineOfSight,
                    physicallyClear,
                    reengageCooldownTicks > 0
            );
            if (!keepCurrent && !freshThreat) {
                continue;
            }

            threats.add(entity);
            if (distSq < nearestDistSq) {
                nearestDistSq = distSq;
                nearestThreat = entity;
            }

            boolean swellingCreeper = physicallyClear
                    && entity instanceof Creeper creeper
                    && (creeper.getSwellDir() > 0 || creeper.getSwelling(0.0f) > 0.1f)
                    && distSq <= CREEPER_IMMINENT_DISTANCE * CREEPER_IMMINENT_DISTANCE;
            if (swellingCreeper) {
                imminentCreeper = true;
            }

            if (CombatTactics.shouldContributeToSurvivalRetreat(
                    recentAttacker,
                    targetingCompanion,
                    targetingRealPlayer,
                    isHostile,
                    activelyHostile,
                    swellingCreeper,
                    physicallyClear
            )) {
                hasRetreatThreat = true;
                if (distSq < nearestRetreatDistSq) {
                    nearestRetreatDistSq = distSq;
                    nearestRetreatThreat = entity;
                }
            }

            double priority = -Math.sqrt(distSq);
            if (recentAttacker || targetingCompanion) {
                priority += 30.0;
            }
            if (targetingRealPlayer) {
                priority += 15.0;
            }
            if (swellingCreeper) {
                priority += 50.0;
            }
            if (priority > bestPriority) {
                bestPriority = priority;
                bestTarget = entity;
            }
        }

        LivingEntity retreatSource = nearestRetreatThreat != null ? nearestRetreatThreat : nearestThreat;
        return new ThreatScan(
                hasRetreatThreat || !threats.isEmpty(),
                hasRetreatThreat,
                threats.size(),
                imminentCreeper,
                bestTarget,
                retreatSource != null ? retreatSource.position() : null
        );
    }

    /**
     * Verifies unobstructed collider-level sight between companion and entity so mobs sealed behind
     * glass, Mekanism Structural Glass, walls, fences, or closed doors are excluded from threats
     * and survival retreat.
     */
    private static boolean hasUnobstructedPhysicalLine(SyntheticPlayer companion, LivingEntity entity) {
        ServerLevel level = companion.serverLevel();
        Vec3 from = companion.getEyePosition();
        Vec3 toEye = entity.getEyePosition();
        if (level.clip(new ClipContext(from, toEye, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, companion))
                .getType() == HitResult.Type.MISS) {
            return true;
        }
        Vec3 toCenter = entity.getBoundingBox().getCenter();
        return level.clip(new ClipContext(from, toCenter, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, companion))
                .getType() == HitResult.Type.MISS;
    }

    /**
     * Executes one 20 TPS combat tick after {@link SurvivalReflexController}.
     */
    public CombatTickResult tick(
            SyntheticPlayer companion,
            ActionRunner actionRunner,
            LocomotionController locomotion,
            CompanionCoopHandler coopHandler,
            SurvivalReflexController.ReflexTickResult reflex,
            ThreatScan scan
    ) {
        tickCounter++;
        if (spellCooldownTicks > 0) {
            spellCooldownTicks--;
        }
        if (gearRefreshCooldown > 0) {
            gearRefreshCooldown--;
        }
        if (reengageCooldownTicks > 0) {
            reengageCooldownTicks--;
        }

        if (companion == null || !companion.isAlive() || companion.isRemoved() || !survivalEnabledSupplier.getAsBoolean()) {
            if (combatActive) {
                endCombat(companion, actionRunner, coopHandler, "disabled");
            }
            return CombatTickResult.inactive();
        }

        if (!scan.hasThreat() || scan.primaryTarget() == null) {
            if (combatActive) {
                endCombat(companion, actionRunner, coopHandler, "threats_cleared");
            }
            return CombatTickResult.inactive();
        }

        // Survival hazard escapes always override combat engagement
        if (reflex.active() && (reflex.type().name().startsWith("ESCAPE_")
                || reflex.type().name().equals("EXTINGUISH_FIRE"))) {
            stopCombatItemUse(companion);
            return new CombatTickResult(true, currentTargetId, scan.hostileCount());
        }

        LivingEntity target = scan.primaryTarget();
        boolean justEngaged = !combatActive;
        if (target.getId() != currentTargetId) {
            unreachableMeleeTicks = 0;
            targetLostLosTicks = 0;
        }
        boolean hasLineOfSight = companion.hasLineOfSight(target);
        targetLostLosTicks = hasLineOfSight ? 0 : targetLostLosTicks + 1;
        combatActive = true;
        currentTargetId = target.getId();
        currentTargetName = target.getName().getString();
        engagedEntityIds.add(target.getId());

        if (justEngaged) {
            combatStartTick = tickCounter;
            actionRunner.suspendForCombat(companion);
            locomotion.stop(companion);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("target_id", target.getId());
            payload.put("target_type", BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString());
            payload.put("target_name", currentTargetName);
            payload.put("hostile_count", scan.hostileCount());
            payload.put("dimension", companion.serverLevel().dimension().location().toString());
            payload.put("position", Map.of(
                    "x", round2(companion.getX()),
                    "y", round2(companion.getY()),
                    "z", round2(companion.getZ())
            ));
            bridgeState.eventQueue().publish("combat_engaged", payload);
        }

        if (!reflex.active()) {
            coopHandler.setStatus(companion.getUUID(), "fighting", 0);
        }

        double dist = companion.distanceTo(target);
        boolean busyWithReflexUse = reflex.active() && (reflex.type().name().equals("EAT_FOOD")
                || reflex.type().name().equals("DRINK_HEAL_POTION"));

        // Auto-equip optimal armor, shield, and weapon using real attributes
        if (gearRefreshCooldown == 0 && !busyWithReflexUse) {
            gearRefreshCooldown = 20;
            autoEquipOptimalArmor(companion);
            boolean lowHp = (companion.getHealth() / Math.max(1.0f, companion.getMaxHealth()))
                    <= retreatHealthRatioSupplier.getAsDouble();
            if (!lowHp || !companion.getOffhandItem().is(Items.TOTEM_OF_UNDYING)) {
                autoEquipBestShieldIfHelpful(companion);
            }
        }

        // Real-time SpellProvider combat hook (runs even while retreating for defensive/heal spells)
        if (spellCooldownTicks == 0 && !spellRegistry.isEmpty() && (tickCounter % SPELL_CHECK_INTERVAL_TICKS == 0)) {
            tryCastCombatSpell(companion, target, dist, scan.hostileCount());
        }

        // If retreating (low HP or imminent creeper), keep backing away; raise shield if possible
        if (reflex.retreating()) {
            stopBowCharge(companion);
            if (!busyWithReflexUse && companion.getOffhandItem().getItem() instanceof ShieldItem && dist <= 8.0) {
                raiseShield(companion);
            }
            return new CombatTickResult(true, currentTargetId, scan.hostileCount());
        }

        if (busyWithReflexUse) {
            return new CombatTickResult(true, currentTargetId, scan.hostileCount());
        }

        // Creeper dodge safety: back away from swelling creeper instead of hugging it
        if (target instanceof Creeper creeper
                && (creeper.getSwellDir() > 0 || creeper.getSwelling(0.0f) > 0.1f)
                && dist <= CREEPER_ABORT_DISTANCE) {
            stopBowCharge(companion);
            backAwayFrom(companion, creeper.position());
            if (companion.getOffhandItem().getItem() instanceof ShieldItem) {
                raiseShield(companion);
            }
            return new CombatTickResult(true, currentTargetId, scan.hostileCount());
        }

        double horizDist = Math.hypot(target.getX() - companion.getX(), target.getZ() - companion.getZ());
        double deltaY = target.getY() - companion.getY();
        boolean projectileImmune = target instanceof WitherBoss wither && wither.isPowered();
        boolean useRanged = CombatTactics.shouldUseRanged(
                dist,
                deltaY,
                hasLineOfSight,
                hasUsableRangedWeapon(companion),
                projectileImmune,
                bowCharging,
                unreachableMeleeTicks
        );

        if (useRanged) {
            tickRangedCombat(companion, target, dist, horizDist, deltaY);
        } else {
            if (dist <= MELEE_REACH) {
                unreachableMeleeTicks = 0;
            } else if (hasLineOfSight) {
                unreachableMeleeTicks++;
            }
            stopBowCharge(companion);
            tickMeleeCombat(companion, target, dist, horizDist, deltaY, hasLineOfSight);
        }

        return new CombatTickResult(true, currentTargetId, scan.hostileCount());
    }

    private void tryCastCombatSpell(SyntheticPlayer companion, LivingEntity target, double dist, int hostileCount) {
        SpellProvider.CombatSpellContext ctx = new SpellProvider.CombatSpellContext(
                companion.getHealth() / Math.max(1.0f, companion.getMaxHealth()),
                target.getHealth() / Math.max(1.0f, target.getMaxHealth()),
                dist,
                target.getType().is(EntityTypeTags.UNDEAD),
                hostileCount,
                BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString()
        );
        Optional<SpellProvider.SpellCastResult> cast = spellRegistry.tryCastCombatSpell(companion, ctx, target);
        if (cast.isPresent()) {
            spellCooldownTicks = SPELL_CAST_COOLDOWN_TICKS;
            SpellProvider.SpellCastResult res = cast.get();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("provider_id", res.providerId());
            payload.put("spell_id", res.spellId());
            payload.put("target_id", target.getId());
            payload.put("message", res.message());
            bridgeState.eventQueue().publish("spell_cast", payload);
        }
    }

    private void tickRangedCombat(SyntheticPlayer companion, LivingEntity target, double dist, double horizDist, double deltaY) {
        lowerShield(companion);
        equipBestRanged(companion);
        ItemStack main = companion.getMainHandItem();
        if (main.isEmpty()) {
            tickMeleeCombat(companion, target, dist, horizDist, deltaY, true);
            return;
        }

        // Slight parabolic lead aim for arrows
        Vec3 aimPoint = target.getEyePosition().add(0.0, Math.min(2.5, dist * 0.08), 0.0);
        LocomotionController.facePoint(companion, aimPoint);

        // Tactical strafe while drawing
        updateStrafe();
        companion.zza = dist > 14.0 ? 0.6f : (dist < 6.5 ? -0.5f : 0.0f);
        companion.xxa = strafeDir * 0.45f;
        companion.setSprinting(false);
        companion.setJumping(companion.horizontalCollision && companion.onGround());

        if (main.getItem() instanceof CrossbowItem) {
            if (CrossbowItem.isCharged(main)) {
                companion.gameMode.useItem(companion, companion.serverLevel(), main, InteractionHand.MAIN_HAND);
                bowCharging = false;
            } else if (!bowCharging) {
                companion.startUsingItem(InteractionHand.MAIN_HAND);
                bowCharging = true;
            } else if (companion.getTicksUsingItem() >= CrossbowItem.getChargeDuration(main, companion)) {
                companion.releaseUsingItem();
                bowCharging = false;
            }
            return;
        }

        if (main.getItem() instanceof BowItem) {
            if (!bowCharging) {
                companion.startUsingItem(InteractionHand.MAIN_HAND);
                bowCharging = true;
            } else if (companion.getTicksUsingItem() >= 20) {
                companion.releaseUsingItem();
                bowCharging = false;
            }
        }
    }

    private void tickMeleeCombat(
            SyntheticPlayer companion,
            LivingEntity target,
            double dist,
            double horizDist,
            double deltaY,
            boolean hasLineOfSight
    ) {
        GearEvaluator.TargetType targetType = classifyTarget(target);
        equipBestMelee(companion, targetType);

        Vec3 aimPoint = target.getEyePosition();
        LocomotionController.facePoint(companion, aimPoint);

        boolean threatIsRanged = target instanceof RangedAttackMob;
        float attackScale = companion.getAttackStrengthScale(0.5f);
        boolean shouldBlock = companion.getOffhandItem().getItem() instanceof ShieldItem
                && hasLineOfSight
                && ((threatIsRanged && dist > 3.2 && dist < 16.0)
                    || (attackScale < 0.7f && dist <= 4.0 && companion.getHealth() < companion.getMaxHealth() * 0.85f));

        if (shouldBlock) {
            raiseShield(companion);
        } else if (shieldRaising && attackScale >= 0.85f) {
            lowerShield(companion);
        }

        updateStrafe();
        if (dist > 2.6) {
            companion.zza = 1.0f;
            companion.xxa = threatIsRanged ? strafeDir * 0.45f : 0.0f;
            companion.setSprinting(dist > 4.0 && !shieldRaising && companion.getFoodData().getFoodLevel() > 6);
        } else if (dist < 1.6) {
            companion.zza = -0.35f;
            companion.xxa = strafeDir * 0.55f;
            companion.setSprinting(false);
        } else {
            companion.zza = 0.0f;
            companion.xxa = strafeDir * 0.55f;
            companion.setSprinting(false);
        }
        boolean jumpForReach = CombatTactics.shouldJumpForMeleeReach(horizDist, deltaY, companion.onGround());
        companion.setJumping((companion.horizontalCollision && companion.onGround()) || companion.isInWater() || jumpForReach);

        // Authentic cooldown-timed melee attack
        if (dist <= MELEE_REACH && hasLineOfSight && attackScale >= 0.9f) {
            lowerShield(companion);
            companion.attack(target);
            companion.swing(InteractionHand.MAIN_HAND);
            companion.resetAttackStrengthTicker();
            unreachableMeleeTicks = 0;
        }
    }

    private void backAwayFrom(SyntheticPlayer companion, Vec3 threatPos) {
        double dx = companion.getX() - threatPos.x;
        double dz = companion.getZ() - threatPos.z;
        double len = Math.max(0.01, Math.hypot(dx, dz));
        Vec3 away = new Vec3(companion.getX() + (dx / len) * 6.0, companion.getEyeY(), companion.getZ() + (dz / len) * 6.0);
        LocomotionController.facePoint(companion, away);
        companion.zza = 1.0f;
        companion.xxa = 0.0f;
        companion.setSprinting(companion.getFoodData().getFoodLevel() > 6);
        companion.setJumping(companion.horizontalCollision && companion.onGround());
    }

    private void updateStrafe() {
        strafeSwitchTicks--;
        if (strafeSwitchTicks <= 0) {
            strafeDir = -strafeDir;
            strafeSwitchTicks = 25 + (int) (tickCounter % 16);
        }
    }

    private void raiseShield(SyntheticPlayer companion) {
        if (!shieldRaising && !companion.isUsingItem()) {
            companion.startUsingItem(InteractionHand.OFF_HAND);
            shieldRaising = true;
        }
    }

    private void lowerShield(SyntheticPlayer companion) {
        if (shieldRaising) {
            if (companion.isUsingItem() && companion.getUsedItemHand() == InteractionHand.OFF_HAND) {
                companion.stopUsingItem();
            }
            shieldRaising = false;
        }
    }

    private void stopBowCharge(SyntheticPlayer companion) {
        if (bowCharging) {
            if (companion.isUsingItem() && companion.getUsedItemHand() == InteractionHand.MAIN_HAND) {
                companion.stopUsingItem();
            }
            bowCharging = false;
        }
    }

    private void stopCombatItemUse(@Nullable SyntheticPlayer companion) {
        if (companion != null) {
            lowerShield(companion);
            stopBowCharge(companion);
        } else {
            bowCharging = false;
            shieldRaising = false;
        }
    }

    private void endCombat(
            @Nullable SyntheticPlayer companion,
            @Nullable ActionRunner actionRunner,
            CompanionCoopHandler coopHandler,
            String reason
    ) {
        stopCombatItemUse(companion);
        long duration = Math.max(0L, tickCounter - combatStartTick);
        int involvedCount = engagedEntityIds.size();
        combatActive = false;
        currentTargetId = -1;
        currentTargetName = null;
        engagedEntityIds.clear();
        unreachableMeleeTicks = 0;
        targetLostLosTicks = 0;
        if ("threats_cleared".equals(reason)) {
            reengageCooldownTicks = CombatTactics.REENGAGE_COOLDOWN_TICKS;
        }

        if (companion != null) {
            companion.zza = 0.0f;
            companion.xxa = 0.0f;
            companion.setSprinting(false);
            companion.setJumping(false);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("reason", reason);
            payload.put("duration_ticks", duration);
            payload.put("engaged_entities", involvedCount);
            payload.put("dimension", companion.serverLevel().dimension().location().toString());
            payload.put("position", Map.of(
                    "x", round2(companion.getX()),
                    "y", round2(companion.getY()),
                    "z", round2(companion.getZ())
            ));
            payload.put("health", round2(companion.getHealth()));
            payload.put("max_health", round2(companion.getMaxHealth()));
            bridgeState.eventQueue().publish("combat_resolved", payload);

            boolean resumed = "threats_cleared".equals(reason)
                    && actionRunner != null
                    && actionRunner.resumeAfterCombat(companion);
            if (!resumed) {
                coopHandler.setStatus(companion.getUUID(), CompanionCoopHandler.STATUS_IDLE, 0);
            }
        }
    }

    // --- Static gear-profiling and equip helpers reused by EquipAction ---

    public static GearEvaluator.TargetType classifyTarget(@Nullable Entity entity) {
        if (entity == null) {
            return GearEvaluator.TargetType.GENERIC;
        }
        if (entity.getType().is(EntityTypeTags.UNDEAD)) {
            return GearEvaluator.TargetType.UNDEAD;
        }
        if (entity.getType().is(EntityTypeTags.ARTHROPOD)) {
            return GearEvaluator.TargetType.ARTHROPOD;
        }
        return GearEvaluator.TargetType.GENERIC;
    }

    /**
     * Extracts real attribute modifiers (including NeoForge/Apothic modifiers) and enchantments
     * from an {@link ItemStack} for offline-compatible scoring via {@link GearEvaluator}.
     */
    public static GearEvaluator.ItemGearProfile buildGearProfile(
            SyntheticPlayer companion,
            int inventorySlot,
            ItemStack stack
    ) {
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        String rarity = stack.getRarity().name().toLowerCase(Locale.ROOT);
        Equipable equipable = Equipable.get(stack);
        EquipmentSlot eqSlot = equipable != null ? equipable.getEquipmentSlot() : EquipmentSlot.MAINHAND;
        GearEvaluator.GearSlot gearSlot = toGearSlot(eqSlot);

        List<GearEvaluator.ModifierEntry> modifiers = new ArrayList<>();
        EquipmentSlot modifierSlot = (gearSlot == GearEvaluator.GearSlot.HEAD
                || gearSlot == GearEvaluator.GearSlot.CHEST
                || gearSlot == GearEvaluator.GearSlot.LEGS
                || gearSlot == GearEvaluator.GearSlot.FEET
                || gearSlot == GearEvaluator.GearSlot.OFFHAND)
                ? eqSlot
                : EquipmentSlot.MAINHAND;
        stack.forEachModifier(modifierSlot, (Holder<Attribute> attr, AttributeModifier mod) -> {
            String attrId = attr.unwrapKey()
                    .map(k -> k.location().toString())
                    .orElseGet(() -> attr.getRegisteredName());
            GearEvaluator.Operation op = switch (mod.operation()) {
                case ADD_VALUE -> GearEvaluator.Operation.ADD_VALUE;
                case ADD_MULTIPLIED_BASE -> GearEvaluator.Operation.ADD_MULTIPLIED_BASE;
                case ADD_MULTIPLIED_TOTAL -> GearEvaluator.Operation.ADD_MULTIPLIED_TOTAL;
            };
            modifiers.add(new GearEvaluator.ModifierEntry(attrId, mod.amount(), op));
        });

        Map<String, Integer> enchantments = new LinkedHashMap<>();
        ItemEnchantments itemEnchants = readAllEnchantmentsSafe(companion, stack);
        for (var entry : itemEnchants.entrySet()) {
            String enchId = entry.getKey().unwrapKey()
                    .map(ResourceKey::location)
                    .map(Object::toString)
                    .orElse("unknown");
            enchantments.put(enchId, entry.getIntValue());
        }

        int maxDamage = stack.getMaxDamage();
        int remaining = maxDamage > 0 ? Math.max(0, maxDamage - stack.getDamageValue()) : -1;
        boolean broken = maxDamage > 0 && remaining <= 1 && !stack.is(Items.SHIELD);
        if (stack.is(Items.ELYTRA) && remaining <= 1) {
            broken = true;
        }
        boolean isMelee = stack.getItem() instanceof SwordItem
                || stack.getItem() instanceof TridentItem
                || itemId.endsWith("_axe")
                || modifiers.stream().anyMatch(m -> m.attributeId().contains("attack_damage") && m.amount() > 0.0);
        boolean isRanged = stack.getItem() instanceof BowItem || stack.getItem() instanceof CrossbowItem;
        boolean isShield = stack.getItem() instanceof ShieldItem;
        boolean isTotem = stack.is(Items.TOTEM_OF_UNDYING);

        return new GearEvaluator.ItemGearProfile(
                inventorySlot,
                itemId,
                rarity,
                gearSlot,
                isMelee,
                isRanged,
                isShield,
                isTotem,
                broken,
                remaining,
                maxDamage,
                modifiers,
                enchantments
        );
    }

    public static Optional<String> equipBestMelee(SyntheticPlayer companion, GearEvaluator.TargetType targetType) {
        List<GearEvaluator.ItemGearProfile> candidates = collectInventoryProfiles(companion);
        Optional<GearEvaluator.GearChoice> best = GearEvaluator.selectBestMelee(candidates, targetType);
        if (best.isEmpty()) {
            return Optional.empty();
        }
        int slot = best.get().item().inventorySlot();
        int hotbar = swapIntoHotbar(companion.getInventory(), slot);
        companion.getInventory().selected = hotbar;
        return Optional.of(best.get().item().itemId());
    }

    public static Optional<String> equipBestRanged(SyntheticPlayer companion) {
        List<GearEvaluator.ItemGearProfile> candidates = collectInventoryProfiles(companion);
        Optional<GearEvaluator.GearChoice> best = GearEvaluator.selectBestRanged(candidates);
        if (best.isEmpty()) {
            return Optional.empty();
        }
        int hotbar = swapIntoHotbar(companion.getInventory(), best.get().item().inventorySlot());
        companion.getInventory().selected = hotbar;
        return Optional.of(best.get().item().itemId());
    }

    public static List<Map<String, Object>> autoEquipOptimalArmor(SyntheticPlayer companion) {
        List<GearEvaluator.ItemGearProfile> invProfiles = collectInventoryProfiles(companion);
        List<Map<String, Object>> equipped = new ArrayList<>();
        EquipmentSlot[] armorSlots = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
        for (EquipmentSlot eqSlot : armorSlots) {
            ItemStack current = companion.getItemBySlot(eqSlot);
            // Never swap off an intact Elytra while flying
            if (eqSlot == EquipmentSlot.CHEST && companion.isFallFlying() && current.is(Items.ELYTRA)) {
                continue;
            }
            GearEvaluator.GearSlot gearSlot = toGearSlot(eqSlot);
            double currentScore = current.isEmpty()
                    ? -1.0
                    : GearEvaluator.scoreArmor(buildGearProfile(companion, -1, current), gearSlot);

            Optional<GearEvaluator.GearChoice> candidate = GearEvaluator.selectBestArmor(invProfiles, gearSlot);
            if (candidate.isPresent() && candidate.get().score() > currentScore + 0.01) {
                int invSlot = candidate.get().item().inventorySlot();
                ItemStack toWear = companion.getInventory().items.get(invSlot).copy();
                companion.getInventory().items.set(invSlot, current.copy());
                companion.setItemSlot(eqSlot, toWear);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("slot", eqSlot.getName());
                entry.put("item_id", candidate.get().item().itemId());
                entry.put("score", round2(candidate.get().score()));
                equipped.add(entry);
            }
        }
        return equipped;
    }

    public static Optional<String> autoEquipBestShieldIfHelpful(SyntheticPlayer companion) {
        ItemStack currentOffhand = companion.getOffhandItem();
        double currentScore = currentOffhand.isEmpty()
                ? -1.0
                : GearEvaluator.scoreShield(buildGearProfile(companion, -1, currentOffhand));
        List<GearEvaluator.ItemGearProfile> invProfiles = collectInventoryProfiles(companion);
        Optional<GearEvaluator.GearChoice> best = GearEvaluator.selectBestShield(invProfiles);
        if (best.isPresent() && best.get().score() > currentScore + 0.01) {
            int invSlot = best.get().item().inventorySlot();
            ItemStack shield = companion.getInventory().items.get(invSlot).copy();
            companion.getInventory().items.set(invSlot, currentOffhand.copy());
            companion.setItemSlot(EquipmentSlot.OFFHAND, shield);
            return Optional.of(best.get().item().itemId());
        }
        return Optional.empty();
    }

    public static List<GearEvaluator.ItemGearProfile> collectInventoryProfiles(SyntheticPlayer companion) {
        Inventory inv = companion.getInventory();
        List<GearEvaluator.ItemGearProfile> list = new ArrayList<>();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (!stack.isEmpty()) {
                list.add(buildGearProfile(companion, i, stack));
            }
        }
        return list;
    }

    private static boolean hasUsableRangedWeapon(SyntheticPlayer companion) {
        Inventory inv = companion.getInventory();
        for (ItemStack stack : inv.items) {
            if (stack.getItem() instanceof BowItem || stack.getItem() instanceof CrossbowItem) {
                if (stack.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(stack)) {
                    return true;
                }
                if (!companion.getProjectile(stack).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ItemEnchantments readAllEnchantmentsSafe(SyntheticPlayer companion, ItemStack stack) {
        try {
            var lookup = companion.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
            return stack.getAllEnchantments(lookup);
        } catch (Throwable t) {
            LOGGER.debug("Falling back to tag enchantments for {}: {}", stack, t.getMessage());
            return stack.getEnchantments();
        }
    }

    private static int swapIntoHotbar(Inventory inv, int invSlot) {
        if (invSlot >= 0 && invSlot < 9) {
            return invSlot;
        }
        int target = inv.selected;
        ItemStack prev = inv.items.get(target);
        inv.items.set(target, inv.items.get(invSlot));
        inv.items.set(invSlot, prev);
        return target;
    }

    public static GearEvaluator.GearSlot toGearSlot(EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> GearEvaluator.GearSlot.HEAD;
            case CHEST -> GearEvaluator.GearSlot.CHEST;
            case LEGS -> GearEvaluator.GearSlot.LEGS;
            case FEET -> GearEvaluator.GearSlot.FEET;
            case OFFHAND -> GearEvaluator.GearSlot.OFFHAND;
            case BODY -> GearEvaluator.GearSlot.BODY;
            default -> GearEvaluator.GearSlot.MAINHAND;
        };
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    public record ThreatScan(
            boolean hasThreat,
            boolean hasRetreatThreat,
            int hostileCount,
            boolean imminentCreeper,
            @Nullable LivingEntity primaryTarget,
            @Nullable Vec3 nearestThreatPos
    ) {
        public ThreatScan(
                boolean hasThreat,
                int hostileCount,
                boolean imminentCreeper,
                @Nullable LivingEntity primaryTarget,
                @Nullable Vec3 nearestThreatPos
        ) {
            this(hasThreat, hasThreat, hostileCount, imminentCreeper, primaryTarget, nearestThreatPos);
        }

        public static ThreatScan none() {
            return new ThreatScan(false, false, 0, false, null, null);
        }
    }

    public record CombatTickResult(
            boolean active,
            int targetId,
            int hostileCount
    ) {
        public static CombatTickResult inactive() {
            return new CombatTickResult(false, -1, 0);
        }
    }
}
