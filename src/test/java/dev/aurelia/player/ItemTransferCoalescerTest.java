package dev.aurelia.player;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItemTransferCoalescerTest {

    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void rapidDropsCoalesceAcrossQuietWindowAndMergeIdenticalEntries() {
        ItemTransferCoalescer coalescer = new ItemTransferCoalescer();
        coalescer.recordDrop(0L, ALICE, "Alice", "minecraft:redstone", "Redstone Dust", 8, "inventory");
        coalescer.recordDrop(10L, ALICE, "Alice", "minecraft:redstone", "Redstone Dust", 8, "inventory");
        coalescer.recordDrop(20L, ALICE, "Alice", "minecraft:iron_ingot", "Iron Ingot", 2, "backpack");

        assertTrue(coalescer.tick(49L).isEmpty());

        List<ItemTransferCoalescer.FlushedBatch> flushed = coalescer.tick(50L);
        assertEquals(1, flushed.size());
        ItemTransferCoalescer.FlushedBatch batch = flushed.get(0);
        assertEquals(ALICE, batch.playerUuid());
        assertEquals("Alice", batch.playerName());
        assertEquals(2, batch.items().size());
        ItemTransferCoalescer.ItemTransferEntry redstone = batch.items().stream()
                .filter(e -> e.itemId().equals("minecraft:redstone"))
                .findFirst()
                .orElseThrow();
        assertEquals(16, redstone.count());
        assertEquals("inventory", redstone.destination());
        ItemTransferCoalescer.ItemTransferEntry iron = batch.items().stream()
                .filter(e -> e.itemId().equals("minecraft:iron_ingot"))
                .findFirst()
                .orElseThrow();
        assertEquals(2, iron.count());
        assertEquals("backpack", iron.destination());
    }

    @Test
    void maxBatchCapFlushesEvenWhenDropsKeepArriving() {
        ItemTransferCoalescer coalescer = new ItemTransferCoalescer();
        coalescer.recordDrop(0L, ALICE, "Alice", "minecraft:dirt", "Dirt", 1, "inventory");
        coalescer.recordDrop(79L, ALICE, "Alice", "minecraft:dirt", "Dirt", 1, "inventory");

        assertTrue(coalescer.tick(79L).isEmpty());

        List<ItemTransferCoalescer.FlushedBatch> flushed = coalescer.tick(80L);
        assertEquals(1, flushed.size());
        assertEquals(2, flushed.get(0).items().get(0).count());
    }

    @Test
    void separatePlayersAreIsolated() {
        ItemTransferCoalescer coalescer = new ItemTransferCoalescer();
        coalescer.recordDrop(0L, ALICE, "Alice", "minecraft:redstone", "Redstone Dust", 4, "inventory");
        coalescer.recordDrop(0L, BOB, "Bob", "minecraft:redstone", "Redstone Dust", 6, "inventory");

        List<ItemTransferCoalescer.FlushedBatch> flushed = coalescer.tick(30L);
        assertEquals(2, flushed.size());
        ItemTransferCoalescer.FlushedBatch aliceBatch = flushed.stream()
                .filter(b -> b.playerUuid().equals(ALICE))
                .findFirst()
                .orElseThrow();
        ItemTransferCoalescer.FlushedBatch bobBatch = flushed.stream()
                .filter(b -> b.playerUuid().equals(BOB))
                .findFirst()
                .orElseThrow();
        assertEquals(4, aliceBatch.items().get(0).count());
        assertEquals(6, bobBatch.items().get(0).count());
    }

    @Test
    void computeDiffReportsAddedRemovedAndMixedExchanges() {
        Map<String, ItemTransferCoalescer.SnapshotEntry> before = ItemTransferCoalescer.snapshotOf(List.of(
                new ItemTransferCoalescer.SnapshotEntry("minecraft:redstone", "Redstone Dust", 10),
                new ItemTransferCoalescer.SnapshotEntry("minecraft:iron_ingot", "Iron Ingot", 5)
        ));
        Map<String, ItemTransferCoalescer.SnapshotEntry> after = ItemTransferCoalescer.snapshotOf(List.of(
                new ItemTransferCoalescer.SnapshotEntry("minecraft:redstone", "Redstone Dust", 26),
                new ItemTransferCoalescer.SnapshotEntry("minecraft:iron_ingot", "Iron Ingot", 2),
                new ItemTransferCoalescer.SnapshotEntry("minecraft:gold_ingot", "Gold Ingot", 3)
        ));

        ItemTransferCoalescer.InventoryDiff diff = ItemTransferCoalescer.computeDiff(before, after);
        assertFalse(diff.isEmpty());
        assertEquals(2, diff.itemsAdded().size());
        assertEquals(1, diff.itemsRemoved().size());
        assertEquals(16, diff.itemsAdded().stream()
                .filter(i -> i.itemId().equals("minecraft:redstone"))
                .findFirst()
                .orElseThrow()
                .count());
        assertEquals(3, diff.itemsAdded().stream()
                .filter(i -> i.itemId().equals("minecraft:gold_ingot"))
                .findFirst()
                .orElseThrow()
                .count());
        assertEquals(3, diff.itemsRemoved().get(0).count());
        assertEquals("minecraft:iron_ingot", diff.itemsRemoved().get(0).itemId());
    }

    @Test
    void computeDiffReturnsEmptyWhenOnlySlotsWereRearranged() {
        Map<String, ItemTransferCoalescer.SnapshotEntry> before = ItemTransferCoalescer.snapshotOf(List.of(
                new ItemTransferCoalescer.SnapshotEntry("minecraft:redstone", "Redstone Dust", 16),
                new ItemTransferCoalescer.SnapshotEntry("minecraft:iron_ingot", "Iron Ingot", 4)
        ));
        Map<String, ItemTransferCoalescer.SnapshotEntry> after = ItemTransferCoalescer.snapshotOf(List.of(
                new ItemTransferCoalescer.SnapshotEntry("minecraft:iron_ingot", "Iron Ingot", 4),
                new ItemTransferCoalescer.SnapshotEntry("minecraft:redstone", "Redstone Dust", 16)
        ));

        ItemTransferCoalescer.InventoryDiff diff = ItemTransferCoalescer.computeDiff(before, after);
        assertTrue(diff.isEmpty());
    }

    @Test
    void snapshotOfAggregatesStacksOfTheSameItem() {
        Map<String, ItemTransferCoalescer.SnapshotEntry> snapshot = ItemTransferCoalescer.snapshotOf(List.of(
                new ItemTransferCoalescer.SnapshotEntry("minecraft:redstone", "Redstone Dust", 16),
                new ItemTransferCoalescer.SnapshotEntry("minecraft:redstone", "Redstone Dust", 24)
        ));
        assertEquals(1, snapshot.size());
        assertEquals(40, snapshot.get("minecraft:redstone").count());
    }
}
