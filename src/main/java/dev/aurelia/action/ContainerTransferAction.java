package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.storage.BaseChestIndexer;
import dev.aurelia.storage.ContainerInspector;
import dev.aurelia.storage.ContainerTransferContract;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Wraps {@link ContainerInspector#transfer} as an interruptible 20 TPS {@link CompanionAction}
 * when Muse needs to walk within survival reach ({@code <= 4.5} blocks), and also supports
 * immediate synchronous execution when she is already within reach.
 */
public final class ContainerTransferAction implements CompanionAction {

    private final String id;
    private final BridgeState.ContainerTransferRequest request;
    private final WorldMemoryStore memoryStore;
    private boolean navigating = false;

    public ContainerTransferAction(
            String id,
            BridgeState.ContainerTransferRequest request,
            WorldMemoryStore memoryStore
    ) {
        this.id = id;
        this.request = request;
        this.memoryStore = memoryStore;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "container_transfer";
    }

    @Override
    public String statusLabel() {
        return "transferring";
    }

    /**
     * Executes immediately when Muse is already within survival reach (or if validation/safety denies
     * without requiring movement). Emits {@code container_transferred} on success.
     */
    @Nullable
    public static Map<String, Object> tryExecuteImmediate(
            SyntheticPlayer companion,
            BridgeState.ContainerTransferRequest request,
            SafetyGuard safetyGuard,
            WorldMemoryStore memoryStore,
            EventQueue eventQueue
    ) {
        String companionDim = companion.serverLevel().dimension().location().toString();
        String targetDim = request.dimension() == null || request.dimension().isBlank()
                ? companionDim
                : (request.dimension().contains(":")
                        ? request.dimension().trim().toLowerCase(java.util.Locale.ROOT)
                        : "minecraft:" + request.dimension().trim().toLowerCase(java.util.Locale.ROOT));
        if (!targetDim.equals(companionDim)) {
            return ContainerInspector.transfer(companion, request, safetyGuard, memoryStore);
        }

        ServerLevel level = companion.serverLevel();
        BlockPos pos = new BlockPos(request.pos().x(), request.pos().y(), request.pos().z());
        if (!level.isLoaded(pos)) {
            return ContainerInspector.transfer(companion, request, safetyGuard, memoryStore);
        }

        BlockState state = level.getBlockState(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        SafetyGuard.SafetyDecision claim = safetyGuard.evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                targetDim,
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                blockId,
                level.getBlockEntity(pos) != null,
                request.confirmationId()
        );
        if (!claim.allowed()) {
            return ContainerInspector.transfer(companion, request, safetyGuard, memoryStore);
        }

        BaseChestIndexer.CanonicalContainer canonical = BaseChestIndexer.resolveCanonical(level, pos);
        double distance = companion.getEyePosition().distanceTo(Vec3.atCenterOf(canonical.primaryPos()));
        if (distance > ContainerInspector.SURVIVAL_REACH) {
            return null; // Caller should start ContainerTransferAction for async reach navigation.
        }

        Map<String, Object> result = ContainerInspector.transfer(companion, request, safetyGuard, memoryStore);
        if (Boolean.TRUE.equals(result.get("ok"))) {
            eventQueue.publish("container_transferred", result);
        }
        return result;
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();
        BlockPos targetPos = new BlockPos(request.pos().x(), request.pos().y(), request.pos().z());
        if (!level.isLoaded(targetPos)) {
            int reqCount = request.count() != null ? Math.max(0, request.count()) : 0;
            Map<String, Object> fail = ContainerTransferContract.errorResponse(
                    "chunk_not_loaded",
                    "Target container at (" + targetPos.toShortString() + ") is not loaded",
                    reqCount
            );
            return ActionTickResult.failed("chunk_not_loaded", String.valueOf(fail.get("message")), fail);
        }

        BlockState state = level.getBlockState(targetPos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        SafetyGuard.SafetyDecision claim = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                level.dimension().location().toString(),
                targetPos.getX(),
                targetPos.getY(),
                targetPos.getZ(),
                blockId,
                level.getBlockEntity(targetPos) != null,
                request.confirmationId()
        );
        if (!claim.allowed()) {
            int reqCount = request.count() != null ? Math.max(0, request.count()) : 0;
            Map<String, Object> fail = ContainerTransferContract.errorResponse(claim.code(), claim.reason(), reqCount);
            fail.put("hard_denied", claim.hardDenied());
            return ActionTickResult.failed(claim.code(), claim.reason(), fail);
        }

        BaseChestIndexer.CanonicalContainer canonical = BaseChestIndexer.resolveCanonical(level, targetPos);
        Vec3 center = Vec3.atCenterOf(canonical.primaryPos());
        if (companion.getEyePosition().distanceTo(center) > ContainerInspector.SURVIVAL_REACH) {
            if (!navigating) {
                ctx.locomotion().setTarget(center, 3.0, false, true, true, request.confirmationId());
                navigating = true;
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(center) > ContainerInspector.SURVIVAL_REACH) {
                    String errCode = outcome.errorCode() != null ? outcome.errorCode() : "container_unreachable";
                    String errMsg = outcome.message() != null ? outcome.message() : "Could not reach container at " + targetPos.toShortString();
                    int reqCount = request.count() != null ? Math.max(0, request.count()) : 0;
                    Map<String, Object> fail = ContainerTransferContract.errorResponse(errCode, errMsg, reqCount);
                    return ActionTickResult.failed(errCode, errMsg, fail);
                }
            }
            return ActionTickResult.running();
        }

        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }
        LocomotionController.facePoint(companion, center);

        Map<String, Object> result = ContainerInspector.transfer(companion, request, ctx.safetyGuard(), memoryStore);
        if (Boolean.TRUE.equals(result.get("ok"))) {
            return ActionTickResult.completed(result);
        }
        String code = result.get("code") instanceof String s ? s : "transfer_failed";
        String msg = result.get("message") instanceof String s ? s : "Container transfer failed";
        return ActionTickResult.failed(code, msg, result);
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("direction", request.direction());
        map.put("x", request.pos().x());
        map.put("y", request.pos().y());
        map.put("z", request.pos().z());
        if (request.itemId() != null) {
            map.put("item_id", request.itemId());
        }
        if (request.count() != null) {
            map.put("count", request.count());
        }
        return map;
    }

    @Override
    public Map<String, Object> progress(ActionContext ctx) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("phase", navigating ? "navigating" : "transferring");
        map.put("direction", request.direction());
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
}
