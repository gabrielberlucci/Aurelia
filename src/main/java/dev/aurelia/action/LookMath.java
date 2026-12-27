package dev.aurelia.action;

/**
 * Pure-Java yaw/pitch calculation and normalization matching Minecraft rotation conventions:
 * {@code yaw} wrapped to {@code [-180, 180)} (0 = south/+Z, -90 = east/+X, 90 = west/-X, -180 = north/-Z),
 * {@code pitch} clamped to {@code [-90, 90]} (-90 = straight up, 90 = straight down).
 */
public final class LookMath {

    private static final double EPSILON = 1.0e-6;

    private LookMath() {
    }

    /**
     * Wraps an angle in degrees into {@code [-180.0, 180.0)}.
     */
    public static float normalizeYaw(double yawDegrees) {
        if (!Double.isFinite(yawDegrees)) {
            return 0.0F;
        }
        double wrapped = ((yawDegrees + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        if (wrapped >= 180.0) {
            wrapped -= 360.0;
        }
        return (float) wrapped;
    }

    /**
     * Clamps a pitch angle in degrees into {@code [-90.0, 90.0]}.
     */
    public static float clampPitch(double pitchDegrees) {
        if (!Double.isFinite(pitchDegrees)) {
            return 0.0F;
        }
        if (pitchDegrees < -90.0) {
            return -90.0F;
        }
        if (pitchDegrees > 90.0) {
            return 90.0F;
        }
        return (float) pitchDegrees;
    }

    /**
     * Computes Minecraft {@code (yaw, pitch)} angles from an eye position toward a target point.
     */
    public static LookAngles computeAngles(
            double eyeX,
            double eyeY,
            double eyeZ,
            double targetX,
            double targetY,
            double targetZ
    ) {
        double dx = targetX - eyeX;
        double dy = targetY - eyeY;
        double dz = targetZ - eyeZ;
        double horiz = Math.hypot(dx, dz);
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);

        if (distance < EPSILON) {
            return new LookAngles(0.0F, 0.0F, 0.0);
        }
        float yaw = horiz < EPSILON ? 0.0F : normalizeYaw(Math.toDegrees(Math.atan2(-dx, dz)));
        float pitch = clampPitch(-Math.toDegrees(Math.atan2(dy, horiz)));
        return new LookAngles(yaw, pitch, distance);
    }

    /**
     * Computes the world aim point on a block at {@code (blockX, blockY, blockZ)} for an optional face name.
     */
    public static Vec3Point blockAimPoint(int blockX, int blockY, int blockZ, String face) {
        double cx = blockX + 0.5;
        double cy = blockY + 0.5;
        double cz = blockZ + 0.5;
        if (face == null || face.isBlank()) {
            return new Vec3Point(cx, cy, cz);
        }
        return switch (face.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "up" -> new Vec3Point(cx, cy + 0.5, cz);
            case "down" -> new Vec3Point(cx, cy - 0.5, cz);
            case "north" -> new Vec3Point(cx, cy, cz - 0.5);
            case "south" -> new Vec3Point(cx, cy, cz + 0.5);
            case "east" -> new Vec3Point(cx + 0.5, cy, cz);
            case "west" -> new Vec3Point(cx - 0.5, cy, cz);
            default -> new Vec3Point(cx, cy, cz);
        };
    }

    public record LookAngles(float yaw, float pitch, double distance) {
    }

    public record Vec3Point(double x, double y, double z) {
    }
}
