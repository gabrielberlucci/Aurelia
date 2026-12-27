package dev.aurelia.action;

import java.util.Locale;

/**
 * Pure-Java validation and coordinate math for optional sub-block {@code hit_offset}
 * targeting on {@code POST /action/interact}.
 *
 * <p>Kept strictly free of Minecraft, NeoForge, and SLF4J imports for offline JUnit 5 testing.
 */
public final class InteractHitMath {

    public static final double MIN_OFFSET = 0.0;
    public static final double MAX_OFFSET = 1.0;

    private InteractHitMath() {
    }

    /**
     * Exact world-space hit location passed into {@code BlockHitResult}.
     */
    public record HitPoint(double x, double y, double z) {
    }

    /**
     * Validates a sub-block {@code hit_offset} triple. All three coordinates must be non-null,
     * finite, and within {@code [0.0, 1.0]}.
     */
    public static void validateHitOffset(Double x, Double y, Double z) {
        validateComponent("hit_offset.x", x);
        validateComponent("hit_offset.y", y);
        validateComponent("hit_offset.z", z);
    }

    /**
     * Computes the world-space hit vector for a block interaction.
     *
     * <ul>
     *   <li>When all offset components are {@code null}, returns the existing face-center point.</li>
     *   <li>When any offset component is non-null, validates all three in {@code [0.0, 1.0]} and
     *       returns {@code (blockX + offsetX, blockY + offsetY, blockZ + offsetZ)}.</li>
     * </ul>
     */
    public static HitPoint computeHitLocation(
            int blockX,
            int blockY,
            int blockZ,
            String faceName,
            Double offsetX,
            Double offsetY,
            Double offsetZ
    ) {
        if (offsetX == null && offsetY == null && offsetZ == null) {
            return faceCenter(blockX, blockY, blockZ, faceName);
        }
        validateHitOffset(offsetX, offsetY, offsetZ);
        return new HitPoint(blockX + offsetX, blockY + offsetY, blockZ + offsetZ);
    }

    private static HitPoint faceCenter(int blockX, int blockY, int blockZ, String faceName) {
        String normalized = faceName == null ? "up" : faceName.trim().toLowerCase(Locale.ROOT);
        double stepX = 0.0;
        double stepY = 0.0;
        double stepZ = 0.0;
        switch (normalized) {
            case "down" -> stepY = -1.0;
            case "north" -> stepZ = -1.0;
            case "south" -> stepZ = 1.0;
            case "west" -> stepX = -1.0;
            case "east" -> stepX = 1.0;
            default -> stepY = 1.0;
        }
        return new HitPoint(
                blockX + 0.5 + stepX * 0.5,
                blockY + 0.5 + stepY * 0.5,
                blockZ + 0.5 + stepZ * 0.5
        );
    }

    private static void validateComponent(String label, Double value) {
        if (value == null) {
            throw new IllegalArgumentException(label + " must be a finite number between 0.0 and 1.0");
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(label + " must be a finite number");
        }
        if (value < MIN_OFFSET || value > MAX_OFFSET) {
            throw new IllegalArgumentException(label + " must be between 0.0 and 1.0");
        }
    }
}
