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

    @Test
    void walksAcrossPartialStepWithHeadroomAndBlocksLowCeiling() {
        InMemoryGrid openSlab = new InMemoryGrid(63);
        openSlab.fillBox(-1, 64, -2, 5, 68, -2, CellType.SOLID);
        openSlab.fillBox(-1, 64, 2, 5, 68, 2, CellType.SOLID);
        openSlab.setCell(2, 64, 0, CellType.PARTIAL_STEP);
        openSlab.setCell(3, 64, 0, CellType.SOLID); // step up onto y=65 from slab

        PathResult path = AStarPathfinder.findPath(
                openSlab,
                new NodePos(0, 64, 0),
                new NodePos(3, 65, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(path.found());
        assertTrue(path.steps().stream().anyMatch(s -> s.pos().equals(new NodePos(2, 64, 0)) && s.action() == StepAction.WALK));
        assertTrue(path.steps().stream().anyMatch(s -> s.pos().equals(new NodePos(3, 65, 0)) && s.action() == StepAction.JUMP_UP));

        // Low ceiling at y=66 above bottom slab at y=64 must block entry (0.5 + 1.8 = 2.3 head height)
        InMemoryGrid lowCeiling = new InMemoryGrid(63);
        lowCeiling.fillBox(-1, 64, -2, 4, 68, -2, CellType.SOLID);
        lowCeiling.fillBox(-1, 64, 2, 4, 68, 2, CellType.SOLID);
        lowCeiling.fillBox(-1, 64, -2, -1, 68, 2, CellType.SOLID);
        lowCeiling.fillBox(4, 64, -2, 4, 68, 2, CellType.SOLID);
        lowCeiling.setCell(4, 64, 0, CellType.OPEN);
        lowCeiling.setCell(4, 65, 0, CellType.OPEN);
        lowCeiling.fillBox(5, 64, -1, 5, 68, 1, CellType.SOLID);
        lowCeiling.fillBox(2, 64, -1, 2, 68, 1, CellType.SOLID);
        lowCeiling.setCell(2, 64, 0, CellType.PARTIAL_STEP);
        lowCeiling.setCell(2, 65, 0, CellType.OPEN);
        lowCeiling.setCell(2, 66, 0, CellType.SOLID);

        PathResult blocked = AStarPathfinder.findPath(
                lowCeiling,
                new NodePos(0, 64, 0),
                new NodePos(4, 64, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(blocked.found());
    }

    @Test
    void opensHandOpenableDoorAndFenceGateButBlocksDeniedOrIronDoor() {
        InMemoryGrid doorGrid = new InMemoryGrid(63);
        // Sealed room with doorway at x=2, z=0 holding a 2-high closed wooden door
        doorGrid.fillBox(-1, 64, -3, 5, 68, -3, CellType.SOLID);
        doorGrid.fillBox(-1, 64, 3, 5, 68, 3, CellType.SOLID);
        doorGrid.fillBox(-1, 64, -3, -1, 68, 3, CellType.SOLID);
        doorGrid.fillBox(5, 64, -3, 5, 68, 3, CellType.SOLID);
        doorGrid.fillBox(2, 64, -3, 2, 68, 3, CellType.SOLID);
        doorGrid.setCell(2, 64, 0, CellType.DOOR_CLOSED);
        doorGrid.setCell(2, 65, 0, CellType.DOOR_CLOSED);

        PathResult woodDoor = AStarPathfinder.findPath(
                doorGrid,
                new NodePos(0, 64, 0),
                new NodePos(4, 64, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(woodDoor.found());
        assertTrue(woodDoor.steps().stream().anyMatch(s ->
                s.action() == StepAction.OPEN_DOOR && new NodePos(2, 64, 0).equals(s.doorToOpen())));

        // Foreign-claim INTERACT denial blocks traversing the door
        doorGrid.denyDoorInteract(2, 64, 0);
        PathResult deniedDoor = AStarPathfinder.findPath(
                doorGrid,
                new NodePos(0, 64, 0),
                new NodePos(4, 64, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(deniedDoor.found());

        // 1-high closed fence gate with open block above inside sealed wall
        InMemoryGrid gateGrid = new InMemoryGrid(63);
        gateGrid.fillBox(-1, 64, -3, 5, 68, -3, CellType.SOLID);
        gateGrid.fillBox(-1, 64, 3, 5, 68, 3, CellType.SOLID);
        gateGrid.fillBox(-1, 64, -3, -1, 68, 3, CellType.SOLID);
        gateGrid.fillBox(5, 64, -3, 5, 68, 3, CellType.SOLID);
        gateGrid.fillBox(2, 64, -3, 2, 68, 3, CellType.SOLID);
        gateGrid.setCell(2, 64, 0, CellType.DOOR_CLOSED);
        gateGrid.setCell(2, 65, 0, CellType.OPEN);
        PathResult gate = AStarPathfinder.findPath(
                gateGrid,
                new NodePos(0, 64, 0),
                new NodePos(4, 64, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(gate.found());
        assertTrue(gate.steps().stream().anyMatch(s ->
                s.action() == StepAction.OPEN_DOOR && new NodePos(2, 64, 0).equals(s.doorToOpen())));

        // Iron door classified as SOLID stays impassable non-destructively
        InMemoryGrid ironDoorGrid = new InMemoryGrid(63);
        ironDoorGrid.fillBox(-1, 64, -3, 5, 68, -3, CellType.SOLID);
        ironDoorGrid.fillBox(-1, 64, 3, 5, 68, 3, CellType.SOLID);
        ironDoorGrid.fillBox(-1, 64, -3, -1, 68, 3, CellType.SOLID);
        ironDoorGrid.fillBox(5, 64, -3, 5, 68, 3, CellType.SOLID);
        ironDoorGrid.fillBox(2, 64, -3, 2, 68, 3, CellType.SOLID);
        ironDoorGrid.setCell(2, 64, 0, BlockGeometryClassifier.classify(
                false, false, false, false, false, true, false, false, false, false, 1.0));
        ironDoorGrid.setCell(2, 65, 0, BlockGeometryClassifier.classify(
                false, false, false, false, false, true, false, false, false, false, 1.0));
        PathResult ironDoor = AStarPathfinder.findPath(
                ironDoorGrid,
                new NodePos(0, 64, 0),
                new NodePos(4, 64, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(ironDoor.found());
    }

    @Test
    void tallSolidBlocksJumpUpAndDropLanding() {
        InMemoryGrid fenceWall = new InMemoryGrid(63);
        fenceWall.fillBox(-1, 64, -3, 5, 68, -3, CellType.SOLID);
        fenceWall.fillBox(-1, 64, 3, 5, 68, 3, CellType.SOLID);
        fenceWall.fillBox(-1, 64, -3, -1, 68, 3, CellType.SOLID);
        fenceWall.fillBox(5, 64, -3, 5, 68, 3, CellType.SOLID);
        // Fence line across the room cannot be jumped over
        fenceWall.fillBox(2, 64, -2, 2, 64, 2, CellType.TALL_SOLID);

        PathResult blockedByFence = AStarPathfinder.findPath(
                fenceWall,
                new NodePos(0, 64, 0),
                new NodePos(4, 64, 0),
                new PathOptions(512, 0.5, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(blockedByFence.found());

        // Drop onto a fence must also be forbidden
        InMemoryGrid dropOnFence = new InMemoryGrid(63);
        dropOnFence.fillBox(0, 64, 0, 1, 65, 0, CellType.SOLID);
        dropOnFence.fillBox(2, 64, -2, 2, 64, 2, CellType.TALL_SOLID);
        dropOnFence.fillBox(1, 66, -1, 1, 68, -1, CellType.SOLID);
        dropOnFence.fillBox(1, 66, 1, 1, 68, 1, CellType.SOLID);

        PathResult dropResult = AStarPathfinder.findPath(
                dropOnFence,
                new NodePos(1, 66, 0),
                new NodePos(2, 65, 0),
                new PathOptions(256, 0.1, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(dropResult.found());
    }

    @Test
    void nodePenaltiesRoutesAroundPenalizedAndBlockedNodes() {
        InMemoryGrid grid = new InMemoryGrid(63);
        NodePos blocked = new NodePos(2, 64, 0);

        PathResult penalized = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(5, 64, 0),
                new PathOptions(512, 0.5, false, false, 3, java.util.Map.of(blocked, 25.0)),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(penalized.found());
        assertTrue(penalized.steps().stream().noneMatch(s -> s.pos().equals(blocked)));

        PathResult infinite = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(5, 64, 0),
                new PathOptions(512, 0.5, false, false, 3, java.util.Map.of(blocked, Double.POSITIVE_INFINITY)),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(infinite.found());
        assertTrue(infinite.steps().stream().noneMatch(s -> s.pos().equals(blocked)));
    }

    @Test
    void waterExitRequiresShorelineCeilingHeadroom() {
        InMemoryGrid grid = new InMemoryGrid(63);
        // Contained 1-wide water exit channel at x=1 -> bank at x=2 (standing at y=65)
        grid.fillBox(0, 64, -2, 3, 68, -2, CellType.SOLID);
        grid.fillBox(0, 64, 2, 3, 68, 2, CellType.SOLID);
        grid.fillBox(0, 64, -1, 0, 68, 1, CellType.SOLID);
        grid.fillBox(2, 64, -1, 2, 64, 1, CellType.SOLID);
        grid.setCell(1, 64, 0, CellType.WATER);
        grid.setCell(1, 64, -1, CellType.SOLID);
        grid.setCell(1, 64, 1, CellType.SOLID);
        grid.setCell(1, 66, 0, CellType.SOLID); // blocks headroom at (x, y+2, z)

        PathResult blocked = AStarPathfinder.findPath(
                grid,
                new NodePos(1, 64, 0),
                new NodePos(2, 65, 0),
                new PathOptions(256, 0.2, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(blocked.found());

        grid.setCell(1, 66, 0, CellType.OPEN);
        PathResult allowed = AStarPathfinder.findPath(
                grid,
                new NodePos(1, 64, 0),
                new NodePos(2, 65, 0),
                new PathOptions(256, 0.2, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(allowed.found());
        assertTrue(allowed.steps().stream().anyMatch(s -> s.action() == StepAction.SWIM && s.pos().equals(new NodePos(2, 65, 0))));
    }

    @Test
    void decoupledAllowPlacePillarsUpSixBlockWallWithoutBreaking() {
        InMemoryGrid grid = new InMemoryGrid(63);
        // Enclosed corridor x=-1..5, z=-1..1 with a 6-block vertical wall at x=1, y=64..69
        grid.fillBox(-1, 64, -1, 5, 75, -1, CellType.SOLID);
        grid.fillBox(-1, 64, 1, 5, 75, 1, CellType.SOLID);
        grid.fillBox(-1, 64, -1, -1, 75, 1, CellType.SOLID);
        grid.fillBox(5, 64, -1, 5, 75, 1, CellType.SOLID);
        grid.fillBox(1, 64, 0, 1, 69, 0, CellType.SOLID);

        // destructive=false and allowPlace=false cannot climb the wall
        PathResult noPlace = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(3, 70, 0),
                new PathOptions(1024, 0.5, false, true, 3, java.util.Map.of(), false, null),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(noPlace.found());

        PathResult placing = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(3, 70, 0),
                new PathOptions(2048, 0.5, false, true, 3, java.util.Map.of(), true, null),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(placing.found());
        assertTrue(placing.steps().stream().anyMatch(s -> s.action() == StepAction.PILLAR_UP
                && s.blockToPlace() != null));
        assertTrue(placing.steps().stream().noneMatch(s -> s.action() == StepAction.BREAK_AND_WALK
                || !s.blocksToBreak().isEmpty()),
                "allowPlace=true, destructive=false must never emit BREAK_AND_WALK");
    }

    @Test
    void decoupledAllowPlaceBridgesThreeBlockGapWithoutBreaking() {
        InMemoryGrid grid = new InMemoryGrid(63);
        // Deep 3-block chasm at x=2..4 inside a walled corridor
        grid.fillBox(2, 50, -3, 4, 63, 3, CellType.OPEN);
        grid.fillBox(-1, 64, -3, 6, 68, -3, CellType.SOLID);
        grid.fillBox(-1, 64, 3, 6, 68, 3, CellType.SOLID);
        grid.fillBox(-1, 64, -3, -1, 68, 3, CellType.SOLID);
        grid.fillBox(6, 64, -3, 6, 68, 3, CellType.SOLID);

        PathResult withoutPlace = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(5, 64, 0),
                new PathOptions(1024, 0.5, false, true, 3, java.util.Map.of(), false, null),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(withoutPlace.found());

        PathResult bridging = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(5, 64, 0),
                new PathOptions(1024, 0.5, false, true, 3, java.util.Map.of(), true, null),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(bridging.found());
        assertTrue(bridging.steps().stream().anyMatch(s -> s.action() == StepAction.BRIDGE_AND_WALK
                && s.blockToPlace() != null));
        assertTrue(bridging.steps().stream().noneMatch(s -> s.action() == StepAction.BREAK_AND_WALK
                || !s.blocksToBreak().isEmpty()),
                "non-destructive bridging must not break any block");
    }

    @Test
    void placementCostPrefersUnpenalizedPillarColumnOverPenalizedCell() {
        InMemoryGrid grid = new InMemoryGrid(63);
        grid.fillBox(-1, 64, -1, 5, 78, -1, CellType.SOLID);
        grid.fillBox(-1, 64, 1, 5, 78, 1, CellType.SOLID);
        grid.fillBox(-1, 64, -1, -1, 78, 1, CellType.SOLID);
        grid.fillBox(5, 64, -1, 5, 78, 1, CellType.SOLID);
        grid.fillBox(2, 64, 0, 2, 69, 0, CellType.SOLID);

        PathOptions exteriorPreference = new PathOptions(4096, 0.5, false, true, 3, java.util.Map.of(), true,
                pos -> pos.x() == 0 ? 40.0 : 0.0);
        PathResult result = AStarPathfinder.findPath(
                grid,
                new NodePos(0, 64, 0),
                new NodePos(4, 70, 0),
                exteriorPreference,
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(result.found());
        assertTrue(result.steps().stream().noneMatch(s -> s.blockToPlace() != null
                        && s.blockToPlace().x() == 0),
                "High placement-cost cells should be avoided when an unpenalized adjacent column exists");
        assertTrue(result.steps().stream().anyMatch(s -> s.blockToPlace() != null
                        && s.blockToPlace().x() == 1));
    }

    @Test
    void dropShaftRejectsHazardLandingAndMidDropSnag() {
        InMemoryGrid hazardLanding = new InMemoryGrid(62);
        hazardLanding.fillBox(0, 63, -2, 0, 65, 2, CellType.SOLID);
        hazardLanding.fillBox(1, 63, -1, 1, 67, -1, CellType.SOLID);
        hazardLanding.fillBox(1, 63, 1, 1, 67, 1, CellType.SOLID);
        hazardLanding.setCell(1, 63, 0, CellType.HAZARD);

        PathResult noHazardDrop = AStarPathfinder.findPath(
                hazardLanding,
                new NodePos(0, 66, 0),
                new NodePos(1, 64, 0),
                new PathOptions(256, 0.2, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertFalse(noHazardDrop.found());

        InMemoryGrid slabDrop = new InMemoryGrid(62);
        slabDrop.fillBox(0, 63, 0, 0, 65, 0, CellType.SOLID);
        slabDrop.setCell(1, 64, 0, CellType.PARTIAL_STEP);

        PathResult landOnSlab = AStarPathfinder.findPath(
                slabDrop,
                new NodePos(0, 66, 0),
                new NodePos(1, 64, 0),
                new PathOptions(256, 0.2, false, false, 3),
                SafetyPredicate.ALLOW_ALL
        );
        assertTrue(landOnSlab.found());
        assertTrue(landOnSlab.steps().stream().anyMatch(s -> s.action() == StepAction.DROP && s.pos().equals(new NodePos(1, 64, 0))));
    }
}
