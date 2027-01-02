package dev.aurelia.storage;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java classifier that infers semantic slot roles ({@code UPGRADE}, {@code AUGMENT},
 * {@code FUEL}, {@code EXTRA}, {@code ENERGY}, {@code OUTPUT}, {@code INPUT}, {@code ARMOR},
 * {@code GENERAL}) from optional mod slot semantics (e.g. AE2 {@code SlotSemantic}), wrapped
 * inner slot hierarchies (e.g. Mekanism {@code IInventorySlot}), outer slot class hierarchies,
 * and menu metadata so Muse can interact with ~95% of vanilla and modded containers without
 * mod-specific adapters.
 */
public final class SlotClassifier {

    private SlotClassifier() {
    }

    public enum SlotRole {
        UPGRADE,
        AUGMENT,
        FUEL,
        EXTRA,
        ENERGY,
        OUTPUT,
        INPUT,
        ARMOR,
        GENERAL;

        public boolean isUpgradeOrAugment() {
            return this == UPGRADE || this == AUGMENT;
        }
    }

    /**
     * Collects simple class names from {@code cls} up to (excluding) {@link Object}.
     */
    public static List<String> classHierarchyNames(@Nullable Class<?> cls) {
        if (cls == null) {
            return List.of();
        }
        List<String> hierarchy = new ArrayList<>();
        Class<?> current = cls;
        while (current != null && current != Object.class) {
            String simple = current.getSimpleName();
            if (simple != null && !simple.isBlank()) {
                hierarchy.add(simple);
            }
            current = current.getSuperclass();
        }
        return hierarchy;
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
        return classify(classHierarchyNames(slotClass), null, null, slotIndex, menuClassName, isPlayerInventory);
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
        return classify(classHierarchyNames, null, null, slotIndex, menuClassName, isPlayerInventory);
    }

    /**
     * Infers a slot role using mod-aware precedence:
     * <ol>
     *   <li>Player inventory slots always resolve to {@code ARMOR} (when an armor slot) or {@code GENERAL}.</li>
     *   <li>Optional {@code slotSemanticId} (e.g. AE2 {@code AEBaseMenu#getSlotSemantic(slot).id()}).</li>
     *   <li>Optional {@code innerSlotClassHierarchy} (e.g. Mekanism {@code InventoryContainerSlot#getInventorySlot()}).</li>
     *   <li>Outer {@code slotClassHierarchy} simple names.</li>
     *   <li>Vanilla/common {@code menuClassName} index fallback.</li>
     * </ol>
     */
    public static SlotRole classify(
            @Nullable List<String> slotClassHierarchy,
            @Nullable String slotSemanticId,
            @Nullable List<String> innerSlotClassHierarchy,
            int slotIndex,
            @Nullable String menuClassName,
            boolean isPlayerInventory
    ) {
        if (isPlayerInventory) {
            if (slotClassHierarchy != null) {
                for (String rawName : slotClassHierarchy) {
                    if (rawName != null && !rawName.isBlank()) {
                        String lower = rawName.toLowerCase(Locale.ROOT);
                        if (lower.contains("armor") || lower.contains("armour")) {
                            return SlotRole.ARMOR;
                        }
                    }
                }
            }
            return SlotRole.GENERAL;
        }

        // 1. Optional semantic ID (e.g. AE2 SlotSemantics.UPGRADE -> "UPGRADE")
        SlotRole semanticRole = classifySemanticId(slotSemanticId);
        if (semanticRole != null) {
            return semanticRole;
        }

        // 2. Optional inner wrapped slot class hierarchy (e.g. Mekanism IInventorySlot)
        SlotRole innerRole = classifyInnerSlotHierarchy(innerSlotClassHierarchy);
        if (innerRole != null) {
            return innerRole;
        }

        // 3. Outer subclass -> superclass simple names
        if (slotClassHierarchy != null) {
            for (String rawName : slotClassHierarchy) {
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
                if (lower.contains("input")
                        || lower.contains("ingredient")
                        || lower.contains("catalyst")
                        || lower.contains("lapis")) {
                    return SlotRole.INPUT;
                }
            }
        }

        // 4. Fallback for well-known vanilla/common menus whose input slots use plain Slot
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

    @Nullable
    private static SlotRole classifySemanticId(@Nullable String slotSemanticId) {
        if (slotSemanticId == null || slotSemanticId.isBlank()) {
            return null;
        }
        String lower = slotSemanticId.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("upgrade")) {
            return SlotRole.UPGRADE;
        }
        if (lower.contains("augment")) {
            return SlotRole.AUGMENT;
        }
        if (lower.contains("output") || lower.contains("result")) {
            return SlotRole.OUTPUT;
        }
        if (lower.contains("fuel")) {
            return SlotRole.FUEL;
        }
        if (lower.contains("extra") || lower.contains("infus") || lower.contains("chemical")) {
            return SlotRole.EXTRA;
        }
        if (lower.contains("energy") || lower.contains("battery")) {
            return SlotRole.ENERGY;
        }
        if (lower.contains("input") || lower.contains("plate") || lower.contains("ingredient") || lower.contains("catalyst")) {
            return SlotRole.INPUT;
        }
        return null;
    }

    @Nullable
    private static SlotRole classifyInnerSlotHierarchy(@Nullable List<String> innerSlotClassHierarchy) {
        if (innerSlotClassHierarchy == null || innerSlotClassHierarchy.isEmpty()) {
            return null;
        }
        for (String rawName : innerSlotClassHierarchy) {
            if (rawName == null || rawName.isBlank()) {
                continue;
            }
            String lower = rawName.toLowerCase(Locale.ROOT);
            if ("basicinventoryslot".equals(lower) || "inventoryslot".equals(lower) || "slot".equals(lower)) {
                continue;
            }
            if (lower.contains("upgrade")) {
                return SlotRole.UPGRADE;
            }
            if (lower.contains("augment")) {
                return SlotRole.AUGMENT;
            }
            if (lower.contains("output") || lower.contains("result")) {
                return SlotRole.OUTPUT;
            }
            if (lower.contains("energy") || lower.contains("battery")) {
                return SlotRole.ENERGY;
            }
            if (lower.contains("infusion") || lower.contains("chemicalconversion") || lower.contains("extra")) {
                return SlotRole.EXTRA;
            }
            if (lower.contains("fuel")) {
                return SlotRole.FUEL;
            }
            if (lower.contains("input") || lower.contains("ingredient") || lower.contains("catalyst")) {
                return SlotRole.INPUT;
            }
        }
        return null;
    }

    /**
     * Convenience overload assuming a non-player container slot.
     */
    public static SlotRole classify(List<String> classHierarchyNames, int slotIndex, String menuClassName) {
        return classify(classHierarchyNames, null, null, slotIndex, menuClassName, false);
    }
}
