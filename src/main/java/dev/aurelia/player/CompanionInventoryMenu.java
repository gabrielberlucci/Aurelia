package dev.aurelia.player;

import dev.aurelia.adapter.MuseModAdapter;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Tabbed {@link AbstractContainerMenu} for inspecting and exchanging items with Muse.
 * Tabs are switched server-side via {@link #clickMenuButton(Player, int)}:
 * <ul>
 *   <li>{@link CompanionTab#INVENTORY}: Main inventory (27), explicitly separated Hotbar (9) and Offhand (1)</li>
 *   <li>{@link CompanionTab#ARMOR}: Helmet, Chestplate, Leggings, Boots, and Offhand</li>
 *   <li>{@link CompanionTab#BACKPACK}: Live writable view of the primary backpack (paginated, up to 54 slots per page)</li>
 *   <li>{@link CompanionTab#CURIOS}: Dynamic read-only view of all real Curios slots in the modpack (paginated)</li>
 * </ul>
 */
public final class CompanionInventoryMenu extends AbstractContainerMenu {

    public enum CompanionTab {
        INVENTORY(0),
        ARMOR(1),
        BACKPACK(2),
        CURIOS(3);

        private final int buttonId;

        CompanionTab(int buttonId) {
            this.buttonId = buttonId;
        }

        public int buttonId() {
            return buttonId;
        }

        public static CompanionTab byButtonId(int id) {
            for (CompanionTab tab : values()) {
                if (tab.buttonId == id) {
                    return tab;
                }
            }
            return INVENTORY;
        }
    }

    @FunctionalInterface
    public interface TabSwitchCallback {
        void openTab(Player viewer, CompanionTab tab, int page);
    }

    public static final int BUTTON_PREV_PAGE = 10;
    public static final int BUTTON_NEXT_PAGE = 11;

    public static final int INVENTORY_MAIN_SLOTS = 27;
    public static final int HOTBAR_SLOTS = 9;
    public static final int OFFHAND_SLOT_COUNT = 1;
    public static final int ARMOR_SLOT_COUNT = 4;
    public static final int BACKPACK_PAGE_SIZE = 54;
    public static final int CURIOS_COLS = 6;
    public static final int CURIOS_ROWS = 3;
    public static final int CURIOS_PAGE_SIZE = CURIOS_COLS * CURIOS_ROWS;

    public static final int GUI_WIDTH = 176;
    public static final int GUI_HEIGHT = 222;

    private static final EquipmentSlot[] ARMOR_SLOTS = new EquipmentSlot[]{
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET
    };

    private final @Nullable SyntheticPlayer companion;
    private final CompanionTab tab;
    private final int page;
    private final int totalPages;
    private final boolean hasBackpack;
    private final boolean hasCurios;
    private final List<String> curioSlotLabels;
    private final @Nullable TabSwitchCallback tabSwitchCallback;
    private final int companionSlotCount;
    private final int backpackUpgradeSlotCount;

    /**
     * Client-side constructor invoked by {@code IMenuTypeExtension}.
     */
    public static CompanionInventoryMenu fromNetwork(int containerId, Inventory viewerInventory, RegistryFriendlyByteBuf buf) {
        CompanionTab tab = CompanionTab.byButtonId(buf.readVarInt());
        int page = buf.readVarInt();
        int totalPages = buf.readVarInt();
        boolean hasBackpack = buf.readBoolean();
        boolean hasCurios = buf.readBoolean();
        int slotCount = buf.readVarInt();
        int upgradeSlotCount = buf.readVarInt();
        int labelCount = buf.readVarInt();
        List<String> labels = new ArrayList<>(labelCount);
        for (int i = 0; i < labelCount; i++) {
            labels.add(buf.readUtf(64));
        }
        return new CompanionInventoryMenu(containerId, viewerInventory, tab, page, totalPages, hasBackpack, hasCurios, slotCount, upgradeSlotCount, labels);
    }

    /**
     * Writes the exact dynamic metadata into the opening packet buffer.
     */
    public static void writeOpenData(
            RegistryFriendlyByteBuf buf,
            CompanionTab tab,
            int page,
            int totalPages,
            boolean hasBackpack,
            boolean hasCurios,
            int activeSlotCount,
            int upgradeSlotCount,
            List<String> curioSlotLabels
    ) {
        buf.writeVarInt(tab.buttonId());
        buf.writeVarInt(page);
        buf.writeVarInt(totalPages);
        buf.writeBoolean(hasBackpack);
        buf.writeBoolean(hasCurios);
        buf.writeVarInt(activeSlotCount);
        buf.writeVarInt(upgradeSlotCount);
        buf.writeVarInt(curioSlotLabels.size());
        for (String label : curioSlotLabels) {
            buf.writeUtf(label, 64);
        }
    }

    /**
     * Client-side constructor mirroring the exact slot layout built on the server.
     */
    private CompanionInventoryMenu(
            int containerId,
            Inventory viewerInventory,
            CompanionTab tab,
            int page,
            int totalPages,
            boolean hasBackpack,
            boolean hasCurios,
            int activeSlotCount,
            int upgradeSlotCount,
            List<String> curioSlotLabels
    ) {
        super(AureliaMenus.COMPANION_INVENTORY.get(), containerId);
        this.companion = null;
        this.tab = tab;
        this.page = page;
        this.totalPages = Math.max(1, totalPages);
        this.hasBackpack = hasBackpack;
        this.hasCurios = hasCurios;
        this.curioSlotLabels = Collections.unmodifiableList(curioSlotLabels);
        this.tabSwitchCallback = null;
        this.backpackUpgradeSlotCount = Math.max(0, upgradeSlotCount);

        Container dummy = new SimpleContainer(Math.max(1, activeSlotCount));
        Container dummyUpgrades = this.backpackUpgradeSlotCount > 0 ? new SimpleContainer(this.backpackUpgradeSlotCount) : null;
        this.companionSlotCount = buildCompanionSlots(dummy, dummyUpgrades, tab, activeSlotCount, false, false);
        addViewerInventorySlots(viewerInventory);
    }

    /**
     * Server-side constructor.
     */
    public CompanionInventoryMenu(
            int containerId,
            Inventory viewerInventory,
            SyntheticPlayer companion,
            CompanionTab tab,
            int page,
            int totalPages,
            @Nullable Container backpackContainer,
            @Nullable Container backpackUpgradeContainer,
            List<MuseModAdapter.CurioSlotEntry> curioEntries,
            boolean hasBackpack,
            boolean hasCurios,
            @Nullable TabSwitchCallback tabSwitchCallback
    ) {
        super(AureliaMenus.COMPANION_INVENTORY.get(), containerId);
        this.companion = companion;
        this.tab = tab;
        this.totalPages = Math.max(1, totalPages);
        this.page = Math.max(0, Math.min(page, this.totalPages - 1));
        this.hasBackpack = hasBackpack;
        this.hasCurios = hasCurios;
        this.tabSwitchCallback = tabSwitchCallback;

        List<String> labels = new ArrayList<>();
        Container backing;
        int activeSlotCount;
        boolean readOnly = false;

        switch (tab) {
            case ARMOR -> {
                backing = new CompanionArmorView(companion);
                activeSlotCount = ARMOR_SLOT_COUNT + OFFHAND_SLOT_COUNT;
            }
            case BACKPACK -> {
                if (backpackContainer != null) {
                    int start = this.page * BACKPACK_PAGE_SIZE;
                    int size = Math.max(0, Math.min(BACKPACK_PAGE_SIZE, backpackContainer.getContainerSize() - start));
                    backing = new PagedContainerView(backpackContainer, start, size);
                    activeSlotCount = size;
                } else {
                    backing = new SimpleContainer(0);
                    activeSlotCount = 0;
                }
            }
            case CURIOS -> {
                int start = this.page * CURIOS_PAGE_SIZE;
                int size = Math.max(0, Math.min(CURIOS_PAGE_SIZE, curioEntries.size() - start));
                List<MuseModAdapter.CurioSlotEntry> pageEntries = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    MuseModAdapter.CurioSlotEntry entry = curioEntries.get(start + i);
                    pageEntries.add(entry);
                    String prefix = entry.cosmetic() ? "cos:" : "";
                    labels.add(prefix + entry.slotType() + "[" + entry.slotIndex() + "]");
                }
                backing = new LiveCuriosView(companion, pageEntries);
                activeSlotCount = size;
            }
            case INVENTORY -> {
                backing = new CompanionMainInventoryView(companion);
                activeSlotCount = INVENTORY_MAIN_SLOTS + HOTBAR_SLOTS + OFFHAND_SLOT_COUNT;
            }
            default -> {
                backing = new SimpleContainer(0);
                activeSlotCount = 0;
            }
        }

        this.curioSlotLabels = Collections.unmodifiableList(labels);
        Container upgradesForTab = (tab == CompanionTab.BACKPACK) ? backpackUpgradeContainer : null;
        this.backpackUpgradeSlotCount = upgradesForTab != null ? upgradesForTab.getContainerSize() : 0;
        this.companionSlotCount = buildCompanionSlots(backing, upgradesForTab, tab, activeSlotCount, readOnly, true);
        addViewerInventorySlots(viewerInventory);
    }

    private int buildCompanionSlots(
            Container backing,
            @Nullable Container upgrades,
            CompanionTab activeTab,
            int activeSlotCount,
            boolean readOnly,
            boolean enforceArmorFilter
    ) {
        switch (activeTab) {
            case INVENTORY -> {
                // Main inventory: 3x9 (slots 0..26 in backing -> items 9..35)
                for (int row = 0; row < 3; row++) {
                    for (int col = 0; col < 9; col++) {
                        int idx = row * 9 + col;
                        this.addSlot(new Slot(backing, idx, 8 + col * 18, 28 + row * 18));
                    }
                }
                // Explicit separated Hotbar: 1x9 (slots 27..35 in backing -> items 0..8)
                for (int col = 0; col < 9; col++) {
                    int idx = INVENTORY_MAIN_SLOTS + col;
                    this.addSlot(new Slot(backing, idx, 8 + col * 18, 96));
                }
                // Explicit separated Offhand: 1 slot (slot 36 in backing -> offhand 0)
                this.addSlot(new Slot(backing, INVENTORY_MAIN_SLOTS + HOTBAR_SLOTS, 152, 117));
                return INVENTORY_MAIN_SLOTS + HOTBAR_SLOTS + OFFHAND_SLOT_COUNT;
            }
            case ARMOR -> {
                for (int i = 0; i < ARMOR_SLOT_COUNT; i++) {
                    EquipmentSlot expected = ARMOR_SLOTS[i];
                    int x = 12 + i * 32;
                    int y = 52;
                    this.addSlot(new Slot(backing, i, x, y) {
                        @Override
                        public int getMaxStackSize() {
                            return 1;
                        }

                        @Override
                        public boolean mayPlace(ItemStack stack) {
                            return !enforceArmorFilter || companion == null || companion.getEquipmentSlotForItem(stack) == expected;
                        }
                    });
                }
                // Offhand slot on Armor tab
                this.addSlot(new Slot(backing, ARMOR_SLOT_COUNT, 148, 52));
                return ARMOR_SLOT_COUNT + OFFHAND_SLOT_COUNT;
            }
            case BACKPACK -> {
                int count = Math.min(activeSlotCount, BACKPACK_PAGE_SIZE);
                for (int i = 0; i < count; i++) {
                    int row = i / 9;
                    int col = i % 9;
                    this.addSlot(new Slot(backing, i, 8 + col * 18, 20 + row * 18));
                }
                int upCount = 0;
                if (upgrades != null) {
                    upCount = Math.min(upgrades.getContainerSize(), 6);
                    int panelW = 8 + upCount * 18;
                    int startX = (GUI_WIDTH - panelW) / 2 + 5;
                    int slotY = GUI_HEIGHT + 7;
                    for (int u = 0; u < upCount; u++) {
                        this.addSlot(new Slot(upgrades, u, startX + u * 18, slotY));
                    }
                }
                return count + upCount;
            }
            case CURIOS -> {
                int count = Math.min(activeSlotCount, CURIOS_PAGE_SIZE);
                for (int i = 0; i < count; i++) {
                    int row = i / CURIOS_COLS;
                    int col = i % CURIOS_COLS;
                    int x = 14 + col * 26;
                    int y = 24 + row * 32;
                    if (readOnly) {
                        this.addSlot(new ReadOnlySlot(backing, i, x, y));
                    } else {
                        this.addSlot(new Slot(backing, i, x, y) {
                            @Override
                            public int getMaxStackSize() {
                                return 1;
                            }

                            @Override
                            public boolean mayPlace(ItemStack stack) {
                                return backing.canPlaceItem(this.getSlotIndex(), stack);
                            }
                        });
                    }
                }
                return count;
            }
            default -> {
                return 0;
            }
        }
    }

    private void addViewerInventorySlots(Inventory viewerInventory) {
        // Player main inventory (27 slots)
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(viewerInventory, col + row * 9 + 9, 8 + col * 18, 140 + row * 18));
            }
        }
        // Player hotbar (9 slots)
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(viewerInventory, col, 8 + col * 18, 198));
        }
    }

    public CompanionTab tab() {
        return tab;
    }

    public int page() {
        return page;
    }

    public int totalPages() {
        return totalPages;
    }

    public boolean hasBackpack() {
        return hasBackpack;
    }

    public boolean hasCurios() {
        return hasCurios;
    }

    public List<String> curioSlotLabels() {
        return curioSlotLabels;
    }

    public int backpackUpgradeSlotCount() {
        return backpackUpgradeSlotCount;
    }

    @Override
    public boolean clickMenuButton(Player viewer, int id) {
        if (tabSwitchCallback == null || companion == null) {
            return false;
        }
        if (id >= 0 && id <= 3) {
            CompanionTab target = CompanionTab.byButtonId(id);
            if (target == CompanionTab.BACKPACK && !hasBackpack) {
                return false;
            }
            if (target != this.tab) {
                tabSwitchCallback.openTab(viewer, target, 0);
            }
            return true;
        }
        if (id == BUTTON_PREV_PAGE && this.page > 0) {
            tabSwitchCallback.openTab(viewer, this.tab, this.page - 1);
            return true;
        }
        if (id == BUTTON_NEXT_PAGE && this.page + 1 < this.totalPages) {
            tabSwitchCallback.openTab(viewer, this.tab, this.page + 1);
            return true;
        }
        return false;
    }

    @Override
    public boolean stillValid(Player viewer) {
        if (companion == null) {
            return true;
        }
        return !companion.isRemoved()
                && !companion.hasDisconnected()
                && companion.isAlive()
                && viewer.level() == companion.level()
                && viewer.distanceToSqr(companion) <= 64.0;
    }

    @Override
    public ItemStack quickMoveStack(Player viewer, int index) {
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem() || !slot.mayPickup(viewer)) {
            return ItemStack.EMPTY;
        }

        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();

        if (index < companionSlotCount) {
            if (!this.moveItemStackTo(stack, companionSlotCount, this.slots.size(), true)) {
                return ItemStack.EMPTY;
            }
        } else {
            if (!this.moveItemStackTo(stack, 0, companionSlotCount, false)) {
                return ItemStack.EMPTY;
            }
        }

        if (stack.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        return copy;
    }

    private static final class ReadOnlySlot extends Slot {
        private ReadOnlySlot(Container container, int slot, int x, int y) {
            super(container, slot, x, y);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return false;
        }

        @Override
        public boolean mayPickup(Player player) {
            return false;
        }
    }

    /**
     * Live read/write {@link Container} backed by Curios API via reflection so this menu
     * has no hard compile-time dependency on Curios.
     */
    private static final class LiveCuriosView implements Container {
        private final SyntheticPlayer companion;
        private final List<MuseModAdapter.CurioSlotEntry> entries;

        private LiveCuriosView(SyntheticPlayer companion, List<MuseModAdapter.CurioSlotEntry> entries) {
            this.companion = companion;
            this.entries = entries;
        }

        @Override
        public int getContainerSize() {
            return entries.size();
        }

        @Override
        public boolean isEmpty() {
            for (int i = 0; i < entries.size(); i++) {
                if (!getItem(i).isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        private @Nullable Object resolveDynamicStackHandler(MuseModAdapter.CurioSlotEntry entry) {
            try {
                Class<?> api = Class.forName("top.theillusivec4.curios.api.CuriosApi");
                Object optInv = api.getMethod("getCuriosInventory", net.minecraft.world.entity.LivingEntity.class)
                        .invoke(null, companion);
                if (!(optInv instanceof java.util.Optional<?> invOpt) || invOpt.isEmpty()) {
                    return null;
                }
                Object handler = invOpt.get();
                Object optSlot = handler.getClass().getMethod("getStacksHandler", String.class)
                        .invoke(handler, entry.slotType());
                if (!(optSlot instanceof java.util.Optional<?> slotOpt) || slotOpt.isEmpty()) {
                    return null;
                }
                Object stacksHandler = slotOpt.get();
                String methodName = entry.cosmetic() ? "getCosmeticStacks" : "getStacks";
                return stacksHandler.getClass().getMethod(methodName).invoke(stacksHandler);
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public ItemStack getItem(int slot) {
            if (slot < 0 || slot >= entries.size()) {
                return ItemStack.EMPTY;
            }
            MuseModAdapter.CurioSlotEntry entry = entries.get(slot);
            Object dynamic = resolveDynamicStackHandler(entry);
            if (dynamic == null) {
                return entry.stack();
            }
            try {
                Object res = dynamic.getClass().getMethod("getStackInSlot", int.class)
                        .invoke(dynamic, entry.slotIndex());
                return res instanceof ItemStack stack ? stack : ItemStack.EMPTY;
            } catch (Throwable ignored) {
                return ItemStack.EMPTY;
            }
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            ItemStack current = getItem(slot);
            if (current.isEmpty() || amount <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack split = current.copyWithCount(Math.min(amount, current.getCount()));
            ItemStack remainder = current.copy();
            remainder.shrink(split.getCount());
            setItem(slot, remainder.isEmpty() ? ItemStack.EMPTY : remainder);
            return split;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack current = getItem(slot);
            if (current.isEmpty()) {
                return ItemStack.EMPTY;
            }
            setItem(slot, ItemStack.EMPTY);
            return current;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            if (slot < 0 || slot >= entries.size()) {
                return;
            }
            MuseModAdapter.CurioSlotEntry entry = entries.get(slot);
            Object dynamic = resolveDynamicStackHandler(entry);
            if (dynamic == null) {
                return;
            }
            try {
                dynamic.getClass().getMethod("setStackInSlot", int.class, ItemStack.class)
                        .invoke(dynamic, entry.slotIndex(), stack);
            } catch (Throwable ignored) {
            }
        }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            if (stack.isEmpty() || slot < 0 || slot >= entries.size()) {
                return false;
            }
            MuseModAdapter.CurioSlotEntry entry = entries.get(slot);
            try {
                Class<?> api = Class.forName("top.theillusivec4.curios.api.CuriosApi");
                Class<?> ctxClass = Class.forName("top.theillusivec4.curios.api.SlotContext");
                Object ctx = ctxClass.getConstructor(
                        String.class,
                        net.minecraft.world.entity.LivingEntity.class,
                        int.class,
                        boolean.class,
                        boolean.class
                ).newInstance(entry.slotType(), companion, entry.slotIndex(), entry.cosmetic(), true);
                Object valid = api.getMethod("isStackValid", ctxClass, ItemStack.class).invoke(null, ctx, stack);
                return Boolean.TRUE.equals(valid);
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public void setChanged() {
        }

        @Override
        public boolean stillValid(Player viewer) {
            return true;
        }

        @Override
        public void clearContent() {
            for (int i = 0; i < entries.size(); i++) {
                setItem(i, ItemStack.EMPTY);
            }
        }
    }

    /**
     * Live view of main inventory (0..26 -> items 9..35), hotbar (27..35 -> items 0..8), offhand (36 -> offhand 0).
     */
    private static final class CompanionMainInventoryView implements Container {
        private final SyntheticPlayer companion;

        private CompanionMainInventoryView(SyntheticPlayer companion) {
            this.companion = companion;
        }

        @Override
        public int getContainerSize() {
            return INVENTORY_MAIN_SLOTS + HOTBAR_SLOTS + OFFHAND_SLOT_COUNT;
        }

        @Override
        public boolean isEmpty() {
            return companion.getInventory().isEmpty();
        }

        @Override
        public ItemStack getItem(int slot) {
            Inventory inv = companion.getInventory();
            if (slot >= 0 && slot < INVENTORY_MAIN_SLOTS) {
                return inv.items.get(slot + 9);
            }
            if (slot >= INVENTORY_MAIN_SLOTS && slot < INVENTORY_MAIN_SLOTS + HOTBAR_SLOTS) {
                return inv.items.get(slot - INVENTORY_MAIN_SLOTS);
            }
            if (slot == INVENTORY_MAIN_SLOTS + HOTBAR_SLOTS) {
                return inv.offhand.get(0);
            }
            return ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            ItemStack current = getItem(slot);
            if (current.isEmpty() || amount <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack split = current.split(amount);
            if (!split.isEmpty()) {
                setChanged();
            }
            return split;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack current = getItem(slot);
            if (current.isEmpty()) {
                return ItemStack.EMPTY;
            }
            setItemInternal(slot, ItemStack.EMPTY);
            return current;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            setItemInternal(slot, stack);
            setChanged();
        }

        private void setItemInternal(int slot, ItemStack stack) {
            Inventory inv = companion.getInventory();
            if (slot >= 0 && slot < INVENTORY_MAIN_SLOTS) {
                inv.items.set(slot + 9, stack);
            } else if (slot >= INVENTORY_MAIN_SLOTS && slot < INVENTORY_MAIN_SLOTS + HOTBAR_SLOTS) {
                inv.items.set(slot - INVENTORY_MAIN_SLOTS, stack);
            } else if (slot == INVENTORY_MAIN_SLOTS + HOTBAR_SLOTS) {
                inv.offhand.set(0, stack);
            }
        }

        @Override
        public void setChanged() {
            companion.getInventory().setChanged();
        }

        @Override
        public boolean stillValid(Player viewer) {
            return true;
        }

        @Override
        public void clearContent() {
            companion.getInventory().clearContent();
        }
    }

    /**
     * Live view of Armor (0..3 -> HEAD, CHEST, LEGS, FEET) and Offhand (4).
     */
    private static final class CompanionArmorView implements Container {
        private final SyntheticPlayer companion;

        private CompanionArmorView(SyntheticPlayer companion) {
            this.companion = companion;
        }

        @Override
        public int getContainerSize() {
            return ARMOR_SLOT_COUNT + OFFHAND_SLOT_COUNT;
        }

        @Override
        public boolean isEmpty() {
            return companion.getInventory().armor.stream().allMatch(ItemStack::isEmpty)
                    && companion.getInventory().offhand.get(0).isEmpty();
        }

        @Override
        public ItemStack getItem(int slot) {
            Inventory inv = companion.getInventory();
            if (slot >= 0 && slot < ARMOR_SLOT_COUNT) {
                return inv.armor.get(3 - slot);
            }
            if (slot == ARMOR_SLOT_COUNT) {
                return inv.offhand.get(0);
            }
            return ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            ItemStack current = getItem(slot);
            if (current.isEmpty() || amount <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack split = current.split(amount);
            if (!split.isEmpty()) {
                setChanged();
            }
            return split;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack current = getItem(slot);
            if (current.isEmpty()) {
                return ItemStack.EMPTY;
            }
            setItemInternal(slot, ItemStack.EMPTY);
            return current;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            setItemInternal(slot, stack);
            setChanged();
        }

        private void setItemInternal(int slot, ItemStack stack) {
            Inventory inv = companion.getInventory();
            if (slot >= 0 && slot < ARMOR_SLOT_COUNT) {
                inv.armor.set(3 - slot, stack);
            } else if (slot == ARMOR_SLOT_COUNT) {
                inv.offhand.set(0, stack);
            }
        }

        @Override
        public void setChanged() {
            companion.getInventory().setChanged();
        }

        @Override
        public boolean stillValid(Player viewer) {
            return true;
        }

        @Override
        public void clearContent() {
            Inventory inv = companion.getInventory();
            inv.armor.clear();
            inv.offhand.clear();
        }
    }

    /**
     * Offset window into a larger {@link Container} (used for paginated backpack access).
     */
    private static final class PagedContainerView implements Container {
        private final Container delegate;
        private final int offset;
        private final int size;

        private PagedContainerView(Container delegate, int offset, int size) {
            this.delegate = delegate;
            this.offset = offset;
            this.size = size;
        }

        @Override
        public int getContainerSize() {
            return size;
        }

        @Override
        public boolean isEmpty() {
            for (int i = 0; i < size; i++) {
                if (!getItem(i).isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            return (slot >= 0 && slot < size) ? delegate.getItem(offset + slot) : ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            return (slot >= 0 && slot < size) ? delegate.removeItem(offset + slot, amount) : ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            return (slot >= 0 && slot < size) ? delegate.removeItemNoUpdate(offset + slot) : ItemStack.EMPTY;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            if (slot >= 0 && slot < size) {
                delegate.setItem(offset + slot, stack);
            }
        }

        @Override
        public void setChanged() {
            delegate.setChanged();
        }

        @Override
        public boolean stillValid(Player viewer) {
            return delegate.stillValid(viewer);
        }

        @Override
        public void clearContent() {
            for (int i = 0; i < size; i++) {
                delegate.setItem(offset + i, ItemStack.EMPTY);
            }
        }
    }
}
