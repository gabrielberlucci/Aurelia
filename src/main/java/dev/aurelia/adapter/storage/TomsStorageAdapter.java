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
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;

/**
 * Optional Tom's Simple Storage adapter loaded strictly when
 * {@code ModList.get().isLoaded("toms_storage")}. Discovers terminals, inventory connectors, and
 * wireless terminals, reading/extracting/inserting via NeoForge {@link Capabilities.ItemHandler}.
 */
public final class TomsStorageAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, StorageProvider {

    public static final String ADAPTER_ID = "toms_storage";
    public static final String TARGET_MOD_ID = "toms_storage";
    public static final int PRIORITY = 70;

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
        String q = query != null ? query.query() : "";
        int limit = query != null ? query.limit() : StorageNetworkSupport.DEFAULT_SEARCH_LIMIT;
        List<StorageMatch> matches = new ArrayList<>();
        for (StorageNetworkSupport.NetworkAnchor anchor : discoverAnchors(player, null)) {
            IItemHandler handler = resolveItemHandler(player, anchor);
            if (handler == null) {
                continue;
            }
            List<StorageNetworkSupport.NetworkItemEntry> raw = new ArrayList<>();
            for (int i = 0; i < handler.getSlots(); i++) {
                ItemStack s = handler.getStackInSlot(i);
                if (s.isEmpty()) {
                    continue;
                }
                raw.add(new StorageNetworkSupport.NetworkItemEntry(
                        BuiltInRegistries.ITEM.getKey(s.getItem()).toString(),
                        s.getCount(),
                        s.getHoverName().getString(),
                        List.of()
                ));
            }
            matches.addAll(StorageNetworkSupport.toStorageMatches(
                    anchor, StorageNetworkSupport.filterAndSortItems(raw, q, limit)));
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
        int remaining = count;
        List<ItemStack> extractedStacks = new ArrayList<>();
        for (StorageNetworkSupport.NetworkAnchor anchor : discoverAnchors(player, null)) {
            if (remaining <= 0) {
                break;
            }
            if (!anchor.wireless() && !checkBlockInteractPermission(player, anchor, null).allowed()) {
                continue;
            }
            IItemHandler handler = resolveItemHandler(player, anchor);
            if (handler == null) {
                continue;
            }
            for (int i = 0; i < handler.getSlots() && remaining > 0; i++) {
                ItemStack inSlot = handler.getStackInSlot(i);
                if (inSlot.isEmpty() || !BuiltInRegistries.ITEM.getKey(inSlot.getItem()).toString().equals(normId)) {
                    continue;
                }
                ItemStack taken = handler.extractItem(i, Math.min(remaining, inSlot.getCount()), false);
                if (!taken.isEmpty()) {
                    extractedStacks.add(taken);
                    remaining -= taken.getCount();
                }
            }
        }
        int extracted = count - remaining;
        return extracted > 0
                ? new ExtractResult(extracted, extractedStacks, "Extracted " + extracted + "x " + normId + " from Tom's Simple Storage.")
                : ExtractResult.empty("No accessible Tom's Simple Storage connector contained " + normId + ".");
    }

    @Override
    public InsertResult insert(SyntheticPlayer player, ItemStack stack) {
        if (player == null || stack == null || stack.isEmpty()) {
            return new InsertResult(0, stack == null ? ItemStack.EMPTY : stack, "Nothing to insert.");
        }
        ItemStack remaining = stack.copy();
        for (StorageNetworkSupport.NetworkAnchor anchor : discoverAnchors(player, null)) {
            if (remaining.isEmpty()) {
                break;
            }
            if (!anchor.wireless() && !checkBlockInteractPermission(player, anchor, null).allowed()) {
                continue;
            }
            IItemHandler handler = resolveItemHandler(player, anchor);
            if (handler == null) {
                continue;
            }
            for (int i = 0; i < handler.getSlots() && !remaining.isEmpty(); i++) {
                remaining = handler.insertItem(i, remaining, false);
            }
        }
        int inserted = stack.getCount() - remaining.getCount();
        return new InsertResult(inserted, remaining,
                inserted > 0 ? "Inserted " + inserted + " items into Tom's Simple Storage." : "No space in Tom's Simple Storage.");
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
                        "Found " + anchors.size() + " Tom's Simple Storage anchor(s).",
                        StorageNetworkSupport.buildListTerminalsResponse(ADAPTER_ID, anchors));
            }
            case "search" -> {
                String query = StorageNetworkSupport.stringParam(params, "query");
                int limit = StorageNetworkSupport.intParam(params, "limit", StorageNetworkSupport.DEFAULT_SEARCH_LIMIT);
                List<StorageMatch> found = search(companion, new StorageQuery(query == null ? "" : query, null, null, limit));
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Tom's Simple Storage search returned " + found.size() + " match(es).",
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
                    if (stack.isEmpty() || !BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(normId)) {
                        continue;
                    }
                    int take = Math.min(remainingToSend, stack.getCount());
                    InsertResult res = insert(companion, stack.copyWithCount(take));
                    if (res.insertedCount() > 0) {
                        stack.shrink(res.insertedCount());
                        insertedTotal += res.insertedCount();
                        remainingToSend -= res.insertedCount();
                    }
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Inserted " + insertedTotal + "x " + normId + " into Tom's Simple Storage.",
                        StorageNetworkSupport.buildInsertResponse(ADAPTER_ID, normId, count, insertedTotal, remainingToSend, null));
            }
            case "stats" -> {
                List<StorageNetworkSupport.NetworkAnchor> anchors = discoverAnchors(companion, confirmationId);
                int wirelessCount = 0;
                Set<String> distinct = new HashSet<>();
                long total = 0;
                for (StorageNetworkSupport.NetworkAnchor a : anchors) {
                    if (a.wireless()) {
                        wirelessCount++;
                    }
                    IItemHandler handler = resolveItemHandler(companion, a);
                    if (handler == null) {
                        continue;
                    }
                    for (int i = 0; i < handler.getSlots(); i++) {
                        ItemStack s = handler.getStackInSlot(i);
                        if (!s.isEmpty()) {
                            distinct.add(BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
                            total += s.getCount();
                        }
                    }
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm, "Read Tom's Simple Storage stats.",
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
                : "toms_storage:ts.storage_terminal";
        if (worldMemoryStore != null) {
            worldMemoryStore.upsertStorageTerminal(ADAPTER_ID, dim, x, y, z, blockId, label);
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action, "Registered Tom's Simple Storage terminal anchor.",
                StorageNetworkSupport.buildRegisterTerminalResponse(ADAPTER_ID, dim, x, y, z, blockId, label));
    }

    private List<StorageNetworkSupport.NetworkAnchor> discoverAnchors(SyntheticPlayer player, @Nullable String confirmationId) {
        List<StorageNetworkSupport.NetworkAnchor> found = new ArrayList<>();
        ServerLevel level = player.serverLevel();
        String dim = level.dimension().location().toString();

        for (int i = 0; i < player.getInventory().items.size(); i++) {
            ItemStack stack = player.getInventory().items.get(i);
            if (isWirelessTerminal(stack)) {
                found.add(new StorageNetworkSupport.NetworkAnchor(
                        ADAPTER_ID, "toms_storage:wireless:inv:" + i, dim, null, null, null, true, 0.0,
                        BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getHoverName().getString()
                ));
            }
        }
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                if (isWirelessTerminal(curio.stack())) {
                    found.add(new StorageNetworkSupport.NetworkAnchor(
                            ADAPTER_ID, "toms_storage:wireless:curios:" + curio.slotType() + ":" + curio.slotIndex(),
                            dim, null, null, null, true, 0.0,
                            BuiltInRegistries.ITEM.getKey(curio.stack().getItem()).toString(),
                            curio.stack().getHoverName().getString()
                    ));
                }
            }
        }

        if (worldMemoryStore != null) {
            for (WorldMemoryStore.StorageTerminalEntry t : worldMemoryStore.listStorageTerminalsSortedByDistance(
                    ADAPTER_ID, dim, player.getX(), player.getY(), player.getZ())) {
                BlockPos pos = new BlockPos(t.x(), t.y(), t.z());
                if (level.isLoaded(pos) && isTomsStorageBlock(level.getBlockEntity(pos))) {
                    double dist = Math.sqrt(player.position().distanceToSqr(t.x() + 0.5, t.y() + 0.5, t.z() + 0.5));
                    found.add(new StorageNetworkSupport.NetworkAnchor(
                            ADAPTER_ID, "toms_storage:" + dim + "@" + t.x() + "," + t.y() + "," + t.z(),
                            dim, t.x(), t.y(), t.z(), false, dist, t.blockId(), t.label()
                    ));
                }
            }
        }

        int radius = Math.clamp(scanRadiusSupplier.getAsInt(), 4, 32);
        BlockPos center = player.blockPosition();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int scanR = Math.min(radius, 12);
        for (int dx = -scanR; dx <= scanR; dx += 2) {
            for (int dz = -scanR; dz <= scanR; dz += 2) {
                for (int dy = -4; dy <= 4; dy++) {
                    cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!level.isLoaded(cursor)) {
                        continue;
                    }
                    BlockEntity be = level.getBlockEntity(cursor);
                    if (!isTomsStorageBlock(be)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(cursor);
                    String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    double dist = Math.sqrt(player.position().distanceToSqr(
                            cursor.getX() + 0.5, cursor.getY() + 0.5, cursor.getZ() + 0.5));
                    StorageNetworkSupport.NetworkAnchor anchor = new StorageNetworkSupport.NetworkAnchor(
                            ADAPTER_ID,
                            "toms_storage:" + dim + "@" + cursor.getX() + "," + cursor.getY() + "," + cursor.getZ(),
                            dim, cursor.getX(), cursor.getY(), cursor.getZ(), false, dist, blockId, null
                    );
                    if (checkBlockInteractPermission(player, anchor, confirmationId).allowed()) {
                        found.add(anchor);
                        if (worldMemoryStore != null) {
                            worldMemoryStore.upsertStorageTerminal(
                                    ADAPTER_ID, dim, cursor.getX(), cursor.getY(), cursor.getZ(), blockId, null);
                        }
                    }
                }
            }
        }
        return StorageNetworkSupport.deduplicateAndRankAnchors(found);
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
                SafetyGuard.BlockOperation.INTERACT, anchor.dimension(),
                anchor.x(), anchor.y(), anchor.z(), anchor.blockId(), true, confirmationId
        );
    }

    private static boolean isWirelessTerminal(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return id.startsWith("toms_storage:") && id.contains("wireless_terminal");
    }

    private static boolean isTomsStorageBlock(@Nullable BlockEntity be) {
        if (be == null) {
            return false;
        }
        String blockId = BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).toString();
        return blockId.startsWith("toms_storage:")
                && (blockId.contains("terminal") || blockId.contains("connector"));
    }

    @Nullable
    private static IItemHandler resolveItemHandler(SyntheticPlayer player, StorageNetworkSupport.NetworkAnchor anchor) {
        if (anchor.wireless() || anchor.x() == null || anchor.y() == null || anchor.z() == null) {
            return null;
        }
        BlockPos pos = new BlockPos(anchor.x(), anchor.y(), anchor.z());
        ServerLevel level = player.serverLevel();
        if (!level.isLoaded(pos)) {
            return null;
        }
        return level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
    }
}
