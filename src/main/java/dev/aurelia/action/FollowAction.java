package dev.aurelia.action;

import dev.aurelia.locomotion.FlightMode;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.locomotion.PursuitPolicy;
import dev.aurelia.locomotion.WorldScanner;
import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Executes {@code POST /action/follow}: continuously tracks a player or entity with dynamic
 * replanning, automatic shared-boat boarding when the target rides a multi-seat boat, and
 * portal following when the target changes dimension.
 */
public final class FollowAction implements CompanionAction {

    private static final int PORTAL_SEARCH_RADIUS = 24;
    private static final double BOAT_BOARD_REACH_SQ = 4.2 * 4.2;
    static final int MAX_CONSECUTIVE_FAILURES = 3;
    static final int REPLAN_COOLDOWN_TICKS = 40;
    static final double REPLAN_RESET_MOVE_SQ = 1.5 * 1.5;

    private final String id;
    @Nullable
    private final String playerQuery;
    @Nullable
    private final Integer entityId;
    private final double minDistance;
    private final double maxDistance;
    private final boolean destructive;
    private final FlightMode flightMode;

    private boolean moving = false;
    private String currentStatus = "following";
    private int ownerAirborneTicks = 0;
    @Nullable
    private Vec3 lastTargetPos;
    private double smoothedTargetSpeed = 0.0;
    private final StuckStreakTracker stuckTracker = new StuckStreakTracker(
            MAX_CONSECUTIVE_FAILURES, REPLAN_COOLDOWN_TICKS, REPLAN_RESET_MOVE_SQ
    );
    private double lastTargetDistance = -1.0;
    @Nullable
    private BlockPos portalTarget;

    public FollowAction(
            String id,
            @Nullable String playerQuery,
            @Nullable Integer entityId,
            double minDistance,
            double maxDistance,
            boolean destructive,
            boolean allowFlight
    ) {
        this(id, playerQuery, entityId, minDistance, maxDistance, destructive,
                allowFlight ? FlightMode.AUTO : FlightMode.GROUND_ONLY);
    }

    public FollowAction(
            String id,
            @Nullable String playerQuery,
            @Nullable Integer entityId,
            double minDistance,
            double maxDistance,
            boolean destructive,
            FlightMode flightMode
    ) {
        this.id = id;
        this.playerQuery = playerQuery;
        this.entityId = entityId;
        this.minDistance = Math.max(1.0, minDistance);
        this.maxDistance = Math.max(this.minDistance + 0.5, maxDistance);
        this.destructive = destructive;
        this.flightMode = flightMode != null ? flightMode : FlightMode.AUTO;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "follow";
    }

    @Override
    public String statusLabel() {
        return currentStatus;
    }

    @Override
    public boolean isResumableAfterCombat() {
        return true;
    }

    @Override
    public void onCombatPause(ActionContext ctx) {
        ctx.locomotion().stop(ctx.companion());
        moving = false;
        stuckTracker.reset();
        portalTarget = null;
        currentStatus = "following";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        Entity target = resolveTarget(companion, ctx.server());
        if (target == null || !target.isAlive() || target.isRemoved()) {
            return ActionTickResult.failed("target_not_found", "Follow target is no longer present or online", summary());
        }

        // Cross-dimension follow via nearby Nether/End portal
        if (target.level() != companion.serverLevel()) {
            return tickPortalFollow(ctx, companion);
        }
        portalTarget = null;

        // Boat sharing: if target is riding a boat with an open seat, board it!
        Entity targetVehicle = target.getVehicle();
        if (targetVehicle instanceof Boat boat) {
            if (companion.getVehicle() == boat) {
                if (moving) {
                    ctx.locomotion().stop(companion);
                    moving = false;
                }
                stuckTracker.reset();
                currentStatus = "riding";
                LocomotionController.facePoint(companion, target.getEyePosition());
                return ActionTickResult.running();
            }
            if (WorldScanner.hasFreeSeat(boat)) {
                if (companion.distanceToSqr(boat) <= BOAT_BOARD_REACH_SQ) {
                    ctx.locomotion().stop(companion);
                    moving = false;
                    if (companion.startRiding(boat, false)) {
                        stuckTracker.reset();
                        currentStatus = "riding";
                        return ActionTickResult.running();
                    }
                } else {
                    ActionTickResult fail = driveToward(ctx, boat.position(), 2.2);
                    return fail != null ? fail : ActionTickResult.running();
                }
            }
        } else if (companion.isPassenger()) {
            // Target dismounted or is on foot -> dismount to continue following
            companion.stopRiding();
        }

        double dist = companion.position().distanceTo(target.position());
        lastTargetDistance = dist;
        Vec3 curTargetPos = target.position();
        if (lastTargetPos != null) {
            double stepMove = curTargetPos.distanceTo(lastTargetPos);
            smoothedTargetSpeed = smoothedTargetSpeed * 0.65 + stepMove * 0.35;
        }
        lastTargetPos = curTargetPos;
        boolean targetMoving = smoothedTargetSpeed > 0.055;
        boolean ownerFlying = detectTargetFlying(target);
        FlightMode effectiveFlightMode = FlightMode.effectiveForFollow(
                flightMode, ownerFlying, dist, target.getY() - companion.getY());
        if (stuckTracker.tickCooldown(target.getX(), target.getY(), target.getZ())) {
            currentStatus = "following";
            LocomotionController.facePoint(companion, target.getEyePosition());
            return ActionTickResult.running();
        }
        if (PursuitPolicy.shouldPursue(moving, dist, minDistance, maxDistance, targetMoving)) {
            ActionTickResult fail = driveToward(ctx, curTargetPos, minDistance, effectiveFlightMode);
            if (fail != null) {
                return fail;
            }
        } else {
            if (moving) {
                ctx.locomotion().stop(companion);
                moving = false;
            }
            if (ownerFlying && effectiveFlightMode.allowsFlight() && !companion.onGround()) {
                ctx.locomotion().holdAirborneHover(companion);
                currentStatus = "flying";
            } else {
                currentStatus = "following";
            }
            stuckTracker.reset();
            LocomotionController.facePoint(companion, target.getEyePosition());
        }

        return ActionTickResult.running();
    }

    private boolean detectTargetFlying(Entity target) {
        if (target.isPassenger() || target.onGround() || target.isInWater()
                || (target instanceof LivingEntity living && living.onClimbable())) {
            ownerAirborneTicks = 0;
            return false;
        }
        if (target instanceof ServerPlayer sp && (sp.getAbilities().flying || sp.isFallFlying())) {
            ownerAirborneTicks++;
            return true;
        }
        ownerAirborneTicks++;
        // Catch modded jetpack flight where ServerPlayer.abilities.flying stays false
        ServerLevel level = target.level() instanceof ServerLevel sl ? sl : null;
        if (level != null) {
            BlockPos below1 = target.blockPosition().below(1);
            BlockPos below2 = target.blockPosition().below(2);
            boolean clearBelow = level.isLoaded(below1) && level.isLoaded(below2)
                    && level.getBlockState(below1).getCollisionShape(level, below1).isEmpty()
                    && level.getBlockState(below2).getCollisionShape(level, below2).isEmpty();
            if (clearBelow) {
                return true;
            }
        }
        return ownerAirborneTicks >= 10;
    }

    private ActionTickResult tickPortalFollow(ActionContext ctx, SyntheticPlayer companion) {
        if (portalTarget == null || !isPortalBlock(companion.serverLevel().getBlockState(portalTarget))) {
            portalTarget = findNearestPortal(companion.serverLevel(), companion.blockPosition(), PORTAL_SEARCH_RADIUS);
        }
        if (portalTarget == null) {
            return ActionTickResult.failed(
                    "target_different_dimension",
                    "Follow target moved to another dimension and no portal was found within " + PORTAL_SEARCH_RADIUS + " blocks",
                    summary()
            );
        }
        Vec3 portalCenter = Vec3.atBottomCenterOf(portalTarget);
        lastTargetDistance = companion.position().distanceTo(portalCenter);
        ActionTickResult fail = driveToward(ctx, portalCenter, 0.75, flightMode);
        if (fail != null) {
            return fail;
        }
        currentStatus = "following";
        return ActionTickResult.running();
    }

    @Nullable
    private ActionTickResult driveToward(ActionContext ctx, Vec3 dest, double tol) {
        return driveToward(ctx, dest, tol, flightMode);
    }

    @Nullable
    private ActionTickResult driveToward(ActionContext ctx, Vec3 dest, double tol, FlightMode activeMode) {
        if (!moving) {
            if (stuckTracker.consecutiveFailures() == 0) {
                ctx.locomotion().setTarget(dest, tol, destructive, activeMode, true, null);
            } else {
                ctx.locomotion().retryPursuit(dest, tol, destructive, activeMode);
            }
            moving = true;
        } else {
            ctx.locomotion().setFlightMode(activeMode);
            ctx.locomotion().updateGoal(dest);
        }
        LocomotionController.TickOutcome outcome = ctx.locomotion().tickPursuit(ctx.companion());
        double distToDest = round2(ctx.companion().position().distanceTo(dest));
        if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
            moving = false;
            stuckTracker.reset();
            currentStatus = "following";
            return null;
        }
        if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
            moving = false;
            String code = outcome.errorCode() != null ? outcome.errorCode() : "follow_stuck";
            String reason = outcome.message() != null ? outcome.message() : "Failed to move toward follow target";
            boolean terminalEnclosure = "trapped_in_enclosure".equals(code);
            StuckDecision decision = terminalEnclosure
                    ? new StuckDecision(false, MAX_CONSECUTIVE_FAILURES)
                    : stuckTracker.recordFailure(dest.x, dest.y, dest.z, code, reason);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("consecutive_failures", decision.consecutiveFailures());
            details.put("max_consecutive_failures", MAX_CONSECUTIVE_FAILURES);
            details.put("target_distance", distToDest);
            details.put("target_position", Map.of("x", round2(dest.x), "y", round2(dest.y), "z", round2(dest.z)));
            details.put("will_retry", decision.willRetry());
            if (outcome.blockage() != null) {
                details.put("blockage", outcome.blockage().toMap());
            }
            ctx.emitStuck(code, reason, details);
            if (!decision.willRetry()) {
                Map<String, Object> failDetails = new LinkedHashMap<>(summary());
                failDetails.putAll(details);
                return ActionTickResult.failed(code, reason, failDetails);
            }
            currentStatus = "following";
            return null;
        }

        // Consume routine internal replans silently (live counters remain inspectable in /world/state).
        ctx.locomotion().consumeReplanEvent();
        currentStatus = ctx.locomotion().isFlying() ? "flying" : "following";
        return null;
    }

    @Nullable
    private Entity resolveTarget(SyntheticPlayer companion, MinecraftServer server) {
        if (entityId != null) {
            Entity direct = companion.serverLevel().getEntity(entityId);
            if (direct != null) {
                return direct;
            }
            for (ServerLevel level : server.getAllLevels()) {
                Entity found = level.getEntity(entityId);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }

        if (playerQuery != null && !playerQuery.isBlank()) {
            String trimmed = playerQuery.trim();
            try {
                UUID parsed = UUID.fromString(trimmed);
                ServerPlayer byUuid = server.getPlayerList().getPlayer(parsed);
                if (byUuid != null && byUuid != companion) {
                    return byUuid;
                }
            } catch (IllegalArgumentException ignored) {
                // Not a UUID; match by username below
            }
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                if (sp != companion && sp.getGameProfile().getName().equalsIgnoreCase(trimmed)) {
                    return sp;
                }
            }
        }
        return null;
    }

    @Nullable
    private static BlockPos findNearestPortal(ServerLevel level, BlockPos origin, int radius) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        int minY = Math.max(level.getMinBuildHeight(), origin.getY() - 8);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, origin.getY() + 8);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) {
                    continue;
                }
                int x = origin.getX() + dx;
                int z = origin.getZ() + dz;
                cursor.set(x, origin.getY(), z);
                if (!level.isLoaded(cursor)) {
                    continue;
                }
                for (int y = minY; y <= maxY; y++) {
                    cursor.set(x, y, z);
                    if (isPortalBlock(level.getBlockState(cursor))) {
                        double dSq = cursor.distSqr(origin);
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq;
                            best = cursor.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    private static boolean isPortalBlock(BlockState state) {
        return state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL);
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        if (playerQuery != null) {
            map.put("player", playerQuery);
        }
        if (entityId != null) {
            map.put("entity_id", entityId);
        }
        map.put("min_distance", minDistance);
        map.put("max_distance", maxDistance);
        map.put("destructive", destructive);
        map.put("allow_flight", flightMode.allowsFlight());
        map.put("flight_mode", flightMode.wireName());
        return map;
    }

    @Override
    public Map<String, Object> progress(ActionContext ctx) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("stuck", stuckTracker.isStuck());
        map.put("consecutive_failures", stuckTracker.consecutiveFailures());
        map.put("max_consecutive_failures", MAX_CONSECUTIVE_FAILURES);
        map.put("replan_cooldown_ticks", stuckTracker.cooldownTicks());
        if (lastTargetDistance >= 0.0) {
            map.put("target_distance", round2(lastTargetDistance));
        }
        double distRemaining = ctx.locomotion().distanceToGoal(ctx.companion());
        if (distRemaining >= 0.0) {
            map.put("distance_remaining", round2(distRemaining));
        }
        map.put("step_index", ctx.locomotion().stepIndex());
        map.put("path_length", ctx.locomotion().pathLength());
        map.put("replans", ctx.locomotion().replans());
        if (stuckTracker.lastErrorCode() != null) {
            map.put("last_error_code", stuckTracker.lastErrorCode());
        }
        if (stuckTracker.lastErrorReason() != null) {
            map.put("last_error_reason", stuckTracker.lastErrorReason());
        }
        return map;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    record StuckDecision(boolean willRetry, int consecutiveFailures) {
    }

    /**
     * Pure-Java tracker for {@code FollowAction} locomotion failure streaks and cooldowns.
     * Escalates to terminal failure after {@code maxFailures} consecutive unrecovered failures
     * without meaningful target movement ({@code >= resetMoveSq}).
     */
    static final class StuckStreakTracker {

        private final int maxFailures;
        private final int cooldownDurationTicks;
        private final double resetMoveSq;

        private int consecutiveFailures = 0;
        private int cooldownTicks = 0;
        private boolean hasLastFailedPos = false;
        private double lastFailedX;
        private double lastFailedY;
        private double lastFailedZ;
        private boolean stuck = false;
        @Nullable
        private String lastErrorCode;
        @Nullable
        private String lastErrorReason;

        StuckStreakTracker(int maxFailures, int cooldownDurationTicks, double resetMoveSq) {
            this.maxFailures = Math.max(1, maxFailures);
            this.cooldownDurationTicks = Math.max(0, cooldownDurationTicks);
            this.resetMoveSq = Math.max(0.0, resetMoveSq);
        }

        void reset() {
            consecutiveFailures = 0;
            cooldownTicks = 0;
            hasLastFailedPos = false;
            stuck = false;
            lastErrorCode = null;
            lastErrorReason = null;
        }

        boolean tickCooldown(double targetX, double targetY, double targetZ) {
            if (cooldownTicks <= 0) {
                return false;
            }
            if (movedFromLastFailure(targetX, targetY, targetZ)) {
                reset();
                return false;
            }
            cooldownTicks--;
            return true;
        }

        StuckDecision recordFailure(double destX, double destY, double destZ, String code, String reason) {
            if (movedFromLastFailure(destX, destY, destZ)) {
                consecutiveFailures = 0;
            }
            consecutiveFailures++;
            hasLastFailedPos = true;
            lastFailedX = destX;
            lastFailedY = destY;
            lastFailedZ = destZ;
            stuck = true;
            lastErrorCode = code;
            lastErrorReason = reason;

            boolean willRetry = consecutiveFailures < maxFailures;
            cooldownTicks = willRetry ? cooldownDurationTicks : 0;
            return new StuckDecision(willRetry, consecutiveFailures);
        }

        void markReplan(String code, String reason) {
            stuck = true;
            lastErrorCode = code;
            lastErrorReason = reason;
        }

        private boolean movedFromLastFailure(double x, double y, double z) {
            if (!hasLastFailedPos) {
                return false;
            }
            double dx = x - lastFailedX;
            double dy = y - lastFailedY;
            double dz = z - lastFailedZ;
            return (dx * dx + dy * dy + dz * dz) >= resetMoveSq;
        }

        int consecutiveFailures() {
            return consecutiveFailures;
        }

        int cooldownTicks() {
            return cooldownTicks;
        }

        boolean isStuck() {
            return stuck;
        }

        @Nullable
        String lastErrorCode() {
            return lastErrorCode;
        }

        @Nullable
        String lastErrorReason() {
            return lastErrorReason;
        }
    }
}
