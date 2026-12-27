package dev.aurelia.storage;

import org.jetbrains.annotations.Nullable;

/**
 * Pure-JVM classifier identifying player-context instanced containers (such as Lootr chests,
 * barrels, shulkers, and vanilla Ender Chests) whose backing {@code BlockEntity} must not be
 * queried directly via {@code MenuProvider} or {@code IItemHandler} and must instead be opened
 * through authentic {@code BlockState#useWithoutItem} player interaction.
 */
final class PlayerContextContainerClassifier {

    private static final String LOOTR_PACKAGE_PREFIX = "noobanidus.mods.lootr.";

    private PlayerContextContainerClassifier() {
    }

    static boolean isPlayerContextBlockId(@Nullable String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        return blockId.startsWith("lootr:") || "minecraft:ender_chest".equals(blockId);
    }

    static boolean isLootrClassHierarchy(@Nullable Class<?> type) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            if (current.getName().startsWith(LOOTR_PACKAGE_PREFIX)) {
                return true;
            }
            for (Class<?> iface : current.getInterfaces()) {
                if (isLootrInterfaceHierarchy(iface)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLootrInterfaceHierarchy(Class<?> iface) {
        if (iface.getName().startsWith(LOOTR_PACKAGE_PREFIX)) {
            return true;
        }
        for (Class<?> parent : iface.getInterfaces()) {
            if (isLootrInterfaceHierarchy(parent)) {
                return true;
            }
        }
        return false;
    }
}
