package dev.aurelia.locomotion;

import dev.aurelia.locomotion.TraversalGeometry.Point;

/** Hysteresis for pursuit and the minimum interval between ordinary route refreshes. */
public final class PursuitPolicy {
    private static final int REFRESH_INTERVAL_TICKS = 5;

    private PursuitPolicy() {
    }

    /** Short, level lookahead only. The live grid must validate the entire swept body and floor. */
    static Point lookAhead(Point from, Point target) {
        double dx = target.x() - from.x();
        double dz = target.z() - from.z();
        double length = Math.hypot(dx, dz);
        if (length < 0.5 || Math.abs(target.y() - from.y()) > 1.25) {
            return null;
        }
        double scale = Math.min(1, 4.0 / length);
        return new Point(from.x() + dx * scale, from.y(), from.z() + dz * scale);
    }

    public static boolean shouldPursue(boolean moving, double distance, double minimum, double maximum) {
        return distance > (moving ? minimum : maximum);
    }

    /**
     * Pace-aware pursuit hysteresis: while the followed player is actively walking/flying,
     * tightens the start threshold to {@code min(maximum, minimum + 0.8)} so the companion flows
     * continuously alongside the owner instead of braking to a dead stop until {@code maximum}.
     * When the owner stops moving, retains the full calm hysteresis band {@code [minimum, maximum]}.
     */
    public static boolean shouldPursue(
            boolean moving,
            double distance,
            double minimum,
            double maximum,
            boolean targetMoving
    ) {
        if (!targetMoving) {
            return shouldPursue(moving, distance, minimum, maximum);
        }
        double startThreshold = Math.min(maximum, minimum + 0.8);
        double stopThreshold = Math.max(1.0, minimum - 0.25);
        return distance > (moving ? stopThreshold : startThreshold);
    }

    public static boolean shouldRefresh(double shiftSquared, long tick, long previousRefresh, boolean searchPending) {
        return !searchPending && shiftSquared > 1.0 && tick - previousRefresh >= REFRESH_INTERVAL_TICKS;
    }
}
