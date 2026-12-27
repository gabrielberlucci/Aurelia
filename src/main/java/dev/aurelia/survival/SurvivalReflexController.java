package dev.aurelia.survival;

import dev.aurelia.action.ActionRunner;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.CompanionCoopHandler;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.IntSupplier;

/**
 * 20 TPS server-side survival reflex controller running ahead of {@link ActionRunner} actions:
 * hazard escape (lava/fire/drowning/suffocation), auto-eating with optional Spice of Life
 * reflection-guarded food variety, emergency totem equip, healing/fire-res potions, and retreat.
 */
public final class SurvivalReflexController {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-survival");
    private static final int ALERT_THROTTLE_TICKS = 40;
    private static final int SAFE_DRY_SEARCH_RADIUS = 8;
    private static final int SUFFOCATION_SEARCH_RADIUS = 4;
    private static final int WATER_SEARCH_RADIUS = 10;
    private static final List<String> SOL_MOD_IDS = List.of("solcarrot", "solvalheim", "solapplepie");

    private final BridgeState bridgeState;
    private final FoodSelector foodSelector;
    private final BooleanSupplier enabledSupplier;
    private final IntSupplier eatHungerThresholdSupplier;
    private final DoubleSupplier retreatHealthRatioSupplier;
    private final BooleanSupplier preferNewFoodsSupplier;

    private final Map<String, Long> lastAlertTick = new LinkedHashMap<>();
    private long tickCounter = 0L;

    // Active eating tracking (let vanilla LivingEntity#updatingUsingItem consume the food once started)
    private boolean eatingActive = false;
    @Nullable
    private String activeFoodId = null;
    private int activeFoodSlot = -1;
    private int activeFoodCountBefore = 0;
    private int activeFoodNutrition = 0;
    private boolean activeFoodWasNew = false;
    private int eatTimeoutTicks = 0;

    // Active potion drinking tracking
    private boolean drinkingActive = false;
    @Nullable
    private String activePotionKind = null;
    private int activePotionSlot = -1;
    private int activePotionCountBefore = 0;
    private int drinkTimeoutTicks = 0;

    // Suffocation mining and debounce state
    @Nullable
    private BlockPos suffocationBreakPos = null;
    private float suffocationBreakProgress = 0.0f;
    private int consecutiveInWallTicks = 0;
    private int suffocationStuckTicks = 0;
    @Nullable
    private Vec3 lastSuffocationEscapePos = null;

    // Active HUD/state reporting
    private String activeReflexType = SurvivalReflexEvaluator.ReflexType.NONE.name().toLowerCase(Locale.ROOT);
    private String activeHudStatus = "";
    private boolean activeRetreating = false;

    public SurvivalReflexController(
            BridgeState bridgeState,
            BooleanSupplier enabledSupplier,
            IntSupplier eatHungerThresholdSupplier,
            DoubleSupplier retreatHealthRatioSupplier,
            BooleanSupplier preferNewFoodsSupplier
    ) {
        this.bridgeState = Objects.requireNonNull(bridgeState, "bridgeState");
        this.foodSelector = new FoodSelector();
        this.enabledSupplier = Objects.requireNonNull(enabledSupplier, "enabledSupplier");
        this.eatHungerThresholdSupplier = Objects.requireNonNull(eatHungerThresholdSupplier, "eatHungerThresholdSupplier");
        this.retreatHealthRatioSupplier = Objects.requireNonNull(retreatHealthRatioSupplier, "retreatHealthRatioSupplier");
        this.preferNewFoodsSupplier = Objects.requireNonNull(preferNewFoodsSupplier, "preferNewFoodsSupplier");
    }

    public FoodSelector foodSelector() {
        return foodSelector;
    }

    public String activeReflexType() {
        return activeReflexType;
    }

    public boolean isRetreating() {
        return activeRetreating;
    }

    public boolean isEating() {
        return eatingActive;
    }

    public boolean isDrinkingPotion() {
        return drinkingActive;
    }

    /**
     * Resets active reflex timers when the companion disconnects or respawns.
     */
    public void reset(@Nullable SyntheticPlayer companion) {
        if (companion != null && (eatingActive || drinkingActive) && companion.isUsingItem()) {
            companion.stopUsingItem();
        }
        clearSuffocationBreak(companion);
        consecutiveInWallTicks = 0;
        suffocationStuckTicks = 0;
        lastSuffocationEscapePos = null;
        eatingActive = false;
        activeFoodId = null;
        activeFoodSlot = -1;
        eatTimeoutTicks = 0;
        drinkingActive = false;
        activePotionKind = null;
        activePotionSlot = -1;
        drinkTimeoutTicks = 0;
        activeReflexType = "none";
        activeHudStatus = "";
        activeRetreating = false;
    }

    /**
     * Advances survival reflexes by one server tick (20 TPS).
     */
    public ReflexTickResult tick(
            SyntheticPlayer companion,
            ActionRunner actionRunner,
            LocomotionController locomotion,
            SafetyGuard safetyGuard,
            CompanionCoopHandler coopHandler,
            boolean combatActive,
            boolean hasHostileThreat,
            boolean imminentCreeper,
            @Nullable Vec3 nearestThreatPos
    ) {
        tickCounter++;
        if (companion == null || !companion.isAlive() || companion.isRemoved() || companion.isSpectator()) {
            reset(companion);
            return ReflexTickResult.inactive();
        }

        boolean enabled = enabledSupplier.getAsBoolean();
        if (!enabled) {
            if (eatingActive || drinkingActive || !"none".equals(activeReflexType)) {
                reset(companion);
            }
            return ReflexTickResult.inactive();
        }

        // First finalize any completed eat/drink cycle started in previous ticks
        updateOngoingConsumption(companion);

        ServerLevel level = companion.serverLevel();
        boolean inLava = companion.isInLava();
        boolean onFire = companion.isOnFire();
        boolean eyeSuffocating = isEyeBlockSuffocating(companion, level);
        boolean inWall = companion.isInWall();
        if (inWall) {
            consecutiveInWallTicks++;
        } else {
            consecutiveInWallTicks = 0;
            suffocationStuckTicks = 0;
            lastSuffocationEscapePos = null;
        }
        boolean suffocating = SurvivalReflexEvaluator.shouldTriggerSuffocation(
                eyeSuffocating, inWall, consecutiveInWallTicks);
        // Gently recenter out of borderline wall-edge grazing before preempting active actions
        if (!suffocating && inWall && !eyeSuffocating && !inLava) {
            tryNudgeOutOfWallEdge(companion, level);
        }
        boolean hasFireResEffect = companion.hasEffect(MobEffects.FIRE_RESISTANCE);
        boolean hasRegenEffect = companion.hasEffect(MobEffects.REGENERATION);

        Inventory inv = companion.getInventory();
        int fireResSlot = findPotionSlot(inv, MobEffects.FIRE_RESISTANCE, safetyGuard);
        int healSlot = findPotionSlot(inv, MobEffects.HEAL, safetyGuard);
        int regenSlot = findPotionSlot(inv, MobEffects.REGENERATION, safetyGuard);
        int totemSlot = findTotemSlot(inv);
        boolean totemInOffhand = companion.getOffhandItem().is(Items.TOTEM_OF_UNDYING);

        float health = companion.getHealth();
        float maxHealth = Math.max(1.0f, companion.getMaxHealth());
        float healthRatio = health / maxHealth;
        int foodLevel = companion.getFoodData().getFoodLevel();
        boolean preferNewFoods = preferNewFoodsSupplier.getAsBoolean();
        Set<String> externalEaten = preferNewFoods ? readExternalSolEatenFoods(companion) : Set.of();

        List<FoodSelector.FoodCandidate> foodCandidates = collectFoodCandidates(inv, safetyGuard);
        boolean allowEmergencyRareFood = healthRatio <= (float) retreatHealthRatioSupplier.getAsDouble();
        Optional<FoodSelector.FoodScore> bestFood = foodSelector.selectBestFood(
                foodCandidates,
                foodLevel,
                healthRatio,
                preferNewFoods,
                externalEaten,
                allowEmergencyRareFood
        );

        SurvivalReflexEvaluator.SurvivalSnapshot snapshot = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                inLava,
                onFire,
                suffocating,
                companion.getAirSupply(),
                companion.getMaxAirSupply(),
                health,
                maxHealth,
                foodLevel,
                eatHungerThresholdSupplier.getAsInt(),
                (float) retreatHealthRatioSupplier.getAsDouble(),
                hasFireResEffect,
                hasRegenEffect,
                fireResSlot >= 0,
                healSlot >= 0,
                regenSlot >= 0,
                totemSlot >= 0,
                totemInOffhand,
                bestFood.isPresent(),
                hasHostileThreat,
                imminentCreeper,
                combatActive,
                eatingActive
        );

        SurvivalReflexEvaluator.ReflexDecision decision = SurvivalReflexEvaluator.evaluate(snapshot);

        // If drinking a potion is already in progress, keep it alive even when a hazard escape runs
        if (drinkingActive && !decision.drinkFireResistance() && !decision.drinkHealPotion() && !decision.drinkRegenPotion()) {
            // Stop stale potion use if no longer needed and not close to finishing
            if (companion.isUsingItem() && companion.getUseItemRemainingTicks() > 4) {
                companion.stopUsingItem();
                clearDrinkingState();
            }
        }

        if (!decision.active()) {
            clearSuffocationBreak(companion);
            if (eatingActive) {
                if (companion.isUsingItem()) {
                    companion.stopUsingItem();
                }
                clearEatingState();
            }
            if (!activeHudStatus.isEmpty()) {
                activeHudStatus = "";
                activeReflexType = "none";
                activeRetreating = false;
                if (actionRunner.activeAction() == null && !combatActive && !companion.isSleeping()) {
                    coopHandler.setStatus(companion.getUUID(), CompanionCoopHandler.STATUS_IDLE, 0);
                }
            }
            return ReflexTickResult.inactive();
        }

        // Preempt non-critical ActionRunner actions cleanly during survival emergencies
        if (decision.preemptsActions() && actionRunner.activeAction() != null && !actionRunner.activeAction().isCritical()) {
            actionRunner.stop(companion, "preempted_by_survival:" + decision.reason());
        }

        activeReflexType = decision.type().name().toLowerCase(Locale.ROOT);
        activeRetreating = decision.retreating();
        if (!decision.hudStatus().isEmpty() && !decision.hudStatus().equals(activeHudStatus)) {
            activeHudStatus = decision.hudStatus();
            coopHandler.setStatus(companion.getUUID(), activeHudStatus, 0);
        }

        // Simultaneous side actions: Totem equip & emergency potions
        if (decision.equipTotem() && totemSlot >= 0) {
            equipTotemToOffhand(companion, totemSlot);
            publishThrottledAlert("totem_equipped", companion, "totem_equipped", Map.of(
                    "reason", decision.reason()
            ));
        }

        if (decision.drinkFireResistance() && fireResSlot >= 0) {
            tryStartOrContinuePotion(companion, fireResSlot, "fire_resistance");
        } else if (decision.drinkHealPotion() && healSlot >= 0) {
            tryStartOrContinuePotion(companion, healSlot, "healing");
        } else if (decision.drinkRegenPotion() && regenSlot >= 0) {
            tryStartOrContinuePotion(companion, regenSlot, "regeneration");
        }

        // Primary reflex execution
        switch (decision.type()) {
            case ESCAPE_LAVA -> {
                cancelEatingIfActive(companion);
                clearSuffocationBreak(companion);
                publishThrottledAlert("lava", companion, "lava", Map.of("reason", "in_lava"));
                executeLavaEscape(companion, level);
            }
            case ESCAPE_SUFFOCATION -> {
                cancelEatingIfActive(companion);
                publishThrottledAlert("suffocation", companion, "suffocation", Map.of("reason", "suffocating"));
                executeSuffocationEscape(companion, level, safetyGuard);
            }
            case ESCAPE_DROWNING -> {
                cancelEatingIfActive(companion);
                clearSuffocationBreak(companion);
                publishThrottledAlert("drowning", companion, "drowning", Map.of(
                        "air_supply", companion.getAirSupply(),
                        "max_air_supply", companion.getMaxAirSupply()
                ));
                executeDrowningEscape(companion, level);
            }
            case EXTINGUISH_FIRE -> {
                cancelEatingIfActive(companion);
                clearSuffocationBreak(companion);
                publishThrottledAlert("fire", companion, "fire", Map.of("reason", "on_fire"));
                executeFireEscape(companion, level);
            }
            case EQUIP_TOTEM, DRINK_HEAL_POTION, RETREAT -> {
                cancelEatingIfActive(companion);
                clearSuffocationBreak(companion);
                if (decision.retreating() && nearestThreatPos != null) {
                    publishThrottledEvent("survival_retreat", "retreat", companion, Map.of(
                            "reason", decision.reason(),
                            "threat_x", round2(nearestThreatPos.x),
                            "threat_y", round2(nearestThreatPos.y),
                            "threat_z", round2(nearestThreatPos.z)
                    ));
                    executeRetreatMovement(companion, nearestThreatPos);
                }
            }
            case EAT_FOOD -> {
                clearSuffocationBreak(companion);
                if (!drinkingActive) {
                    tickAutoEat(companion, bestFood.orElse(null));
                }
            }
            case NONE -> {
            }
        }

        // Stop locomotion controller if survival took direct movement control
        boolean tookMovement = decision.type() == SurvivalReflexEvaluator.ReflexType.ESCAPE_LAVA
                || decision.type() == SurvivalReflexEvaluator.ReflexType.ESCAPE_SUFFOCATION
                || decision.type() == SurvivalReflexEvaluator.ReflexType.ESCAPE_DROWNING
                || decision.type() == SurvivalReflexEvaluator.ReflexType.EXTINGUISH_FIRE
                || decision.retreating();
        if (tookMovement && actionRunner.activeAction() != null && !actionRunner.activeAction().isCritical()) {
            locomotion.stop(companion);
        }

        return new ReflexTickResult(
                true,
                decision.preemptsActions(),
                decision.type(),
                decision.hudStatus(),
                decision.retreating(),
                tookMovement
        );
    }

    private void updateOngoingConsumption(SyntheticPlayer companion) {
        if (eatingActive) {
            eatTimeoutTicks--;
            boolean stillUsing = companion.isUsingItem()
                    && companion.getUsedItemHand() == InteractionHand.MAIN_HAND;
            ItemStack slotStack = activeFoodSlot >= 0 && activeFoodSlot < companion.getInventory().items.size()
                    ? companion.getInventory().items.get(activeFoodSlot)
                    : ItemStack.EMPTY;
            String currentId = slotStack.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(slotStack.getItem()).toString();
            boolean consumed = (slotStack.isEmpty() && activeFoodCountBefore == 1)
                    || (!currentId.equals(activeFoodId))
                    || (slotStack.getCount() < activeFoodCountBefore);

            if (consumed) {
                if (activeFoodId != null && !activeFoodId.isBlank()) {
                    foodSelector.markEaten(activeFoodId);
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("item_id", activeFoodId);
                    payload.put("was_new_food", activeFoodWasNew);
                    payload.put("nutrition", activeFoodNutrition);
                    payload.put("food_level", companion.getFoodData().getFoodLevel());
                    payload.put("saturation", round2(companion.getFoodData().getSaturationLevel()));
                    payload.put("health", round2(companion.getHealth()));
                    payload.put("eaten_unique_count", foodSelector.eatenCount());
                    bridgeState.eventQueue().publish("survival_ate", payload);
                }
                clearEatingState();
            } else if (!stillUsing || eatTimeoutTicks <= 0) {
                if (eatTimeoutTicks <= 0 && activeFoodSlot >= 0) {
                    // Fallback completion if vanilla tick did not finish item consumption
                    ItemStack stack = companion.getInventory().items.get(activeFoodSlot);
                    if (!stack.isEmpty() && stack.has(DataComponents.FOOD)) {
                        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                        ItemStack result = stack.finishUsingItem(companion.serverLevel(), companion);
                        companion.getInventory().items.set(activeFoodSlot, result);
                        foodSelector.markEaten(id);
                        Map<String, Object> payload = new LinkedHashMap<>();
                        payload.put("item_id", id);
                        payload.put("was_new_food", activeFoodWasNew);
                        payload.put("nutrition", activeFoodNutrition);
                        payload.put("food_level", companion.getFoodData().getFoodLevel());
                        payload.put("saturation", round2(companion.getFoodData().getSaturationLevel()));
                        payload.put("health", round2(companion.getHealth()));
                        payload.put("eaten_unique_count", foodSelector.eatenCount());
                        bridgeState.eventQueue().publish("survival_ate", payload);
                    }
                    if (companion.isUsingItem()) {
                        companion.stopUsingItem();
                    }
                }
                clearEatingState();
            }
        }

        if (drinkingActive) {
            drinkTimeoutTicks--;
            ItemStack slotStack = activePotionSlot >= 0 && activePotionSlot < companion.getInventory().items.size()
                    ? companion.getInventory().items.get(activePotionSlot)
                    : ItemStack.EMPTY;
            boolean consumed = slotStack.isEmpty()
                    || !slotStack.is(Items.POTION)
                    || slotStack.getCount() < activePotionCountBefore;
            if (consumed) {
                publishThrottledAlert("potion_" + activePotionKind, companion, "potion_consumed", Map.of(
                        "potion_kind", activePotionKind != null ? activePotionKind : "unknown"
                ));
                clearDrinkingState();
            } else if (!companion.isUsingItem() || drinkTimeoutTicks <= 0) {
                if (drinkTimeoutTicks <= 0 && activePotionSlot >= 0) {
                    ItemStack stack = companion.getInventory().items.get(activePotionSlot);
                    if (stack.is(Items.POTION)) {
                        ItemStack result = stack.finishUsingItem(companion.serverLevel(), companion);
                        companion.getInventory().items.set(activePotionSlot, result);
                        publishThrottledAlert("potion_" + activePotionKind, companion, "potion_consumed", Map.of(
                                "potion_kind", activePotionKind != null ? activePotionKind : "unknown"
                        ));
                    }
                    if (companion.isUsingItem()) {
                        companion.stopUsingItem();
                    }
                }
                clearDrinkingState();
            }
        }
    }

    private void tickAutoEat(SyntheticPlayer companion, @Nullable FoodSelector.FoodScore choice) {
        if (eatingActive) {
            // Keep selected hotbar slot stable while vanilla consumes the food
            if (activeFoodSlot >= 0 && activeFoodSlot < 9) {
                companion.getInventory().selected = activeFoodSlot;
            }
            return;
        }
        if (choice == null) {
            return;
        }

        int hotbarSlot = moveToHotbar(companion.getInventory(), choice.slot());
        companion.getInventory().selected = hotbarSlot;
        ItemStack stack = companion.getMainHandItem();
        FoodProperties props = stack.get(DataComponents.FOOD);
        if (stack.isEmpty() || props == null) {
            return;
        }

        this.eatingActive = true;
        this.activeFoodId = choice.itemId();
        this.activeFoodSlot = hotbarSlot;
        this.activeFoodCountBefore = stack.getCount();
        this.activeFoodNutrition = props.nutrition();
        this.activeFoodWasNew = !choice.alreadyEaten();
        this.eatTimeoutTicks = Math.max(4, props.eatDurationTicks() + 6);

        if (companion.isUsingItem()) {
            companion.stopUsingItem();
        }
        companion.startUsingItem(InteractionHand.MAIN_HAND);
    }

    private void tryStartOrContinuePotion(SyntheticPlayer companion, int inventorySlot, String kind) {
        if (drinkingActive) {
            if (activePotionSlot >= 0 && activePotionSlot < 9) {
                companion.getInventory().selected = activePotionSlot;
            }
            return;
        }
        cancelEatingIfActive(companion);

        int hotbarSlot = moveToHotbar(companion.getInventory(), inventorySlot);
        companion.getInventory().selected = hotbarSlot;
        ItemStack stack = companion.getMainHandItem();
        if (!stack.is(Items.POTION)) {
            return;
        }

        this.drinkingActive = true;
        this.activePotionKind = kind;
        this.activePotionSlot = hotbarSlot;
        this.activePotionCountBefore = stack.getCount();
        this.drinkTimeoutTicks = Math.max(4, stack.getUseDuration(companion) + 6);

        if (companion.isUsingItem()) {
            companion.stopUsingItem();
        }
        companion.startUsingItem(InteractionHand.MAIN_HAND);
    }

    private void executeLavaEscape(SyntheticPlayer companion, ServerLevel level) {
        BlockPos safeDry = findNearestSafeSpot(level, companion.blockPosition(), SAFE_DRY_SEARCH_RADIUS, -2, 5, false);
        companion.setSprinting(true);
        companion.setJumping(true);
        companion.zza = 1.0f;
        companion.xxa = 0.0f;

        Vec3 vel = companion.getDeltaMovement();
        double targetVy = Math.max(vel.y, 0.28);
        if (safeDry != null) {
            Vec3 goal = new Vec3(safeDry.getX() + 0.5, safeDry.getY(), safeDry.getZ() + 0.5);
            LocomotionController.facePoint(companion, new Vec3(goal.x, companion.getEyeY(), goal.z));
            double dx = goal.x - companion.getX();
            double dz = goal.z - companion.getZ();
            double horiz = Math.max(0.001, Math.hypot(dx, dz));
            double vx = Mth.clamp((dx / horiz) * 0.24, -0.26, 0.26);
            double vz = Mth.clamp((dz / horiz) * 0.24, -0.26, 0.26);
            // Boost slightly more upward when stepping onto a higher rim
            if (safeDry.getY() > companion.getY() + 0.2) {
                targetVy = Math.max(targetVy, 0.36);
            }
            companion.setDeltaMovement(vx, targetVy, vz);
        } else {
            companion.setDeltaMovement(vel.x, targetVy, vel.z);
        }
        companion.hasImpulse = true;
    }

    private void executeFireEscape(SyntheticPlayer companion, ServerLevel level) {
        BlockPos waterPos = findNearestWaterBlock(level, companion.blockPosition(), WATER_SEARCH_RADIUS);
        BlockPos target = waterPos != null
                ? waterPos
                : findNearestSafeSpot(level, companion.blockPosition(), SAFE_DRY_SEARCH_RADIUS, -2, 4, false);
        if (target != null) {
            Vec3 dest = new Vec3(target.getX() + 0.5, target.getY(), target.getZ() + 0.5);
            LocomotionController.facePoint(companion, new Vec3(dest.x, companion.getEyeY(), dest.z));
            companion.zza = 1.0f;
            companion.xxa = 0.0f;
            companion.setSprinting(companion.getFoodData().getFoodLevel() > 6);
            companion.setJumping(companion.horizontalCollision && companion.onGround());
        } else {
            companion.zza = 0.0f;
            companion.setJumping(false);
        }
    }

    private void executeDrowningEscape(SyntheticPlayer companion, ServerLevel level) {
        BlockPos dryShore = findNearestSafeSpot(level, companion.blockPosition(), 6, 0, 5, false);
        companion.setJumping(true);
        companion.zza = dryShore != null ? 1.0f : 0.0f;
        companion.xxa = 0.0f;
        Vec3 vel = companion.getDeltaMovement();
        double vy = Math.max(vel.y, 0.20);
        if (dryShore != null) {
            Vec3 goal = new Vec3(dryShore.getX() + 0.5, dryShore.getY(), dryShore.getZ() + 0.5);
            LocomotionController.facePoint(companion, new Vec3(goal.x, goal.y + 1.0, goal.z));
            double dx = goal.x - companion.getX();
            double dz = goal.z - companion.getZ();
            double horiz = Math.max(0.001, Math.hypot(dx, dz));
            companion.setDeltaMovement(
                    Mth.clamp((dx / horiz) * 0.20, -0.22, 0.22),
                    vy,
                    Mth.clamp((dz / horiz) * 0.20, -0.22, 0.22)
            );
        } else {
            companion.setDeltaMovement(vel.x, vy, vel.z);
        }
        companion.hasImpulse = true;
    }

    private void executeSuffocationEscape(SyntheticPlayer companion, ServerLevel level, SafetyGuard safetyGuard) {
        BlockPos origin = companion.blockPosition();
        Vec3 currentPos = companion.position();
        if (lastSuffocationEscapePos != null && currentPos.distanceToSqr(lastSuffocationEscapePos) < 0.0025) {
            suffocationStuckTicks++;
        } else {
            suffocationStuckTicks = 0;
        }
        lastSuffocationEscapePos = currentPos;

        boolean stuck = SurvivalReflexEvaluator.shouldBreakSuffocatingBlock(true, suffocationStuckTicks);

        // 1. Prefer recentering inside the current cell when it is actually safe/open
        // (common when grazing an adjacent solid block edge like x = -100.97).
        if (!stuck && isSafeDryStanding(level, origin.getX(), origin.getY(), origin.getZ())) {
            double centerX = origin.getX() + 0.5;
            double centerZ = origin.getZ() + 0.5;
            double dx = centerX - companion.getX();
            double dz = centerZ - companion.getZ();
            double dist = Math.hypot(dx, dz);
            if (dist > 0.04) {
                clearSuffocationBreak(companion);
                LocomotionController.facePoint(companion, new Vec3(centerX, companion.getEyeY(), centerZ));
                companion.zza = 1.0f;
                companion.xxa = 0.0f;
                Vec3 vel = companion.getDeltaMovement();
                double speed = Math.min(0.18, Math.max(0.08, dist * 0.5));
                companion.setDeltaMovement((dx / dist) * speed, vel.y, (dz / dist) * speed);
                companion.hasImpulse = true;
                return;
            }
        }

        // 2. Otherwise walk toward the nearest safe dry spot if we are not stuck.
        BlockPos openSpot = findNearestSafeSpot(level, origin, SUFFOCATION_SEARCH_RADIUS, -1, 3, true);
        if (!SurvivalReflexEvaluator.shouldBreakSuffocatingBlock(openSpot != null, suffocationStuckTicks)) {
            clearSuffocationBreak(companion);
            Vec3 dest = new Vec3(openSpot.getX() + 0.5, openSpot.getY(), openSpot.getZ() + 0.5);
            LocomotionController.facePoint(companion, new Vec3(dest.x, dest.y + 1.0, dest.z));
            companion.zza = 1.0f;
            companion.xxa = 0.0f;
            companion.setJumping(openSpot.getY() > origin.getY() || companion.horizontalCollision);
            return;
        }

        // 3. Fallback: break the actual colliding/suffocating block if allowed by SafetyGuard.
        BlockPos breakPos = findSuffocatingWallBlock(companion, level);
        if (breakPos != null) {
            BlockState state = level.getBlockState(breakPos);
            if (!state.isAir() && state.getDestroySpeed(level, breakPos) >= 0.0f) {
                String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                String dim = level.dimension().location().toString();
                if (safetyGuard.evaluateBlock(SafetyGuard.BlockOperation.BREAK, dim, breakPos.getX(), breakPos.getY(), breakPos.getZ(),
                        blockId, level.getBlockEntity(breakPos) != null, null).allowed()) {
                    LocomotionController.selectBestToolForBlock(companion, state);
                    if (!breakPos.equals(suffocationBreakPos)) {
                        clearSuffocationBreak(companion);
                        suffocationBreakPos = breakPos;
                        suffocationBreakProgress = 0.0f;
                    }
                    suffocationBreakProgress += Math.max(0.03f, state.getDestroyProgress(companion, level, breakPos));
                    companion.swing(InteractionHand.MAIN_HAND);
                    level.destroyBlockProgress(companion.getId(), breakPos, Math.min(9, (int) (suffocationBreakProgress * 10.0f)));
                    if (suffocationBreakProgress >= 1.0f) {
                        companion.gameMode.destroyBlock(breakPos);
                        clearSuffocationBreak(companion);
                        suffocationStuckTicks = 0;
                    }
                    return;
                }
            }
        }

        // 4. Last resort when breaking is blocked (e.g. SafetyGuard) or no breakable block was found:
        // keep trying to walk/push toward the nearest safe open spot instead of idling until death.
        if (openSpot != null) {
            clearSuffocationBreak(companion);
            Vec3 dest = new Vec3(openSpot.getX() + 0.5, openSpot.getY(), openSpot.getZ() + 0.5);
            LocomotionController.facePoint(companion, new Vec3(dest.x, dest.y + 1.0, dest.z));
            double dx = dest.x - companion.getX();
            double dz = dest.z - companion.getZ();
            double dist = Math.hypot(dx, dz);
            companion.zza = 1.0f;
            companion.xxa = 0.0f;
            companion.setJumping(openSpot.getY() > origin.getY() || companion.horizontalCollision);
            if (dist > 0.05) {
                Vec3 vel = companion.getDeltaMovement();
                double speed = 0.22;
                companion.setDeltaMovement((dx / dist) * speed, vel.y, (dz / dist) * speed);
                companion.hasImpulse = true;
            }
        }
    }

    private void tryNudgeOutOfWallEdge(SyntheticPlayer companion, ServerLevel level) {
        BlockPos origin = companion.blockPosition();
        if (!isSafeDryStanding(level, origin.getX(), origin.getY(), origin.getZ())) {
            return;
        }
        double dx = (origin.getX() + 0.5) - companion.getX();
        double dz = (origin.getZ() + 0.5) - companion.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist <= 0.04) {
            return;
        }
        Vec3 vel = companion.getDeltaMovement();
        double nudge = Math.min(0.14, dist * 0.4);
        companion.setDeltaMovement(vel.x + (dx / dist) * nudge, vel.y, vel.z + (dz / dist) * nudge);
        companion.hasImpulse = true;
    }

    @Nullable
    private static BlockPos findSuffocatingWallBlock(SyntheticPlayer companion, ServerLevel level) {
        BlockPos eyePos = BlockPos.containing(companion.getX(), companion.getEyeY(), companion.getZ());
        BlockState eyeState = level.getBlockState(eyePos);
        if (!eyeState.isAir() && !eyeState.getCollisionShape(level, eyePos).isEmpty()
                && eyeState.getDestroySpeed(level, eyePos) >= 0.0f) {
            return eyePos;
        }

        // Check blocks intersecting the same horizontal eye AABB vanilla uses for isInWall()
        double width = companion.getBbWidth() * 0.8;
        AABB eyeBox = AABB.ofSize(companion.getEyePosition(), width, 1.0E-6, width);
        for (BlockPos pos : BlockPos.betweenClosed(
                Mth.floor(eyeBox.minX), Mth.floor(eyeBox.minY), Mth.floor(eyeBox.minZ),
                Mth.floor(eyeBox.maxX), Mth.floor(eyeBox.maxY), Mth.floor(eyeBox.maxZ))) {
            BlockState state = level.getBlockState(pos);
            if (!state.isAir() && state.isSuffocating(level, pos) && state.getDestroySpeed(level, pos) >= 0.0f) {
                return pos.immutable();
            }
        }

        BlockPos origin = companion.blockPosition();
        BlockState originState = level.getBlockState(origin);
        if (!originState.isAir() && !originState.getCollisionShape(level, origin).isEmpty()
                && originState.getDestroySpeed(level, origin) >= 0.0f) {
            return origin;
        }
        return null;
    }

    private void executeRetreatMovement(SyntheticPlayer companion, Vec3 threatPos) {
        double dx = companion.getX() - threatPos.x;
        double dz = companion.getZ() - threatPos.z;
        double horiz = Math.hypot(dx, dz);
        if (horiz < 0.01) {
            dx = 1.0;
            dz = 0.0;
            horiz = 1.0;
        }
        Vec3 awayPoint = new Vec3(
                companion.getX() + (dx / horiz) * 8.0,
                companion.getEyeY(),
                companion.getZ() + (dz / horiz) * 8.0
        );
        LocomotionController.facePoint(companion, awayPoint);
        companion.zza = 1.0f;
        companion.xxa = 0.0f;
        companion.setSprinting(companion.getFoodData().getFoodLevel() > 6);
        companion.setJumping((companion.horizontalCollision && companion.onGround()) || companion.isInWater());
    }

    private void clearSuffocationBreak(@Nullable SyntheticPlayer companion) {
        if (suffocationBreakPos != null && companion != null) {
            companion.serverLevel().destroyBlockProgress(companion.getId(), suffocationBreakPos, -1);
        }
        suffocationBreakPos = null;
        suffocationBreakProgress = 0.0f;
    }

    private void cancelEatingIfActive(SyntheticPlayer companion) {
        if (eatingActive) {
            if (companion.isUsingItem() && companion.getUsedItemHand() == InteractionHand.MAIN_HAND) {
                companion.stopUsingItem();
            }
            clearEatingState();
        }
    }

    private void clearEatingState() {
        eatingActive = false;
        activeFoodId = null;
        activeFoodSlot = -1;
        activeFoodCountBefore = 0;
        activeFoodNutrition = 0;
        activeFoodWasNew = false;
        eatTimeoutTicks = 0;
    }

    private void clearDrinkingState() {
        drinkingActive = false;
        activePotionKind = null;
        activePotionSlot = -1;
        activePotionCountBefore = 0;
        drinkTimeoutTicks = 0;
    }

    private void publishThrottledAlert(String key, SyntheticPlayer companion, String hazard, Map<String, Object> extra) {
        publishThrottledEvent("survival_alert", key, companion, combine(Map.of("hazard", hazard), extra));
    }

    private void publishThrottledEvent(String eventType, String throttleKey, SyntheticPlayer companion, Map<String, Object> extra) {
        Long last = lastAlertTick.get(throttleKey);
        if (last != null && tickCounter - last < ALERT_THROTTLE_TICKS) {
            return;
        }
        lastAlertTick.put(throttleKey, tickCounter);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", companion.companionUsername());
        payload.put("dimension", companion.serverLevel().dimension().location().toString());
        payload.put("position", Map.of(
                "x", round2(companion.getX()),
                "y", round2(companion.getY()),
                "z", round2(companion.getZ())
        ));
        payload.put("health", round2(companion.getHealth()));
        payload.put("max_health", round2(companion.getMaxHealth()));
        payload.put("food_level", companion.getFoodData().getFoodLevel());
        payload.putAll(extra);
        bridgeState.eventQueue().publish(eventType, payload);
    }

    private static Map<String, Object> combine(Map<String, Object> a, Map<String, Object> b) {
        Map<String, Object> out = new LinkedHashMap<>(a);
        out.putAll(b);
        return out;
    }

    private static boolean isEyeBlockSuffocating(SyntheticPlayer companion, ServerLevel level) {
        BlockPos eyePos = BlockPos.containing(companion.getX(), companion.getEyeY(), companion.getZ());
        BlockState eyeState = level.getBlockState(eyePos);
        return eyeState.isSuffocating(level, eyePos);
    }

    private static List<FoodSelector.FoodCandidate> collectFoodCandidates(Inventory inv, SafetyGuard safetyGuard) {
        List<FoodSelector.FoodCandidate> out = new ArrayList<>();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (stack.isEmpty()) {
                continue;
            }
            FoodProperties food = stack.get(DataComponents.FOOD);
            if (food == null) {
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            boolean rare = !safetyGuard.evaluateRareItem(id, stack.getRarity().name(), null).allowed();
            out.add(new FoodSelector.FoodCandidate(
                    i,
                    id,
                    food.nutrition(),
                    food.saturation(),
                    food.canAlwaysEat(),
                    stack.getCount(),
                    rare
            ));
        }
        return out;
    }

    private static int findPotionSlot(Inventory inv, net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> targetEffect, SafetyGuard safetyGuard) {
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (!stack.is(Items.POTION)) {
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (!safetyGuard.evaluateRareItem(id, stack.getRarity().name(), null).allowed()) {
                continue;
            }
            PotionContents contents = stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY);
            for (MobEffectInstance effect : contents.getAllEffects()) {
                if (effect.getEffect().equals(targetEffect)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findTotemSlot(Inventory inv) {
        for (int i = 0; i < inv.items.size(); i++) {
            if (inv.items.get(i).is(Items.TOTEM_OF_UNDYING)) {
                return i;
            }
        }
        return -1;
    }

    private static void equipTotemToOffhand(SyntheticPlayer companion, int totemSlot) {
        Inventory inv = companion.getInventory();
        ItemStack totem = inv.items.get(totemSlot);
        if (!totem.is(Items.TOTEM_OF_UNDYING)) {
            return;
        }
        ItemStack prevOffhand = companion.getItemBySlot(EquipmentSlot.OFFHAND);
        companion.setItemSlot(EquipmentSlot.OFFHAND, totem.copyWithCount(1));
        if (totem.getCount() <= 1) {
            inv.items.set(totemSlot, prevOffhand);
        } else {
            totem.shrink(1);
            if (!prevOffhand.isEmpty() && !inv.add(prevOffhand)) {
                companion.drop(prevOffhand, false);
            }
        }
    }

    private static int moveToHotbar(Inventory inv, int slot) {
        if (slot >= 0 && slot < 9) {
            return slot;
        }
        int targetHotbar = inv.selected;
        ItemStack prev = inv.items.get(targetHotbar);
        inv.items.set(targetHotbar, inv.items.get(slot));
        inv.items.set(slot, prev);
        return targetHotbar;
    }

    @Nullable
    private static BlockPos findNearestSafeSpot(
            ServerLevel level,
            BlockPos origin,
            int radius,
            int minDy,
            int maxDy,
            boolean skipOrigin
    ) {
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) {
                    continue;
                }
                for (int dy = minDy; dy <= maxDy; dy++) {
                    if (skipOrigin && dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    int x = origin.getX() + dx;
                    int y = origin.getY() + dy;
                    int z = origin.getZ() + dz;
                    if (y <= level.getMinBuildHeight() || y + 1 >= level.getMaxBuildHeight()) {
                        continue;
                    }
                    cursor.set(x, y, z);
                    if (!level.isLoaded(cursor)) {
                        continue;
                    }
                    if (!isSafeDryStanding(level, x, y, z)) {
                        continue;
                    }
                    double score = (dx * dx + dz * dz) + Math.abs(dy) * 1.5;
                    if (score < bestScore) {
                        bestScore = score;
                        best = new BlockPos(x, y, z);
                    }
                }
            }
        }
        return best;
    }

    @Nullable
    private static BlockPos findNearestWaterBlock(ServerLevel level, BlockPos origin, int radius) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) {
                    continue;
                }
                for (int dy = -2; dy <= 2; dy++) {
                    cursor.set(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
                    if (!level.isLoaded(cursor)) {
                        continue;
                    }
                    if (level.getFluidState(cursor).is(FluidTags.WATER)) {
                        double d = cursor.distSqr(origin);
                        if (d < bestDistSq) {
                            bestDistSq = d;
                            best = cursor.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    private static boolean isSafeDryStanding(ServerLevel level, int x, int y, int z) {
        BlockPos floorPos = new BlockPos(x, y - 1, z);
        BlockState floor = level.getBlockState(floorPos);
        if (floor.getCollisionShape(level, floorPos).isEmpty() || isHazardBlock(floor)) {
            return false;
        }
        BlockPos feetPos = new BlockPos(x, y, z);
        BlockPos headPos = new BlockPos(x, y + 1, z);
        BlockState feet = level.getBlockState(feetPos);
        BlockState head = level.getBlockState(headPos);
        return feet.getFluidState().isEmpty()
                && head.getFluidState().isEmpty()
                && !isHazardBlock(feet)
                && !isHazardBlock(head)
                && feet.getCollisionShape(level, feetPos).isEmpty()
                && head.getCollisionShape(level, headPos).isEmpty();
    }

    private static boolean isHazardBlock(BlockState state) {
        return state.is(Blocks.LAVA)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.WITHER_ROSE)
                || state.is(Blocks.POWDER_SNOW);
    }

    /**
     * Optional reflection-guarded Spice of Life lookup. Never throws and requires zero third-party
     * mods at compile or runtime. Falls back cleanly to {@link FoodSelector}'s internal tracker.
     */
    private static Set<String> readExternalSolEatenFoods(SyntheticPlayer companion) {
        ModList modList = ModList.get();
        if (modList == null) {
            return Set.of();
        }
        boolean anySolLoaded = false;
        for (String modId : SOL_MOD_IDS) {
            if (modList.isLoaded(modId)) {
                anySolLoaded = true;
                break;
            }
        }
        if (!anySolLoaded) {
            return Set.of();
        }

        Set<String> discovered = new LinkedHashSet<>();
        if (modList.isLoaded("solcarrot")) {
            tryReadSolCarrot(companion, discovered);
        }
        if (modList.isLoaded("solapplepie")) {
            tryReadSolFoodList(companion, "com.tarinoita.solsweetpotato.tracking.FoodList", discovered);
        }
        return discovered.isEmpty() ? Set.of() : discovered;
    }

    private static void tryReadSolCarrot(SyntheticPlayer companion, Set<String> out) {
        tryReadSolFoodList(companion, "com.cazsius.solcarrot.tracking.FoodList", out);
    }

    private static void tryReadSolFoodList(SyntheticPlayer companion, String foodListClassName, Set<String> out) {
        try {
            Class<?> foodListClass = Class.forName(foodListClassName);
            Method getMethod = foodListClass.getMethod("get", net.minecraft.world.entity.player.Player.class);
            Object foodList = getMethod.invoke(null, companion);
            if (foodList == null) {
                return;
            }
            for (String methodName : List.of("getEatenFoods", "getFoods")) {
                try {
                    Method listMethod = foodList.getClass().getMethod(methodName);
                    Object raw = listMethod.invoke(foodList);
                    if (raw instanceof Collection<?> items) {
                        for (Object entry : items) {
                            if (entry instanceof net.minecraft.world.item.Item item) {
                                out.add(BuiltInRegistries.ITEM.getKey(item).toString());
                            } else if (entry instanceof ItemStack stack && !stack.isEmpty()) {
                                out.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                            } else if (entry != null) {
                                out.add(entry.toString());
                            }
                        }
                        break;
                    }
                } catch (NoSuchMethodException ignored) {
                    // Try alternate method name across SoL versions
                }
            }
        } catch (Throwable t) {
            LOGGER.debug("Optional Spice of Life lookup via {} unavailable; using internal food tracker", foodListClassName);
        }
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    public record ReflexTickResult(
            boolean active,
            boolean preempted,
            SurvivalReflexEvaluator.ReflexType type,
            String hudStatus,
            boolean retreating,
            boolean tookMovementControl
    ) {
        public static ReflexTickResult inactive() {
            return new ReflexTickResult(false, false, SurvivalReflexEvaluator.ReflexType.NONE, "", false, false);
        }
    }
}
