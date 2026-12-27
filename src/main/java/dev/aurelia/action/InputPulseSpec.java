package dev.aurelia.action;

/**
 * Pure-Java validation and directional motion helper for bounded {@code POST /action/input} motor pulses.
 */
public final class InputPulseSpec {

    public static final int MIN_DURATION_TICKS = 1;
    public static final int MAX_DURATION_TICKS = 100;
    public static final int DEFAULT_JUMP_DURATION_TICKS = 1;
    public static final int DEFAULT_OTHER_DURATION_TICKS = 5;

    public static final double SNEAK_SPEED = 0.065;
    public static final double WALK_SPEED = 0.215;
    public static final double SPRINT_SPEED = 0.28;
    public static final double TELEPORT_DETECT_DISTANCE = 2.0;

    private final boolean jump;
    private final boolean sneak;
    private final boolean sprint;
    private final double forward;
    private final double strafe;
    private final int durationTicks;

    private InputPulseSpec(
            boolean jump,
            boolean sneak,
            boolean sprint,
            double forward,
            double strafe,
            int durationTicks
    ) {
        this.jump = jump;
        this.sneak = sneak;
        this.sprint = sprint;
        this.forward = forward;
        this.strafe = strafe;
        this.durationTicks = durationTicks;
    }

    /**
     * Validates and normalizes a motor pulse request.
     *
     * <p>Follows vanilla precedence: {@code sneak} suppresses {@code sprint}.
     */
    public static InputPulseSpec validate(
            boolean jump,
            boolean sneak,
            boolean sprint,
            double forward,
            double strafe,
            Integer durationTicks
    ) {
        if (!Double.isFinite(forward) || forward < -1.0 || forward > 1.0) {
            throw new IllegalArgumentException("forward must be a finite number between -1.0 and 1.0");
        }
        if (!Double.isFinite(strafe) || strafe < -1.0 || strafe > 1.0) {
            throw new IllegalArgumentException("strafe must be a finite number between -1.0 and 1.0");
        }
        boolean effectiveSprint = sprint && !sneak;
        boolean hasMotion = Math.abs(forward) > 1.0e-6 || Math.abs(strafe) > 1.0e-6;
        if (!jump && !sneak && !effectiveSprint && !hasMotion) {
            throw new IllegalArgumentException(
                    "At least one motor input (jump, sneak, sprint, forward, or strafe) must be active"
            );
        }

        boolean pureJump = jump && !sneak && !effectiveSprint && !hasMotion;
        int resolvedDuration = durationTicks != null
                ? durationTicks
                : (pureJump ? DEFAULT_JUMP_DURATION_TICKS : DEFAULT_OTHER_DURATION_TICKS);
        if (resolvedDuration < MIN_DURATION_TICKS || resolvedDuration > MAX_DURATION_TICKS) {
            throw new IllegalArgumentException(
                    "duration_ticks must be between " + MIN_DURATION_TICKS + " and " + MAX_DURATION_TICKS
            );
        }

        return new InputPulseSpec(
                jump,
                sneak,
                effectiveSprint,
                hasMotion ? forward : 0.0,
                hasMotion ? strafe : 0.0,
                resolvedDuration
        );
    }

    /**
     * Computes a bounded horizontal velocity vector along Minecraft {@code yawDegrees}.
     * {@code forward > 0} moves toward look direction; {@code strafe > 0} moves right.
     */
    public static MotionXZ horizontalVelocity(
            float yawDegrees,
            double forward,
            double strafe,
            boolean sneak,
            boolean sprint
    ) {
        if (Math.abs(forward) <= 1.0e-6 && Math.abs(strafe) <= 1.0e-6) {
            return new MotionXZ(0.0, 0.0);
        }
        double normForward = forward;
        double normStrafe = strafe;
        double mag = Math.hypot(normForward, normStrafe);
        if (mag > 1.0) {
            normForward /= mag;
            normStrafe /= mag;
        }
        double maxSpeed = sneak ? SNEAK_SPEED : (sprint ? SPRINT_SPEED : WALK_SPEED);
        double rad = Math.toRadians(yawDegrees);
        double fwdX = -Math.sin(rad);
        double fwdZ = Math.cos(rad);
        double rightX = -Math.cos(rad);
        double rightZ = -Math.sin(rad);
        double vx = (fwdX * normForward + rightX * normStrafe) * maxSpeed;
        double vz = (fwdZ * normForward + rightZ * normStrafe) * maxSpeed;
        return new MotionXZ(vx, vz);
    }

    /**
     * Returns {@code true} when displacement indicates a teleport-like transition
     * (e.g., Elevator or Travel Anchor).
     */
    public static boolean isTeleported(double movedDistance, double deltaY) {
        return movedDistance >= TELEPORT_DETECT_DISTANCE || Math.abs(deltaY) >= TELEPORT_DETECT_DISTANCE;
    }

    public boolean jump() {
        return jump;
    }

    public boolean sneak() {
        return sneak;
    }

    public boolean sprint() {
        return sprint;
    }

    public double forward() {
        return forward;
    }

    public double strafe() {
        return strafe;
    }

    public int durationTicks() {
        return durationTicks;
    }

    public boolean hasHorizontalMotion() {
        return Math.abs(forward) > 1.0e-6 || Math.abs(strafe) > 1.0e-6;
    }

    public record MotionXZ(double x, double z) {
    }
}
