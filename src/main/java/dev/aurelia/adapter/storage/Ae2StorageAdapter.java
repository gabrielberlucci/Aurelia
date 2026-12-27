package dev.aurelia.adapter.storage;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.StorageProvider;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;

/**
 * Optional Applied Energistics 2 adapter loaded strictly when {@code ModList.get().isLoaded("ae2")}.
 * Uses an isolated reflective bridge for AE2 grid/ME storage calls so partial modpacks and
 * unbundled transitive dependencies never break compilation or server startup.
 */
public final class Ae2StorageAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, StorageProvider {

    public static final String ADAPTER_ID = "ae2";
    public static final String TARGET_MOD_ID = "ae2";
    public static final int PRIORITY = 90;

    private static final String IACTION_HOST_CLASS = "appeng.api.networking.security.IActionHost";
    private static final String ACTIONABLE_CLASS = "appeng.api.config.Actionable";
    private static final String AE_ITEM_KEY_CLASS = "appeng.api.stacks.AEItemKey";
    private static final String STORAGE_HELPER_CLASS = "appeng.api.storage.StorageHelper";
    private static final String IACTION_SOURCE_CLASS = "appeng.api.networking.security.IActionSource";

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
        for (StorageNetworkSupport.NetworkAnchor anchor : anchors) {
            List<StorageNetworkSupport.NetworkItemEntry> raw = readItemsFromAnchor(player, anchor);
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
        for (StorageNetworkSupport.NetworkAnchor anchor : anchors) {
            if (!anchor.wireless() && !checkBlockInteractPermission(player, anchor, null).allowed()) {
                continue;
            }
            ExtractResult res = extractFromAnchor(player, anchor, normId, count);
            if (res.extractedCount() > 0) {
                return res;
            }
        }
        return ExtractResult.empty("No accessible AE2 network contained " + normId + ".");
    }

    @Override
    public InsertResult insert(SyntheticPlayer player, ItemStack stack) {
        if (player == null || stack == null || stack.isEmpty()) {
            return new InsertResult(0, stack == null ? ItemStack.EMPTY : stack, "Nothing to insert.");
        }
        List<StorageNetworkSupport.NetworkAnchor> anchors = discoverAnchors(player, null);
        for (StorageNetworkSupport.NetworkAnchor anchor : anchors) {
            if (!anchor.wireless() && !checkBlockInteractPermission(player, anchor, null).allowed()) {
                continue;
            }
            InsertResult res = insertIntoAnchor(player, anchor, stack);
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
                if (res.extractedCount() > 0) {
                    for (ItemStack s : res.stacks()) {
                        if (!companion.getInventory().add(s)) {
                            companion.drop(s, false);
                        }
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
                Set<String> distinct = new java.util.HashSet<>();
                long total = 0;
                for (StorageNetworkSupport.NetworkAnchor a : anchors) {
                    if (a.wireless()) {
                        wirelessCount++;
                    }
                    for (StorageNetworkSupport.NetworkItemEntry e : readItemsFromAnchor(companion, a)) {
                        distinct.add(e.itemId());
                        total += e.count();
                    }
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm, "Read AE2 network stats.",
                        StorageNetworkSupport.buildStatsResponse(ADAPTER_ID, anchors.size(), wirelessCount, distinct.size(), total, Map.of()));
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

        // 3. Scan near companion (bounded radius)
        int radius = Math.clamp(scanRadiusSupplier.getAsInt(), 4, 32);
        scanNearbyGridHosts(player, level, dim, player.blockPosition(), Math.min(radius, 12), found, confirmationId);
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
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dz = -radius; dz <= radius; dz += 2) {
                for (int dy = -4; dy <= 4; dy++) {
                    cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!level.isLoaded(cursor)) {
                        continue;
                    }
                    BlockEntity be = level.getBlockEntity(cursor);
                    if (!isAe2GridHost(be)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(cursor);
                    String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    double dist = Math.sqrt(player.position().distanceToSqr(
                            cursor.getX() + 0.5, cursor.getY() + 0.5, cursor.getZ() + 0.5));
                    StorageNetworkSupport.NetworkAnchor anchor = new StorageNetworkSupport.NetworkAnchor(
                            ADAPTER_ID,
                            "ae2:" + dim + "@" + cursor.getX() + "," + cursor.getY() + "," + cursor.getZ(),
                            dim, cursor.getX(), cursor.getY(), cursor.getZ(), false, dist, blockId, null
                    );
                    if (checkBlockInteractPermission(player, anchor, confirmationId).allowed()) {
                        out.add(anchor);
                        if (worldMemoryStore != null) {
                            worldMemoryStore.upsertStorageTerminal(
                                    ADAPTER_ID, dim, cursor.getX(), cursor.getY(), cursor.getZ(), blockId, null);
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

    private static boolean isAe2WirelessTerminal(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return id.startsWith("ae2:") && id.contains("wireless") && id.contains("terminal");
    }

    private static boolean isAe2GridHost(@Nullable BlockEntity be) {
        if (be == null) {
            return false;
        }
        try {
            Class<?> actionHostClass = Class.forName(IACTION_HOST_CLASS);
            return actionHostClass.isInstance(be);
        } catch (ClassNotFoundException | LinkageError ignored) {
            String blockId = BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).toString();
            return blockId.startsWith("ae2:");
        }
    }

    @Nullable
    private static Object resolveGridStorage(SyntheticPlayer player, StorageNetworkSupport.NetworkAnchor anchor) {
        if (anchor.wireless() || anchor.x() == null || anchor.y() == null || anchor.z() == null) {
            return null;
        }
        BlockEntity be = player.serverLevel().getBlockEntity(new BlockPos(anchor.x(), anchor.y(), anchor.z()));
        if (be == null) {
            return null;
        }
        try {
            Method getActionableNode = be.getClass().getMethod("getActionableNode");
            Object node = getActionableNode.invoke(be);
            if (node == null) {
                return null;
            }
            Object grid = node.getClass().getMethod("getGrid").invoke(node);
            if (grid == null) {
                return null;
            }
            return grid.getClass().getMethod("getStorageService").invoke(grid);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    private static List<StorageNetworkSupport.NetworkItemEntry> readItemsFromAnchor(
            SyntheticPlayer player,
            StorageNetworkSupport.NetworkAnchor anchor
    ) {
        Object storageService = resolveGridStorage(player, anchor);
        if (storageService == null) {
            return List.of();
        }
        try {
            Object inventory = storageService.getClass().getMethod("getInventory").invoke(storageService);
            Object counter = inventory.getClass().getMethod("getAvailableStacks").invoke(inventory);
            if (!(counter instanceof Iterable<?> iterable)) {
                return List.of();
            }
            Class<?> aeItemKeyClass = Class.forName(AE_ITEM_KEY_CLASS);
            List<StorageNetworkSupport.NetworkItemEntry> out = new ArrayList<>();
            for (Object entry : iterable) {
                if (entry == null) {
                    continue;
                }
                Object key = entry.getClass().getMethod("getKey").invoke(entry);
                if (!aeItemKeyClass.isInstance(key)) {
                    continue;
                }
                long amount = ((Number) entry.getClass().getMethod("getLongValue").invoke(entry)).longValue();
                if (amount <= 0) {
                    continue;
                }
                ItemStack stack = (ItemStack) key.getClass().getMethod("toStack", int.class).invoke(key, 1);
                String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                int clamped = amount > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) amount;
                out.add(new StorageNetworkSupport.NetworkItemEntry(
                        itemId, clamped, stack.getHoverName().getString(), List.of()));
            }
            return out;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return List.of();
        }
    }

    private static ExtractResult extractFromAnchor(
            SyntheticPlayer player,
            StorageNetworkSupport.NetworkAnchor anchor,
            String itemId,
            int count
    ) {
        Object storageService = resolveGridStorage(player, anchor);
        if (storageService == null) {
            return ExtractResult.empty("AE2 grid storage unavailable.");
        }
        try {
            var itemOpt = BuiltInRegistries.ITEM.getOptional(net.minecraft.resources.ResourceLocation.tryParse(itemId));
            if (itemOpt.isEmpty()) {
                return ExtractResult.empty("Unknown item: " + itemId);
            }
            Class<?> aeItemKeyClass = Class.forName(AE_ITEM_KEY_CLASS);
            Class<?> actionableClass = Class.forName(ACTIONABLE_CLASS);
            Class<?> storageHelperClass = Class.forName(STORAGE_HELPER_CLASS);
            Class<?> actionSourceClass = Class.forName(IACTION_SOURCE_CLASS);

            Object key = aeItemKeyClass.getMethod("of", ItemStack.class).invoke(null, new ItemStack(itemOpt.get()));
            Object energyService = storageService;
            Object inventory = storageService.getClass().getMethod("getInventory").invoke(storageService);
            Object source = actionSourceClass.getMethod("ofPlayer", net.minecraft.world.entity.player.Player.class).invoke(null, player);
            Object modulate = actionableClass.getField("MODULATE").get(null);

            for (Method m : storageHelperClass.getMethods()) {
                if (!m.getName().equals("poweredExtraction") || m.getParameterCount() != 5) {
                    continue;
                }
                Object extracted = m.invoke(null, energyService, inventory, key, (long) count, source);
                if (extracted instanceof Number n && n.longValue() > 0) {
                    int amt = (int) Math.min(n.longValue(), Integer.MAX_VALUE);
                    ItemStack stack = (ItemStack) key.getClass().getMethod("toStack", int.class).invoke(key, amt);
                    return new ExtractResult(amt, List.of(stack), "Extracted " + amt + "x " + itemId + " from AE2.");
                }
            }
            // Fallback to direct MEStorage.extract if poweredExtraction signature differs
            for (Method m : inventory.getClass().getMethods()) {
                if (m.getName().equals("extract") && m.getParameterCount() == 4) {
                    Object extracted = m.invoke(inventory, key, (long) count, modulate, source);
                    if (extracted instanceof Number n && n.longValue() > 0) {
                        int amt = (int) Math.min(n.longValue(), Integer.MAX_VALUE);
                        ItemStack stack = (ItemStack) key.getClass().getMethod("toStack", int.class).invoke(key, amt);
                        return new ExtractResult(amt, List.of(stack), "Extracted " + amt + "x " + itemId + " from AE2.");
                    }
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return ExtractResult.empty("AE2 extraction unavailable for " + itemId + ".");
    }

    private static InsertResult insertIntoAnchor(
            SyntheticPlayer player,
            StorageNetworkSupport.NetworkAnchor anchor,
            ItemStack stack
    ) {
        Object storageService = resolveGridStorage(player, anchor);
        if (storageService == null) {
            return new InsertResult(0, stack, "AE2 grid storage unavailable.");
        }
        try {
            Class<?> aeItemKeyClass = Class.forName(AE_ITEM_KEY_CLASS);
            Class<?> actionableClass = Class.forName(ACTIONABLE_CLASS);
            Class<?> actionSourceClass = Class.forName(IACTION_SOURCE_CLASS);

            Object key = aeItemKeyClass.getMethod("of", ItemStack.class).invoke(null, stack);
            Object inventory = storageService.getClass().getMethod("getInventory").invoke(storageService);
            Object source = actionSourceClass.getMethod("ofPlayer", net.minecraft.world.entity.player.Player.class).invoke(null, player);
            Object modulate = actionableClass.getField("MODULATE").get(null);

            for (Method m : inventory.getClass().getMethods()) {
                if (m.getName().equals("insert") && m.getParameterCount() == 4) {
                    Object inserted = m.invoke(inventory, key, (long) stack.getCount(), modulate, source);
                    if (inserted instanceof Number n) {
                        int ins = (int) Math.min(n.longValue(), stack.getCount());
                        ItemStack rem = stack.copyWithCount(Math.max(0, stack.getCount() - ins));
                        return new InsertResult(ins, rem, "Inserted " + ins + " items into AE2.");
                    }
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return new InsertResult(0, stack, "AE2 insertion unavailable.");
    }
}
