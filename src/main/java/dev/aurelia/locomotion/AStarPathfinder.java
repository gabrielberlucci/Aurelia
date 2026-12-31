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
import java.util.function.LongSupplier;

import dev.aurelia.locomotion.TraversalGeometry.Point;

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
        PathOptions opts = options != null ? options : PathOptions.defaults();
        NavigationGoal region = NavigationGoal.near(Point.center(goal), opts.tolerance());
        Search search = new Search(grid, start, goal, region, opts, safetyPredicate, false);
        return search.advance(Integer.MAX_VALUE, Long.MAX_VALUE, () -> 0L);
    }

    /** Single-threaded continuation. A null result means the frontier is still pending. */
    public static final class Search {
        private final PathGrid grid;
        private final NodePos start;
        private final NodePos anchor;
        private final NavigationGoal goal;
        private final PathOptions options;
        private final SafetyPredicate safety;
        private final boolean hover;
        private final boolean allowHybridHover;
        private final boolean preferHover;
        private final PriorityQueue<SearchNode> open = new PriorityQueue<>(
                Comparator.comparingDouble((SearchNode node) -> node.fCost)
                        .thenComparingDouble(node -> node.fCost - node.gCost));
        private final Map<SearchKey, SearchNode> best = new HashMap<>();
        private final Set<SearchKey> closed = new HashSet<>();
        private SearchNode closest;
        private double closestDistance;
        private SearchNode current;
        private int nextGroup;
        private int nextTransition;
        private List<Transition> transitions = List.of();
        private int expanded;

        public Search(PathGrid grid, NodePos start, NodePos anchor, NavigationGoal goal,
                      PathOptions options, SafetyPredicate safety, boolean hover) {
            this(grid, start, anchor, goal, options, safety, hover, false, hover);
        }

        public Search(PathGrid grid, NodePos start, NodePos anchor, NavigationGoal goal,
                      PathOptions options, SafetyPredicate safety, boolean startAirborne,
                      boolean allowHybridHover, boolean preferHover) {
            this.grid = Objects.requireNonNull(grid, "grid");
            this.start = start;
            this.anchor = anchor;
            this.goal = goal;
            this.options = options;
            this.safety = safety != null ? safety : SafetyPredicate.ALLOW_ALL;
            this.hover = startAirborne && !allowHybridHover;
            this.allowHybridHover = allowHybridHover;
            this.preferHover = preferHover;
            SearchKey startKey = new SearchKey(start, startAirborne);
            closestDistance = goal.distance(grid.feet(start, startAirborne));
            closest = new SearchNode(startKey, null, null, 0, closestDistance);
            open.add(closest);
            best.put(startKey, closest);
        }

        public int expanded() {
            return expanded;
        }

        /** Only hand off a useful prefix. A detour with no gain still needs its frontier. */
        PathResult pursuitPrefix() {
            if (closest.parent == null || goal.distance(grid.feet(start, closest.key.airborne)) - closestDistance < 3.0) {
                return null;
            }
            return new PathResult(false, true, reconstructPath(closest), expanded, "pursuit_prefix");
        }

        public PathResult advance(int expansionAllowance, long deadline, LongSupplier clock) {
            int initialExpanded = expanded;
            while (clock.getAsLong() - deadline < 0) {
                if (current == null) {
                    if (open.isEmpty()) {
                        return new PathResult(false, false, List.of(), expanded, "no_path_found");
                    }
                    if (expanded >= Math.max(1, options.maxNodes())) {
                        return new PathResult(false, closest.parent != null, reconstructPath(closest),
                                expanded, "node_budget_reached");
                    }
                    if (expanded - initialExpanded >= expansionAllowance) {
                        return null;
                    }
                    SearchNode next = open.remove();
                    if (best.get(next.key) != next || !closed.add(next.key)) {
                        continue;
                    }
                    current = next;
                    expanded++;
                    Point feet = grid.feet(next.key.pos, next.key.airborne);
                    double distance = goal.distance(feet);
                    if (distance < closestDistance) {
                        closestDistance = distance;
                        closest = next;
                    }
                    if (goal.accepts(feet)) {
                        return new PathResult(true, false, reconstructPath(next), expanded, null);
                    }
                    if (distance <= 1.0 && goal.connector().test(feet)) {
                        List<PathStep> steps = new ArrayList<>(reconstructPath(next));
                        steps.add(new PathStep(anchor, next.key.airborne ? StepAction.HOVER : StepAction.WALK,
                                List.of(), null, null, goal.anchor()));
                        return new PathResult(true, false, List.copyOf(steps), expanded, null);
                    }
                    nextGroup = 0;
                } else if (nextTransition < transitions.size()) {
                    consider(transitions.get(nextTransition++));
                } else if (nextGroup < groupCountFor(current.key.airborne)) {
                    transitions = transitionsForGroup(current.key, nextGroup++);
                    nextTransition = 0;
                } else {
                    current = null;
                }
            }
            return null;
        }

        private int groupCountFor(boolean airborne) {
            if (airborne) {
                return allowHybridHover ? HOVER_NEIGHBORS.length + 1 : HOVER_NEIGHBORS.length;
            }
            return allowHybridHover ? 9 + HOVER_NEIGHBORS.length : 9;
        }

        private List<Transition> transitionsForGroup(SearchKey key, int group) {
            if (key.airborne) {
                if (group < HOVER_NEIGHBORS.length) {
                    return hoverTransitions(key.pos, group, false);
                }
                // Landing transition: airborne -> grounded at the same cell if supported
                if (isGroundSupportedForLanding(grid, key.pos)) {
                    return List.of(new Transition(key.pos, false, StepAction.WALK, 0.4, List.of(), null, null));
                }
                return List.of();
            }
            if (group < 9) {
                boolean virtualSupportBelow = current.stepFromParent != null
                        && current.stepFromParent.blockToPlace() != null
                        && current.stepFromParent.blockToPlace().equals(new NodePos(
                                current.key.pos.x(), current.key.pos.y() - 1, current.key.pos.z()));
                List<Transition> ground = generateTransitions(grid, key.pos, anchor, options, safety, group,
                        virtualSupportBelow);
                if (preferHover && allowHybridHover && !ground.isEmpty()) {
                    List<Transition> weighted = new ArrayList<>(ground.size());
                    for (Transition t : ground) {
                        weighted.add(new Transition(t.target, false, t.action, t.cost * 1.25,
                                t.blocksToBreak, t.blockToPlace, t.doorToOpen));
                    }
                    return weighted;
                }
                return ground;
            }
            // Takeoff transition: grounded -> airborne hover
            return hoverTransitions(key.pos, group - 9, true);
        }

        private double estimate(Point feet) {
            return goal.distance(feet) * (hover ? 1.12 : 1.0);
        }

        private List<Transition> hoverTransitions(NodePos pos, int group, boolean takeoff) {
            int[] offset = HOVER_NEIGHBORS[group];
            NodePos to = pos.offset(offset[0], offset[1], offset[2]);
            if (!grid.canHover(pos, to)) {
                return List.of();
            }
            double multiplier = (!allowHybridHover || preferHover) ? 1.0 : 1.15;
            double takeoffPenalty = takeoff ? (preferHover ? 0.35 : 2.2) : 0.0;
            double cost = pos.distanceTo(to) * multiplier + takeoffPenalty;
            return List.of(new Transition(to, true, StepAction.HOVER, cost, List.of(), null, null));
        }

        private void consider(Transition transition) {
            SearchKey targetKey = new SearchKey(transition.target, transition.airborne);
            if (closed.contains(targetKey)) {
                return;
            }
            double penalty = transition.target.equals(start) ? 0 : options.nodePenalties().getOrDefault(transition.target, 0.0);
            double placementPenalty = 0.0;
            if (transition.blockToPlace() != null && options.placementCost() != null) {
                double preferred = options.placementCost().applyAsDouble(transition.blockToPlace());
                if (Double.isFinite(preferred) && preferred > 0.0) {
                    placementPenalty = preferred;
                }
            }
            double cost = current.gCost + transition.cost + Math.max(0, penalty) + placementPenalty;
            SearchNode previous = best.get(targetKey);
            if (!Double.isFinite(cost) || (previous != null && cost >= previous.gCost)) {
                return;
            }
            PathStep step = new PathStep(transition.target, transition.action, transition.blocksToBreak,
                    transition.blockToPlace, transition.doorToOpen);
            if (!transition.airborne && !current.key.airborne && !grid.canTraverse(current.key.pos, step)) {
                return;
            }
            SearchNode next = new SearchNode(targetKey, current, step, cost,
                    cost + estimate(grid.feet(transition.target, transition.airborne)));
            best.put(targetKey, next);
            open.add(next);
        }

        private static boolean isGroundSupportedForLanding(PathGrid grid, NodePos pos) {
            Boolean exact = grid.isStandingPosition(pos);
            if (exact != null) {
                return exact;
            }
            return isPassableBody(grid, pos.x(), pos.y(), pos.z(), false)
                    && hasSupportOrWater(grid, pos.x(), pos.y(), pos.z());
        }
    }

    private static final int[][] HOVER_NEIGHBORS = hoverNeighbors();

    private static int[][] hoverNeighbors() {
        List<int[]> neighbors = new ArrayList<>(26);
        for (int y = -1; y <= 1; y++) {
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    if (x != 0 || y != 0 || z != 0) {
                        neighbors.add(new int[]{x, y, z});
                    }
                }
            }
        }
        return neighbors.toArray(int[][]::new);
    }

    private static List<Transition> generateTransitions(
            PathGrid grid,
            NodePos pos,
            NodePos goal,
            PathOptions opts,
            SafetyPredicate safety,
            int group,
            boolean virtualSupportBelow
    ) {
        List<Transition> out = new ArrayList<>(16);
        int x = pos.x();
        int y = pos.y();
        int z = pos.z();

        CellType hereFeet = grid.cellAt(x, y, z);
        CellType hereBelow = grid.cellAt(x, y - 1, z);
        boolean inWater = hereFeet == CellType.WATER;
        boolean onClimbable = hereFeet == CellType.CLIMBABLE || grid.cellAt(x, y + 1, z) == CellType.CLIMBABLE;
        boolean supportedBelow = isSolidSupport(hereBelow) || virtualSupportBelow;

        // 1. Cardinal moves (flat, step-up, drop, swim, water exit, destructive break, bridge)
        if (group < CARDINALS.length) {
            int[] dir = CARDINALS[group];
            int nx = x + dir[0];
            int nz = z + dir[1];
            addCardinalTransitions(grid, pos, nx, nz, goal, inWater, onClimbable, opts, safety, out,
                    virtualSupportBelow);
            return out;
        }

        // 2. Diagonal moves (strict corner clearance; non-destructive only to keep motion clean)
        if (group < CARDINALS.length + DIAGONALS.length) {
            int[] dir = DIAGONALS[group - CARDINALS.length];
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
            return out;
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

        // 5. Non-destructive pillar-up (decoupled from destructive breaking) and destructive dig-down
        if (opts.allowPlace() && opts.allowBridge()) {
            // Pillar straight up
            if (!inWater
                    && supportedBelow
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
        }
        if (opts.destructive()) {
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
            List<Transition> out,
            boolean virtualSupportBelow
    ) {
        int x = from.x();
        int y = from.y();
        int z = from.z();
        boolean supportedBelow = isSolidSupport(grid.cellAt(x, y - 1, z)) || virtualSupportBelow;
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

                // C. Bridge across air/water gap when placement scaffolding is enabled
                if (opts.allowPlace()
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
        } else if (grid.canWalkAroundShape(from, new NodePos(nx, y, nz))) {
            out.add(new Transition(new NodePos(nx, y, nz), StepAction.WALK, 1.0, List.of(), null, null));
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

        // E. Step-up (dy = +1) and 2-block jump-over (clearing 1-block-wide cables/pipes/low blocks)
        boolean onPartialStep = grid.cellAt(x, y, z) == CellType.PARTIAL_STEP;
        boolean hasOriginHeadroom = (!inWater || isPassableSingle(grid, x, y + 1, z, false))
                && isPassableSingle(grid, x, y + 2, z, false);
        if ((supportedBelow || onPartialStep || inWater || onClimbable)
                && hasOriginHeadroom
                && isPassableBody(grid, nx, y + 1, nz, false)
                && hasSupportOrWater(grid, nx, y + 1, nz)) {
            StepAction action = inWater ? StepAction.SWIM : StepAction.JUMP_UP;
            double cost = inWater
                    ? WATER_MOVE_COST + 0.5
                    : (onPartialStep ? PARTIAL_STEP_UP_COST : FULL_JUMP_UP_COST);
            out.add(new Transition(new NodePos(nx, y + 1, nz), action, cost, List.of(), null, null));
        }

        // F. 2-block jump-over across a 1-block-wide low obstacle (cable/pipe) or 1-block floor gap
        if (!inWater
                && (supportedBelow || onPartialStep)
                && hasOriginHeadroom
                && isPassableSingle(grid, nx, y + 1, nz, false)
                && isPassableSingle(grid, nx, y + 2, nz, false)) {
            CellType midCell = grid.cellAt(nx, y, nz);
            boolean midJumpable = midCell == CellType.SOLID
                    || (midCell == CellType.OPEN && !hasSupportOrWater(grid, nx, y, nz));
            if (midJumpable) {
                int jx = x + (nx - x) * 2;
                int jz = z + (nz - z) * 2;
                NodePos midPos = new NodePos(nx, y, nz);
                NodePos landPos = new NodePos(jx, y, jz);
                if (isPassableBody(grid, jx, y, jz, false)
                        && isPassableSingle(grid, jx, y + 2, jz, false)
                        && hasSupportOrWater(grid, jx, y, jz)
                        && grid.canJumpOver(from, midPos, landPos)) {
                    out.add(new Transition(landPos, StepAction.JUMP_UP, 1.75, List.of(), null, null));
                }
            }
        }

        if (opts.destructive()
                && !((supportedBelow || onPartialStep || inWater || onClimbable)
                        && hasOriginHeadroom
                        && isPassableBody(grid, nx, y + 1, nz, false)
                        && hasSupportOrWater(grid, nx, y + 1, nz))
                && (supportedBelow || onPartialStep || inWater)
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
        HOVER,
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
            NodePos doorToOpen,
            Point waypoint
    ) {
        boolean plainWalk() {
            return action == StepAction.WALK && doorToOpen == null && blocksToBreak.isEmpty() && blockToPlace == null;
        }

        public PathStep(NodePos pos, StepAction action, List<NodePos> blocksToBreak, NodePos blockToPlace,
                        NodePos doorToOpen) {
            this(pos, action, blocksToBreak, blockToPlace, doorToOpen, null);
        }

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
            Map<NodePos, Double> nodePenalties,
            boolean allowPlace,
            java.util.function.ToDoubleFunction<NodePos> placementCost
    ) {
        public PathOptions {
            nodePenalties = nodePenalties != null ? Map.copyOf(nodePenalties) : Map.of();
            if (placementCost == null) {
                placementCost = pos -> 0.0;
            }
        }

        /** Backwards-compatible constructor: destructive bridging historically enabled placement. */
        public PathOptions(
                int maxNodes,
                double tolerance,
                boolean destructive,
                boolean allowBridge,
                int maxSafeDrop,
                Map<NodePos, Double> nodePenalties
        ) {
            this(maxNodes, tolerance, destructive, allowBridge, maxSafeDrop, nodePenalties,
                    destructive, null);
        }

        public PathOptions(
                int maxNodes,
                double tolerance,
                boolean destructive,
                boolean allowBridge,
                int maxSafeDrop
        ) {
            this(maxNodes, tolerance, destructive, allowBridge, maxSafeDrop, Map.of(),
                    destructive, null);
        }

        public PathOptions withAllowPlace(boolean enabled) {
            return new PathOptions(maxNodes, tolerance, destructive, allowBridge, maxSafeDrop,
                    nodePenalties, enabled, placementCost);
        }

        public PathOptions withPlacementCost(java.util.function.ToDoubleFunction<NodePos> cost) {
            return new PathOptions(maxNodes, tolerance, destructive, allowBridge, maxSafeDrop,
                    nodePenalties, allowPlace, cost);
        }

        public static PathOptions defaults() {
            return new PathOptions(4096, 1.5, false, false, 3, Map.of(), false, null);
        }

        public static PathOptions placing(int maxNodes, double tolerance, boolean allowBridge, int maxSafeDrop,
                                          java.util.function.ToDoubleFunction<NodePos> placementCost) {
            return new PathOptions(maxNodes, tolerance, false, allowBridge, maxSafeDrop, Map.of(),
                    true, placementCost);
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
            boolean airborne,
            StepAction action,
            double cost,
            List<NodePos> blocksToBreak,
            NodePos blockToPlace,
            NodePos doorToOpen
    ) {
        Transition(
                NodePos target,
                StepAction action,
                double cost,
                List<NodePos> blocksToBreak,
                NodePos blockToPlace,
                NodePos doorToOpen
        ) {
            this(target, false, action, cost, blocksToBreak, blockToPlace, doorToOpen);
        }
    }

    private record SearchKey(NodePos pos, boolean airborne) {
    }

    private static final class SearchNode {
        final SearchKey key;
        final SearchNode parent;
        final PathStep stepFromParent;
        final double gCost;
        final double fCost;

        SearchNode(SearchKey key, SearchNode parent, PathStep stepFromParent, double gCost, double fCost) {
            this.key = key;
            this.parent = parent;
            this.stepFromParent = stepFromParent;
            this.gCost = gCost;
            this.fCost = fCost;
        }
    }
}
