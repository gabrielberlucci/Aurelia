package dev.aurelia.builder;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlueprintSpatialPlannerTest {

    private static Blueprint spsBlueprint() {
        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        for (int x = 0; x < 7; x++) {
            for (int y = 0; y < 7; y++) {
                for (int z = 0; z < 7; z++) {
                    boolean shell = x == 0 || x == 6 || y == 0 || y == 6 || z == 0 || z == 6;
                    if (!shell) {
                        continue;
                    }
                    String state = "mekanism:sps_casing";
                    if (z == 6 && x >= 2 && x <= 4 && y >= 2 && y <= 4) {
                        state = "mekanism:structural_glass";
                    }
                    if (x == 0 && y == 3 && z == 3) {
                        state = "mekanism:sps_port";
                    }
                    placements.put(new Blueprint.BlockPos3(x, y, z), state);
                }
            }
        }
        placements.put(new Blueprint.BlockPos3(3, 3, 3), "mekanism:supercharged_coil");
        placements.put(new Blueprint.BlockPos3(2, 4, 3), "mekanism:supercharged_coil");
        return Blueprint.fromPlacements("sps7", "SPS 7x7x7", Blueprint.FORMAT_BLUEPRINT,
                placements, List.of("sps"), "muse", "2026-01-01T00:00:00Z", 1000);
    }

    @Test
    void detectsHollowSpsInteriorCavityAndClassifiesSealingVsInteriorBlocks() {
        Blueprint blueprint = spsBlueprint();
        BlueprintSpatialPlanner planner = BlueprintSpatialPlanner.analyze(blueprint);

        assertTrue(planner.hasEnclosedCavity());
        BlueprintSpatialPlanner.Bounds bounds = planner.cavityBounds();
        assertNotNull(bounds);
        assertTrue(bounds.minX() == 1 && bounds.minY() == 1 && bounds.minZ() == 1);
        assertTrue(bounds.maxX() == 5 && bounds.maxY() == 5 && bounds.maxZ() == 5);
        assertTrue(bounds.volume() == 125, "5x5x5 interior must be detected as the enclosed cavity");

        assertTrue(planner.isEnclosedCavity(3, 3, 3));
        assertTrue(planner.isEnclosedCavity(2, 4, 3));
        assertTrue(planner.isWithinCavityBounds(1, 1, 1));
        assertFalse(planner.isEnclosedCavity(0, 3, 3));
        assertFalse(planner.isWithinCavityBounds(0, 3, 3));

        assertTrue(planner.isInteriorContained(3, 3, 3));
        assertTrue(planner.isInteriorContained(2, 4, 3));
        assertTrue(planner.interiorContainedCount() >= 2);
        List<Integer> interiorIndices = planner.interiorContainedIndices(blueprint);
        assertTrue(interiorIndices.size() >= 2);

        assertTrue(planner.cavitySealingCount() > 0);
        assertTrue(planner.isCavitySealing(3, 6, 3), "Roof cap must be cavity-sealing");
        assertTrue(planner.isCavitySealing(3, 3, 6), "Wall above floor must be cavity-sealing");
        assertTrue(planner.isCavitySealing(0, 1, 0), "Wall corners above floor must also be cavity-sealing");
        assertTrue(planner.isCavityRoofSeal(3, 6, 3), "Roof cap must require pre-seal evacuation");
        assertFalse(planner.isCavityRoofSeal(3, 3, 6), "Wall blocks do not require pre-seal evacuation");
        assertFalse(planner.isCavitySealing(3, 0, 3), "Floor below cavity is not a wall/roof sealing block");
    }

    @Test
    void prefersExteriorScaffoldCellsOverBlueprintAndCavityCells() {
        BlueprintSpatialPlanner planner = BlueprintSpatialPlanner.analyze(spsBlueprint());

        assertTrue(planner.isExteriorScaffoldCell(7, 3, 3));
        assertTrue(planner.isExteriorScaffoldCell(3, 8, 3));
        assertFalse(planner.isExteriorScaffoldCell(3, 3, 3));
        assertFalse(planner.isExteriorScaffoldCell(0, 3, 3));

        double exteriorPenalty = planner.scaffoldingPenalty(7, 3, 3);
        double blueprintPenalty = planner.scaffoldingPenalty(0, 3, 3);
        double cavityPenalty = planner.scaffoldingPenalty(3, 3, 3);
        assertTrue(exteriorPenalty < blueprintPenalty, "Blueprint cells must be penalized over exterior");
        assertTrue(blueprintPenalty < cavityPenalty, "Enclosed cavity cells must be penalized most");
    }

    @Test
    void clearPlanIncludesBlueprintObstructionsInteriorIntrusiveBlocksAndFluidsTopDown() {
        Blueprint blueprint = spsBlueprint();
        BlueprintSpatialPlanner planner = BlueprintSpatialPlanner.analyze(blueprint);

        BlueprintSpatialPlanner.ClearProbe probe = new BlueprintSpatialPlanner.ClearProbe() {
            @Override
            public boolean isBlueprintObstruction(int x, int y, int z, String expectedState) {
                return x == 0 && y == 1 && z == 3;
            }

            @Override
            public boolean isIntrusiveBlock(int x, int y, int z) {
                return x == 2 && y == 2 && z == 2;
            }

            @Override
            public boolean isFluidSource(int x, int y, int z) {
                return x == 4 && y == 2 && z == 3;
            }

            @Override
            public String blockIdAt(int x, int y, int z) {
                if (x == 4 && y == 2 && z == 3) {
                    return "minecraft:water";
                }
                if (x == 2 && y == 2 && z == 2) {
                    return "minecraft:dirt";
                }
                return "minecraft:cobblestone";
            }
        };

        List<BlueprintSpatialPlanner.ClearTarget> plan = planner.buildClearPlan(blueprint, probe);
        assertTrue(plan.stream().anyMatch(t -> t.kind() == BlueprintSpatialPlanner.ClearKind.OBSTRUCTION
                && t.x() == 0 && t.y() == 1 && t.z() == 3));
        assertTrue(plan.stream().anyMatch(t -> t.kind() == BlueprintSpatialPlanner.ClearKind.INTRUSIVE_BLOCK
                && t.x() == 2 && t.y() == 2 && t.z() == 2));
        assertTrue(plan.stream().anyMatch(t -> t.kind() == BlueprintSpatialPlanner.ClearKind.FLUID_SOURCE
                && t.x() == 4 && t.y() == 2 && t.z() == 3
                && "minecraft:water".equals(t.blockId())));
        for (int i = 1; i < plan.size(); i++) {
            assertTrue(plan.get(i - 1).y() >= plan.get(i).y(),
                    "Clear plan must be sorted top-down by descending Y");
        }
    }
}
