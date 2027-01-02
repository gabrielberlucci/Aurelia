package dev.aurelia.adapter.storage;

import dev.aurelia.provider.StorageProvider;
import dev.aurelia.storage.UnifiedStorageService;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Pure-Java shared helpers for Wave 2 storage network adapters ({@code ae2}, {@code refinedstorage},
 * {@code toms_storage}, {@code integrateddynamics}): anchor deduplication/ranking, query matching,
 * deterministic sorting, RPC parameter parsing, and standardized response builders.
 *
 * <p>Zero Minecraft, NeoForge, or SLF4J imports so all logic is testable offline with JUnit 5.
 */
public final class StorageNetworkSupport {

    public static final int DEFAULT_SEARCH_LIMIT = 50;
    public static final int MAX_SEARCH_LIMIT = 200;

    private StorageNetworkSupport() {
    }

    /**
     * Immutable representation of a discovered storage network access point (wireless terminal or
     * loaded in-world terminal/controller/connector block).
     */
    public record NetworkAnchor(
            String networkType,
            String sourceId,
            String dimension,
            @Nullable Integer x,
            @Nullable Integer y,
            @Nullable Integer z,
            boolean wireless,
            @Nullable Double distance,
            String blockId,
            @Nullable String label
    ) {
        public String deduplicationKey() {
            String normType = networkType == null ? "unknown" : networkType.trim().toLowerCase(Locale.ROOT);
            if (wireless || x == null || y == null || z == null) {
                return normType + ":wireless:" + (sourceId == null ? "" : sourceId.trim().toLowerCase(Locale.ROOT));
            }
            return normType + ":" + normalizeDimension(dimension) + "@" + x + "," + y + "," + z;
        }

        public Map<String, Object> toResponseMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("network_type", networkType);
            map.put("source_id", sourceId);
            map.put("dimension", normalizeDimension(dimension));
            if (x != null && y != null && z != null) {
                Map<String, Object> pos = new LinkedHashMap<>();
                pos.put("x", x);
                pos.put("y", y);
                pos.put("z", z);
                map.put("position", pos);
            } else {
                map.put("position", null);
            }
            map.put("wireless", wireless);
            map.put("distance", distance != null && Double.isFinite(distance) ? round2(distance) : null);
            map.put("block_id", blockId);
            map.put("label", label);
            return map;
        }
    }

    /**
     * Immutable item snapshot read from a storage network.
     */
    public record NetworkItemEntry(
            String itemId,
            int count,
            String displayName,
            List<String> tags
    ) {
        public NetworkItemEntry {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    /**
     * Deduplicates anchors by {@link NetworkAnchor#deduplicationKey()} (preferring wireless or
     * shorter distance when duplicates exist) and ranks them deterministically: wireless first,
     * then ascending distance, then ascending {@code sourceId}.
     */
    public static List<NetworkAnchor> deduplicateAndRankAnchors(List<NetworkAnchor> anchors) {
        if (anchors == null || anchors.isEmpty()) {
            return List.of();
        }
        Map<String, NetworkAnchor> byKey = new LinkedHashMap<>();
        for (NetworkAnchor anchor : anchors) {
            if (anchor == null) {
                continue;
            }
            String key = anchor.deduplicationKey();
            NetworkAnchor existing = byKey.get(key);
            if (existing == null || compareAnchors(anchor, existing) < 0) {
                byKey.put(key, anchor);
            }
        }
        List<NetworkAnchor> sorted = new ArrayList<>(byKey.values());
        sorted.sort(StorageNetworkSupport::compareAnchors);
        return List.copyOf(sorted);
    }

    private static int compareAnchors(NetworkAnchor a, NetworkAnchor b) {
        if (a.wireless() != b.wireless()) {
            return a.wireless() ? -1 : 1;
        }
        double da = a.distance() != null && Double.isFinite(a.distance()) ? a.distance() : Double.MAX_VALUE;
        double db = b.distance() != null && Double.isFinite(b.distance()) ? b.distance() : Double.MAX_VALUE;
        int distCmp = Double.compare(da, db);
        if (distCmp != 0) {
            return distCmp;
        }
        String sa = a.sourceId() == null ? "" : a.sourceId();
        String sb = b.sourceId() == null ? "" : b.sourceId();
        return sa.compareTo(sb);
    }

    /**
     * Aggregates duplicate item IDs, filters using {@link UnifiedStorageService#matchesQuery},
     * sorts by descending count then ascending item ID, and caps the result at {@code limit}.
     */
    public static List<NetworkItemEntry> filterAndSortItems(
            List<NetworkItemEntry> entries,
            @Nullable String query,
            int limit
    ) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        int safeLimit = Math.clamp(limit > 0 ? limit : DEFAULT_SEARCH_LIMIT, 1, MAX_SEARCH_LIMIT);

        Map<String, NetworkItemEntry> aggregated = new LinkedHashMap<>();
        for (NetworkItemEntry entry : entries) {
            if (entry == null || entry.itemId() == null || entry.itemId().isBlank() || entry.count() <= 0) {
                continue;
            }
            if (!UnifiedStorageService.matchesQuery(query, entry.itemId(), entry.displayName(), entry.tags())) {
                continue;
            }
            String normId = normalizeItemId(entry.itemId());
            NetworkItemEntry prev = aggregated.get(normId);
            if (prev == null) {
                String safeName = entry.displayName() != null && !entry.displayName().isBlank()
                        ? entry.displayName()
                        : normId;
                aggregated.put(normId, new NetworkItemEntry(normId, entry.count(), safeName, entry.tags()));
            } else {
                long sum = (long) prev.count() + entry.count();
                int clamped = sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
                List<String> mergedTags = prev.tags().isEmpty() ? entry.tags() : prev.tags();
                aggregated.put(normId, new NetworkItemEntry(normId, clamped, prev.displayName(), mergedTags));
            }
        }

        List<NetworkItemEntry> sorted = new ArrayList<>(aggregated.values());
        sorted.sort(Comparator.comparingInt(NetworkItemEntry::count).reversed()
                .thenComparing(NetworkItemEntry::itemId));
        if (sorted.size() > safeLimit) {
            return List.copyOf(sorted.subList(0, safeLimit));
        }
        return List.copyOf(sorted);
    }

    /**
     * Converts normalized network item entries into {@link StorageProvider.StorageMatch} entries
     * tagged with {@link StorageProvider.Tier#NETWORK}.
     */
    public static List<StorageProvider.StorageMatch> toStorageMatches(
            NetworkAnchor anchor,
            List<NetworkItemEntry> entries
    ) {
        if (anchor == null || entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<StorageProvider.StorageMatch> matches = new ArrayList<>(entries.size());
        for (NetworkItemEntry entry : entries) {
            if (entry == null || entry.count() <= 0) {
                continue;
            }
            matches.add(new StorageProvider.StorageMatch(
                    StorageProvider.Tier.NETWORK.wireName(),
                    anchor.sourceId(),
                    entry.itemId(),
                    entry.count(),
                    entry.displayName(),
                    entry.tags(),
                    normalizeDimension(anchor.dimension()),
                    anchor.x(),
                    anchor.y(),
                    anchor.z(),
                    anchor.distance() != null && Double.isFinite(anchor.distance()) ? round2(anchor.distance()) : null,
                    null
            ));
        }
        return List.copyOf(matches);
    }

    /**
     * Splits a total extracted item count into valid stack sizes capped at {@code maxStackSize}
     * (e.g., {@code 150} with max {@code 64} -> {@code [64, 64, 22]}) so large extractions never
     * produce oversized {@code ItemStack}s.
     */
    public static List<Integer> splitStackCounts(int totalCount, int maxStackSize) {
        if (totalCount <= 0) {
            return List.of();
        }
        int cap = Math.max(1, maxStackSize);
        List<Integer> chunks = new ArrayList<>((totalCount + cap - 1) / cap);
        int remaining = totalCount;
        while (remaining > 0) {
            int next = Math.min(remaining, cap);
            chunks.add(next);
            remaining -= next;
        }
        return List.copyOf(chunks);
    }

    /**
     * Deduplicates ordered items by object identity of the key returned by {@code identityExtractor}
     * (keeping the first occurrence in list order and skipping items whose extracted key is null).
     * Used to deduplicate multiple anchors belonging to the same {@code IGrid} instance.
     */
    public static <T> List<T> deduplicateByIdentity(
            @Nullable List<T> items,
            Function<T, @Nullable Object> identityExtractor
    ) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<T> unique = new ArrayList<>(items.size());
        for (T item : items) {
            if (item == null) {
                continue;
            }
            Object identity = identityExtractor.apply(item);
            if (identity != null && seen.add(identity)) {
                unique.add(item);
            }
        }
        return List.copyOf(unique);
    }

    // --- Standardized RPC response builders ---

    public static Map<String, Object> buildListTerminalsResponse(String networkType, List<NetworkAnchor> anchors) {
        List<Map<String, Object>> rows = new ArrayList<>(anchors.size());
        for (NetworkAnchor anchor : anchors) {
            rows.add(anchor.toResponseMap());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("network_type", networkType);
        data.put("count", rows.size());
        data.put("terminals", rows);
        return data;
    }

    public static Map<String, Object> buildSearchResponse(
            String networkType,
            String query,
            List<StorageProvider.StorageMatch> matches
    ) {
        int totalCount = 0;
        List<Map<String, Object>> rows = new ArrayList<>(matches.size());
        for (StorageProvider.StorageMatch m : matches) {
            totalCount += m.count();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("source_id", m.sourceId());
            row.put("item_id", m.itemId());
            row.put("count", m.count());
            row.put("display_name", m.displayName());
            row.put("tags", m.tags());
            row.put("dimension", m.dimension());
            row.put("distance", m.distance());
            rows.add(row);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("network_type", networkType);
        data.put("query", query == null ? "" : query);
        data.put("match_count", rows.size());
        data.put("total_count", totalCount);
        data.put("items", rows);
        return data;
    }

    public static Map<String, Object> buildExtractResponse(
            String networkType,
            String itemId,
            int requestedCount,
            int extractedCount,
            @Nullable String sourceId
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("network_type", networkType);
        data.put("item_id", normalizeItemId(itemId));
        data.put("requested_count", requestedCount);
        data.put("extracted_count", extractedCount);
        data.put("source_id", sourceId);
        return data;
    }

    public static Map<String, Object> buildInsertResponse(
            String networkType,
            String itemId,
            int requestedCount,
            int insertedCount,
            int remainingCount,
            @Nullable String sourceId
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("network_type", networkType);
        data.put("item_id", normalizeItemId(itemId));
        data.put("requested_count", requestedCount);
        data.put("inserted_count", insertedCount);
        data.put("remaining_count", remainingCount);
        data.put("source_id", sourceId);
        return data;
    }

    public static Map<String, Object> buildStatsResponse(
            String networkType,
            int terminalCount,
            int wirelessCount,
            int distinctItems,
            long totalItems,
            @Nullable Map<String, Object> extra
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("network_type", networkType);
        data.put("terminal_count", terminalCount);
        data.put("wireless_count", wirelessCount);
        data.put("distinct_items", distinctItems);
        data.put("total_items", totalItems);
        if (extra != null && !extra.isEmpty()) {
            data.putAll(extra);
        }
        return data;
    }

    public static Map<String, Object> buildRegisterTerminalResponse(
            String networkType,
            String dimension,
            int x,
            int y,
            int z,
            String blockId,
            @Nullable String label
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("network_type", networkType);
        data.put("dimension", normalizeDimension(dimension));
        Map<String, Object> pos = new LinkedHashMap<>();
        pos.put("x", x);
        pos.put("y", y);
        pos.put("z", z);
        data.put("position", pos);
        data.put("block_id", blockId);
        data.put("label", label);
        return data;
    }

    // --- RPC parameter parsing helpers ---

    @Nullable
    public static String stringParam(Map<String, Object> params, String key) {
        if (params == null) {
            return null;
        }
        Object raw = params.get(key);
        if (raw instanceof String s && !s.isBlank()) {
            return s.trim();
        }
        return null;
    }

    public static int intParam(Map<String, Object> params, String key, int defaultValue) {
        Integer opt = optionalIntParam(params, key);
        return opt != null ? opt : defaultValue;
    }

    @Nullable
    public static Integer optionalIntParam(Map<String, Object> params, String key) {
        if (params == null) {
            return null;
        }
        Object raw = params.get(key);
        if (raw instanceof Number n) {
            double d = n.doubleValue();
            if (Double.isFinite(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                return (int) Math.round(d);
            }
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public static double doubleParam(Map<String, Object> params, String key, double defaultValue) {
        if (params == null) {
            return defaultValue;
        }
        Object raw = params.get(key);
        if (raw instanceof Number n && Double.isFinite(n.doubleValue())) {
            return n.doubleValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                double parsed = Double.parseDouble(s.trim());
                return Double.isFinite(parsed) ? parsed : defaultValue;
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    public static boolean boolParam(Map<String, Object> params, String key, boolean defaultValue) {
        if (params == null) {
            return defaultValue;
        }
        Object raw = params.get(key);
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s && !s.isBlank()) {
            if ("true".equalsIgnoreCase(s.trim())) {
                return true;
            }
            if ("false".equalsIgnoreCase(s.trim())) {
                return false;
            }
        }
        return defaultValue;
    }

    public static String normalizeItemId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    public static String normalizeDimension(@Nullable String dimension) {
        if (dimension == null || dimension.isBlank()) {
            return "minecraft:overworld";
        }
        String trimmed = dimension.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    public static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
