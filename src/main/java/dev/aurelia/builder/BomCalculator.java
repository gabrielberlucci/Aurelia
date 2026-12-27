package dev.aurelia.builder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Pure-Java Bill of Materials (BOM) calculator supporting palette remapping,
 * world-origin diffing, multi-tier storage stock cross-referencing, rare-item flagging,
 * and substitute suggestions.
 */
public final class BomCalculator {

    private BomCalculator() {
    }

    @FunctionalInterface
    public interface BlockItemResolver {
        /**
         * Resolves a canonical blockstate string into its survival placement item ID and item count
         * (e.g., double slab = 2, upper door / bed head = 0, missing mod block = loaded=false).
         */
        ResolvedItem resolve(String canonicalBlockState);

        static BlockItemResolver identityFallback() {
            return state -> {
                String blockId = BlockStateTransform.extractBlockId(state);
                Map<String, String> props = BlockStateTransform.parse(state).properties();
                int count = requiredCountForProperties(blockId, props);
                return new ResolvedItem(true, blockId, count);
            };
        }
    }

    public record ResolvedItem(boolean loaded, String itemId, int count) {
    }

    public record StockSnapshot(int total, Map<String, Integer> byTier) {
        public static StockSnapshot empty() {
            return new StockSnapshot(0, Map.of());
        }
    }

    @FunctionalInterface
    public interface WorldStateDiff {
        /**
         * Returns {@code ALREADY_MATCHING}, {@code OBSTRUCTION}, or {@code AIR_OR_REPLACEABLE}
         * for a transformed relative block at target origin.
         */
        CellDiff inspect(int relX, int relY, int relZ, String expectedCanonicalState);
    }

    public enum CellDiff {
        ALREADY_MATCHING,
        OBSTRUCTION,
        AIR_OR_REPLACEABLE
    }

    public record BomItem(
            String itemId,
            int required,
            int availableTotal,
            Map<String, Integer> availableByTier,
            int missing,
            boolean rare,
            List<String> suggestedRemaps
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("item_id", itemId);
            map.put("required", required);
            map.put("available", availableTotal);
            map.put("available_by_tier", availableByTier);
            map.put("missing", missing);
            map.put("rare", rare);
            if (suggestedRemaps != null && !suggestedRemaps.isEmpty()) {
                map.put("suggested_remaps", suggestedRemaps);
            }
            return map;
        }
    }

    public record BomReport(
            String blueprintId,
            int totalBlocks,
            int alreadyPlaced,
            int remainingBlocks,
            int obstructionsCount,
            List<BomItem> items,
            List<String> unloadedBlocks,
            List<String> rareItems,
            boolean hasAllMaterials
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("blueprint_id", blueprintId);
            map.put("total_blocks", totalBlocks);
            map.put("already_placed", alreadyPlaced);
            map.put("remaining_blocks", remainingBlocks);
            map.put("obstructions_count", obstructionsCount);
            map.put("has_all_materials", hasAllMaterials);
            map.put("unloaded_blocks", unloadedBlocks);
            map.put("rare_items", rareItems);
            List<Map<String, Object>> serializedItems = new ArrayList<>(items.size());
            for (BomItem i : items) {
                serializedItems.add(i.toMap());
            }
            map.put("items", serializedItems);
            return map;
        }

        public Map<String, Object> toSummaryMap() {
            int missingKinds = 0;
            int missingUnits = 0;
            for (BomItem item : items) {
                if (item.missing() > 0) {
                    missingKinds++;
                    missingUnits += item.missing();
                }
            }
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("total_blocks", totalBlocks);
            map.put("already_placed", alreadyPlaced);
            map.put("remaining_blocks", remainingBlocks);
            map.put("obstructions_count", obstructionsCount);
            map.put("has_all_materials", hasAllMaterials);
            map.put("missing_item_types", missingKinds);
            map.put("missing_item_count", missingUnits);
            map.put("unloaded_blocks_count", unloadedBlocks.size());
            map.put("rare_items", rareItems);
            return map;
        }
    }

    public static BomReport calculate(
            Blueprint blueprint,
            BlockItemResolver itemResolver,
            Function<String, StockSnapshot> stockLookup,
            Predicate<String> rareChecker,
            Function<String, List<String>> remapSuggester,
            WorldStateDiff worldDiff
    ) {
        BlockItemResolver resolver = itemResolver != null ? itemResolver : BlockItemResolver.identityFallback();
        Function<String, StockSnapshot> stocks = stockLookup != null ? stockLookup : id -> StockSnapshot.empty();
        Predicate<String> isRare = rareChecker != null ? rareChecker : id -> false;

        Map<String, Integer> requiredCounts = new LinkedHashMap<>();
        Set<String> unloadedBlocks = new LinkedHashSet<>();
        int alreadyPlaced = 0;
        int remainingBlocks = 0;
        int obstructionsCount = 0;

        for (Blueprint.BlueprintBlock block : blueprint.blocks()) {
            String state = blueprint.stateAt(block);
            if (Blueprint.isAirOrVoid(state)) {
                continue;
            }
            if (worldDiff != null) {
                CellDiff diff = worldDiff.inspect(block.x(), block.y(), block.z(), state);
                if (diff == CellDiff.ALREADY_MATCHING) {
                    alreadyPlaced++;
                    continue;
                }
                if (diff == CellDiff.OBSTRUCTION) {
                    obstructionsCount++;
                }
            }
            remainingBlocks++;

            ResolvedItem resolved = resolver.resolve(state);
            if (!resolved.loaded()) {
                unloadedBlocks.add(BlockStateTransform.extractBlockId(state));
                continue;
            }
            if (resolved.count() > 0 && resolved.itemId() != null && !resolved.itemId().isBlank()
                    && !"minecraft:air".equals(resolved.itemId())) {
                requiredCounts.merge(resolved.itemId(), resolved.count(), Integer::sum);
            }
        }

        List<BomItem> items = new ArrayList<>(requiredCounts.size());
        Set<String> rareItems = new LinkedHashSet<>();
        boolean hasAll = unloadedBlocks.isEmpty();

        for (Map.Entry<String, Integer> entry : requiredCounts.entrySet()) {
            String itemId = entry.getKey();
            int required = entry.getValue();
            StockSnapshot stock = stocks.apply(itemId);
            if (stock == null) {
                stock = StockSnapshot.empty();
            }
            int missing = Math.max(0, required - stock.total());
            boolean rare = isRare.test(itemId);
            if (rare) {
                rareItems.add(itemId);
            }
            if (missing > 0) {
                hasAll = false;
            }
            List<String> suggestions = (missing > 0 && remapSuggester != null)
                    ? remapSuggester.apply(itemId)
                    : List.of();
            items.add(new BomItem(
                    itemId,
                    required,
                    stock.total(),
                    stock.byTier(),
                    missing,
                    rare,
                    suggestions != null ? suggestions : List.of()
            ));
        }

        items.sort(Comparator.comparingInt(BomItem::missing).reversed()
                .thenComparingInt(BomItem::required).reversed()
                .thenComparing(BomItem::itemId));

        return new BomReport(
                blueprint.blueprintId(),
                blueprint.blockCount(),
                alreadyPlaced,
                remainingBlocks,
                obstructionsCount,
                List.copyOf(items),
                List.copyOf(unloadedBlocks),
                List.copyOf(rareItems),
                hasAll
        );
    }

    /**
     * Pure-Java survival item count helper for multi-part and double blocks.
     */
    public static int requiredCountForProperties(String blockId, Map<String, String> properties) {
        if (properties == null || properties.isEmpty()) {
            return 1;
        }
        String type = properties.get("type");
        if ("double".equals(type) && blockId.contains("slab")) {
            return 2;
        }
        String half = properties.get("half");
        if ("upper".equals(half) && (blockId.contains("door") || blockId.contains("tall")
                || blockId.contains("sunflower") || blockId.contains("lilac")
                || blockId.contains("rose_bush") || blockId.contains("peony")
                || blockId.contains("pitcher_plant"))) {
            return 0;
        }
        String part = properties.get("part");
        if ("head".equals(part) && blockId.endsWith("_bed")) {
            return 0;
        }
        return 1;
    }
}
