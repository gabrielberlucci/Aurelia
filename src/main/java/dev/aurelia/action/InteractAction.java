package dev.aurelia.action;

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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Executes {@code POST /action/interact} on a target block or entity within survival reach
 * ({@code <= 4.5} blocks), gated by {@link SafetyGuard} for claim protection and rare items.
 */
public final class InteractAction implements CompanionAction {

    private static final double SURVIVAL_REACH = 4.5;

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

    private boolean navigating = false;

    public InteractAction(
            String id,
            @Nullable BlockPos blockTarget,
            Direction face,
            @Nullable Integer entityId,
            InteractionHand hand,
            boolean sneak,
            @Nullable String confirmationId
    ) {
        this.id = id;
        this.blockTarget = blockTarget;
        this.face = face != null ? face : Direction.UP;
        this.entityId = entityId;
        this.hand = hand != null ? hand : InteractionHand.MAIN_HAND;
        this.sneak = sneak;
        this.confirmationId = confirmationId;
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
        return "interacting";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();

        if (entityId != null) {
            return tickEntityInteract(ctx, companion, level);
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
        if (companion.getEyePosition().distanceTo(targetCenter) > SURVIVAL_REACH) {
            if (!navigating) {
                ctx.locomotion().setTarget(targetCenter, 3.2, false, true, true, confirmationId);
                navigating = true;
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(targetCenter) > SURVIVAL_REACH) {
                    return ActionTickResult.failed(
                            outcome.errorCode() != null ? outcome.errorCode() : "target_unreachable",
                            outcome.message() != null ? outcome.message() : "Could not reach block to interact",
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

        Vec3 hitVec = targetCenter.add(
                face.getStepX() * 0.5,
                face.getStepY() * 0.5,
                face.getStepZ() * 0.5
        );
        LocomotionController.facePoint(companion, hitVec);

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
            if (!navigating) {
                ctx.locomotion().setTarget(target.position(), 3.0, false, true, true, confirmationId);
                navigating = true;
            } else {
                ctx.locomotion().updateGoal(target.position());
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(target.getEyePosition()) > SURVIVAL_REACH) {
                    return ActionTickResult.failed(
                            outcome.errorCode() != null ? outcome.errorCode() : "target_unreachable",
                            outcome.message() != null ? outcome.message() : "Could not reach entity to interact",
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
        }
        if (entityId != null) {
            map.put("entity_id", entityId);
        }
        map.put("hand", hand == InteractionHand.OFF_HAND ? "off" : "main");
        map.put("sneak", sneak);
        return map;
    }
}
