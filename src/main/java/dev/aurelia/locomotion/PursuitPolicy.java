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

    public static boolean shouldRefresh(double shiftSquared, long tick, long previousRefresh, boolean searchPending) {
        return !searchPending && shiftSquared > 1.0 && tick - previousRefresh >= REFRESH_INTERVAL_TICKS;
    }
}
