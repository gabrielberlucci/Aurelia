package dev.aurelia.adapter.tech;

import dev.aurelia.provider.SkillTreeProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TechAdapterSupportTest {

    @Test
    void normalizesMekanismEnumsAndAliases() {
        assertEquals(Optional.of("chemical"), TechAdapterSupport.normalizeTransmission("gas"));
        assertEquals(Optional.of("chemical"), TechAdapterSupport.normalizeTransmission("CHEMICAL"));
        assertEquals(Optional.of("energy"), TechAdapterSupport.normalizeTransmission("FE"));
        assertTrue(TechAdapterSupport.normalizeTransmission("unknown").isEmpty());

        assertEquals(Optional.of("front"), TechAdapterSupport.normalizeRelativeSide(" Front "));
        assertTrue(TechAdapterSupport.normalizeRelativeSide("north").isEmpty());

        assertEquals(Optional.of("input_output"), TechAdapterSupport.normalizeSideMode("io"));
        assertEquals(Optional.of("none"), TechAdapterSupport.normalizeSideMode("disabled"));
        assertTrue(TechAdapterSupport.normalizeSideMode("eject_all").isEmpty());

        assertEquals(Optional.of("disabled"), TechAdapterSupport.normalizeRedstoneMode("ignore"));
        assertEquals(Optional.of("pulse"), TechAdapterSupport.normalizeRedstoneMode("PULSE"));
        assertTrue(TechAdapterSupport.normalizeRedstoneMode("maybe").isEmpty());
    }

    @Test
    void validatesDraconic2DGridBoundsTierAndOverlap() {
        List<TechAdapterSupport.PlacedModule> existing = List.of(
                new TechAdapterSupport.PlacedModule("speed", 1, 1, 2, 2, 1)
        );

        assertTrue(TechAdapterSupport.validateGridPlacement(6, 6, 2, existing, 3, 1, 2, 2, 2).valid());

        TechAdapterSupport.GridValidationResult outOfBounds =
                TechAdapterSupport.validateGridPlacement(6, 6, 2, existing, 5, 1, 2, 1, 1);
        assertFalse(outOfBounds.valid());
        assertEquals("out_of_bounds", outOfBounds.code());

        TechAdapterSupport.GridValidationResult overlap =
                TechAdapterSupport.validateGridPlacement(6, 6, 2, existing, 2, 2, 2, 2, 1);
        assertFalse(overlap.valid());
        assertEquals("module_overlap", overlap.code());

        TechAdapterSupport.GridValidationResult tierTooHigh =
                TechAdapterSupport.validateGridPlacement(6, 6, 1, existing, 4, 4, 1, 1, 3);
        assertFalse(tierTooHigh.valid());
        assertEquals("tier_too_high", tierTooHigh.code());
    }

    @Test
    void ranksAffordableUpgradeableRelicAbilitiesDeterministically() {
        SkillTreeProvider.SkillNode highLvl = new SkillTreeProvider.SkillNode(
                "relics", "t", "high", "High", 3, 5, 1, true, false, 0.0, Map.of()
        );
        SkillTreeProvider.SkillNode lowCheap = new SkillTreeProvider.SkillNode(
                "relics", "t", "low_cheap", "Low Cheap", 1, 5, 1, true, false, 0.0, Map.of()
        );
        SkillTreeProvider.SkillNode lowCostly = new SkillTreeProvider.SkillNode(
                "relics", "t", "low_costly", "Low Costly", 1, 5, 2, true, false, 0.0, Map.of()
        );
        SkillTreeProvider.SkillNode unaffordable = new SkillTreeProvider.SkillNode(
                "relics", "t", "expensive", "Expensive", 0, 5, 10, true, false, 0.0, Map.of()
        );
        SkillTreeProvider.SkillNode maxed = new SkillTreeProvider.SkillNode(
                "relics", "t", "maxed", "Maxed", 5, 5, 1, true, false, 0.0, Map.of()
        );

        List<SkillTreeProvider.SkillNode> ranked = TechAdapterSupport.rankUpgradeableAbilities(
                List.of(highLvl, unaffordable, lowCostly, maxed, lowCheap), 3
        );
        assertEquals(List.of("low_cheap", "low_costly", "high"),
                ranked.stream().map(SkillTreeProvider.SkillNode::nodeId).toList());
    }

    @Test
    void normalizesMekanismUpgradesDumpModesAndClampsTransferCounts() {
        assertEquals(Optional.of("speed"), TechAdapterSupport.normalizeMekanismUpgrade("speed"));
        assertEquals(Optional.of("speed"), TechAdapterSupport.normalizeMekanismUpgrade("mekanism:upgrade_speed"));
        assertEquals(Optional.of("energy"), TechAdapterSupport.normalizeMekanismUpgrade("upgrade_energy"));
        assertEquals(Optional.of("muffling"), TechAdapterSupport.normalizeMekanismUpgrade("muffler"));
        assertEquals(Optional.of("filter"), TechAdapterSupport.normalizeMekanismUpgrade("FILTER"));
        assertEquals(Optional.of("gas"), TechAdapterSupport.normalizeMekanismUpgrade("chemical"));
        assertEquals(Optional.of("gas"), TechAdapterSupport.normalizeMekanismUpgrade("gas"));
        assertEquals(Optional.of("anchor"), TechAdapterSupport.normalizeMekanismUpgrade("anchor"));
        assertEquals(Optional.of("stone_generator"), TechAdapterSupport.normalizeMekanismUpgrade("stone-generator"));
        assertTrue(TechAdapterSupport.normalizeMekanismUpgrade("quantum").isEmpty());

        assertEquals(Optional.of("dump"), TechAdapterSupport.normalizeDumpMode("empty"));
        assertEquals(Optional.of("dump"), TechAdapterSupport.normalizeDumpMode("clear"));
        assertEquals(Optional.of("all"), TechAdapterSupport.normalizeDumpMode("dump_all"));
        assertEquals(Optional.of("dumping_excess"), TechAdapterSupport.normalizeDumpMode("excess"));
        assertEquals(Optional.of("idle"), TechAdapterSupport.normalizeDumpMode("idle"));
        assertTrue(TechAdapterSupport.normalizeDumpMode("bogus").isEmpty());

        assertEquals(3, TechAdapterSupport.computeInstallCount(5, 5, 8, 10));
        assertEquals(2, TechAdapterSupport.computeInstallCount(5, 1, 8, 2));
        assertEquals(0, TechAdapterSupport.computeInstallCount(5, 8, 8, 10));
        assertEquals(3, TechAdapterSupport.computeRemoveCount(5, 3));
        assertEquals(0, TechAdapterSupport.computeRemoveCount(2, 0));
    }
}
