package dev.aurelia.storage;

import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.StorageProvider;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Four-tier unified storage search and ingredient sourcing service.
 *
 * <p>Canonical locked priority order:
 * <ol>
 *   <li>{@code inventory} — companion's 36 main inventory slots</li>
 *   <li>{@code backpack} — registered {@link StorageProvider}s with tier {@code BACKPACK}</li>
 *   <li>{@code network} — registered {@link StorageProvider}s with tier {@code NETWORK}</li>
 *   <li>{@code base_chest_map} — indexed containers in {@link WorldMemoryStore}</li>
 * </ol>
 *
 * <p>Core search, filtering, and priority ordering are pure-Java testable offline using
 * {@link java.util.logging.Logger} (no SLF4J dependency).
 */
public final class UnifiedStorageService {

    public static final String TIER_INVENTORY = "inventory";
    public static final String TIER_BACKPACK = "backpack";
    public static final String TIER_NETWORK = "network";
    public static final String TIER_BASE_CHEST_MAP = "base_chest_map";

    public static final List<String> CANONICAL_TIERS = List.of(
            TIER_INVENTORY,
            TIER_BACKPACK,
            TIER_NETWORK,
            TIER_BASE_CHEST_MAP
    );

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;
    public static final double DEFAULT_PULL_MAX_DISTANCE = 32.0;

    private static final Logger LOGGER = Logger.getLogger("aurelia-storage");

    private final WorldMemoryStore memoryStore;
    private final CopyOnWriteArrayList<StorageProvider> providers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OfflineProvider> offlineProviders = new CopyOnWriteArrayList<>();

    public UnifiedStorageService(WorldMemoryStore memoryStore) {
        this.memoryStore = Objects.requireNonNull(memoryStore, "memoryStore");
    }

    public WorldMemoryStore memoryStore() {
        return memoryStore;
    }

    /**
     * Registers or replaces a {@link StorageProvider}, keeping providers sorted by descending
     * priority then ascending ID.
     */
    public synchronized void registerProvider(StorageProvider provider) {
        Objects.requireNonNull(provider, "provider");
        providers.removeIf(existing -> existing.id().equals(provider.id()));
        List<StorageProvider> sorted = new ArrayList<>(providers);
        sorted.add(provider);
        sorted.sort(Comparator.comparingInt(StorageProvider::priority).reversed()
                .thenComparing(StorageProvider::id));
        providers.clear();
        providers.addAll(sorted);
    }

    public List<StorageProvider> providers() {
        return List.copyOf(providers);
    }

    public List<String> providerIds() {
        List<String> ids = new ArrayList<>(providers.size());
        for (StorageProvider provider : providers) {
            ids.add(provider.id());
        }
        return List.copyOf(ids);
    }

    /**
     * Returns whether at least one {@link StorageProvider.Tier#BACKPACK} provider is registered.
     */
    public boolean hasBackpackProvider() {
        for (StorageProvider provider : providers) {
            if (provider.tier() == StorageProvider.Tier.BACKPACK) {
                return true;
            }
        }
        return false;
    }

    /**
     * Inserts {@code stack} into registered {@link StorageProvider.Tier#BACKPACK} providers in
     * priority order, isolating provider exceptions. Used for overflow dropped-item pickup and
     * grave recovery overflow.
     */
    public StorageProvider.InsertResult insertIntoBackpacks(SyntheticPlayer companion, ItemStack stack) {
        if (companion == null || stack == null || stack.isEmpty()) {
            return new StorageProvider.InsertResult(0, stack == null ? ItemStack.EMPTY : stack, "Nothing to insert.");
        }
        ItemStack remaining = stack.copy();
        int initialCount = remaining.getCount();
        for (StorageProvider provider : providers) {
            if (provider.tier() != StorageProvider.Tier.BACKPACK || remaining.isEmpty()) {
                continue;
            }
            try {
                StorageProvider.InsertResult res = provider.insert(companion, remaining);
                if (res != null && res.remainder() != null) {
                    remaining = res.remainder();
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING,
                        "Backpack StorageProvider '" + provider.id() + "' threw during insert; isolating failure", t);
            }
        }
        int inserted = initialCount - remaining.getCount();
        return new StorageProvider.InsertResult(inserted, remaining,
                inserted > 0 ? "Stored " + inserted + " overflow items in backpack." : "No backpack space available.");
    }

    /**
     * Returns a live {@link Container} view for the companion's primary accessible backpack,
     * or {@code null} when no backpack provider is active or no backpack is carried.
     */
    @Nullable
    public Container openPrimaryBackpackContainer(SyntheticPlayer companion) {
        if (companion == null) {
            return null;
        }
        for (StorageProvider provider : providers) {
            if (provider.tier() != StorageProvider.Tier.BACKPACK) {
                continue;
            }
            try {
                Container view = provider.primaryBackpackView(companion);
                if (view != null) {
                    return view;
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING,
                        "Backpack StorageProvider '" + provider.id() + "' threw during primaryBackpackView; isolating failure", t);
            }
        }
        return null;
    }

    /**
     * Returns a live {@link Container} view of the companion's primary backpack upgrade slots, if any.
     */
    @Nullable
    public Container openPrimaryBackpackUpgradeContainer(SyntheticPlayer companion) {
        if (companion == null) {
            return null;
        }
        for (StorageProvider provider : providers) {
            if (provider.tier() != StorageProvider.Tier.BACKPACK) {
                continue;
            }
            try {
                Container view = provider.primaryBackpackUpgradeView(companion);
                if (view != null && view.getContainerSize() > 0) {
                    return view;
                }
            } catch (Throwable t) {
                LOGGER.log(java.util.logging.Level.WARNING,
                        "Backpack StorageProvider '" + provider.id() + "' threw during primaryBackpackUpgradeView; isolating failure", t);
            }
        }
        return null;
    }

    /**
     * Aggregates backpack statistics across all active {@link StorageProvider.Tier#BACKPACK}
     * providers for {@code GET /world/state}, returning {@code null} when no backpack adapter is active.
     */
    @Nullable
    public StorageProvider.BackpackStats summarizeBackpacks(SyntheticPlayer companion) {
        if (companion == null || !hasBackpackProvider()) {
            return null;
        }
        int count = 0;
        int usedSlots = 0;
        int totalSlots = 0;
        List<String> sources = new ArrayList<>();
        for (StorageProvider provider : providers) {
            if (provider.tier() != StorageProvider.Tier.BACKPACK) {
                continue;
            }
            try {
                StorageProvider.BackpackStats stats = provider.summarizeBackpacks(companion);
                if (stats != null) {
                    count += stats.count();
                    usedSlots += stats.usedSlots();
                    totalSlots += stats.totalSlots();
                    sources.addAll(stats.sources());
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING,
                        "Backpack StorageProvider '" + provider.id() + "' threw during summarizeBackpacks; isolating failure", t);
            }
        }
        return new StorageProvider.BackpackStats(count, usedSlots, totalSlots, sources);
    }

    /**
     * Executes a unified live search across {@code inventory -> backpack -> network -> base_chest_map}.
     */
    public SearchResponse search(
            @Nullable SyntheticPlayer companion,
            SearchRequest request
    ) {
        List<SearchMatchEntry> inventoryEntries = companion != null
                ? collectInventoryEntries(companion)
                : List.of();
        String originDimension = companion != null
                ? companion.serverLevel().dimension().location().toString()
                : request.dimension();
        Double ox = companion != null ? companion.getX() : null;
        Double oy = companion != null ? companion.getY() : null;
        Double oz = companion != null ? companion.getZ() : null;

        List<String> tiersToSearch = resolveTiers(request.tiers());
        List<SearchMatchEntry> allMatches = new ArrayList<>();
        Map<String, Integer> totalsByTier = new LinkedHashMap<>();
        for (String tier : tiersToSearch) {
            totalsByTier.put(tier, 0);
        }

        StorageProvider.StorageQuery providerQuery = new StorageProvider.StorageQuery(
                request.query(),
                request.dimension(),
                request.maxDistance(),
                request.limit()
        );

        for (String tier : tiersToSearch) {
            List<SearchMatchEntry> tierMatches = switch (tier) {
                case TIER_INVENTORY -> filterAndRank(inventoryEntries, request, originDimension, ox, oy, oz);
                case TIER_BACKPACK -> queryLiveProviders(companion, StorageProvider.Tier.BACKPACK, providerQuery, request, originDimension, ox, oy, oz);
                case TIER_NETWORK -> queryLiveProviders(companion, StorageProvider.Tier.NETWORK, providerQuery, request, originDimension, ox, oy, oz);
                case TIER_BASE_CHEST_MAP -> queryBaseChestMap(request, originDimension, ox, oy, oz);
                default -> List.of();
            };
            int tierTotal = 0;
            for (SearchMatchEntry m : tierMatches) {
                tierTotal += m.count();
            }
            totalsByTier.put(tier, tierTotal);
            allMatches.addAll(tierMatches);
        }

        return finalizeSearch(request, tiersToSearch, totalsByTier, allMatches);
    }

    /**
     * Converts a {@link SearchResponse} into the REST JSON payload for {@code GET /storage/search}.
     */
    public static Map<String, Object> toResponseMap(SearchResponse response) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", true);
        root.put("query", response.query());
        root.put("tiers_searched", response.tiersSearched());
        root.put("total_count", response.totalCount());
        root.put("match_count", response.matches().size());
        root.put("truncated", response.truncated());
        root.put("totals_by_tier", response.totalsByTier());

        List<Map<String, Object>> serialized = new ArrayList<>(response.matches().size());
        for (SearchMatchEntry m : response.matches()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("tier", m.tier());
            item.put("source_id", m.sourceId());
            item.put("item_id", m.itemId());
            item.put("count", m.count());
            item.put("display_name", m.displayName());
            item.put("tags", m.tags());
            item.put("dimension", m.dimension());
            if (m.x() != null && m.y() != null && m.z() != null) {
                Map<String, Object> pos = new LinkedHashMap<>();
                pos.put("x", m.x());
                pos.put("y", m.y());
                pos.put("z", m.z());
                item.put("position", pos);
            } else {
                item.put("position", null);
            }
            item.put("distance", m.distance() != null ? round2(m.distance()) : null);
            item.put("slot", m.slot());
            if (m.blockId() != null) {
                item.put("block_id", m.blockId());
            }
            if (m.secondaryPos() != null) {
                Map<String, Object> sec = new LinkedHashMap<>();
                sec.put("x", m.secondaryPos().x());
                sec.put("y", m.secondaryPos().y());
                sec.put("z", m.secondaryPos().z());
                item.put("secondary_pos", sec);
            }
            serialized.add(item);
        }
        root.put("matches", serialized);
        return root;
    }

    /**
     * Extracts up to {@code neededCount} matching items from registered {@link StorageProvider}s
     * in canonical tier order ({@code BACKPACK} then {@code NETWORK}), respecting {@link SafetyGuard}.
     */
    public ProviderPullResult pullFromProviders(
            SyntheticPlayer companion,
            String itemId,
            int neededCount,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId
    ) {
        if (neededCount <= 0 || providers.isEmpty()) {
            return new ProviderPullResult(0, List.of());
        }
        String normalizedId = normalizeItemId(itemId);
        // Check SafetyGuard rare-item lock before extracting from storage providers
        SafetyGuard.SafetyDecision rare = safetyGuard.evaluateRareItem(normalizedId, null, confirmationId);
        if (!rare.allowed()) {
            return new ProviderPullResult(0, List.of());
        }

        int remaining = neededCount;
        int extractedTotal = 0;
        List<PullRecord> records = new ArrayList<>();

        for (StorageProvider.Tier tier : new StorageProvider.Tier[]{StorageProvider.Tier.BACKPACK, StorageProvider.Tier.NETWORK}) {
            if (remaining <= 0) {
                break;
            }
            for (StorageProvider provider : providers) {
                if (provider.tier() != tier || remaining <= 0) {
                    continue;
                }
                try {
                    StorageProvider.ExtractResult res = provider.extract(companion, normalizedId, remaining);
                    if (res != null && res.extractedCount() > 0 && res.stacks() != null) {
                        int moved = 0;
                        for (ItemStack stack : res.stacks()) {
                            if (stack == null || stack.isEmpty()) {
                                continue;
                            }
                            moved += stack.getCount();
                            if (!companion.getInventory().add(stack)) {
                                companion.drop(stack, false);
                            }
                        }
                        if (moved > 0) {
                            extractedTotal += moved;
                            remaining = Math.max(0, remaining - moved);
                            records.add(new PullRecord(normalizedId, moved, tier.wireName(), provider.id()));
                        }
                    }
                } catch (Throwable t) {
                    LOGGER.log(Level.WARNING,
                            "StorageProvider '" + provider.id() + "' threw during extract('" + normalizedId + "'); isolating failure", t);
                }
            }
        }
        return new ProviderPullResult(extractedTotal, List.copyOf(records));
    }

    /**
     * Finds the nearest loaded, safe indexed Base Chest Map container holding at least one item
     * matching {@code allowedItemIds} within {@code maxDistance} blocks.
     */
    @Nullable
    public ChestSourceCandidate findNearestBaseChestWithItem(
            SyntheticPlayer companion,
            ServerLevel level,
            Set<String> allowedItemIds,
            double maxDistance,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId
    ) {
        if (allowedItemIds == null || allowedItemIds.isEmpty()) {
            return null;
        }
        String dimension = level.dimension().location().toString();
        double maxDistSq = maxDistance * maxDistance;
        List<ChestSourceCandidate> candidates = new ArrayList<>();

        for (WorldMemoryStore.ChestEntry chest : memoryStore.listChests(dimension)) {
            BlockPos pos = new BlockPos(chest.x(), chest.y(), chest.z());
            if (!level.isLoaded(pos)) {
                continue;
            }
            double distSq = companion.position().distanceToSqr(chest.x() + 0.5, chest.y() + 0.5, chest.z() + 0.5);
            if (distSq > maxDistSq) {
                continue;
            }
            SafetyGuard.SafetyDecision claim = safetyGuard.evaluateBlock(
                    SafetyGuard.BlockOperation.INTERACT,
                    dimension,
                    chest.x(),
                    chest.y(),
                    chest.z(),
                    chest.blockId(),
                    true,
                    confirmationId
            );
            if (!claim.allowed()) {
                continue;
            }
            for (WorldMemoryStore.StoredItem item : chest.items()) {
                if (item.count() > 0 && allowedItemIds.contains(item.id().toLowerCase(Locale.ROOT))) {
                    SafetyGuard.SafetyDecision rare = safetyGuard.evaluateRareItem(item.id(), null, confirmationId);
                    if (!rare.allowed()) {
                        continue;
                    }
                    candidates.add(new ChestSourceCandidate(chest, pos, item.id(), item.count(), Math.sqrt(distSq)));
                    break;
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(ChestSourceCandidate::distance));
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    /**
     * Pure-Java item matching supporting empty queries, {@code #namespace:path} tags,
     * item ID substrings, and display-name substrings (case-insensitive).
     */
    public static boolean matchesQuery(
            @Nullable String rawQuery,
            String itemId,
            @Nullable String displayName,
            @Nullable List<String> tags
    ) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return true;
        }
        String q = rawQuery.trim().toLowerCase(Locale.ROOT);
        if (q.startsWith("#")) {
            String wantedTag = q.substring(1).trim();
            if (wantedTag.isEmpty() || tags == null || tags.isEmpty()) {
                return false;
            }
            boolean hasNamespace = wantedTag.contains(":");
            for (String rawTag : tags) {
                if (rawTag == null || rawTag.isBlank()) {
                    continue;
                }
                String normalizedTag = rawTag.trim().toLowerCase(Locale.ROOT);
                if (hasNamespace) {
                    if (normalizedTag.equals(wantedTag)) {
                        return true;
                    }
                } else if (normalizedTag.equals("minecraft:" + wantedTag) || normalizedTag.endsWith(":" + wantedTag)) {
                    return true;
                }
            }
            return false;
        }

        if (itemId != null && itemId.toLowerCase(Locale.ROOT).contains(q)) {
            return true;
        }
        return displayName != null && displayName.toLowerCase(Locale.ROOT).contains(q);
    }

    /**
     * Parses a comma-separated {@code tiers} query parameter into canonical priority order.
     */
    public static List<String> parseTierFilter(@Nullable String rawTiers) {
        if (rawTiers == null || rawTiers.isBlank()) {
            return CANONICAL_TIERS;
        }
        Set<String> requested = new LinkedHashSet<>();
        for (String part : rawTiers.split(",")) {
            String normalized = part.trim().toLowerCase(Locale.ROOT);
            if (normalized.isEmpty()) {
                continue;
            }
            if (!CANONICAL_TIERS.contains(normalized)) {
                throw new IllegalArgumentException(
                        "Invalid tier '" + normalized + "'. Use comma-separated values from: "
                                + String.join(", ", CANONICAL_TIERS)
                );
            }
            requested.add(normalized);
        }
        if (requested.isEmpty()) {
            return CANONICAL_TIERS;
        }
        List<String> ordered = new ArrayList<>();
        for (String tier : CANONICAL_TIERS) {
            if (requested.contains(tier)) {
                ordered.add(tier);
            }
        }
        return List.copyOf(ordered);
    }

    private List<SearchMatchEntry> collectInventoryEntries(SyntheticPlayer companion) {
        Inventory inv = companion.getInventory();
        String dimension = companion.serverLevel().dimension().location().toString();
        int bx = companion.blockPosition().getX();
        int by = companion.blockPosition().getY();
        int bz = companion.blockPosition().getZ();
        List<SearchMatchEntry> out = new ArrayList<>();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (stack.isEmpty()) {
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            out.add(new SearchMatchEntry(
                    TIER_INVENTORY,
                    "companion_inventory",
                    id,
                    stack.getCount(),
                    stack.getHoverName().getString(),
                    BaseChestIndexer.collectItemTags(stack),
                    dimension,
                    bx,
                    by,
                    bz,
                    0.0,
                    i,
                    null,
                    null
            ));
        }
        return out;
    }

    private List<SearchMatchEntry> queryLiveProviders(
            @Nullable SyntheticPlayer companion,
            StorageProvider.Tier tier,
            StorageProvider.StorageQuery query,
            SearchRequest request,
            @Nullable String originDimension,
            @Nullable Double ox,
            @Nullable Double oy,
            @Nullable Double oz
    ) {
        if (companion == null || providers.isEmpty()) {
            return List.of();
        }
        List<SearchMatchEntry> matches = new ArrayList<>();
        for (StorageProvider provider : providers) {
            if (provider.tier() != tier) {
                continue;
            }
            try {
                List<StorageProvider.StorageMatch> found = provider.search(companion, query);
                if (found == null) {
                    continue;
                }
                for (StorageProvider.StorageMatch m : found) {
                    if (m == null || m.count() <= 0) {
                        continue;
                    }
                    matches.add(new SearchMatchEntry(
                            tier.wireName(),
                            m.sourceId() != null ? m.sourceId() : provider.id(),
                            m.itemId(),
                            m.count(),
                            m.displayName() != null ? m.displayName() : m.itemId(),
                            m.tags(),
                            m.dimension(),
                            m.x(),
                            m.y(),
                            m.z(),
                            m.distance(),
                            m.slot(),
                            null,
                            null
                    ));
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING,
                        "StorageProvider '" + provider.id() + "' threw during search; isolating failure", t);
            }
        }
        return filterAndRank(matches, request, originDimension, ox, oy, oz);
    }

    private List<SearchMatchEntry> queryBaseChestMap(
            SearchRequest request,
            @Nullable String originDimension,
            @Nullable Double ox,
            @Nullable Double oy,
            @Nullable Double oz
    ) {
        List<SearchMatchEntry> candidates = new ArrayList<>();
        for (WorldMemoryStore.ChestEntry chest : memoryStore.listChests(request.dimension())) {
            Double dist = computeDistance(originDimension, ox, oy, oz, chest.dimension(), chest.x(), chest.y(), chest.z());
            if (request.maxDistance() != null && (dist == null || dist > request.maxDistance())) {
                continue;
            }
            for (WorldMemoryStore.StoredItem item : chest.items()) {
                if (item.count() <= 0) {
                    continue;
                }
                if (!matchesQuery(request.query(), item.id(), item.displayName(), item.tags())) {
                    continue;
                }
                candidates.add(new SearchMatchEntry(
                        TIER_BASE_CHEST_MAP,
                        chest.key(),
                        item.id(),
                        item.count(),
                        item.displayName(),
                        item.tags(),
                        chest.dimension(),
                        chest.x(),
                        chest.y(),
                        chest.z(),
                        dist,
                        null,
                        chest.blockId(),
                        chest.secondaryPos()
                ));
            }
        }
        candidates.sort(Comparator
                .comparing((SearchMatchEntry m) -> m.distance() != null ? m.distance() : Double.MAX_VALUE)
                .thenComparing(SearchMatchEntry::sourceId)
                .thenComparing(SearchMatchEntry::itemId));
        return candidates;
    }

    private static List<SearchMatchEntry> filterAndRank(
            List<SearchMatchEntry> raw,
            SearchRequest request,
            @Nullable String originDimension,
            @Nullable Double ox,
            @Nullable Double oy,
            @Nullable Double oz
    ) {
        List<SearchMatchEntry> out = new ArrayList<>();
        for (SearchMatchEntry m : raw) {
            if (m.count() <= 0) {
                continue;
            }
            if (request.dimension() != null && !request.dimension().isBlank()
                    && m.dimension() != null && !m.dimension().equals(request.dimension())) {
                continue;
            }
            Double dist = m.distance();
            if (dist == null && m.x() != null && m.y() != null && m.z() != null) {
                dist = computeDistance(originDimension, ox, oy, oz, m.dimension(), m.x(), m.y(), m.z());
            }
            if (request.maxDistance() != null && (dist == null || dist > request.maxDistance())) {
                continue;
            }
            if (!matchesQuery(request.query(), m.itemId(), m.displayName(), m.tags())) {
                continue;
            }
            if (!Objects.equals(dist, m.distance())) {
                out.add(new SearchMatchEntry(
                        m.tier(), m.sourceId(), m.itemId(), m.count(), m.displayName(), m.tags(),
                        m.dimension(), m.x(), m.y(), m.z(), dist, m.slot(), m.blockId(), m.secondaryPos()
                ));
            } else {
                out.add(m);
            }
        }
        return out;
    }

    private static SearchResponse finalizeSearch(
            SearchRequest request,
            List<String> tiersSearched,
            Map<String, Integer> totalsByTier,
            List<SearchMatchEntry> allMatches
    ) {
        int limit = Math.clamp(request.limit() > 0 ? request.limit() : DEFAULT_LIMIT, 1, MAX_LIMIT);
        int totalCount = 0;
        for (SearchMatchEntry m : allMatches) {
            totalCount += m.count();
        }
        boolean truncated = allMatches.size() > limit;
        List<SearchMatchEntry> limited = truncated
                ? List.copyOf(allMatches.subList(0, limit))
                : List.copyOf(allMatches);
        return new SearchResponse(
                request.query() == null ? "" : request.query(),
                tiersSearched,
                totalCount,
                truncated,
                Map.copyOf(totalsByTier),
                limited
        );
    }

    private static List<String> resolveTiers(@Nullable List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            return CANONICAL_TIERS;
        }
        Set<String> set = new LinkedHashSet<>(requested);
        List<String> ordered = new ArrayList<>();
        for (String tier : CANONICAL_TIERS) {
            if (set.contains(tier)) {
                ordered.add(tier);
            }
        }
        return ordered.isEmpty() ? CANONICAL_TIERS : List.copyOf(ordered);
    }

    @Nullable
    private static Double computeDistance(
            @Nullable String originDim,
            @Nullable Double ox,
            @Nullable Double oy,
            @Nullable Double oz,
            @Nullable String targetDim,
            int tx,
            int ty,
            int tz
    ) {
        if (ox == null || oy == null || oz == null || originDim == null || targetDim == null) {
            return null;
        }
        if (!originDim.equals(targetDim)) {
            return null;
        }
        double dx = (tx + 0.5) - ox;
        double dy = (ty + 0.5) - oy;
        double dz = (tz + 0.5) - oz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static String normalizeItemId(String raw) {
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    // --- Offline pure-Java hooks for JUnit tests without booting Minecraft ---

    synchronized void registerOfflineProviderForTest(
            String id,
            String tier,
            int priority,
            Function<SearchRequest, List<SearchMatchEntry>> searchFn
    ) {
        offlineProviders.removeIf(p -> p.id().equals(id));
        List<OfflineProvider> sorted = new ArrayList<>(offlineProviders);
        sorted.add(new OfflineProvider(id, tier, priority, searchFn));
        sorted.sort(Comparator.comparingInt(OfflineProvider::priority).reversed()
                .thenComparing(OfflineProvider::id));
        offlineProviders.clear();
        offlineProviders.addAll(sorted);
    }

    SearchResponse searchOfflineForTest(
            List<SearchMatchEntry> inventoryEntries,
            SearchRequest request,
            @Nullable String originDimension,
            @Nullable Double ox,
            @Nullable Double oy,
            @Nullable Double oz
    ) {
        List<String> tiersToSearch = resolveTiers(request.tiers());
        List<SearchMatchEntry> allMatches = new ArrayList<>();
        Map<String, Integer> totalsByTier = new LinkedHashMap<>();

        for (String tier : tiersToSearch) {
            List<SearchMatchEntry> tierMatches = switch (tier) {
                case TIER_INVENTORY -> filterAndRank(inventoryEntries, request, originDimension, ox, oy, oz);
                case TIER_BACKPACK, TIER_NETWORK -> queryOfflineProviders(tier, request, originDimension, ox, oy, oz);
                case TIER_BASE_CHEST_MAP -> queryBaseChestMap(request, originDimension, ox, oy, oz);
                default -> List.of();
            };
            int tierTotal = 0;
            for (SearchMatchEntry m : tierMatches) {
                tierTotal += m.count();
            }
            totalsByTier.put(tier, tierTotal);
            allMatches.addAll(tierMatches);
        }

        return finalizeSearch(request, tiersToSearch, totalsByTier, allMatches);
    }

    private List<SearchMatchEntry> queryOfflineProviders(
            String tier,
            SearchRequest request,
            @Nullable String originDimension,
            @Nullable Double ox,
            @Nullable Double oy,
            @Nullable Double oz
    ) {
        List<SearchMatchEntry> out = new ArrayList<>();
        for (OfflineProvider provider : offlineProviders) {
            if (!provider.tier().equals(tier)) {
                continue;
            }
            try {
                List<SearchMatchEntry> found = provider.searchFn().apply(request);
                if (found != null) {
                    out.addAll(found);
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING, "Offline provider '" + provider.id() + "' threw during search; isolating", t);
            }
        }
        return filterAndRank(out, request, originDimension, ox, oy, oz);
    }

    private record OfflineProvider(
            String id,
            String tier,
            int priority,
            Function<SearchRequest, List<SearchMatchEntry>> searchFn
    ) {
    }

    public record SearchRequest(
            @Nullable String query,
            @Nullable String dimension,
            @Nullable Double maxDistance,
            @Nullable List<String> tiers,
            int limit
    ) {
    }

    public record SearchMatchEntry(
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
            @Nullable Integer slot,
            @Nullable String blockId,
            @Nullable WorldMemoryStore.BlockCoord secondaryPos
    ) {
        public SearchMatchEntry {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    public record SearchResponse(
            String query,
            List<String> tiersSearched,
            int totalCount,
            boolean truncated,
            Map<String, Integer> totalsByTier,
            List<SearchMatchEntry> matches
    ) {
    }

    public record PullRecord(String itemId, int count, String sourceTier, String sourceId) {
    }

    public record ProviderPullResult(int pulledCount, List<PullRecord> records) {
    }

    public record ChestSourceCandidate(
            WorldMemoryStore.ChestEntry chest,
            BlockPos pos,
            String itemId,
            int availableCount,
            double distance
    ) {
    }
}
