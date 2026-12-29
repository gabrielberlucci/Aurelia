package dev.aurelia.locomotion;

import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.NodePos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpatialSurroundingsScannerTest {

    @Test
    void enclosedRoomWithCeilingOpeningReportsEnclosureHoverExitAndDirectionClearance() {
        TestWorld world = baseWorld(-8, 8, -1, 10, -8, 8);
        buildRoomShell(world, true);

        Map<String, Object> summary = SpatialSurroundingsScanner.scan(
                world,
                0.5, 1.0, 0.5,
                6,
                true,
                true,
                new MultiblockGrouper.Pos(0, 1, 0),
                null
        );

        assertEquals(true, summary.get("enclosed"));
        assertNotNull(summary.get("enclosure_bounds"));

        List<Map<String, Object>> exits = listOfMaps(summary.get("exits"));
        assertTrue(exits.stream().anyMatch(e -> "ceiling_opening".equals(e.get("kind"))
                        && "hover".equals(e.get("clearance"))),
                "Expected ceiling_opening hover exit, got: " + exits);

        @SuppressWarnings("unchecked")
        Map<String, Object> clearance = (Map<String, Object>) summary.get("clearance");
        assertEquals(false, clearance.get("can_walk_out"));
        assertEquals(true, clearance.get("can_hover_out"));
        assertEquals(true, clearance.get("standing_space"));

        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> directions = (Map<String, Map<String, Object>>) summary.get("directions");
        assertEquals(6, directions.size());
        assertEquals("wall", directions.get("east").get("obstruction"));
        assertEquals("minecraft:stone", directions.get("east").get("block_id"));
        assertEquals(2, directions.get("east").get("clear_distance"));
        assertEquals("wall", directions.get("north").get("obstruction"));
        assertEquals("wall", directions.get("down").get("obstruction"));
        assertEquals(0, directions.get("down").get("clear_distance"));
        assertEquals(0, world.unloadedBlockReads);
    }

    @Test
    void hermeticallySealedRoomHasNoExitsAndNeverReadsUnloadedChunks() {
        TestWorld world = baseWorld(-4, 4, -1, 7, -4, 4);
        buildRoomShell(world, false);

        Map<String, Object> summary = SpatialSurroundingsScanner.scan(
                world,
                0.5, 1.0, 0.5,
                12,
                true,
                true,
                new MultiblockGrouper.Pos(0, 1, 0),
                null
        );

        assertEquals(true, summary.get("enclosed"));
        assertTrue(listOfMaps(summary.get("exits")).isEmpty(),
                "Sealed room must report no physical exits: " + summary.get("exits"));
        @SuppressWarnings("unchecked")
        Map<String, Object> clearance = (Map<String, Object>) summary.get("clearance");
        assertEquals(false, clearance.get("can_walk_out"));
        assertEquals(false, clearance.get("can_hover_out"));
        assertEquals(true, clearance.get("standing_space"));
        assertEquals(0, world.unloadedBlockReads,
                "Scanner fetched block data outside loaded bounds");
    }

    @Test
    void corridorClutterReportsGapExitCableMachineHazardObstructionsAndCompactSummary() {
        TestWorld world = baseWorld(-10, 10, -1, 8, -5, 5);
        // Floor, walls at z=-2/2, roof at y=4 across x=-9..9 (open ends beyond x=+-9).
        for (int x = -9; x <= 9; x++) {
            for (int z = -2; z <= 2; z++) {
                world.set(x, 0, z, "minecraft:stone", CellType.SOLID);
                world.set(x, 4, z, "minecraft:stone", CellType.SOLID);
            }
            for (int y = 1; y <= 3; y++) {
                world.set(x, y, -2, "minecraft:stone", CellType.SOLID);
                world.set(x, y, 2, "minecraft:stone", CellType.SOLID);
            }
        }
        world.set(2, 1, 0, "mekanism:basic_universal_cable", CellType.PARTIAL_STEP);
        world.set(1, 1, 1, "mekanism:metallurgic_infuser", CellType.SOLID);
        world.set(-2, 1, 0, "minecraft:lava", CellType.HAZARD);

        Map<String, Object> summary = SpatialSurroundingsScanner.scan(
                world,
                0.5, 1.0, 0.5,
                8,
                true,
                true,
                new MultiblockGrouper.Pos(0, 1, 0),
                null
        );

        assertEquals(false, summary.get("enclosed"));
        List<Map<String, Object>> exits = listOfMaps(summary.get("exits"));
        assertTrue(exits.stream().anyMatch(e -> "gap".equals(e.get("kind"))
                        && "walk".equals(e.get("clearance"))),
                "Expected walkable gap exit, got: " + exits);
        @SuppressWarnings("unchecked")
        Map<String, Object> clearance = (Map<String, Object>) summary.get("clearance");
        assertEquals(true, clearance.get("can_walk_out"));
        assertEquals(true, clearance.get("standing_space"));

        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> directions = (Map<String, Map<String, Object>>) summary.get("directions");
        assertEquals("cable", directions.get("east").get("obstruction"));
        assertEquals("mekanism:basic_universal_cable", directions.get("east").get("block_id"));
        assertEquals(1, directions.get("east").get("clear_distance"));
        assertEquals("hazard", directions.get("west").get("obstruction"));
        assertEquals("minecraft:lava", directions.get("west").get("block_id"));
        assertEquals(1, directions.get("west").get("clear_distance"));

        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> obstacles =
                (Map<String, Map<String, Object>>) summary.get("obstacles_summary");
        assertEquals(1, obstacles.get("pipes_cables").get("count"));
        assertEquals(1, obstacles.get("machines").get("count"));
        assertEquals(1, obstacles.get("hazards").get("count"));
        @SuppressWarnings("unchecked")
        Map<String, Object> nearestCable = (Map<String, Object>) obstacles.get("pipes_cables").get("nearest");
        @SuppressWarnings("unchecked")
        Map<String, Object> cablePos = (Map<String, Object>) nearestCable.get("pos");
        assertEquals(2, cablePos.get("x"));
        assertEquals(1, cablePos.get("y"));
        assertEquals(0, cablePos.get("z"));
        assertEquals(0, world.unloadedBlockReads);
    }

    private static TestWorld baseWorld(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        TestWorld world = new TestWorld(minX, maxX, minY, maxY, minZ, maxZ);
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                world.set(x, 0, z, "minecraft:stone", CellType.SOLID);
            }
        }
        return world;
    }

    private static void buildRoomShell(TestWorld world, boolean ceilingOpening) {
        // Floor already at y=0. Interior x/z in [-2..2], y in [1..4], roof at y=5.
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                for (int y = 1; y <= 5; y++) {
                    boolean shell = x == -3 || x == 3 || z == -3 || z == 3 || y == 5;
                    if (shell) {
                        world.set(x, y, z, "minecraft:stone", CellType.SOLID);
                    }
                }
            }
        }
        if (ceilingOpening) {
            world.set(0, 5, 0, "minecraft:air", CellType.OPEN);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(Object value) {
        return (List<Map<String, Object>>) value;
    }

    private static final class TestWorld implements SpatialSurroundingsScanner.World {
        private final Map<NodePos, CellType> cells = new HashMap<>();
        private final Map<NodePos, String> ids = new HashMap<>();
        private final int minX;
        private final int maxX;
        private final int minY;
        private final int maxY;
        private final int minZ;
        private final int maxZ;
        int unloadedBlockReads = 0;

        TestWorld(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
            this.minX = minX;
            this.maxX = maxX;
            this.minY = minY;
            this.maxY = maxY;
            this.minZ = minZ;
            this.maxZ = maxZ;
        }

        void set(int x, int y, int z, String id, CellType type) {
            NodePos pos = new NodePos(x, y, z);
            cells.put(pos, type);
            ids.put(pos, id);
        }

        @Override
        public boolean isLoaded(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }

        @Override
        public String blockIdAt(int x, int y, int z) {
            if (!isLoaded(x, y, z)) {
                unloadedBlockReads++;
                return "minecraft:air";
            }
            NodePos pos = new NodePos(x, y, z);
            String explicit = ids.get(pos);
            if (explicit != null) {
                return explicit;
            }
            return rawCell(x, y, z) == CellType.OPEN ? "minecraft:air" : "minecraft:stone";
        }

        @Override
        public CellType cellAt(int x, int y, int z) {
            if (!isLoaded(x, y, z)) {
                return CellType.TALL_SOLID;
            }
            return rawCell(x, y, z);
        }

        private CellType rawCell(int x, int y, int z) {
            CellType explicit = cells.get(new NodePos(x, y, z));
            if (explicit != null) {
                return explicit;
            }
            return y <= 0 ? CellType.SOLID : CellType.OPEN;
        }

        @Override
        public boolean canHover(NodePos from, NodePos to) {
            if (!isLoaded(to.x(), to.y(), to.z())) {
                return false;
            }
            return passable(to.x(), to.y(), to.z()) && passable(to.x(), to.y() + 1, to.z());
        }

        private boolean passable(int x, int y, int z) {
            CellType type = cellAt(x, y, z);
            return type == CellType.OPEN || type == CellType.WATER
                    || type == CellType.CLIMBABLE || type == CellType.PARTIAL_STEP;
        }
    }
}
