package dev.aurelia.locomotion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import dev.aurelia.locomotion.PathGrid.NodePos;
import org.jetbrains.annotations.Nullable;

/** Collision, off-center micro-offset, corridor sweep, and continuous steering queries. */
public final class TraversalGeometry {
    private static final double EPS = 1e-7;
    public static final double STEP_HEIGHT = 0.6;
    public static final double DEFAULT_CORRIDOR_SEGMENT = 6.0;
    public static final double SHARP_REVERSAL_COS = -0.25;
    public static final double CONTINUOUS_TURN_COS = 0.25;

    /**
     * Ordered (dx, dz) micro-offsets around block center (0.5, 0.5) used to slip smoothly around
     * thin/protruding modded shapes (cables, pipes, panes, machine collars) without center-block stalls.
     */
    private static final double[][] STANDING_MICRO_OFFSETS = {
            {0.0, 0.0},
            {0.22, 0.0}, {-0.22, 0.0}, {0.0, 0.22}, {0.0, -0.22},
            {0.18, 0.18}, {0.18, -0.18}, {-0.18, 0.18}, {-0.18, -0.18},
            {0.34, 0.0}, {-0.34, 0.0}, {0.0, 0.34}, {0.0, -0.34},
            {0.28, 0.28}, {0.28, -0.28}, {-0.28, 0.28}, {-0.28, -0.28}
    };

    private TraversalGeometry() {
    }

    public record Point(double x, double y, double z) {
        public static Point center(NodePos pos) {
            return new Point(pos.x() + 0.5, pos.y(), pos.z() + 0.5);
        }

        public Point atHeight(double height) {
            return new Point(x, height, z);
        }

        public double distance(Point other) {
            return Math.hypot(Math.hypot(other.x - x, other.z - z), other.y - y);
        }
    }

    public record Box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        public Box at(Point p) {
            return new Box(minX + p.x, minY + p.y, minZ + p.z, maxX + p.x, maxY + p.y, maxZ + p.z);
        }

        public boolean containsInterior(Point point) {
            return point.x > minX + EPS && point.x < maxX - EPS
                    && point.y > minY + EPS && point.y < maxY - EPS
                    && point.z > minZ + EPS && point.z < maxZ - EPS;
        }

        /**
         * Returns {@code true} only when {@code point} is strictly inside this box by at least
         * {@code margin} on every axis (filters out thin boundary/corner wall grazing).
         */
        public boolean containsInteriorWithMargin(Point point, double margin) {
            double m = Math.max(EPS, margin);
            return point.x > minX + m && point.x < maxX - m
                    && point.y > minY + m && point.y < maxY - m
                    && point.z > minZ + m && point.z < maxZ - m;
        }

        public Box union(Box other) {
            return new Box(Math.min(minX, other.minX), Math.min(minY, other.minY), Math.min(minZ, other.minZ),
                    Math.max(maxX, other.maxX), Math.max(maxY, other.maxY), Math.max(maxZ, other.maxZ));
        }
    }

    @FunctionalInterface
    public interface Shapes {
        /** Returns null when the query touches space that cannot be read. */
        List<Box> query(Box bounds);
    }

    public static boolean clear(Shapes shapes, Box body, Point from, Point to) {
        List<Box> obstacles = shapes.query(body.at(from).union(body.at(to)));
        if (obstacles == null) {
            return false;
        }
        for (Box obstacle : obstacles) {
            if (interval(body, obstacle, from, to, false, EPS) != null) {
                return false;
            }
        }
        return true;
    }

    /**
     * Sweeps a long corridor from {@code from} to {@code to} in bounded sub-segments of at most
     * {@code maxSegmentLength} blocks so long-range clear-air hover checks stay fast and memory-light.
     */
    public static boolean clearCorridor(Shapes shapes, Box body, Point from, Point to, double maxSegmentLength) {
        double segLen = Math.max(1.0, maxSegmentLength);
        double dist = from.distance(to);
        if (dist <= segLen) {
            return clear(shapes, body, from, to);
        }
        int segments = (int) Math.ceil(dist / segLen);
        Point prev = from;
        for (int i = 1; i <= segments; i++) {
            double t = (double) i / segments;
            Point next = i == segments
                    ? to
                    : new Point(
                            from.x + (to.x - from.x) * t,
                            from.y + (to.y - from.y) * t,
                            from.z + (to.z - from.z) * t
                    );
            if (!clear(shapes, body, prev, next)) {
                return false;
            }
            prev = next;
        }
        return true;
    }

    public static boolean supportedRun(Shapes shapes, Box body, Point from, Point to) {
        if (Math.abs(from.y - to.y) > EPS) {
            return false;
        }
        Box feet = new Box(body.minX, -EPS, body.minZ, body.maxX, 0, body.maxZ);
        List<Box> obstacles = shapes.query(feet.at(from).union(feet.at(to)));
        if (obstacles == null) {
            return false;
        }
        List<Interval> support = new ArrayList<>();
        for (Box box : obstacles) {
            if (Math.abs(box.maxY - from.y) <= EPS) {
                Interval overlap = interval(body, box, from, to, true, EPS);
                if (overlap != null) {
                    support.add(overlap);
                }
            }
        }
        support.sort(Comparator.comparingDouble(Interval::start));
        double end = 0;
        for (Interval overlap : support) {
            if (overlap.start > end + EPS) {
                break;
            }
            end = Math.max(end, overlap.end);
        }
        return end >= 1 - EPS;
    }

    public static @Nullable Point grounded(Shapes shapes, Box body, NodePos pos) {
        return groundedAt(shapes, body, Point.center(pos));
    }

    /**
     * Evaluates the block center first, then bounded off-center micro-offsets inside {@code pos},
     * returning the first grounded standing point whose translated {@code body} is completely clear
     * of protruding modded shapes (cables, pipes, panes, machine collars).
     */
    public static @Nullable Point findStandingPoint(Shapes shapes, Box body, NodePos pos) {
        Point center = Point.center(pos);
        Point groundedCenter = groundedAt(shapes, body, center);
        if (groundedCenter != null && clear(shapes, body, groundedCenter, groundedCenter)) {
            return groundedCenter;
        }
        for (int i = 1; i < STANDING_MICRO_OFFSETS.length; i++) {
            double ox = STANDING_MICRO_OFFSETS[i][0];
            double oz = STANDING_MICRO_OFFSETS[i][1];
            Point probe = new Point(center.x + ox, center.y, center.z + oz);
            Point candidate = groundedAt(shapes, body, probe);
            if (candidate != null && clear(shapes, body, candidate, candidate)) {
                return candidate;
            }
        }
        return groundedCenter;
    }

    /**
     * Finds a valid standing point on top of a low obstacle (such as a suspended modded cable or
     * pipe) occupying cell {@code (pos.x, pos.y - 1, pos.z)} whose top surface lies in
     * {@code (pos.y - 0.85, pos.y)}. Keeps {@link #grounded} unchanged so suspended cables remain
     * non-automatic steps that require an explicit jump.
     */
    public static @Nullable Point findLowObstacleTopPoint(Shapes shapes, Box body, NodePos pos) {
        Point center = Point.center(pos);
        double minTop = pos.y() - 0.85;
        double maxTop = pos.y() - EPS;
        Box probeBox = new Box(body.minX, -0.85, body.minZ, body.maxX, 0.0, body.maxZ);
        for (double[] offset : STANDING_MICRO_OFFSETS) {
            Point probe = new Point(center.x + offset[0], center.y, center.z + offset[1]);
            List<Box> obstacles = shapes.query(probeBox.at(probe));
            if (obstacles == null) {
                continue;
            }
            double bestTop = Double.NaN;
            for (Box box : obstacles) {
                if (box.maxY > minTop && box.maxY <= maxTop
                        && interval(body, box, probe, probe, true, EPS) != null
                        && (Double.isNaN(bestTop) || box.maxY > bestTop)) {
                    bestTop = box.maxY;
                }
            }
            if (!Double.isNaN(bestTop)) {
                Point candidate = probe.atHeight(bestTop);
                if (clear(shapes, body, candidate, candidate)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /**
     * Checks whether a 2-block jump arc from {@code from} to {@code to} clears an intervening low
     * obstacle (such as a 1-block-wide modded cable or pipe) with apex {@code max(from.y, to.y) + 1.12}.
     */
    public static boolean jumpOverClear(Shapes shapes, Box body, Point from, Point to) {
        double peakY = Math.max(from.y, to.y) + 1.12;
        Point liftedFrom = from.atHeight(peakY);
        Point liftedTo = to.atHeight(peakY);
        return clear(shapes, body, from, liftedFrom)
                && clear(shapes, body, liftedFrom, liftedTo)
                && clear(shapes, body, liftedTo, to);
    }

    /**
     * Evaluates the hover center first, then bounded off-center micro-offsets inside {@code pos},
     * returning the first clear airborne hover point.
     */
    public static @Nullable Point findHoverPoint(Shapes shapes, Box body, NodePos pos) {
        Point center = new Point(pos.x() + 0.5, pos.y() + 0.1, pos.z() + 0.5);
        if (clear(shapes, body, center, center)) {
            return center;
        }
        for (int i = 1; i < STANDING_MICRO_OFFSETS.length; i++) {
            Point candidate = new Point(
                    center.x + STANDING_MICRO_OFFSETS[i][0],
                    center.y,
                    center.z + STANDING_MICRO_OFFSETS[i][1]
            );
            if (clear(shapes, body, candidate, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static @Nullable Point groundedAt(Shapes shapes, Box body, Point probe) {
        Box feet = new Box(body.minX, -EPS, body.minZ, body.maxX, STEP_HEIGHT, body.maxZ);
        List<Box> obstacles = shapes.query(feet.at(probe));
        if (obstacles == null) {
            return null;
        }
        double height = Double.NaN;
        for (Box box : obstacles) {
            if (box.maxY >= probe.y - EPS && box.maxY <= probe.y + STEP_HEIGHT + EPS
                    && interval(body, box, probe, probe, true, EPS) != null
                    && (box.minY <= probe.y + EPS || connectedToFloor(obstacles, box, probe.y))
                    && (Double.isNaN(height) || box.maxY > height)) {
                height = box.maxY;
            }
        }
        return Double.isNaN(height) ? null : probe.atHeight(height);
    }

    private static boolean connectedToFloor(List<Box> boxes, Box top, double floor) {
        for (Box lower : boxes) {
            if (lower.minY < top.minY - EPS && lower.maxY >= top.minY - EPS
                    && lower.minX < top.maxX - EPS && lower.maxX > top.minX + EPS
                    && lower.minZ < top.maxZ - EPS && lower.maxZ > top.minZ + EPS
                    && (lower.minY <= floor + EPS || connectedToFloor(boxes, lower, floor))) {
                return true;
            }
        }
        return false;
    }

    public static boolean step(Shapes shapes, Box body, Point from, Point to) {
        double height = Math.max(from.y, to.y);
        Point lifted = from.atHeight(height);
        Point across = to.atHeight(height);
        return clear(shapes, body, from, lifted)
                && clear(shapes, body, lifted, across)
                && clear(shapes, body, across, to);
    }

    /**
     * Returns {@code true} only when current horizontal momentum points sharply backward relative
     * to the desired waypoint direction (&gt; ~104 degrees reversal). Gentle turns and micro-offsets
     * preserve forward momentum instead of zeroing velocity.
     */
    public static boolean shouldBrakeOnTurn(double vx, double vz, double dx, double dz) {
        double speed = Math.hypot(vx, vz);
        double remaining = Math.hypot(dx, dz);
        if (speed < 0.05 || remaining < 0.05) {
            return false;
        }
        double cos = (vx * dx + vz * dz) / (speed * remaining);
        return cos < SHARP_REVERSAL_COS;
    }

    /**
     * Returns {@code true} when an intermediate waypoint can be flowed through smoothly without
     * braking into the next segment.
     */
    public static boolean shouldFlowThroughWaypoint(double seg1Dx, double seg1Dz, double seg2Dx, double seg2Dz) {
        double len1 = Math.hypot(seg1Dx, seg1Dz);
        double len2 = Math.hypot(seg2Dx, seg2Dz);
        if (len1 < 0.05 || len2 < 0.05) {
            return true;
        }
        double cos = (seg1Dx * seg2Dx + seg1Dz * seg2Dz) / (len1 * len2);
        return cos >= CONTINUOUS_TURN_COS;
    }

    /**
     * SWIM steps that end outside water (air above the surface or a dry shoreline block) must not
     * be considered complete while the companion still touches water; otherwise follow-up HOVER
     * or shoreline steps begin submerged and fail live transition validation.
     */
    public static boolean requiresLeavingWaterBeforeAdvance(
            AStarPathfinder.StepAction action,
            boolean inWater,
            boolean waypointHasFluid
    ) {
        return action == AStarPathfinder.StepAction.SWIM && inWater && !waypointHasFluid;
    }

    /**
     * Strict jump gating predicate: only returns {@code true} for validated jump/pillar/swim/climb
     * transitions (including jumping onto a suspended cable &gt; 0.12 tall or 2-block jump-overs
     * across a 1-block-wide cable). Never fires on flat walking, cable grazing, or settled follow.
     */
    public static boolean shouldJump(
            AStarPathfinder.StepAction action,
            double dy,
            double horizDist,
            boolean onGround,
            boolean inWater,
            boolean onClimbable
    ) {
        if (action == AStarPathfinder.StepAction.SWIM) {
            return dy > 0.15 || (inWater && dy > -0.2);
        }
        if (action == AStarPathfinder.StepAction.CLIMB) {
            return onClimbable && dy > 0.05;
        }
        if (action == AStarPathfinder.StepAction.JUMP_UP) {
            return onGround && ((dy > 0.12 && horizDist <= 1.75) || (horizDist > 1.35 && horizDist <= 2.45));
        }
        if (action == AStarPathfinder.StepAction.PILLAR_UP
                || action == AStarPathfinder.StepAction.BREAK_AND_WALK) {
            return onGround && dy > STEP_HEIGHT && horizDist <= 1.75;
        }
        return false;
    }

    // Open overlap intervals allow exact boundary contact along the entire sweep.
    private static Interval interval(Box body, Box obstacle, Point from, Point to, boolean horizontal, double epsilon) {
        Interval time = axis(obstacle.minX - body.maxX + epsilon, obstacle.maxX - body.minX - epsilon, from.x, to.x);
        time = intersect(time, axis(obstacle.minZ - body.maxZ + epsilon, obstacle.maxZ - body.minZ - epsilon, from.z, to.z));
        if (!horizontal) {
            time = intersect(time, axis(obstacle.minY - body.maxY + epsilon, obstacle.maxY - body.minY - epsilon, from.y, to.y));
        }
        return time;
    }

    private static Interval axis(double min, double max, double from, double to) {
        double delta = to - from;
        if (Math.abs(delta) < EPS) {
            return from > min && from < max ? new Interval(0, 1) : null;
        }
        double first = (min - from) / delta;
        double second = (max - from) / delta;
        double start = Math.max(0, Math.min(first, second));
        double end = Math.min(1, Math.max(first, second));
        return start < end ? new Interval(start, end) : null;
    }

    private static Interval intersect(Interval a, Interval b) {
        if (a == null || b == null) {
            return null;
        }
        double start = Math.max(a.start, b.start);
        double end = Math.min(a.end, b.end);
        return start < end ? new Interval(start, end) : null;
    }

    private record Interval(double start, double end) {
    }
}
