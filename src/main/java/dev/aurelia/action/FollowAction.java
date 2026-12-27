package dev.aurelia.action;

import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.locomotion.WorldScanner;
import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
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
    private static final int REPLAN_COOLDOWN_TICKS = 40;
    private static final double REPLAN_RESET_MOVE_SQ = 1.5 * 1.5;

    private final String id;
    @Nullable
    private final String playerQuery;
    @Nullable
    private final Integer entityId;
    private final double minDistance;
    private final double maxDistance;
    private final boolean destructive;
    private final boolean allowFlight;

    private boolean moving = false;
    private String currentStatus = "following";
    private int replanCooldownTicks = 0;
    @Nullable
    private Vec3 lastFailedTargetPos;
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
        this.id = id;
        this.playerQuery = playerQuery;
        this.entityId = entityId;
        this.minDistance = Math.max(1.0, minDistance);
        this.maxDistance = Math.max(this.minDistance + 0.5, maxDistance);
        this.destructive = destructive;
        this.allowFlight = allowFlight;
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
        replanCooldownTicks = 0;
        lastFailedTargetPos = null;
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
                currentStatus = "riding";
                LocomotionController.facePoint(companion, target.getEyePosition());
                return ActionTickResult.running();
            }
            if (WorldScanner.hasFreeSeat(boat)) {
                if (companion.distanceToSqr(boat) <= BOAT_BOARD_REACH_SQ) {
                    ctx.locomotion().stop(companion);
                    moving = false;
                    if (companion.startRiding(boat, false)) {
                        currentStatus = "riding";
                        return ActionTickResult.running();
                    }
                } else {
                    driveToward(ctx, boat.position(), 2.2);
                    return ActionTickResult.running();
                }
            }
        } else if (companion.isPassenger()) {
            // Target dismounted or is on foot -> dismount to continue following
            companion.stopRiding();
        }

        double dist = companion.position().distanceTo(target.position());
        if (replanCooldownTicks > 0) {
            boolean targetMoved = lastFailedTargetPos != null
                    && target.position().distanceToSqr(lastFailedTargetPos) >= REPLAN_RESET_MOVE_SQ;
            if (targetMoved) {
                replanCooldownTicks = 0;
                lastFailedTargetPos = null;
            } else {
                replanCooldownTicks--;
                currentStatus = "following";
                LocomotionController.facePoint(companion, target.getEyePosition());
                return ActionTickResult.running();
            }
        }
        if (dist > maxDistance) {
            driveToward(ctx, target.position(), minDistance);
        } else if (moving) {
            if (dist <= minDistance) {
                ctx.locomotion().stop(companion);
                moving = false;
                currentStatus = "following";
                LocomotionController.facePoint(companion, target.getEyePosition());
            } else {
                driveToward(ctx, target.position(), minDistance);
            }
        } else {
            currentStatus = "following";
            LocomotionController.facePoint(companion, target.getEyePosition());
        }

        return ActionTickResult.running();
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
        driveToward(ctx, portalCenter, 0.75);
        currentStatus = "following";
        return ActionTickResult.running();
    }

    private void driveToward(ActionContext ctx, Vec3 dest, double tol) {
        if (!moving) {
            ctx.locomotion().setTarget(dest, tol, destructive, allowFlight, true, null);
            moving = true;
        } else {
            ctx.locomotion().updateGoal(dest);
        }
        LocomotionController.TickOutcome outcome = ctx.locomotion().tick(ctx.companion());
        if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
            moving = false;
            replanCooldownTicks = 0;
            lastFailedTargetPos = null;
            currentStatus = "following";
        } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
            // Back off briefly so stuck situations do not flicker flight status or spam A*
            moving = false;
            replanCooldownTicks = REPLAN_COOLDOWN_TICKS;
            lastFailedTargetPos = dest;
            currentStatus = "following";
        } else {
            currentStatus = ctx.locomotion().isFlying() ? "flying" : "following";
        }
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
        map.put("allow_flight", allowFlight);
        return map;
    }
}
