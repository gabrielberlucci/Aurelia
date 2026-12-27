package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Executes {@code POST /action/drop} synchronously on the server thread (matching
 * {@link EquipAction}). Enforces {@link SafetyGuard#evaluateRareItem}, optionally faces
 * a requested or nearest real player, and calls {@code companion.drop(stack, false, true)}
 * for authentic throw velocity and pickup delay.
 */
public final class DropAction {

    private DropAction() {
    }

    public static Map<String, Object> execute(
            SyntheticPlayer companion,
            BridgeState.DropActionRequest request,
            SafetyGuard safetyGuard
    ) {
        if (request.inventorySlot() == null && (request.itemId() == null || request.itemId().isBlank())) {
            throw new IllegalArgumentException("One of item_id or inventory_slot must be provided");
        }

        // Optional: orient companion toward target player before throwing
        String facedPlayer = null;
        if (request.towardPlayer() != null && !request.towardPlayer().isBlank()) {
            ServerPlayer target = findTargetPlayer(companion.serverLevel(), companion, request.towardPlayer().trim());
            if (target == null) {
                return response(false, "player_not_found", null, 0, 0, null,
                        "Target player '" + request.towardPlayer() + "' not found in current dimension");
            }
            LocomotionController.facePoint(companion, target.getEyePosition());
            facedPlayer = target.getGameProfile().getName();
        }

        Inventory inv = companion.getInventory();
        if (request.inventorySlot() != null) {
            return dropFromSlot(companion, inv, request.inventorySlot(), request.count(), request.confirmationId(), safetyGuard, facedPlayer);
        }

        String normItemId = normalizeItemId(request.itemId());
        return dropByItemId(companion, inv, normItemId, request.count(), request.dropAll(), request.confirmationId(), safetyGuard, facedPlayer);
    }

    private static Map<String, Object> dropFromSlot(
            SyntheticPlayer companion,
            Inventory inv,
            int slot,
            @Nullable Integer count,
            @Nullable String confirmationId,
            SafetyGuard safetyGuard,
            @Nullable String facedPlayer
    ) {
        if (slot < 0 || slot >= inv.items.size()) {
            throw new IllegalArgumentException("inventory_slot must be between 0 and " + (inv.items.size() - 1));
        }
        ItemStack stack = inv.items.get(slot);
        if (stack.isEmpty()) {
            return response(false, "empty_slot", null, 0, 0, facedPlayer, "Inventory slot " + slot + " is empty");
        }
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        SafetyGuard.SafetyDecision safety = safetyGuard.evaluateRareItem(itemId, stack.getRarity().name(), confirmationId);
        if (!safety.allowed()) {
            return rareDeniedResponse(itemId, safety);
        }

        int toDropCount = (count == null || count <= 0) ? stack.getCount() : Math.min(count, stack.getCount());
        ItemStack droppedStack = stack.split(toDropCount);
        if (stack.isEmpty()) {
            inv.items.set(slot, ItemStack.EMPTY);
        }
        companion.drop(droppedStack, false, true);
        return response(true, "dropped", itemId, toDropCount, 1, facedPlayer,
                "Dropped " + toDropCount + "x " + itemId + " from slot " + slot);
    }

    private static Map<String, Object> dropByItemId(
            SyntheticPlayer companion,
            Inventory inv,
            String itemId,
            @Nullable Integer count,
            boolean dropAll,
            @Nullable String confirmationId,
            SafetyGuard safetyGuard,
            @Nullable String facedPlayer
    ) {
        List<Integer> matchingSlots = new ArrayList<>();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(itemId)) {
                matchingSlots.add(i);
            }
        }
        if (matchingSlots.isEmpty()) {
            return response(false, "item_not_found", itemId, 0, 0, facedPlayer,
                    "Item " + itemId + " not found in inventory");
        }

        // Check rare-item lock on every matching stack before dropping anything
        for (int slot : matchingSlots) {
            ItemStack s = inv.items.get(slot);
            SafetyGuard.SafetyDecision safety = safetyGuard.evaluateRareItem(itemId, s.getRarity().name(), confirmationId);
            if (!safety.allowed()) {
                return rareDeniedResponse(itemId, safety);
            }
        }

        int droppedTotal = 0;
        int stacksDropped = 0;
        if (dropAll) {
            for (int slot : matchingSlots) {
                ItemStack s = inv.items.get(slot);
                int amount = s.getCount();
                ItemStack droppedStack = s.copy();
                inv.items.set(slot, ItemStack.EMPTY);
                companion.drop(droppedStack, false, true);
                droppedTotal += amount;
                stacksDropped++;
            }
        } else if (count == null || count <= 0) {
            // Default: drop one full stack (the first matching slot)
            int slot = matchingSlots.get(0);
            ItemStack s = inv.items.get(slot);
            droppedTotal = s.getCount();
            ItemStack droppedStack = s.copy();
            inv.items.set(slot, ItemStack.EMPTY);
            companion.drop(droppedStack, false, true);
            stacksDropped = 1;
        } else {
            int remaining = count;
            for (int slot : matchingSlots) {
                if (remaining <= 0) {
                    break;
                }
                ItemStack s = inv.items.get(slot);
                int take = Math.min(remaining, s.getCount());
                ItemStack droppedStack = s.split(take);
                if (s.isEmpty()) {
                    inv.items.set(slot, ItemStack.EMPTY);
                }
                companion.drop(droppedStack, false, true);
                droppedTotal += take;
                remaining -= take;
                stacksDropped++;
            }
        }

        return response(true, "dropped", itemId, droppedTotal, stacksDropped, facedPlayer,
                "Dropped " + droppedTotal + "x " + itemId + " (" + stacksDropped + " stack(s))");
    }

    @Nullable
    private static ServerPlayer findTargetPlayer(ServerLevel level, SyntheticPlayer companion, String selector) {
        boolean nearestMode = "nearest".equalsIgnoreCase(selector);
        ServerPlayer nearest = null;
        double bestDist = Double.MAX_VALUE;
        for (ServerPlayer player : level.players()) {
            if (player.getId() == companion.getId()) {
                continue;
            }
            if (!nearestMode) {
                if (player.getGameProfile().getName().equalsIgnoreCase(selector)) {
                    return player;
                }
                continue;
            }
            double dist = player.distanceToSqr(companion);
            if (dist < bestDist) {
                bestDist = dist;
                nearest = player;
            }
        }
        return nearest;
    }

    private static String normalizeItemId(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.contains(":") ? lower : "minecraft:" + lower;
    }

    private static Map<String, Object> rareDeniedResponse(String itemId, SafetyGuard.SafetyDecision safety) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("status", safety.code());
        body.put("item_id", itemId);
        body.put("dropped_count", 0);
        body.put("stacks_dropped", 0);
        body.put("requires_confirmation", safety.requiresConfirmation());
        body.put("scope", SafetyGuard.itemScopeKey(itemId));
        body.put("message", safety.reason());
        return body;
    }

    private static Map<String, Object> response(
            boolean ok,
            String status,
            @Nullable String itemId,
            int droppedCount,
            int stacksDropped,
            @Nullable String towardPlayer,
            String message
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", ok);
        body.put("status", status);
        body.put("item_id", itemId);
        body.put("dropped_count", droppedCount);
        body.put("stacks_dropped", stacksDropped);
        body.put("toward_player", towardPlayer);
        body.put("message", message);
        return body;
    }
}
