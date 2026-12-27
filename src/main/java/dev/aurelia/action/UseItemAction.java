package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 20 TPS {@code POST /action/use_item} action supporting instant item activation ({@code hold_ticks = 0})
 * and timed hold-and-release ({@code hold_ticks} in {@code 1..200}) with optional aim target,
 * rare-item {@link SafetyGuard} enforcement, early-finish detection, and guaranteed cleanup.
 */
public final class UseItemAction implements CompanionAction {

    private final String id;
    private final String handName;
    private final InteractionHand hand;
    private final UseItemTracker tracker;
    @Nullable
    private final BridgeState.Vec3Input lookAt;
    @Nullable
    private final Integer entityId;
    @Nullable
    private final String confirmationId;

    private boolean started = false;
    @Nullable
    private String usedItemId;
    @Nullable
    private String startResultName;

    public UseItemAction(
            String id,
            String rawHand,
            int holdTicks,
            boolean releaseOnComplete,
            @Nullable BridgeState.Vec3Input lookAt,
            @Nullable Integer entityId,
            @Nullable String confirmationId
    ) {
        this.id = id;
        this.handName = UseItemTracker.normalizeHand(rawHand);
        this.hand = "off".equals(this.handName) ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        this.tracker = new UseItemTracker(holdTicks, releaseOnComplete);
        this.lookAt = lookAt;
        this.entityId = entityId;
        this.confirmationId = confirmationId;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "use_item";
    }

    @Override
    public String statusLabel() {
        return "using item";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();

        if (!started) {
            started = true;
            aimIfRequested(companion, level);

            ItemStack stack = companion.getItemInHand(hand);
            if (stack.isEmpty()) {
                return ActionTickResult.failed(
                        "empty_hand",
                        "No item held in " + handName + " hand.",
                        Map.of("hand", handName)
                );
            }

            String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            String rarityName = stack.getRarity().name();
            SafetyGuard.SafetyDecision decision = ctx.safetyGuard().evaluateRareItem(itemId, rarityName, confirmationId);
            if (!decision.allowed()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("item_id", itemId);
                details.put("hand", handName);
                details.put("requires_confirmation", decision.requiresConfirmation());
                details.put("scope", SafetyGuard.itemScopeKey(itemId));
                return ActionTickResult.failed("rare_item_locked", decision.reason(), details);
            }

            this.usedItemId = itemId;
            InteractionResult result = companion.gameMode.useItem(companion, level, stack, hand);
            this.startResultName = result.name().toLowerCase(Locale.ROOT);

            if (tracker.isInstant()) {
                companion.swing(hand, true);
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("item_id", itemId);
                details.put("hand", handName);
                details.put("result", startResultName);
                details.put("consumes_action", result.consumesAction());
                details.put("hold_ticks", 0);
                details.put("elapsed_ticks", 0);
                details.put("completed_early", false);
                return ActionTickResult.completed(details);
            }

            // Hold mode: fall back to startUsingItem when the item has a positive use duration
            if (!companion.isUsingItem() && stack.getUseDuration(companion) > 0) {
                companion.startUsingItem(hand);
            }

            if (!companion.isUsingItem()) {
                companion.swing(hand, true);
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("item_id", itemId);
                details.put("hand", handName);
                details.put("result", startResultName);
                details.put("consumes_action", result.consumesAction());
                details.put("hold_ticks", tracker.holdTicks());
                details.put("elapsed_ticks", 0);
                details.put("completed_early", true);
                details.put("released", false);
                return ActionTickResult.completed(details);
            }

            return ActionTickResult.running();
        }

        UseItemTracker.StepResult step = tracker.advance(companion.isUsingItem());
        if (step.state() == UseItemTracker.State.RUNNING) {
            return ActionTickResult.running();
        }

        boolean released = false;
        if (step.shouldRelease()) {
            aimIfRequested(companion, level);
            companion.releaseUsingItem();
            released = true;
        } else if (step.shouldStop()) {
            companion.stopUsingItem();
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("item_id", usedItemId);
        details.put("hand", handName);
        details.put("result", startResultName);
        details.put("hold_ticks", tracker.holdTicks());
        details.put("elapsed_ticks", step.elapsedTicks());
        details.put("completed_early", step.completedEarly());
        details.put("released", released);
        return ActionTickResult.completed(details);
    }

    @Override
    public void onCancel(ActionContext ctx) {
        tracker.cancel();
        ctx.companion().stopUsingItem();
        ctx.locomotion().stop(ctx.companion());
    }

    @Override
    public void onCombatPause(ActionContext ctx) {
        tracker.cancel();
        ctx.companion().stopUsingItem();
        ctx.locomotion().stop(ctx.companion());
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hand", handName);
        out.put("hold_ticks", tracker.holdTicks());
        out.put("release_on_complete", tracker.releaseOnComplete());
        if (usedItemId != null) {
            out.put("item_id", usedItemId);
        }
        return out;
    }

    @Override
    public Map<String, Object> progress(ActionContext ctx) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("elapsed_ticks", tracker.elapsedTicks());
        out.put("hold_ticks", tracker.holdTicks());
        out.put("using_item", ctx.companion().isUsingItem());
        return out;
    }

    private void aimIfRequested(SyntheticPlayer companion, ServerLevel level) {
        Vec3 eye = companion.getEyePosition();
        if (lookAt != null) {
            LookMath.LookAngles angles = LookMath.computeAngles(
                    eye.x, eye.y, eye.z, lookAt.x(), lookAt.y(), lookAt.z()
            );
            LookAction.applyRotation(companion, angles.yaw(), angles.pitch());
        } else if (entityId != null) {
            Entity entity = level.getEntity(entityId);
            if (entity != null && !entity.isRemoved()) {
                Vec3 targetEye = entity.getEyePosition();
                LookMath.LookAngles angles = LookMath.computeAngles(
                        eye.x, eye.y, eye.z, targetEye.x, targetEye.y, targetEye.z
                );
                LookAction.applyRotation(companion, angles.yaw(), angles.pitch());
            }
        }
    }
}
