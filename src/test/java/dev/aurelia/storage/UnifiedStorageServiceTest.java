package dev.aurelia.storage;

import dev.aurelia.memory.WorldMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnifiedStorageServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void searchesInCanonicalFourTierPriorityOrderAndIsolatesBrokenProviders() {
        WorldMemoryStore memory = new WorldMemoryStore(tempDir.resolve(WorldMemoryStore.FILE_NAME));
        memory.load();
        memory.upsertChest(new WorldMemoryStore.ChestEntry(
                "minecraft:overworld@10,64,0",
                "minecraft:overworld",
                10, 64, 0,
                null,
                "minecraft:chest",
                "Chest",
                27,
                1,
                List.of(new WorldMemoryStore.StoredItem("minecraft:iron_ingot", 24, "Iron Ingot", List.of("c:ingots/iron"))),
                100L
        ));
        memory.upsertChest(new WorldMemoryStore.ChestEntry(
                "minecraft:overworld@4,64,0",
                "minecraft:overworld",
                4, 64, 0,
                null,
                "minecraft:barrel",
                "Barrel",
                27,
                1,
                List.of(new WorldMemoryStore.StoredItem("minecraft:iron_ingot", 8, "Iron Ingot", List.of("c:ingots/iron"))),
                101L
        ));

        UnifiedStorageService service = new UnifiedStorageService(memory);
        service.registerOfflineProviderForTest("broken_backpack", UnifiedStorageService.TIER_BACKPACK, 200,
                req -> { throw new RuntimeException("boom"); });
        service.registerOfflineProviderForTest("sophisticated_backpack", UnifiedStorageService.TIER_BACKPACK, 100,
                req -> List.of(new UnifiedStorageService.SearchMatchEntry(
                        UnifiedStorageService.TIER_BACKPACK, "sophisticated_backpack",
                        "minecraft:iron_ingot", 12, "Iron Ingot", List.of("c:ingots/iron"),
                        "minecraft:overworld", 0, 64, 0, 0.0, 2, null, null
                )));
        service.registerOfflineProviderForTest("ae2_network", UnifiedStorageService.TIER_NETWORK, 100,
                req -> List.of(new UnifiedStorageService.SearchMatchEntry(
                        UnifiedStorageService.TIER_NETWORK, "ae2_network",
                        "minecraft:iron_ingot", 64, "Iron Ingot", List.of("c:ingots/iron"),
                        "minecraft:overworld", 0, 64, 0, 0.0, null, null, null
                )));

        List<UnifiedStorageService.SearchMatchEntry> inventory = List.of(
                new UnifiedStorageService.SearchMatchEntry(
                        UnifiedStorageService.TIER_INVENTORY, "companion_inventory",
                        "minecraft:iron_ingot", 5, "Iron Ingot", List.of("c:ingots/iron"),
                        "minecraft:overworld", 0, 64, 0, 0.0, 0, null, null
                )
        );

        UnifiedStorageService.SearchResponse res = service.searchOfflineForTest(
                inventory,
                new UnifiedStorageService.SearchRequest("iron_ingot", null, null, List.of(), 50),
                "minecraft:overworld",
                0.0, 64.0, 0.0
        );

        assertEquals(5, res.matches().size());
        assertEquals(UnifiedStorageService.TIER_INVENTORY, res.matches().get(0).tier());
        assertEquals(UnifiedStorageService.TIER_BACKPACK, res.matches().get(1).tier());
        assertEquals(UnifiedStorageService.TIER_NETWORK, res.matches().get(2).tier());
        assertEquals(UnifiedStorageService.TIER_BASE_CHEST_MAP, res.matches().get(3).tier());
        assertEquals(4, res.matches().get(3).x()); // closer barrel before farther chest
        assertEquals(10, res.matches().get(4).x());
        assertEquals(5 + 12 + 64 + 8 + 24, res.totalCount());
        assertFalse(res.truncated());
        assertEquals(32, res.totalsByTier().get(UnifiedStorageService.TIER_BASE_CHEST_MAP));
    }

    @Test
    void supportsTagSubstringDistanceTierAndLimitFilters() {
        WorldMemoryStore memory = new WorldMemoryStore(tempDir.resolve(WorldMemoryStore.FILE_NAME));
        memory.load();
        memory.upsertChest(new WorldMemoryStore.ChestEntry(
                "minecraft:overworld@3,64,0", "minecraft:overworld", 3, 64, 0, null,
                "minecraft:chest", "Near Chest", 27, 1,
                List.of(new WorldMemoryStore.StoredItem("minecraft:oak_planks", 16, "Oak Planks", List.of("minecraft:planks"))),
                100L
        ));
        memory.upsertChest(new WorldMemoryStore.ChestEntry(
                "minecraft:overworld@50,64,0", "minecraft:overworld", 50, 64, 0, null,
                "minecraft:chest", "Far Chest", 27, 1,
                List.of(new WorldMemoryStore.StoredItem("minecraft:spruce_planks", 32, "Spruce Planks", List.of("minecraft:planks"))),
                101L
        ));

        UnifiedStorageService service = new UnifiedStorageService(memory);
        assertTrue(UnifiedStorageService.matchesQuery("#minecraft:planks", "minecraft:oak_planks", "Oak Planks", List.of("minecraft:planks")));
        assertTrue(UnifiedStorageService.matchesQuery("#planks", "minecraft:oak_planks", "Oak Planks", List.of("minecraft:planks")));
        assertTrue(UnifiedStorageService.matchesQuery("oak", "minecraft:oak_planks", "Oak Planks", List.of()));
        assertFalse(UnifiedStorageService.matchesQuery("#minecraft:logs", "minecraft:oak_planks", "Oak Planks", List.of("minecraft:planks")));

        UnifiedStorageService.SearchResponse filtered = service.searchOfflineForTest(
                List.of(),
                new UnifiedStorageService.SearchRequest("#planks", "minecraft:overworld", 10.0, List.of("base_chest_map"), 1),
                "minecraft:overworld", 0.0, 64.0, 0.0
        );
        assertEquals(1, filtered.matches().size());
        assertEquals("minecraft:oak_planks", filtered.matches().get(0).itemId());
        assertEquals(16, filtered.totalCount());

        assertEquals(
                List.of(UnifiedStorageService.TIER_INVENTORY, UnifiedStorageService.TIER_BASE_CHEST_MAP),
                UnifiedStorageService.parseTierFilter("base_chest_map,inventory")
        );
    }
}
