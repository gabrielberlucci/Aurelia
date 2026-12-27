package dev.aurelia.action;

import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.FlightHierarchy;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Contract for an interruptible 20 TPS action executed by {@link ActionRunner}.
 */
public interface CompanionAction {

    /**
     * Unique action identifier assigned on creation (e.g., {@code act-1}).
     */
    String id();

    /**
     * Action type name (e.g., {@code move}, {@code follow}, {@code mine}, {@code interact}, {@code board_vehicle}).
     */
    String type();

    /**
     * Short HUD/overhead status label displayed while this action is running (e.g., {@code moving}, {@code mining}, {@code flying}).
     */
    String statusLabel();

    /**
     * Returns {@code true} for critical actions that should not pause on player chat social interruption.
     */
    default boolean isCritical() {
        return false;
    }

    /**
     * Returns {@code true} if this action should be suspended during combat and resumed once
     * threats are cleared, rather than cancelled permanently.
     */
    default boolean isResumableAfterCombat() {
        return false;
    }

    /**
     * Returns {@code true} if this action should be suspended during survival reflex escapes
     * (e.g., suffocation, lava, fire, retreat) and resumed once the hazard clears.
     */
    default boolean isResumableAfterSurvival() {
        return isResumableAfterCombat();
    }

    /**
     * Called when this action is temporarily suspended because combat engaged.
     */
    default void onCombatPause(ActionContext ctx) {
        ctx.locomotion().stop(ctx.companion());
    }

    /**
     * Advances this action by one server tick.
     */
    ActionTickResult tick(ActionContext ctx);

    /**
     * Called when this action is cancelled by {@code POST /action/stop}, replaced by another action,
     * or aborted because Muse leaves the world.
     */
    default void onCancel(ActionContext ctx) {
        ctx.locomotion().stop(ctx.companion());
    }

    /**
     * Compact JSON-serializable summary of this action's parameters and state.
     */
    Map<String, Object> summary();

    /**
     * Live JSON-serializable progress snapshot exposed via {@code companion.current_action.progress}
     * in {@code GET /world/state}. Defaults to an empty map for actions without incremental progress.
     */
    default Map<String, Object> progress(ActionContext ctx) {
        return Map.of();
    }

    @FunctionalInterface
    interface StuckEventEmitter {
        void emit(String code, String reason, Map<String, Object> details);
    }

    record ActionContext(
            SyntheticPlayer companion,
            MinecraftServer server,
            SafetyGuard safetyGuard,
            LocomotionController locomotion,
            FlightHierarchy flightHierarchy,
            @Nullable StuckEventEmitter stuckEmitter
    ) {
        public ActionContext(
                SyntheticPlayer companion,
                MinecraftServer server,
                SafetyGuard safetyGuard,
                LocomotionController locomotion,
                FlightHierarchy flightHierarchy
        ) {
            this(companion, server, safetyGuard, locomotion, flightHierarchy, null);
        }

        public void emitStuck(String code, String reason, Map<String, Object> details) {
            if (stuckEmitter != null) {
                stuckEmitter.emit(code, reason, details == null ? Map.of() : details);
            }
        }
    }

    record ActionTickResult(
            State state,
            @Nullable String errorCode,
            @Nullable String message,
            Map<String, Object> details
    ) {
        public static ActionTickResult running() {
            return new ActionTickResult(State.RUNNING, null, null, Map.of());
        }

        public static ActionTickResult completed(Map<String, Object> details) {
            return new ActionTickResult(State.COMPLETED, null, null, details == null ? Map.of() : details);
        }

        public static ActionTickResult failed(String errorCode, String message, Map<String, Object> details) {
            return new ActionTickResult(State.FAILED, errorCode, message, details == null ? Map.of() : details);
        }

        public enum State {
            RUNNING,
            COMPLETED,
            FAILED
        }
    }
}
