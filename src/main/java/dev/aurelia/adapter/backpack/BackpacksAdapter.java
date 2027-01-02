package dev.aurelia.adapter.backpack;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.StorageProvider;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.storage.BaseChestIndexer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackBlockEntity;
import net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackItem;
import net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.BackpackWrapper;
import net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.IBackpackWrapper;
import net.p3pp3rf1y.sophisticatedcore.upgrades.FilterLogic;
import net.p3pp3rf1y.sophisticatedcore.upgrades.IFilteredUpgrade;
import net.p3pp3rf1y.sophisticatedcore.upgrades.IUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.upgrades.UpgradeHandler;
import net.p3pp3rf1y.sophisticatedcore.upgrades.feeding.FeedingUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.upgrades.feeding.HungerLevel;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Optional Sophisticated Backpacks adapter loaded strictly when
 * {@code ModList.get().isLoaded("sophisticatedbackpacks")}.
 * Integrates carried and Curios-worn backpacks as a {@link StorageProvider.Tier#BACKPACK}
 * inventory extension and implements {@link UpgradeUiProvider} for upgrade filter/toggle control.
 */
public final class BackpacksAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, StorageProvider, UpgradeUiProvider {

    public static final String ADAPTER_ID = "sophisticatedbackpacks";
    public static final String TARGET_MOD_ID = "sophisticatedbackpacks";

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
        return List.of("backpack_storage", "backpack_overflow_pickup", "backpack_upgrade_ui");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.adapterRegistry = context.adapterRegistry();
        context.storageService().registerProvider(this);
        context.upgradeUiRegistry().register(this);
    }

    // --- StorageProvider ---

    @Override
    public Tier tier() {
        return Tier.BACKPACK;
    }

    @Override
    public int priority() {
        return 50;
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
        List<StorageMatch> matches = new ArrayList<>();

        for (BackpackRef ref : discoverBackpacks(player)) {
            IItemHandlerModifiable inv = ref.wrapper().getInventoryHandler();
            for (int slot = 0; slot < inv.getSlots(); slot++) {
                ItemStack stack = inv.getStackInSlot(slot);
                if (stack.isEmpty()) {
                    continue;
                }
                String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                matches.add(new StorageMatch(
                        Tier.BACKPACK.wireName(),
                        ADAPTER_ID + ":" + ref.sourceLocation(),
                        itemId,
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
        return matches;
    }

    @Override
    public ExtractResult extract(SyntheticPlayer player, String itemId, int count) {
        if (player == null || count <= 0) {
            return ExtractResult.empty("No items requested.");
        }
        String normalizedId = normalizeItemId(itemId);
        int remaining = count;
        List<ItemStack> extracted = new ArrayList<>();

        for (BackpackRef ref : discoverBackpacks(player)) {
            if (remaining <= 0) {
                break;
            }
            IItemHandlerModifiable inv = ref.wrapper().getInventoryHandler();
            boolean changed = false;
            for (int slot = 0; slot < inv.getSlots() && remaining > 0; slot++) {
                ItemStack current = inv.getStackInSlot(slot);
                if (current.isEmpty()) {
                    continue;
                }
                String currentId = BuiltInRegistries.ITEM.getKey(current.getItem()).toString();
                if (!currentId.equals(normalizedId)) {
                    continue;
                }
                ItemStack pulled = inv.extractItem(slot, remaining, false);
                if (!pulled.isEmpty()) {
                    remaining -= pulled.getCount();
                    extracted.add(pulled);
                    changed = true;
                }
            }
            if (changed) {
                ref.wrapper().onContentsNbtUpdated();
            }
        }

        int total = count - remaining;
        return new ExtractResult(total, extracted,
                total > 0 ? "Extracted " + total + "x " + normalizedId + " from Sophisticated Backpack." : "Item not found in Sophisticated Backpacks.");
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
            IItemHandlerModifiable inv = ref.wrapper().getInventoryHandler();
            boolean changed = false;
            for (int slot = 0; slot < inv.getSlots() && !remaining.isEmpty(); slot++) {
                int before = remaining.getCount();
                remaining = inv.insertItem(slot, remaining, false);
                if (remaining.getCount() < before) {
                    changed = true;
                }
            }
            if (changed) {
                ref.wrapper().onContentsNbtUpdated();
            }
        }

        int inserted = initialCount - remaining.getCount();
        return new InsertResult(inserted, remaining,
                inserted > 0 ? "Inserted " + inserted + " items into Sophisticated Backpack." : "No space available in Sophisticated Backpacks.");
    }

    @Override
    @Nullable
    public Container primaryBackpackView(SyntheticPlayer player) {
        List<BackpackRef> backpacks = discoverBackpacks(player);
        if (backpacks.isEmpty()) {
            return null;
        }
        BackpackRef primary = backpacks.get(0);
        return new HandlerContainerView(player, primary.wrapper().getInventoryHandler(), primary.wrapper()::onContentsNbtUpdated);
    }

    @Override
    @Nullable
    public Container primaryBackpackUpgradeView(SyntheticPlayer player) {
        List<BackpackRef> backpacks = discoverBackpacks(player);
        if (backpacks.isEmpty()) {
            return null;
        }
        BackpackRef primary = backpacks.get(0);
        UpgradeHandler uh = primary.wrapper().getUpgradeHandler();
        if (uh == null || uh.getSlots() <= 0) {
            return null;
        }
        return new HandlerContainerView(player, uh, () -> {
            uh.saveInventory();
            primary.wrapper().onContentsNbtUpdated();
        });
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
            IItemHandlerModifiable inv = ref.wrapper().getInventoryHandler();
            totalSlots += inv.getSlots();
            for (int i = 0; i < inv.getSlots(); i++) {
                if (!inv.getStackInSlot(i).isEmpty()) {
                    usedSlots++;
                }
            }
            sources.add(ADAPTER_ID + ":" + ref.sourceLocation());
        }
        return new BackpackStats(backpacks.size(), usedSlots, totalSlots, sources);
    }

    // --- UpgradeUiProvider ---

    @Override
    public boolean supportsItem(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getItem() instanceof BackpackItem;
    }

    @Override
    public boolean supportsBlockEntity(BlockEntity blockEntity) {
        return blockEntity instanceof BackpackBlockEntity;
    }

    @Override
    public UpgradeUiSnapshot inspectUi(SyntheticPlayer player, UpgradeUiTarget target) {
        IBackpackWrapper wrapper = resolveWrapper(target);
        if (wrapper == null) {
            return new UpgradeUiSnapshot(false, ADAPTER_ID, "Sophisticated Backpack", Map.of(),
                    "Target does not expose a Sophisticated Backpack wrapper.");
        }
        List<Map<String, Object>> upgrades = describeUpgrades(wrapper.getUpgradeHandler());
        Map<String, Object> controls = new LinkedHashMap<>();
        controls.put("upgrade_slot_count", wrapper.getUpgradeHandler().getSlots());
        controls.put("upgrades", upgrades);
        return new UpgradeUiSnapshot(true, ADAPTER_ID, wrapper.getDisplayName().getString(), controls,
                "Inspected " + upgrades.size() + " installed upgrades.");
    }

    @Override
    public UpgradeUiActionResult applyUiAction(
            SyntheticPlayer player,
            UpgradeUiTarget target,
            String action,
            Map<String, Object> params
    ) {
        IBackpackWrapper wrapper = resolveWrapper(target);
        if (wrapper == null) {
            return new UpgradeUiActionResult(false, "backpack_not_found",
                    "Target does not expose a Sophisticated Backpack wrapper.", Map.of());
        }
        AdapterRegistry.CallResult res = applyUpgradeAction(wrapper, action, params);
        return new UpgradeUiActionResult(res.ok(), res.code(), res.message(), res.data());
    }

    // --- Generic Adapter RPC (POST /adapters/call) ---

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
                IItemHandlerModifiable inv = ref.wrapper().getInventoryHandler();
                int used = 0;
                for (int i = 0; i < inv.getSlots(); i++) {
                    if (!inv.getStackInSlot(i).isEmpty()) {
                        used++;
                    }
                }
                UpgradeHandler uh = ref.wrapper().getUpgradeHandler();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("source_location", ref.sourceLocation());
                row.put("item_id", BuiltInRegistries.ITEM.getKey(ref.stack().getItem()).toString());
                row.put("display_name", ref.stack().getHoverName().getString());
                row.put("slot_count", inv.getSlots());
                row.put("used_slots", used);
                row.put("upgrade_slot_count", uh.getSlots());
                row.put("upgrades_count", uh.getSlotWrappers().size());
                rows.add(row);
            }
            return AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                    "Found " + rows.size() + " Sophisticated Backpacks.", Map.of("backpacks", rows));
        }

        BackpackRef selected = selectBackpack(backpacks, params);
        if (selected == null) {
            return AdapterRegistry.CallResult.failure("backpack_not_found",
                    "No matching Sophisticated Backpack found in inventory or Curios slots.", ADAPTER_ID, normalizedAction);
        }

        if ("inspect_contents".equals(normalizedAction)) {
            IItemHandlerModifiable inv = selected.wrapper().getInventoryHandler();
            List<Map<String, Object>> items = new ArrayList<>();
            for (int slot = 0; slot < inv.getSlots(); slot++) {
                ItemStack s = inv.getStackInSlot(slot);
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
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("source_location", selected.sourceLocation());
            data.put("slot_count", inv.getSlots());
            data.put("items", items);
            return AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                    "Inspected " + items.size() + " occupied slots.", data);
        }

        if ("insert".equals(normalizedAction) || "deposit".equals(normalizedAction)) {
            return BackpackTransferHelper.deposit(
                    ADAPTER_ID,
                    normalizedAction,
                    companion,
                    selected.sourceLocation(),
                    selected.stack(),
                    selected.wrapper().getInventoryHandler(),
                    selected.wrapper()::onContentsNbtUpdated,
                    params
            );
        }

        if ("extract".equals(normalizedAction) || "withdraw".equals(normalizedAction)) {
            return BackpackTransferHelper.withdraw(
                    ADAPTER_ID,
                    normalizedAction,
                    companion,
                    selected.sourceLocation(),
                    selected.wrapper().getInventoryHandler(),
                    selected.wrapper()::onContentsNbtUpdated,
                    params
            );
        }

        if ("install_upgrade".equals(normalizedAction)) {
            Inventory inv = companion.getInventory();
            Integer invSlot = asInt(params.get("inventory_slot"));
            String itemId = asString(params.get("item_id"));
            if (invSlot == null && itemId != null && !itemId.isBlank()) {
                String normItem = normalizeItemId(itemId);
                for (int i = 0; i < inv.items.size(); i++) {
                    ItemStack s = inv.items.get(i);
                    if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(normItem)) {
                        invSlot = i;
                        break;
                    }
                }
            }
            if (invSlot == null || invSlot < 0 || invSlot >= inv.items.size()) {
                return AdapterRegistry.CallResult.failure("item_not_found",
                        "Provide a valid inventory_slot or item_id present in Muse's inventory.", ADAPTER_ID, normalizedAction);
            }
            ItemStack candidate = inv.items.get(invSlot);
            if (candidate.isEmpty()) {
                return AdapterRegistry.CallResult.failure("empty_slot",
                        "Inventory slot " + invSlot + " is empty.", ADAPTER_ID, normalizedAction);
            }
            UpgradeHandler uh = selected.wrapper().getUpgradeHandler();
            Integer targetSlot = asInt(params.get("upgrade_slot"));
            int installedSlot = -1;
            ItemStack one = candidate.copyWithCount(1);
            int start = targetSlot != null ? targetSlot : 0;
            int end = targetSlot != null ? targetSlot + 1 : uh.getSlots();
            for (int u = start; u < end && u >= 0 && u < uh.getSlots(); u++) {
                if (!uh.isItemValid(u, one)) {
                    continue;
                }
                ItemStack remainder = uh.insertItem(u, one, false);
                if (remainder.isEmpty()) {
                    installedSlot = u;
                    break;
                }
            }
            if (installedSlot < 0) {
                return AdapterRegistry.CallResult.failure("cannot_install_upgrade",
                        "Item '" + BuiltInRegistries.ITEM.getKey(one.getItem()) + "' could not be installed in backpack upgrade slots.",
                        ADAPTER_ID, normalizedAction);
            }
            String installedId = BuiltInRegistries.ITEM.getKey(candidate.getItem()).toString();
            candidate.shrink(1);
            if (candidate.isEmpty()) {
                inv.items.set(invSlot, ItemStack.EMPTY);
            }
            inv.setChanged();
            uh.saveInventory();
            selected.wrapper().onContentsNbtUpdated();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("source_location", selected.sourceLocation());
            data.put("upgrade_slot", installedSlot);
            data.put("item_id", installedId);
            return AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                    "Installed " + installedId + " into upgrade slot " + installedSlot + ".", data);
        }

        if ("remove_upgrade".equals(normalizedAction)) {
            Integer upgradeSlot = asInt(params.get("upgrade_slot"));
            if (upgradeSlot == null) {
                return AdapterRegistry.CallResult.failure("invalid_params",
                        "upgrade_slot is required for remove_upgrade.", ADAPTER_ID, normalizedAction);
            }
            UpgradeHandler uh = selected.wrapper().getUpgradeHandler();
            if (upgradeSlot < 0 || upgradeSlot >= uh.getSlots()) {
                return AdapterRegistry.CallResult.failure("invalid_slot",
                        "upgrade_slot must be between 0 and " + (uh.getSlots() - 1) + ".", ADAPTER_ID, normalizedAction);
            }
            Inventory inv = companion.getInventory();
            Integer targetSlot = asInt(params.get("target_slot"));
            if (targetSlot != null && (targetSlot < 0 || targetSlot >= inv.items.size())) {
                return AdapterRegistry.CallResult.failure("invalid_slot",
                        "target_slot must be between 0 and " + (inv.items.size() - 1) + ".", ADAPTER_ID, normalizedAction);
            }
            ItemStack existing = uh.getStackInSlot(upgradeSlot);
            if (existing.isEmpty()) {
                return AdapterRegistry.CallResult.failure("upgrade_not_found",
                        "No upgrade installed in slot " + upgradeSlot + ".", ADAPTER_ID, normalizedAction);
            }
            ItemStack pulled = uh.extractItem(upgradeSlot, 1, false);
            if (pulled.isEmpty()) {
                return AdapterRegistry.CallResult.failure("cannot_remove_upgrade",
                        "Upgrade in slot " + upgradeSlot + " could not be extracted.", ADAPTER_ID, normalizedAction);
            }
            String removedId = BuiltInRegistries.ITEM.getKey(pulled.getItem()).toString();
            ItemStack leftover = BackpackTransferHelper.insertIntoInventory(inv, pulled, targetSlot);
            if (!leftover.isEmpty()) {
                uh.insertItem(upgradeSlot, leftover, false);
                return AdapterRegistry.CallResult.failure("inventory_full",
                        "No space available in Muse's inventory for " + removedId + ".", ADAPTER_ID, normalizedAction);
            }
            inv.setChanged();
            uh.saveInventory();
            selected.wrapper().onContentsNbtUpdated();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("source_location", selected.sourceLocation());
            data.put("upgrade_slot", upgradeSlot);
            data.put("item_id", removedId);
            return AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                    "Removed " + removedId + " from upgrade slot " + upgradeSlot + ".", data);
        }

        return applyUpgradeAction(selected.wrapper(), normalizedAction, params);
    }

    private AdapterRegistry.CallResult applyUpgradeAction(
            IBackpackWrapper wrapper,
            String action,
            Map<String, Object> params
    ) {
        UpgradeHandler uh = wrapper.getUpgradeHandler();
        return switch (action) {
            case "list_upgrades" -> {
                List<Map<String, Object>> upgrades = describeUpgrades(uh);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("upgrade_slot_count", uh.getSlots());
                data.put("upgrades", upgrades);
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, action,
                        "Listed " + upgrades.size() + " installed upgrades.", data);
            }
            case "toggle_upgrade" -> {
                Integer upgradeSlot = asInt(params.get("upgrade_slot"));
                if (upgradeSlot == null) {
                    yield AdapterRegistry.CallResult.failure("invalid_params",
                            "upgrade_slot is required for toggle_upgrade.", ADAPTER_ID, action);
                }
                IUpgradeWrapper upgradeWrapper = uh.getSlotWrappers().get(upgradeSlot);
                if (upgradeWrapper == null) {
                    yield AdapterRegistry.CallResult.failure("upgrade_not_found",
                            "No upgrade installed in slot " + upgradeSlot + ".", ADAPTER_ID, action);
                }
                if (!upgradeWrapper.canBeDisabled()) {
                    yield AdapterRegistry.CallResult.failure("upgrade_not_toggleable",
                            "Upgrade in slot " + upgradeSlot + " cannot be disabled.", ADAPTER_ID, action);
                }
                Boolean explicit = asBoolean(params.get("enabled"));
                boolean next = explicit != null ? explicit : !upgradeWrapper.isEnabled();
                upgradeWrapper.setEnabled(next);
                uh.saveInventory();
                wrapper.onContentsNbtUpdated();
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("upgrade_slot", upgradeSlot);
                data.put("enabled", upgradeWrapper.isEnabled());
                data.put("upgrade_item_id", BuiltInRegistries.ITEM.getKey(upgradeWrapper.getUpgradeStack().getItem()).toString());
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, action,
                        "Set upgrade slot " + upgradeSlot + " enabled=" + upgradeWrapper.isEnabled() + ".", data);
            }
            case "set_filter" -> {
                Integer upgradeSlot = asInt(params.get("upgrade_slot"));
                if (upgradeSlot == null) {
                    yield AdapterRegistry.CallResult.failure("invalid_params",
                            "upgrade_slot is required for set_filter.", ADAPTER_ID, action);
                }
                IUpgradeWrapper upgradeWrapper = uh.getSlotWrappers().get(upgradeSlot);
                if (!(upgradeWrapper instanceof IFilteredUpgrade filtered)) {
                    yield AdapterRegistry.CallResult.failure("upgrade_not_filterable",
                            "Upgrade in slot " + upgradeSlot + " does not expose a FilterLogic.", ADAPTER_ID, action);
                }
                FilterLogic filter = filtered.getFilterLogic();
                Boolean allowList = asBoolean(params.get("allow_list"));
                if (allowList != null) {
                    filter.setAllowList(allowList);
                }
                Boolean matchDurability = asBoolean(params.get("match_durability"));
                if (matchDurability != null) {
                    filter.setMatchDurability(matchDurability);
                }
                Boolean matchComponents = asBoolean(params.get("match_components"));
                if (matchComponents != null) {
                    filter.setMatchComponents(matchComponents);
                }
                List<String> items = asStringList(params.get("items"));
                if (items != null) {
                    var handler = filter.getFilterHandler();
                    for (int i = 0; i < handler.getSlots(); i++) {
                        if (i < items.size()) {
                            String itemId = normalizeItemId(items.get(i));
                            ResourceLocation rl = ResourceLocation.tryParse(itemId);
                            if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
                                Item item = BuiltInRegistries.ITEM.get(rl);
                                handler.setStackInSlot(i, new ItemStack(item));
                            } else {
                                handler.setStackInSlot(i, ItemStack.EMPTY);
                            }
                        } else {
                            handler.setStackInSlot(i, ItemStack.EMPTY);
                        }
                    }
                }
                List<String> tags = asStringList(params.get("tags"));
                if (tags != null) {
                    Set<TagKey<Item>> existing = new LinkedHashSet<>(filter.getTagKeys());
                    for (TagKey<Item> tag : existing) {
                        filter.removeTagName(tag);
                    }
                    for (String rawTag : tags) {
                        String cleaned = rawTag.startsWith("#") ? rawTag.substring(1) : rawTag;
                        ResourceLocation rl = ResourceLocation.tryParse(cleaned.trim().toLowerCase(Locale.ROOT));
                        if (rl != null) {
                            filter.addTag(TagKey.create(Registries.ITEM, rl));
                        }
                    }
                }
                uh.saveInventory();
                wrapper.onContentsNbtUpdated();
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, action,
                        "Updated filter configuration for upgrade slot " + upgradeSlot + ".",
                        describeFilter(filter));
            }
            case "configure_feeding" -> {
                Integer upgradeSlot = asInt(params.get("upgrade_slot"));
                if (upgradeSlot == null) {
                    yield AdapterRegistry.CallResult.failure("invalid_params",
                            "upgrade_slot is required for configure_feeding.", ADAPTER_ID, action);
                }
                IUpgradeWrapper upgradeWrapper = uh.getSlotWrappers().get(upgradeSlot);
                if (!(upgradeWrapper instanceof FeedingUpgradeWrapper feeding)) {
                    yield AdapterRegistry.CallResult.failure("upgrade_not_feeding",
                            "Upgrade in slot " + upgradeSlot + " is not a feeding upgrade.", ADAPTER_ID, action);
                }
                String rawHunger = asString(params.get("feed_at_hunger_level"));
                if (rawHunger != null && !rawHunger.isBlank()) {
                    HungerLevel parsed = switch (rawHunger.trim().toLowerCase(Locale.ROOT)) {
                        case "any" -> HungerLevel.ANY;
                        case "half" -> HungerLevel.HALF;
                        case "full" -> HungerLevel.FULL;
                        default -> null;
                    };
                    if (parsed == null) {
                        yield AdapterRegistry.CallResult.failure("invalid_params",
                                "feed_at_hunger_level must be one of: any, half, full.", ADAPTER_ID, action);
                    }
                    feeding.setFeedAtHungerLevel(parsed);
                }
                Boolean feedWhenHurt = asBoolean(params.get("feed_immediately_when_hurt"));
                if (feedWhenHurt != null) {
                    feeding.setFeedImmediatelyWhenHurt(feedWhenHurt);
                }
                uh.saveInventory();
                wrapper.onContentsNbtUpdated();
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("upgrade_slot", upgradeSlot);
                data.put("feed_at_hunger_level", feeding.getFeedAtHungerLevel().getSerializedName());
                data.put("feed_immediately_when_hurt", feeding.shouldFeedImmediatelyWhenHurt());
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, action,
                        "Updated feeding configuration for upgrade slot " + upgradeSlot + ".", data);
            }
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private List<BackpackRef> discoverBackpacks(SyntheticPlayer player) {
        List<BackpackRef> out = new ArrayList<>();
        // Prefer Curios-worn backpacks first
        AdapterRegistry reg = this.adapterRegistry;
        if (reg != null && reg.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry entry : reg.listCurioSlots(player)) {
                if (entry.cosmetic() || !(entry.stack().getItem() instanceof BackpackItem)) {
                    continue;
                }
                IBackpackWrapper wrapper = BackpackWrapper.fromStack(entry.stack());
                out.add(new BackpackRef("curio:" + entry.slotType() + ":" + entry.slotIndex(), entry.stack(), wrapper));
            }
        }
        // Chest armor slot (Sophisticated Backpacks can be worn in chest slot)
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        if (!chest.isEmpty() && chest.getItem() instanceof BackpackItem) {
            out.add(new BackpackRef("armor:chest", chest, BackpackWrapper.fromStack(chest)));
        }
        // Offhand
        ItemStack offhand = player.getOffhandItem();
        if (!offhand.isEmpty() && offhand.getItem() instanceof BackpackItem) {
            out.add(new BackpackRef("offhand:0", offhand, BackpackWrapper.fromStack(offhand)));
        }
        // Main inventory (0..35)
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (!stack.isEmpty() && stack.getItem() instanceof BackpackItem) {
                out.add(new BackpackRef("inventory:" + i, stack, BackpackWrapper.fromStack(stack)));
            }
        }
        return out;
    }

    @Nullable
    private static BackpackRef selectBackpack(List<BackpackRef> backpacks, Map<String, Object> params) {
        if (backpacks.isEmpty()) {
            return null;
        }
        String loc = asString(params.get("source_location"));
        if (loc != null && !loc.isBlank()) {
            for (BackpackRef ref : backpacks) {
                if (ref.sourceLocation().equalsIgnoreCase(loc)) {
                    return ref;
                }
            }
            return null;
        }
        Integer idx = asInt(params.get("backpack_index"));
        if (idx != null) {
            if (idx < 0 || idx >= backpacks.size()) {
                return null;
            }
            return backpacks.get(idx);
        }
        return backpacks.get(0);
    }

    @Nullable
    private static IBackpackWrapper resolveWrapper(UpgradeUiTarget target) {
        if (target.itemStack() != null && target.itemStack().getItem() instanceof BackpackItem) {
            return BackpackWrapper.fromStack(target.itemStack());
        }
        if (target.blockEntity() instanceof BackpackBlockEntity bbe) {
            return bbe.getBackpackWrapper();
        }
        return null;
    }

    private static List<Map<String, Object>> describeUpgrades(UpgradeHandler uh) {
        List<Map<String, Object>> upgrades = new ArrayList<>();
        for (Map.Entry<Integer, IUpgradeWrapper> entry : uh.getSlotWrappers().entrySet()) {
            IUpgradeWrapper uw = entry.getValue();
            ItemStack upgradeStack = uw.getUpgradeStack();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("upgrade_slot", entry.getKey());
            row.put("item_id", BuiltInRegistries.ITEM.getKey(upgradeStack.getItem()).toString());
            row.put("display_name", upgradeStack.getHoverName().getString());
            row.put("enabled", uw.isEnabled());
            row.put("can_be_disabled", uw.canBeDisabled());
            if (uw instanceof IFilteredUpgrade filtered) {
                row.put("filtered", true);
                row.put("filter", describeFilter(filtered.getFilterLogic()));
            } else {
                row.put("filtered", false);
            }
            if (uw instanceof FeedingUpgradeWrapper feeding) {
                Map<String, Object> feedingCfg = new LinkedHashMap<>();
                feedingCfg.put("feed_at_hunger_level", feeding.getFeedAtHungerLevel().getSerializedName());
                feedingCfg.put("feed_immediately_when_hurt", feeding.shouldFeedImmediatelyWhenHurt());
                row.put("feeding", feedingCfg);
            }
            upgrades.add(row);
        }
        return upgrades;
    }

    private static Map<String, Object> describeFilter(FilterLogic filter) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("allow_list", filter.isAllowList());
        map.put("match_durability", filter.shouldMatchDurability());
        map.put("match_components", filter.shouldMatchComponents());
        List<String> items = new ArrayList<>();
        var handler = filter.getFilterHandler();
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack s = handler.getStackInSlot(i);
            if (!s.isEmpty()) {
                items.add(BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
            }
        }
        List<String> tags = new ArrayList<>();
        for (TagKey<Item> tag : filter.getTagKeys()) {
            tags.add("#" + tag.location());
        }
        map.put("items", items);
        map.put("tags", tags);
        return map;
    }

    private static String normalizeItemId(String raw) {
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    @Nullable
    private static String asString(@Nullable Object raw) {
        return raw instanceof String s ? s.trim() : null;
    }

    @Nullable
    private static Integer asInt(@Nullable Object raw) {
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    @Nullable
    private static Boolean asBoolean(@Nullable Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            if ("true".equalsIgnoreCase(s.trim())) {
                return true;
            }
            if ("false".equalsIgnoreCase(s.trim())) {
                return false;
            }
        }
        return null;
    }

    @Nullable
    private static List<String> asStringList(@Nullable Object raw) {
        if (!(raw instanceof List<?> list)) {
            return null;
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof String s && !s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    private record BackpackRef(String sourceLocation, ItemStack stack, IBackpackWrapper wrapper) {
    }

    /**
     * Live vanilla {@link Container} view backed directly by a backpack's {@link IItemHandlerModifiable}.
     */
    static final class HandlerContainerView implements Container {

        private final SyntheticPlayer companion;
        private final IItemHandlerModifiable handler;
        private final Runnable onChanged;

        HandlerContainerView(SyntheticPlayer companion, IItemHandlerModifiable handler, Runnable onChanged) {
            this.companion = companion;
            this.handler = handler;
            this.onChanged = onChanged;
        }

        @Override
        public int getContainerSize() {
            return handler.getSlots();
        }

        @Override
        public boolean isEmpty() {
            for (int i = 0; i < handler.getSlots(); i++) {
                if (!handler.getStackInSlot(i).isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            if (slot < 0 || slot >= handler.getSlots()) {
                return ItemStack.EMPTY;
            }
            return handler.getStackInSlot(slot);
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            if (slot < 0 || slot >= handler.getSlots() || amount <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack extracted = handler.extractItem(slot, amount, false);
            if (!extracted.isEmpty()) {
                setChanged();
            }
            return extracted;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            if (slot < 0 || slot >= handler.getSlots()) {
                return ItemStack.EMPTY;
            }
            ItemStack existing = handler.getStackInSlot(slot).copy();
            handler.setStackInSlot(slot, ItemStack.EMPTY);
            return existing;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            if (slot < 0 || slot >= handler.getSlots()) {
                return;
            }
            handler.setStackInSlot(slot, stack);
            setChanged();
        }

        @Override
        public void setChanged() {
            onChanged.run();
        }

        @Override
        public boolean stillValid(Player viewer) {
            return !companion.isRemoved()
                    && !companion.hasDisconnected()
                    && companion.isAlive()
                    && viewer.level() == companion.level()
                    && viewer.distanceToSqr(companion) <= 64.0;
        }

        @Override
        public void clearContent() {
            for (int i = 0; i < handler.getSlots(); i++) {
                handler.setStackInSlot(i, ItemStack.EMPTY);
            }
            setChanged();
        }
    }
}
