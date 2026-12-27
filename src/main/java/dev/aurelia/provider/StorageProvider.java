package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Category provider interface for extended storage tiers:
 * <ul>
 *   <li>{@link Tier#BACKPACK} — integrated backpacks (e.g., Sophisticated Backpacks, Traveler's Backpack)</li>
 *   <li>{@link Tier#NETWORK} — modded storage networks (e.g., Tom's Simple Storage, Integrated Dynamics, AE2, RS)</li>
 * </ul>
 * Registered into {@code UnifiedStorageService} by Wave 1 ({@code m07}) and Wave 2 (Phase 5) adapters.
 */
public interface StorageProvider {

    /**
     * Unique stable provider identifier (e.g., {@code sophisticated_backpacks}, {@code ae2}).
     */
    String id();

    /**
     * Storage search tier determining priority order in {@code GET /storage/search}.
     */
    Tier tier();

    /**
     * Higher priority providers are queried first within the same {@link Tier}.
     */
    int priority();

    /**
     * Searches this storage provider for stacks matching {@code query}.
     */
    List<StorageMatch> search(SyntheticPlayer player, StorageQuery query);

    /**
     * Extracts up to {@code count} items matching {@code itemId} from this provider.
     */
    ExtractResult extract(SyntheticPlayer player, String itemId, int count);

    /**
     * Attempts to insert {@code stack} into this provider, returning the remainder that did not fit.
     */
    InsertResult insert(SyntheticPlayer player, ItemStack stack);

    /**
     * Optionally exposes a live {@link Container} view for the player's primary backpack so
     * {@code CompanionInventoryMenu} can render it safely with vanilla {@code MenuType.GENERIC_9x6}.
     */
    @Nullable
    default Container primaryBackpackView(SyntheticPlayer player) {
        return null;
    }

    /**
     * Optional live {@link Container} view for the primary backpack's upgrade slots.
     */
    @Nullable
    default Container primaryBackpackUpgradeView(SyntheticPlayer player) {
        return null;
    }

    /**
     * Optionally summarizes carried backpacks for {@code GET /world/state}.
     */
    @Nullable
    default BackpackStats summarizeBackpacks(SyntheticPlayer player) {
        return null;
    }

    record BackpackStats(int count, int usedSlots, int totalSlots, List<String> sources) {
        public BackpackStats {
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }

    enum Tier {
        BACKPACK("backpack"),
        NETWORK("network");

        private final String wireName;

        Tier(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    record StorageQuery(
            String query,
            @Nullable String dimension,
            @Nullable Double maxDistance,
            int limit
    ) {
    }

    record StorageMatch(
            String tier,
            String sourceId,
            String itemId,
            int count,
            String displayName,
            List<String> tags,
            @Nullable String dimension,
            @Nullable Integer x,
            @Nullable Integer y,
            @Nullable Integer z,
            @Nullable Double distance,
            @Nullable Integer slot
    ) {
        public StorageMatch {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    record ExtractResult(
            int extractedCount,
            List<ItemStack> stacks,
            String message
    ) {
        public static ExtractResult empty(String message) {
            return new ExtractResult(0, List.of(), message == null ? "" : message);
        }
    }

    record InsertResult(
            int insertedCount,
            ItemStack remainder,
            String message
    ) {
    }
}
