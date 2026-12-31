package dev.aurelia.builder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java lookahead batch restock planner. Combines upcoming unplaced blueprint BOM needs
 * with a BOM-safe disposable scaffolding reserve fitting the companion's free inventory slots.
 * Never treats units reserved for the remaining blueprint BOM as disposable scaffolding.
 */
public final class BatchRestockPlanner {

    public static final int DEFAULT_SCAFFOLDING_RESERVE = 64;
    public static final int DEFAULT_MAX_STACK = 64;

    /**
     * Prioritized disposable scaffolding block IDs (matching {@code ScaffoldingFlightProvider}).
     * Kept duplicated here as plain strings so this planner stays 100% pure Java.
     */
    public static final List<String> DISPOSABLE_SCAFFOLDING_IDS = List.of(
            "minecraft:scaffolding",
            "minecraft:dirt",
            "minecraft:cobblestone",
            "minecraft:cobbled_deepslate",
            "minecraft:netherrack",
            "minecraft:tuff",
            "minecraft:sandstone",
            "minecraft:stone",
            "minecraft:andesite",
            "minecraft:diorite",
            "minecraft:granite",
            "minecraft:oak_planks",
            "minecraft:spruce_planks",
            "minecraft:birch_planks",
            "minecraft:jungle_planks",
            "minecraft:acacia_planks",
            "minecraft:dark_oak_planks",
            "minecraft:mangrove_planks",
            "minecraft:cherry_planks",
            "minecraft:bamboo_planks",
            "minecraft:crimson_planks",
            "minecraft:warped_planks"
    );

    private BatchRestockPlanner() {
    }

    public record ShoppingItem(
            String itemId,
            int count,
            boolean scaffolding,
            int priority
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("item_id", itemId);
            map.put("count", count);
            map.put("scaffolding", scaffolding);
            map.put("priority", priority);
            return map;
        }
    }

    public record BatchPlan(
            List<ShoppingItem> items,
            Map<String, Integer> reservedForBom,
            Map<String, Integer> missingMaterials,
            int scaffoldingReserve,
            String scaffoldingItemId
    ) {
    }

    public static Map<String, Integer> remainingBom(Blueprint blueprint, byte[] placedBitmask) {
        Map<String, Integer> bom = new LinkedHashMap<>();
        List<Blueprint.BlueprintBlock> blocks = blueprint.blocks();
        for (int i = 0; i < blocks.size(); i++) {
            if (BuildCheckpointStore.isBitSet(placedBitmask, i)) {
                continue;
            }
            String state = blueprint.stateAt(blocks.get(i));
            if (Blueprint.isAirOrVoid(state)) {
                continue;
            }
            BlockStateTransform.ParsedState parsed = BlockStateTransform.parse(state);
            int count = BomCalculator.requiredCountForProperties(parsed.blockId(), parsed.properties());
            if (count > 0) {
                bom.merge(parsed.blockId(), count, Integer::sum);
            }
        }
        return bom;
    }

    public static int availableScaffoldingUnits(Map<String, Integer> inventoryCounts,
                                                Map<String, Integer> remainingBom) {
        int total = 0;
        for (String id : DISPOSABLE_SCAFFOLDING_IDS) {
            int have = inventoryCounts.getOrDefault(id, 0);
            int reserved = remainingBom.getOrDefault(id, 0);
            total += Math.max(0, have - reserved);
        }
        return total;
    }

    /**
     * Selects a disposable scaffolding item ID that is safe to use without touching BOM-reserved
     * units. Prefers IDs with existing surplus, then any candidate absent from the remaining BOM.
     */
    public static String selectScaffoldingItemId(Map<String, Integer> inventoryCounts,
                                                 Map<String, Integer> remainingBom) {
        for (String id : DISPOSABLE_SCAFFOLDING_IDS) {
            int have = inventoryCounts.getOrDefault(id, 0);
            int reserved = remainingBom.getOrDefault(id, 0);
            if (have > reserved) {
                return id;
            }
        }
        for (String id : DISPOSABLE_SCAFFOLDING_IDS) {
            if (remainingBom.getOrDefault(id, 0) == 0) {
                return id;
            }
        }
        return null;
    }

    public static BatchPlan plan(Blueprint blueprint, byte[] placedBitmask, Map<String, Integer> inventoryCounts,
                                 int freeSlots, boolean hoverFlightAvailable) {
        return plan(blueprint, placedBitmask, inventoryCounts, freeSlots, hoverFlightAvailable,
                DEFAULT_SCAFFOLDING_RESERVE, DEFAULT_MAX_STACK);
    }

    public static BatchPlan plan(Blueprint blueprint, byte[] placedBitmask, Map<String, Integer> inventoryCounts,
                                 int freeSlots, boolean hoverFlightAvailable,
                                 int scaffoldingReserveTarget, int maxStackSize) {
        Map<String, Integer> safeInventory = inventoryCounts == null ? Map.of() : inventoryCounts;
        Map<String, Integer> bom = remainingBom(blueprint, placedBitmask);
        Map<String, Integer> missing = new LinkedHashMap<>();
        Map<String, Integer> earliestLayer = new LinkedHashMap<>();

        List<Blueprint.BlueprintBlock> blocks = blueprint.blocks();
        for (int i = 0; i < blocks.size(); i++) {
            if (BuildCheckpointStore.isBitSet(placedBitmask, i)) {
                continue;
            }
            Blueprint.BlueprintBlock b = blocks.get(i);
            String state = blueprint.stateAt(b);
            if (Blueprint.isAirOrVoid(state)) {
                continue;
            }
            BlockStateTransform.ParsedState parsed = BlockStateTransform.parse(state);
            int count = BomCalculator.requiredCountForProperties(parsed.blockId(), parsed.properties());
            if (count <= 0) {
                continue;
            }
            earliestLayer.merge(parsed.blockId(), b.y(), Math::min);
        }
        for (Map.Entry<String, Integer> entry : bom.entrySet()) {
            int have = safeInventory.getOrDefault(entry.getKey(), 0);
            int need = entry.getValue() - have;
            if (need > 0) {
                missing.put(entry.getKey(), need);
            }
        }

        int slots = Math.max(0, freeSlots);
        int stackCap = Math.max(1, maxStackSize);
        List<Map.Entry<String, Integer>> missingEntries = new ArrayList<>(missing.entrySet());
        missingEntries.sort(Comparator.comparingInt((Map.Entry<String, Integer> e) ->
                        earliestLayer.getOrDefault(e.getKey(), Integer.MAX_VALUE))
                .thenComparing(Comparator.comparingInt((Map.Entry<String, Integer> e) -> e.getValue()).reversed())
                .thenComparing(Map.Entry::getKey));

        List<ShoppingItem> items = new ArrayList<>();
        int slotBudget = slots;
        for (Map.Entry<String, Integer> entry : missingEntries) {
            if (slotBudget <= 0) {
                break;
            }
            int count = Math.min(stackCap, entry.getValue());
            items.add(new ShoppingItem(entry.getKey(), count, false,
                    earliestLayer.getOrDefault(entry.getKey(), Integer.MAX_VALUE)));
            slotBudget--;
        }

        int reserve = 0;
        String scaffoldingItemId = null;
        if (!hoverFlightAvailable && scaffoldingReserveTarget > 0) {
            int target = Math.min(scaffoldingReserveTarget, stackCap * 2);
            int surplusTotal = availableScaffoldingUnits(safeInventory, bom);
            reserve = Math.min(target, surplusTotal);
            scaffoldingItemId = selectScaffoldingItemId(safeInventory, bom);
            if (reserve < target && slotBudget > 0 && scaffoldingItemId != null
                    && bom.getOrDefault(scaffoldingItemId, 0) == 0) {
                int need = Math.min(stackCap, target - reserve);
                if (need > 0) {
                    items.add(new ShoppingItem(scaffoldingItemId, need, true, Integer.MAX_VALUE));
                    reserve += need;
                    slotBudget--;
                }
            }
            if (scaffoldingItemId != null && reserve > 0) {
                int availableForChosen = Math.max(0,
                        safeInventory.getOrDefault(scaffoldingItemId, 0)
                                - bom.getOrDefault(scaffoldingItemId, 0));
                if (availableForChosen == 0 && reserve == surplusTotal) {
                    // reserve was fulfilled by another surplus disposable ID; still safe
                }
            }
        }

        return new BatchPlan(List.copyOf(items), Map.copyOf(bom), Map.copyOf(missing),
                Math.max(0, reserve), scaffoldingItemId);
    }
}
