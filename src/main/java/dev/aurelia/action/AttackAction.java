package dev.aurelia.action;

import dev.aurelia.combat.CombatController;
import dev.aurelia.combat.CombatTactics;
import dev.aurelia.combat.GearEvaluator;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Executes {@code POST /action/attack} inside {@link ActionRunner} (yielding automatically
 * to {@code SurvivalReflexController} and hostile {@code CombatController}). Enforces
 * {@link SafetyGuard#evaluateEntityAttack}, equips optimal melee gear via {@link CombatController}
 * / {@link GearEvaluator}, applies {@link CombatTactics} jump-reach and cooldown timing, and
 * optionally collects nearby drops after a kill.
 */
public final class AttackAction implements CompanionAction {

    public static final double DEFAULT_RADIUS = 16.0;
    public static final double MIN_RADIUS = 1.0;
    public static final double MAX_RADIUS = 32.0;
    private static final float MIN_ATTACK_COOLDOWN_SCALE = 0.9f;

    private final String id;
    @Nullable
    private final Integer requestedEntityId;
    @Nullable
    private final String requestedEntityType;
    private final double radius;
    private final String mode;
    private final boolean collectDrops;
    @Nullable
    private final String confirmationId;

    @Nullable
    private Integer lockedEntityId;
    @Nullable
    private String lockedEntityType;
    @Nullable
    private Vec3 lastTargetPos;
    private boolean navigating;
    private int hitsLanded;
    private boolean targetEngaged;
    private boolean collectingDrops;
    @Nullable
    private MineAction.BoundedDropCollector dropCollector;

    public AttackAction(
            String id,
            @Nullable Integer entityId,
            @Nullable String entityType,
            double radius,
            @Nullable String mode,
            boolean collectDrops,
            @Nullable String confirmationId
    ) {
        this.id = id;
        this.requestedEntityId = entityId;
        this.requestedEntityType = entityType == null || entityType.isBlank()
                ? null
                : normalizeEntityType(entityType);
        this.radius = Math.clamp(radius, MIN_RADIUS, MAX_RADIUS);
        this.mode = (mode == null || mode.isBlank()) ? "kill" : mode.trim().toLowerCase(Locale.ROOT);
        this.collectDrops = collectDrops;
        this.confirmationId = confirmationId;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "attack";
    }

    @Override
    public String statusLabel() {
        return collectingDrops ? "collecting" : "attacking";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();

        if (collectingDrops && dropCollector != null) {
            boolean done = dropCollector.tick(ctx, companion, level, confirmationId);
            if (done) {
                return ActionTickResult.completed(resultDetails(true, dropCollector.totalTicks()));
            }
            return ActionTickResult.running();
        }

        // Resolve or re-acquire locked target
        Entity target = resolveTarget(companion, level);
        if (target == null) {
            if (targetEngaged && "kill".equals(mode)) {
                return finishKill(ctx, companion, level);
            }
            return ActionTickResult.failed("entity_not_found", "Target entity not found within radius " + radius, summary());
        }

        if (!target.isAlive() || target.isRemoved()) {
            if (targetEngaged && "kill".equals(mode)) {
                return finishKill(ctx, companion, level);
            }
            return ActionTickResult.failed("entity_not_found", "Target entity is no longer alive", summary());
        }

        String dim = level.dimension().location().toString();
        String entityTypeId = BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString();
        lockedEntityId = target.getId();
        lockedEntityType = entityTypeId;
        lastTargetPos = target.position();

        // Enforce SafetyGuard entity protections before approaching or striking
        BlockPos pos = target.blockPosition();
        boolean isPlayerOrSelf = target instanceof Player || target.getId() == companion.getId();
        boolean isTamedOrOwned = (target instanceof TamableAnimal ta && ta.isTame())
                || (target instanceof AbstractHorse h && h.isTamed())
                || (target instanceof OwnableEntity oe && oe.getOwnerUUID() != null);
        boolean isVillagerOrTrader = target instanceof Villager || target instanceof WanderingTrader;
        boolean isPlayerCreatedGolem = target instanceof IronGolem ig && ig.isPlayerCreated();
        boolean hasCustomName = target.hasCustomName();

        SafetyGuard.SafetyDecision safety = ctx.safetyGuard().evaluateEntityAttack(
                dim,
                pos.getX(), pos.getY(), pos.getZ(),
                target.getId(),
                entityTypeId,
                isPlayerOrSelf,
                isTamedOrOwned,
                isVillagerOrTrader,
                isPlayerCreatedGolem,
                hasCustomName,
                confirmationId
        );
        if (!safety.allowed()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("entity_id", target.getId());
            details.put("entity_type", entityTypeId);
            details.put("hard_denied", safety.hardDenied());
            details.put("requires_confirmation", safety.requiresConfirmation());
            if (safety.requiresConfirmation()) {
                details.put("scope", SafetyGuard.entityScopeKey(dim, target.getId()));
            }
            return ActionTickResult.failed(safety.code(), safety.reason(), details);
        }

        if (!(target instanceof LivingEntity living)) {
            return ActionTickResult.failed("invalid_target", "Entity #" + target.getId() + " is not attackable", summary());
        }

        // Equip best melee weapon via GearEvaluator
        CombatController.equipBestMelee(companion, GearEvaluator.TargetType.GENERIC);

        double dist = companion.distanceTo(living);
        double dx = living.getX() - companion.getX();
        double dz = living.getZ() - companion.getZ();
        double horizDist = Math.hypot(dx, dz);
        double deltaY = living.getY() - companion.getY();
        boolean hasLos = companion.hasLineOfSight(living);

        if (dist > CombatTactics.MELEE_REACH || !hasLos) {
            if (!navigating) {
                ctx.locomotion().setTarget(living.position(), 2.2, false, true, true, confirmationId);
                navigating = true;
            } else {
                ctx.locomotion().updateGoal(living.position());
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.distanceTo(living) > CombatTactics.MELEE_REACH || !companion.hasLineOfSight(living)) {
                    return ActionTickResult.failed(
                            outcome.errorCode() != null ? outcome.errorCode() : "target_unreachable",
                            outcome.message() != null ? outcome.message() : "Could not reach target entity",
                            summary()
                    );
                }
            }
            return ActionTickResult.running();
        }

        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }

        LocomotionController.facePoint(companion, living.getEyePosition());
        companion.zza = dist > 2.2 ? 0.6f : 0.0f;
        companion.xxa = 0.0f;
        boolean jumpForReach = CombatTactics.shouldJumpForMeleeReach(horizDist, deltaY, companion.onGround());
        companion.setJumping((companion.horizontalCollision && companion.onGround()) || companion.isInWater() || jumpForReach);

        if (companion.getAttackStrengthScale(0.5f) >= MIN_ATTACK_COOLDOWN_SCALE) {
            companion.attack(living);
            companion.swing(InteractionHand.MAIN_HAND);
            companion.resetAttackStrengthTicker();
            hitsLanded++;
            targetEngaged = true;
            lastTargetPos = living.position();

            if ("hit".equals(mode)) {
                companion.zza = 0.0f;
                companion.setJumping(false);
                return ActionTickResult.completed(resultDetails(!living.isAlive(), 0));
            }
            if (!living.isAlive() || living.isRemoved()) {
                companion.zza = 0.0f;
                companion.setJumping(false);
                return finishKill(ctx, companion, level);
            }
        }

        return ActionTickResult.running();
    }

    @Override
    public void onCancel(ActionContext ctx) {
        ctx.locomotion().stop(ctx.companion());
        ctx.companion().zza = 0.0f;
        ctx.companion().xxa = 0.0f;
        ctx.companion().setJumping(false);
    }

    private ActionTickResult finishKill(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        if (collectDrops && lastTargetPos != null) {
            dropCollector = new MineAction.BoundedDropCollector(List.of(BlockPos.containing(lastTargetPos)));
            collectingDrops = true;
            boolean done = dropCollector.tick(ctx, companion, level, confirmationId);
            if (!done) {
                return ActionTickResult.running();
            }
            return ActionTickResult.completed(resultDetails(true, dropCollector.totalTicks()));
        }
        return ActionTickResult.completed(resultDetails(true, 0));
    }

    @Nullable
    private Entity resolveTarget(SyntheticPlayer companion, ServerLevel level) {
        if (lockedEntityId != null) {
            return level.getEntity(lockedEntityId);
        }
        if (requestedEntityId != null) {
            return level.getEntity(requestedEntityId);
        }
        if (requestedEntityType == null) {
            return null;
        }
        AABB box = companion.getBoundingBox().inflate(radius);
        List<LivingEntity> candidates = level.getEntitiesOfClass(LivingEntity.class, box, e ->
                e.getId() != companion.getId()
                        && e.isAlive()
                        && !e.isRemoved()
                        && companion.distanceTo(e) <= radius
                        && BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString().equals(requestedEntityType)
        );
        return candidates.stream()
                .min(Comparator.comparingDouble(companion::distanceToSqr))
                .orElse(null);
    }

    private Map<String, Object> resultDetails(boolean killed, int dropCollectTicks) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (lockedEntityId != null) {
            map.put("entity_id", lockedEntityId);
        }
        if (lockedEntityType != null) {
            map.put("entity_type", lockedEntityType);
        }
        map.put("mode", mode);
        map.put("hits_landed", hitsLanded);
        map.put("killed", killed);
        map.put("collect_drops", collectDrops);
        if (dropCollectTicks > 0) {
            map.put("drop_collect_ticks", dropCollectTicks);
        }
        if (dropCollector != null && dropCollector.skippedDropsCount() > 0) {
            map.put("skipped_unreachable_drops", dropCollector.skippedDropsCount());
        }
        return map;
    }

    private static String normalizeEntityType(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.contains(":") ? lower : "minecraft:" + lower;
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        if (requestedEntityId != null) {
            map.put("entity_id", requestedEntityId);
        }
        if (requestedEntityType != null) {
            map.put("entity_type", requestedEntityType);
        }
        map.put("radius", radius);
        map.put("mode", mode);
        map.put("collect_drops", collectDrops);
        map.put("hits_landed", hitsLanded);
        return map;
    }
}
