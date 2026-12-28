package dev.aurelia.locomotion;

import dev.aurelia.locomotion.AStarPathfinder.PathOptions;
import dev.aurelia.locomotion.AStarPathfinder.PathResult;
import dev.aurelia.locomotion.AStarPathfinder.Search;
import dev.aurelia.locomotion.AStarPathfinder.PathStep;
import dev.aurelia.locomotion.AStarPathfinder.StepAction;
import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.InMemoryGrid;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.locomotion.TraversalGeometry.Box;
import dev.aurelia.locomotion.TraversalGeometry.Point;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class IncrementalNavigationTest {
    @Test
    void pursuitLooksAheadFromActualFeetAndNeverAimsThroughTheFloor() {
        Point start = new Point(15.48, -60, 75.12);
        Point ahead = PursuitPolicy.lookAhead(start, new Point(53.07, -60, 75.12));
        assertEquals(4.0, start.distance(ahead), 1e-8);
        assertEquals(start.y(), ahead.y());
        assertEquals(start.z(), ahead.z());
        assertNull(PursuitPolicy.lookAhead(start, start.atHeight(-56)));
        assertNull(PursuitPolicy.lookAhead(start, new Point(53, -64, 75)));
        Box body = new Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3);
        assertFalse(TraversalGeometry.clear(bounds -> List.of(block(17, -60, 75)), body, start, ahead));
        assertFalse(TraversalGeometry.supportedRun(bounds -> List.of(block(15, -61, 75)), body, start, ahead));
    }

    @Test
    void pursuitCanStartWalkingBeforeAFullLongRouteIsAvailable() {
        Search search = groundSearch(new InMemoryGrid(-1), new NodePos(0, 0, 0), new NodePos(38, 0, 0), 2048);
        assertNull(search.advance(2, Long.MAX_VALUE, () -> 0));
        assertNull(search.pursuitPrefix());
        assertNull(search.advance(5, Long.MAX_VALUE, () -> 0));
        PathResult prefix = search.pursuitPrefix();
        assertNotNull(prefix);
        assertTrue(prefix.partial());
        assertFalse(prefix.found());
        assertEquals(new NodePos(6, 0, 0), prefix.steps().getLast().pos());
    }

    @Test
    void clockYieldPreservesNeighborWorkAndSharesAnExplicitExpansionAllowance() {
        NodePos target = new NodePos(48, 0, 0);
        Search search = groundSearch(new InMemoryGrid(-1), new NodePos(0, 0, 0), target, 128);
        AtomicLong clock = new AtomicLong();
        assertNull(search.advance(8, 1, clock::getAndIncrement));
        assertEquals(1, search.expanded());
        assertNull(search.advance(0, 20, clock::getAndIncrement));
        assertEquals(1, search.expanded());

        PathResult result = null;
        for (int tick = 0; result == null && tick < 250; tick++) {
            int before = search.expanded();
            result = search.advance(4, clock.get() + 35, clock::getAndIncrement);
            assertTrue(search.expanded() - before <= 4);
        }
        assertNotNull(result);
        assertTrue(result.found());
        assertEquals(target, result.steps().getLast().pos());
    }

    @Test
    void explicitCapProducesAdvancingCorridorSegmentsAndNeverReportsPartialArrival() {
        NodePos start = new NodePos(0, 0, 0);
        NodePos target = new NodePos(350, 0, 0);
        PartialPathGuard guard = new PartialPathGuard();
        int partials = 0;
        for (int segment = 0; segment < 4; segment++) {
            Search search = groundSearch(new InMemoryGrid(-1), start, target, 128);
            PathResult path = search.advance(256, Long.MAX_VALUE, () -> 0);
            assertNotNull(path);
            if (path.found()) {
                assertEquals(target, path.steps().getLast().pos());
                break;
            }
            assertTrue(path.partial());
            assertEquals(128, path.nodesExpanded());
            start = path.steps().getLast().pos();
            assertTrue(guard.recordAdvancingSegment(start.x(), start.y(), start.z(), start.distanceTo(target)).allowed());
            partials++;
        }
        assertEquals(2, partials);
        assertFalse(guard.recordAdvancingSegment(start.x(), start.y(), start.z(), start.distanceTo(target)).allowed());
    }

    @Test
    void uShapedObstacleRequiresFirstMovingFartherFromTheGoal() {
        InMemoryGrid grid = new InMemoryGrid(-1)
                .fillBox(-3, 0, -2, 3, 2, -2, CellType.SOLID)
                .fillBox(-3, 0, 2, 3, 2, 2, CellType.SOLID)
                .fillBox(3, 0, -2, 3, 2, 2, CellType.SOLID);
        NodePos start = new NodePos(1, 0, 0);
        NodePos target = new NodePos(5, 0, 0);
        PathResult result = groundSearch(grid, start, target, 4096).advance(4096, Long.MAX_VALUE, () -> 0);
        assertNotNull(result);
        assertTrue(result.found());
        assertTrue(result.steps().getFirst().pos().distanceTo(target) > start.distanceTo(target));
    }

    @Test
    void elevatedOffsetOpeningRoutesHoverAndSealedSpaceExhaustsItsFrontier() {
        NodePos start = new NodePos(0, 0, 0);
        NodePos target = new NodePos(7, 3, 0);
        for (boolean sealed : List.of(false, true)) {
            List<Box> room = new ArrayList<>();
            for (int y = 0; y <= 6; y++) {
                for (int z = -4; z <= 4; z++) {
                    if (sealed || z != 3 || (y != 3 && y != 4)) {
                        room.add(block(5, y, z));
                    }
                }
            }
            PathGrid grid = new PathGrid() {
                @Override
                public CellType cellAt(int x, int y, int z) {
                    return CellType.OPEN;
                }

                @Override
                public boolean canHover(NodePos from, NodePos to) {
                    if (to.x() < -2 || to.x() > 8 || to.y() < 0 || to.y() > 4 || Math.abs(to.z()) > 3) {
                        return false;
                    }
                    Point a = Point.center(from);
                    Point b = Point.center(to);
                    return TraversalGeometry.clear(bounds -> room, new Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3),
                            a.atHeight(a.y() + 0.1), b.atHeight(b.y() + 0.1));
                }
            };

            NavigationGoal goal = NavigationGoal.near(Point.center(target), 0.1);
            Search search = new Search(grid, start, target, goal, new PathOptions(4096, 0.1, false, false, 3),
                    PathGrid.SafetyPredicate.DENY_ALL, true);
            PathResult result = search.advance(4096, Long.MAX_VALUE, () -> 0);
            assertNotNull(result);
            assertEquals(!sealed, result.found());
            assertFalse(result.partial());
            if (sealed) {
                assertEquals("no_path_found", result.failureReason());
            } else {
                assertTrue(result.steps().stream().anyMatch(step -> step.pos().equals(new NodePos(5, 3, 3))));
            }
        }
    }

    @Test
    void pursuitRefreshesAtMostTwentyTimesOverAHundredTicks() {
        long lastRefresh = -5;
        int refreshes = 0;
        for (long tick = 0; tick < 100; tick++) {
            if (PursuitPolicy.shouldRefresh(4.0, tick, lastRefresh, false)) {
                lastRefresh = tick;
                refreshes++;
            }
        }
        assertEquals(20, refreshes);
        assertFalse(PursuitPolicy.shouldRefresh(0.25, 120, lastRefresh, false));
    }

    @Test
    void movingOwnerCannotRestartAnUnfinishedSearchEveryFiveTicks() {
        NodePos start = new NodePos(0, 0, 0);
        NodePos anchor = new NodePos(32, 0, 0);
        Search search = groundSearch(new InMemoryGrid(-1), start, anchor, 128);
        PathResult result = null;
        int tick = 0;
        while (result == null && tick < 100) {
            tick++;
            double shift = tick * 0.25;
            assertFalse(PursuitPolicy.shouldRefresh(shift * shift, tick, 0, true));
            result = search.advance(1, Long.MAX_VALUE, () -> 0);
        }
        assertTrue(tick > 5);
        assertNotNull(result);
        assertTrue(result.found());
        assertTrue(PursuitPolicy.shouldRefresh(Math.pow(tick * 0.25, 2), tick, 0, false));
    }

    @Test
    void smoothingOnlySkipsUnconditionalWalkingSteps() {
        NodePos pos = new NodePos(1, 0, 0);
        for (StepAction action : StepAction.values()) {
            assertEquals(action == StepAction.WALK,
                    new PathStep(pos, action, List.of(), null).plainWalk());
        }
        assertFalse(new PathStep(pos, StepAction.WALK, List.of(pos), null).plainWalk());
        assertFalse(new PathStep(pos, StepAction.WALK, List.of(), pos).plainWalk());
        assertFalse(new PathStep(pos, StepAction.WALK, List.of(), null, pos).plainWalk());
    }

    private static Search groundSearch(PathGrid grid, NodePos start, NodePos target, int cap) {
        return new Search(grid, start, target, NavigationGoal.near(Point.center(target), 0.1),
                new PathOptions(cap, 0.1, false, false, 3), PathGrid.SafetyPredicate.DENY_ALL, false);
    }

    private static Box block(int x, int y, int z) {
        return new Box(x, y, z, x + 1, y + 1, z + 1);
    }
}
