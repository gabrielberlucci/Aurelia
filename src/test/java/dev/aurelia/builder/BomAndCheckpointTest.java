package dev.aurelia.builder;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BomAndCheckpointTest {

    @TempDir
    Path tempDir;

    @Test
    void calculatesBomWithMultiPartBlocksWorldDiffRareFlagAndSuggestions() {
        Blueprint bp = Blueprint.fromPlacements(
                "bom_demo", "BOM Demo", Blueprint.FORMAT_BLUEPRINT,
                Map.of(
                        new Blueprint.BlockPos3(0, 0, 0), "minecraft:stone_slab[type=double]",
                        new Blueprint.BlockPos3(1, 0, 0), "minecraft:oak_door[facing=north,half=lower]",
                        new Blueprint.BlockPos3(1, 1, 0), "minecraft:oak_door[facing=north,half=upper]",
                        new Blueprint.BlockPos3(2, 0, 0), "minecraft:beacon",
                        new Blueprint.BlockPos3(3, 0, 0), "minecraft:stone",
                        new Blueprint.BlockPos3(4, 0, 0), "fakemod:missing_block"
                ),
                null, "tester", null, 100
        );

        BomCalculator.BlockItemResolver resolver = state -> {
            String id = BlockStateTransform.extractBlockId(state);
            if ("fakemod:missing_block".equals(id)) {
                return new BomCalculator.ResolvedItem(false, id, 0);
            }
            return new BomCalculator.ResolvedItem(true, id,
                    BomCalculator.requiredCountForProperties(id, BlockStateTransform.parse(state).properties()));
        };

        BomCalculator.BomReport report = BomCalculator.calculate(
                bp,
                resolver,
                id -> switch (id) {
                    case "minecraft:stone_slab" -> new BomCalculator.StockSnapshot(1, Map.of("inventory", 1));
                    case "minecraft:oak_door" -> new BomCalculator.StockSnapshot(1, Map.of("backpack", 1));
                    default -> BomCalculator.StockSnapshot.empty();
                },
                "minecraft:beacon"::equals,
                id -> "minecraft:stone_slab".equals(id) ? List.of("minecraft:cobblestone_slab") : List.of(),
                (x, y, z, state) -> (x == 3 && y == 0 && z == 0)
                        ? BomCalculator.CellDiff.ALREADY_MATCHING
                        : BomCalculator.CellDiff.AIR_OR_REPLACEABLE
        );

        assertEquals(6, report.totalBlocks());
        assertEquals(1, report.alreadyPlaced());
        assertEquals(5, report.remainingBlocks());
        assertEquals(List.of("fakemod:missing_block"), report.unloadedBlocks());
        assertEquals(List.of("minecraft:beacon"), report.rareItems());
        assertFalse(report.hasAllMaterials());

        BomCalculator.BomItem slab = report.items().stream()
                .filter(i -> i.itemId().equals("minecraft:stone_slab")).findFirst().orElseThrow();
        assertEquals(2, slab.required());
        assertEquals(1, slab.availableTotal());
        assertEquals(1, slab.missing());
        assertEquals(List.of("minecraft:cobblestone_slab"), slab.suggestedRemaps());

        BomCalculator.BomItem door = report.items().stream()
                .filter(i -> i.itemId().equals("minecraft:oak_door")).findFirst().orElseThrow();
        assertEquals(1, door.required());
        assertEquals(0, door.missing());
    }

    @Test
    void ordersBlocksBottomUpWithSolidBeforeAttached() {
        Blueprint bp = Blueprint.fromPlacements(
                "order_demo", "Order Demo", Blueprint.FORMAT_BLUEPRINT,
                Map.of(
                        new Blueprint.BlockPos3(0, 0, 0), "minecraft:torch",
                        new Blueprint.BlockPos3(0, 0, 1), "minecraft:stone",
                        new Blueprint.BlockPos3(0, 1, 0), "minecraft:oak_planks",
                        new Blueprint.BlockPos3(1, 0, 0), "minecraft:cobblestone"
                ),
                null, "tester", null, 100
        );

        List<BuildPlanOrderer.OrderedBlock> ordered = BuildPlanOrderer.order(bp);
        assertEquals(4, ordered.size());
        // Layer 0 solids before layer 0 torch, then layer 1 planks last
        assertFalse(ordered.get(0).attached());
        assertFalse(ordered.get(1).attached());
        assertTrue(ordered.get(2).attached());
        assertEquals(1, ordered.get(3).y());
    }

    @Test
    void persistsAndRestoresCheckpointsAndBacksUpCorruptFile() throws Exception {
        Path file = tempDir.resolve(BuildCheckpointStore.FILE_NAME);
        BuildCheckpointStore store = new BuildCheckpointStore(file);

        byte[] mask = BuildCheckpointStore.newBitmask(20);
        BuildCheckpointStore.setBit(mask, 0);
        BuildCheckpointStore.setBit(mask, 7);
        BuildCheckpointStore.setBit(mask, 19);

        BuildCheckpointStore.BuildCheckpoint cp = new BuildCheckpointStore.BuildCheckpoint(
                "bld-1", "cottage", "abc123", "minecraft:overworld",
                10, 64, -5, 90, "none", false,
                Map.of("minecraft:oak_planks", "minecraft:spruce_planks"),
                BuildCheckpointStore.STATUS_PAUSED, 20, 3, 0, 64,
                BuildCheckpointStore.encodeBitmask(mask),
                Instant.now().toString(), Instant.now().toString(), "missing_materials"
        );
        store.upsertAndSave(cp);

        BuildCheckpointStore reloaded = new BuildCheckpointStore(file);
        reloaded.load();
        BuildCheckpointStore.BuildCheckpoint loaded = reloaded.get("bld-1").orElseThrow();
        assertEquals(BuildCheckpointStore.STATUS_PAUSED, loaded.status());
        assertEquals(3, loaded.placedCount());
        byte[] decoded = BuildCheckpointStore.decodeBitmask(loaded.placedBitmaskBase64(), 20);
        assertTrue(BuildCheckpointStore.isBitSet(decoded, 0));
        assertTrue(BuildCheckpointStore.isBitSet(decoded, 7));
        assertTrue(BuildCheckpointStore.isBitSet(decoded, 19));
        assertFalse(BuildCheckpointStore.isBitSet(decoded, 8));

        // Corrupt file triggers backup without throwing
        Files.writeString(file, "{not-valid-json");
        BuildCheckpointStore corruptReload = new BuildCheckpointStore(file);
        corruptReload.load();
        assertTrue(corruptReload.listAll().isEmpty());
    }
}
