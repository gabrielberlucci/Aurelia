package dev.aurelia.locomotion;

import dev.aurelia.locomotion.AStarPathfinder.PathOptions;
import dev.aurelia.locomotion.AStarPathfinder.PathResult;
import dev.aurelia.locomotion.AStarPathfinder.Search;
import dev.aurelia.locomotion.AStarPathfinder.StepAction;
import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.InMemoryGrid;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.locomotion.TraversalGeometry.Box;
import dev.aurelia.locomotion.TraversalGeometry.Point;
import dev.aurelia.locomotion.TraversalGeometry.Shapes;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deterministic Tier 1 fixtures for m28 Baritone-grade movement, off-center micro-offsets around
 * thin modded shapes, continuous steering, strict jump gating, non-destructive 3D enclosure escape
 * (Mekanism SPS open & sealed), unified ground<->hover routing, and long-route chaining.
 */
class BaritoneNavigationFixtureTest {

    private static final Box BODY = new Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3);
    private static final Box FLOOR = new Box(-20, -1, -20, 20, 0, 20);

    @Test
    void offCenterMicroOffsetNavigatesAroundSideProtrudingCableAndPane() {
        // Side-protruding Mekanism cable on north edge [0.0..0.28] of cell (1, 0, 0)
        // Center (1.5, 0, 0.5) has player box Z in [0.2..0.8] -> collides with [0.0..0.28]!
        Shapes sideCable = bounds -> List.of(FLOOR, new Box(1.0, 0.25, 0.0, 2.0, 0.50, 0.28));
        Point center = new Point(1.5, 0.0, 0.5);
        assertFalse(TraversalGeometry.clear(sideCable, BODY, center, center));

        Point offset = TraversalGeometry.findStandingPoint(sideCable, BODY, new NodePos(1, 0, 0));
        assertNotNull(offset, "Off-center micro-offset should find clear standing point next to side cable");
        assertTrue(offset.z() > 0.58, "Standing point should shift away from the north cable: z=" + offset.z());
        assertTrue(TraversalGeometry.clear(sideCable, BODY, offset, offset));
        assertTrue(TraversalGeometry.supportedRun(sideCable, BODY, offset, offset));

        // Thin glass pane / machine collar on west edge [1.0..1.25] of cell (1, 0, 0)
        Shapes westPane = bounds -> List.of(FLOOR, new Box(1.0, 0.0, 0.0, 1.25, 1.8, 1.0));
        Point paneOffset = TraversalGeometry.findStandingPoint(westPane, BODY, new NodePos(1, 0, 0));
        assertNotNull(paneOffset);
        assertTrue(paneOffset.x() > 1.55);
        assertTrue(TraversalGeometry.clear(westPane, BODY, paneOffset, paneOffset));
    }

    @Test
    void continuousSteeringPreservesMomentumOnGentleTurnsAndGatesJumpsStrictly() {
        // Straight run and gentle 30-degree turn: never brake
        assertFalse(TraversalGeometry.shouldBrakeOnTurn(0.25, 0.0, 1.0, 0.0));
        assertFalse(TraversalGeometry.shouldBrakeOnTurn(0.25, 0.0, 0.86, 0.5));
        assertTrue(TraversalGeometry.shouldFlowThroughWaypoint(1.0, 0.0, 0.86, 0.5));

        // Sharp reversal (> 120 degrees): brake cleanly
        assertTrue(TraversalGeometry.shouldBrakeOnTurn(0.25, 0.0, -0.8, 0.1));
        assertFalse(TraversalGeometry.shouldFlowThroughWaypoint(1.0, 0.0, -1.0, 0.0));

        // Strict jump gating: zero spurious jumps on flat walk, cable grazing, open door, drop, or hover
        assertFalse(TraversalGeometry.shouldJump(StepAction.WALK, 0.0, 0.8, true, false, false));
        assertFalse(TraversalGeometry.shouldJump(StepAction.WALK, 0.5, 0.8, true, false, false));
        assertFalse(TraversalGeometry.shouldJump(StepAction.OPEN_DOOR, 0.0, 0.8, true, false, false));
        assertFalse(TraversalGeometry.shouldJump(StepAction.DROP, -1.0, 0.8, true, false, false));
        assertFalse(TraversalGeometry.shouldJump(StepAction.HOVER, 1.0, 0.8, true, false, false));

        // Validated jump up (> 0.6 step height), climb, and water exit DO jump
        assertTrue(TraversalGeometry.shouldJump(StepAction.JUMP_UP, 1.0, 1.0, true, false, false));
        assertTrue(TraversalGeometry.shouldJump(StepAction.JUMP_UP, 0.5, 1.0, true, false, false),
                "Jumping onto a 0.50-tall suspended cable must trigger jump");
        assertTrue(TraversalGeometry.shouldJump(StepAction.JUMP_UP, 0.0, 2.0, true, false, false),
                "2-block jump-over across a cable must trigger jump");
        assertFalse(TraversalGeometry.shouldJump(StepAction.JUMP_UP, 0.05, 1.0, true, false, false));
        assertTrue(TraversalGeometry.shouldJump(StepAction.CLIMB, 1.0, 0.2, false, false, true));
        assertTrue(TraversalGeometry.shouldJump(StepAction.SWIM, 0.5, 0.8, false, true, false));

        // Water-surface exit gate: SWIM waypoints outside water wait until feet leave water;
        // underwater SWIM waypoints and dry steps advance normally.
        assertTrue(TraversalGeometry.requiresLeavingWaterBeforeAdvance(StepAction.SWIM, true, false));
        assertFalse(TraversalGeometry.requiresLeavingWaterBeforeAdvance(StepAction.SWIM, true, true));
        assertFalse(TraversalGeometry.requiresLeavingWaterBeforeAdvance(StepAction.SWIM, false, false));
        assertFalse(TraversalGeometry.requiresLeavingWaterBeforeAdvance(StepAction.WALK, true, false));
    }

    @Test
    void jumpsOverOrOntoSuspendedCableInsteadOfBreakingIt() {
        Shapes cableRow = bounds -> List.of(FLOOR, new Box(1.0, 0.25, -5.0, 2.0, 0.50, 5.0));
        Point start = new Point(0.5, 0.0, 0.5);
        Point land = new Point(2.5, 0.0, 0.5);

        // Standing on top of the suspended cable at (1, 1, 0) resolves to y = 0.50
        Point cableTop = TraversalGeometry.findLowObstacleTopPoint(cableRow, BODY, new NodePos(1, 1, 0));
        assertNotNull(cableTop);
        assertEquals(0.50, cableTop.y(), 1e-6);

        // 2-block jump arc clears the 1-block-wide suspended cable cleanly
        assertTrue(TraversalGeometry.jumpOverClear(cableRow, BODY, start, land));

        // Even with destructive=true, A* jumps over the cable (cost 1.75) instead of breaking it (cost 5.5)
        InMemoryGrid base = new InMemoryGrid(-1).fillBox(1, 0, -5, 1, 0, 5, CellType.SOLID);
        PathGrid cableGrid = new PathGrid() {
            @Override
            public CellType cellAt(int x, int y, int z) {
                return base.cellAt(x, y, z);
            }

            @Override
            public boolean canJumpOver(NodePos from, NodePos obstacle, NodePos to) {
                return TraversalGeometry.jumpOverClear(cableRow, BODY, Point.center(from), Point.center(to));
            }
        };

        PathResult path = AStarPathfinder.findPath(
                cableGrid,
                new NodePos(0, 0, 0),
                new NodePos(3, 0, 0),
                new PathOptions(512, 0.25, true, false, 3),
                PathGrid.SafetyPredicate.ALLOW_ALL
        );
        assertTrue(path.found());
        assertTrue(path.steps().stream().allMatch(step -> step.blocksToBreak().isEmpty()),
                "Companion must jump over cables instead of breaking them");
        assertTrue(path.steps().stream().anyMatch(step -> step.action() == StepAction.JUMP_UP),
                "Path across cable should use JUMP_UP");
    }

    @Test
    void longRangeClearAirCorridorSweepsBeyondLegacyEightBlockCap() {
        Shapes openAirWithFarPillar = bounds -> List.of(FLOOR, new Box(80, 0, -1, 81, 30, 1));
        Point start = new Point(0.5, 5.0, 0.5);
        Point clearFar = new Point(60.5, 12.0, 0.5);
        Point blockedFar = new Point(90.5, 12.0, 0.5);

        assertTrue(TraversalGeometry.clearCorridor(openAirWithFarPillar, BODY, start, clearFar, 6.0));
        assertFalse(TraversalGeometry.clearCorridor(openAirWithFarPillar, BODY, start, blockedFar, 6.0));
    }

    @Test
    void mekanismSpsEnclosureWithRearOrElevatedOpeningEscapesNonDestructively() {
        // 7x7x7 Mekanism SPS shell: x,z in [-3..3], y in [0..6], hollow interior [-2..2], y in [1..5]
        InMemoryGrid spsGroundExit = buildSpsShell();
        // Carve 1x2 exit on the WEST wall (x = -3, y = 1..2, z = 0) opposite an East goal (+15, 1, 0)
        spsGroundExit.setCell(-3, 1, 0, CellType.OPEN);
        spsGroundExit.setCell(-3, 2, 0, CellType.OPEN);

        EnclosureEscapeSolver.EscapeResult groundEscape = EnclosureEscapeSolver.findEscape(
                spsGroundExit, new NodePos(0, 1, 0), false, 512, 6, 6, spsBlockInfo());
        assertEquals(EnclosureEscapeSolver.Status.ESCAPED, groundEscape.status());
        assertFalse(groundEscape.steps().isEmpty());
        assertTrue(groundEscape.steps().stream().allMatch(step -> step.blocksToBreak().isEmpty()),
                "Escape solver must remain strictly non-destructive");
        assertTrue(groundEscape.steps().stream().anyMatch(step -> step.pos().equals(new NodePos(-3, 1, 0))),
                "Escape route should exit through the rear West opening");

        // Elevated 1x2 wall/ceiling opening at (-3, 4..5, 0) reachable only via hover flight
        InMemoryGrid spsHoverExit = buildSpsShell();
        spsHoverExit.setCell(-3, 4, 0, CellType.OPEN);
        spsHoverExit.setCell(-3, 5, 0, CellType.OPEN);
        PathGrid hoverGrid = new HoverCapableGrid(spsHoverExit);

        EnclosureEscapeSolver.EscapeResult hoverEscape = EnclosureEscapeSolver.findEscape(
                hoverGrid, new NodePos(0, 1, 0), true, 512, 6, 6, spsBlockInfo());
        assertEquals(EnclosureEscapeSolver.Status.ESCAPED, hoverEscape.status());
        assertTrue(hoverEscape.steps().stream().allMatch(step -> step.blocksToBreak().isEmpty()));
        assertTrue(hoverEscape.steps().stream().anyMatch(step -> step.action() == StepAction.HOVER));
        assertTrue(hoverEscape.steps().stream().anyMatch(step -> step.pos().x() <= -4),
                "Hover escape must clear the elevated opening to the exterior");
    }

    @Test
    void hermeticallySealedSpsReturnsTrappedWithCompactBlockageSummary() {
        InMemoryGrid sealedSps = buildSpsShell();
        PathGrid hoverGrid = new HoverCapableGrid(sealedSps);

        EnclosureEscapeSolver.EscapeResult result = EnclosureEscapeSolver.findEscape(
                hoverGrid, new NodePos(0, 1, 0), true, 512, 8, 6, spsBlockInfo());

        assertEquals(EnclosureEscapeSolver.Status.TRAPPED, result.status());
        assertTrue(result.steps().isEmpty());
        assertNotNull(result.blockage());
        SpatialBlockageSummary summary = result.blockage();
        assertEquals(-2, summary.minX());
        assertEquals(2, summary.maxX());
        assertTrue(summary.enclosedVolume() > 0 && summary.enclosedVolume() <= 125);
        assertTrue(summary.dominantBlocks().contains("mekanism:sps_casing")
                || summary.dominantBlocks().contains("mekanism:structural_glass"));
        assertTrue(summary.blockedDirections().containsAll(List.of("north", "south", "east", "west", "up", "down")));
        assertTrue(summary.breakingRequiresConfirmation());

        Map<String, Object> serialized = summary.toMap();
        assertNotNull(serialized.get("bounds"));
        assertEquals(summary.enclosedVolume(), serialized.get("enclosed_volume"));
        assertEquals(true, serialized.get("breaking_requires_confirmation"));
    }

    @Test
    void unifiedGroundHoverSearchTakesOffOverBarrierAndLandsBackOnGround() {
        InMemoryGrid base = new InMemoryGrid(0);
        // Tall 4-block solid wall across X = 4 from Z = -10..10 (no ground path around within budget)
        base.fillBox(4, 1, -10, 4, 4, 10, CellType.SOLID);
        PathGrid hybridGrid = new HoverCapableGrid(base);

        NodePos start = new NodePos(0, 1, 0);
        NodePos target = new NodePos(14, 1, 0);
        Search search = new Search(
                hybridGrid,
                start,
                target,
                NavigationGoal.near(Point.center(target), 0.25),
                new PathOptions(4096, 0.25, false, false, 3),
                PathGrid.SafetyPredicate.DENY_ALL,
                false,
                true,
                false
        );
        PathResult result = search.advance(4096, Long.MAX_VALUE, () -> 0L);
        assertNotNull(result);
        assertTrue(result.found(), "Unified ground<->hover route should clear the 4-block barrier");
        assertTrue(result.steps().stream().anyMatch(s -> s.action() == StepAction.HOVER),
                "Route should take off into hover to clear the wall");
        assertTrue(result.steps().stream().anyMatch(s -> s.action() == StepAction.WALK),
                "Route should combine ground walking with hover flight");
        assertEquals(StepAction.WALK, result.steps().getLast().action(),
                "Route should land cleanly back on ground at the grounded target");
    }

    @Test
    void longRouteOverSixtyBlocksChainsAcrossAdvancingSegments() {
        InMemoryGrid grid = new InMemoryGrid(0);
        NodePos start = new NodePos(0, 1, 0);
        NodePos target = new NodePos(68, 1, 0);
        PartialPathGuard guard = new PartialPathGuard(24, 2, 1.5, 1.5);

        NodePos cursor = start;
        boolean arrived = false;
        for (int segment = 0; segment < 12; segment++) {
            Search search = new Search(
                    grid, cursor, target,
                    NavigationGoal.near(Point.center(target), 1.0),
                    new PathOptions(96, 1.0, false, false, 3),
                    PathGrid.SafetyPredicate.DENY_ALL,
                    false
            );
            PathResult result = search.advance(256, Long.MAX_VALUE, () -> 0L);
            assertNotNull(result);
            if (result.found()) {
                arrived = true;
                break;
            }
            assertTrue(result.partial());
            cursor = result.steps().getLast().pos();
            assertTrue(guard.recordAdvancingSegment(
                    cursor.x(), cursor.y(), cursor.z(), cursor.distanceTo(target)).allowed());
        }
        assertTrue(arrived, "Long >60-block route should chain cleanly to arrival");
    }

    private static InMemoryGrid buildSpsShell() {
        InMemoryGrid grid = new InMemoryGrid(0);
        // Solid walls on all 4 sides + roof at y = 6
        grid.fillBox(-3, 1, -3, 3, 6, -3, CellType.SOLID);
        grid.fillBox(-3, 1, 3, 3, 6, 3, CellType.SOLID);
        grid.fillBox(-3, 1, -3, -3, 6, 3, CellType.SOLID);
        grid.fillBox(3, 1, -3, 3, 6, 3, CellType.SOLID);
        grid.fillBox(-3, 6, -3, 3, 6, 3, CellType.SOLID);
        return grid;
    }

    private static EnclosureEscapeSolver.BlockInfo spsBlockInfo() {
        return new EnclosureEscapeSolver.BlockInfo() {
            @Override
            public String blockId(int x, int y, int z, CellType cellType) {
                boolean isCorner = Math.abs(x) == 3 && Math.abs(z) == 3 || y == 0 || y == 6;
                return isCorner ? "mekanism:sps_casing" : "mekanism:structural_glass";
            }

            @Override
            public boolean requiresConfirmationToBreak(int x, int y, int z) {
                return true;
            }
        };
    }

    private static final class HoverCapableGrid implements PathGrid {
        private final PathGrid delegate;

        HoverCapableGrid(PathGrid delegate) {
            this.delegate = delegate;
        }

        @Override
        public CellType cellAt(int x, int y, int z) {
            return delegate.cellAt(x, y, z);
        }

        @Override
        public boolean canHover(NodePos from, NodePos to) {
            // Require clear 2-block-tall body at destination and along cardinal corner projections
            if (cellAt(to.x(), to.y(), to.z()) != CellType.OPEN
                    || cellAt(to.x(), to.y() + 1, to.z()) != CellType.OPEN) {
                return false;
            }
            if (from.x() != to.x() && from.z() != to.z()) {
                if (cellAt(to.x(), to.y(), from.z()) != CellType.OPEN
                        || cellAt(from.x(), to.y(), to.z()) != CellType.OPEN) {
                    return false;
                }
            }
            return true;
        }
    }
}
