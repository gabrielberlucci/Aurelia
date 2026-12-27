package dev.aurelia.action;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.combat.CombatController;
import dev.aurelia.combat.GearEvaluator;
import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Executes {@code POST /action/equip} synchronously on the server thread.
 * Supports explicit {@code item_id}, {@code inventory_slot}, or {@link GearEvaluator}-backed
 * presets ({@code best_weapon}, {@code best_ranged}, {@code best_armor}, {@code shield}, {@code offhand}).
 */
public final class EquipAction {

    private EquipAction() {
    }

    public static Map<String, Object> execute(SyntheticPlayer companion, BridgeState.EquipActionRequest request) {
        return execute(companion, request, null);
    }

    public static Map<String, Object> execute(
            SyntheticPlayer companion,
            BridgeState.EquipActionRequest request,
            @Nullable AdapterRegistry adapterRegistry
    ) {
        if (request.hotbarSlot() != null) {
            Map<String, Object> selected = selectHotbarSlot(companion, request.hotbarSlot());
            List<Map<String, Object>> list = new ArrayList<>();
            Object rawItem = selected.get("item");
            String itemId = (rawItem instanceof Map<?, ?> item && item.get("id") != null)
                    ? String.valueOf(item.get("id"))
                    : "minecraft:air";
            list.add(slotEntry("hotbar:" + request.hotbarSlot(), itemId, null));
            return response(true, "hotbar_selected", null, list,
                    "Selected hotbar slot " + request.hotbarSlot() + (Boolean.TRUE.equals(selected.get("empty")) ? " (empty)" : ""));
        }
        if (request.preset() != null && !request.preset().isBlank()) {
            return executePreset(companion, request.preset().trim().toLowerCase(Locale.ROOT), request.targetSlot());
        }
        String requestedSlot = request.targetSlot() != null ? request.targetSlot().trim().toLowerCase(Locale.ROOT) : null;
        if (requestedSlot != null && requestedSlot.startsWith("curio:")) {
            return equipToCurioSlot(companion, request, requestedSlot.substring("curio:".length()), adapterRegistry);
        }
        if (request.inventorySlot() != null) {
            return equipByInventorySlot(companion, request.inventorySlot(), request.targetSlot());
        }
        if (request.itemId() != null && !request.itemId().isBlank()) {
            return equipByItemId(companion, request.itemId().trim().toLowerCase(Locale.ROOT), request.targetSlot());
        }
        throw new IllegalArgumentException("One of preset, item_id, inventory_slot, or hotbar_slot must be provided");
    }

    /**
     * Selects a hotbar slot ({@code 0..8}) unconditionally, including empty slots for bare-handed actions.
     */
    public static Map<String, Object> selectHotbarSlot(SyntheticPlayer companion, int slot) {
        if (slot < 0 || slot > 8) {
            throw new IllegalArgumentException("slot must be between 0 and 8");
        }
        Inventory inv = companion.getInventory();
        int previousSlot = inv.selected;
        inv.selected = slot;
        ItemStack stack = inv.items.get(slot);
        boolean empty = stack.isEmpty();

        Map<String, Object> itemMap = null;
        if (!empty) {
            itemMap = new LinkedHashMap<>();
            itemMap.put("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            itemMap.put("count", stack.getCount());
            itemMap.put("display_name", stack.getHoverName().getString());
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("slot", slot);
        body.put("previous_slot", previousSlot);
        body.put("empty", empty);
        body.put("item", itemMap);
        return body;
    }

    private static Map<String, Object> equipToCurioSlot(
            SyntheticPlayer companion,
            BridgeState.EquipActionRequest request,
            String curioSlotType,
            @Nullable AdapterRegistry adapterRegistry
    ) {
        if (adapterRegistry == null || !adapterRegistry.hasCuriosAccess()) {
            return response(false, "adapter_inactive", null, List.of(),
                    "Curios adapter is not active; cannot equip into curio:" + curioSlotType + ".");
        }
        int invSlot;
        if (request.inventorySlot() != null) {
            invSlot = request.inventorySlot();
        } else if (request.itemId() != null && !request.itemId().isBlank()) {
            String normId = request.itemId().trim().toLowerCase(Locale.ROOT);
            if (!normId.contains(":")) {
                normId = "minecraft:" + normId;
            }
            invSlot = findItemSlot(companion.getInventory(), normId);
            if (invSlot < 0) {
                return response(false, "item_not_found", null, List.of(),
                        "Item " + normId + " not found in inventory");
            }
        } else {
            throw new IllegalArgumentException("item_id or inventory_slot is required for curio:<slot_id>");
        }
        String slotArg = curioSlotType.isBlank() ? null : curioSlotType;
        Optional<MuseModAdapter.CurioEquipResult> opt = adapterRegistry.equipCurio(companion, invSlot, slotArg);
        if (opt.isEmpty()) {
            return response(false, "adapter_inactive", null, List.of(), "Curios adapter returned no result.");
        }
        MuseModAdapter.CurioEquipResult res = opt.get();
        List<Map<String, Object>> list = res.ok()
                ? List.of(slotEntry("curio:" + res.slotType() + ":" + res.slotIndex(), res.itemId(), null))
                : List.of();
        return response(res.ok(), res.code(), null, list, res.message());
    }

    private static Map<String, Object> executePreset(SyntheticPlayer companion, String preset, @Nullable String requestedSlot) {
        List<Map<String, Object>> equipped = new ArrayList<>();
        switch (preset) {
            case "best_weapon" -> {
                List<GearEvaluator.ItemGearProfile> profiles = CombatController.collectInventoryProfiles(companion);
                Optional<GearEvaluator.GearChoice> best = GearEvaluator.selectBestMelee(profiles, GearEvaluator.TargetType.GENERIC);
                if (best.isEmpty()) {
                    return response(false, "no_matching_gear", preset, equipped, "No melee weapon found in inventory");
                }
                int slot = best.get().item().inventorySlot();
                swapToMainHand(companion.getInventory(), slot);
                equipped.add(slotEntry("mainhand", best.get().item().itemId(), best.get().score()));
            }
            case "best_ranged" -> {
                List<GearEvaluator.ItemGearProfile> profiles = CombatController.collectInventoryProfiles(companion);
                Optional<GearEvaluator.GearChoice> best = GearEvaluator.selectBestRanged(profiles);
                if (best.isEmpty()) {
                    return response(false, "no_matching_gear", preset, equipped, "No ranged weapon found in inventory");
                }
                swapToMainHand(companion.getInventory(), best.get().item().inventorySlot());
                equipped.add(slotEntry("mainhand", best.get().item().itemId(), best.get().score()));
            }
            case "best_armor" -> {
                List<Map<String, Object>> armorEquipped = CombatController.autoEquipOptimalArmor(companion);
                equipped.addAll(armorEquipped);
                // Return current equipped armor snapshot even if already wearing optimal pieces
                if (equipped.isEmpty()) {
                    List<Map<String, Object>> current = describeArmorSlots(companion);
                    Map<String, Object> body = response(true, "already_optimal", preset, current, "Already wearing optimal armor");
                    return body;
                }
            }
            case "shield" -> {
                Optional<String> itemId = CombatController.autoEquipBestShieldIfHelpful(companion);
                if (itemId.isEmpty()) {
                    ItemStack offhand = companion.getOffhandItem();
                    if (offhand.is(Items.SHIELD)) {
                        equipped.add(slotEntry("offhand", BuiltInRegistries.ITEM.getKey(offhand.getItem()).toString(),
                                GearEvaluator.scoreShield(CombatController.buildGearProfile(companion, -1, offhand))));
                        return response(true, "already_optimal", preset, equipped, "Shield already equipped in offhand");
                    }
                    return response(false, "no_matching_gear", preset, equipped, "No shield found in inventory");
                }
                equipped.add(slotEntry("offhand", itemId.get(),
                        GearEvaluator.scoreShield(CombatController.buildGearProfile(companion, -1, companion.getOffhandItem()))));
            }
            case "offhand" -> {
                EquipmentSlot target = requestedSlot != null ? parseSlot(requestedSlot) : EquipmentSlot.OFFHAND;
                if (target != EquipmentSlot.OFFHAND) {
                    throw new IllegalArgumentException("offhand preset targets offhand slot");
                }
                // Prefer totem when low HP, otherwise shield
                boolean lowHp = companion.getHealth() / Math.max(1.0f, companion.getMaxHealth()) <= 0.35f;
                int totemSlot = findItemSlot(companion.getInventory(), "minecraft:totem_of_undying");
                if (lowHp && totemSlot >= 0) {
                    swapIntoEquipmentSlot(companion, totemSlot, EquipmentSlot.OFFHAND);
                    equipped.add(slotEntry("offhand", "minecraft:totem_of_undying", null));
                } else {
                    Optional<String> shield = CombatController.autoEquipBestShieldIfHelpful(companion);
                    if (shield.isPresent()) {
                        equipped.add(slotEntry("offhand", shield.get(), null));
                    } else if (totemSlot >= 0) {
                        swapIntoEquipmentSlot(companion, totemSlot, EquipmentSlot.OFFHAND);
                        equipped.add(slotEntry("offhand", "minecraft:totem_of_undying", null));
                    } else {
                        return response(false, "no_matching_gear", preset, equipped, "No shield or totem available for offhand");
                    }
                }
            }
            default -> throw new IllegalArgumentException(
                    "Invalid preset '" + preset + "'. Use: best_weapon, best_ranged, best_armor, shield, offhand"
            );
        }
        return response(true, "equipped", preset, equipped, "Equipped gear via preset " + preset);
    }

    private static Map<String, Object> equipByInventorySlot(SyntheticPlayer companion, int invSlot, @Nullable String requestedSlot) {
        Inventory inv = companion.getInventory();
        if (invSlot < 0 || invSlot >= inv.items.size()) {
            throw new IllegalArgumentException("inventory_slot must be between 0 and " + (inv.items.size() - 1));
        }
        ItemStack stack = inv.items.get(invSlot);
        if (stack.isEmpty()) {
            return response(false, "empty_slot", null, List.of(), "Inventory slot " + invSlot + " is empty");
        }
        EquipmentSlot target = requestedSlot != null ? parseSlot(requestedSlot) : inferEquipmentSlot(stack);
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        swapIntoEquipmentSlot(companion, invSlot, target);
        return response(true, "equipped", null, List.of(slotEntry(target.getName(), itemId, null)),
                "Equipped " + itemId + " to " + target.getName());
    }

    private static Map<String, Object> equipByItemId(SyntheticPlayer companion, String itemId, @Nullable String requestedSlot) {
        int slot = findItemSlot(companion.getInventory(), itemId);
        if (slot < 0) {
            return response(false, "item_not_found", null, List.of(), "Item " + itemId + " not found in inventory");
        }
        ItemStack stack = companion.getInventory().items.get(slot);
        EquipmentSlot target = requestedSlot != null ? parseSlot(requestedSlot) : inferEquipmentSlot(stack);
        swapIntoEquipmentSlot(companion, slot, target);
        return response(true, "equipped", null, List.of(slotEntry(target.getName(), itemId, null)),
                "Equipped " + itemId + " to " + target.getName());
    }

    private static void swapIntoEquipmentSlot(SyntheticPlayer companion, int invSlot, EquipmentSlot targetSlot) {
        Inventory inv = companion.getInventory();
        if (targetSlot == EquipmentSlot.MAINHAND) {
            swapToMainHand(inv, invSlot);
            return;
        }
        ItemStack incoming = inv.items.get(invSlot).copy();
        ItemStack existing = companion.getItemBySlot(targetSlot).copy();
        if (targetSlot == EquipmentSlot.OFFHAND) {
            companion.setItemSlot(EquipmentSlot.OFFHAND, incoming);
            inv.items.set(invSlot, existing);
            return;
        }
        // Armor slot swap
        companion.setItemSlot(targetSlot, incoming);
        inv.items.set(invSlot, existing);
    }

    private static void swapToMainHand(Inventory inv, int invSlot) {
        if (invSlot >= 0 && invSlot < 9) {
            inv.selected = invSlot;
            return;
        }
        int target = inv.selected;
        ItemStack previous = inv.items.get(target);
        inv.items.set(target, inv.items.get(invSlot));
        inv.items.set(invSlot, previous);
    }

    private static int findItemSlot(Inventory inv, String itemId) {
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (!stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(itemId)) {
                return i;
            }
        }
        return -1;
    }

    private static EquipmentSlot inferEquipmentSlot(ItemStack stack) {
        if (stack.is(Items.SHIELD) || stack.is(Items.TOTEM_OF_UNDYING)) {
            return EquipmentSlot.OFFHAND;
        }
        Equipable equipable = Equipable.get(stack);
        if (equipable != null) {
            return equipable.getEquipmentSlot();
        }
        return EquipmentSlot.MAINHAND;
    }

    private static EquipmentSlot parseSlot(String raw) {
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "mainhand", "main_hand", "main" -> EquipmentSlot.MAINHAND;
            case "offhand", "off_hand", "off" -> EquipmentSlot.OFFHAND;
            case "head", "helmet" -> EquipmentSlot.HEAD;
            case "chest", "chestplate" -> EquipmentSlot.CHEST;
            case "legs", "leggings" -> EquipmentSlot.LEGS;
            case "feet", "boots" -> EquipmentSlot.FEET;
            default -> throw new IllegalArgumentException(
                    "Invalid slot '" + raw + "'. Use: mainhand, offhand, head, chest, legs, feet"
            );
        };
    }

    private static List<Map<String, Object>> describeArmorSlots(SyntheticPlayer companion) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (EquipmentSlot eq : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            ItemStack stack = companion.getItemBySlot(eq);
            if (!stack.isEmpty()) {
                String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                double score = GearEvaluator.scoreArmor(
                        CombatController.buildGearProfile(companion, -1, stack),
                        CombatController.toGearSlot(eq)
                );
                out.add(slotEntry(eq.getName(), id, score));
            }
        }
        return out;
    }

    private static Map<String, Object> slotEntry(String slot, String itemId, @Nullable Double score) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("slot", slot);
        map.put("item_id", itemId);
        if (score != null) {
            map.put("score", Math.round(score * 100.0) / 100.0);
        }
        return map;
    }

    private static Map<String, Object> response(
            boolean ok,
            String status,
            @Nullable String preset,
            List<Map<String, Object>> equipped,
            String message
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", ok);
        body.put("status", status);
        body.put("preset", preset);
        body.put("equipped", equipped);
        body.put("message", message);
        return body;
    }
}
