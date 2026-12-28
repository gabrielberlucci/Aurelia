package dev.aurelia.locomotion;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java guard preventing infinite partial-path ({@code node_budget_reached}) loops
 * around large obstacles, rivers, or terrain gaps.
 */
public final class PartialPathGuard {

    public static final int MAX_PARTIAL_SEGMENTS = 8;
    public static final int MAX_STAGNANT_PARTIAL_SEGMENTS = 2;
    public static final double MIN_PARTIAL_PROGRESS = 1.5;
    public static final double LOOP_RADIUS = 1.5;

    private final int maxSegments;
    private final int maxStagnantSegments;
    private final double minProgress;
    private final double loopRadius;

    private final List<Endpoint> visitedEndpoints = new ArrayList<>();
    private int segmentCount = 0;
    private int stagnantSegments = 0;
    private double bestAdvancingDistance = Double.POSITIVE_INFINITY;
    private double bestGoalDist = Double.POSITIVE_INFINITY;

    public PartialPathGuard() {
        this(MAX_PARTIAL_SEGMENTS, MAX_STAGNANT_PARTIAL_SEGMENTS, MIN_PARTIAL_PROGRESS, LOOP_RADIUS);
    }

    public PartialPathGuard(int maxSegments, int maxStagnantSegments, double minProgress, double loopRadius) {
        this.maxSegments = Math.max(1, maxSegments);
        this.maxStagnantSegments = Math.max(1, maxStagnantSegments);
        this.minProgress = Math.max(0.0, minProgress);
        this.loopRadius = Math.max(0.0, loopRadius);
    }

    public void reset() {
        visitedEndpoints.clear();
        segmentCount = 0;
        stagnantSegments = 0;
        bestGoalDist = Double.POSITIVE_INFINITY;
        bestAdvancingDistance = Double.POSITIVE_INFINITY;
    }

    public int segmentCount() {
        return segmentCount;
    }

    public int stagnantSegments() {
        return stagnantSegments;
    }

    /**
     * Evaluates a newly planned partial path segment ending at {@code (endX, endY, endZ)}
     * with remaining distance {@code endGoalDist} to the final goal.
     */
    public PartialDecision recordPartialSegment(double endX, double endY, double endZ, double endGoalDist) {
        segmentCount++;
        if (segmentCount > maxSegments) {
            return PartialDecision.fail(
                    "partial_path_limit",
                    "Exceeded maximum partial path segments (" + maxSegments + ")"
            );
        }

        boolean firstSegment = Double.isInfinite(bestGoalDist);
        boolean improved = firstSegment || endGoalDist <= bestGoalDist - minProgress;

        if (!improved) {
            for (Endpoint ep : visitedEndpoints) {
                double dx = endX - ep.x;
                double dy = endY - ep.y;
                double dz = endZ - ep.z;
                if ((dx * dx + dy * dy + dz * dz) <= (loopRadius * loopRadius)) {
                    return PartialDecision.fail(
                            "partial_path_loop",
                            "Partial path revisited a previous endpoint without reducing goal distance"
                    );
                }
            }
            stagnantSegments++;
            if (stagnantSegments >= maxStagnantSegments) {
                return PartialDecision.fail(
                        "partial_path_no_progress",
                        "Partial path made insufficient progress across " + stagnantSegments + " consecutive segments"
                );
            }
        } else {
            bestGoalDist = endGoalDist;
            stagnantSegments = 0;
        }

        visitedEndpoints.add(new Endpoint(endX, endY, endZ, endGoalDist));
        return PartialDecision.allow();
    }

    public PartialDecision recordAdvancingSegment(double x, double y, double z, double distance) {
        if (distance >= bestAdvancingDistance - 1e-7) {
            return PartialDecision.fail("partial_path_no_progress", "Partial route did not improve goal distance");
        }
        bestAdvancingDistance = distance;
        return recordPartialSegment(x, y, z, distance);
    }

    private record Endpoint(double x, double y, double z, double goalDist) {
    }

    public record PartialDecision(boolean allowed, @Nullable String reasonCode, @Nullable String message) {
        public static PartialDecision allow() {
            return new PartialDecision(true, null, null);
        }

        public static PartialDecision fail(String reasonCode, String message) {
            return new PartialDecision(false, reasonCode, message);
        }
    }
}
