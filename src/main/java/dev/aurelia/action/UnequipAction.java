package dev.aurelia.action;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Executes {@code POST /action/unequip} synchronously on the server thread.
 * Removes equipped armor (including jetpacks worn in the chest slot), offhand, mainhand,
 * or Curios accessories back into the inventory, with an optional drop fallback when full.
 */
public final class UnequipAction {

    private UnequipAction() {
    }

    public static Map<String, Object> execute(
            SyntheticPlayer companion,
            BridgeState.UnequipActionRequest request,
            @Nullable AdapterRegistry adapterRegistry,
            @Nullable SafetyGuard safetyGuard
    ) {
        String rawSlot = request.slot() == null ? "" : request.slot().trim().toLowerCase(Locale.ROOT);
        if (rawSlot.isEmpty()) {
            throw new IllegalArgumentException("slot must be provided");
        }
        if (rawSlot.startsWith("curio:")) {
            return unequipCurio(companion, rawSlot, rawSlot.substring("curio:".length()), request, adapterRegistry);
        }
        List<EquipmentSlot> targets = resolveTargets(rawSlot);
        return unequipSlots(companion, rawSlot, targets, request, safetyGuard);
    }

    private static List<EquipmentSlot> resolveTargets(String rawSlot) {
        return switch (rawSlot) {
            case "armor", "all_armor", "all" -> List.of(
                    EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET);
            case "mainhand", "main_hand", "main" -> List.of(EquipmentSlot.MAINHAND);
            case "offhand", "off_hand", "off" -> List.of(EquipmentSlot.OFFHAND);
            case "head", "helmet" -> List.of(EquipmentSlot.HEAD);
            case "chest", "chestplate" -> List.of(EquipmentSlot.CHEST);
            case "legs", "leggings" -> List.of(EquipmentSlot.LEGS);
            case "feet", "boots" -> List.of(EquipmentSlot.FEET);
            default -> throw new IllegalArgumentException(
                    "Invalid slot '" + rawSlot + "'. Use: head, chest, legs, feet, offhand, mainhand, armor, or curio:<slot_id>"
            );
        };
    }

    private static Map<String, Object> unequipSlots(
            SyntheticPlayer companion,
            String rawSlot,
            List<EquipmentSlot> targets,
            BridgeState.UnequipActionRequest request,
            @Nullable SafetyGuard safetyGuard
    ) {
        Inventory inv = companion.getInventory();
        List<EquipmentSlot> occupied = new ArrayList<>();
        for (EquipmentSlot target : targets) {
            if (!companion.getItemBySlot(target).isEmpty()) {
                occupied.add(target);
            }
        }
        if (occupied.isEmpty()) {
            return response(true, "already_empty", rawSlot, List.of(),
                    "No equipped item in slot '" + rawSlot + "'");
        }
        if (!request.drop() && countFreeInventorySlots(inv) < occupied.size()) {
            return response(false, "inventory_full", rawSlot, List.of(),
                    "Cannot unequip '" + rawSlot + "' because Muse's inventory is full. Free a slot or retry with drop: true.");
        }

        List<Map<String, Object>> unequipped = new ArrayList<>();
        for (EquipmentSlot target : occupied) {
            ItemStack equipped = companion.getItemBySlot(target);
            ItemStack moving = equipped.copy();
            String itemId = BuiltInRegistries.ITEM.getKey(moving.getItem()).toString();
            int freeSlot = findFreeInventorySlot(inv);
            String destination;
            if (freeSlot >= 0) {
                inv.items.set(freeSlot, moving);
                destination = "inventory:" + freeSlot;
            } else {
                if (!request.drop()) {
                    return response(false, "inventory_full", rawSlot, unequipped,
                            "Cannot unequip '" + itemId + "' because Muse's inventory is full.");
                }
                if (safetyGuard != null) {
                    SafetyGuard.SafetyDecision safety = safetyGuard.evaluateRareItem(
                            itemId, moving.getRarity().name(), request.confirmationId());
                    if (!safety.allowed()) {
                        Map<String, Object> denied = response(false, safety.code(), rawSlot, unequipped, safety.reason());
                        denied.put("requires_confirmation", safety.requiresConfirmation());
                        denied.put("scope", SafetyGuard.itemScopeKey(itemId));
                        return denied;
                    }
                }
                companion.drop(moving, false, true);
                destination = "dropped";
            }
            clearEquipmentSlot(companion, inv, target);
            inv.setChanged();
            unequipped.add(slotEntry(target.getName(), itemId, destination));
        }
        return response(true, "unequipped", rawSlot, unequipped,
                "Unequipped " + unequipped.size() + " item(s) from '" + rawSlot + "'");
    }

    private static Map<String, Object> unequipCurio(
            SyntheticPlayer companion,
            String rawSlot,
            String curioSlotType,
            BridgeState.UnequipActionRequest request,
            @Nullable AdapterRegistry adapterRegistry
    ) {
        if (curioSlotType.isBlank()) {
            throw new IllegalArgumentException("slot must be curio:<slot_id>");
        }
        if (adapterRegistry == null || !adapterRegistry.hasCuriosAccess()) {
            return response(false, "adapter_inactive", rawSlot, List.of(),
                    "Curios adapter is not active; cannot unequip from " + rawSlot + ".");
        }
        int slotIndex = request.slotIndex() != null ? request.slotIndex() : 0;
        Optional<MuseModAdapter.CurioEquipResult> opt = adapterRegistry.unequipCurio(companion, curioSlotType, slotIndex);
        if (opt.isEmpty()) {
            return response(false, "adapter_inactive", rawSlot, List.of(), "Curios adapter returned no result.");
        }
        MuseModAdapter.CurioEquipResult res = opt.get();
        List<Map<String, Object>> unequipped = res.ok()
                ? List.of(slotEntry("curio:" + res.slotType() + ":" + res.slotIndex(), res.itemId(), "inventory"))
                : List.of();
        return response(res.ok(), res.code(), rawSlot, unequipped, res.message());
    }

    private static void clearEquipmentSlot(SyntheticPlayer companion, Inventory inv, EquipmentSlot target) {
        if (target == EquipmentSlot.MAINHAND) {
            inv.items.set(inv.selected, ItemStack.EMPTY);
            return;
        }
        companion.setItemSlot(target, ItemStack.EMPTY);
    }

    private static int countFreeInventorySlots(Inventory inv) {
        int free = 0;
        for (ItemStack stack : inv.items) {
            if (stack.isEmpty()) {
                free++;
            }
        }
        return free;
    }

    private static int findFreeInventorySlot(Inventory inv) {
        for (int i = 0; i < inv.items.size(); i++) {
            if (inv.items.get(i).isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    private static Map<String, Object> slotEntry(String slot, @Nullable String itemId, String destination) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("slot", slot);
        map.put("item_id", itemId);
        map.put("destination", destination);
        return map;
    }

    private static Map<String, Object> response(
            boolean ok,
            String status,
            String slot,
            List<Map<String, Object>> unequipped,
            String message
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", ok);
        body.put("status", status);
        body.put("slot", slot);
        body.put("unequipped", unequipped);
        body.put("message", message);
        return body;
    }
}
