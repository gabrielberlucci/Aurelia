package dev.aurelia.adapter.storage;

import dev.aurelia.provider.StorageProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageNetworkSupportTest {

    @Test
    void deduplicatesAndRanksWirelessBeforeNearestBlockAnchors() {
        List<StorageNetworkSupport.NetworkAnchor> raw = List.of(
                new StorageNetworkSupport.NetworkAnchor("ae2", "ae2:b2", "minecraft:overworld", 10, 64, 10, false, 14.2, "ae2:terminal", null),
                new StorageNetworkSupport.NetworkAnchor("ae2", "ae2:b1_far", "minecraft:overworld", 2, 64, 2, false, 8.5, "ae2:terminal", null),
                new StorageNetworkSupport.NetworkAnchor("ae2", "ae2:b1_near", "minecraft:overworld", 2, 64, 2, false, 3.1, "ae2:terminal", "Main"),
                new StorageNetworkSupport.NetworkAnchor("ae2", "ae2:wireless:inv:4", "minecraft:overworld", null, null, null, true, 0.0, "ae2:wireless_crafting_terminal", "Portable")
        );

        List<StorageNetworkSupport.NetworkAnchor> ranked = StorageNetworkSupport.deduplicateAndRankAnchors(raw);
        assertEquals(3, ranked.size());
        assertTrue(ranked.get(0).wireless());
        assertEquals(3.1, ranked.get(1).distance());
        assertEquals("Main", ranked.get(1).label());
        assertEquals(14.2, ranked.get(2).distance());
    }

    @Test
    void filtersAggregatesSortsAndCapsNetworkItems() {
        List<StorageNetworkSupport.NetworkItemEntry> entries = List.of(
                new StorageNetworkSupport.NetworkItemEntry("minecraft:iron_ingot", 40, "Iron Ingot", List.of("c:ingots/iron")),
                new StorageNetworkSupport.NetworkItemEntry("iron_ingot", 24, "Iron Ingot", List.of("c:ingots/iron")),
                new StorageNetworkSupport.NetworkItemEntry("minecraft:gold_ingot", 128, "Gold Ingot", List.of("c:ingots/gold")),
                new StorageNetworkSupport.NetworkItemEntry("minecraft:oak_planks", 500, "Oak Planks", List.of("minecraft:planks")),
                new StorageNetworkSupport.NetworkItemEntry("minecraft:dirt", 0, "Dirt", List.of())
        );

        List<StorageNetworkSupport.NetworkItemEntry> ingots = StorageNetworkSupport.filterAndSortItems(entries, "ingot", 10);
        assertEquals(2, ingots.size());
        assertEquals("minecraft:gold_ingot", ingots.get(0).itemId());
        assertEquals(128, ingots.get(0).count());
        assertEquals("minecraft:iron_ingot", ingots.get(1).itemId());
        assertEquals(64, ingots.get(1).count());

        List<StorageNetworkSupport.NetworkItemEntry> tagged = StorageNetworkSupport.filterAndSortItems(entries, "#minecraft:planks", 1);
        assertEquals(1, tagged.size());
        assertEquals("minecraft:oak_planks", tagged.get(0).itemId());
    }

    @Test
    void convertsMatchesToNetworkTierAndParsesRpcParams() {
        StorageNetworkSupport.NetworkAnchor anchor = new StorageNetworkSupport.NetworkAnchor(
                "toms_storage", "toms_storage:overworld@1,64,2", "minecraft:overworld", 1, 64, 2, false, 4.567, "toms_storage:ts.storage_terminal", null
        );
        List<StorageProvider.StorageMatch> matches = StorageNetworkSupport.toStorageMatches(
                anchor,
                List.of(new StorageNetworkSupport.NetworkItemEntry("minecraft:cobblestone", 256, "Cobblestone", List.of("c:cobblestones")))
        );
        assertEquals(1, matches.size());
        assertEquals("network", matches.get(0).tier());
        assertEquals(4.57, matches.get(0).distance());

        Map<String, Object> params = Map.of(
                "query", " iron ",
                "count", 16.0,
                "limit", "25",
                "force", "true",
                "ratio", "0.75"
        );
        assertEquals("iron", StorageNetworkSupport.stringParam(params, "query"));
        assertNull(StorageNetworkSupport.stringParam(params, "missing"));
        assertEquals(16, StorageNetworkSupport.intParam(params, "count", 1));
        assertEquals(25, StorageNetworkSupport.intParam(params, "limit", 50));
        assertTrue(StorageNetworkSupport.boolParam(params, "force", false));
        assertEquals(0.75, StorageNetworkSupport.doubleParam(params, "ratio", 0.0));
        assertEquals("minecraft:diamond", StorageNetworkSupport.normalizeItemId("DIAMOND"));
    }

    @Test
    void splitsExtractedStackCountsAndDeduplicatesByGridIdentity() {
        assertEquals(List.of(64, 64, 22), StorageNetworkSupport.splitStackCounts(150, 64));
        assertEquals(List.of(1, 1, 1), StorageNetworkSupport.splitStackCounts(3, 1));
        assertEquals(List.of(), StorageNetworkSupport.splitStackCounts(0, 64));
        assertEquals(List.of(16, 4), StorageNetworkSupport.splitStackCounts(20, 16));

        Object gridA = new Object();
        Object gridB = new Object();
        record AnchorGrid(String id, Object grid) {}
        List<AnchorGrid> raw = List.of(
                new AnchorGrid("wireless", gridA),
                new AnchorGrid("cable_terminal_1", gridA),
                new AnchorGrid("drive_2", gridB),
                new AnchorGrid("unlinked", null)
        );
        List<AnchorGrid> unique = StorageNetworkSupport.deduplicateByIdentity(raw, AnchorGrid::grid);
        assertEquals(List.of("wireless", "drive_2"), unique.stream().map(AnchorGrid::id).toList());

        Map<String, Object> failData = StorageNetworkSupport.buildExtractResponse("ae2", "diamond", 10, 0, null);
        assertEquals("ae2", failData.get("network_type"));
        assertEquals("minecraft:diamond", failData.get("item_id"));
        assertEquals(10, failData.get("requested_count"));
        assertEquals(0, failData.get("extracted_count"));
    }
}
