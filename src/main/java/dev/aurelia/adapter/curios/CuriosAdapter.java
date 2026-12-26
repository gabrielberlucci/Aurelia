package dev.aurelia.adapter.curios;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.type.ISlotType;
import top.theillusivec4.curios.api.type.capability.ICuriosItemHandler;
import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;
import top.theillusivec4.curios.api.type.inventory.IDynamicStackHandler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Optional Curios API adapter loaded strictly when {@code ModList.get().isLoaded("curios")}.
 * Exposes read/equip/unequip access for accessory slots (rings, amulets, backpacks, spellbooks,
 * relics) to {@code GET /world/state}, {@code POST /action/equip}, {@code POST /adapters/call},
 * and backpack adapters.
 */
public final class CuriosAdapter implements MuseModAdapter, MuseModAdapter.CuriosAccessProvider {

    public static final String ADAPTER_ID = "curios";
    public static final String TARGET_MOD_ID = "curios";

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
        return List.of("curios_list_slots", "curios_equip", "curios_unequip", "curios_world_state", "curios_backpack_discovery");
    }

    @Override
    public List<CurioSlotEntry> listCurioSlots(ServerPlayer player) {
        if (player == null) {
            return List.of();
        }
        Optional<ICuriosItemHandler> opt = CuriosApi.getCuriosInventory(player);
        if (opt.isEmpty()) {
            return List.of();
        }
        ICuriosItemHandler handler = opt.get();
        List<CurioSlotEntry> entries = new ArrayList<>();
        for (Map.Entry<String, ICurioStacksHandler> slotEntry : handler.getCurios().entrySet()) {
            String slotType = slotEntry.getKey();
            ICurioStacksHandler stacksHandler = slotEntry.getValue();
            IDynamicStackHandler stacks = stacksHandler.getStacks();
            for (int i = 0; i < stacks.getSlots(); i++) {
                entries.add(new CurioSlotEntry(slotType, i, stacks.getStackInSlot(i), false));
            }
            if (stacksHandler.hasCosmetic()) {
                IDynamicStackHandler cosmetics = stacksHandler.getCosmeticStacks();
                for (int i = 0; i < cosmetics.getSlots(); i++) {
                    entries.add(new CurioSlotEntry(slotType, i, cosmetics.getStackInSlot(i), true));
                }
            }
        }
        return List.copyOf(entries);
    }

    @Override
    public Optional<CurioEquipResult> equipCurio(ServerPlayer player, int inventorySlot, @Nullable String targetSlotType) {
        if (player == null) {
            return Optional.of(new CurioEquipResult(false, "companion_offline", "", -1, null, "Player is unavailable."));
        }
        Inventory inv = player.getInventory();
        if (inventorySlot < 0 || inventorySlot >= inv.items.size()) {
            return Optional.of(new CurioEquipResult(false, "invalid_slot", "", -1, null,
                    "inventory_slot must be between 0 and " + (inv.items.size() - 1) + "."));
        }
        ItemStack incoming = inv.items.get(inventorySlot);
        if (incoming.isEmpty()) {
            return Optional.of(new CurioEquipResult(false, "empty_slot", "", -1, null,
                    "Inventory slot " + inventorySlot + " is empty."));
        }

        Optional<ICuriosItemHandler> opt = CuriosApi.getCuriosInventory(player);
        if (opt.isEmpty()) {
            return Optional.of(new CurioEquipResult(false, "curios_unavailable", "", -1, null,
                    "Player does not expose a Curios inventory."));
        }
        ICuriosItemHandler handler = opt.get();
        String incomingId = BuiltInRegistries.ITEM.getKey(incoming.getItem()).toString();

        List<String> candidateTypes = new ArrayList<>();
        if (targetSlotType != null && !targetSlotType.isBlank()) {
            candidateTypes.add(targetSlotType.trim().toLowerCase(Locale.ROOT));
        } else {
            Map<String, ISlotType> eligible = CuriosApi.getItemStackSlots(incoming, player);
            candidateTypes.addAll(eligible.keySet());
        }

        if (candidateTypes.isEmpty()) {
            return Optional.of(new CurioEquipResult(false, "incompatible_slot", "", -1, incomingId,
                    "Item '" + incomingId + "' is not valid for any Curios slot."));
        }

        String normalizedTarget = targetSlotType != null ? targetSlotType.trim().toLowerCase(Locale.ROOT) : candidateTypes.get(0);
        // First pass: prefer an empty valid slot
        for (String slotType : candidateTypes) {
            Optional<ICurioStacksHandler> stackHandlerOpt = handler.getStacksHandler(slotType);
            if (stackHandlerOpt.isEmpty()) {
                continue;
            }
            IDynamicStackHandler stacks = stackHandlerOpt.get().getStacks();
            for (int i = 0; i < stacks.getSlots(); i++) {
                if (!stacks.getStackInSlot(i).isEmpty()) {
                    continue;
                }
                SlotContext ctx = new SlotContext(slotType, player, i, false, stackHandlerOpt.get().isVisible());
                if (CuriosApi.isStackValid(ctx, incoming)) {
                    ItemStack toEquip = incoming.copyWithCount(1);
                    stacks.setStackInSlot(i, toEquip);
                    incoming.shrink(1);
                    if (incoming.isEmpty()) {
                        inv.items.set(inventorySlot, ItemStack.EMPTY);
                    }
                    inv.setChanged();
                    return Optional.of(new CurioEquipResult(true, "equipped", slotType, i, incomingId,
                            "Equipped " + incomingId + " into curio:" + slotType + "[" + i + "]."));
                }
            }
        }

        // Second pass: swap with the first valid occupied slot
        for (String slotType : candidateTypes) {
            Optional<ICurioStacksHandler> stackHandlerOpt = handler.getStacksHandler(slotType);
            if (stackHandlerOpt.isEmpty()) {
                continue;
            }
            IDynamicStackHandler stacks = stackHandlerOpt.get().getStacks();
            for (int i = 0; i < stacks.getSlots(); i++) {
                SlotContext ctx = new SlotContext(slotType, player, i, false, stackHandlerOpt.get().isVisible());
                if (!CuriosApi.isStackValid(ctx, incoming)) {
                    continue;
                }
                ItemStack existing = stacks.getStackInSlot(i).copy();
                ItemStack toEquip = incoming.copyWithCount(1);
                if (incoming.getCount() == 1) {
                    stacks.setStackInSlot(i, toEquip);
                    inv.items.set(inventorySlot, existing);
                } else {
                    if (!inv.add(existing)) {
                        return Optional.of(new CurioEquipResult(false, "inventory_full", slotType, i, incomingId,
                                "Cannot swap curio:" + slotType + "[" + i + "] because inventory is full."));
                    }
                    stacks.setStackInSlot(i, toEquip);
                    incoming.shrink(1);
                }
                inv.setChanged();
                return Optional.of(new CurioEquipResult(true, "swapped", slotType, i, incomingId,
                        "Equipped " + incomingId + " into curio:" + slotType + "[" + i + "]."));
            }
        }

        return Optional.of(new CurioEquipResult(false, "incompatible_slot", normalizedTarget, -1, incomingId,
                "Item '" + incomingId + "' could not be placed into Curios slot '" + normalizedTarget + "'."));
    }

    @Override
    public Optional<CurioEquipResult> unequipCurio(ServerPlayer player, String slotType, int slotIndex) {
        if (player == null) {
            return Optional.of(new CurioEquipResult(false, "companion_offline", slotType, slotIndex, null, "Player is unavailable."));
        }
        String normalizedType = slotType == null ? "" : slotType.trim().toLowerCase(Locale.ROOT);
        if (normalizedType.startsWith("curio:")) {
            normalizedType = normalizedType.substring(6);
        }
        Optional<ICuriosItemHandler> opt = CuriosApi.getCuriosInventory(player);
        if (opt.isEmpty()) {
            return Optional.of(new CurioEquipResult(false, "curios_unavailable", normalizedType, slotIndex, null,
                    "Player does not expose a Curios inventory."));
        }
        Optional<ICurioStacksHandler> handlerOpt = opt.get().getStacksHandler(normalizedType);
        if (handlerOpt.isEmpty()) {
            return Optional.of(new CurioEquipResult(false, "slot_not_found", normalizedType, slotIndex, null,
                    "Curios slot type '" + normalizedType + "' does not exist."));
        }
        IDynamicStackHandler stacks = handlerOpt.get().getStacks();
        if (slotIndex < 0 || slotIndex >= stacks.getSlots()) {
            return Optional.of(new CurioEquipResult(false, "invalid_slot_index", normalizedType, slotIndex, null,
                    "slot_index must be between 0 and " + (stacks.getSlots() - 1) + "."));
        }
        ItemStack equipped = stacks.getStackInSlot(slotIndex);
        if (equipped.isEmpty()) {
            return Optional.of(new CurioEquipResult(false, "empty_slot", normalizedType, slotIndex, null,
                    "Curios slot " + normalizedType + "[" + slotIndex + "] is already empty."));
        }
        String itemId = BuiltInRegistries.ITEM.getKey(equipped.getItem()).toString();
        ItemStack copy = equipped.copy();
        if (!player.getInventory().add(copy)) {
            return Optional.of(new CurioEquipResult(false, "inventory_full", normalizedType, slotIndex, itemId,
                    "Cannot unequip '" + itemId + "' because Muse's inventory is full."));
        }
        stacks.setStackInSlot(slotIndex, ItemStack.EMPTY);
        player.getInventory().setChanged();
        return Optional.of(new CurioEquipResult(true, "unequipped", normalizedType, slotIndex, itemId,
                "Unequipped " + itemId + " from curio:" + normalizedType + "[" + slotIndex + "]."));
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
        return switch (normalizedAction) {
            case "list_slots" -> {
                List<Map<String, Object>> serialized = new ArrayList<>();
                Map<String, Integer> slotCapacities = new LinkedHashMap<>();
                for (CurioSlotEntry entry : listCurioSlots(companion)) {
                    if (!entry.cosmetic()) {
                        slotCapacities.merge(entry.slotType(), 1, Integer::sum);
                    }
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("slot_type", entry.slotType());
                    row.put("slot_index", entry.slotIndex());
                    row.put("cosmetic", entry.cosmetic());
                    if (!entry.stack().isEmpty()) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("id", BuiltInRegistries.ITEM.getKey(entry.stack().getItem()).toString());
                        item.put("count", entry.stack().getCount());
                        item.put("display_name", entry.stack().getHoverName().getString());
                        row.put("item", item);
                    } else {
                        row.put("item", null);
                    }
                    serialized.add(row);
                }
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("slot_capacities", slotCapacities);
                data.put("slots", serialized);
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                        "Listed " + serialized.size() + " Curios slots.", data);
            }
            case "equip" -> {
                String slotType = asString(params.get("slot_type"));
                if (slotType != null && slotType.startsWith("curio:")) {
                    slotType = slotType.substring(6);
                }
                Integer invSlot = asInt(params.get("inventory_slot"));
                String itemId = asString(params.get("item_id"));
                if (invSlot == null && itemId != null && !itemId.isBlank()) {
                    String normItem = itemId.contains(":") ? itemId.toLowerCase(Locale.ROOT) : "minecraft:" + itemId.toLowerCase(Locale.ROOT);
                    invSlot = findItemSlot(companion.getInventory(), normItem);
                    if (invSlot < 0) {
                        yield AdapterRegistry.CallResult.failure("item_not_found",
                                "Item '" + normItem + "' not found in inventory.", ADAPTER_ID, normalizedAction);
                    }
                }
                if (invSlot == null) {
                    yield AdapterRegistry.CallResult.failure("invalid_params",
                            "Provide either inventory_slot or item_id.", ADAPTER_ID, normalizedAction);
                }
                CurioEquipResult res = equipCurio(companion, invSlot, slotType)
                        .orElse(new CurioEquipResult(false, "curios_unavailable", "", -1, null, "Curios unavailable."));
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("slot_type", res.slotType());
                data.put("slot_index", res.slotIndex());
                data.put("item_id", res.itemId());
                if (!res.ok()) {
                    yield new AdapterRegistry.CallResult(false, res.code(), ADAPTER_ID, normalizedAction, res.message(), data);
                }
                yield new AdapterRegistry.CallResult(true, res.code(), ADAPTER_ID, normalizedAction, res.message(), data);
            }
            case "unequip" -> {
                String slotType = asString(params.get("slot_type"));
                if (slotType == null || slotType.isBlank()) {
                    yield AdapterRegistry.CallResult.failure("invalid_params",
                            "slot_type is required for unequip.", ADAPTER_ID, normalizedAction);
                }
                int slotIndex = asInt(params.get("slot_index")) != null ? asInt(params.get("slot_index")) : 0;
                CurioEquipResult res = unequipCurio(companion, slotType, slotIndex)
                        .orElse(new CurioEquipResult(false, "curios_unavailable", slotType, slotIndex, null, "Curios unavailable."));
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("slot_type", res.slotType());
                data.put("slot_index", res.slotIndex());
                data.put("item_id", res.itemId());
                yield new AdapterRegistry.CallResult(res.ok(), res.code(), ADAPTER_ID, normalizedAction, res.message(), data);
            }
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private static int findItemSlot(Inventory inv, String itemId) {
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(itemId)) {
                return i;
            }
        }
        return -1;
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
}
