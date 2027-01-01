package dev.aurelia.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeIndexAndTreeTest {

    private static RecipeIndex sampleIndex() {
        return new RecipeIndex(List.of(
                new RecipeIndex.RecipeEntry(
                        "minecraft:piston",
                        "minecraft:crafting",
                        "minecraft",
                        List.of(new RecipeIndex.RecipeOutput("minecraft:piston", 1)),
                        List.of(
                                new RecipeIndex.RecipeIngredient(List.of("minecraft:oak_planks", "minecraft:spruce_planks"), List.of("minecraft:planks"), 3),
                                new RecipeIndex.RecipeIngredient(List.of("minecraft:cobblestone"), List.of(), 4),
                                new RecipeIndex.RecipeIngredient(List.of("minecraft:iron_ingot"), List.of(), 1),
                                new RecipeIndex.RecipeIngredient(List.of("minecraft:redstone"), List.of(), 1)
                        ),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "Piston"
                ),
                new RecipeIndex.RecipeEntry(
                        "minecraft:oak_planks",
                        "minecraft:crafting",
                        "minecraft",
                        List.of(new RecipeIndex.RecipeOutput("minecraft:oak_planks", 4)),
                        List.of(new RecipeIndex.RecipeIngredient(List.of("minecraft:oak_log"), List.of("minecraft:oak_logs"), 1)),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "Oak Planks"
                ),
                new RecipeIndex.RecipeEntry(
                        "minecraft:iron_ingot_from_smelting",
                        "minecraft:smelting",
                        "minecraft",
                        List.of(new RecipeIndex.RecipeOutput("minecraft:iron_ingot", 1)),
                        List.of(new RecipeIndex.RecipeIngredient(List.of("minecraft:raw_iron"), List.of(), 1)),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "Iron Ingot"
                ),
                // Reversible cycle: iron_ingot <-> iron_block
                new RecipeIndex.RecipeEntry(
                        "minecraft:iron_ingot_from_iron_block",
                        "minecraft:crafting",
                        "minecraft",
                        List.of(new RecipeIndex.RecipeOutput("minecraft:iron_ingot", 9)),
                        List.of(new RecipeIndex.RecipeIngredient(List.of("minecraft:iron_block"), List.of(), 1)),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "Iron Ingot"
                ),
                new RecipeIndex.RecipeEntry(
                        "minecraft:iron_block",
                        "minecraft:crafting",
                        "minecraft",
                        List.of(new RecipeIndex.RecipeOutput("minecraft:iron_block", 1)),
                        List.of(new RecipeIndex.RecipeIngredient(List.of("minecraft:iron_ingot"), List.of(), 9)),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "Block of Iron"
                )
        ));
    }

    @Test
    void searchesByOutputInputTagTypeModAndFreeText() {
        RecipeIndex index = sampleIndex();

        var byOutput = index.search(new RecipeIndex.SearchQuery(null, "minecraft:piston", null, null, null, 10));
        assertEquals(1, byOutput.totalMatches());
        assertEquals("minecraft:piston", byOutput.recipes().get(0).recipeId());

        var byTag = index.search(new RecipeIndex.SearchQuery(null, null, "#minecraft:planks", null, null, 10));
        assertEquals(1, byTag.totalMatches());

        var byType = index.search(new RecipeIndex.SearchQuery(null, null, null, "smelting", null, 10));
        assertEquals(1, byType.totalMatches());
        assertEquals("minecraft:iron_ingot_from_smelting", byType.recipes().get(0).recipeId());

        var byText = index.search(new RecipeIndex.SearchQuery("redstone piston", null, null, null, "minecraft", 10));
        assertEquals(1, byText.totalMatches());
    }

    @Test
    void resolvesCycleSafeCraftingTreeWithBottomUpStepsAndStorageDiff() {
        RecipeIndex index = sampleIndex();
        Map<String, Integer> stock = Map.of(
                "minecraft:cobblestone", 2,
                "minecraft:oak_planks", 3
        );

        RecipeTreeResolver.TreeResult result = RecipeTreeResolver.resolve(
                index,
                new RecipeTreeResolver.TreeRequest("minecraft:piston", 1, 5, true, List.of()),
                6,
                itemId -> stock.getOrDefault(itemId, 0)
        );

        assertTrue(result.storageChecked());
        assertEquals(1, result.rootMissing());
        assertNotNull(result.root());
        assertEquals("minecraft:piston", result.root().recipeId());

        // Bottom-up order: iron_ingot must appear before piston
        assertTrue(result.steps().size() >= 2);
        assertEquals("minecraft:piston", result.steps().get(result.steps().size() - 1).get("output_item"));

        // Planks satisfied completely by storage -> no oak_log raw material required
        var cobble = result.rawMaterials().stream()
                .filter(rm -> rm.itemId().equals("minecraft:cobblestone")).findFirst().orElseThrow();
        assertEquals(4, cobble.required());
        assertEquals(2, cobble.available());
        assertEquals(2, cobble.missing());

        var planks = result.rawMaterials().stream()
                .filter(rm -> rm.itemId().equals("minecraft:oak_planks")).findFirst().orElseThrow();
        assertEquals(3, planks.required());
        assertEquals(3, planks.available());
        assertEquals(0, planks.missing());
        assertTrue(result.rawMaterials().stream().noneMatch(rm -> rm.itemId().equals("minecraft:oak_log")));
    }

    @Test
    void breaksCyclesBetweenIronIngotAndIronBlock() {
        RecipeIndex cyclicOnly = new RecipeIndex(List.of(
                new RecipeIndex.RecipeEntry(
                        "test:a_from_b",
                        "minecraft:crafting",
                        "test",
                        List.of(new RecipeIndex.RecipeOutput("test:a", 1)),
                        List.of(new RecipeIndex.RecipeIngredient(List.of("test:b"), List.of(), 1)),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "A"
                ),
                new RecipeIndex.RecipeEntry(
                        "test:b_from_a",
                        "minecraft:crafting",
                        "test",
                        List.of(new RecipeIndex.RecipeOutput("test:b", 1)),
                        List.of(new RecipeIndex.RecipeIngredient(List.of("test:a"), List.of(), 1)),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "B"
                )
        ));

        RecipeTreeResolver.TreeResult result = RecipeTreeResolver.resolve(
                cyclicOnly,
                new RecipeTreeResolver.TreeRequest("test:a", 1, 6, false, List.of()),
                8,
                null
        );

        assertTrue(result.cycleDetected());
        assertFalse(result.rawMaterials().isEmpty());
    }

    @Test
    void avoidsReversibleUnpackingUnlessBlockIsInStorage() {
        RecipeIndex index = sampleIndex();

        // Without iron_block in storage -> prefers smelting raw_iron over unpacking iron_block
        RecipeTreeResolver.TreeResult noBlock = RecipeTreeResolver.resolve(
                index,
                new RecipeTreeResolver.TreeRequest("minecraft:iron_ingot", 1, 4, true, List.of()),
                6,
                itemId -> 0
        );
        assertEquals("minecraft:iron_ingot_from_smelting", noBlock.root().recipeId());
        assertFalse(noBlock.cycleDetected());

        // With iron_block in storage -> prefers unpacking iron_block immediately
        RecipeTreeResolver.TreeResult withBlock = RecipeTreeResolver.resolve(
                index,
                new RecipeTreeResolver.TreeRequest("minecraft:iron_ingot", 1, 4, true, List.of()),
                6,
                itemId -> "minecraft:iron_block".equals(itemId) ? 2 : 0
        );
        assertEquals("minecraft:iron_ingot_from_iron_block", withBlock.root().recipeId());
    }

    @Test
    void clampsMaxDepthToServerCeiling() {
        RecipeIndex index = sampleIndex();
        RecipeTreeResolver.TreeResult result = RecipeTreeResolver.resolve(
                index,
                new RecipeTreeResolver.TreeRequest("minecraft:piston", 1, 99, false, List.of()),
                3,
                null
        );
        assertEquals(3, result.maxDepth());

        RecipeTreeResolver.TreeResult depth1 = RecipeTreeResolver.resolve(
                index,
                new RecipeTreeResolver.TreeRequest("minecraft:piston", 1, 1, false, List.of()),
                6,
                null
        );
        assertEquals(1, depth1.maxDepth());
        assertTrue(depth1.root().children().stream().allMatch(c -> "max_depth".equals(c.leafReason())));
    }

    @Test
    void mergesExtraClientRecipesWithoutDuplicates() {
        RecipeIndex base = sampleIndex();
        int before = base.size();
        RecipeIndex merged = base.mergeExtras(List.of(
                new RecipeIndex.RecipeEntry(
                        "minecraft:piston",
                        "emi:crafting",
                        "minecraft",
                        List.of(new RecipeIndex.RecipeOutput("minecraft:piston", 1)),
                        List.of(),
                        RecipeIndex.SOURCE_EMI,
                        "Duplicate Piston"
                ),
                new RecipeIndex.RecipeEntry(
                        "mod:special_alloy",
                        "emi:alloy",
                        "mod",
                        List.of(new RecipeIndex.RecipeOutput("mod:special_alloy", 2)),
                        List.of(new RecipeIndex.RecipeIngredient(List.of("minecraft:iron_ingot"), List.of(), 1)),
                        RecipeIndex.SOURCE_EMI,
                        "Special Alloy"
                )
        ));
        assertEquals(before + 1, merged.size());
        assertEquals(RecipeIndex.SOURCE_RECIPE_MANAGER, merged.byId("minecraft:piston").source());
        assertEquals(RecipeIndex.SOURCE_EMI, merged.byId("mod:special_alloy").source());
    }

    @Test
    void lookupItemResolvesBareIdsAndFallsBackToDisplayNames() {
        RecipeIndex index = new RecipeIndex(List.of(
                new RecipeIndex.RecipeEntry(
                        "ae2:materials/cardspeed",
                        "minecraft:crafting",
                        "ae2",
                        List.of(new RecipeIndex.RecipeOutput("ae2:speed_card", 1)),
                        List.of(),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "Acceleration Card"
                ),
                new RecipeIndex.RecipeEntry(
                        "ae2:transform/fluix_crystal",
                        "ae2:transform",
                        "ae2",
                        List.of(new RecipeIndex.RecipeOutput("ae2:fluix_crystal", 1)),
                        List.of(),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "Fluix Crystal"
                ),
                new RecipeIndex.RecipeEntry(
                        "enderio:slicing/zombie_electrode",
                        "enderio:slicing",
                        "enderio",
                        List.of(new RecipeIndex.RecipeOutput("enderio:zombie_electrode", 1)),
                        List.of(),
                        RecipeIndex.SOURCE_RECIPE_MANAGER,
                        "Zombie Electrode"
                )
        ));

        var namespaced = index.lookupItem("ae2:fluix_crystal", null, 10);
        assertEquals("output", namespaced.matchMode());
        assertEquals(1, namespaced.result().totalMatches());
        assertEquals("ae2:transform/fluix_crystal", namespaced.result().recipes().get(0).recipeId());

        var bareElectrode = index.lookupItem("zombie_electrode", null, 10);
        assertEquals("output", bareElectrode.matchMode());
        assertEquals(1, bareElectrode.result().totalMatches());
        assertEquals("enderio:slicing/zombie_electrode", bareElectrode.result().recipes().get(0).recipeId());

        var bareFluix = index.lookupItem("fluix_crystal", null, 10);
        assertEquals("output", bareFluix.matchMode());
        assertEquals("ae2:transform/fluix_crystal", bareFluix.result().recipes().get(0).recipeId());

        var displayName = index.lookupItem("acceleration card", null, 10);
        assertEquals("text", displayName.matchMode());
        assertEquals(1, displayName.result().totalMatches());
        assertEquals("ae2:materials/cardspeed", displayName.result().recipes().get(0).recipeId());

        var wrongId = index.lookupItem("ae2:acceleration_card", null, 10);
        assertEquals("text", wrongId.matchMode());
        assertEquals("ae2:materials/cardspeed", wrongId.result().recipes().get(0).recipeId());

        var missing = index.lookupItem("totally_unknown_item_xyz", null, 10);
        assertEquals("none", missing.matchMode());
        assertEquals(0, missing.result().totalMatches());
    }
}
