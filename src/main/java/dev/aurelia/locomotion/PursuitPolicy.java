package dev.aurelia.locomotion;

/** Hysteresis for pursuit and the minimum interval between ordinary route refreshes. */
public final class PursuitPolicy {
    private static final int REFRESH_INTERVAL_TICKS = 5;

    private PursuitPolicy() {
    }

    public static boolean shouldPursue(boolean moving, double distance, double minimum, double maximum) {
        return distance > (moving ? minimum : maximum);
    }

    public static boolean shouldRefresh(double shiftSquared, long tick, long previousRefresh) {
        return shiftSquared > 1.0 && tick - previousRefresh >= REFRESH_INTERVAL_TICKS;
    }
}
