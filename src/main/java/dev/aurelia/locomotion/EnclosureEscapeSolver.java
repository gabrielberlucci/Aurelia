package dev.aurelia.locomotion;

import dev.aurelia.locomotion.AStarPathfinder.PathStep;
import dev.aurelia.locomotion.AStarPathfinder.StepAction;
import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.NodePos;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Pure-Java, bounded, tick-budgeted, strictly non-destructive 3D BFS enclosure escape solver.
 *
 * <p>When goal-directed routing stalls inside an enclosed structure (e.g., a Mekanism SPS or glass
 * machine room whose physical exit is behind or above the companion), this solver explores without
 * heuristic bias toward the goal using walk, jump, drop, hand-openable doors/gates, climbables,
 * swim, and (when permitted) 3D hover flight. It NEVER breaks or places blocks.
 *
 * <p>If an exterior exit is found, it returns a ready-to-execute escape path. If the bounded search
 * exhausts the entire reachable interior with zero exits, it returns {@link Status#TRAPPED} along
 * with a compact {@link SpatialBlockageSummary}.
 */
public final class EnclosureEscapeSolver {

    public static final int DEFAULT_MAX_CELLS = 512;
    public static final int DEFAULT_ESCAPE_HORIZONTAL_RADIUS = 8;
    public static final int DEFAULT_ESCAPE_VERTICAL_RADIUS = 6;
    private static final int MAX_DOMINANT_BLOCKS = 5;

    private static final int[][] CARDINALS = {
            {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}
    };
    private static final int[][] SIX_DIRS = {
            {0, 0, -1}, {0, 0, 1}, {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}
    };
    private static final String[] SIX_DIR_NAMES = {
            "north", "south", "east", "west", "up", "down"
    };
    private static final int[][] HOVER_NEIGHBORS = buildHoverNeighbors();

    private EnclosureEscapeSolver() {
    }

    /**
     * Optional metadata provider supplying real block IDs and {@code SafetyGuard} confirmation
     * status for compact {@link SpatialBlockageSummary} diagnostics.
     */
    public interface BlockInfo {
        BlockInfo DEFAULT = new BlockInfo() {
        };

        default String blockId(int x, int y, int z, CellType cellType) {
            return cellType != null ? cellType.name().toLowerCase() : "solid";
        }

        default boolean requiresConfirmationToBreak(int x, int y, int z) {
            return true;
        }
    }

    public enum Status {
        ESCAPED,
        TRAPPED,
        INCONCLUSIVE
    }

    public record EscapeResult(
            Status status,
            List<PathStep> steps,
            int nodesExpanded,
            @Nullable SpatialBlockageSummary blockage
    ) {
        public static EscapeResult escaped(List<PathStep> steps, int nodesExpanded) {
            return new EscapeResult(Status.ESCAPED, List.copyOf(steps), nodesExpanded, null);
        }

        public static EscapeResult trapped(SpatialBlockageSummary blockage, int nodesExpanded) {
            return new EscapeResult(Status.TRAPPED, List.of(), nodesExpanded, blockage);
        }

        public static EscapeResult inconclusive(int nodesExpanded) {
            return new EscapeResult(Status.INCONCLUSIVE, List.of(), nodesExpanded, null);
        }
    }

    /**
     * Synchronous convenience wrapper executing the escape flood-fill to completion.
     */
    public static EscapeResult findEscape(
            PathGrid grid,
            NodePos start,
            boolean allowHover,
            int maxCells,
            int escapeHorizontalRadius,
            int escapeVerticalRadius,
            @Nullable BlockInfo blockInfo
    ) {
        Search search = new Search(grid, start, allowHover, maxCells,
                escapeHorizontalRadius, escapeVerticalRadius, blockInfo);
        EscapeResult result = search.advance(Integer.MAX_VALUE, Long.MAX_VALUE, () -> 0L);
        return result != null ? result : EscapeResult.inconclusive(search.expanded());
    }

    /**
     * Produces a compact local {@link SpatialBlockageSummary} around a single target cell
     * (used when a container or blueprint placement target is completely sealed or unreachable).
     */
    public static SpatialBlockageSummary summarizeTargetBlockage(
            PathGrid grid,
            NodePos target,
            @Nullable BlockInfo blockInfo,
            String reason
    ) {
        BlockInfo info = blockInfo != null ? blockInfo : BlockInfo.DEFAULT;
        Map<String, Integer> blockCounts = new HashMap<>();
        Set<String> blockedDirs = new LinkedHashSet<>();
        boolean requiresConfirmation = false;

        for (int i = 0; i < SIX_DIRS.length; i++) {
            int nx = target.x() + SIX_DIRS[i][0];
            int ny = target.y() + SIX_DIRS[i][1];
            int nz = target.z() + SIX_DIRS[i][2];
            CellType cell = grid.cellAt(nx, ny, nz);
            if (isBlockingCell(cell)) {
                blockedDirs.add(SIX_DIR_NAMES[i]);
                String id = info.blockId(nx, ny, nz, cell);
                blockCounts.merge(id, 1, Integer::sum);
                if (info.requiresConfirmationToBreak(nx, ny, nz)) {
                    requiresConfirmation = true;
                }
            }
        }

        List<String> dominant = topDominantBlocks(blockCounts);
        return new SpatialBlockageSummary(
                target.x() - 1, target.y() - 1, target.z() - 1,
                target.x() + 1, target.y() + 1, target.z() + 1,
                1,
                dominant,
                List.copyOf(blockedDirs),
                requiresConfirmation,
                reason
        );
    }

    /**
     * Incremental, tick-budgeted unbiased 3D BFS escape solver.
     */
    public static final class Search {
        private final PathGrid grid;
        private final NodePos start;
        private final boolean allowHover;
        private final int maxCells;
        private final int escapeHorizontalRadius;
        private final int escapeVerticalRadius;
        private final BlockInfo blockInfo;

        private final Queue<BfsNode> queue = new ArrayDeque<>();
        private final Set<StateKey> visitedStates = new HashSet<>();
        private final Set<NodePos> visitedCells = new HashSet<>();
        private final Map<String, Integer> boundaryBlockCounts = new HashMap<>();
        private final Set<NodePos> recordedBoundaryBlocks = new HashSet<>();
        private final Set<String> blockedDirections = new LinkedHashSet<>();
        private boolean breakingRequiresConfirmation = false;

        private int minX;
        private int minY;
        private int minZ;
        private int maxX;
        private int maxY;
        private int maxZ;
        private int expanded = 0;

        public Search(
                PathGrid grid,
                NodePos start,
                boolean allowHover,
                int maxCells,
                int escapeHorizontalRadius,
                int escapeVerticalRadius,
                @Nullable BlockInfo blockInfo
        ) {
            this.grid = Objects.requireNonNull(grid, "grid");
            this.start = Objects.requireNonNull(start, "start");
            this.allowHover = allowHover;
            this.maxCells = Math.max(16, maxCells);
            this.escapeHorizontalRadius = Math.max(3, escapeHorizontalRadius);
            this.escapeVerticalRadius = Math.max(3, escapeVerticalRadius);
            this.blockInfo = blockInfo != null ? blockInfo : BlockInfo.DEFAULT;

            this.minX = start.x();
            this.minY = start.y();
            this.minZ = start.z();
            this.maxX = start.x();
            this.maxY = start.y();
            this.maxZ = start.z();

            StateKey initialKey = new StateKey(start, false);
            BfsNode root = new BfsNode(initialKey, null, null);
            queue.add(root);
            visitedStates.add(initialKey);
            visitedCells.add(start);
        }

        public int expanded() {
            return expanded;
        }

        @Nullable
        public EscapeResult advance(int expansionAllowance, long deadlineNanos, LongSupplier clock) {
            int initialExpanded = expanded;
            while (clock.getAsLong() - deadlineNanos < 0) {
                if (queue.isEmpty()) {
                    // Exhausted the entire reachable interior without finding any physical exit.
                    SpatialBlockageSummary summary = buildSummary();
                    return EscapeResult.trapped(summary, expanded);
                }
                if (visitedCells.size() >= maxCells || expanded >= maxCells * 2) {
                    return EscapeResult.inconclusive(expanded);
                }
                if (expanded - initialExpanded >= expansionAllowance) {
                    return null;
                }

                BfsNode current = queue.poll();
                expanded++;
                NodePos pos = current.key.pos;
                boolean airborne = current.key.airborne;
                updateBounds(pos);

                if (isExterior(pos, airborne)) {
                    return EscapeResult.escaped(reconstruct(current), expanded);
                }

                recordSurroundingBoundaryBlocks(pos);

                if (!airborne) {
                    expandGround(current);
                    if (allowHover) {
                        expandHover(current);
                    }
                } else {
                    expandHover(current);
                    // Allow landing cleanly back onto a grounded stance
                    StateKey landKey = new StateKey(pos, false);
                    if (!visitedStates.contains(landKey) && isGroundSupported(pos)) {
                        visitedStates.add(landKey);
                        queue.add(new BfsNode(landKey, current,
                                new PathStep(pos, StepAction.WALK, List.of(), null, null)));
                    }
                }
            }
            return null;
        }

        private boolean isExterior(NodePos pos, boolean airborne) {
            int dx = Math.abs(pos.x() - start.x());
            int dz = Math.abs(pos.z() - start.z());
            int dy = pos.y() - start.y();
            if (Math.max(dx, dz) >= escapeHorizontalRadius) {
                return true;
            }
            if (dy >= escapeVerticalRadius) {
                // Ensure we actually exited above a roof/ceiling rather than being stuck in a 1x1 chimney
                int clearSides = 0;
                for (int[] d : CARDINALS) {
                    NodePos side = pos.offset(d[0], 0, d[2]);
                    boolean sideClear = airborne
                            ? grid.canHover(pos, side)
                            : isPassableBody(grid, side.x(), side.y(), side.z());
                    if (sideClear) {
                        clearSides++;
                    }
                }
                if (clearSides >= 2) {
                    return true;
                }
            }
            return false;
        }

        private void expandGround(BfsNode current) {
            NodePos pos = current.key.pos;
            int x = pos.x();
            int y = pos.y();
            int z = pos.z();
            CellType hereFeet = grid.cellAt(x, y, z);
            boolean inWater = hereFeet == CellType.WATER;
            boolean onClimbable = hereFeet == CellType.CLIMBABLE || grid.cellAt(x, y + 1, z) == CellType.CLIMBABLE;

            for (int[] d : CARDINALS) {
                int nx = x + d[0];
                int nz = z + d[2];
                NodePos flat = new NodePos(nx, y, nz);

                // Flat walk, swim, or safe drop
                if (isPassableBody(grid, nx, y, nz)) {
                    if (hasSupportOrWater(grid, nx, y, nz)) {
                        StepAction action = grid.cellAt(nx, y, nz) == CellType.WATER ? StepAction.SWIM : StepAction.WALK;
                        tryEnqueueGround(current, flat, new PathStep(flat, action, List.of(), null, null));
                    } else {
                        for (int drop = 1; drop <= 3; drop++) {
                            int dy = y - drop;
                            CellType cell = grid.cellAt(nx, dy, nz);
                            if (cell == CellType.HAZARD || cell == CellType.SOLID
                                    || cell == CellType.TALL_SOLID || cell == CellType.DOOR_CLOSED) {
                                break;
                            }
                            if (!isPassableSingle(grid, nx, dy, nz) || !isPassableSingle(grid, nx, dy + 1, nz)) {
                                break;
                            }
                            if (cell == CellType.WATER || hasSupportOrWater(grid, nx, dy, nz)) {
                                NodePos dropPos = new NodePos(nx, dy, nz);
                                tryEnqueueGround(current, dropPos,
                                        new PathStep(dropPos, StepAction.DROP, List.of(), null, null));
                                break;
                            }
                        }
                    }
                } else if (grid.canWalkAroundShape(pos, flat)) {
                    tryEnqueueGround(current, flat, new PathStep(flat, StepAction.WALK, List.of(), null, null));
                } else if (canOpenClosedDoor(grid, nx, y, nz)) {
                    NodePos doorTarget = grid.cellAt(nx, y, nz) == CellType.DOOR_CLOSED
                            ? flat : new NodePos(nx, y + 1, nz);
                    tryEnqueueGround(current, flat,
                            new PathStep(flat, StepAction.OPEN_DOOR, List.of(), null, doorTarget));
                }

                // Jump up (dy = +1)
                boolean onPartial = hereFeet == CellType.PARTIAL_STEP;
                boolean headroom = isPassableSingle(grid, x, y + 2, z);
                if (headroom
                        && (isSolidSupport(grid.cellAt(x, y - 1, z)) || onPartial || inWater || onClimbable)
                        && isPassableBody(grid, nx, y + 1, nz)
                        && hasSupportOrWater(grid, nx, y + 1, nz)) {
                    NodePos up = new NodePos(nx, y + 1, nz);
                    StepAction action = inWater ? StepAction.SWIM : StepAction.JUMP_UP;
                    tryEnqueueGround(current, up, new PathStep(up, action, List.of(), null, null));
                }
            }

            // Climb ladders/vines/scaffolding vertically
            if (onClimbable) {
                if (isPassableBody(grid, x, y + 1, z)) {
                    NodePos up = new NodePos(x, y + 1, z);
                    tryEnqueueGround(current, up, new PathStep(up, StepAction.CLIMB, List.of(), null, null));
                }
                if (isPassableBody(grid, x, y - 1, z)) {
                    NodePos down = new NodePos(x, y - 1, z);
                    tryEnqueueGround(current, down, new PathStep(down, StepAction.CLIMB, List.of(), null, null));
                }
            }

            // Vertical swimming
            if (inWater) {
                if (isPassableBody(grid, x, y + 1, z)) {
                    NodePos up = new NodePos(x, y + 1, z);
                    tryEnqueueGround(current, up, new PathStep(up, StepAction.SWIM, List.of(), null, null));
                }
            }
        }

        private void expandHover(BfsNode current) {
            NodePos pos = current.key.pos;
            for (int[] d : HOVER_NEIGHBORS) {
                NodePos next = pos.offset(d[0], d[1], d[2]);
                if (Math.abs(next.x() - start.x()) > escapeHorizontalRadius + 1
                        || Math.abs(next.z() - start.z()) > escapeHorizontalRadius + 1
                        || next.y() - start.y() > escapeVerticalRadius + 1
                        || start.y() - next.y() > escapeVerticalRadius + 1) {
                    continue;
                }
                StateKey key = new StateKey(next, true);
                if (visitedStates.contains(key)) {
                    continue;
                }
                if (grid.canHover(pos, next)) {
                    visitedStates.add(key);
                    visitedCells.add(next);
                    queue.add(new BfsNode(key, current,
                            new PathStep(next, StepAction.HOVER, List.of(), null, null)));
                }
            }
        }

        private void tryEnqueueGround(BfsNode current, NodePos next, PathStep step) {
            StateKey key = new StateKey(next, false);
            if (visitedStates.contains(key)) {
                return;
            }
            if (!grid.canTraverse(current.key.pos, step)) {
                return;
            }
            visitedStates.add(key);
            visitedCells.add(next);
            queue.add(new BfsNode(key, current, step));
        }

        private boolean isGroundSupported(NodePos pos) {
            Boolean exact = grid.isStandingPosition(pos);
            if (exact != null) {
                return exact;
            }
            return isPassableBody(grid, pos.x(), pos.y(), pos.z())
                    && hasSupportOrWater(grid, pos.x(), pos.y(), pos.z());
        }

        private void updateBounds(NodePos pos) {
            if (pos.x() < minX) minX = pos.x();
            if (pos.y() < minY) minY = pos.y();
            if (pos.z() < minZ) minZ = pos.z();
            if (pos.x() > maxX) maxX = pos.x();
            if (pos.y() > maxY) maxY = pos.y();
            if (pos.z() > maxZ) maxZ = pos.z();
        }

        private void recordSurroundingBoundaryBlocks(NodePos pos) {
            for (int i = 0; i < SIX_DIRS.length; i++) {
                int bx = pos.x() + SIX_DIRS[i][0];
                int by = pos.y() + SIX_DIRS[i][1];
                int bz = pos.z() + SIX_DIRS[i][2];
                // For vertical UP, check above head (y + 2) as well as y + 1
                if (SIX_DIRS[i][1] > 0 && !isBlockingCell(grid.cellAt(bx, by, bz))) {
                    by = pos.y() + 2;
                }
                CellType cell = grid.cellAt(bx, by, bz);
                if (isBlockingCell(cell)) {
                    blockedDirections.add(SIX_DIR_NAMES[i]);
                    NodePos bPos = new NodePos(bx, by, bz);
                    if (recordedBoundaryBlocks.add(bPos)) {
                        String id = blockInfo.blockId(bx, by, bz, cell);
                        boundaryBlockCounts.merge(id, 1, Integer::sum);
                        if (blockInfo.requiresConfirmationToBreak(bx, by, bz)) {
                            breakingRequiresConfirmation = true;
                        }
                    }
                }
            }
        }

        private SpatialBlockageSummary buildSummary() {
            List<String> dominant = topDominantBlocks(boundaryBlockCounts);
            String reason = "Sealed enclosure (" + visitedCells.size() + " interior cells) with no non-destructive exit"
                    + (dominant.isEmpty() ? "" : "; enclosed by " + String.join(", ", dominant));
            return new SpatialBlockageSummary(
                    minX, minY, minZ,
                    maxX, maxY, maxZ,
                    visitedCells.size(),
                    dominant,
                    List.copyOf(blockedDirections),
                    breakingRequiresConfirmation,
                    reason
            );
        }

        private static List<PathStep> reconstruct(BfsNode end) {
            List<PathStep> steps = new ArrayList<>();
            BfsNode cursor = end;
            while (cursor != null && cursor.step != null) {
                steps.add(cursor.step);
                cursor = cursor.parent;
            }
            Collections.reverse(steps);
            return List.copyOf(steps);
        }

        private record StateKey(NodePos pos, boolean airborne) {
        }

        private static final class BfsNode {
            final StateKey key;
            final BfsNode parent;
            final PathStep step;

            BfsNode(StateKey key, BfsNode parent, PathStep step) {
                this.key = key;
                this.parent = parent;
                this.step = step;
            }
        }
    }

    private static boolean isBlockingCell(CellType cell) {
        return cell == CellType.SOLID
                || cell == CellType.TALL_SOLID
                || cell == CellType.HAZARD
                || cell == CellType.DOOR_CLOSED;
    }

    private static boolean canOpenClosedDoor(PathGrid grid, int nx, int y, int nz) {
        boolean doorFeet = grid.cellAt(nx, y, nz) == CellType.DOOR_CLOSED;
        boolean doorHead = grid.cellAt(nx, y + 1, nz) == CellType.DOOR_CLOSED;
        if (!doorFeet && !doorHead) {
            return false;
        }
        if (!doorFeet && !isPassableSingle(grid, nx, y, nz)) {
            return false;
        }
        if (!doorHead && !isPassableSingle(grid, nx, y + 1, nz)) {
            return false;
        }
        if (!hasSupportOrWater(grid, nx, y, nz)) {
            return false;
        }
        if (doorFeet && !grid.canInteractDoor(nx, y, nz)) {
            return false;
        }
        if (doorHead && !grid.canInteractDoor(nx, y + 1, nz)) {
            return false;
        }
        return true;
    }

    private static boolean isPassableBody(PathGrid grid, int x, int y, int z) {
        CellType feet = grid.cellAt(x, y, z);
        if (!isPassableSingle(grid, x, y, z) || !isPassableSingle(grid, x, y + 1, z)) {
            return false;
        }
        return feet != CellType.PARTIAL_STEP || isPassableSingle(grid, x, y + 2, z);
    }

    private static boolean isPassableSingle(PathGrid grid, int x, int y, int z) {
        CellType type = grid.cellAt(x, y, z);
        return type == CellType.OPEN
                || type == CellType.WATER
                || type == CellType.CLIMBABLE
                || type == CellType.PARTIAL_STEP;
    }

    private static boolean hasSupportOrWater(PathGrid grid, int x, int y, int z) {
        CellType feet = grid.cellAt(x, y, z);
        if (feet == CellType.WATER || feet == CellType.CLIMBABLE || feet == CellType.PARTIAL_STEP) {
            return true;
        }
        return isSolidSupport(grid.cellAt(x, y - 1, z));
    }

    private static boolean isSolidSupport(CellType type) {
        return type == CellType.SOLID || type == CellType.CLIMBABLE;
    }

    private static List<String> topDominantBlocks(Map<String, Integer> counts) {
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(MAX_DOMINANT_BLOCKS)
                .map(Map.Entry::getKey)
                .toList();
    }

    private static int[][] buildHoverNeighbors() {
        List<int[]> out = new ArrayList<>(26);
        // Prefer 6 orthogonal directions first for cleanest BFS escape routes
        for (int[] d : SIX_DIRS) {
            out.add(d);
        }
        for (int y = -1; y <= 1; y++) {
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    int manhattan = Math.abs(x) + Math.abs(y) + Math.abs(z);
                    if (manhattan >= 2) {
                        out.add(new int[]{x, y, z});
                    }
                }
            }
        }
        return out.toArray(int[][]::new);
    }
}
