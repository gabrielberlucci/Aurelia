package dev.aurelia.adapter.backpack;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Shared inventory <-> carried/equipped backpack transfer helper for
 * {@link BackpacksAdapter} and {@link TravelersBackpackAdapter} RPC actions.
 */
final class BackpackTransferHelper {

    private static final int DEFAULT_BATCH_COUNT = 64;

    private BackpackTransferHelper() {
    }

    static AdapterRegistry.CallResult deposit(
            String adapterId,
            String action,
            SyntheticPlayer companion,
            String sourceLocation,
            ItemStack backpackStack,
            IItemHandlerModifiable backpackInv,
            Runnable onChanged,
            Map<String, Object> params
    ) {
        String rawItemId = asString(params.get("item_id"));
        String normItemId = rawItemId != null && !rawItemId.isBlank() ? normalizeItemId(rawItemId) : null;
        Integer invSlot = firstNonNullInt(params, "inventory_slot", "source_slot");
        Integer targetSlot = asInt(params.get("target_slot"));
        Integer rawCount = asInt(params.get("count"));

        if (normItemId == null && invSlot == null) {
            return AdapterRegistry.CallResult.failure("missing_param",
                    "Provide item_id or inventory_slot (source_slot).", adapterId, action);
        }
        Inventory inv = companion.getInventory();
        if (invSlot != null && (invSlot < 0 || invSlot >= inv.items.size())) {
            return AdapterRegistry.CallResult.failure("invalid_slot",
                    "inventory_slot must be between 0 and " + (inv.items.size() - 1) + ".", adapterId, action);
        }
        if (targetSlot != null && (targetSlot < 0 || targetSlot >= backpackInv.getSlots())) {
            return AdapterRegistry.CallResult.failure("invalid_slot",
                    "target_slot must be between 0 and " + (backpackInv.getSlots() - 1) + ".", adapterId, action);
        }
        if (rawCount != null && rawCount <= 0) {
            return AdapterRegistry.CallResult.failure("invalid_params",
                    "count must be >= 1.", adapterId, action);
        }

        if (invSlot != null) {
            ItemStack stack = inv.items.get(invSlot);
            if (stack.isEmpty()) {
                return AdapterRegistry.CallResult.failure("empty_slot",
                        "Inventory slot " + invSlot + " is empty.", adapterId, action);
            }
            if (stack == backpackStack) {
                return AdapterRegistry.CallResult.failure("cannot_nest_backpack",
                        "Cannot insert the target backpack into itself.", adapterId, action);
            }
            String slotItemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (normItemId != null && !slotItemId.equals(normItemId)) {
                return AdapterRegistry.CallResult.failure("item_mismatch",
                        "Inventory slot " + invSlot + " contains " + slotItemId + ", expected " + normItemId + ".",
                        adapterId, action);
            }
            int requested = rawCount != null ? rawCount : stack.getCount();
            int toSend = Math.min(requested, stack.getCount());
            int inserted = insertIntoHandler(backpackInv, stack, toSend, targetSlot);
            if (inserted > 0) {
                stack.shrink(inserted);
                if (stack.isEmpty()) {
                    inv.items.set(invSlot, ItemStack.EMPTY);
                }
                inv.setChanged();
                onChanged.run();
            }
            Map<String, Object> data = transferData(sourceLocation, slotItemId, requested, inserted, requested - inserted);
            if (inserted == 0) {
                return new AdapterRegistry.CallResult(false, "backpack_full", adapterId, action,
                        "No space available in backpack for " + slotItemId + ".", data);
            }
            return AdapterRegistry.CallResult.success(adapterId, action,
                    "Inserted " + inserted + "x " + slotItemId + " into backpack (" + sourceLocation + ").", data);
        }

        int requested = rawCount != null ? rawCount : DEFAULT_BATCH_COUNT;
        int remaining = requested;
        int insertedTotal = 0;
        boolean foundAny = false;

        for (int slot = 0; slot < inv.items.size() && remaining > 0; slot++) {
            ItemStack stack = inv.items.get(slot);
            if (stack.isEmpty() || stack == backpackStack) {
                continue;
            }
            String sid = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (!sid.equals(normItemId)) {
                continue;
            }
            foundAny = true;
            int toSend = Math.min(remaining, stack.getCount());
            int inserted = insertIntoHandler(backpackInv, stack, toSend, targetSlot);
            if (inserted > 0) {
                stack.shrink(inserted);
                if (stack.isEmpty()) {
                    inv.items.set(slot, ItemStack.EMPTY);
                }
                insertedTotal += inserted;
                remaining -= inserted;
            }
        }

        if (!foundAny) {
            return AdapterRegistry.CallResult.failure("item_not_found",
                    "Item '" + normItemId + "' not found in Muse's inventory.", adapterId, action);
        }
        if (insertedTotal > 0) {
            inv.setChanged();
            onChanged.run();
        }
        Map<String, Object> data = transferData(sourceLocation, normItemId, requested, insertedTotal, remaining);
        if (insertedTotal == 0) {
            return new AdapterRegistry.CallResult(false, "backpack_full", adapterId, action,
                    "No space available in backpack for " + normItemId + ".", data);
        }
        return AdapterRegistry.CallResult.success(adapterId, action,
                "Inserted " + insertedTotal + "x " + normItemId + " into backpack (" + sourceLocation + ").", data);
    }

    static AdapterRegistry.CallResult withdraw(
            String adapterId,
            String action,
            SyntheticPlayer companion,
            String sourceLocation,
            IItemHandlerModifiable backpackInv,
            Runnable onChanged,
            Map<String, Object> params
    ) {
        String rawItemId = asString(params.get("item_id"));
        String normItemId = rawItemId != null && !rawItemId.isBlank() ? normalizeItemId(rawItemId) : null;
        Integer bpSlot = firstNonNullInt(params, "backpack_slot", "source_slot");
        Integer targetSlot = asInt(params.get("target_slot"));
        Integer rawCount = asInt(params.get("count"));

        if (normItemId == null && bpSlot == null) {
            return AdapterRegistry.CallResult.failure("missing_param",
                    "Provide item_id or backpack_slot (source_slot).", adapterId, action);
        }
        if (bpSlot != null && (bpSlot < 0 || bpSlot >= backpackInv.getSlots())) {
            return AdapterRegistry.CallResult.failure("invalid_slot",
                    "backpack_slot must be between 0 and " + (backpackInv.getSlots() - 1) + ".", adapterId, action);
        }
        Inventory inv = companion.getInventory();
        if (targetSlot != null && (targetSlot < 0 || targetSlot >= inv.items.size())) {
            return AdapterRegistry.CallResult.failure("invalid_slot",
                    "target_slot must be between 0 and " + (inv.items.size() - 1) + ".", adapterId, action);
        }
        if (rawCount != null && rawCount <= 0) {
            return AdapterRegistry.CallResult.failure("invalid_params",
                    "count must be >= 1.", adapterId, action);
        }

        if (bpSlot != null) {
            ItemStack inSlot = backpackInv.getStackInSlot(bpSlot);
            if (inSlot.isEmpty()) {
                return AdapterRegistry.CallResult.failure("empty_slot",
                        "Backpack slot " + bpSlot + " is empty.", adapterId, action);
            }
            String slotItemId = BuiltInRegistries.ITEM.getKey(inSlot.getItem()).toString();
            if (normItemId != null && !slotItemId.equals(normItemId)) {
                return AdapterRegistry.CallResult.failure("item_mismatch",
                        "Backpack slot " + bpSlot + " contains " + slotItemId + ", expected " + normItemId + ".",
                        adapterId, action);
            }
            int requested = rawCount != null ? rawCount : inSlot.getCount();
            int moved = extractSlotToInventory(backpackInv, bpSlot, Math.min(requested, inSlot.getCount()), inv, targetSlot);
            if (moved > 0) {
                inv.setChanged();
                onChanged.run();
            }
            Map<String, Object> data = transferData(sourceLocation, slotItemId, requested, moved, requested - moved);
            if (moved == 0) {
                return new AdapterRegistry.CallResult(false, "inventory_full", adapterId, action,
                        "No space available in Muse's inventory.", data);
            }
            return AdapterRegistry.CallResult.success(adapterId, action,
                    "Withdrew " + moved + "x " + slotItemId + " from backpack (" + sourceLocation + ").", data);
        }

        int requested = rawCount != null ? rawCount : DEFAULT_BATCH_COUNT;
        int remaining = requested;
        int extractedTotal = 0;
        boolean foundAny = false;

        for (int slot = 0; slot < backpackInv.getSlots() && remaining > 0; slot++) {
            ItemStack inSlot = backpackInv.getStackInSlot(slot);
            if (inSlot.isEmpty()) {
                continue;
            }
            String sid = BuiltInRegistries.ITEM.getKey(inSlot.getItem()).toString();
            if (!sid.equals(normItemId)) {
                continue;
            }
            foundAny = true;
            int moved = extractSlotToInventory(backpackInv, slot, Math.min(remaining, inSlot.getCount()), inv, targetSlot);
            if (moved == 0) {
                break;
            }
            extractedTotal += moved;
            remaining -= moved;
        }

        if (!foundAny) {
            return AdapterRegistry.CallResult.failure("item_not_found",
                    "Item '" + normItemId + "' not found in backpack (" + sourceLocation + ").", adapterId, action);
        }
        if (extractedTotal > 0) {
            inv.setChanged();
            onChanged.run();
        }
        Map<String, Object> data = transferData(sourceLocation, normItemId, requested, extractedTotal, remaining);
        if (extractedTotal == 0) {
            return new AdapterRegistry.CallResult(false, "inventory_full", adapterId, action,
                    "No space available in Muse's inventory.", data);
        }
        return AdapterRegistry.CallResult.success(adapterId, action,
                "Withdrew " + extractedTotal + "x " + normItemId + " from backpack (" + sourceLocation + ").", data);
    }

    private static int insertIntoHandler(
            IItemHandlerModifiable handler,
            ItemStack source,
            int amount,
            @Nullable Integer targetSlot
    ) {
        if (amount <= 0 || source.isEmpty()) {
            return 0;
        }
        ItemStack remaining = source.copyWithCount(amount);
        int start = targetSlot != null ? targetSlot : 0;
        int end = targetSlot != null ? targetSlot + 1 : handler.getSlots();
        for (int slot = start; slot < end && !remaining.isEmpty(); slot++) {
            remaining = handler.insertItem(slot, remaining, false);
        }
        return amount - remaining.getCount();
    }

    private static int extractSlotToInventory(
            IItemHandlerModifiable backpackInv,
            int slot,
            int amount,
            Inventory inv,
            @Nullable Integer targetSlot
    ) {
        ItemStack pulled = backpackInv.extractItem(slot, amount, false);
        if (pulled.isEmpty()) {
            return 0;
        }
        int pulledCount = pulled.getCount();
        ItemStack leftover = insertIntoInventory(inv, pulled, targetSlot);
        if (!leftover.isEmpty()) {
            ItemStack unreturned = backpackInv.insertItem(slot, leftover, false);
            for (int i = 0; i < backpackInv.getSlots() && !unreturned.isEmpty(); i++) {
                unreturned = backpackInv.insertItem(i, unreturned, false);
            }
        }
        return pulledCount - leftover.getCount();
    }

    static ItemStack insertIntoInventory(Inventory inv, ItemStack stack, @Nullable Integer targetSlot) {
        if (stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack working = stack.copy();
        if (targetSlot != null) {
            ItemStack existing = inv.items.get(targetSlot);
            int maxStack = Math.min(working.getMaxStackSize(), inv.getMaxStackSize());
            if (existing.isEmpty()) {
                int move = Math.min(working.getCount(), maxStack);
                inv.items.set(targetSlot, working.split(move));
            } else if (ItemStack.isSameItemSameComponents(existing, working)) {
                int space = Math.max(0, maxStack - existing.getCount());
                int move = Math.min(working.getCount(), space);
                if (move > 0) {
                    existing.grow(move);
                    working.shrink(move);
                }
            }
            return working;
        }
        inv.add(working);
        return working;
    }

    private static Map<String, Object> transferData(
            String sourceLocation,
            String itemId,
            int requestedCount,
            int transferredCount,
            int remainingCount
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source_location", sourceLocation);
        data.put("item_id", itemId);
        data.put("requested_count", requestedCount);
        data.put("transferred_count", transferredCount);
        data.put("remaining_count", Math.max(0, remainingCount));
        return data;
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
    private static Integer firstNonNullInt(Map<String, Object> params, String primaryKey, String fallbackKey) {
        Integer first = asInt(params.get(primaryKey));
        return first != null ? first : asInt(params.get(fallbackKey));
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
