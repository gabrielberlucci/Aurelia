package dev.aurelia.player;

import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Server-backed {@link AbstractContainerMenu} opened when a player right-clicks Muse.
 * Uses vanilla {@link MenuType#GENERIC_9x5} when no backpack is accessible, and upgrades cleanly
 * to vanilla {@link MenuType#GENERIC_9x6} when a carried or Curios-equipped backpack is detected
 * (preserving full compatibility with unmodded clients):
 * <ul>
 *   <li>Row 0 (slots 0-3): Armor (Helmet, Chestplate, Leggings, Boots), Slot 4: Offhand, Slots 5-8: Locked spacers</li>
 *   <li>Rows 1-3 (slots 9-35): Muse's main inventory</li>
 *   <li>Row 4 (slots 36-44): Muse's hotbar</li>
 *   <li>Row 5 (slots 45-53, when backpack accessible): Live view of the first 9 slots of Muse's primary backpack</li>
 * </ul>
 */
public final class CompanionInventoryMenu extends AbstractContainerMenu {

    public static final int BASE_COMPANION_ROWS = 5;
    public static final int BACKPACK_COMPANION_ROWS = 6;
    public static final int BASE_COMPANION_SLOT_COUNT = BASE_COMPANION_ROWS * 9;
    public static final int BACKPACK_ROW_SLOTS = 9;
    private static final int SPACER_START = 5;
    private static final int SPACER_END = 8;
    private static final EquipmentSlot[] ARMOR_SLOTS = new EquipmentSlot[]{
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET
    };

    private final SyntheticPlayer companion;
    private final CompanionInventoryView container;
    private final int companionRows;
    private final int companionSlotCount;

    public CompanionInventoryMenu(int containerId, Inventory viewerInventory, SyntheticPlayer companion) {
        this(containerId, viewerInventory, companion, null);
    }

    public CompanionInventoryMenu(
            int containerId,
            Inventory viewerInventory,
            SyntheticPlayer companion,
            @Nullable Container backpackContainer
    ) {
        super(backpackContainer != null ? MenuType.GENERIC_9x6 : MenuType.GENERIC_9x5, containerId);
        this.companion = companion;
        this.container = new CompanionInventoryView(companion);
        this.companionRows = backpackContainer != null ? BACKPACK_COMPANION_ROWS : BASE_COMPANION_ROWS;
        this.companionSlotCount = this.companionRows * 9;

        int yOffset = (this.companionRows - 4) * 18;

        // Row 0: Armor (0..3), Offhand (4), Locked spacers (5..8)
        for (int col = 0; col < 9; col++) {
            int x = 8 + col * 18;
            int y = 18;
            if (col < 4) {
                EquipmentSlot expectedSlot = ARMOR_SLOTS[col];
                this.addSlot(new Slot(container, col, x, y) {
                    @Override
                    public int getMaxStackSize() {
                        return 1;
                    }

                    @Override
                    public boolean mayPlace(ItemStack stack) {
                        return companion.getEquipmentSlotForItem(stack) == expectedSlot;
                    }
                });
            } else if (col == 4) {
                this.addSlot(new Slot(container, col, x, y));
            } else {
                this.addSlot(new LockedSpacerSlot(container, col, x, y));
            }
        }

        // Rows 1..4: Main inventory (9..35) + Hotbar (36..44)
        for (int row = 1; row < BASE_COMPANION_ROWS; row++) {
            for (int col = 0; col < 9; col++) {
                int slotIndex = row * 9 + col;
                this.addSlot(new Slot(container, slotIndex, 8 + col * 18, 18 + row * 18));
            }
        }

        // Optional Row 5: Live integrated backpack access (first 9 slots)
        if (backpackContainer != null) {
            int bpSize = backpackContainer.getContainerSize();
            for (int col = 0; col < BACKPACK_ROW_SLOTS; col++) {
                int x = 8 + col * 18;
                int y = 18 + BASE_COMPANION_ROWS * 18;
                if (col < bpSize) {
                    this.addSlot(new Slot(backpackContainer, col, x, y));
                } else {
                    this.addSlot(new LockedSpacerSlot(backpackContainer, col, x, y));
                }
            }
        }

        // Viewer main inventory (27 slots)
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(viewerInventory, col + row * 9 + 9, 8 + col * 18, 103 + row * 18 + yOffset));
            }
        }

        // Viewer hotbar (9 slots)
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(viewerInventory, col, 8 + col * 18, 161 + yOffset));
        }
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
            EquipmentSlot eqSlot = companion.getEquipmentSlotForItem(stack);
            boolean moved = false;
            if (eqSlot.getType() == EquipmentSlot.Type.HUMANOID_ARMOR) {
                int armorSlotIndex = switch (eqSlot) {
                    case HEAD -> 0;
                    case CHEST -> 1;
                    case LEGS -> 2;
                    case FEET -> 3;
                    default -> -1;
                };
                if (armorSlotIndex >= 0 && this.slots.get(armorSlotIndex).getItem().isEmpty()) {
                    moved = this.moveItemStackTo(stack, armorSlotIndex, armorSlotIndex + 1, false);
                }
            }
            if (!moved && !this.moveItemStackTo(stack, 9, companionSlotCount, false)) {
                if (!this.moveItemStackTo(stack, 4, 5, false)) {
                    return ItemStack.EMPTY;
                }
            }
        }

        if (stack.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }

        return copy;
    }

    private static final class LockedSpacerSlot extends Slot {
        private LockedSpacerSlot(Container container, int slot, int x, int y) {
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
     * Live {@link Container} view backed directly by {@link SyntheticPlayer#getInventory()}.
     */
    private static final class CompanionInventoryView implements Container {

        private final SyntheticPlayer companion;

        private CompanionInventoryView(SyntheticPlayer companion) {
            this.companion = companion;
        }

        @Override
        public int getContainerSize() {
            return BASE_COMPANION_SLOT_COUNT;
        }

        @Override
        public boolean isEmpty() {
            return companion.getInventory().isEmpty();
        }

        @Override
        public ItemStack getItem(int slot) {
            Inventory inv = companion.getInventory();
            if (slot >= 0 && slot <= 3) {
                return inv.armor.get(3 - slot);
            }
            if (slot == 4) {
                return inv.offhand.get(0);
            }
            if (slot >= SPACER_START && slot <= SPACER_END) {
                return ItemStack.EMPTY;
            }
            if (slot >= 9 && slot <= 35) {
                return inv.items.get(slot);
            }
            if (slot >= 36 && slot < BASE_COMPANION_SLOT_COUNT) {
                return inv.items.get(slot - 36);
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
            if (slot >= 0 && slot <= 3) {
                inv.armor.set(3 - slot, stack);
            } else if (slot == 4) {
                inv.offhand.set(0, stack);
            } else if (slot >= 9 && slot <= 35) {
                inv.items.set(slot, stack);
            } else if (slot >= 36 && slot < BASE_COMPANION_SLOT_COUNT) {
                inv.items.set(slot - 36, stack);
            }
        }

        @Override
        public void setChanged() {
            companion.getInventory().setChanged();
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
            companion.getInventory().clearContent();
        }
    }
}
