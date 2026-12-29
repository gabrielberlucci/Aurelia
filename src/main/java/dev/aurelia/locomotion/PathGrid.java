package dev.aurelia.locomotion;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java 3D grid abstraction for {@link AStarPathfinder}.
 * Free of Minecraft class references so pathfinding is fast and unit-testable offline.
 */
public interface PathGrid {

    /**
     * Classifies the cell at {@code (x, y, z)}.
     */
    CellType cellAt(int x, int y, int z);

    /**
     * Returns {@code true} if the solid cell at {@code (x, y, z)} can be mined during destructive
     * pathfinding (not bedrock/unbreakable and permitted by {@link SafetyPredicate}).
     */
    default boolean isBreakable(int x, int y, int z) {
        return cellAt(x, y, z) == CellType.SOLID;
    }

    /**
     * Additional traversal cost incurred when breaking the cell at {@code (x, y, z)}.
     */
    default double breakCost(int x, int y, int z) {
        return 4.5;
    }

    /**
     * Returns {@code true} if a disposable bridge/pillar block may be placed at {@code (x, y, z)}.
     */
    default boolean canPlaceBridgeAt(int x, int y, int z) {
        CellType type = cellAt(x, y, z);
        return type == CellType.OPEN || type == CellType.WATER;
    }

    /**
     * Returns {@code true} if a closed hand-openable door or fence gate at {@code (x, y, z)}
     * may be interacted with (e.g. permitted by {@code SafetyGuard} {@code INTERACT}).
     */
    default boolean canInteractDoor(int x, int y, int z) {
        return true;
    }

    default TraversalGeometry.Point feet(NodePos node, boolean hover) {
        return TraversalGeometry.Point.center(node);
    }

    default boolean canTraverse(NodePos from, AStarPathfinder.PathStep step) {
        return true;
    }

    default boolean canWalkAroundShape(NodePos from, NodePos to) {
        return false;
    }

    default boolean canJumpOver(NodePos from, NodePos obstacle, NodePos to) {
        return false;
    }

    default boolean canHover(NodePos from, NodePos to) {
        return false;
    }

    default Boolean isStandingPosition(NodePos node) {
        return null;
    }

    default Boolean isHoverPosition(NodePos node) {
        return null;
    }

    default Boolean interactionRay(double fromX, double fromY, double fromZ, double toX, double toY, double toZ,
                                   NodePos primary, NodePos secondary) {
        return null;
    }

    enum CellType {
        OPEN,
        SOLID,
        WATER,
        CLIMBABLE,
        HAZARD,
        PORTAL,
        PARTIAL_STEP,
        DOOR_CLOSED,
        TALL_SOLID
    }

    /**
     * Safety gate consulted by {@link AStarPathfinder} before emitting any destructive break/place transition.
     */
    @FunctionalInterface
    interface SafetyPredicate {
        SafetyPredicate ALLOW_ALL = (x, y, z, isBreak) -> true;
        SafetyPredicate DENY_ALL = (x, y, z, isBreak) -> false;

        boolean isAllowed(int x, int y, int z, boolean isBreak);
    }

    record NodePos(int x, int y, int z) {
        public NodePos offset(int dx, int dy, int dz) {
            return new NodePos(x + dx, y + dy, z + dz);
        }

        public double distanceTo(NodePos other) {
            double dx = other.x - x;
            double dy = other.y - y;
            double dz = other.z - z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

        public int manhattanDistanceTo(NodePos other) {
            return Math.abs(other.x - x) + Math.abs(other.y - y) + Math.abs(other.z - z);
        }
    }

    /**
     * Lightweight pure-Java in-memory grid used by offline unit tests.
     */
    final class InMemoryGrid implements PathGrid {

        private final Map<NodePos, CellType> cells = new HashMap<>();
        private final Set<NodePos> unbreakable = new HashSet<>();
        private final Set<NodePos> deniedDoors = new HashSet<>();
        private final int defaultFloorY;

        public InMemoryGrid(int defaultFloorY) {
            this.defaultFloorY = defaultFloorY;
        }

        public InMemoryGrid setCell(int x, int y, int z, CellType type) {
            cells.put(new NodePos(x, y, z), type);
            return this;
        }

        public InMemoryGrid fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, CellType type) {
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        cells.put(new NodePos(x, y, z), type);
                    }
                }
            }
            return this;
        }

        public InMemoryGrid markUnbreakable(int x, int y, int z) {
            unbreakable.add(new NodePos(x, y, z));
            return this;
        }

        public InMemoryGrid denyDoorInteract(int x, int y, int z) {
            deniedDoors.add(new NodePos(x, y, z));
            return this;
        }

        @Override
        public boolean canInteractDoor(int x, int y, int z) {
            return !deniedDoors.contains(new NodePos(x, y, z));
        }

        @Override
        public CellType cellAt(int x, int y, int z) {
            CellType explicit = cells.get(new NodePos(x, y, z));
            if (explicit != null) {
                return explicit;
            }
            return y <= defaultFloorY ? CellType.SOLID : CellType.OPEN;
        }

        @Override
        public boolean isBreakable(int x, int y, int z) {
            NodePos pos = new NodePos(x, y, z);
            return cellAt(x, y, z) == CellType.SOLID && !unbreakable.contains(pos);
        }
    }
}
