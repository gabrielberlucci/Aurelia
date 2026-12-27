package dev.aurelia.locomotion;

import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.locomotion.PathGrid.SafetyPredicate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Pure-Java bounded 3D A* pathfinder supporting walking, jumping, safe drops, diagonal clearance,
 * swimming/water exit, climbables, portal entry, and configurable destructive pathfinding
 * (mining obstructing blocks and bridging/pillaring with disposable blocks) strictly gated by
 * {@link SafetyPredicate}.
 */
public final class AStarPathfinder {

    private static final int[][] CARDINALS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1}
    };
    private static final int[][] DIAGONALS = {
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private static final double SQRT_2 = Math.sqrt(2.0);
    private static final double BRIDGE_PLACE_COST = 3.5;
    private static final double PILLAR_PLACE_COST = 4.0;
    private static final double WATER_MOVE_COST = 1.6;
    private static final double CLIMB_COST = 1.3;
    private static final double OPEN_DOOR_EXTRA_COST = 0.5;
    private static final double PARTIAL_STEP_UP_COST = 1.15;
    private static final double FULL_JUMP_UP_COST = 1.35;

    private AStarPathfinder() {
    }

    /**
     * Computes a bounded 3D path from {@code start} to within {@code options.tolerance()} of {@code goal}.
     */
    public static PathResult findPath(
            PathGrid grid,
            NodePos start,
            NodePos goal,
            PathOptions options,
            SafetyPredicate safetyPredicate
    ) {
        Objects.requireNonNull(grid, "grid");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(goal, "goal");
        PathOptions opts = options != null ? options : PathOptions.defaults();
        SafetyPredicate safety = safetyPredicate != null ? safetyPredicate : SafetyPredicate.ALLOW_ALL;

        if (start.distanceTo(goal) <= opts.tolerance()) {
            return new PathResult(true, false, List.of(), 0, null);
        }

        int maxNodes = Math.max(16, opts.maxNodes());
        PriorityQueue<SearchNode> openQueue = new PriorityQueue<>(Comparator.comparingDouble(n -> n.fCost));
        Map<NodePos, SearchNode> bestNodes = new HashMap<>();
        Set<NodePos> closed = new HashSet<>();

        SearchNode startNode = new SearchNode(start, null, null, 0.0, heuristic(start, goal));
        openQueue.add(startNode);
        bestNodes.put(start, startNode);

        SearchNode closestNode = startNode;
        double closestDist = start.distanceTo(goal);
        int expanded = 0;

        while (!openQueue.isEmpty() && expanded < maxNodes) {
            SearchNode current = openQueue.poll();
            if (closed.contains(current.pos)) {
                continue;
            }
            closed.add(current.pos);
            expanded++;

            double distToGoal = current.pos.distanceTo(goal);
            if (distToGoal < closestDist) {
                closestDist = distToGoal;
                closestNode = current;
            }

            if (distToGoal <= opts.tolerance()) {
                return new PathResult(true, false, reconstructPath(current), expanded, null);
            }

            List<Transition> transitions = generateTransitions(grid, current.pos, goal, opts, safety);
            for (Transition t : transitions) {
                if (closed.contains(t.target)) {
                    continue;
                }
                double nodePenalty = opts.nodePenalties().getOrDefault(t.target, 0.0);
                boolean isEndpoint = t.target.equals(start) || t.target.equals(goal);
                if (!isEndpoint && Double.isInfinite(nodePenalty) && nodePenalty > 0.0) {
                    continue;
                }
                double extraPenalty = isEndpoint ? 0.0 : Math.max(0.0, nodePenalty);
                double tentativeG = current.gCost + t.cost + extraPenalty;
                SearchNode existing = bestNodes.get(t.target);
                if (existing != null && tentativeG >= existing.gCost) {
                    continue;
                }
                double h = heuristic(t.target, goal);
                SearchNode next = new SearchNode(
                        t.target,
                        current,
                        new PathStep(t.target, t.action, t.blocksToBreak, t.blockToPlace, t.doorToOpen),
                        tentativeG,
                        tentativeG + h
                );
                bestNodes.put(t.target, next);
                openQueue.add(next);
            }
        }

        if (closestNode != startNode && expanded >= maxNodes) {
            return new PathResult(false, true, reconstructPath(closestNode), expanded, "node_budget_reached");
        }
        return new PathResult(false, false, List.of(), expanded, "no_path_found");
    }

    private static List<Transition> generateTransitions(
            PathGrid grid,
            NodePos pos,
            NodePos goal,
            PathOptions opts,
            SafetyPredicate safety
    ) {
        List<Transition> out = new ArrayList<>(16);
        int x = pos.x();
        int y = pos.y();
        int z = pos.z();

        CellType hereFeet = grid.cellAt(x, y, z);
        CellType hereBelow = grid.cellAt(x, y - 1, z);
        boolean inWater = hereFeet == CellType.WATER;
        boolean onClimbable = hereFeet == CellType.CLIMBABLE || grid.cellAt(x, y + 1, z) == CellType.CLIMBABLE;

        // 1. Cardinal moves (flat, step-up, drop, swim, water exit, destructive break, bridge)
        for (int[] dir : CARDINALS) {
            int nx = x + dir[0];
            int nz = z + dir[1];
            addCardinalTransitions(grid, pos, nx, nz, goal, inWater, onClimbable, opts, safety, out);
        }

        // 2. Diagonal moves (strict corner clearance; non-destructive only to keep motion clean)
        for (int[] dir : DIAGONALS) {
            int nx = x + dir[0];
            int nz = z + dir[1];
            if (isPassableBody(grid, nx, y, nz, false)
                    && isPassableBody(grid, x + dir[0], y, z, false)
                    && isPassableBody(grid, x, y, z + dir[1], false)
                    && hasSupportOrWater(grid, nx, y, nz)) {
                CellType destFeet = grid.cellAt(nx, y, nz);
                StepAction action = destFeet == CellType.WATER ? StepAction.SWIM : StepAction.WALK;
                double cost = destFeet == CellType.WATER ? SQRT_2 * WATER_MOVE_COST : SQRT_2;
                out.add(new Transition(new NodePos(nx, y, nz), action, cost, List.of(), null, null));
            }
        }

        // 3. Vertical swimming (up / down inside water)
        if (inWater) {
            if (isPassableBody(grid, x, y + 1, z, false)) {
                out.add(new Transition(new NodePos(x, y + 1, z), StepAction.SWIM, WATER_MOVE_COST, List.of(), null, null));
            }
            if (grid.cellAt(x, y - 1, z) == CellType.WATER && isPassableSingle(grid, x, y, z, false)) {
                out.add(new Transition(new NodePos(x, y - 1, z), StepAction.SWIM, WATER_MOVE_COST, List.of(), null, null));
            }
        }

        // 4. Vertical climbing on ladders/vines/scaffolding
        if (onClimbable) {
            if (isPassableBody(grid, x, y + 1, z, false)) {
                out.add(new Transition(new NodePos(x, y + 1, z), StepAction.CLIMB, CLIMB_COST, List.of(), null, null));
            }
            if (isPassableBody(grid, x, y - 1, z, false)) {
                out.add(new Transition(new NodePos(x, y - 1, z), StepAction.CLIMB, CLIMB_COST, List.of(), null, null));
            }
        }

        // 5. Destructive pillar-up and dig-down when enabled and safe
        if (opts.destructive()) {
            // Pillar straight up
            if (opts.allowBridge()
                    && !inWater
                    && isSolidSupport(hereBelow)
                    && isPassableSingle(grid, x, y + 2, z, false)
                    && grid.canPlaceBridgeAt(x, y, z)
                    && safety.isAllowed(x, y, z, false)) {
                out.add(new Transition(
                        new NodePos(x, y + 1, z),
                        StepAction.PILLAR_UP,
                        PILLAR_PLACE_COST,
                        List.of(),
                        new NodePos(x, y, z),
                        null
                ));
            }

            // Dig straight down (only if block beneath is breakable, safe, and not directly over hazard/void)
            if (!inWater
                    && hereBelow == CellType.SOLID
                    && grid.isBreakable(x, y - 1, z)
                    && safety.isAllowed(x, y - 1, z, true)
                    && isSafeLandingBelow(grid, x, y - 1, z)) {
                out.add(new Transition(
                        new NodePos(x, y - 1, z),
                        StepAction.BREAK_AND_WALK,
                        1.2 + grid.breakCost(x, y - 1, z),
                        List.of(new NodePos(x, y - 1, z)),
                        null,
                        null
                ));
            }
        }

        return out;
    }

    private static void addCardinalTransitions(
            PathGrid grid,
            NodePos from,
            int nx,
            int nz,
            NodePos goal,
            boolean inWater,
            boolean onClimbable,
            PathOptions opts,
            SafetyPredicate safety,
            List<Transition> out
    ) {
        int x = from.x();
        int y = from.y();
        int z = from.z();
        boolean allowPortalHere = grid.cellAt(nx, y, nz) == CellType.PORTAL
                && goal.distanceTo(new NodePos(nx, y, nz)) <= Math.max(2.0, opts.tolerance() + 1.0);

        // A. Flat move (walk, swim, or portal entry)
        if (isPassableBody(grid, nx, y, nz, allowPortalHere)) {
            CellType destFeet = grid.cellAt(nx, y, nz);
            if (destFeet == CellType.PORTAL && allowPortalHere) {
                out.add(new Transition(new NodePos(nx, y, nz), StepAction.ENTER_PORTAL, 1.0, List.of(), null, null));
                return;
            }
            if (hasSupportOrWater(grid, nx, y, nz)) {
                StepAction action = destFeet == CellType.WATER ? StepAction.SWIM : StepAction.WALK;
                double cost = destFeet == CellType.WATER ? WATER_MOVE_COST : 1.0;
                out.add(new Transition(new NodePos(nx, y, nz), action, cost, List.of(), null, null));
            } else {
                // B. Safe drop down (up to maxSafeDrop, or deeper into water) with full shaft clearance
                int maxSearchDrop = Math.max(opts.maxSafeDrop(), 8);
                for (int drop = 1; drop <= maxSearchDrop; drop++) {
                    int dy = y - drop;
                    CellType cell = grid.cellAt(nx, dy, nz);
                    if (cell == CellType.HAZARD
                            || cell == CellType.SOLID
                            || cell == CellType.TALL_SOLID
                            || cell == CellType.DOOR_CLOSED) {
                        break;
                    }
                    if (!isPassableSingle(grid, nx, dy, nz, false)
                            || !isPassableSingle(grid, nx, dy + 1, nz, false)) {
                        break;
                    }
                    if (cell == CellType.WATER) {
                        // Water cushions any fall
                        out.add(new Transition(new NodePos(nx, dy, nz), StepAction.DROP, 1.0 + drop * 0.4, List.of(), null, null));
                        break;
                    }
                    if (cell == CellType.PARTIAL_STEP) {
                        if (drop <= opts.maxSafeDrop() && isPassableSingle(grid, nx, dy + 2, nz, false)) {
                            out.add(new Transition(new NodePos(nx, dy, nz), StepAction.DROP, 1.0 + drop * 0.35, List.of(), null, null));
                        }
                        break;
                    }
                    CellType below = grid.cellAt(nx, dy - 1, nz);
                    if (below == CellType.TALL_SOLID || below == CellType.HAZARD) {
                        break;
                    }
                    if (drop <= opts.maxSafeDrop() && isSolidSupport(below)) {
                        out.add(new Transition(new NodePos(nx, dy, nz), StepAction.DROP, 1.0 + drop * 0.35, List.of(), null, null));
                        break;
                    }
                }

                // C. Bridge across air/water gap when destructive + bridging enabled
                if (opts.destructive()
                        && opts.allowBridge()
                        && grid.canPlaceBridgeAt(nx, y - 1, nz)
                        && safety.isAllowed(nx, y - 1, nz, false)) {
                    out.add(new Transition(
                            new NodePos(nx, y, nz),
                            StepAction.BRIDGE_AND_WALK,
                            BRIDGE_PLACE_COST,
                            List.of(),
                            new NodePos(nx, y - 1, nz),
                            null
                    ));
                }
            }
        } else if (hasClosedDoorTransition(grid, nx, y, nz)) {
            NodePos doorTarget = grid.cellAt(nx, y, nz) == CellType.DOOR_CLOSED
                    ? new NodePos(nx, y, nz)
                    : new NodePos(nx, y + 1, nz);
            out.add(new Transition(
                    new NodePos(nx, y, nz),
                    StepAction.OPEN_DOOR,
                    1.0 + OPEN_DOOR_EXTRA_COST,
                    List.of(),
                    null,
                    doorTarget
            ));
        } else if (opts.destructive() && hasSupportOrWater(grid, nx, y, nz)) {
            // D. Destructive break-and-walk through obstructing solid block(s) at feet and/or head
            List<NodePos> toBreak = collectBreakableBlocks(grid, safety, nx, y, nz, nx, y + 1, nz);
            if (toBreak != null && !toBreak.isEmpty()) {
                double breakPenalty = 0.0;
                for (NodePos b : toBreak) {
                    breakPenalty += grid.breakCost(b.x(), b.y(), b.z());
                }
                out.add(new Transition(
                        new NodePos(nx, y, nz),
                        StepAction.BREAK_AND_WALK,
                        1.0 + breakPenalty,
                        toBreak,
                        null,
                        null
                ));
            }
        }

        // E. Step-up (dy = +1)
        boolean onPartialStep = grid.cellAt(x, y, z) == CellType.PARTIAL_STEP;
        boolean hasOriginHeadroom = (!inWater || isPassableSingle(grid, x, y + 1, z, false))
                && isPassableSingle(grid, x, y + 2, z, false);
        if ((isSolidSupport(grid.cellAt(x, y - 1, z)) || onPartialStep || inWater || onClimbable)
                && hasOriginHeadroom
                && isPassableBody(grid, nx, y + 1, nz, false)
                && hasSupportOrWater(grid, nx, y + 1, nz)) {
            StepAction action = inWater ? StepAction.SWIM : StepAction.JUMP_UP;
            double cost = inWater
                    ? WATER_MOVE_COST + 0.5
                    : (onPartialStep ? PARTIAL_STEP_UP_COST : FULL_JUMP_UP_COST);
            out.add(new Transition(new NodePos(nx, y + 1, nz), action, cost, List.of(), null, null));
        } else if (opts.destructive()
                && (isSolidSupport(grid.cellAt(x, y - 1, z)) || onPartialStep || inWater)
                && hasSupportOrWater(grid, nx, y + 1, nz)) {
            // Destructive step-up (e.g., staircase mining)
            List<NodePos> toBreak = collectBreakableBlocks(grid, safety, x, y + 2, z, nx, y + 1, nz, nx, y + 2, nz);
            if (toBreak != null && !toBreak.isEmpty()) {
                double breakPenalty = 0.0;
                for (NodePos b : toBreak) {
                    breakPenalty += grid.breakCost(b.x(), b.y(), b.z());
                }
                out.add(new Transition(
                        new NodePos(nx, y + 1, nz),
                        StepAction.BREAK_AND_WALK,
                        1.4 + breakPenalty,
                        toBreak,
                        null,
                        null
                ));
            }
        }
    }

    private static List<NodePos> collectBreakableBlocks(PathGrid grid, SafetyPredicate safety, int... coords) {
        List<NodePos> toBreak = new ArrayList<>();
        for (int i = 0; i < coords.length; i += 3) {
            int bx = coords[i];
            int by = coords[i + 1];
            int bz = coords[i + 2];
            CellType type = grid.cellAt(bx, by, bz);
            if (type == CellType.HAZARD || type == CellType.PORTAL) {
                return null;
            }
            if (type == CellType.SOLID) {
                if (!grid.isBreakable(bx, by, bz) || !safety.isAllowed(bx, by, bz, true)) {
                    return null;
                }
                toBreak.add(new NodePos(bx, by, bz));
            }
        }
        return toBreak;
    }

    private static boolean hasClosedDoorTransition(PathGrid grid, int nx, int y, int nz) {
        boolean doorAtFeet = grid.cellAt(nx, y, nz) == CellType.DOOR_CLOSED;
        boolean doorAtHead = grid.cellAt(nx, y + 1, nz) == CellType.DOOR_CLOSED;
        if (!doorAtFeet && !doorAtHead) {
            return false;
        }
        if (!doorAtFeet && !isPassableSingle(grid, nx, y, nz, false)) {
            return false;
        }
        if (!doorAtHead && !isPassableSingle(grid, nx, y + 1, nz, false)) {
            return false;
        }
        if (!hasSupportOrWater(grid, nx, y, nz)) {
            return false;
        }
        if (doorAtFeet && !grid.canInteractDoor(nx, y, nz)) {
            return false;
        }
        if (doorAtHead && !grid.canInteractDoor(nx, y + 1, nz)) {
            return false;
        }
        return true;
    }

    private static boolean isPassableBody(PathGrid grid, int x, int y, int z, boolean allowPortal) {
        CellType feet = grid.cellAt(x, y, z);
        if (!isPassableSingle(grid, x, y, z, allowPortal)) {
            return false;
        }
        if (!isPassableSingle(grid, x, y + 1, z, allowPortal)) {
            return false;
        }
        if (feet == CellType.PARTIAL_STEP && !isPassableSingle(grid, x, y + 2, z, allowPortal)) {
            return false;
        }
        return true;
    }

    private static boolean isPassableSingle(PathGrid grid, int x, int y, int z, boolean allowPortal) {
        CellType type = grid.cellAt(x, y, z);
        return switch (type) {
            case OPEN, WATER, CLIMBABLE, PARTIAL_STEP -> true;
            case PORTAL -> allowPortal;
            case SOLID, TALL_SOLID, DOOR_CLOSED, HAZARD -> false;
        };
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

    private static boolean isSafeLandingBelow(PathGrid grid, int x, int y, int z) {
        CellType below = grid.cellAt(x, y - 1, z);
        return below == CellType.SOLID || below == CellType.WATER || below == CellType.CLIMBABLE;
    }

    private static double heuristic(NodePos a, NodePos b) {
        double dx = Math.abs(b.x() - a.x());
        double dy = Math.abs(b.y() - a.y());
        double dz = Math.abs(b.z() - a.z());
        double diag = Math.min(dx, dz);
        double straight = Math.max(dx, dz) - diag;
        return diag * SQRT_2 + straight + dy * 1.15;
    }

    private static List<PathStep> reconstructPath(SearchNode endNode) {
        List<PathStep> steps = new ArrayList<>();
        SearchNode cursor = endNode;
        while (cursor != null && cursor.stepFromParent != null) {
            steps.add(cursor.stepFromParent);
            cursor = cursor.parent;
        }
        Collections.reverse(steps);
        return List.copyOf(steps);
    }

    public enum StepAction {
        WALK,
        JUMP_UP,
        DROP,
        SWIM,
        CLIMB,
        OPEN_DOOR,
        BREAK_AND_WALK,
        BRIDGE_AND_WALK,
        PILLAR_UP,
        ENTER_PORTAL
    }

    public record PathStep(
            NodePos pos,
            StepAction action,
            List<NodePos> blocksToBreak,
            NodePos blockToPlace,
            NodePos doorToOpen
    ) {
        public PathStep(NodePos pos, StepAction action, List<NodePos> blocksToBreak, NodePos blockToPlace) {
            this(pos, action, blocksToBreak, blockToPlace, null);
        }
    }

    public record PathOptions(
            int maxNodes,
            double tolerance,
            boolean destructive,
            boolean allowBridge,
            int maxSafeDrop,
            Map<NodePos, Double> nodePenalties
    ) {
        public PathOptions {
            nodePenalties = nodePenalties != null ? Map.copyOf(nodePenalties) : Map.of();
        }

        public PathOptions(
                int maxNodes,
                double tolerance,
                boolean destructive,
                boolean allowBridge,
                int maxSafeDrop
        ) {
            this(maxNodes, tolerance, destructive, allowBridge, maxSafeDrop, Map.of());
        }

        public static PathOptions defaults() {
            return new PathOptions(2048, 1.5, false, false, 3, Map.of());
        }
    }

    public record PathResult(
            boolean found,
            boolean partial,
            List<PathStep> steps,
            int nodesExpanded,
            String failureReason
    ) {
    }

    private record Transition(
            NodePos target,
            StepAction action,
            double cost,
            List<NodePos> blocksToBreak,
            NodePos blockToPlace,
            NodePos doorToOpen
    ) {
    }

    private static final class SearchNode {
        final NodePos pos;
        final SearchNode parent;
        final PathStep stepFromParent;
        final double gCost;
        final double fCost;

        SearchNode(NodePos pos, SearchNode parent, PathStep stepFromParent, double gCost, double fCost) {
            this.pos = pos;
            this.parent = parent;
            this.stepFromParent = stepFromParent;
            this.gCost = gCost;
            this.fCost = fCost;
        }
    }
}
