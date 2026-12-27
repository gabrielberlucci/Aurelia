package dev.aurelia.action;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java matcher identifying portable 3x3 crafting table items (such as
 * Crafting Table on a Stick) so {@link CraftAction} can craft 3x3 recipes
 * directly from inventory or Curios without locating a placed Crafting Table.
 */
public final class PortableCraftingMatcher {

    private static final Set<String> PORTABLE_CRAFTING_IDS = Set.of(
            "crafting_on_a_stick:crafting_table",
            "craftingpad:craftingpad",
            "portablecraftingtable:portable_crafting_table",
            "portable_crafting_table:portable_crafting_table",
            "craftingtable:portable_crafting_table",
            "cyclic:crafting_stick",
            "cyclic:crafting_bag"
    );

    private PortableCraftingMatcher() {
    }

    /**
     * Returns {@code true} if {@code itemId} is a known portable 3x3 crafting station item.
     */
    public static boolean isPortableCraftingTable(@Nullable String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        String normalized = itemId.trim().toLowerCase(Locale.ROOT);
        return PORTABLE_CRAFTING_IDS.contains(normalized);
    }

    /**
     * Returns the immutable set of recognized portable 3x3 crafting item registry IDs.
     */
    public static Set<String> knownIds() {
        return PORTABLE_CRAFTING_IDS;
    }
}
