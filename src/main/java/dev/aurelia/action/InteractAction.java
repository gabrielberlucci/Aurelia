package dev.aurelia.action;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.adapter.ftb.FtbUltimineSupport;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes {@code POST /action/interact} on a target block or entity within survival reach
 * ({@code <= 4.5} blocks), gated by {@link SafetyGuard} for claim protection and rare items.
 * Supports optional FTB Ultimine area right-click ({@code ultimine: true}) and post-harvest
 * drop collection.
 */
public final class InteractAction implements CompanionAction {

    private static final double SURVIVAL_REACH = 4.5;
    private static final int MAX_REACH_RETRIES = 4;

    private final String id;
    @Nullable
    private final BlockPos blockTarget;
    private final Direction face;
    @Nullable
    private final Integer entityId;
    private final InteractionHand hand;
    private final boolean sneak;
    @Nullable
    private final String confirmationId;
    private final boolean ultimine;
    @Nullable
    private final String ultimineShape;
    private final boolean collectDrops;
    @Nullable
    private final AdapterRegistry adapterRegistry;
    @Nullable
    private final BridgeState.Vec3Input hitOffset;

    private boolean navigating = false;
    private boolean collectingDrops = false;
    private int reachRetries = 0;
    @Nullable
    private MineAction.BoundedDropCollector dropCollector;
    @Nullable
    private Map<String, Object> pendingUltimineDetails;

    public InteractAction(
            String id,
            @Nullable BlockPos blockTarget,
            Direction face,
            @Nullable Integer entityId,
            InteractionHand hand,
            boolean sneak,
            @Nullable String confirmationId
    ) {
        this(id, blockTarget, face, entityId, hand, sneak, confirmationId, false, null, false, null);
    }

    public InteractAction(
            String id,
            @Nullable BlockPos blockTarget,
            Direction face,
            @Nullable Integer entityId,
            InteractionHand hand,
            boolean sneak,
            @Nullable String confirmationId,
            boolean ultimine,
            @Nullable String ultimineShape,
            boolean collectDrops,
            @Nullable AdapterRegistry adapterRegistry
    ) {
        this(id, blockTarget, face, entityId, hand, sneak, confirmationId, ultimine, ultimineShape, collectDrops, adapterRegistry, null);
    }

    public InteractAction(
            String id,
            @Nullable BlockPos blockTarget,
            Direction face,
            @Nullable Integer entityId,
            InteractionHand hand,
            boolean sneak,
            @Nullable String confirmationId,
            boolean ultimine,
            @Nullable String ultimineShape,
            boolean collectDrops,
            @Nullable AdapterRegistry adapterRegistry,
            @Nullable BridgeState.Vec3Input hitOffset
    ) {
        this.id = id;
        this.blockTarget = blockTarget;
        this.face = face != null ? face : Direction.UP;
        this.entityId = entityId;
        this.hand = hand != null ? hand : InteractionHand.MAIN_HAND;
        this.sneak = sneak;
        this.confirmationId = confirmationId;
        this.ultimine = ultimine;
        this.ultimineShape = ultimineShape != null && !ultimineShape.isBlank() ? ultimineShape : null;
        this.collectDrops = collectDrops;
        this.adapterRegistry = adapterRegistry;
        this.hitOffset = hitOffset;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "interact";
    }

    @Override
    public String statusLabel() {
        return collectingDrops ? "collecting" : "interacting";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();

        if (collectingDrops && dropCollector != null) {
            boolean done = dropCollector.tick(ctx, companion, level, confirmationId);
            if (done) {
                Map<String, Object> details = new LinkedHashMap<>(
                        pendingUltimineDetails != null ? pendingUltimineDetails : Map.of()
                );
                if (dropCollector.totalTicks() > 0) {
                    details.put("drop_collect_ticks", dropCollector.totalTicks());
                }
                if (dropCollector.skippedDropsCount() > 0) {
                    details.put("skipped_unreachable_drops", dropCollector.skippedDropsCount());
                }
                return ActionTickResult.completed(details);
            }
            return ActionTickResult.running();
        }

        if (entityId != null) {
            if (ultimine) {
                return ActionTickResult.failed(
                        FtbUltimineSupport.CODE_REQUIRES_BLOCK_TARGET,
                        "FTB Ultimine right-click requires a block target, not an entity.",
                        summary()
                );
            }
            return tickEntityInteract(ctx, companion, level);
        }

        if (ultimine && (adapterRegistry == null || !adapterRegistry.hasUltimineAccess())) {
            return ActionTickResult.failed(
                    FtbUltimineSupport.CODE_NOT_LOADED,
                    "FTB Ultimine is not available (mod ftbultimine is not loaded).",
                    summary()
            );
        }
        return tickBlockInteract(ctx, companion, level);
    }

    private ActionTickResult tickBlockInteract(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        if (blockTarget == null) {
            return ActionTickResult.failed("invalid_target", "No block or entity target provided", summary());
        }
        if (!level.isLoaded(blockTarget)) {
            return ActionTickResult.failed("chunk_unloaded", "Target block is in an unloaded chunk", summary());
        }

        BlockState state = level.getBlockState(blockTarget);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        String dim = level.dimension().location().toString();

        // Check SafetyGuard claim & interaction permission
        SafetyGuard.SafetyDecision blockDecision = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                dim,
                blockTarget.getX(),
                blockTarget.getY(),
                blockTarget.getZ(),
                blockId,
                level.getBlockEntity(blockTarget) != null,
                confirmationId
        );
        if (!blockDecision.allowed()) {
            return ActionTickResult.failed(blockDecision.code(), blockDecision.reason(), Map.of(
                    "hard_denied", blockDecision.hardDenied(),
                    "requires_confirmation", blockDecision.requiresConfirmation()
            ));
        }

        // Check rare-item lock if holding a consumable/placeable rare item
        ItemStack held = companion.getItemInHand(hand);
        if (!held.isEmpty() && isWorldModifyingItem(held)) {
            String itemId = BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
            SafetyGuard.SafetyDecision rareDecision = ctx.safetyGuard().evaluateRareItem(
                    itemId,
                    held.getRarity().name(),
                    confirmationId
            );
            if (!rareDecision.allowed()) {
                return ActionTickResult.failed(rareDecision.code(), rareDecision.reason(), Map.of(
                        "item_id", itemId,
                        "requires_confirmation", true,
                        "scope", SafetyGuard.itemScopeKey(itemId)
                ));
            }
        }

        Vec3 targetCenter = Vec3.atCenterOf(blockTarget);
        if (companion.getEyePosition().distanceTo(targetCenter) > SURVIVAL_REACH
                || !LocomotionController.hasInteractionAccess(companion, companion.getEyePosition(), targetCenter, blockTarget, null)) {
            if (reachRetries >= MAX_REACH_RETRIES) {
                ctx.locomotion().stop(companion);
                return navigationFailure(ctx, companion, "out_of_reach",
                        "Block remains outside survival reach or line of sight after retries",
                        blockTarget, targetCenter, blockId);
            }
            if (!navigating) {
                ctx.locomotion().setReachTarget(
                        targetCenter,
                        0.35,
                        feet -> {
                            Vec3 eye = new Vec3(feet.x, feet.y + companion.getEyeHeight(), feet.z);
                            return eye.distanceTo(targetCenter) <= SURVIVAL_REACH
                                    && LocomotionController.hasInteractionAccess(
                                    companion, eye, targetCenter, blockTarget, null);
                        },
                        confirmationId,
                        true
                );
                navigating = true;
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(targetCenter) > SURVIVAL_REACH
                        || !LocomotionController.hasInteractionAccess(companion, companion.getEyePosition(), targetCenter, blockTarget, null)) {
                    reachRetries++;
                    if (reachRetries >= MAX_REACH_RETRIES) {
                        ctx.locomotion().stop(companion);
                        return navigationFailure(ctx, companion, "out_of_reach",
                                "Arrived near block but eye reach or interaction ray is still blocked",
                                blockTarget, targetCenter, blockId);
                    }
                }
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(targetCenter) > SURVIVAL_REACH
                        || !LocomotionController.hasInteractionAccess(companion, companion.getEyePosition(), targetCenter, blockTarget, null)) {
                    String code = "trapped_in_enclosure".equals(outcome.errorCode())
                            ? "trapped_in_enclosure"
                            : "target_unreachable";
                    String reason = outcome.message() != null
                            ? outcome.message()
                            : "Could not reach block to interact";
                    return navigationFailure(ctx, companion, code, reason, blockTarget, targetCenter, blockId);
                }
            }
            return ActionTickResult.running();
        }

        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }

        InteractHitMath.HitPoint hitPoint = InteractHitMath.computeHitLocation(
                blockTarget.getX(),
                blockTarget.getY(),
                blockTarget.getZ(),
                face.getName(),
                hitOffset != null ? hitOffset.x() : null,
                hitOffset != null ? hitOffset.y() : null,
                hitOffset != null ? hitOffset.z() : null
        );
        Vec3 hitVec = new Vec3(hitPoint.x(), hitPoint.y(), hitPoint.z());
        LocomotionController.facePoint(companion, hitVec);

        if (ultimine) {
            boolean prevSneak = companion.isShiftKeyDown();
            companion.setShiftKeyDown(sneak);
            MuseModAdapter.UltimineExecutionResult exec;
            try {
                exec = adapterRegistry.executeUltimineRightClick(
                        companion, blockTarget, hand, ultimineShape, face, confirmationId
                );
            } finally {
                companion.setShiftKeyDown(prevSneak);
            }
            if (!exec.ok()) {
                return ActionTickResult.failed(exec.code(), exec.message(), exec.details());
            }

            List<Map<String, Object>> affectedMaps = new ArrayList<>(exec.affectedBlocks().size());
            List<BlockPos> affectedPositions = new ArrayList<>(exec.affectedBlocks().size());
            for (MuseModAdapter.UltimineBlockEntry entry : exec.affectedBlocks()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("x", entry.pos().getX());
                item.put("y", entry.pos().getY());
                item.put("z", entry.pos().getZ());
                item.put("block_id", entry.blockId());
                affectedMaps.add(item);
                affectedPositions.add(entry.pos().immutable());
            }

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("target_kind", "block");
            details.put("block_id", blockId);
            details.put("x", blockTarget.getX());
            details.put("y", blockTarget.getY());
            details.put("z", blockTarget.getZ());
            details.put("face", face.getName());
            if (hitOffset != null) {
                details.put("hit_offset", Map.of("x", hitOffset.x(), "y", hitOffset.y(), "z", hitOffset.z()));
            }
            details.put("ultimine_used", true);
            details.put("ultimine_shape", exec.shape());
            details.put("affected_count", affectedMaps.size());
            details.put("affected_blocks", affectedMaps);
            details.put("collect_drops", collectDrops);

            if (collectDrops && !affectedPositions.isEmpty()) {
                int maxDropTicks = FtbUltimineSupport.scaledMaxTotalDropTicks(
                        affectedPositions.size(), MineAction.MAX_TOTAL_DROP_TICKS
                );
                pendingUltimineDetails = details;
                dropCollector = new MineAction.BoundedDropCollector(affectedPositions, maxDropTicks);
                collectingDrops = true;
                if (!dropCollector.tick(ctx, companion, level, confirmationId)) {
                    return ActionTickResult.running();
                }
                if (dropCollector.totalTicks() > 0) {
                    details.put("drop_collect_ticks", dropCollector.totalTicks());
                }
                if (dropCollector.skippedDropsCount() > 0) {
                    details.put("skipped_unreachable_drops", dropCollector.skippedDropsCount());
                }
            }
            return ActionTickResult.completed(details);
        }

        boolean prevSneak = companion.isShiftKeyDown();
        companion.setShiftKeyDown(sneak);
        InteractionResult result;
        try {
            BlockHitResult hit = new BlockHitResult(hitVec, face, blockTarget, false);
            result = companion.gameMode.useItemOn(companion, level, held, hand, hit);
            companion.swing(hand);
        } finally {
            companion.setShiftKeyDown(prevSneak);
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("target_kind", "block");
        details.put("block_id", blockId);
        details.put("x", blockTarget.getX());
        details.put("y", blockTarget.getY());
        details.put("z", blockTarget.getZ());
        details.put("face", face.getName());
        if (hitOffset != null) {
            details.put("hit_offset", Map.of("x", hitOffset.x(), "y", hitOffset.y(), "z", hitOffset.z()));
        }
        details.put("result", result.name().toLowerCase(java.util.Locale.ROOT));
        details.put("consumes_action", result.consumesAction());
        return ActionTickResult.completed(details);
    }

    private ActionTickResult tickEntityInteract(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        Entity target = level.getEntity(entityId);
        if (target == null || !target.isAlive() || target.isRemoved()) {
            return ActionTickResult.failed("entity_not_found", "Entity #" + entityId + " not found", summary());
        }

        // Check foreign claim at entity position
        BlockPos entityPos = target.blockPosition();
        SafetyGuard.SafetyDecision claimDecision = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                level.dimension().location().toString(),
                entityPos.getX(),
                entityPos.getY(),
                entityPos.getZ(),
                "minecraft:air",
                false,
                confirmationId
        );
        if (!claimDecision.allowed()) {
            return ActionTickResult.failed(claimDecision.code(), claimDecision.reason(), Map.of(
                    "hard_denied", claimDecision.hardDenied()
            ));
        }

        if (companion.getEyePosition().distanceTo(target.getEyePosition()) > SURVIVAL_REACH) {
            if (reachRetries >= MAX_REACH_RETRIES) {
                ctx.locomotion().stop(companion);
                return navigationFailure(ctx, companion, "out_of_reach",
                        "Entity remains outside survival reach after retries",
                        target.blockPosition(), target.getEyePosition(), null);
            }
            if (!navigating) {
                ctx.locomotion().setReachTarget(
                        target.position(),
                        0.35,
                        feet -> {
                            Vec3 eye = new Vec3(feet.x, feet.y + companion.getEyeHeight(), feet.z);
                            return eye.distanceTo(target.getEyePosition()) <= SURVIVAL_REACH;
                        },
                        confirmationId,
                        true
                );
                navigating = true;
            } else {
                ctx.locomotion().updateGoal(target.position());
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(target.getEyePosition()) > SURVIVAL_REACH) {
                    reachRetries++;
                    if (reachRetries >= MAX_REACH_RETRIES) {
                        ctx.locomotion().stop(companion);
                        return navigationFailure(ctx, companion, "out_of_reach",
                                "Arrived near entity but still outside survival reach",
                                target.blockPosition(), target.getEyePosition(), null);
                    }
                }
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(target.getEyePosition()) > SURVIVAL_REACH) {
                    String code = "trapped_in_enclosure".equals(outcome.errorCode())
                            ? "trapped_in_enclosure"
                            : "target_unreachable";
                    String reason = outcome.message() != null
                            ? outcome.message()
                            : "Could not reach entity to interact";
                    return navigationFailure(ctx, companion, code, reason,
                            target.blockPosition(), target.getEyePosition(), null);
                }
            }
            return ActionTickResult.running();
        }

        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }

        LocomotionController.facePoint(companion, target.getEyePosition());
        boolean prevSneak = companion.isShiftKeyDown();
        companion.setShiftKeyDown(sneak);
        InteractionResult result;
        try {
            result = companion.interactOn(target, hand);
            companion.swing(hand);
        } finally {
            companion.setShiftKeyDown(prevSneak);
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("target_kind", "entity");
        details.put("entity_id", target.getId());
        details.put("entity_type", BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString());
        details.put("result", result.name().toLowerCase(java.util.Locale.ROOT));
        details.put("consumes_action", result.consumesAction());
        return ActionTickResult.completed(details);
    }

    private static ActionTickResult navigationFailure(
            ActionContext ctx,
            SyntheticPlayer companion,
            String code,
            String reason,
            BlockPos targetPos,
            Vec3 aimPoint,
            @Nullable String blockId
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
        if (blockId != null) {
            details.put("block_id", blockId);
        }
        return ActionTickResult.failed(code, reason, details);
    }

    private static boolean isWorldModifyingItem(ItemStack stack) {
        return stack.getItem() instanceof BlockItem
                || stack.getItem() instanceof BucketItem
                || stack.getItem() instanceof FlintAndSteelItem;
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        if (blockTarget != null) {
            map.put("block", Map.of("x", blockTarget.getX(), "y", blockTarget.getY(), "z", blockTarget.getZ()));
            map.put("face", face.getName());
            if (hitOffset != null) {
                map.put("hit_offset", Map.of("x", hitOffset.x(), "y", hitOffset.y(), "z", hitOffset.z()));
            }
        }
        if (entityId != null) {
            map.put("entity_id", entityId);
        }
        map.put("hand", hand == InteractionHand.OFF_HAND ? "off" : "main");
        map.put("sneak", sneak);
        if (ultimine) {
            map.put("ultimine", true);
            map.put("ultimine_shape", FtbUltimineSupport.normalizeShapeQuery(ultimineShape));
            map.put("collect_drops", collectDrops);
        }
        return map;
    }

    @Override
    public Map<String, Object> progress(ActionContext ctx) {
        Map<String, Object> map = new LinkedHashMap<>();
        String phase = collectingDrops ? "collecting_drops" : navigating ? "navigating" : "interacting";
        map.put("phase", phase);
        map.put("target_kind", entityId != null ? "entity" : "block");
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
