package dev.aurelia.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PortableCraftingMatcherTest {

    @Test
    void recognizesKnownPortableCraftingItems() {
        assertTrue(PortableCraftingMatcher.isPortableCraftingTable("crafting_on_a_stick:crafting_table"));
        assertTrue(PortableCraftingMatcher.isPortableCraftingTable("  CRAFTING_ON_A_STICK:CRAFTING_TABLE  "));
        assertTrue(PortableCraftingMatcher.isPortableCraftingTable("craftingpad:craftingpad"));
        assertTrue(PortableCraftingMatcher.isPortableCraftingTable("portablecraftingtable:portable_crafting_table"));
        assertTrue(PortableCraftingMatcher.isPortableCraftingTable("cyclic:crafting_stick"));
    }

    @Test
    void rejectsVanillaTableAndUnrelatedItems() {
        assertFalse(PortableCraftingMatcher.isPortableCraftingTable(null));
        assertFalse(PortableCraftingMatcher.isPortableCraftingTable(""));
        assertFalse(PortableCraftingMatcher.isPortableCraftingTable("minecraft:crafting_table"));
        assertFalse(PortableCraftingMatcher.isPortableCraftingTable("minecraft:stick"));
        assertFalse(PortableCraftingMatcher.isPortableCraftingTable("crafting_on_a_stick:anvil"));
    }
}
