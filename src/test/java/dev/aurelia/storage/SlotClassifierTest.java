package dev.aurelia.storage;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SlotClassifierTest {

    @Test
    void classifiesUpgradeAugmentFuelOutputArmorAndInputFromClassHierarchy() {
        assertEquals(SlotClassifier.SlotRole.UPGRADE,
                SlotClassifier.classify(List.of("BackpackUpgradeSlot", "SlotItemHandler", "Slot"), 27, "BackpackMenu", false));
        assertTrue(SlotClassifier.SlotRole.UPGRADE.isUpgradeOrAugment());

        assertEquals(SlotClassifier.SlotRole.AUGMENT,
                SlotClassifier.classify(List.of("AugmentSlot", "Slot"), 4, "TinkeringTableMenu", false));
        assertTrue(SlotClassifier.SlotRole.AUGMENT.isUpgradeOrAugment());

        assertEquals(SlotClassifier.SlotRole.FUEL,
                SlotClassifier.classify(List.of("FurnaceFuelSlot", "Slot"), 1, "FurnaceMenu", false));

        assertEquals(SlotClassifier.SlotRole.OUTPUT,
                SlotClassifier.classify(List.of("FurnaceResultSlot", "Slot"), 2, "FurnaceMenu", false));
        assertEquals(SlotClassifier.SlotRole.OUTPUT,
                SlotClassifier.classify(List.of("ResultSlot", "Slot"), 0, "CraftingMenu", false));
        assertEquals(SlotClassifier.SlotRole.OUTPUT,
                SlotClassifier.classify(List.of("CustomOutputSlot", "SlotItemHandler"), 5, "ThermalMenu", false));

        assertEquals(SlotClassifier.SlotRole.ARMOR,
                SlotClassifier.classify(List.of("ArmorSlot", "Slot"), 5, "InventoryMenu", true));

        assertEquals(SlotClassifier.SlotRole.INPUT,
                SlotClassifier.classify(List.of("CatalystSlot", "Slot"), 0, "ModMachineMenu", false));
        assertFalse(SlotClassifier.SlotRole.INPUT.isUpgradeOrAugment());
    }

    @Test
    void usesMenuFallbackForVanillaFurnaceInputAndKeepsPlayerInventoryGeneral() {
        assertEquals(SlotClassifier.SlotRole.INPUT,
                SlotClassifier.classify(List.of("Slot"), 0, "FurnaceMenu", false));
        assertEquals(SlotClassifier.SlotRole.FUEL,
                SlotClassifier.classify(List.of("Slot"), 1, "BlastFurnaceMenu", false));
        assertEquals(SlotClassifier.SlotRole.OUTPUT,
                SlotClassifier.classify(List.of("Slot"), 2, "SmokerMenu", false));

        // Player inventory slots wrapped inside a FurnaceMenu must remain GENERAL
        assertEquals(SlotClassifier.SlotRole.GENERAL,
                SlotClassifier.classify(List.of("Slot"), 3, "FurnaceMenu", true));
        assertEquals(SlotClassifier.SlotRole.GENERAL,
                SlotClassifier.classify(List.of("Slot"), 0, "FurnaceMenu", true));

        // Generic chests remain GENERAL
        assertEquals(SlotClassifier.SlotRole.GENERAL,
                SlotClassifier.classify(List.of("Slot"), 0, "ChestMenu", false));
    }

    @Test
    void classifyFromClassWalksSubclasses() {
        class ModdedUpgradeSlot {
        }
        assertEquals(SlotClassifier.SlotRole.UPGRADE,
                SlotClassifier.classifyFromClass(ModdedUpgradeSlot.class, 10, "SomeMenu", false));
    }
}
