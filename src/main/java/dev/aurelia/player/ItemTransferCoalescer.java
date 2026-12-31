package dev.aurelia.player;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Pure-Java accumulator for real-player item handoffs.
 *
 * <p>Drop coalescing batches rapid {@code Q} drops from the same player over a 30-tick quiet window
 * (with an 80-tick maximum flush cap) and merges identical {@code (itemId, displayName, destination)}
 * entries. The inventory-diff helper compares before/after snapshots of Muse's accessible inventory
 * and reports compact {@code items_added} / {@code items_removed} lists.
 */
public final class ItemTransferCoalescer {

    public static final int QUIET_WINDOW_TICKS = 30;
    public static final int MAX_BATCH_TICKS = 80;

    public static final String DESTINATION_INVENTORY = "inventory";
    public static final String DESTINATION_BACKPACK = "backpack";

    /**
     * One aggregated item entry in a flushed drop batch.
     */
    public record ItemTransferEntry(String itemId, String displayName, int count, String destination) {
    }

    /**
     * A flushed batch of drops from a single real player.
     */
    public record FlushedBatch(UUID playerUuid, String playerName, List<ItemTransferEntry> items) {
    }

    /**
     * One net item count in an inventory diff.
     */
    public record ItemCount(String itemId, String displayName, int count) {
    }

    /**
     * Net inventory change between two snapshots.
     */
    public record InventoryDiff(List<ItemCount> itemsAdded, List<ItemCount> itemsRemoved) {
        public boolean isEmpty() {
            return itemsAdded.isEmpty() && itemsRemoved.isEmpty();
        }
    }

    /**
     * One item stack entry used to build an inventory snapshot.
     */
    public record SnapshotEntry(String itemId, String displayName, int count) {
    }

    private record MergeKey(String itemId, String displayName, String destination) {
    }

    private static final class PendingBatch {
        private final UUID playerUuid;
        private final String playerName;
        private final long firstTick;
        private long lastTick;
        private final Map<MergeKey, Integer> counts = new LinkedHashMap<>();

        private PendingBatch(UUID playerUuid, String playerName, long firstTick, long lastTick) {
            this.playerUuid = playerUuid;
            this.playerName = playerName;
            this.firstTick = firstTick;
            this.lastTick = lastTick;
        }
    }

    private final Map<UUID, PendingBatch> pending = new LinkedHashMap<>();

    /**
     * Records a real-player drop pickup. Counts are merged per {@code (itemId, displayName, destination)}.
     */
    public synchronized void recordDrop(
            long tick,
            UUID playerUuid,
            String playerName,
            String itemId,
            String displayName,
            int count,
            String destination
    ) {
        if (playerUuid == null || itemId == null || itemId.isBlank() || count <= 0) {
            return;
        }
        String safeName = playerName == null ? "" : playerName;
        String safeDisplay = (displayName == null || displayName.isBlank()) ? itemId : displayName;
        String safeDestination = (destination == null || destination.isBlank())
                ? DESTINATION_INVENTORY
                : destination;
        PendingBatch batch = pending.get(playerUuid);
        if (batch == null) {
            batch = new PendingBatch(playerUuid, safeName, tick, tick);
            pending.put(playerUuid, batch);
        } else {
            batch.lastTick = tick;
        }
        MergeKey key = new MergeKey(itemId, safeDisplay, safeDestination);
        batch.counts.merge(key, count, Integer::sum);
    }

    /**
     * Flushes batches whose quiet window or maximum batch age has elapsed.
     */
    public synchronized List<FlushedBatch> tick(long tick) {
        if (pending.isEmpty()) {
            return List.of();
        }
        List<FlushedBatch> flushed = new ArrayList<>();
        Iterator<Map.Entry<UUID, PendingBatch>> iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            PendingBatch batch = iterator.next().getValue();
            boolean quiet = tick - batch.lastTick >= QUIET_WINDOW_TICKS;
            boolean capped = tick - batch.firstTick >= MAX_BATCH_TICKS;
            if (!quiet && !capped) {
                continue;
            }
            iterator.remove();
            flushed.add(toFlushedBatch(batch));
        }
        return flushed;
    }

    /**
     * Flushes every pending batch immediately (used when the companion leaves the world).
     */
    public synchronized List<FlushedBatch> flushAll() {
        if (pending.isEmpty()) {
            return List.of();
        }
        List<FlushedBatch> flushed = new ArrayList<>(pending.size());
        for (PendingBatch batch : pending.values()) {
            flushed.add(toFlushedBatch(batch));
        }
        pending.clear();
        return flushed;
    }

    /**
     * Discards all pending batches.
     */
    public synchronized void clear() {
        pending.clear();
    }

    /**
     * Discards pending batches for a single player.
     */
    public synchronized void removePlayer(UUID playerUuid) {
        if (playerUuid != null) {
            pending.remove(playerUuid);
        }
    }

    private static FlushedBatch toFlushedBatch(PendingBatch batch) {
        List<ItemTransferEntry> entries = new ArrayList<>(batch.counts.size());
        for (Map.Entry<MergeKey, Integer> entry : batch.counts.entrySet()) {
            MergeKey key = entry.getKey();
            entries.add(new ItemTransferEntry(key.itemId(), key.displayName(), entry.getValue(), key.destination()));
        }
        return new FlushedBatch(batch.playerUuid, batch.playerName, List.copyOf(entries));
    }

    /**
     * Aggregates stack entries into a snapshot keyed by item ID.
     */
    public static Map<String, SnapshotEntry> snapshotOf(List<SnapshotEntry> entries) {
        Map<String, SnapshotEntry> out = new LinkedHashMap<>();
        if (entries == null) {
            return out;
        }
        for (SnapshotEntry entry : entries) {
            if (entry == null || entry.itemId() == null || entry.itemId().isBlank() || entry.count() <= 0) {
                continue;
            }
            SnapshotEntry existing = out.get(entry.itemId());
            if (existing == null) {
                out.put(entry.itemId(), new SnapshotEntry(entry.itemId(), entry.displayName(), entry.count()));
            } else {
                out.put(entry.itemId(), new SnapshotEntry(
                        entry.itemId(),
                        existing.displayName(),
                        existing.count() + entry.count()
                ));
            }
        }
        return out;
    }

    /**
     * Computes the net inventory diff between a before and after snapshot.
     */
    public static InventoryDiff computeDiff(
            Map<String, SnapshotEntry> before,
            Map<String, SnapshotEntry> after
    ) {
        Map<String, SnapshotEntry> safeBefore = before == null ? Map.of() : before;
        Map<String, SnapshotEntry> safeAfter = after == null ? Map.of() : after;
        Set<String> itemIds = new TreeSet<>();
        itemIds.addAll(safeBefore.keySet());
        itemIds.addAll(safeAfter.keySet());
        List<ItemCount> added = new ArrayList<>();
        List<ItemCount> removed = new ArrayList<>();
        for (String itemId : itemIds) {
            SnapshotEntry beforeEntry = safeBefore.get(itemId);
            SnapshotEntry afterEntry = safeAfter.get(itemId);
            int beforeCount = beforeEntry == null ? 0 : beforeEntry.count();
            int afterCount = afterEntry == null ? 0 : afterEntry.count();
            if (afterCount > beforeCount) {
                String name = afterEntry != null
                        ? afterEntry.displayName()
                        : (beforeEntry != null ? beforeEntry.displayName() : itemId);
                added.add(new ItemCount(itemId, name, afterCount - beforeCount));
            } else if (beforeCount > afterCount) {
                String name = beforeEntry != null
                        ? beforeEntry.displayName()
                        : (afterEntry != null ? afterEntry.displayName() : itemId);
                removed.add(new ItemCount(itemId, name, beforeCount - afterCount));
            }
        }
        return new InventoryDiff(List.copyOf(added), List.copyOf(removed));
    }
}
