package dev.aurelia.action;

import java.util.Locale;

/**
 * Pure-Java validation and hold-and-release state machine for {@code POST /action/use_item}.
 * Free of Minecraft imports so state transitions are unit-tested offline.
 */
public final class UseItemTracker {

    public static final int MIN_HOLD_TICKS = 0;
    public static final int MAX_HOLD_TICKS = 200;

    private final int holdTicks;
    private final boolean releaseOnComplete;
    private int elapsedTicks = 0;
    private boolean finished = false;

    public UseItemTracker(int holdTicks, boolean releaseOnComplete) {
        this.holdTicks = validateHoldTicks(holdTicks);
        this.releaseOnComplete = releaseOnComplete;
    }

    public static int validateHoldTicks(int holdTicks) {
        if (holdTicks < MIN_HOLD_TICKS || holdTicks > MAX_HOLD_TICKS) {
            throw new IllegalArgumentException(
                    "hold_ticks must be between " + MIN_HOLD_TICKS + " and " + MAX_HOLD_TICKS
            );
        }
        return holdTicks;
    }

    public static String normalizeHand(String rawHand) {
        if (rawHand == null || rawHand.isBlank()) {
            return "main";
        }
        String norm = rawHand.trim().toLowerCase(Locale.ROOT);
        if ("main".equals(norm) || "main_hand".equals(norm) || "mainhand".equals(norm)) {
            return "main";
        }
        if ("off".equals(norm) || "off_hand".equals(norm) || "offhand".equals(norm)) {
            return "off";
        }
        throw new IllegalArgumentException("hand must be one of: main, off");
    }

    public boolean isInstant() {
        return holdTicks == 0;
    }

    public int holdTicks() {
        return holdTicks;
    }

    public int elapsedTicks() {
        return elapsedTicks;
    }

    public boolean releaseOnComplete() {
        return releaseOnComplete;
    }

    public boolean isFinished() {
        return finished;
    }

    /**
     * Advances a hold-mode item use by one server tick.
     *
     * @param currentlyUsingItem whether the player is currently in the vanilla {@code isUsingItem()} state
     */
    public StepResult advance(boolean currentlyUsingItem) {
        if (finished) {
            return new StepResult(State.COMPLETED, false, false, false, elapsedTicks);
        }
        if (isInstant()) {
            finished = true;
            return new StepResult(State.COMPLETED, false, false, false, 0);
        }
        elapsedTicks++;
        if (!currentlyUsingItem) {
            finished = true;
            return new StepResult(State.COMPLETED, true, false, false, elapsedTicks);
        }
        if (elapsedTicks >= holdTicks) {
            finished = true;
            return new StepResult(
                    State.COMPLETED,
                    false,
                    releaseOnComplete,
                    !releaseOnComplete,
                    elapsedTicks
            );
        }
        return new StepResult(State.RUNNING, false, false, false, elapsedTicks);
    }

    /**
     * Marks this tracker finished (e.g., on cancel or combat pause).
     */
    public void cancel() {
        this.finished = true;
    }

    public enum State {
        RUNNING,
        COMPLETED
    }

    public record StepResult(
            State state,
            boolean completedEarly,
            boolean shouldRelease,
            boolean shouldStop,
            int elapsedTicks
    ) {
    }
}
