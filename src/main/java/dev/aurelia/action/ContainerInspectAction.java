package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.locomotion.PathGrid;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.storage.BaseChestIndexer;
import dev.aurelia.storage.ContainerAccessResolver;
import dev.aurelia.storage.ContainerInspector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Interruptible, idempotent 20 TPS action that navigates Muse to an accessible exposed face of a
 * container and automatically executes {@link ContainerInspector#inspectInReach} upon arrival,
 * emitting {@code container_inspected} (when an {@link EventQueue} is attached) and returning the
 * inspection payload in {@code action_completed.details}.
 */
public final class ContainerInspectAction implements CompanionAction {

    private static final double STAND_ARRIVAL_TOLERANCE = 1.2;

    private final String id;
    private final ContainerInspectState state;
    private final BlockPos primaryPos;
    @Nullable
    private final BlockPos secondaryPos;
    private final WorldMemoryStore memoryStore;
    private final UpgradeUiProvider.Registry upgradeUiRegistry;
    @Nullable
    private final EventQueue eventQueue;

    private boolean navigating = false;

    public ContainerInspectAction(
            String id,
            String dimension,
            BlockPos primaryPos,
            @Nullable BlockPos secondaryPos,
            String blockId,
            BridgeState.ContainerInspectRequest initialRequest,
            ContainerAccessResolver.AccessTarget accessTarget,
            WorldMemoryStore memoryStore,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            @Nullable EventQueue eventQueue
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.primaryPos = Objects.requireNonNull(primaryPos, "primaryPos").immutable();
        this.secondaryPos = secondaryPos != null ? secondaryPos.immutable() : null;
        this.state = new ContainerInspectState(
                id,
                dimension,
                new PathGrid.NodePos(this.primaryPos.getX(), this.primaryPos.getY(), this.primaryPos.getZ()),
                this.secondaryPos != null
                        ? new PathGrid.NodePos(this.secondaryPos.getX(), this.secondaryPos.getY(), this.secondaryPos.getZ())
                        : null,
                blockId,
                initialRequest,
                accessTarget
        );
        this.memoryStore = memoryStore;
        this.upgradeUiRegistry = upgradeUiRegistry;
        this.eventQueue = eventQueue;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "container_inspect";
    }

    @Override
    public String statusLabel() {
        return "inspecting";
    }

    public String dimension() {
        return state.dimension();
    }

    public BlockPos primaryPos() {
        return primaryPos;
    }

    @Nullable
    public BlockPos secondaryPos() {
        return secondaryPos;
    }

    public ContainerAccessResolver.AccessTarget accessTarget() {
        return state.accessTarget();
    }

    public BridgeState.ContainerInspectRequest latestRequest() {
        return state.latestRequest();
    }

    /**
     * Pure-Java idempotency predicate: returns {@code true} when {@code targetDimension} and
     * {@code canonicalPrimaryPos} refer to the same canonical container as this active action.
     */
    public boolean matchesCanonicalTarget(@Nullable String targetDimension, @Nullable BlockPos canonicalPrimaryPos) {
        if (canonicalPrimaryPos == null) {
            return false;
        }
        return state.matchesCanonicalTarget(
                targetDimension,
                new PathGrid.NodePos(canonicalPrimaryPos.getX(), canonicalPrimaryPos.getY(), canonicalPrimaryPos.getZ())
        );
    }

    /**
     * Refreshes mutable request fields (e.g. {@code probe_item}, {@code probe_inventory_slot},
     * {@code side}, {@code confirmation_id}) without interrupting or resetting ongoing navigation.
     */
    public void refreshRequest(BridgeState.ContainerInspectRequest updated) {
        state.refreshRequest(updated);
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();
        String currentDim = ContainerInspectState.normalizeDimension(level.dimension().location().toString());
        BridgeState.ContainerInspectRequest request = state.latestRequest();

        if (!state.dimension().equals(currentDim)) {
            Map<String, Object> fail = errorMap("wrong_dimension",
                    "Companion is in " + currentDim + " but target container is in " + state.dimension());
            return ActionTickResult.failed("wrong_dimension", String.valueOf(fail.get("message")), fail);
        }

        if (!level.isLoaded(primaryPos)) {
            Map<String, Object> fail = errorMap("chunk_not_loaded",
                    "Target container at (" + primaryPos.toShortString() + ") is not loaded");
            return ActionTickResult.failed("chunk_not_loaded", String.valueOf(fail.get("message")), fail);
        }

        BlockState state = level.getBlockState(primaryPos);
        String liveBlockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        SafetyGuard.SafetyDecision claim = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                currentDim,
                primaryPos.getX(),
                primaryPos.getY(),
                primaryPos.getZ(),
                liveBlockId,
                level.getBlockEntity(primaryPos) != null,
                request.confirmationId()
        );
        if (!claim.allowed()) {
            Map<String, Object> fail = errorMap(claim.code(), claim.reason());
            fail.put("hard_denied", claim.hardDenied());
            return ActionTickResult.failed(claim.code(), claim.reason(), fail);
        }

        BaseChestIndexer.CanonicalContainer canonical = BaseChestIndexer.resolveCanonical(level, primaryPos);
        PathGrid grid = LocomotionController.createPathGrid(level, ctx.safetyGuard(), request.confirmationId());
        ContainerAccessResolver.Face preferredFace = ContainerAccessResolver.Face.fromName(request.side());
        ContainerAccessResolver.Face blockFacing = ContainerInspector.resolveBlockFacing(level.getBlockState(canonical.primaryPos()));
        Vec3 eyeVec = companion.getEyePosition();
        ContainerAccessResolver.Point3 eye = new ContainerAccessResolver.Point3(eyeVec.x, eyeVec.y, eyeVec.z);
        ContainerAccessResolver.Point3 feet = new ContainerAccessResolver.Point3(companion.getX(), companion.getY(), companion.getZ());
        PathGrid.NodePos primaryNode = new PathGrid.NodePos(canonical.primaryPos().getX(), canonical.primaryPos().getY(), canonical.primaryPos().getZ());
        PathGrid.NodePos secondaryNode = canonical.secondaryPos() != null
                ? new PathGrid.NodePos(canonical.secondaryPos().getX(), canonical.secondaryPos().getY(), canonical.secondaryPos().getZ())
                : null;

        ContainerAccessResolver.AccessTarget directAccess = ContainerAccessResolver.findDirectAccessFromEye(
                grid, primaryNode, secondaryNode, eye, preferredFace, blockFacing, ContainerInspector.SURVIVAL_REACH
        );
        ContainerAccessResolver.AccessTarget resolved = directAccess != null
                ? directAccess
                : ContainerAccessResolver.resolve(
                        grid, primaryNode, secondaryNode, eye, feet, preferredFace, blockFacing, ContainerInspector.SURVIVAL_REACH
                );
        this.state.updateAccessTarget(resolved);

        boolean accessibleNow = directAccess != null
                || (!resolved.exposed() && eye.distanceTo(resolved.hitPoint()) <= ContainerInspector.SURVIVAL_REACH);

        if (!accessibleNow) {
            ContainerAccessResolver.Point3 standPt = resolved.standCenterPoint();
            Vec3 standGoal = new Vec3(standPt.x(), standPt.y(), standPt.z());
            if (!navigating) {
                ctx.locomotion().setTarget(standGoal, STAND_ARRIVAL_TOLERANCE, false, true, true, request.confirmationId());
                navigating = true;
            } else {
                ctx.locomotion().updateGoal(standGoal);
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                Vec3 postEyeVec = companion.getEyePosition();
                ContainerAccessResolver.Point3 postEye = new ContainerAccessResolver.Point3(postEyeVec.x, postEyeVec.y, postEyeVec.z);
                ContainerAccessResolver.AccessTarget postDirect = ContainerAccessResolver.findDirectAccessFromEye(
                        grid, primaryNode, secondaryNode, postEye, preferredFace, blockFacing, ContainerInspector.SURVIVAL_REACH
                );
                boolean postAccessible = postDirect != null
                        || (!resolved.exposed() && postEye.distanceTo(resolved.hitPoint()) <= ContainerInspector.SURVIVAL_REACH);
                if (!postAccessible) {
                    String errCode = outcome.errorCode() != null ? outcome.errorCode() : "container_unreachable";
                    String errMsg = outcome.message() != null
                            ? outcome.message()
                            : "Could not reach accessible face of container at " + primaryPos.toShortString();
                    Map<String, Object> fail = errorMap(errCode, errMsg);
                    fail.put("target_face", resolved.faceName());
                    fail.put("stand_pos", nodePosMap(resolved.standPos()));
                    ctx.emitStuck(errCode, errMsg, fail);
                    return ActionTickResult.failed(errCode, errMsg, fail);
                }
                if (postDirect != null) {
                    this.state.updateAccessTarget(postDirect);
                }
            }
            return ActionTickResult.running();
        }

        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }
        ContainerAccessResolver.AccessTarget accessTarget = this.state.accessTarget();
        ContainerAccessResolver.Point3 hit = accessTarget.hitPoint();
        LocomotionController.facePoint(companion, new Vec3(hit.x(), hit.y(), hit.z()));

        Map<String, Object> result = ContainerInspector.inspectInReach(
                companion,
                request,
                ctx.safetyGuard(),
                memoryStore,
                upgradeUiRegistry,
                accessTarget
        );
        if (Boolean.TRUE.equals(result.get("ok"))) {
            result.put("action_id", id);
            result.putIfAbsent("target_face", accessTarget.faceName());
            result.putIfAbsent("stand_pos", nodePosMap(accessTarget.standPos()));
            if (eventQueue != null) {
                eventQueue.publish("container_inspected", new LinkedHashMap<>(result));
            }
            return ActionTickResult.completed(result);
        }
        String code = result.get("code") instanceof String s ? s : "inspect_failed";
        String msg = result.get("message") instanceof String s ? s : "Container inspection failed";
        return ActionTickResult.failed(code, msg, result);
    }

    @Override
    public Map<String, Object> summary() {
        return state.summary();
    }

    @Override
    public Map<String, Object> progress(ActionContext ctx) {
        ContainerAccessResolver.AccessTarget accessTarget = state.accessTarget();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("phase", navigating ? "navigating" : "inspecting");
        map.put("target_face", accessTarget.faceName());
        map.put("stand_pos", nodePosMap(accessTarget.standPos()));
        if (navigating) {
            double distRemaining = ctx.locomotion().distanceToGoal(ctx.companion());
            if (distRemaining >= 0.0) {
                map.put("distance_remaining", Math.round(distRemaining * 100.0) / 100.0);
            }
            map.put("step_index", ctx.locomotion().stepIndex());
            map.put("path_length", ctx.locomotion().pathLength());
            map.put("replans", ctx.locomotion().replans());
        }
        return map;
    }

    private static Map<String, Object> nodePosMap(PathGrid.NodePos pos) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("x", pos.x());
        map.put("y", pos.y());
        map.put("z", pos.z());
        return map;
    }

    private static Map<String, Object> errorMap(String code, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", false);
        map.put("code", code);
        map.put("message", message);
        return map;
    }
}
