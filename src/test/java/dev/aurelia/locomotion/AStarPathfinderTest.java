package dev.aurelia.locomotion;

import dev.aurelia.locomotion.AStarPathfinder.PathOptions;
import dev.aurelia.locomotion.AStarPathfinder.PathResult;
import dev.aurelia.locomotion.AStarPathfinder.StepAction;
import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.InMemoryGrid;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.locomotion.PathGrid.SafetyPredicate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AStarPathfinderTest {

    @Test
    void findsFlatWalkAndJumpAndSafeDropPath() {
        InMemoryGrid grid = new InMemoryGrid(63);
        // Step-up ledge at x=2 (solid block at y=64, top standing spot y=65)
        grid.fillBox(2, 64, -2, 3, 64, 2, CellType.SOLID);
        // Drop back to y=64 at x=4..6

        PathResult result = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(6, 64, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );

        assertTrue(result.found());
        assertFalse(result.steps().isEmpty());
        assertEquals(new NodePos(6, 64, 0), result.steps().get(result.steps().size() - 1).pos());
        assertTrue(result.steps().stream().anyMatch(s -> s.action() == StepAction.JUMP_UP));
        assertTrue(result.steps().stream().anyMatch(s -> s.action() == StepAction.DROP));
    }

    @Test
    void navigatesWaterPoolAndExitsOntoDryShore() {
        InMemoryGrid grid = new InMemoryGrid(63);
        // Carve a 3-wide water channel at x=2..4, y=63
        grid.fillBox(2, 63, -2, 4, 63, 2, CellType.WATER);
        grid.fillBox(2, 62, -2, 4, 62, 2, CellType.SOLID);

        PathResult result = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(6, 64, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );

        assertTrue(result.found());
        assertTrue(result.steps().stream().anyMatch(s -> s.action() == StepAction.SWIM));
        assertEquals(new NodePos(6, 64, 0), result.steps().get(result.steps().size() - 1).pos());
    }

    @Test
    void climbsLadderToElevatedPlatform() {
        InMemoryGrid grid = new InMemoryGrid(63);
        // Solid tower at x=2, y=64..67 with ladder on x=1, y=64..67
        grid.fillBox(2, 64, 0, 3, 67, 0, CellType.SOLID);
        for (int y = 64; y <= 67; y++) {
            grid.setCell(1, y, 0, CellType.CLIMBABLE);
        }

        PathResult result = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(2, 68, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );

        assertTrue(result.found());
        assertTrue(result.steps().stream().anyMatch(s -> s.action() == StepAction.CLIMB));
    }

    @Test
    void destructiveModeBreaksNaturalWallButRespectsSafetyBlockedCells() {
        InMemoryGrid grid = new InMemoryGrid(63);
        // Tall sealed wall at x=2 blocking z=-5..5
        grid.fillBox(2, 64, -5, 2, 68, 5, CellType.SOLID);
        // Side containment so A* must go through x=2
        grid.fillBox(-1, 64, -5, 5, 68, -5, CellType.SOLID);
        grid.fillBox(-1, 64, 5, 5, 68, 5, CellType.SOLID);
        grid.fillBox(-1, 64, -5, -1, 68, 5, CellType.SOLID);
        grid.fillBox(5, 64, -5, 5, 68, 5, CellType.SOLID);

        // Non-destructive cannot pass
        PathResult nonDestructive = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(4, 64, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(nonDestructive.found());

        // Destructive with full safety denial is blocked
        PathResult denied = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(4, 64, 0),
                new PathOptions(512, 0.5, true, false, 3),
                SafetyPredicate.DENY_ALL
        );
        assertFalse(denied.found());

        // Destructive with z=0 protected routes through z=1 instead!
        SafetyPredicate protectCenter = (x, y, z, isBreak) -> !(x == 2 && z == 0);
        PathResult routedAroundProtected = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(4, 64, 0),
                new PathOptions(512, 0.5, true, false, 3),
                protectCenter
        );
        assertTrue(routedAroundProtected.found());
        assertTrue(routedAroundProtected.steps().stream().anyMatch(s -> s.action() == StepAction.BREAK_AND_WALK));
        assertTrue(routedAroundProtected.steps().stream()
                .flatMap(s -> s.blocksToBreak().stream())
                .noneMatch(pos -> pos.x() == 2 && pos.z() == 0));
    }

    @Test
    void destructiveBridgingCrossesDeepChasmWhenAllowed() {
        InMemoryGrid grid = new InMemoryGrid(63);
        // Deep chasm at x=2..3 inside a walled corridor (cannot walk around)
        grid.fillBox(2, 50, -3, 3, 63, 3, CellType.OPEN);
        grid.fillBox(-1, 64, -3, 6, 68, -3, CellType.SOLID);
        grid.fillBox(-1, 64, 3, 6, 68, 3, CellType.SOLID);
        grid.fillBox(-1, 64, -3, -1, 68, 3, CellType.SOLID);
        grid.fillBox(6, 64, -3, 6, 68, 3, CellType.SOLID);

        PathResult withoutBridge = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(5, 64, 0),
                new PathOptions(400, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(withoutBridge.found());

        PathResult withBridge = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(5, 64, 0),
                new PathOptions(512, 0.5, true, true, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(withBridge.found());
        assertTrue(withBridge.steps().stream().anyMatch(s -> s.action() == StepAction.BRIDGE_AND_WALK && s.blockToPlace() != null));
    }

    @Test
    void enforcesNodeBudgetCapAndReturnsPartialProgress() {
        InMemoryGrid grid = new InMemoryGrid(63);

        PathResult capped = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(200, 64, 0),
                new PathOptions(40, 1.0, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );

        assertFalse(capped.found());
        assertTrue(capped.partial());
        assertEquals(40, capped.nodesExpanded());
        assertEquals("node_budget_reached", capped.failureReason());
        assertFalse(capped.steps().isEmpty());
        assertTrue(capped.steps().get(capped.steps().size() - 1).pos().x() > 0);
    }
}
