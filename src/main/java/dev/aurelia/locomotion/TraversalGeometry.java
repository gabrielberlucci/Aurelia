package dev.aurelia.locomotion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import dev.aurelia.locomotion.PathGrid.NodePos;

/** Collision and continuous support queries for a translated player bounding box. */
public final class TraversalGeometry {
    private static final double EPS = 1e-7;
    public static final double STEP_HEIGHT = 0.6;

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

    public static Point grounded(Shapes shapes, Box body, NodePos pos) {
        Point center = Point.center(pos);
        Box feet = new Box(body.minX, -EPS, body.minZ, body.maxX, STEP_HEIGHT, body.maxZ);
        List<Box> obstacles = shapes.query(feet.at(center));
        if (obstacles == null) {
            return null;
        }
        double height = Double.NaN;
        for (Box box : obstacles) {
            if (box.maxY >= center.y - EPS && box.maxY <= center.y + STEP_HEIGHT + EPS
                    && interval(body, box, center, center, true, EPS) != null
                    && (box.minY <= center.y + EPS || connectedToFloor(obstacles, box, center.y))
                    && (Double.isNaN(height) || box.maxY > height)) {
                height = box.maxY;
            }
        }
        return Double.isNaN(height) ? null : center.atHeight(height);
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
