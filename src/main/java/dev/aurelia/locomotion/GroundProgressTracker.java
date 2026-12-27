package dev.aurelia.locomotion;

/**
 * Pure-Java ground progress tracker modeled on {@link LocomotionController.FlightProgressTracker}.
 * Detects stuck states based on net progress toward the goal and horizontal displacement,
 * so jumping in place, bouncing back and forth, or circling triggers stuck reliably.
 */
public final class GroundProgressTracker {

    public static final int DEFAULT_STUCK_TICKS = 40;
    public static final double DEFAULT_MIN_GOAL_GAIN = 0.30;
    public static final int DEFAULT_ANCHOR_CHECK_INTERVAL_TICKS = 20;
    public static final double DEFAULT_MIN_HORIZ_MOVE = 0.25;

    private final int stuckTicks;
    private final double minGoalGain;
    private final int anchorCheckIntervalTicks;
    private final double minHorizMove;

    private boolean anchored = false;
    private double anchorX;
    private double anchorZ;
    private double bestDistToGoal = Double.POSITIVE_INFINITY;
    private int ticksWithoutGoalProgress = 0;
    private int ticksSinceAnchorCheck = 0;

    public GroundProgressTracker() {
        this(
                DEFAULT_STUCK_TICKS,
                DEFAULT_MIN_GOAL_GAIN,
                DEFAULT_ANCHOR_CHECK_INTERVAL_TICKS,
                DEFAULT_MIN_HORIZ_MOVE
        );
    }

    public GroundProgressTracker(
            int stuckTicks,
            double minGoalGain,
            int anchorCheckIntervalTicks,
            double minHorizMove
    ) {
        this.stuckTicks = Math.max(1, stuckTicks);
        this.minGoalGain = Math.max(0.0, minGoalGain);
        this.anchorCheckIntervalTicks = Math.max(1, anchorCheckIntervalTicks);
        this.minHorizMove = Math.max(0.0, minHorizMove);
    }

    public void reset() {
        this.anchored = false;
        this.bestDistToGoal = Double.POSITIVE_INFINITY;
        this.ticksWithoutGoalProgress = 0;
        this.ticksSinceAnchorCheck = 0;
    }

    public void reset(double x, double z, double distToGoal) {
        this.anchored = true;
        this.anchorX = x;
        this.anchorZ = z;
        this.bestDistToGoal = distToGoal;
        this.ticksWithoutGoalProgress = 0;
        this.ticksSinceAnchorCheck = 0;
    }

    public double bestDistToGoal() {
        return bestDistToGoal;
    }

    public int ticksWithoutGoalProgress() {
        return ticksWithoutGoalProgress;
    }

    /**
     * Records a single locomotion tick and returns {@code true} when ground movement is stuck.
     *
     * @param x             current horizontal X position
     * @param z             current horizontal Z position
     * @param distToGoal    current distance to goal
     * @param busyWithBlock {@code true} while actively breaking or waiting on opening a block
     */
    public boolean recordTick(double x, double z, double distToGoal, boolean busyWithBlock) {
        if (!anchored) {
            reset(x, z, distToGoal);
            return false;
        }
        if (busyWithBlock) {
            this.anchorX = x;
            this.anchorZ = z;
            this.ticksSinceAnchorCheck = 0;
            return false;
        }

        if (distToGoal <= bestDistToGoal - minGoalGain) {
            bestDistToGoal = distToGoal;
            ticksWithoutGoalProgress = 0;
        } else {
            ticksWithoutGoalProgress++;
        }

        ticksSinceAnchorCheck++;
        boolean horizStuck = false;
        if (ticksSinceAnchorCheck >= anchorCheckIntervalTicks) {
            double horizMove = Math.hypot(x - anchorX, z - anchorZ);
            horizStuck = horizMove < minHorizMove;
            anchorX = x;
            anchorZ = z;
            ticksSinceAnchorCheck = 0;
        }

        return ticksWithoutGoalProgress >= stuckTicks || horizStuck;
    }
}
