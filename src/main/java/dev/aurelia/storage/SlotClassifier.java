package dev.aurelia.storage;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java classifier that infers semantic slot roles ({@code UPGRADE}, {@code AUGMENT},
 * {@code FUEL}, {@code OUTPUT}, {@code INPUT}, {@code ARMOR}, {@code GENERAL}) from slot class
 * hierarchies and menu metadata so Muse can interact with ~95% of vanilla and modded containers
 * without mod-specific adapters.
 */
public final class SlotClassifier {

    private SlotClassifier() {
    }

    public enum SlotRole {
        UPGRADE,
        AUGMENT,
        FUEL,
        OUTPUT,
        INPUT,
        ARMOR,
        GENERAL;

        public boolean isUpgradeOrAugment() {
            return this == UPGRADE || this == AUGMENT;
        }
    }

    /**
     * Walks {@code slotClass} and its superclasses (stopping before {@link Object}) to infer a {@link SlotRole}.
     */
    public static SlotRole classifyFromClass(
            Class<?> slotClass,
            int slotIndex,
            String menuClassName,
            boolean isPlayerInventory
    ) {
        List<String> hierarchy = new ArrayList<>();
        Class<?> current = slotClass;
        while (current != null && current != Object.class) {
            String simple = current.getSimpleName();
            if (simple != null && !simple.isBlank()) {
                hierarchy.add(simple);
            }
            current = current.getSuperclass();
        }
        return classify(hierarchy, slotIndex, menuClassName, isPlayerInventory);
    }

    /**
     * Infers a slot role from a list of class simple names (ordered subclass to superclass).
     */
    public static SlotRole classify(
            List<String> classHierarchyNames,
            int slotIndex,
            String menuClassName,
            boolean isPlayerInventory
    ) {
        // 1. Inspect subclass -> superclass simple names first
        if (classHierarchyNames != null) {
            for (String rawName : classHierarchyNames) {
                if (rawName == null || rawName.isBlank()) {
                    continue;
                }
                String lower = rawName.toLowerCase(Locale.ROOT);
                // Ignore generic base names
                if ("slot".equals(lower) || "slotitemhandler".equals(lower)) {
                    continue;
                }
                if (lower.contains("upgrade")) {
                    return SlotRole.UPGRADE;
                }
                if (lower.contains("augment")) {
                    return SlotRole.AUGMENT;
                }
                if (lower.contains("fuel")) {
                    return SlotRole.FUEL;
                }
                if (lower.contains("result") || lower.contains("output") || lower.contains("product")) {
                    return SlotRole.OUTPUT;
                }
                if (lower.contains("armor") || lower.contains("armour")) {
                    return SlotRole.ARMOR;
                }
                if (!isPlayerInventory && (lower.contains("input")
                        || lower.contains("ingredient")
                        || lower.contains("catalyst")
                        || lower.contains("lapis"))) {
                    return SlotRole.INPUT;
                }
            }
        }

        // Player inventory slots are always GENERAL unless explicitly ArmorSlot above
        if (isPlayerInventory) {
            return SlotRole.GENERAL;
        }

        // 2. Fallback for well-known vanilla/common menus whose input slots use plain Slot
        if (menuClassName != null && !menuClassName.isBlank()) {
            String menu = menuClassName.toLowerCase(Locale.ROOT);
            if (menu.contains("furnace") || menu.contains("smoker")) {
                if (slotIndex == 0) {
                    return SlotRole.INPUT;
                }
                if (slotIndex == 1) {
                    return SlotRole.FUEL;
                }
                if (slotIndex == 2) {
                    return SlotRole.OUTPUT;
                }
            } else if (menu.contains("brewingstand")) {
                if (slotIndex == 3) {
                    return SlotRole.INPUT;
                }
                if (slotIndex == 4) {
                    return SlotRole.FUEL;
                }
            } else if (menu.contains("craftingmenu") || menu.contains("workbench")) {
                if (slotIndex == 0) {
                    return SlotRole.OUTPUT;
                }
                if (slotIndex >= 1 && slotIndex <= 9) {
                    return SlotRole.INPUT;
                }
            } else if (menu.contains("anvil") || menu.contains("smithing") || menu.contains("grindstone") || menu.contains("cartography")) {
                if (slotIndex == 0 || slotIndex == 1) {
                    return SlotRole.INPUT;
                }
                if (slotIndex == 2) {
                    return SlotRole.OUTPUT;
                }
            } else if (menu.contains("enchantment")) {
                if (slotIndex == 0 || slotIndex == 1) {
                    return SlotRole.INPUT;
                }
            } else if (menu.contains("stonecutter")) {
                if (slotIndex == 0) {
                    return SlotRole.INPUT;
                }
                if (slotIndex == 1) {
                    return SlotRole.OUTPUT;
                }
            }
        }

        return SlotRole.GENERAL;
    }

    /**
     * Convenience overload assuming a non-player container slot.
     */
    public static SlotRole classify(List<String> classHierarchyNames, int slotIndex, String menuClassName) {
        return classify(classHierarchyNames, slotIndex, menuClassName, false);
    }
}
