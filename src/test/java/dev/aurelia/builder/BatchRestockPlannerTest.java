package dev.aurelia.builder;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BatchRestockPlannerTest {

    private static Blueprint blueprintOf(Map<Blueprint.BlockPos3, String> placements) {
        return Blueprint.fromPlacements("restock", "Restock Fixture", Blueprint.FORMAT_BLUEPRINT,
                placements, List.of(), "muse", "2026-01-01T00:00:00Z", 1000);
    }

    @Test
    void buildsMultiItemBatchShoppingListWithinFreeSlots() {
        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        for (int i = 0; i < 10; i++) {
            placements.put(new Blueprint.BlockPos3(i, 0, 0), "minecraft:cobblestone");
        }
        for (int i = 0; i < 5; i++) {
            placements.put(new Blueprint.BlockPos3(i, 1, 0), "minecraft:glass");
        }
        Blueprint blueprint = blueprintOf(placements);
        Map<String, Integer> inventory = new LinkedHashMap<>();
        inventory.put("minecraft:cobblestone", 4);
        inventory.put("minecraft:glass", 0);

        BatchRestockPlanner.BatchPlan plan = BatchRestockPlanner.plan(
                blueprint, BuildCheckpointStore.newBitmask(blueprint.blockCount()),
                inventory, 2, true
        );

        assertTrue(plan.items().size() <= 2, "Shopping list must fit free inventory slots");
        assertEquals(6, plan.missingMaterials().get("minecraft:cobblestone"));
        assertEquals(5, plan.missingMaterials().get("minecraft:glass"));
        assertTrue(plan.items().stream().anyMatch(i -> "minecraft:cobblestone".equals(i.itemId()) && i.count() == 6));
        assertTrue(plan.items().stream().anyMatch(i -> "minecraft:glass".equals(i.itemId()) && i.count() == 5));
        assertFalse(plan.items().stream().anyMatch(BatchRestockPlanner.ShoppingItem::scaffolding),
                "Hover flight available means no scaffolding reserve is needed");
        assertEquals(0, plan.scaffoldingReserve());
    }

    @Test
    void scaffoldingNeverConsumesUnitsReservedForRemainingBom() {
        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        for (int i = 0; i < 10; i++) {
            placements.put(new Blueprint.BlockPos3(i, 0, 0), "minecraft:cobblestone");
        }
        Blueprint blueprint = blueprintOf(placements);
        byte[] mask = BuildCheckpointStore.newBitmask(blueprint.blockCount());

        Map<String, Integer> inventory = new LinkedHashMap<>();
        inventory.put("minecraft:cobblestone", 10); // exactly reserved for the blueprint BOM
        inventory.put("minecraft:dirt", 5);         // genuine disposable surplus

        Map<String, Integer> bom = BatchRestockPlanner.remainingBom(blueprint, mask);
        assertEquals(10, bom.get("minecraft:cobblestone"));
        assertEquals(5, BatchRestockPlanner.availableScaffoldingUnits(inventory, bom),
                "Only the unreserved dirt surplus is safe scaffolding");
        assertEquals("minecraft:dirt", BatchRestockPlanner.selectScaffoldingItemId(inventory, bom));

        BatchRestockPlanner.BatchPlan plan = BatchRestockPlanner.plan(blueprint, mask, inventory, 0, false);
        assertEquals(5, plan.scaffoldingReserve());
        assertEquals(10, plan.reservedForBom().get("minecraft:cobblestone"));
        assertTrue(plan.items().isEmpty());

        Map<String, Integer> reservedOnly = new LinkedHashMap<>();
        reservedOnly.put("minecraft:cobblestone", 10);
        assertEquals(0, BatchRestockPlanner.availableScaffoldingUnits(reservedOnly, bom),
                "BOM-reserved cobblestone must never be counted as scaffolding");
    }

    @Test
    void scaffoldingShoppingUsesNonBomCandidateWhenNoSurplusExists() {
        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        for (int i = 0; i < 10; i++) {
            placements.put(new Blueprint.BlockPos3(i, 0, 0), "minecraft:cobblestone");
        }
        Blueprint blueprint = blueprintOf(placements);
        Map<String, Integer> inventory = new LinkedHashMap<>();
        inventory.put("minecraft:cobblestone", 10);

        BatchRestockPlanner.BatchPlan plan = BatchRestockPlanner.plan(
                blueprint, BuildCheckpointStore.newBitmask(blueprint.blockCount()),
                inventory, 2, false
        );
        assertTrue(plan.scaffoldingReserve() > 0);
        assertFalse(plan.items().stream().anyMatch(item -> item.scaffolding()
                        && "minecraft:cobblestone".equals(item.itemId())),
                "Scaffolding shopping must not request extra cobblestone reserved for the BOM");
        assertTrue(plan.items().stream().anyMatch(BatchRestockPlanner.ShoppingItem::scaffolding));
    }
}
