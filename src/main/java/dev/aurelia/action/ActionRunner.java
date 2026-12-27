package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.CompanionCoopHandler;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.FlightHierarchy;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Single-slot 20 TPS action runner that ticks the active {@link CompanionAction}, emits structured
 * lifecycle events ({@code action_started}, {@code action_completed}, {@code action_failed},
 * {@code action_cancelled}), synchronizes Muse's HUD/overhead status label, and handles social
 * interruption when a real player chats.
 */
public final class ActionRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-actions");
    private static final int SOCIAL_PAUSE_TICKS = 60; // 3 seconds
    static final int STUCK_EVENT_COOLDOWN_TICKS = 40;

    private final MinecraftServer server;
    private final BridgeState bridgeState;
    private final SafetyGuard safetyGuard;
    private final LocomotionController locomotion;
    private final FlightHierarchy flightHierarchy;
    private final CompanionCoopHandler coopHandler;
    private final AtomicInteger nextActionId = new AtomicInteger(0);
    private final ActionObservabilitySupport.StuckEventThrottle stuckEventThrottle =
            new ActionObservabilitySupport.StuckEventThrottle(STUCK_EVENT_COOLDOWN_TICKS);
    @Nullable
    private Runnable stuckListener;

    @Nullable
    private CompanionAction activeAction;
    @Nullable
    private CompanionAction suspendedAction;
    @Nullable
    private String suspendedReason;
    private int activeActionElapsedTicks = 0;
    private String lastSyncedStatus = "";
    private int socialPauseTicksRemaining = 0;
    @Nullable
    private ServerPlayer socialSpeaker;

    public ActionRunner(
            MinecraftServer server,
            BridgeState bridgeState,
            SafetyGuard safetyGuard,
            LocomotionController locomotion,
            FlightHierarchy flightHierarchy,
            CompanionCoopHandler coopHandler
    ) {
        this.server = Objects.requireNonNull(server, "server");
        this.bridgeState = Objects.requireNonNull(bridgeState, "bridgeState");
        this.safetyGuard = Objects.requireNonNull(safetyGuard, "safetyGuard");
        this.locomotion = Objects.requireNonNull(locomotion, "locomotion");
        this.flightHierarchy = Objects.requireNonNull(flightHierarchy, "flightHierarchy");
        this.coopHandler = Objects.requireNonNull(coopHandler, "coopHandler");
    }

    public void setStuckListener(@Nullable Runnable stuckListener) {
        this.stuckListener = stuckListener;
    }

    public String allocateActionId() {
        return "act-" + nextActionId.incrementAndGet();
    }

    @Nullable
    public CompanionAction activeAction() {
        return activeAction;
    }

    public boolean isSocialPaused() {
        return socialPauseTicksRemaining > 0 && activeAction != null && !activeAction.isCritical();
    }

    /**
     * Replaces any currently running action cleanly and starts {@code action}.
     */
    public StartResult start(CompanionAction action, SyntheticPlayer companion) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(companion, "companion");

        String replacedId = null;
        if (activeAction != null) {
            replacedId = activeAction.id();
            cancelActiveInternal(companion, "replaced");
        } else if (suspendedAction != null) {
            replacedId = suspendedAction.id();
            cancelSuspendedInternal(companion, "replaced");
        }

        this.activeAction = action;
        this.suspendedReason = null;
        this.activeActionElapsedTicks = 0;
        this.stuckEventThrottle.reset();
        this.socialPauseTicksRemaining = 0;
        this.socialSpeaker = null;
        this.lastSyncedStatus = action.statusLabel();

        coopHandler.setStatus(companion.getUUID(), action.statusLabel(), 0);
        bridgeState.setActiveActionSummary(buildActionSummary(
                action.id(), action.type(), action.statusLabel(), activeActionElapsedTicks,
                false, false, null, safeSummary(action), Map.of()
        ));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action_id", action.id());
        payload.put("type", action.type());
        payload.put("status", action.statusLabel());
        if (replacedId != null) {
            payload.put("replaced_action_id", replacedId);
        }
        payload.put("details", action.summary());
        EventQueue.BridgeEvent event = bridgeState.eventQueue().publish("action_started", payload);

        LOGGER.debug("Started action {} ({})", action.id(), action.type());
        return new StartResult(action.id(), action.type(), action.statusLabel(), replacedId, event.id());
    }

    /**
     * Immediately stops the active action (if any) and resets movement and HUD status.
     */
    public StopResult stop(@Nullable SyntheticPlayer companion, String reason) {
        String effectiveReason = reason == null ? "stop_requested" : reason;
        if (activeAction == null) {
            if (suspendedAction != null) {
                String stoppedId = suspendedAction.id();
                String stoppedType = suspendedAction.type();
                long eventId = cancelSuspendedInternal(companion, effectiveReason);
                return new StopResult(true, stoppedId, stoppedType, eventId);
            }
            locomotion.stop(companion);
            bridgeState.setActiveActionSummary(null);
            return new StopResult(false, null, null, bridgeState.eventQueue().latestEventId());
        }
        String stoppedId = activeAction.id();
        String stoppedType = activeAction.type();
        if (suspendedAction != null) {
            cancelSuspendedInternal(companion, effectiveReason);
        }
        long eventId = cancelActiveInternal(companion, effectiveReason);
        return new StopResult(true, stoppedId, stoppedType, eventId);
    }

    /**
     * Suspends a resumable non-critical action when combat engages, or cancels non-resumable
     * non-critical actions with {@code "preempted_by_combat"}.
     *
     * @return {@code true} if an action was suspended for later resumption
     */
    public boolean suspendForCombat(SyntheticPlayer companion) {
        CompanionAction action = this.activeAction;
        if (action == null || action.isCritical()) {
            return false;
        }
        if (!action.isResumableAfterCombat()) {
            stop(companion, "preempted_by_combat");
            return false;
        }
        return suspendActiveInternal(companion, action, "combat");
    }

    /**
     * Suspends a resumable non-critical action during a survival reflex emergency, or cancels
     * non-resumable non-critical actions with {@code "preempted_by_survival:<reason>"}.
     *
     * @return {@code true} if an action was suspended for later resumption
     */
    public boolean suspendForSurvival(SyntheticPlayer companion, String reason) {
        CompanionAction action = this.activeAction;
        if (action == null || action.isCritical()) {
            return false;
        }
        String normalized = (reason == null || reason.isBlank()) ? "hazard" : reason;
        if (!action.isResumableAfterSurvival()) {
            stop(companion, "preempted_by_survival:" + normalized);
            return false;
        }
        return suspendActiveInternal(companion, action, "survival:" + normalized);
    }

    private boolean suspendActiveInternal(SyntheticPlayer companion, CompanionAction action, String reason) {
        this.suspendedAction = action;
        this.suspendedReason = reason;
        this.activeAction = null;
        this.socialPauseTicksRemaining = 0;
        this.socialSpeaker = null;
        this.lastSyncedStatus = CompanionCoopHandler.STATUS_IDLE;

        CompanionAction.ActionContext ctx = new CompanionAction.ActionContext(
                companion, server, safetyGuard, locomotion, flightHierarchy
        );
        try {
            action.onCombatPause(ctx);
        } catch (Throwable t) {
            LOGGER.warn("Error during pause for action {}", action.id(), t);
        }
        // Preserve current_action with suspended=true and suspended_reason so Muse knows it is paused, not cancelled.
        bridgeState.setActiveActionSummary(buildActionSummary(
                action.id(), action.type(), action.statusLabel(), activeActionElapsedTicks,
                false, true, reason, safeSummary(action), safeProgress(action, ctx)
        ));
        return true;
    }

    /**
     * Restores a previously combat-suspended action once combat resolves cleanly.
     *
     * @return {@code true} if a suspended action was resumed
     */
    public boolean resumeAfterCombat(@Nullable SyntheticPlayer companion) {
        return resumeSuspendedInternal(companion, "combat_resolved");
    }

    /**
     * Restores a previously survival-suspended action once the hazard clears cleanly.
     *
     * @return {@code true} if a suspended action was resumed
     */
    public boolean resumeAfterSurvival(@Nullable SyntheticPlayer companion) {
        return resumeSuspendedInternal(companion, "survival_resolved");
    }

    private boolean resumeSuspendedInternal(@Nullable SyntheticPlayer companion, String reason) {
        CompanionAction action = this.suspendedAction;
        if (action == null) {
            return false;
        }
        if (this.activeAction != null || companion == null || !companion.isAlive() || companion.isRemoved()) {
            this.suspendedAction = null;
            return false;
        }
        this.suspendedAction = null;
        this.suspendedReason = null;
        this.activeAction = action;
        this.socialPauseTicksRemaining = 0;
        this.socialSpeaker = null;
        this.lastSyncedStatus = action.statusLabel();

        CompanionAction.ActionContext ctx = new CompanionAction.ActionContext(
                companion, server, safetyGuard, locomotion, flightHierarchy
        );
        coopHandler.setStatus(companion.getUUID(), action.statusLabel(), 0);
        bridgeState.setActiveActionSummary(buildActionSummary(
                action.id(), action.type(), action.statusLabel(), activeActionElapsedTicks,
                false, false, null, safeSummary(action), safeProgress(action, ctx)
        ));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action_id", action.id());
        payload.put("type", action.type());
        payload.put("status", action.statusLabel());
        payload.put("reason", reason);
        payload.put("details", action.summary());
        bridgeState.eventQueue().publish("action_resumed", payload);

        LOGGER.debug("Resumed action {} ({}) after {}", action.id(), action.type(), reason);
        return true;
    }

    /**
     * Pauses non-critical actions briefly when a real player sends chat and faces the speaker.
     */
    public void onRealPlayerChat(SyntheticPlayer companion, ServerPlayer speaker) {
        if (activeAction == null || activeAction.isCritical() || companion == null || speaker == null) {
            return;
        }
        this.socialPauseTicksRemaining = SOCIAL_PAUSE_TICKS;
        this.socialSpeaker = speaker;
        companion.zza = 0.0f;
        companion.xxa = 0.0f;
        companion.setJumping(false);
        companion.setSprinting(false);
        if (companion.serverLevel() == speaker.serverLevel()) {
            companion.lookAt(EntityAnchorArgument.Anchor.EYES, speaker.getEyePosition());
            companion.setYBodyRot(companion.getYHeadRot());
        }
    }

    /**
     * Clears any active social-interruption pause early once Muse replies via {@code POST /chat/send}.
     */
    public void onCompanionChatSent() {
        this.socialPauseTicksRemaining = 0;
        this.socialSpeaker = null;
    }

    /**
     * Drives the active action once per server tick (20 TPS).
     */
    public void tick(SyntheticPlayer companion) {
        CompanionAction action = this.activeAction;
        if (action == null || companion == null || !companion.isAlive() || companion.isRemoved()) {
            return;
        }

        activeActionElapsedTicks++;

        if (socialPauseTicksRemaining > 0 && !action.isCritical()) {
            socialPauseTicksRemaining--;
            companion.zza = 0.0f;
            companion.xxa = 0.0f;
            companion.setJumping(false);
            companion.setSprinting(false);
            if (socialSpeaker != null && !socialSpeaker.isRemoved()
                    && companion.serverLevel() == socialSpeaker.serverLevel()) {
                companion.lookAt(EntityAnchorArgument.Anchor.EYES, socialSpeaker.getEyePosition());
                companion.setYBodyRot(companion.getYHeadRot());
            }
            if (socialPauseTicksRemaining == 0) {
                socialSpeaker = null;
                coopHandler.setStatus(companion.getUUID(), action.statusLabel(), 0);
            }
            CompanionAction.ActionContext pauseCtx = new CompanionAction.ActionContext(
                    companion, server, safetyGuard, locomotion, flightHierarchy
            );
            bridgeState.setActiveActionSummary(buildActionSummary(
                    action.id(), action.type(), action.statusLabel(), activeActionElapsedTicks,
                    isSocialPaused(), false, null, safeSummary(action), safeProgress(action, pauseCtx)
            ));
            return;
        }

        CompanionAction.ActionContext ctx = new CompanionAction.ActionContext(
                companion,
                server,
                safetyGuard,
                locomotion,
                flightHierarchy,
                (code, reason, details) -> publishActionStuck(action, companion, code, reason, details)
        );

        CompanionAction.ActionTickResult result;
        try {
            result = action.tick(ctx);
        } catch (Throwable t) {
            LOGGER.error("Action {} ({}) threw unexpectedly; failing safely", action.id(), action.type(), t);
            result = CompanionAction.ActionTickResult.failed(
                    "internal_error",
                    t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "action error" : t.getMessage()),
                    Map.of()
            );
        }

        switch (result.state()) {
            case RUNNING -> {
                String label = action.statusLabel();
                if (!label.equals(lastSyncedStatus)) {
                    lastSyncedStatus = label;
                    coopHandler.setStatus(companion.getUUID(), label, 0);
                }
                bridgeState.setActiveActionSummary(buildActionSummary(
                        action.id(), action.type(), label, activeActionElapsedTicks,
                        false, false, null, safeSummary(action), safeProgress(action, ctx)
                ));
            }
            case COMPLETED -> finishAction(action, companion, true, result);
            case FAILED -> finishAction(action, companion, false, result);
        }
    }

    private void publishActionStuck(
            CompanionAction action,
            SyntheticPlayer companion,
            String code,
            String reason,
            Map<String, Object> details
    ) {
        String effectiveCode = (code == null || code.isBlank()) ? "stuck" : code;
        boolean willRetry = !Boolean.FALSE.equals(details.get("will_retry"));
        if (!stuckEventThrottle.shouldEmit(action.id(), effectiveCode, activeActionElapsedTicks, willRetry)) {
            return;
        }
        Map<String, Object> position = Map.of(
                "x", round2(companion.getX()),
                "y", round2(companion.getY()),
                "z", round2(companion.getZ())
        );
        Map<String, Object> payload = buildActionStuckPayload(
                action.id(),
                action.type(),
                effectiveCode,
                reason != null ? reason : "Action became stuck",
                companion.serverLevel().dimension().location().toString(),
                position,
                details
        );
        bridgeState.eventQueue().publish("action_stuck", payload);
        Runnable listener = this.stuckListener;
        if (listener != null) {
            listener.run();
        }
    }

    private void finishAction(
            CompanionAction action,
            SyntheticPlayer companion,
            boolean completed,
            CompanionAction.ActionTickResult result
    ) {
        this.activeAction = null;
        this.suspendedReason = null;
        this.activeActionElapsedTicks = 0;
        this.stuckEventThrottle.reset();
        this.socialPauseTicksRemaining = 0;
        this.socialSpeaker = null;
        this.lastSyncedStatus = CompanionCoopHandler.STATUS_IDLE;
        locomotion.stop(companion);
        bridgeState.setActiveActionSummary(null);
        coopHandler.setStatus(companion.getUUID(), CompanionCoopHandler.STATUS_IDLE, 0);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action_id", action.id());
        payload.put("type", action.type());
        payload.put("dimension", companion.serverLevel().dimension().location().toString());
        payload.put("position", Map.of(
                "x", round2(companion.getX()),
                "y", round2(companion.getY()),
                "z", round2(companion.getZ())
        ));
        if (!completed) {
            payload.put("code", result.errorCode() != null ? result.errorCode() : "action_failed");
            payload.put("reason", result.message() != null ? result.message() : "Action failed");
        }
        if (result.details() != null && !result.details().isEmpty()) {
            payload.put("details", result.details());
        }

        bridgeState.eventQueue().publish(completed ? "action_completed" : "action_failed", payload);
        LOGGER.debug("Action {} ({}) finished completed={}", action.id(), action.type(), completed);
    }

    private long cancelActiveInternal(@Nullable SyntheticPlayer companion, String reason) {
        CompanionAction action = this.activeAction;
        this.activeAction = null;
        this.suspendedReason = null;
        this.activeActionElapsedTicks = 0;
        this.stuckEventThrottle.reset();
        this.socialPauseTicksRemaining = 0;
        this.socialSpeaker = null;
        this.lastSyncedStatus = CompanionCoopHandler.STATUS_IDLE;

        if (action != null && companion != null) {
            try {
                action.onCancel(new CompanionAction.ActionContext(
                        companion, server, safetyGuard, locomotion, flightHierarchy
                ));
            } catch (Throwable t) {
                LOGGER.warn("Error during onCancel for action {}", action.id(), t);
            }
            coopHandler.setStatus(companion.getUUID(), CompanionCoopHandler.STATUS_IDLE, 0);
        } else {
            locomotion.stop(companion);
        }

        bridgeState.setActiveActionSummary(null);

        if (action == null) {
            return bridgeState.eventQueue().latestEventId();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action_id", action.id());
        payload.put("type", action.type());
        payload.put("reason", reason);
        return bridgeState.eventQueue().publish("action_cancelled", payload).id();
    }

    private long cancelSuspendedInternal(@Nullable SyntheticPlayer companion, String reason) {
        CompanionAction action = this.suspendedAction;
        this.suspendedAction = null;
        this.suspendedReason = null;
        this.activeActionElapsedTicks = 0;
        this.stuckEventThrottle.reset();
        if (this.activeAction == null) {
            bridgeState.setActiveActionSummary(null);
        }
        if (action == null) {
            return bridgeState.eventQueue().latestEventId();
        }
        if (companion != null) {
            try {
                action.onCancel(new CompanionAction.ActionContext(
                        companion, server, safetyGuard, locomotion, flightHierarchy
                ));
            } catch (Throwable t) {
                LOGGER.warn("Error during onCancel for suspended action {}", action.id(), t);
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action_id", action.id());
        payload.put("type", action.type());
        payload.put("reason", reason);
        return bridgeState.eventQueue().publish("action_cancelled", payload).id();
    }

    static Map<String, Object> buildActionSummary(
            String id,
            String type,
            String statusLabel,
            int elapsedTicks,
            boolean socialPaused,
            boolean suspended,
            @Nullable String suspendedReason,
            @Nullable Map<String, Object> details,
            @Nullable Map<String, Object> progress
    ) {
        return ActionObservabilitySupport.buildActionSummary(
                id, type, statusLabel, elapsedTicks, socialPaused, suspended, suspendedReason, details, progress
        );
    }

    static Map<String, Object> buildActionStuckPayload(
            String actionId,
            String type,
            String code,
            String reason,
            @Nullable String dimension,
            Map<String, Object> position,
            @Nullable Map<String, Object> details
    ) {
        return ActionObservabilitySupport.buildActionStuckPayload(
                actionId, type, code, reason, dimension, position, details
        );
    }

    private static Map<String, Object> safeSummary(CompanionAction action) {
        try {
            Map<String, Object> s = action.summary();
            return s != null ? s : Map.of();
        } catch (Throwable t) {
            return Map.of();
        }
    }

    private static Map<String, Object> safeProgress(CompanionAction action, CompanionAction.ActionContext ctx) {
        try {
            Map<String, Object> p = action.progress(ctx);
            return p != null ? p : Map.of();
        } catch (Throwable t) {
            return Map.of();
        }
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    public record StartResult(
            String actionId,
            String type,
            String statusLabel,
            @Nullable String replacedActionId,
            long eventId
    ) {
    }

    public record StopResult(
            boolean stopped,
            @Nullable String actionId,
            @Nullable String type,
            long eventId
    ) {
    }
}
