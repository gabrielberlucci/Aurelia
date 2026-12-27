package dev.aurelia.adapter.flight;

/**
 * Pure-Java flight math and landing-energy-reserve policy shared by optional jetpack adapters
 * (Iron Jetpacks, Mekanism Jetpack / MekaSuit). Zero Minecraft, NeoForge, or SLF4J imports.
 */
public final class JetpackFlightSupport {

    public static final double MIN_RESERVE_RATIO = 0.05;
    public static final double MAX_RESERVE_RATIO = 0.50;
    public static final double CONTROLLED_DESCENT_VY = -0.18;
    public static final double EMERGENCY_DESCENT_VY = -0.32;
    public static final double HOVER_DAMP_FACTOR = 0.15;

    private JetpackFlightSupport() {
    }

    /**
     * Computes remaining fuel/energy ratio clamped to {@code [0.0, 1.0]}.
     */
    public static double computeFuelRatio(long stored, long capacity) {
        if (capacity <= 0L || stored <= 0L) {
            return 0.0;
        }
        return Math.clamp((double) stored / (double) capacity, 0.0, 1.0);
    }

    /**
     * Clamps a configured landing reserve ratio into {@code [0.05, 0.50]}.
     */
    public static double clampReserveRatio(double reserveRatio) {
        if (!Double.isFinite(reserveRatio)) {
            return 0.15;
        }
        return Math.clamp(reserveRatio, MIN_RESERVE_RATIO, MAX_RESERVE_RATIO);
    }

    /**
     * Returns {@code true} when current fuel allows takeoff or powered ascent above reserve.
     */
    public static boolean canTakeOffOrAscend(double fuelRatio, double reserveRatio) {
        return Double.isFinite(fuelRatio) && fuelRatio > clampReserveRatio(reserveRatio);
    }

    /**
     * Returns {@code true} when fuel is at or below the safe landing reserve threshold.
     */
    public static boolean requiresControlledDescent(double fuelRatio, double reserveRatio) {
        return !canTakeOffOrAscend(fuelRatio, reserveRatio);
    }

    /**
     * Deterministic 20 TPS thrust vector calculation enforcing safe landing energy reserve.
     */
    public static ThrustResult computeThrustVector(
            double dx,
            double dy,
            double dz,
            boolean onGround,
            boolean hoverEnabled,
            double fuelRatio,
            double reserveRatio,
            double verticalSpeed,
            double horizontalSpeed
    ) {
        double safeFuel = Double.isFinite(fuelRatio) ? Math.clamp(fuelRatio, 0.0, 1.0) : 0.0;
        double reserve = clampReserveRatio(reserveRatio);
        double maxV = Math.max(0.05, Math.abs(verticalSpeed));
        double maxH = Math.max(0.05, Math.abs(horizontalSpeed));

        // Out of energy completely
        if (safeFuel <= 0.0) {
            return new ThrustResult(0.0, onGround ? 0.0 : EMERGENCY_DESCENT_VY, 0.0, false, !onGround);
        }

        // At or below landing reserve: disallow takeoff/ascent, apply gentle landing descent midair
        if (safeFuel <= reserve) {
            if (onGround) {
                return new ThrustResult(0.0, 0.0, 0.0, false, false);
            }
            double horizLen = Math.hypot(dx, dz);
            double vx = 0.0;
            double vz = 0.0;
            if (horizLen > 0.2) {
                double scale = Math.min(maxH * 0.45, horizLen) / horizLen;
                vx = dx * scale;
                vz = dz * scale;
            }
            return new ThrustResult(vx, CONTROLLED_DESCENT_VY, vz, true, true);
        }

        // Normal powered flight above landing reserve
        double horizLen = Math.hypot(dx, dz);
        double vx = 0.0;
        double vz = 0.0;
        if (horizLen > 0.15) {
            double hScale = Math.min(maxH, horizLen * 0.6) / horizLen;
            vx = dx * hScale;
            vz = dz * hScale;
        }

        double vy;
        boolean consumingFuel = true;
        if (dy > 0.35) {
            vy = Math.min(maxV, dy * 0.45);
        } else if (dy < -0.5) {
            vy = Math.max(-maxV * 0.85, dy * 0.35);
        } else if (hoverEnabled) {
            vy = Math.clamp(dy * HOVER_DAMP_FACTOR, -0.05, 0.08);
        } else {
            vy = onGround ? 0.0 : -0.06;
            consumingFuel = !onGround || horizLen > 0.15;
        }

        return new ThrustResult(vx, vy, vz, consumingFuel, false);
    }

    public record ThrustResult(
            double vx,
            double vy,
            double vz,
            boolean consumingFuel,
            boolean landingDescent
    ) {
    }
}
