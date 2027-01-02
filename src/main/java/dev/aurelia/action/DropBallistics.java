package dev.aurelia.action;

/**
 * Pure-Java deterministic ballistic solver for targeted item drops ({@code POST /action/drop}
 * with {@code target} or {@code block}, e.g., AE2 Fluix water pools or Apotheosis disenchanting
 * directly beneath an anvil).
 *
 * <p>Matches Minecraft 1.21.1 {@code ItemEntity#tick()} air physics exactly: each tick subtracts
 * {@link #ITEM_GRAVITY} from {@code vy}, adds velocity to position, and multiplies velocity by
 * {@link #ITEM_DRAG}.
 */
public final class DropBallistics {

    /** Maximum allowed distance (blocks) from the companion's throw origin to a targeted drop spot. */
    public static final double MAX_TARGETED_DROP_DISTANCE = 6.0;

    /** Vanilla default pickup delay (ticks) applied by {@code Player#drop} (2 seconds). */
    public static final int VANILLA_DROP_PICKUP_DELAY_TICKS = 40;

    /** Default pickup delay (ticks) for targeted drops so in-world transforms finish before re-pickup (8 seconds). */
    public static final int DEFAULT_TARGETED_PICKUP_DELAY_TICKS = 160;

    /** Minimum allowed {@code pickup_delay_ticks} value. */
    public static final int MIN_PICKUP_DELAY_TICKS = 0;

    /** Maximum allowed {@code pickup_delay_ticks} value (60 seconds). */
    public static final int MAX_PICKUP_DELAY_TICKS = 1200;

    /** Horizontal radius (blocks) around the companion treated as her auto-pickup danger zone (~1.9b actual + margin). */
    public static final double PICKUP_ZONE_HORIZ_RADIUS = 2.2;

    /** Vertical half-range (blocks) around the companion's feet treated as her auto-pickup danger zone. */
    public static final double PICKUP_ZONE_VERT_RADIUS = 1.75;

    /** Recommended minimum distance (blocks) to stand back while waiting for in-world item transformations. */
    public static final double SAFE_STANDOFF_DISTANCE = 2.5;

    /** Vanilla {@code ItemEntity} default gravity (blocks/tick^2). */
    public static final double ITEM_GRAVITY = 0.04;

    /** Vanilla {@code ItemEntity} air drag factor per tick. */
    public static final double ITEM_DRAG = 0.98;

    private static final double MIN_HORIZ_DISTANCE = 0.05;
    private static final int MIN_FLIGHT_TICKS = 6;
    private static final int MAX_FLIGHT_TICKS = 22;

    private DropBallistics() {
    }

    /**
     * Chooses a gentle, low-arc flight duration (in ticks) so items drop cleanly into 1x1 targets
     * without overshooting or bonking low ceilings/anvils directly overhead.
     */
    public static int solveFlightTicks(double horizDist) {
        if (!Double.isFinite(horizDist) || horizDist <= MIN_HORIZ_DISTANCE) {
            return MIN_FLIGHT_TICKS;
        }
        int ticks = (int) Math.round(horizDist * 3.0 + 5.0);
        return Math.max(MIN_FLIGHT_TICKS, Math.min(MAX_FLIGHT_TICKS, ticks));
    }

    /**
     * Computes the exact initial velocity so a newly tossed {@code ItemEntity} starting at
     * {@code (startX, startY, startZ)} passes through {@code (targetX, targetY, targetZ)}
     * after {@link #solveFlightTicks(double)} ticks with zero random drift.
     */
    public static LaunchSolution computeVelocity(
            double startX,
            double startY,
            double startZ,
            double targetX,
            double targetY,
            double targetZ
    ) {
        double dx = targetX - startX;
        double dy = targetY - startY;
        double dz = targetZ - startZ;
        double horiz = Math.hypot(dx, dz);
        int ticks = solveFlightTicks(horiz);

        if (horiz <= MIN_HORIZ_DISTANCE) {
            double vy = dy <= 0.0 ? Math.max(-0.25, dy * 0.15) : Math.min(0.25, dy * 0.20 + 0.08);
            return new LaunchSolution(0.0, vy, 0.0, ticks);
        }

        return computeVelocityForTicks(dx, dy, dz, ticks);
    }

    /**
     * Exact closed-form solver for a fixed flight duration {@code ticks >= 1}.
     */
    public static LaunchSolution computeVelocityForTicks(double dx, double dy, double dz, int ticks) {
        int n = Math.max(1, ticks);
        double sumD = 0.0;
        double sumG = 0.0;
        double dPow = 1.0;
        double gravTerm = 0.0;
        for (int i = 0; i < n; i++) {
            sumD += dPow;
            dPow *= ITEM_DRAG;
            gravTerm = gravTerm * ITEM_DRAG + 1.0;
            sumG += gravTerm;
        }
        double vx = dx / sumD;
        double vz = dz / sumD;
        double vy = (dy + ITEM_GRAVITY * sumG) / sumD;
        return new LaunchSolution(vx, vy, vz, n);
    }

    /**
     * Returns {@code true} when {@code distance} is within {@link #MAX_TARGETED_DROP_DISTANCE}.
     */
    public static boolean isWithinReach(double distance) {
        return Double.isFinite(distance) && distance <= MAX_TARGETED_DROP_DISTANCE;
    }

    /**
     * Validates and resolves the effective {@code ItemEntity} pickup delay in ticks.
     *
     * @param requested explicit {@code pickup_delay_ticks} or {@code null} for defaults
     * @param targeted  {@code true} when {@code target} or {@code block} was supplied
     * @return {@code requested} when non-null, otherwise {@link #DEFAULT_TARGETED_PICKUP_DELAY_TICKS}
     *         for targeted drops or {@link #VANILLA_DROP_PICKUP_DELAY_TICKS} for untargeted drops
     */
    public static int resolvePickupDelayTicks(Integer requested, boolean targeted) {
        if (requested == null) {
            return targeted ? DEFAULT_TARGETED_PICKUP_DELAY_TICKS : VANILLA_DROP_PICKUP_DELAY_TICKS;
        }
        if (requested < MIN_PICKUP_DELAY_TICKS || requested > MAX_PICKUP_DELAY_TICKS) {
            throw new IllegalArgumentException(
                    "pickup_delay_ticks must be between " + MIN_PICKUP_DELAY_TICKS + " and " + MAX_PICKUP_DELAY_TICKS
            );
        }
        return requested;
    }

    /**
     * Returns {@code true} when a drop target lies inside the companion's auto-pickup danger zone
     * (matching {@code CompanionCoopHandler}'s inflated pickup box with a small safety margin).
     */
    public static boolean isInPickupZone(
            double playerX,
            double playerY,
            double playerZ,
            double targetX,
            double targetY,
            double targetZ
    ) {
        double horiz = Math.hypot(targetX - playerX, targetZ - playerZ);
        double dy = Math.abs(targetY - playerY);
        return horiz <= PICKUP_ZONE_HORIZ_RADIUS && dy <= PICKUP_ZONE_VERT_RADIUS;
    }

    /**
     * Resolves the aim point inside a targeted integer block coordinate.
     *
     * <p>If the block is solid and the block directly above is open/fluid, aims just above its top
     * surface so items rest on top of the block (e.g., obsidian/floor under an anvil) instead of
     * being pushed sideways out of collision. Otherwise aims at the block center (e.g., water block
     * for AE2 Fluix or air cell under an anvil).
     */
    public static double[] resolveBlockAimPoint(int blockX, int blockY, int blockZ, boolean solidTarget, boolean openAbove) {
        double cx = blockX + 0.5;
        double cz = blockZ + 0.5;
        double cy = (solidTarget && openAbove) ? (blockY + 1.15) : (blockY + 0.5);
        return new double[]{cx, cy, cz};
    }

    public record LaunchSolution(double vx, double vy, double vz, int flightTicks) {
    }
}
