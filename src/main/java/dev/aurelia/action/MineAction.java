package dev.aurelia.action;

import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes {@code POST /action/mine}: validates {@link SafetyGuard}, navigates within survival reach
 * ({@code <= 4.5} blocks), selects the best matching tool, breaks blocks using authentic survival
 * break-time progression ({@link BlockState#getDestroyProgress}) + {@code ServerPlayerGameMode#destroyBlock},
 * and briefly waits to collect nearby drops.
 */
public final class MineAction implements CompanionAction {

    public static final int MAX_TARGETS = 16;
    private static final double SURVIVAL_REACH = 4.5;
    private static final int DROP_COLLECT_TICKS = 6;

    private final String id;
    private final List<BlockPos> targets;
    private final boolean requireTool;
    @Nullable
    private final String confirmationId;

    private final List<Map<String, Object>> minedBlocks = new ArrayList<>();
    private int currentIndex = 0;
    private boolean navigating = false;
    private boolean breaking = false;
    private float breakProgress = 0.0f;
    private int collectCooldown = 0;
    @Nullable
    private BlockPos activeCrackPos;

    public MineAction(
            String id,
            List<BlockPos> targets,
            boolean requireTool,
            @Nullable String confirmationId
    ) {
        this.id = id;
        this.targets = List.copyOf(targets);
        this.requireTool = requireTool;
        this.confirmationId = confirmationId;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "mine";
    }

    @Override
    public String statusLabel() {
        return "mining";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();

        if (collectCooldown > 0) {
            collectCooldown--;
            if (collectCooldown == 0 && currentIndex >= targets.size()) {
                return ActionTickResult.completed(Map.of(
                        "mined_count", minedBlocks.size(),
                        "mined_blocks", List.copyOf(minedBlocks)
                ));
            }
            return ActionTickResult.running();
        }

        if (currentIndex >= targets.size()) {
            return ActionTickResult.completed(Map.of(
                    "mined_count", minedBlocks.size(),
                    "mined_blocks", List.copyOf(minedBlocks)
            ));
        }

        BlockPos targetPos = targets.get(currentIndex);
        if (!level.isLoaded(targetPos)) {
            return ActionTickResult.failed("chunk_unloaded", "Target block is in an unloaded chunk", blockInfo(targetPos, null));
        }

        BlockState state = level.getBlockState(targetPos);
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            clearCrack(companion);
            currentIndex++;
            navigating = false;
            breaking = false;
            return ActionTickResult.running();
        }

        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();

        // 1. Validate SafetyGuard before mining or approaching
        SafetyGuard.SafetyDecision decision = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.BREAK,
                level.dimension().location().toString(),
                targetPos.getX(),
                targetPos.getY(),
                targetPos.getZ(),
                blockId,
                level.getBlockEntity(targetPos) != null,
                confirmationId
        );
        if (!decision.allowed()) {
            clearCrack(companion);
            Map<String, Object> details = blockInfo(targetPos, blockId);
            details.put("hard_denied", decision.hardDenied());
            details.put("requires_confirmation", decision.requiresConfirmation());
            details.put("scope", SafetyGuard.blockScopeKey(
                    level.dimension().location().toString(), targetPos.getX(), targetPos.getY(), targetPos.getZ()
            ));
            return ActionTickResult.failed(decision.code(), decision.reason(), details);
        }

        // 2. Check block is breakable in survival
        float hardness = state.getDestroySpeed(level, targetPos);
        if (hardness < 0.0f) {
            return ActionTickResult.failed("unbreakable_block", "Block " + blockId + " is unbreakable", blockInfo(targetPos, blockId));
        }

        // 3. Navigate within survival reach (<= 4.5 blocks from eyes to block center)
        Vec3 blockCenter = Vec3.atCenterOf(targetPos);
        double distToEye = companion.getEyePosition().distanceTo(blockCenter);
        if (distToEye > SURVIVAL_REACH) {
            clearCrack(companion);
            breaking = false;
            if (!navigating) {
                ctx.locomotion().setTarget(blockCenter, 3.2, false, true, true, confirmationId);
                navigating = true;
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(blockCenter) > SURVIVAL_REACH) {
                    return ActionTickResult.failed(
                            outcome.errorCode() != null ? outcome.errorCode() : "target_unreachable",
                            outcome.message() != null ? outcome.message() : "Could not reach block to mine",
                            blockInfo(targetPos, blockId)
                    );
                }
            }
            return ActionTickResult.running();
        }

        // 4. Stop moving, select best tool, and tick authentic survival break progress
        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }
        companion.zza = 0.0f;
        companion.xxa = 0.0f;
        companion.setJumping(false);
        LocomotionController.facePoint(companion, blockCenter);

        boolean hasCorrectTool = LocomotionController.selectBestToolForBlock(companion, state);
        if (requireTool && !hasCorrectTool) {
            return ActionTickResult.failed(
                    "missing_required_tool",
                    "No appropriate tool available in inventory to harvest " + blockId,
                    blockInfo(targetPos, blockId)
            );
        }

        if (!breaking || !targetPos.equals(activeCrackPos)) {
            clearCrack(companion);
            breaking = true;
            activeCrackPos = targetPos;
            breakProgress = 0.0f;
        }

        float progressPerTick = state.getDestroyProgress(companion, level, targetPos);
        if (progressPerTick <= 0.0f) {
            clearCrack(companion);
            return ActionTickResult.failed("cannot_break", "Unable to make break progress on " + blockId, blockInfo(targetPos, blockId));
        }

        breakProgress += progressPerTick;
        companion.swing(InteractionHand.MAIN_HAND);
        int stage = Math.min(9, (int) (breakProgress * 10.0f));
        level.destroyBlockProgress(companion.getId(), targetPos, stage);

        if (breakProgress >= 1.0f) {
            boolean destroyed = companion.gameMode.destroyBlock(targetPos);
            clearCrack(companion);
            breaking = false;
            if (!destroyed) {
                return ActionTickResult.failed("destroy_failed", "Server rejected breaking " + blockId, blockInfo(targetPos, blockId));
            }
            minedBlocks.add(blockInfo(targetPos, blockId));
            currentIndex++;
            collectCooldown = DROP_COLLECT_TICKS;
        }

        return ActionTickResult.running();
    }

    @Override
    public void onCancel(ActionContext ctx) {
        clearCrack(ctx.companion());
        ctx.locomotion().stop(ctx.companion());
    }

    private void clearCrack(@Nullable SyntheticPlayer companion) {
        if (activeCrackPos != null && companion != null) {
            companion.serverLevel().destroyBlockProgress(companion.getId(), activeCrackPos, -1);
        }
        activeCrackPos = null;
        breakProgress = 0.0f;
    }

    private static Map<String, Object> blockInfo(BlockPos pos, @Nullable String blockId) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("x", pos.getX());
        map.put("y", pos.getY());
        map.put("z", pos.getZ());
        if (blockId != null) {
            map.put("block_id", blockId);
        }
        return map;
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("target_count", targets.size());
        map.put("mined_count", minedBlocks.size());
        map.put("require_tool", requireTool);
        return map;
    }
}
