package dev.aurelia.action;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.adapter.ftb.FtbUltimineSupport;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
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
 * and actively navigates to collect reachable {@link ItemEntity} drops when {@code collect_drops} is enabled.
 */
public final class MineAction implements CompanionAction {

    public static final int MAX_TARGETS = 16;
    private static final double SURVIVAL_REACH = 4.5;
    private static final int MAX_REACH_RETRIES = 4;
    private static final int DROP_COLLECT_TICKS = 6;
    static final double DROP_SCAN_RADIUS = 6.0;
    static final int MAX_TICKS_PER_DROP = 60;
    static final int MAX_TOTAL_DROP_TICKS = 120;
    private static final short INFINITE_PICKUP_DELAY = 32767;

    private final String id;
    private final List<BlockPos> targets;
    private final boolean requireTool;
    private final boolean collectDrops;
    @Nullable
    private final String confirmationId;
    private final boolean ultimine;
    @Nullable
    private final String ultimineShape;
    @Nullable
    private final Direction direction;
    @Nullable
    private final AdapterRegistry adapterRegistry;

    private final List<Map<String, Object>> minedBlocks = new ArrayList<>();
    private final List<BlockPos> minedPositions = new ArrayList<>();
    private int currentIndex = 0;
    private int ultiminePrevalidatedIndex = -1;
    private boolean ultimineUsed = false;
    @Nullable
    private String resolvedUltimineShape;
    private boolean navigating = false;
    private boolean breaking = false;
    private int reachRetries = 0;
    private float breakProgress = 0.0f;
    private int collectCooldown = 0;
    private boolean collectingDrops = false;
    @Nullable
    private BoundedDropCollector dropCollector;
    @Nullable
    private BlockPos activeCrackPos;

    public MineAction(
            String id,
            List<BlockPos> targets,
            boolean requireTool,
            @Nullable String confirmationId
    ) {
        this(id, targets, requireTool, true, confirmationId, false, null, null, null);
    }

    public MineAction(
            String id,
            List<BlockPos> targets,
            boolean requireTool,
            boolean collectDrops,
            @Nullable String confirmationId
    ) {
        this(id, targets, requireTool, collectDrops, confirmationId, false, null, null, null);
    }

    public MineAction(
            String id,
            List<BlockPos> targets,
            boolean requireTool,
            boolean collectDrops,
            @Nullable String confirmationId,
            boolean ultimine,
            @Nullable String ultimineShape,
            @Nullable Direction direction,
            @Nullable AdapterRegistry adapterRegistry
    ) {
        this.id = id;
        this.targets = List.copyOf(targets);
        this.requireTool = requireTool;
        this.collectDrops = collectDrops;
        this.confirmationId = confirmationId;
        this.ultimine = ultimine;
        this.ultimineShape = ultimineShape != null && !ultimineShape.isBlank() ? ultimineShape : null;
        this.direction = direction;
        this.adapterRegistry = adapterRegistry;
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
        return collectingDrops ? "collecting" : "mining";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();

        if (collectingDrops && dropCollector != null) {
            boolean done = dropCollector.tick(ctx, companion, level, confirmationId);
            if (done) {
                return buildCompletedResult(dropCollector.totalTicks());
            }
            return ActionTickResult.running();
        }

        if (ultimine && (adapterRegistry == null || !adapterRegistry.hasUltimineAccess())) {
            clearCrack(companion);
            return ActionTickResult.failed(
                    FtbUltimineSupport.CODE_NOT_LOADED,
                    "FTB Ultimine is not available (mod ftbultimine is not loaded).",
                    Map.of("ultimine", true)
            );
        }

        if (collectCooldown > 0) {
            collectCooldown--;
            if (collectCooldown == 0 && currentIndex >= targets.size()) {
                return finishMiningOrCollect(ctx, companion, level);
            }
            return ActionTickResult.running();
        }

        if (currentIndex >= targets.size()) {
            return finishMiningOrCollect(ctx, companion, level);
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
        if (distToEye > SURVIVAL_REACH || !hasMiningAccess(companion, blockCenter, targetPos)) {
            clearCrack(companion);
            breaking = false;
            if (reachRetries >= MAX_REACH_RETRIES) {
                ctx.locomotion().stop(companion);
                return navigationFailure(ctx, companion, "out_of_reach",
                        "Block remains outside survival reach or line of sight after retries",
                        targetPos, blockId, blockCenter);
            }
            if (!navigating) {
                ctx.locomotion().setReachTarget(
                        blockCenter,
                        0.35,
                        feet -> {
                            Vec3 eye = new Vec3(feet.x, feet.y + companion.getEyeHeight(), feet.z);
                            return eye.distanceTo(blockCenter) <= SURVIVAL_REACH
                                    && LocomotionController.hasInteractionAccess(
                                    companion, eye, blockCenter, targetPos, null);
                        },
                        confirmationId,
                        true
                );
                navigating = true;
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(blockCenter) > SURVIVAL_REACH
                        || !hasMiningAccess(companion, blockCenter, targetPos)) {
                    reachRetries++;
                    if (reachRetries >= MAX_REACH_RETRIES) {
                        ctx.locomotion().stop(companion);
                        return navigationFailure(ctx, companion, "out_of_reach",
                                "Arrived near block but eye reach or interaction ray is still blocked",
                                targetPos, blockId, blockCenter);
                    }
                }
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(blockCenter) > SURVIVAL_REACH
                        || !hasMiningAccess(companion, blockCenter, targetPos)) {
                    String code = "trapped_in_enclosure".equals(outcome.errorCode())
                            ? "trapped_in_enclosure"
                            : (outcome.errorCode() != null ? outcome.errorCode() : "target_unreachable");
                    String reason = outcome.message() != null
                            ? outcome.message()
                            : "Could not reach block to mine";
                    if (!"trapped_in_enclosure".equals(code) && !"out_of_reach".equals(code)) {
                        code = "target_unreachable";
                    }
                    return navigationFailure(ctx, companion, code, reason, targetPos, blockId, blockCenter);
                }
            }
            return ActionTickResult.running();
        }

        // 4. Stop moving, select best tool, and tick authentic survival break progress
        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }
        if (companion.getEyePosition().distanceTo(blockCenter) > SURVIVAL_REACH) {
            return navigationFailure(ctx, companion, "out_of_reach",
                    "Block moved outside survival reach", targetPos, blockId, blockCenter);
        }
        companion.zza = 0.0f;
        companion.xxa = 0.0f;
        companion.setJumping(false);
        Vec3 aimPoint = (ultimine && direction != null)
                ? blockCenter.add(direction.getStepX() * 0.5, direction.getStepY() * 0.5, direction.getStepZ() * 0.5)
                : blockCenter;
        LocomotionController.facePoint(companion, aimPoint);

        boolean hasCorrectTool = LocomotionController.selectBestToolForBlock(companion, state);
        if (requireTool && !hasCorrectTool) {
            return ActionTickResult.failed(
                    "missing_required_tool",
                    "No appropriate tool available in inventory to harvest " + blockId,
                    blockInfo(targetPos, blockId)
            );
        }

        if (ultimine && ultiminePrevalidatedIndex != currentIndex) {
            MuseModAdapter.UltimineExecutionResult preview = adapterRegistry.previewUltimineBreak(
                    companion, targetPos, ultimineShape, direction, confirmationId
            );
            if (!preview.ok()) {
                clearCrack(companion);
                breaking = false;
                return ActionTickResult.failed(preview.code(), preview.message(), preview.details());
            }
            ultiminePrevalidatedIndex = currentIndex;
            resolvedUltimineShape = preview.shape();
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
            if (ultimine) {
                LocomotionController.facePoint(companion, aimPoint);
                MuseModAdapter.UltimineExecutionResult exec = adapterRegistry.executeUltimineBreak(
                        companion, targetPos, ultimineShape, direction, confirmationId
                );
                clearCrack(companion);
                breaking = false;
                if (!exec.ok()) {
                    return ActionTickResult.failed(exec.code(), exec.message(), exec.details());
                }
                ultimineUsed = true;
                resolvedUltimineShape = exec.shape();
                for (MuseModAdapter.UltimineBlockEntry entry : exec.affectedBlocks()) {
                    minedBlocks.add(blockInfo(entry.pos(), entry.blockId()));
                    minedPositions.add(entry.pos().immutable());
                }
            } else {
                boolean destroyed = companion.gameMode.destroyBlock(targetPos);
                clearCrack(companion);
                breaking = false;
                if (!destroyed) {
                    return ActionTickResult.failed("destroy_failed", "Server rejected breaking " + blockId, blockInfo(targetPos, blockId));
                }
                minedBlocks.add(blockInfo(targetPos, blockId));
                minedPositions.add(targetPos.immutable());
            }
            currentIndex++;
            collectCooldown = DROP_COLLECT_TICKS;
        }

        return ActionTickResult.running();
    }

    private ActionTickResult finishMiningOrCollect(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        if (collectDrops && !minedPositions.isEmpty()) {
            int maxDropTicks = ultimine
                    ? FtbUltimineSupport.scaledMaxTotalDropTicks(minedPositions.size(), MAX_TOTAL_DROP_TICKS)
                    : MAX_TOTAL_DROP_TICKS;
            dropCollector = new BoundedDropCollector(minedPositions, maxDropTicks);
            collectingDrops = true;
            if (!dropCollector.tick(ctx, companion, level, confirmationId)) {
                return ActionTickResult.running();
            }
            return buildCompletedResult(dropCollector.totalTicks());
        }
        return buildCompletedResult(0);
    }

    private ActionTickResult buildCompletedResult(int dropCollectTicks) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("mined_count", minedBlocks.size());
        details.put("mined_blocks", List.copyOf(minedBlocks));
        details.put("collect_drops", collectDrops);
        if (ultimineUsed) {
            details.put("ultimine_used", true);
            details.put("ultimine_shape", resolvedUltimineShape != null
                    ? resolvedUltimineShape
                    : FtbUltimineSupport.normalizeShapeQuery(ultimineShape));
        }
        if (dropCollectTicks > 0) {
            details.put("drop_collect_ticks", dropCollectTicks);
        }
        if (dropCollector != null && dropCollector.skippedDropsCount() > 0) {
            details.put("skipped_unreachable_drops", dropCollector.skippedDropsCount());
        }
        return ActionTickResult.completed(details);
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

    private static boolean hasMiningAccess(SyntheticPlayer companion, Vec3 blockCenter, BlockPos targetPos) {
        return LocomotionController.hasInteractionAccess(
                companion, companion.getEyePosition(), blockCenter, targetPos, null);
    }

    private static ActionTickResult navigationFailure(
            ActionContext ctx,
            SyntheticPlayer companion,
            String code,
            String reason,
            BlockPos targetPos,
            @Nullable String blockId,
            Vec3 aimPoint
    ) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("ok", false);
        details.put("error", code);
        details.put("reason", reason);
        details.put("target_pos", Map.of("x", targetPos.getX(), "y", targetPos.getY(), "z", targetPos.getZ()));
        details.put("distance", Math.round(companion.getEyePosition().distanceTo(aimPoint) * 100.0) / 100.0);
        details.put("max_reach", SURVIVAL_REACH);
        try {
            details.put("blockage", LocomotionController.summarizeTargetBlockage(
                    companion, targetPos, ctx.safetyGuard(), null, reason
            ).toMap());
        } catch (Throwable ignored) {
            details.put("blockage", null);
        }
        details.put("x", targetPos.getX());
        details.put("y", targetPos.getY());
        details.put("z", targetPos.getZ());
        if (blockId != null) {
            details.put("block_id", blockId);
        }
        return ActionTickResult.failed(code, reason, details);
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("target_count", targets.size());
        map.put("mined_count", minedBlocks.size());
        map.put("require_tool", requireTool);
        map.put("collect_drops", collectDrops);
        if (ultimine) {
            map.put("ultimine", true);
            map.put("ultimine_shape", resolvedUltimineShape != null
                    ? resolvedUltimineShape
                    : FtbUltimineSupport.normalizeShapeQuery(ultimineShape));
            if (direction != null) {
                map.put("direction", direction.getName());
            }
        }
        return map;
    }

    @Override
    public Map<String, Object> progress(ActionContext ctx) {
        Map<String, Object> map = new LinkedHashMap<>();
        String phase = collectingDrops ? "collecting_drops"
                : breaking ? "breaking"
                : navigating ? "navigating"
                : collectCooldown > 0 ? "cooldown"
                : "idle";
        map.put("phase", phase);
        map.put("mined_count", minedBlocks.size());
        map.put("target_count", targets.size());
        map.put("current_index", currentIndex);
        if (breaking) {
            map.put("break_progress", Math.round(Math.min(1.0f, breakProgress) * 100.0) / 100.0);
        }
        if (collectingDrops && dropCollector != null) {
            map.put("skipped_drops", dropCollector.skippedDropsCount());
        }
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

    /**
     * Bounded post-mining / post-kill / post-harvest {@link ItemEntity} collector shared by
     * {@link MineAction}, {@link InteractAction}, and {@link AttackAction}. Scans within
     * {@value #DROP_SCAN_RADIUS} blocks of anchor positions, skips lava/fire hazards and
     * infinite-pickup-delay items, exits early when inventory is full, and enforces
     * {@code <= 60} ticks per drop and a configurable total tick cap (default {@value #MAX_TOTAL_DROP_TICKS}).
     */
    static final class BoundedDropCollector {

        private final List<BlockPos> anchors;
        private final DropCollectionTracker tracker;
        private boolean navigating;

        BoundedDropCollector(List<BlockPos> anchors) {
            this(anchors, MAX_TOTAL_DROP_TICKS);
        }

        BoundedDropCollector(List<BlockPos> anchors, int maxTotalTicks) {
            this.anchors = List.copyOf(anchors);
            this.tracker = new DropCollectionTracker(MAX_TICKS_PER_DROP, maxTotalTicks);
        }

        int totalTicks() {
            return tracker.totalTicks();
        }

        int skippedDropsCount() {
            return tracker.skippedDropsCount();
        }

        /**
         * Advances drop collection by one tick.
         *
         * @return {@code true} when collection is finished (no more reachable drops, inventory full, or timeout)
         */
        boolean tick(ActionContext ctx, SyntheticPlayer companion, ServerLevel level, @Nullable String confirmationId) {
            if (anchors.isEmpty() || !tracker.beginTick()) {
                stopNav(ctx, companion);
                return true;
            }

            ItemEntity target = findNearestCollectibleDrop(companion, level);
            if (target == null) {
                stopNav(ctx, companion);
                return true;
            }

            Integer previousTargetId = tracker.currentDropEntityId();
            if (previousTargetId == null || previousTargetId != target.getId()) {
                stopNav(ctx, companion);
            }
            if (tracker.recordTarget(target.getId())) {
                stopNav(ctx, companion);
                return false;
            }

            double dist = companion.distanceTo(target);
            if (dist <= 1.2) {
                stopNav(ctx, companion);
                return false;
            }

            if (!navigating) {
                ctx.locomotion().setTarget(target.position(), 0.9, false, false, true, confirmationId);
                navigating = true;
            } else {
                ctx.locomotion().updateGoal(target.position());
            }

            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
                if (companion.distanceTo(target) > 1.2) {
                    if (tracker.recordArrivedOutsidePickup()) {
                        stopNav(ctx, companion);
                    }
                }
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                tracker.recordNavigationFailed();
                stopNav(ctx, companion);
            }
            return false;
        }

        private void stopNav(ActionContext ctx, SyntheticPlayer companion) {
            if (navigating) {
                ctx.locomotion().stop(companion);
                navigating = false;
            }
        }

        @Nullable
        private ItemEntity findNearestCollectibleDrop(SyntheticPlayer companion, ServerLevel level) {
            Inventory inv = companion.getInventory();
            ItemEntity best = null;
            double bestDistSqr = Double.MAX_VALUE;
            double radiusSqr = DROP_SCAN_RADIUS * DROP_SCAN_RADIUS;

            for (BlockPos anchor : anchors) {
                AABB box = new AABB(anchor).inflate(DROP_SCAN_RADIUS);
                List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, box, item -> {
                    if (tracker.isSkipped(item.getId())) {
                        return false;
                    }
                    if (item.isRemoved() || !item.isAlive()) {
                        return false;
                    }
                    if (item.getItem().isEmpty()) {
                        return false;
                    }
                    if (Vec3.atCenterOf(anchor).distanceToSqr(item.position()) > radiusSqr) {
                        return false;
                    }
                    if (isHazardousDropPosition(level, item)) {
                        return false;
                    }
                    if (hasInfinitePickupDelay(item)) {
                        return false;
                    }
                    return canInventoryAccept(inv, item.getItem());
                });
                for (ItemEntity item : items) {
                    double d2 = companion.distanceToSqr(item);
                    if (d2 < bestDistSqr) {
                        bestDistSqr = d2;
                        best = item;
                    }
                }
            }
            return best;
        }

        private static boolean isHazardousDropPosition(ServerLevel level, ItemEntity item) {
            if (item.isInLava()) {
                return true;
            }
            BlockPos pos = item.blockPosition();
            BlockState state = level.getBlockState(pos);
            return state.getFluidState().is(FluidTags.LAVA)
                    || state.is(Blocks.LAVA)
                    || state.is(Blocks.FIRE)
                    || state.is(Blocks.SOUL_FIRE);
        }

        private static boolean hasInfinitePickupDelay(ItemEntity item) {
            if (!item.hasPickUpDelay()) {
                return false;
            }
            CompoundTag tag = new CompoundTag();
            item.addAdditionalSaveData(tag);
            return tag.getShort("PickupDelay") >= INFINITE_PICKUP_DELAY;
        }

        private static boolean canInventoryAccept(Inventory inv, ItemStack incoming) {
            for (ItemStack slotStack : inv.items) {
                if (slotStack.isEmpty()) {
                    return true;
                }
                if (ItemStack.isSameItemSameComponents(slotStack, incoming)
                        && slotStack.getCount() < slotStack.getMaxStackSize()) {
                    return true;
                }
            }
            return false;
        }
    }
}
