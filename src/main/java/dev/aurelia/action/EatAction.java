package dev.aurelia.action;

import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.survival.FoodSelector;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Tick-based {@link CompanionAction} implementing {@code POST /action/eat}.
 * Reuses {@link FoodSelector} when neither {@code item_id} nor {@code inventory_slot}
 * is supplied, rejects full hunger with {@code already_full} when the food is not
 * {@code alwaysEdible}, and cleans up {@code stopUsingItem()} on cancel or timeout.
 */
public final class EatAction implements CompanionAction {

    private static final int MAX_EAT_TICKS = 60;

    private final String id;
    @Nullable
    private final String requestedItemId;
    @Nullable
    private final Integer requestedSlot;
    private final FoodSelector foodSelector;
    private final boolean preferNewFoods;

    private boolean started;
    private int eatTicks;
    private int initialFoodLevel;
    private int initialCount;
    @Nullable
    private String activeFoodId;
    private int activeHandSlot = -1;

    public EatAction(
            String id,
            @Nullable String itemId,
            @Nullable Integer inventorySlot,
            FoodSelector foodSelector,
            boolean preferNewFoods
    ) {
        this.id = id;
        this.requestedItemId = itemId == null || itemId.isBlank() ? null : normalizeItemId(itemId);
        this.requestedSlot = inventorySlot;
        this.foodSelector = foodSelector;
        this.preferNewFoods = preferNewFoods;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "eat";
    }

    @Override
    public String statusLabel() {
        return "eating";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        Inventory inv = companion.getInventory();

        if (!started) {
            return startEating(ctx, companion, inv);
        }

        eatTicks++;
        ItemStack handStack = inv.items.get(activeHandSlot);
        int currentFoodLevel = companion.getFoodData().getFoodLevel();
        String currentId = handStack.isEmpty() ? null : BuiltInRegistries.ITEM.getKey(handStack.getItem()).toString();

        boolean consumed = currentFoodLevel > initialFoodLevel
                || handStack.isEmpty()
                || !activeFoodId.equals(currentId)
                || handStack.getCount() < initialCount;

        if (consumed) {
            companion.stopUsingItem();
            if (activeFoodId != null) {
                foodSelector.markEaten(activeFoodId);
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("item_id", activeFoodId);
            details.put("food_level_before", initialFoodLevel);
            details.put("food_level_after", currentFoodLevel);
            details.put("nutrition_gained", Math.max(0, currentFoodLevel - initialFoodLevel));
            details.put("ticks", eatTicks);
            return ActionTickResult.completed(details);
        }

        if (!companion.isUsingItem()) {
            // Re-start once if interrupted very early; otherwise fail cleanly
            if (eatTicks <= 2) {
                companion.startUsingItem(InteractionHand.MAIN_HAND);
                return ActionTickResult.running();
            }
            companion.stopUsingItem();
            return ActionTickResult.failed("eat_interrupted", "Eating " + activeFoodId + " was interrupted", summary());
        }

        if (eatTicks >= MAX_EAT_TICKS) {
            companion.stopUsingItem();
            return ActionTickResult.failed("eat_timeout", "Timed out eating " + activeFoodId, summary());
        }

        return ActionTickResult.running();
    }

    private ActionTickResult startEating(ActionContext ctx, SyntheticPlayer companion, Inventory inv) {
        int slot;
        if (requestedSlot != null) {
            if (requestedSlot < 0 || requestedSlot >= inv.items.size()) {
                return ActionTickResult.failed("invalid_slot",
                        "inventory_slot must be between 0 and " + (inv.items.size() - 1), summary());
            }
            slot = requestedSlot;
            ItemStack s = inv.items.get(slot);
            if (s.isEmpty()) {
                return ActionTickResult.failed("empty_slot", "Inventory slot " + slot + " is empty", summary());
            }
        } else if (requestedItemId != null) {
            slot = findItemSlot(inv, requestedItemId);
            if (slot < 0) {
                return ActionTickResult.failed("food_not_found",
                        "Food item " + requestedItemId + " not found in inventory", summary());
            }
        } else {
            List<FoodSelector.FoodCandidate> candidates = collectFoodCandidates(inv, ctx.safetyGuard());
            if (candidates.isEmpty()) {
                return ActionTickResult.failed("food_not_found", "No edible food found in inventory", summary());
            }
            float healthRatio = companion.getHealth() / Math.max(1.0f, companion.getMaxHealth());
            Optional<FoodSelector.FoodScore> best = foodSelector.selectBestFood(
                    candidates,
                    companion.getFoodData().getFoodLevel(),
                    healthRatio,
                    preferNewFoods
            );
            if (best.isEmpty()) {
                // Candidates existed, so hunger must be full with no always-edible food
                return ActionTickResult.failed("already_full",
                        "Hunger is full and no always-edible food is available",
                        Map.of("food_level", companion.getFoodData().getFoodLevel()));
            }
            slot = best.get().slot();
        }

        ItemStack stack = inv.items.get(slot);
        FoodProperties food = stack.get(DataComponents.FOOD);
        if (food == null) {
            String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            return ActionTickResult.failed("not_edible", "Item " + itemId + " is not edible", summary());
        }

        if (!companion.canEat(food.canAlwaysEat())) {
            String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            return ActionTickResult.failed("already_full",
                    "Companion hunger is full and " + itemId + " cannot be eaten when full",
                    Map.of("item_id", itemId, "food_level", companion.getFoodData().getFoodLevel()));
        }

        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        activeHandSlot = moveToMainHand(inv, slot);
        activeFoodId = itemId;
        initialFoodLevel = companion.getFoodData().getFoodLevel();
        initialCount = inv.items.get(activeHandSlot).getCount();
        started = true;
        eatTicks = 0;
        companion.startUsingItem(InteractionHand.MAIN_HAND);
        return ActionTickResult.running();
    }

    @Override
    public void onCombatPause(ActionContext ctx) {
        ctx.companion().stopUsingItem();
        ctx.locomotion().stop(ctx.companion());
    }

    @Override
    public void onCancel(ActionContext ctx) {
        ctx.companion().stopUsingItem();
        ctx.locomotion().stop(ctx.companion());
    }

    private static List<FoodSelector.FoodCandidate> collectFoodCandidates(Inventory inv, SafetyGuard safetyGuard) {
        List<FoodSelector.FoodCandidate> out = new ArrayList<>();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (stack.isEmpty()) {
                continue;
            }
            FoodProperties food = stack.get(DataComponents.FOOD);
            if (food == null) {
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            boolean rare = !safetyGuard.evaluateRareItem(id, stack.getRarity().name(), null).allowed();
            out.add(new FoodSelector.FoodCandidate(
                    i, id, food.nutrition(), food.saturation(), food.canAlwaysEat(), stack.getCount(), rare
            ));
        }
        return out;
    }

    private static int moveToMainHand(Inventory inv, int slot) {
        if (slot >= 0 && slot < 9) {
            inv.selected = slot;
            return slot;
        }
        int target = inv.selected;
        ItemStack previous = inv.items.get(target);
        inv.items.set(target, inv.items.get(slot));
        inv.items.set(slot, previous);
        return target;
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

    private static String normalizeItemId(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.contains(":") ? lower : "minecraft:" + lower;
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        if (requestedItemId != null) {
            map.put("item_id", requestedItemId);
        }
        if (requestedSlot != null) {
            map.put("inventory_slot", requestedSlot);
        }
        if (activeFoodId != null) {
            map.put("active_food_id", activeFoodId);
        }
        return map;
    }
}
