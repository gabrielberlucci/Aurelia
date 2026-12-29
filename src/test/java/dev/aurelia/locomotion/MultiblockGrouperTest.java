package dev.aurelia.locomotion;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultiblockGrouperTest {

    @Test
    void groupsSevenBySevenBySevenSpsAsSingleMultiblockAndDeduplicatesCasing() {
        MapWorld world = new MapWorld();
        int shellCount = 0;
        for (int x = 0; x <= 6; x++) {
            for (int y = 0; y <= 6; y++) {
                for (int z = 0; z <= 6; z++) {
                    boolean shell = x == 0 || x == 6 || y == 0 || y == 6 || z == 0 || z == 6;
                    if (!shell) {
                        continue;
                    }
                    shellCount++;
                    String id = "mekanism:sps_casing";
                    if (z == 6 && x >= 1 && x <= 5 && y >= 1 && y <= 5) {
                        id = "mekanism:structural_glass";
                    }
                    if (x == 3 && y == 3 && z == 6) {
                        id = "mekanism:sps_port";
                    }
                    world.put(x, y, z, id);
                }
            }
        }
        // Adjacent unrelated chest and cable run must not join or hide the multiblock.
        world.put(7, 1, 0, "minecraft:chest");
        world.put(7, 2, 0, "mekanism:basic_universal_cable");
        world.put(8, 2, 0, "mekanism:basic_universal_cable");
        world.put(8, 1, 0, "minecraft:stone");

        MultiblockGrouper.GroupingResult result = MultiblockGrouper.group(
                world,
                List.of(new MultiblockGrouper.Pos(0, 0, 0)),
                new MultiblockGrouper.Pos(3, 2, 3),
                null,
                MultiblockGrouper.DEFAULT_MAX_VISITED
        );

        assertEquals(1, result.multiblocks().size());
        MultiblockGrouper.Multiblock mb = result.multiblocks().get(0);
        assertEquals("mekanism", mb.modId());
        assertEquals("sps", mb.family());
        assertNull(mb.formed());
        assertEquals(shellCount, mb.blockCount());
        assertEquals(0, mb.bounds().minX());
        assertEquals(6, mb.bounds().maxX());
        assertEquals(7, mb.bounds().sizeX());
        assertEquals(7, mb.bounds().sizeY());
        assertEquals(7, mb.bounds().sizeZ());
        assertTrue(mb.companionInside());

        assertTrue(mb.blockTypes().stream().anyMatch(e -> "mekanism:sps_casing".equals(e.get("id"))
                && Integer.valueOf((Integer) e.get("count")) > 0));
        assertTrue(mb.blockTypes().stream().anyMatch(e -> "mekanism:structural_glass".equals(e.get("id"))));

        MultiblockGrouper.Port port = mb.portsAndControllers().stream()
                .filter(p -> "mekanism:sps_port".equals(p.blockId()))
                .findFirst()
                .orElse(null);
        assertNotNull(port, "SPS port should be exposed in ports_and_controllers");
        assertEquals(new MultiblockGrouper.Pos(3, 3, 6), port.pos());
        assertTrue(port.exposedFaces().contains("south"), "Port face at z=max should be exposed: " + port.exposedFaces());
        assertTrue(port.exposedFaces().contains("north"), "Port connects to interior space too: " + port.exposedFaces());

        assertEquals(shellCount, result.groupedPositions().size());
        assertTrue(result.isGrouped(new MultiblockGrouper.Pos(0, 0, 0)));
        assertTrue(result.isGrouped(new MultiblockGrouper.Pos(3, 3, 6)));
        assertFalse(result.isGrouped(new MultiblockGrouper.Pos(7, 1, 0)));
        assertFalse(result.isGrouped(new MultiblockGrouper.Pos(7, 2, 0)));

        // Outside companion position is reported as outside.
        MultiblockGrouper.GroupingResult outside = MultiblockGrouper.group(
                world,
                List.of(new MultiblockGrouper.Pos(0, 0, 0)),
                new MultiblockGrouper.Pos(10, 2, 3),
                null,
                MultiblockGrouper.DEFAULT_MAX_VISITED
        );
        assertEquals(1, outside.multiblocks().size());
        assertFalse(outside.multiblocks().get(0).companionInside());
    }

    @Test
    void keepsDifferentSpecificFamiliesSeparateWhileGroupingGenericStructuralComponents() {
        MapWorld world = new MapWorld();
        world.put(0, 0, 0, "mekanism:reactor_casing");
        world.put(1, 0, 0, "mekanism:reactor_glass");
        world.put(0, 0, 1, "mekanism:reactor_controller");
        world.put(10, 0, 0, "mekanism:turbine_casing");
        world.put(11, 0, 0, "mekanism:turbine_glass");
        world.put(10, 0, 1, "mekanism:turbine_valve");

        MultiblockGrouper.GroupingResult result = MultiblockGrouper.group(
                world,
                List.of(new MultiblockGrouper.Pos(0, 0, 0), new MultiblockGrouper.Pos(10, 0, 0)),
                null,
                null,
                MultiblockGrouper.DEFAULT_MAX_VISITED
        );
        assertEquals(2, result.multiblocks().size());
        Set<String> families = result.multiblocks().stream()
                .map(MultiblockGrouper.Multiblock::family)
                .collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of("reactor", "turbine"), families);
        assertTrue(result.multiblocks().stream().allMatch(m -> m.blockCount() == 3));
        assertTrue(result.multiblocks().stream().anyMatch(m -> m.portsAndControllers().size() == 1));
    }

    @Test
    void optionalFormedProbeEnrichesFormedFlagAndBoundsReadOnly() {
        MapWorld world = new MapWorld();
        world.put(0, 0, 0, "mekanism:sps_casing");
        world.put(1, 0, 0, "mekanism:sps_port");
        world.put(0, 1, 0, "mekanism:structural_glass");
        world.put(1, 1, 0, "mekanism:sps_casing");
        MultiblockGrouper.FormedProbe probe = (x, y, z, id) -> new MultiblockGrouper.FormedInfo(
                Boolean.TRUE,
                new MultiblockGrouper.Bounds(0, 0, 0, 6, 6, 6)
        );
        var result = MultiblockGrouper.group(world, List.of(new MultiblockGrouper.Pos(0, 0, 0)),
                new MultiblockGrouper.Pos(3, 3, 3), probe, 512);
        assertEquals(1, result.multiblocks().size());
        assertEquals(Boolean.TRUE, result.multiblocks().get(0).formed());
        assertEquals(6, result.multiblocks().get(0).bounds().maxX());
        assertTrue(result.multiblocks().get(0).companionInside());
    }

    private static final class MapWorld implements MultiblockGrouper.WorldView {
        private final Map<MultiblockGrouper.Pos, String> blocks = new HashMap<>();

        void put(int x, int y, int z, String id) {
            blocks.put(new MultiblockGrouper.Pos(x, y, z), id);
        }

        @Override
        public String blockId(int x, int y, int z) {
            return blocks.get(new MultiblockGrouper.Pos(x, y, z));
        }
    }
}
