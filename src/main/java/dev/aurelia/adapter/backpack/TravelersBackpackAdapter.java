package dev.aurelia.adapter.backpack;

import com.tiviacz.travelersbackpack.capability.AttachmentUtils;
import com.tiviacz.travelersbackpack.inventory.BackpackWrapper;
import com.tiviacz.travelersbackpack.items.TravelersBackpackItem;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.StorageProvider;
import dev.aurelia.storage.BaseChestIndexer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.ItemStackHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Optional Traveler's Backpack adapter loaded strictly when
 * {@code ModList.get().isLoaded("travelersbackpack")}.
 * Integrates worn, Curios-equipped, and inventory backpacks as a {@link StorageProvider.Tier#BACKPACK}
 * extension inside {@code UnifiedStorageService}.
 */
public final class TravelersBackpackAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, StorageProvider {

    public static final String ADAPTER_ID = "travelersbackpack";
    public static final String TARGET_MOD_ID = "travelersbackpack";

    @Nullable
    private volatile AdapterRegistry adapterRegistry;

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
        return List.of("backpack_storage", "backpack_overflow_pickup");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.adapterRegistry = context.adapterRegistry();
        context.storageService().registerProvider(this);
    }

    @Override
    public Tier tier() {
        return Tier.BACKPACK;
    }

    @Override
    public int priority() {
        return 40;
    }

    @Override
    public List<StorageMatch> search(SyntheticPlayer player, StorageQuery query) {
        if (player == null) {
            return List.of();
        }
        String dim = player.serverLevel().dimension().location().toString();
        int bx = player.blockPosition().getX();
        int by = player.blockPosition().getY();
        int bz = player.blockPosition().getZ();
        List<StorageMatch> out = new ArrayList<>();

        for (BackpackRef ref : discoverBackpacks(player)) {
            ItemStackHandler storage = ref.wrapper().getStorage();
            for (int slot = 0; slot < storage.getSlots(); slot++) {
                ItemStack stack = storage.getStackInSlot(slot);
                if (stack.isEmpty()) {
                    continue;
                }
                out.add(new StorageMatch(
                        Tier.BACKPACK.wireName(),
                        ADAPTER_ID + ":" + ref.sourceLocation(),
                        BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        stack.getCount(),
                        stack.getHoverName().getString(),
                        BaseChestIndexer.collectItemTags(stack),
                        dim,
                        bx,
                        by,
                        bz,
                        0.0,
                        slot
                ));
            }
        }
        return out;
    }

    @Override
    public ExtractResult extract(SyntheticPlayer player, String itemId, int count) {
        if (player == null || count <= 0) {
            return ExtractResult.empty("No items requested.");
        }
        String normalizedId = itemId.contains(":") ? itemId.toLowerCase(Locale.ROOT) : "minecraft:" + itemId.toLowerCase(Locale.ROOT);
        int remaining = count;
        List<ItemStack> extracted = new ArrayList<>();

        for (BackpackRef ref : discoverBackpacks(player)) {
            if (remaining <= 0) {
                break;
            }
            ItemStackHandler storage = ref.wrapper().getStorage();
            boolean changed = false;
            for (int slot = 0; slot < storage.getSlots() && remaining > 0; slot++) {
                ItemStack current = storage.getStackInSlot(slot);
                if (current.isEmpty()) {
                    continue;
                }
                if (!BuiltInRegistries.ITEM.getKey(current.getItem()).toString().equals(normalizedId)) {
                    continue;
                }
                ItemStack pulled = storage.extractItem(slot, remaining, false);
                if (!pulled.isEmpty()) {
                    remaining -= pulled.getCount();
                    extracted.add(pulled);
                    changed = true;
                }
            }
            if (changed) {
                ref.wrapper().saveStorage();
            }
        }

        int total = count - remaining;
        return new ExtractResult(total, extracted,
                total > 0 ? "Extracted " + total + "x " + normalizedId + " from Traveler's Backpack." : "Item not found in Traveler's Backpacks.");
    }

    @Override
    public InsertResult insert(SyntheticPlayer player, ItemStack stack) {
        if (player == null || stack == null || stack.isEmpty()) {
            return new InsertResult(0, stack == null ? ItemStack.EMPTY : stack, "Nothing to insert.");
        }
        ItemStack remaining = stack.copy();
        int initialCount = remaining.getCount();

        for (BackpackRef ref : discoverBackpacks(player)) {
            if (remaining.isEmpty()) {
                break;
            }
            ItemStackHandler storage = ref.wrapper().getStorage();
            boolean changed = false;
            for (int slot = 0; slot < storage.getSlots() && !remaining.isEmpty(); slot++) {
                int before = remaining.getCount();
                remaining = storage.insertItem(slot, remaining, false);
                if (remaining.getCount() < before) {
                    changed = true;
                }
            }
            if (changed) {
                ref.wrapper().saveStorage();
            }
        }

        int inserted = initialCount - remaining.getCount();
        return new InsertResult(inserted, remaining,
                inserted > 0 ? "Inserted " + inserted + " items into Traveler's Backpack." : "No space available in Traveler's Backpacks.");
    }

    @Override
    @Nullable
    public Container primaryBackpackView(SyntheticPlayer player) {
        List<BackpackRef> backpacks = discoverBackpacks(player);
        if (backpacks.isEmpty()) {
            return null;
        }
        BackpackRef primary = backpacks.get(0);
        return new BackpacksAdapter.HandlerContainerView(player, primary.wrapper().getStorage(), primary.wrapper()::saveStorage);
    }

    @Override
    @Nullable
    public BackpackStats summarizeBackpacks(SyntheticPlayer player) {
        List<BackpackRef> backpacks = discoverBackpacks(player);
        if (backpacks.isEmpty()) {
            return new BackpackStats(0, 0, 0, List.of());
        }
        int totalSlots = 0;
        int usedSlots = 0;
        List<String> sources = new ArrayList<>(backpacks.size());
        for (BackpackRef ref : backpacks) {
            ItemStackHandler storage = ref.wrapper().getStorage();
            totalSlots += storage.getSlots();
            for (int i = 0; i < storage.getSlots(); i++) {
                if (!storage.getStackInSlot(i).isEmpty()) {
                    usedSlots++;
                }
            }
            sources.add(ADAPTER_ID + ":" + ref.sourceLocation());
        }
        return new BackpackStats(backpacks.size(), usedSlots, totalSlots, sources);
    }

    @Override
    public AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        if (companion == null) {
            return AdapterRegistry.CallResult.failure("companion_offline",
                    "Companion is offline. Call POST /session/join first.", ADAPTER_ID, action);
        }
        String normalizedAction = action.trim().toLowerCase(Locale.ROOT);
        List<BackpackRef> backpacks = discoverBackpacks(companion);

        if ("list_backpacks".equals(normalizedAction)) {
            List<Map<String, Object>> rows = new ArrayList<>(backpacks.size());
            for (BackpackRef ref : backpacks) {
                ItemStackHandler storage = ref.wrapper().getStorage();
                int used = 0;
                for (int i = 0; i < storage.getSlots(); i++) {
                    if (!storage.getStackInSlot(i).isEmpty()) {
                        used++;
                    }
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("source_location", ref.sourceLocation());
                row.put("item_id", BuiltInRegistries.ITEM.getKey(ref.stack().getItem()).toString());
                row.put("display_name", ref.stack().getHoverName().getString());
                row.put("slot_count", storage.getSlots());
                row.put("used_slots", used);
                rows.add(row);
            }
            return AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                    "Found " + rows.size() + " Traveler's Backpacks.", Map.of("backpacks", rows));
        }

        if ("inspect_contents".equals(normalizedAction)
                || "insert".equals(normalizedAction)
                || "deposit".equals(normalizedAction)
                || "extract".equals(normalizedAction)
                || "withdraw".equals(normalizedAction)) {
            BackpackRef selected = selectBackpack(backpacks, params);
            if (selected == null) {
                return AdapterRegistry.CallResult.failure("backpack_not_found",
                        "No matching Traveler's Backpack found in inventory, worn, or Curios slots.",
                        ADAPTER_ID, normalizedAction);
            }
            if ("insert".equals(normalizedAction) || "deposit".equals(normalizedAction)) {
                return BackpackTransferHelper.deposit(
                        ADAPTER_ID,
                        normalizedAction,
                        companion,
                        selected.sourceLocation(),
                        selected.stack(),
                        selected.wrapper().getStorage(),
                        selected.wrapper()::saveStorage,
                        params
                );
            }
            if ("extract".equals(normalizedAction) || "withdraw".equals(normalizedAction)) {
                return BackpackTransferHelper.withdraw(
                        ADAPTER_ID,
                        normalizedAction,
                        companion,
                        selected.sourceLocation(),
                        selected.wrapper().getStorage(),
                        selected.wrapper()::saveStorage,
                        params
                );
            }
            ItemStackHandler storage = selected.wrapper().getStorage();
            List<Map<String, Object>> items = new ArrayList<>();
            for (int slot = 0; slot < storage.getSlots(); slot++) {
                ItemStack s = storage.getStackInSlot(slot);
                if (s.isEmpty()) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("slot", slot);
                item.put("id", BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
                item.put("count", s.getCount());
                item.put("display_name", s.getHoverName().getString());
                items.add(item);
            }
            return AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                    "Inspected " + items.size() + " occupied slots.",
                    Map.of("source_location", selected.sourceLocation(), "slot_count", storage.getSlots(), "items", items));
        }

        return AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
    }

    @Nullable
    private static BackpackRef selectBackpack(List<BackpackRef> backpacks, Map<String, Object> params) {
        if (backpacks.isEmpty()) {
            return null;
        }
        Object rawLoc = params.get("source_location");
        if (rawLoc instanceof String loc && !loc.isBlank()) {
            String trimmed = loc.trim();
            for (BackpackRef ref : backpacks) {
                if (ref.sourceLocation().equalsIgnoreCase(trimmed)) {
                    return ref;
                }
            }
            return null;
        }
        Object rawIdx = params.get("backpack_index");
        Integer idx = null;
        if (rawIdx instanceof Number n) {
            idx = n.intValue();
        } else if (rawIdx instanceof String s) {
            try {
                idx = Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                idx = null;
            }
        }
        if (idx != null) {
            if (idx < 0 || idx >= backpacks.size()) {
                return null;
            }
            return backpacks.get(idx);
        }
        return backpacks.get(0);
    }

    private List<BackpackRef> discoverBackpacks(SyntheticPlayer player) {
        List<BackpackRef> out = new ArrayList<>();
        ItemStack worn = AttachmentUtils.getWearingBackpack(player);
        if (worn != null && !worn.isEmpty() && worn.getItem() instanceof TravelersBackpackItem) {
            BackpackWrapper wrapper = AttachmentUtils.getBackpackWrapper(player, worn);
            if (wrapper != null) {
                out.add(new BackpackRef("worn:0", worn, wrapper));
            }
        }
        AdapterRegistry reg = this.adapterRegistry;
        if (reg != null && reg.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry entry : reg.listCurioSlots(player)) {
                if (entry.cosmetic() || !(entry.stack().getItem() instanceof TravelersBackpackItem)) {
                    continue;
                }
                if (worn != null && !worn.isEmpty() && entry.stack() == worn) {
                    continue;
                }
                out.add(new BackpackRef("curio:" + entry.slotType() + ":" + entry.slotIndex(),
                        entry.stack(), BackpackWrapper.fromStack(entry.stack())));
            }
        }
        ItemStack offhand = player.getOffhandItem();
        if (!offhand.isEmpty() && offhand.getItem() instanceof TravelersBackpackItem) {
            out.add(new BackpackRef("offhand:0", offhand, BackpackWrapper.fromStack(offhand)));
        }
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (!s.isEmpty() && s.getItem() instanceof TravelersBackpackItem) {
                out.add(new BackpackRef("inventory:" + i, s, BackpackWrapper.fromStack(s)));
            }
        }
        return out;
    }

    private record BackpackRef(String sourceLocation, ItemStack stack, BackpackWrapper wrapper) {
    }
}
