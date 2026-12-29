package dev.aurelia.storage;

import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.InMemoryGrid;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.storage.ContainerAccessResolver.AccessTarget;
import dev.aurelia.storage.ContainerAccessResolver.Face;
import dev.aurelia.storage.ContainerAccessResolver.Point3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContainerAccessResolverTest {

    @Test
    void prefersExposedHorizontalFrontFace() {
        InMemoryGrid grid = new InMemoryGrid(63);
        NodePos chest = new NodePos(0, 64, 0);
        grid.setCell(0, 64, 0, CellType.SOLID);

        AccessTarget target = ContainerAccessResolver.resolve(
                grid,
                chest,
                null,
                new Point3(0.5, 65.62, 3.5),
                new Point3(0.5, 64.0, 3.5),
                null,
                Face.SOUTH,
                ContainerAccessResolver.SURVIVAL_REACH
        );

        assertTrue(target.exposed());
        assertTrue(target.clearLineOfSight());
        assertEquals(Face.SOUTH, target.face());
        assertEquals(chest, target.targetPos());
        assertTrue(target.eyeToFaceDistance() <= ContainerAccessResolver.SURVIVAL_REACH);
    }

    @Test
    void skipsWallOccludedSideAndSelectsOpenFaceAroundWall() {
        InMemoryGrid grid = new InMemoryGrid(63);
        NodePos chest = new NodePos(0, 64, 0);
        grid.setCell(0, 64, 0, CellType.SOLID);
        // Wall between companion (+Z) and chest: blocks SOUTH face and line of sight from +Z.
        grid.fillBox(-2, 64, 1, 2, 66, 1, CellType.SOLID);
        // Side walls enclose EAST and WEST too, leaving only NORTH open.
        grid.fillBox(-1, 64, 0, -1, 66, 0, CellType.SOLID);
        grid.fillBox(1, 64, 0, 1, 66, 0, CellType.SOLID);
        // Cover top so UP is not exposed either.
        grid.setCell(0, 65, 0, CellType.SOLID);

        // From behind the wall, direct access must be null (cannot reach through wall).
        AccessTarget direct = ContainerAccessResolver.findDirectAccessFromEye(
                grid, chest, null, new Point3(0.5, 65.62, 2.5), null, Face.SOUTH, ContainerAccessResolver.SURVIVAL_REACH
        );
        assertNull(direct);

        AccessTarget resolved = ContainerAccessResolver.resolve(
                grid,
                chest,
                null,
                new Point3(0.5, 65.62, 2.5),
                new Point3(0.5, 64.0, 2.5),
                null,
                Face.SOUTH,
                ContainerAccessResolver.SURVIVAL_REACH
        );
        assertTrue(resolved.exposed());
        assertTrue(resolved.clearLineOfSight());
        assertEquals(Face.NORTH, resolved.face());
        assertTrue(resolved.standPos().z() < 0, "Standing spot should be on the open north side");
    }

    @Test
    void evaluatesBothHalvesOfDoubleChestAndSkipsInternalSharedFace() {
        InMemoryGrid grid = new InMemoryGrid(63);
        NodePos primary = new NodePos(0, 64, 0);
        NodePos secondary = new NodePos(1, 64, 0);
        grid.setCell(0, 64, 0, CellType.SOLID);
        grid.setCell(1, 64, 0, CellType.SOLID);
        // Block all faces around primary except internal shared face to secondary.
        grid.setCell(-1, 64, 0, CellType.SOLID);
        grid.setCell(0, 64, -1, CellType.SOLID);
        grid.setCell(0, 64, 1, CellType.SOLID);
        grid.setCell(0, 65, 0, CellType.SOLID);
        // Block all faces around secondary except its SOUTH face.
        grid.setCell(2, 64, 0, CellType.SOLID);
        grid.setCell(1, 64, -1, CellType.SOLID);
        grid.setCell(1, 65, 0, CellType.SOLID);

        AccessTarget target = ContainerAccessResolver.resolve(
                grid,
                primary,
                secondary,
                new Point3(1.5, 65.62, 3.5),
                new Point3(1.5, 64.0, 3.5),
                null,
                Face.EAST,
                ContainerAccessResolver.SURVIVAL_REACH
        );

        assertTrue(target.exposed());
        assertTrue(target.clearLineOfSight());
        assertEquals(secondary, target.targetPos());
        assertEquals(Face.SOUTH, target.face());
        // Never targets internal shared face between primary (0,64,0) and secondary (1,64,0).
        assertNotEquals(Face.WEST, target.face());
    }

    @Test
    void handlesOverheadCeilingChestUsingDownFace() {
        InMemoryGrid grid = new InMemoryGrid(63);
        NodePos chest = new NodePos(0, 67, 0);
        // Solid ceiling slab surrounds chest on all sides except DOWN.
        grid.fillBox(-1, 67, -1, 1, 68, 1, CellType.SOLID);
        grid.setCell(0, 66, 0, CellType.OPEN);

        AccessTarget target = ContainerAccessResolver.resolve(
                grid,
                chest,
                null,
                new Point3(0.5, 65.62, 2.5),
                new Point3(0.5, 64.0, 2.5),
                null,
                null,
                ContainerAccessResolver.SURVIVAL_REACH
        );

        assertTrue(target.exposed());
        assertTrue(target.clearLineOfSight());
        assertEquals(Face.DOWN, target.face());
        assertTrue(target.eyeToFaceDistance() <= ContainerAccessResolver.SURVIVAL_REACH);
    }

    @Test
    void fallsBackToNearestFaceWhenCompletelyEnclosed() {
        InMemoryGrid grid = new InMemoryGrid(63);
        NodePos chest = new NodePos(0, 65, 0);
        grid.fillBox(-1, 64, -1, 1, 66, 1, CellType.SOLID);

        // Eye is closest to the EAST face (x=1.0).
        AccessTarget target = ContainerAccessResolver.resolve(
                grid,
                chest,
                null,
                new Point3(4.0, 65.5, 0.5),
                new Point3(4.0, 64.0, 0.5),
                null,
                null,
                ContainerAccessResolver.SURVIVAL_REACH
        );

        assertNotNull(target);
        assertFalse(target.exposed());
        assertFalse(target.clearLineOfSight());
        assertEquals(Face.EAST, target.face());
    }

    @Test
    void elevatedContainerResolvesHoverStanceWithinSurvivalReachWhenHoverAllowed() {
        InMemoryGrid grid = new InMemoryGrid(63);
        // Elevated wall/ceiling-mounted machine/chest at Y = 71 (ground Y=64 eye=65.62 -> 5.38 > 4.5 reach),
        // capped above at Y = 72 so standing on top of the machine is impossible.
        NodePos elevatedChest = new NodePos(0, 71, 0);
        grid.setCell(0, 71, 0, CellType.SOLID);
        grid.setCell(0, 72, 0, CellType.SOLID);

        // Ground-only resolve cannot find a grounded stance within 4.5 reach
        AccessTarget groundOnly = ContainerAccessResolver.resolve(
                grid, elevatedChest, null,
                new Point3(0.5, 65.62, 5.5), new Point3(0.5, 64.0, 5.5),
                null, Face.SOUTH, ContainerAccessResolver.SURVIVAL_REACH, false
        );
        assertFalse(groundOnly.hoverStance());
        assertFalse(groundOnly.clearLineOfSight());

        // Hover-capable resolve finds an unobstructed hover stance within 4.5 eye-to-hit reach
        AccessTarget hoverTarget = ContainerAccessResolver.resolve(
                grid, elevatedChest, null,
                new Point3(0.5, 65.62, 5.5), new Point3(0.5, 64.0, 5.5),
                null, Face.SOUTH, ContainerAccessResolver.SURVIVAL_REACH, true
        );
        assertTrue(hoverTarget.exposed());
        assertTrue(hoverTarget.clearLineOfSight());
        assertTrue(hoverTarget.hoverStance());
        assertTrue(hoverTarget.eyeToFaceDistance() <= ContainerAccessResolver.SURVIVAL_REACH);
        assertEquals(Face.SOUTH, hoverTarget.face());

        // Candidate stances also include hover stances when allowed
        var stances = ContainerAccessResolver.candidateStances(
                grid, elevatedChest, null, new Point3(0.5, 64.0, 5.5),
                null, Face.SOUTH, ContainerAccessResolver.SURVIVAL_REACH, ContainerAccessResolver.EYE_HEIGHT, true
        );
        assertFalse(stances.isEmpty());
        assertTrue(stances.stream().anyMatch(AccessTarget::hoverStance));
    }
}
