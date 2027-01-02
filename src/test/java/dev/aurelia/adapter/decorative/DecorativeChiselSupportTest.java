package dev.aurelia.adapter.decorative;

import dev.aurelia.adapter.AdapterRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DecorativeChiselSupportTest {

    @Test
    void normalizesAllSevenChippedBenchesAndAliases() {
        assertEquals(7, DecorativeChiselSupport.allChippedBenches().size());
        assertEquals("mason_table", DecorativeChiselSupport.normalizeBenchId("mason"));
        assertEquals("mason_table", DecorativeChiselSupport.normalizeBenchId("chipped:mason_table"));
        assertEquals("botanist_workbench", DecorativeChiselSupport.normalizeBenchId("botanist"));
        assertEquals("carpenters_table", DecorativeChiselSupport.normalizeBenchId("carpenter"));
        assertEquals("carpenters_table", DecorativeChiselSupport.normalizeBenchId("Carpenters Table"));
        assertEquals("loom_table", DecorativeChiselSupport.normalizeBenchId("loom"));
        assertEquals("glassblower", DecorativeChiselSupport.normalizeBenchId("glass"));
        assertEquals("alchemy_bench", DecorativeChiselSupport.normalizeBenchId("alchemy"));
        assertEquals("tinkering_table", DecorativeChiselSupport.normalizeBenchId("tinker"));
        assertNull(DecorativeChiselSupport.normalizeBenchId("minecraft:stonecutter"));
        assertNull(DecorativeChiselSupport.normalizeBenchId("  "));

        DecorativeChiselSupport.BenchDefinition bench = DecorativeChiselSupport.benchByBlockId("chipped:mason_table");
        assertNotNull(bench);
        assertEquals("chipped:mason_table", bench.recipeTypeId());
        assertNull(DecorativeChiselSupport.benchByBlockId("minecraft:mason_table"));
    }

    @Test
    void filtersByQueryAndConnectingModeWithDeterministicPagination() {
        List<DecorativeChiselSupport.VariantEntry> entries = List.of(
                new DecorativeChiselSupport.VariantEntry("rechiseled:oak_planks_bricks_connecting", "Oak Planks Bricks (Connected)", true, "block", null, null, 1.0f),
                new DecorativeChiselSupport.VariantEntry("rechiseled:oak_planks_bricks", "Oak Planks Bricks", false, "block", null, null, 1.0f),
                new DecorativeChiselSupport.VariantEntry("rechiseled:oak_planks_beams", "Oak Planks Beams", false, "block", null, null, 1.0f),
                new DecorativeChiselSupport.VariantEntry("rechiseled:oak_planks_diagonal_connecting", "Oak Planks Diagonal (Connected)", true, "block", null, null, 1.0f)
        );

        DecorativeChiselSupport.VariantPage connectingOnly =
                DecorativeChiselSupport.filterAndPaginate(entries, "oak", "true", 10);
        assertEquals(4, connectingOnly.totalUnfiltered());
        assertEquals(2, connectingOnly.totalMatches());
        assertFalse(connectingOnly.truncated());
        assertEquals("rechiseled:oak_planks_bricks_connecting", connectingOnly.variants().get(0).itemId());
        assertEquals("rechiseled:oak_planks_diagonal_connecting", connectingOnly.variants().get(1).itemId());

        DecorativeChiselSupport.VariantPage regularPage =
                DecorativeChiselSupport.filterAndPaginate(entries, "bricks", "regular", 1);
        assertEquals(1, regularPage.totalMatches());
        assertFalse(regularPage.truncated());
        assertEquals("rechiseled:oak_planks_bricks", regularPage.variants().get(0).itemId());

        DecorativeChiselSupport.VariantPage truncated =
                DecorativeChiselSupport.filterAndPaginate(entries, null, "any", 2);
        assertEquals(4, truncated.totalMatches());
        assertTrue(truncated.truncated());
        assertEquals(2, truncated.variants().size());
    }

    @Test
    void splitsStacksLosslesslyAndPlansDurabilitySafely() {
        assertEquals(List.of(64, 64, 7), DecorativeChiselSupport.splitIntoStacks(135, 64));
        assertEquals(List.of(16, 4), DecorativeChiselSupport.splitIntoStacks(20, 16));
        assertEquals(List.of(), DecorativeChiselSupport.splitIntoStacks(0, 64));

        // Unbreakable chisel allows unlimited operations with 0 durability consumed
        DecorativeChiselSupport.DurabilityPlan unbreakable =
                DecorativeChiselSupport.planDurability(0, 0, false, 128, false);
        assertTrue(unbreakable.ok());
        assertTrue(unbreakable.unbreakable());
        assertEquals(0, unbreakable.durabilityToConsume());

        // Damageable chisel keeps 1 durability buffer unless allowBreak is true
        DecorativeChiselSupport.DurabilityPlan blocked =
                DecorativeChiselSupport.planDurability(95, 100, true, 5, false);
        assertFalse(blocked.ok());
        assertEquals("chisel_durability_low", blocked.reason());
        assertEquals(5, blocked.remainingDurability());
        assertEquals(4, blocked.maxConvertible());

        DecorativeChiselSupport.DurabilityPlan allowedWithBreak =
                DecorativeChiselSupport.planDurability(95, 100, true, 5, true);
        assertTrue(allowedWithBreak.ok());
        assertEquals(5, allowedWithBreak.durabilityToConsume());
    }

    @Test
    void computesWorthRatioConversionsWithoutDupesOrLoss() {
        // 1:1 block conversion
        DecorativeChiselSupport.WorthConversion oneToOne =
                DecorativeChiselSupport.computeWorthConversion(12, 1.0f, 1.0f);
        assertTrue(oneToOne.ok());
        assertEquals(12, oneToOne.consumedSource());
        assertEquals(12, oneToOne.outputCount());

        // Block (1.0) -> Slab (0.5): 3 blocks = 6 slabs
        DecorativeChiselSupport.WorthConversion blockToSlab =
                DecorativeChiselSupport.computeWorthConversion(3, 1.0f, 0.5f);
        assertTrue(blockToSlab.ok());
        assertEquals(3, blockToSlab.consumedSource());
        assertEquals(6, blockToSlab.outputCount());

        // Slab (0.5) -> Block (1.0): 5 slabs consumes 4 slabs -> 2 blocks (no 1-slab loss)
        DecorativeChiselSupport.WorthConversion slabToBlock =
                DecorativeChiselSupport.computeWorthConversion(5, 0.5f, 1.0f);
        assertTrue(slabToBlock.ok());
        assertEquals(4, slabToBlock.consumedSource());
        assertEquals(2, slabToBlock.outputCount());

        // 1 slab cannot make 1 full block
        DecorativeChiselSupport.WorthConversion tooFew =
                DecorativeChiselSupport.computeWorthConversion(1, 0.5f, 1.0f);
        assertFalse(tooFew.ok());
        assertEquals("insufficient_worth", tooFew.reason());
    }

    @Test
    void buildsStructuredFailureResultWithData() {
        AdapterRegistry.CallResult res = DecorativeChiselSupport.failureWithData(
                "out_of_reach",
                "Bench is too far away",
                "chipped",
                "convert",
                Map.of("nearest_bench", Map.of("x", 10, "y", 64, "z", -5))
        );
        assertFalse(res.ok());
        assertEquals("out_of_reach", res.code());
        assertTrue(res.data().containsKey("nearest_bench"));
    }
}
