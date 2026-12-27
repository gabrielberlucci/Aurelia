package dev.aurelia.locomotion;

import dev.aurelia.locomotion.PathGrid.CellType;

/**
 * Pure-Java classifier mapping block flags and collision box height ({@code maxY})
 * to {@link CellType}. Kept free of Minecraft imports for offline unit testing.
 */
public final class BlockGeometryClassifier {

    /** Maximum collision height treated as passable ground cover (carpets, thin snow). */
    public static final double CARPET_MAX_Y = 0.15;

    /** Maximum collision height treated as a walkable partial step (bottom slabs, stairs). */
    public static final double PARTIAL_STEP_MAX_Y = 0.60;

    /** Minimum collision height treated as a tall barrier (fences, walls) that cannot be jumped onto. */
    public static final double TALL_SOLID_MIN_Y = 1.05;

    private BlockGeometryClassifier() {
    }

    /**
     * Classifies a single block cell for 3D pathfinding.
     */
    public static CellType classify(
            boolean isPortal,
            boolean isHazard,
            boolean isClimbable,
            boolean isFluid,
            boolean isLava,
            boolean isDoor,
            boolean doorOpen,
            boolean doorHandOpenable,
            boolean isFenceGate,
            boolean gateOpen,
            double collisionMaxY
    ) {
        if (isPortal) {
            return CellType.PORTAL;
        }
        if (isHazard) {
            return CellType.HAZARD;
        }
        if (isClimbable) {
            return CellType.CLIMBABLE;
        }
        if (isFluid) {
            return isLava ? CellType.HAZARD : CellType.WATER;
        }
        if (isDoor) {
            if (doorOpen) {
                return CellType.OPEN;
            }
            return doorHandOpenable ? CellType.DOOR_CLOSED : CellType.SOLID;
        }
        if (isFenceGate) {
            return gateOpen ? CellType.OPEN : CellType.DOOR_CLOSED;
        }
        if (!Double.isFinite(collisionMaxY) || collisionMaxY <= CARPET_MAX_Y) {
            return CellType.OPEN;
        }
        if (collisionMaxY <= PARTIAL_STEP_MAX_Y) {
            return CellType.PARTIAL_STEP;
        }
        if (collisionMaxY > TALL_SOLID_MIN_Y) {
            return CellType.TALL_SOLID;
        }
        return CellType.SOLID;
    }
}
