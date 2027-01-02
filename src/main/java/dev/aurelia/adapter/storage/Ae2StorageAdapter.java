package dev.aurelia.adapter.storage;

import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.IInWorldGridNodeHost;
import appeng.api.networking.security.IActionHost;
import appeng.api.networking.security.IActionSource;
import appeng.api.networking.storage.IStorageService;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.storage.StorageHelper;
import appeng.items.tools.powered.WirelessTerminalItem;
import appeng.me.helpers.IGridConnectedBlockEntity;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.StorageProvider;
import dev.aurelia.safety.SafetyGuard;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;

/**
 * Optional Applied Energistics 2 adapter loaded strictly when {@code ModList.get().isLoaded("ae2")}.
 * Compiled against AE2 19.x ({@code compileOnly}) with zero runtime dependency when AE2 is absent.
 */
public final class Ae2StorageAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, StorageProvider {

    public static final String ADAPTER_ID = "ae2";
    public static final String TARGET_MOD_ID = "ae2";
    public static final int PRIORITY = 90;

    private static final int VERTICAL_SCAN_HALF_HEIGHT = 6;

    @Nullable
    private AdapterRegistry adapterRegistry;
    @Nullable
    private WorldMemoryStore worldMemoryStore;
    @Nullable
    private SafetyGuard safetyGuard;
    private IntSupplier scanRadiusSupplier = () -> 24;

    @Override
    public String id() {
        return ADAPTER_ID;
    }

    @Override
    public String modId() {
        return TARGET_MOD_ID;
    }

    @Override
    public List<String> capabilities() {
        return List.of("storage_network", "network_search", "network_extract", "network_insert", "wireless_terminal");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.adapterRegistry = context.adapterRegistry();
        this.worldMemoryStore = context.worldMemoryStore();
        this.safetyGuard = context.safetyGuard();
        this.scanRadiusSupplier = context.storageNetworkScanRadius();
        context.storageService().registerProvider(this);
    }

    @Override
    public Tier tier() {
        return Tier.NETWORK;
    }

    @Override
    public int priority() {
        return PRIORITY;
    }

    @Override
    public List<StorageMatch> search(SyntheticPlayer player, StorageQuery query) {
        if (player == null) {
            return List.of();
        }
        List<StorageNetworkSupport.NetworkAnchor> anchors = discoverAnchors(player, null);
        if (anchors.isEmpty()) {
            return List.of();
        }
        List<StorageMatch> matches = new ArrayList<>();
        String q = query != null ? query.query() : "";
        int limit = query != null ? query.limit() : StorageNetworkSupport.DEFAULT_SEARCH_LIMIT;
        Set<IGrid> visitedGrids = Collections.newSetFromMap(new IdentityHashMap<>());

        for (StorageNetworkSupport.NetworkAnchor anchor : anchors) {
            IGrid grid = resolveGrid(player, anchor);
            if (grid == null || !visitedGrids.add(grid)) {
                continue;
            }
            List<StorageNetworkSupport.NetworkItemEntry> raw = readItemsFromGrid(grid);
            if (raw.isEmpty()) {
                continue;
            }
            List<StorageNetworkSupport.NetworkItemEntry> filtered =
                    StorageNetworkSupport.filterAndSortItems(raw, q, limit);
            matches.addAll(StorageNetworkSupport.toStorageMatches(anchor, filtered));
        }
        return List.copyOf(matches);
    }

    @Override
    public ExtractResult extract(SyntheticPlayer player, String itemId, int count) {
        if (player == null || itemId == null || itemId.isBlank() || count <= 0) {
            return ExtractResult.empty("Invalid extraction request.");
        }
        String normId = StorageNetworkSupport.normalizeItemId(itemId);
        if (safetyGuard != null) {
            SafetyGuard.SafetyDecision rare = safetyGuard.evaluateRareItem(normId, null, null);
            if (!rare.allowed()) {
                return ExtractResult.empty("Blocked by SafetyGuard: " + rare.reason());
            }
        }
        List<StorageNetworkSupport.NetworkAnchor> anchors = discoverAnchors(player, null);
        Set<IGrid> visitedGrids = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean sawGrid = false;

        for (StorageNetworkSupport.NetworkAnchor anchor : anchors) {
            if (!anchor.wireless() && !checkBlockInteractPermission(player, anchor, null).allowed()) {
                continue;
            }
            IGrid grid = resolveGrid(player, anchor);
            if (grid == null || !visitedGrids.add(grid)) {
                continue;
            }
            sawGrid = true;
            ExtractResult res = extractFromGrid(player, grid, normId, count);
            if (res.extractedCount() > 0) {
                return res;
            }
        }
        if (!sawGrid) {
            return ExtractResult.empty("No active AE2 network grid was reachable.");
        }
        return ExtractResult.empty("No accessible AE2 network contained " + normId + " (or grid lacked AE power).");
    }

    @Override
    public InsertResult insert(SyntheticPlayer player, ItemStack stack) {
        if (player == null || stack == null || stack.isEmpty()) {
            return new InsertResult(0, stack == null ? ItemStack.EMPTY : stack, "Nothing to insert.");
        }
        List<StorageNetworkSupport.NetworkAnchor> anchors = discoverAnchors(player, null);
        Set<IGrid> visitedGrids = Collections.newSetFromMap(new IdentityHashMap<>());

        for (StorageNetworkSupport.NetworkAnchor anchor : anchors) {
            if (!anchor.wireless() && !checkBlockInteractPermission(player, anchor, null).allowed()) {
                continue;
            }
            IGrid grid = resolveGrid(player, anchor);
            if (grid == null || !visitedGrids.add(grid)) {
                continue;
            }
            InsertResult res = insertIntoGrid(player, grid, stack);
            if (res.insertedCount() > 0) {
                return res;
            }
        }
        return new InsertResult(0, stack, "No accessible AE2 network accepted the item.");
    }

    @Override
    public AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        if (companion == null) {
            return AdapterRegistry.CallResult.failure("companion_offline", "Companion must be online.", ADAPTER_ID, action);
        }
        String norm = action.trim().toLowerCase(Locale.ROOT);
        String confirmationId = StorageNetworkSupport.stringParam(params, "confirmation_id");
        return switch (norm) {
            case "list_terminals" -> {
                List<StorageNetworkSupport.NetworkAnchor> anchors = discoverAnchors(companion, confirmationId);
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Found " + anchors.size() + " AE2 access anchor(s).",
                        StorageNetworkSupport.buildListTerminalsResponse(ADAPTER_ID, anchors));
            }
            case "search" -> {
                String query = StorageNetworkSupport.stringParam(params, "query");
                int limit = StorageNetworkSupport.intParam(params, "limit", StorageNetworkSupport.DEFAULT_SEARCH_LIMIT);
                List<StorageMatch> found = search(companion, new StorageQuery(query == null ? "" : query, null, null, limit));
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "AE2 search returned " + found.size() + " match(es).",
                        StorageNetworkSupport.buildSearchResponse(ADAPTER_ID, query, found));
            }
            case "extract" -> {
                String itemId = StorageNetworkSupport.stringParam(params, "item_id");
                int count = Math.max(1, StorageNetworkSupport.intParam(params, "count", 1));
                if (itemId == null) {
                    yield AdapterRegistry.CallResult.failure("missing_param", "item_id is required.", ADAPTER_ID, norm);
                }
                if (safetyGuard != null) {
                    SafetyGuard.SafetyDecision rare = safetyGuard.evaluateRareItem(
                            StorageNetworkSupport.normalizeItemId(itemId), null, confirmationId);
                    if (!rare.allowed()) {
                        yield AdapterRegistry.CallResult.failure(rare.code(), rare.reason(), ADAPTER_ID, norm);
                    }
                }
                ExtractResult res = extract(companion, itemId, count);
                if (res.extractedCount() <= 0) {
                    yield new AdapterRegistry.CallResult(
                            false,
                            "extract_failed",
                            ADAPTER_ID,
                            norm,
                            res.message(),
                            StorageNetworkSupport.buildExtractResponse(ADAPTER_ID, itemId, count, 0, null)
                    );
                }
                for (ItemStack s : res.stacks()) {
                    if (!companion.getInventory().add(s)) {
                        companion.drop(s, false);
                    }
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm, res.message(),
                        StorageNetworkSupport.buildExtractResponse(ADAPTER_ID, itemId, count, res.extractedCount(), null));
            }
            case "insert" -> {
                String itemId = StorageNetworkSupport.stringParam(params, "item_id");
                int count = Math.max(1, StorageNetworkSupport.intParam(params, "count", 64));
                if (itemId == null) {
                    yield AdapterRegistry.CallResult.failure("missing_param", "item_id is required.", ADAPTER_ID, norm);
                }
                String normId = StorageNetworkSupport.normalizeItemId(itemId);
                int insertedTotal = 0;
                int remainingToSend = count;
                for (int slot = 0; slot < companion.getInventory().items.size() && remainingToSend > 0; slot++) {
                    ItemStack stack = companion.getInventory().items.get(slot);
                    if (stack.isEmpty()) {
                        continue;
                    }
                    String sid = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                    if (!sid.equals(normId)) {
                        continue;
                    }
                    int take = Math.min(remainingToSend, stack.getCount());
                    ItemStack slice = stack.copyWithCount(take);
                    InsertResult res = insert(companion, slice);
                    if (res.insertedCount() > 0) {
                        stack.shrink(res.insertedCount());
                        insertedTotal += res.insertedCount();
                        remainingToSend -= res.insertedCount();
                    }
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Inserted " + insertedTotal + "x " + normId + " into AE2.",
                        StorageNetworkSupport.buildInsertResponse(ADAPTER_ID, normId, count, insertedTotal, remainingToSend, null));
            }
            case "stats" -> {
                List<StorageNetworkSupport.NetworkAnchor> anchors = discoverAnchors(companion, confirmationId);
                int wirelessCount = 0;
                Set<String> distinct = new HashSet<>();
                long total = 0;
                Set<IGrid> visitedGrids = Collections.newSetFromMap(new IdentityHashMap<>());
                for (StorageNetworkSupport.NetworkAnchor a : anchors) {
                    if (a.wireless()) {
                        wirelessCount++;
                    }
                    IGrid grid = resolveGrid(companion, a);
                    if (grid == null || !visitedGrids.add(grid)) {
                        continue;
                    }
                    for (StorageNetworkSupport.NetworkItemEntry e : readItemsFromGrid(grid)) {
                        distinct.add(e.itemId());
                        total += e.count();
                    }
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm, "Read AE2 network stats.",
                        StorageNetworkSupport.buildStatsResponse(
                                ADAPTER_ID,
                                anchors.size(),
                                wirelessCount,
                                distinct.size(),
                                total,
                                Map.of("unique_grids", visitedGrids.size())
                        ));
            }
            case "register_terminal" -> handleRegisterTerminal(companion, params, norm);
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private AdapterRegistry.CallResult handleRegisterTerminal(SyntheticPlayer companion, Map<String, Object> params, String action) {
        Integer x = StorageNetworkSupport.optionalIntParam(params, "x");
        Integer y = StorageNetworkSupport.optionalIntParam(params, "y");
        Integer z = StorageNetworkSupport.optionalIntParam(params, "z");
        if (x == null || y == null || z == null) {
            return AdapterRegistry.CallResult.failure("missing_param", "x, y, and z are required.", ADAPTER_ID, action);
        }
        String dim = StorageNetworkSupport.normalizeDimension(
                StorageNetworkSupport.stringParam(params, "dimension") != null
                        ? StorageNetworkSupport.stringParam(params, "dimension")
                        : companion.serverLevel().dimension().location().toString()
        );
        String label = StorageNetworkSupport.stringParam(params, "label");
        BlockPos pos = new BlockPos(x, y, z);
        String blockId = companion.serverLevel().isLoaded(pos)
                ? BuiltInRegistries.BLOCK.getKey(companion.serverLevel().getBlockState(pos).getBlock()).toString()
                : "ae2:terminal";
        if (worldMemoryStore != null) {
            worldMemoryStore.upsertStorageTerminal(ADAPTER_ID, dim, x, y, z, blockId, label);
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action, "Registered AE2 terminal anchor.",
                StorageNetworkSupport.buildRegisterTerminalResponse(ADAPTER_ID, dim, x, y, z, blockId, label));
    }

    private List<StorageNetworkSupport.NetworkAnchor> discoverAnchors(SyntheticPlayer player, @Nullable String confirmationId) {
        List<StorageNetworkSupport.NetworkAnchor> found = new ArrayList<>();
        ServerLevel level = player.serverLevel();
        String dim = level.dimension().location().toString();

        // 1. Check wireless terminals in inventory & Curios
        for (int i = 0; i < player.getInventory().items.size(); i++) {
            ItemStack stack = player.getInventory().items.get(i);
            if (isAe2WirelessTerminal(stack)) {
                found.add(new StorageNetworkSupport.NetworkAnchor(
                        ADAPTER_ID, "ae2:wireless:inv:" + i, dim, null, null, null, true, 0.0,
                        BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getHoverName().getString()
                ));
            }
        }
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                if (isAe2WirelessTerminal(curio.stack())) {
                    found.add(new StorageNetworkSupport.NetworkAnchor(
                            ADAPTER_ID, "ae2:wireless:curios:" + curio.slotType() + ":" + curio.slotIndex(),
                            dim, null, null, null, true, 0.0,
                            BuiltInRegistries.ITEM.getKey(curio.stack().getItem()).toString(),
                            curio.stack().getHoverName().getString()
                    ));
                }
            }
        }

        // 2. Remembered terminals in WorldMemoryStore
        if (worldMemoryStore != null) {
            for (WorldMemoryStore.StorageTerminalEntry t : worldMemoryStore.listStorageTerminalsSortedByDistance(
                    ADAPTER_ID, dim, player.getX(), player.getY(), player.getZ())) {
                BlockPos pos = new BlockPos(t.x(), t.y(), t.z());
                if (!level.isLoaded(pos)) {
                    continue;
                }
                if (isAe2GridHost(level.getBlockEntity(pos))) {
                    double dist = Math.sqrt(player.position().distanceToSqr(t.x() + 0.5, t.y() + 0.5, t.z() + 0.5));
                    found.add(new StorageNetworkSupport.NetworkAnchor(
                            ADAPTER_ID, "ae2:" + dim + "@" + t.x() + "," + t.y() + "," + t.z(),
                            dim, t.x(), t.y(), t.z(), false, dist, t.blockId(), t.label()
                    ));
                }
            }
        }

        // 3. Full-coverage scan of loaded chunk BlockEntities within radius (no strided skips)
        int radius = Math.clamp(scanRadiusSupplier.getAsInt(), 4, 32);
        scanNearbyGridHosts(player, level, dim, player.blockPosition(), radius, found, confirmationId);
        return StorageNetworkSupport.deduplicateAndRankAnchors(found);
    }

    private void scanNearbyGridHosts(
            SyntheticPlayer player,
            ServerLevel level,
            String dim,
            BlockPos center,
            int radius,
            List<StorageNetworkSupport.NetworkAnchor> out,
            @Nullable String confirmationId
    ) {
        int minChunkX = (center.getX() - radius) >> 4;
        int maxChunkX = (center.getX() + radius) >> 4;
        int minChunkZ = (center.getZ() - radius) >> 4;
        int maxChunkZ = (center.getZ() + radius) >> 4;

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (!isAe2GridHost(be)) {
                        continue;
                    }
                    BlockPos pos = be.getBlockPos();
                    if (Math.abs(pos.getX() - center.getX()) > radius
                            || Math.abs(pos.getZ() - center.getZ()) > radius
                            || Math.abs(pos.getY() - center.getY()) > VERTICAL_SCAN_HALF_HEIGHT) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    double dist = Math.sqrt(player.position().distanceToSqr(
                            pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
                    StorageNetworkSupport.NetworkAnchor anchor = new StorageNetworkSupport.NetworkAnchor(
                            ADAPTER_ID,
                            "ae2:" + dim + "@" + pos.getX() + "," + pos.getY() + "," + pos.getZ(),
                            dim, pos.getX(), pos.getY(), pos.getZ(), false, dist, blockId, null
                    );
                    if (checkBlockInteractPermission(player, anchor, confirmationId).allowed()) {
                        out.add(anchor);
                        if (worldMemoryStore != null) {
                            worldMemoryStore.upsertStorageTerminal(
                                    ADAPTER_ID, dim, pos.getX(), pos.getY(), pos.getZ(), blockId, null);
                        }
                    }
                }
            }
        }
    }

    private SafetyGuard.SafetyDecision checkBlockInteractPermission(
            SyntheticPlayer player,
            StorageNetworkSupport.NetworkAnchor anchor,
            @Nullable String confirmationId
    ) {
        if (safetyGuard == null || anchor.x() == null || anchor.y() == null || anchor.z() == null) {
            return SafetyGuard.SafetyDecision.allow("unrestricted", "No safety guard or block position restriction.");
        }
        return safetyGuard.evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                anchor.dimension(),
                anchor.x(),
                anchor.y(),
                anchor.z(),
                anchor.blockId(),
                true,
                confirmationId
        );
    }

    private static boolean isAe2WirelessTerminal(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return stack.getItem() instanceof WirelessTerminalItem;
    }

    private static boolean isAe2GridHost(@Nullable BlockEntity be) {
        if (be == null) {
            return false;
        }
        return be instanceof IGridConnectedBlockEntity
                || be instanceof IActionHost
                || be instanceof IInWorldGridNodeHost;
    }

    @Nullable
    private IGrid resolveGrid(SyntheticPlayer player, StorageNetworkSupport.NetworkAnchor anchor) {
        if (anchor.wireless()) {
            return resolveWirelessGrid(player, anchor);
        }
        if (anchor.x() == null || anchor.y() == null || anchor.z() == null) {
            return null;
        }
        BlockPos pos = new BlockPos(anchor.x(), anchor.y(), anchor.z());
        ServerLevel level = player.serverLevel();
        if (!level.isLoaded(pos)) {
            return null;
        }
        return resolveGridFromBlockEntity(level.getBlockEntity(pos));
    }

    @Nullable
    private IGrid resolveWirelessGrid(SyntheticPlayer player, StorageNetworkSupport.NetworkAnchor anchor) {
        ItemStack stack = findWirelessTerminalStack(player, anchor.sourceId());
        if (stack.isEmpty() || !(stack.getItem() instanceof WirelessTerminalItem wt)) {
            return null;
        }
        if (!wt.hasPower(player, 0.5, stack)) {
            return null;
        }
        try {
            return wt.getLinkedGrid(stack, player.serverLevel(), null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private ItemStack findWirelessTerminalStack(SyntheticPlayer player, @Nullable String sourceId) {
        if (sourceId != null && sourceId.startsWith("ae2:wireless:inv:")) {
            try {
                int slot = Integer.parseInt(sourceId.substring("ae2:wireless:inv:".length()));
                if (slot >= 0 && slot < player.getInventory().items.size()) {
                    ItemStack s = player.getInventory().items.get(slot);
                    if (isAe2WirelessTerminal(s)) {
                        return s;
                    }
                }
            } catch (NumberFormatException ignored) {
                // Fall through to scan
            }
        }
        if (sourceId != null && sourceId.startsWith("ae2:wireless:curios:")
                && adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            String suffix = sourceId.substring("ae2:wireless:curios:".length());
            int sep = suffix.lastIndexOf(':');
            if (sep > 0) {
                String slotType = suffix.substring(0, sep);
                try {
                    int slotIndex = Integer.parseInt(suffix.substring(sep + 1));
                    for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                        if (slotType.equals(curio.slotType()) && slotIndex == curio.slotIndex()
                                && isAe2WirelessTerminal(curio.stack())) {
                            return curio.stack();
                        }
                    }
                } catch (NumberFormatException ignored) {
                    // Fall through to scan
                }
            }
        }
        for (int i = 0; i < player.getInventory().items.size(); i++) {
            ItemStack s = player.getInventory().items.get(i);
            if (isAe2WirelessTerminal(s)) {
                return s;
            }
        }
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                if (isAe2WirelessTerminal(curio.stack())) {
                    return curio.stack();
                }
            }
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    private static IGrid resolveGridFromBlockEntity(@Nullable BlockEntity be) {
        if (be == null) {
            return null;
        }
        try {
            if (be instanceof IGridConnectedBlockEntity connected) {
                IGrid grid = connected.getMainNode().getGrid();
                if (grid != null) {
                    return grid;
                }
            }
            if (be instanceof IActionHost host) {
                IGridNode node = host.getActionableNode();
                if (node != null && node.getGrid() != null) {
                    return node.getGrid();
                }
            }
            if (be instanceof IInWorldGridNodeHost nodeHost) {
                IGridNode centerNode = nodeHost.getGridNode(null);
                if (centerNode != null && centerNode.getGrid() != null) {
                    return centerNode.getGrid();
                }
                for (Direction dir : Direction.values()) {
                    IGridNode sideNode = nodeHost.getGridNode(dir);
                    if (sideNode != null && sideNode.getGrid() != null) {
                        return sideNode.getGrid();
                    }
                }
            }
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    private static List<StorageNetworkSupport.NetworkItemEntry> readItemsFromGrid(IGrid grid) {
        try {
            IStorageService storageService = grid.getStorageService();
            if (storageService == null) {
                return List.of();
            }
            List<StorageNetworkSupport.NetworkItemEntry> out = new ArrayList<>();
            for (Object2LongMap.Entry<AEKey> entry : storageService.getCachedInventory()) {
                if (entry == null) {
                    continue;
                }
                long amount = entry.getLongValue();
                if (amount <= 0L || !(entry.getKey() instanceof AEItemKey itemKey)) {
                    continue;
                }
                String itemId = itemKey.getId().toString();
                String displayName = itemKey.getDisplayName().getString();
                int clamped = amount > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) amount;
                out.add(new StorageNetworkSupport.NetworkItemEntry(itemId, clamped, displayName, List.of()));
            }
            return out;
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    private static ExtractResult extractFromGrid(
            SyntheticPlayer player,
            IGrid grid,
            String itemId,
            int count
    ) {
        ResourceLocation loc = ResourceLocation.tryParse(itemId);
        if (loc == null) {
            return ExtractResult.empty("Invalid item id: " + itemId);
        }
        var itemOpt = BuiltInRegistries.ITEM.getOptional(loc);
        if (itemOpt.isEmpty()) {
            return ExtractResult.empty("Unknown item: " + itemId);
        }
        Item item = itemOpt.get();
        try {
            IStorageService storageService = grid.getStorageService();
            if (storageService == null) {
                return ExtractResult.empty("AE2 storage service unavailable.");
            }
            AEItemKey key = AEItemKey.of(item);
            long extracted = StorageHelper.poweredExtraction(
                    grid.getEnergyService(),
                    storageService.getInventory(),
                    key,
                    count,
                    IActionSource.ofPlayer(player)
            );
            if (extracted <= 0L) {
                return ExtractResult.empty("Could not extract " + itemId + " from AE2 (absent or insufficient AE power).");
            }
            int total = (int) Math.min(extracted, Integer.MAX_VALUE);
            List<Integer> chunkSizes = StorageNetworkSupport.splitStackCounts(total, item.getDefaultMaxStackSize());
            List<ItemStack> stacks = new ArrayList<>(chunkSizes.size());
            for (int size : chunkSizes) {
                stacks.add(key.toStack(size));
            }
            return new ExtractResult(total, List.copyOf(stacks), "Extracted " + total + "x " + itemId + " from AE2.");
        } catch (Throwable t) {
            return ExtractResult.empty("AE2 extraction error: "
                    + t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : ""));
        }
    }

    private static InsertResult insertIntoGrid(
            SyntheticPlayer player,
            IGrid grid,
            ItemStack stack
    ) {
        try {
            IStorageService storageService = grid.getStorageService();
            if (storageService == null) {
                return new InsertResult(0, stack, "AE2 storage service unavailable.");
            }
            AEItemKey key = AEItemKey.of(stack);
            if (key == null) {
                return new InsertResult(0, stack, "Item cannot be represented as an AEItemKey.");
            }
            long inserted = StorageHelper.poweredInsert(
                    grid.getEnergyService(),
                    storageService.getInventory(),
                    key,
                    stack.getCount(),
                    IActionSource.ofPlayer(player)
            );
            int ins = (int) Math.min(inserted, stack.getCount());
            ItemStack rem = stack.copyWithCount(Math.max(0, stack.getCount() - ins));
            return new InsertResult(ins, rem, "Inserted " + ins + " items into AE2.");
        } catch (Throwable t) {
            return new InsertResult(0, stack, "AE2 insertion error: "
                    + t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : ""));
        }
    }
}
