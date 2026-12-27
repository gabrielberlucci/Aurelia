package dev.aurelia.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContainerInspectorPlayerContextTest {

    @Test
    void detectsLootrAndEnderChestBlockIdsAsPlayerContextContainers() {
        assertTrue(PlayerContextContainerClassifier.isPlayerContextBlockId("lootr:lootr_chest"));
        assertTrue(PlayerContextContainerClassifier.isPlayerContextBlockId("lootr:lootr_trapped_chest"));
        assertTrue(PlayerContextContainerClassifier.isPlayerContextBlockId("lootr:lootr_barrel"));
        assertTrue(PlayerContextContainerClassifier.isPlayerContextBlockId("lootr:lootr_shulker"));
        assertTrue(PlayerContextContainerClassifier.isPlayerContextBlockId("lootr:lootr_inventory"));
        assertTrue(PlayerContextContainerClassifier.isPlayerContextBlockId("minecraft:ender_chest"));
    }

    @Test
    void doesNotFlagRegularContainersAsPlayerContext() {
        assertFalse(PlayerContextContainerClassifier.isPlayerContextBlockId("minecraft:chest"));
        assertFalse(PlayerContextContainerClassifier.isPlayerContextBlockId("minecraft:barrel"));
        assertFalse(PlayerContextContainerClassifier.isPlayerContextBlockId("sophisticatedstorage:chest"));
        assertFalse(PlayerContextContainerClassifier.isPlayerContextBlockId(""));
        assertFalse(PlayerContextContainerClassifier.isPlayerContextBlockId(null));
    }

    @Test
    void nonLootrClassHierarchyReturnsFalse() {
        assertFalse(PlayerContextContainerClassifier.isLootrClassHierarchy(String.class));
        assertFalse(PlayerContextContainerClassifier.isLootrClassHierarchy(null));
    }
}
