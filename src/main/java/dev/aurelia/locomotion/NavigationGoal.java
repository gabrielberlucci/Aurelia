package dev.aurelia.locomotion;

import java.util.function.Predicate;

import dev.aurelia.locomotion.TraversalGeometry.Point;

/** A search anchor, lower-bound goal distance and final acceptance predicate in feet coordinates. */
public record NavigationGoal(Point anchor, double radius, Predicate<Point> access, Predicate<Point> connector) {
    public NavigationGoal(Point anchor, double radius, Predicate<Point> access) {
        this(anchor, radius, access, point -> false);
    }

    public static NavigationGoal near(Point anchor, double tolerance) {
        return new NavigationGoal(anchor, tolerance, point -> true);
    }

    public static NavigationGoal reach(Point anchor, double reachRadius, Predicate<Point> access) {
        return new NavigationGoal(anchor, reachRadius, access, point -> false);
    }

    public double distance(Point feet) {
        return Math.max(0, feet.distance(anchor) - radius);
    }

    public boolean accepts(Point feet) {
        return distance(feet) == 0 && access.test(feet);
    }
}
