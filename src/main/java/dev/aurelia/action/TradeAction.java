package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Executes {@code POST /action/trade} via authentic {@link MerchantMenu} and {@link MerchantOffers}
 * for Villagers and Wandering Traders, supporting {@code mode: "list"} and {@code mode: "buy"}
 * with inventory validation, stock updates, villager XP progression, and {@link SafetyGuard} rare-item checks.
 */
public final class TradeAction implements CompanionAction {

    private static final double SURVIVAL_REACH = 4.5;

    private final String id;
    private final BridgeState.TradeActionRequest request;

    private boolean navigating = false;
    @Nullable
    private Integer resolvedVillagerId = null;

    public TradeAction(String id, BridgeState.TradeActionRequest request) {
        this.id = id;
        this.request = request;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "trade";
    }

    @Override
    public String statusLabel() {
        return "trading";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();

        AbstractVillager villager = resolveVillager(companion, level);
        if (villager == null || !villager.isAlive() || villager.isRemoved()) {
            return ActionTickResult.failed("villager_not_found", "No matching Villager or Wandering Trader found nearby", summary());
        }
        resolvedVillagerId = villager.getId();

        // Check foreign claim at villager position
        BlockPos pos = villager.blockPosition();
        SafetyGuard.SafetyDecision claimDecision = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                level.dimension().location().toString(),
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                "minecraft:air",
                false,
                request.confirmationId()
        );
        if (!claimDecision.allowed()) {
            return ActionTickResult.failed(claimDecision.code(), claimDecision.reason(), Map.of(
                    "hard_denied", claimDecision.hardDenied()
            ));
        }

        // Navigate within survival reach
        if (companion.getEyePosition().distanceTo(villager.getEyePosition()) > SURVIVAL_REACH) {
            if (!navigating) {
                ctx.locomotion().setTarget(villager.position(), 3.0, false, true, true, request.confirmationId());
                navigating = true;
            } else {
                ctx.locomotion().updateGoal(villager.position());
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(villager.getEyePosition()) > SURVIVAL_REACH) {
                    return ActionTickResult.failed(
                            outcome.errorCode() != null ? outcome.errorCode() : "target_unreachable",
                            outcome.message() != null ? outcome.message() : "Could not reach villager to trade",
                            summary()
                    );
                }
            }
            return ActionTickResult.running();
        }

        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }

        LocomotionController.facePoint(companion, villager.getEyePosition());

        if (villager.getTradingPlayer() != null && villager.getTradingPlayer() != companion) {
            return ActionTickResult.failed("villager_busy", "Villager is currently trading with another player", summary());
        }

        String mode = request.mode() == null ? "list" : request.mode().trim().toLowerCase(Locale.ROOT);
        villager.setTradingPlayer(companion);
        MerchantMenu menu = new MerchantMenu(0, companion.getInventory(), villager);
        try {
            MerchantOffers offers = menu.getOffers();
            if ("list".equals(mode)) {
                return listOffers(companion, villager, offers);
            }
            if ("buy".equals(mode)) {
                return buyOffer(companion, villager, menu, offers, ctx.safetyGuard());
            }
            return ActionTickResult.failed("invalid_mode", "Unknown trade mode '" + mode + "'. Use list or buy.", summary());
        } finally {
            returnMenuPaymentSlots(companion, menu);
            menu.removed(companion);
            if (villager.getTradingPlayer() == companion) {
                villager.setTradingPlayer(null);
            }
        }
    }

    private ActionTickResult listOffers(SyntheticPlayer companion, AbstractVillager villager, MerchantOffers offers) {
        List<Map<String, Object>> list = new ArrayList<>(offers.size());
        for (int i = 0; i < offers.size(); i++) {
            MerchantOffer offer = offers.get(i);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("index", i);
            entry.put("cost_a", stackSummary(offer.getCostA()));
            ItemStack costB = offer.getCostB();
            entry.put("cost_b", costB.isEmpty() ? null : stackSummary(costB));
            entry.put("result", stackSummary(offer.getResult()));
            entry.put("uses", offer.getUses());
            entry.put("max_uses", offer.getMaxUses());
            entry.put("out_of_stock", offer.isOutOfStock());
            entry.put("xp", offer.getXp());
            entry.put("affordable", !offer.isOutOfStock() && canAfford(companion.getInventory(), offer));
            list.add(entry);
        }

        Map<String, Object> details = villagerMeta(villager);
        details.put("mode", "list");
        details.put("offer_count", list.size());
        details.put("offers", list);
        return ActionTickResult.completed(details);
    }

    private ActionTickResult buyOffer(
            SyntheticPlayer companion,
            AbstractVillager villager,
            MerchantMenu menu,
            MerchantOffers offers,
            SafetyGuard safetyGuard
    ) {
        if (request.offerIndex() == null) {
            return ActionTickResult.failed("missing_offer_index", "offer_index is required for mode=buy", summary());
        }
        int offerIndex = request.offerIndex();
        if (offerIndex < 0 || offerIndex >= offers.size()) {
            return ActionTickResult.failed("invalid_offer_index", "offer_index " + offerIndex + " out of range (0.." + (offers.size() - 1) + ")", summary());
        }

        MerchantOffer offer = offers.get(offerIndex);
        if (offer.isOutOfStock()) {
            return ActionTickResult.failed("out_of_stock", "Requested villager offer is out of stock", summary());
        }

        // Check SafetyGuard rare-item lock on payment items
        ItemStack costA = offer.getCostA();
        if (!costA.isEmpty()) {
            String costAId = BuiltInRegistries.ITEM.getKey(costA.getItem()).toString();
            SafetyGuard.SafetyDecision d = safetyGuard.evaluateRareItem(costAId, costA.getRarity().name(), request.confirmationId());
            if (!d.allowed()) {
                return ActionTickResult.failed(d.code(), d.reason(), Map.of(
                        "item_id", costAId,
                        "requires_confirmation", true,
                        "scope", SafetyGuard.itemScopeKey(costAId)
                ));
            }
        }
        ItemStack costB = offer.getCostB();
        if (!costB.isEmpty()) {
            String costBId = BuiltInRegistries.ITEM.getKey(costB.getItem()).toString();
            SafetyGuard.SafetyDecision d = safetyGuard.evaluateRareItem(costBId, costB.getRarity().name(), request.confirmationId());
            if (!d.allowed()) {
                return ActionTickResult.failed(d.code(), d.reason(), Map.of(
                        "item_id", costBId,
                        "requires_confirmation", true,
                        "scope", SafetyGuard.itemScopeKey(costBId)
                ));
            }
        }

        int desiredTrades = Math.clamp(request.count(), 1, 64);
        int executed = 0;
        int totalReceived = 0;
        String resultId = BuiltInRegistries.ITEM.getKey(offer.getResult().getItem()).toString();
        String failureReason = null;

        Inventory inv = companion.getInventory();
        for (int i = 0; i < desiredTrades; i++) {
            if (offer.isOutOfStock()) {
                failureReason = executed == 0 ? "out_of_stock" : "stock_exhausted";
                break;
            }
            if (!loadPaymentIntoMenu(inv, menu, offer)) {
                failureReason = executed == 0 ? "insufficient_items" : "ingredients_exhausted";
                break;
            }

            menu.setSelectionHint(offerIndex);
            menu.slotsChanged(menu.getSlot(0).container);
            ItemStack resultStack = menu.getSlot(2).getItem();
            if (resultStack.isEmpty()) {
                returnMenuPaymentSlots(companion, menu);
                failureReason = executed == 0 ? "trade_rejected" : null;
                break;
            }

            ItemStack taken = resultStack.copy();
            menu.getSlot(2).set(ItemStack.EMPTY);
            menu.getSlot(2).onTake(companion, taken);
            totalReceived += taken.getCount();
            giveOrDrop(companion, taken);
            returnMenuPaymentSlots(companion, menu);
            executed++;
        }

        if (executed == 0) {
            return ActionTickResult.failed(
                    failureReason != null ? failureReason : "trade_failed",
                    "Could not execute trade #" + offerIndex + " (" + failureReason + ")",
                    villagerMeta(villager)
            );
        }

        Map<String, Object> details = villagerMeta(villager);
        details.put("mode", "buy");
        details.put("offer_index", offerIndex);
        details.put("trades_executed", executed);
        details.put("result_item", resultId);
        details.put("total_received", totalReceived);
        details.put("offer_uses", offer.getUses());
        details.put("offer_max_uses", offer.getMaxUses());
        details.put("out_of_stock", offer.isOutOfStock());
        if (failureReason != null) {
            details.put("stopped_early_reason", failureReason);
        }
        return ActionTickResult.completed(details);
    }

    private boolean loadPaymentIntoMenu(Inventory inv, MerchantMenu menu, MerchantOffer offer) {
        returnMenuPaymentSlots(inv, menu);
        ItemCost costA = offer.getItemCostA();
        Optional<ItemCost> costBOpt = offer.getItemCostB();

        ItemStack payA = extractMatching(inv, costA, offer.getCostA().getCount());
        if (payA.isEmpty()) {
            return false;
        }
        ItemStack payB = ItemStack.EMPTY;
        if (costBOpt.isPresent()) {
            ItemCost costB = costBOpt.get();
            payB = extractMatching(inv, costB, costB.count());
            if (payB.isEmpty()) {
                // Refund payA cleanly
                if (!inv.add(payA)) {
                    // Should not happen since we just extracted from inv
                }
                return false;
            }
        }

        menu.getSlot(0).set(payA);
        menu.getSlot(1).set(payB);
        return true;
    }

    private static ItemStack extractMatching(Inventory inv, ItemCost cost, int requiredCount) {
        int available = 0;
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (!s.isEmpty() && cost.test(s)) {
                available += s.getCount();
            }
        }
        if (available < requiredCount) {
            return ItemStack.EMPTY;
        }

        ItemStack accumulated = ItemStack.EMPTY;
        int remaining = requiredCount;
        for (int i = 0; i < inv.items.size() && remaining > 0; i++) {
            ItemStack s = inv.items.get(i);
            if (s.isEmpty() || !cost.test(s)) {
                continue;
            }
            int take = Math.min(remaining, s.getCount());
            if (accumulated.isEmpty()) {
                accumulated = s.copyWithCount(take);
            } else {
                accumulated.grow(take);
            }
            s.shrink(take);
            if (s.isEmpty()) {
                inv.items.set(i, ItemStack.EMPTY);
            }
            remaining -= take;
        }
        return accumulated;
    }

    private static boolean canAfford(Inventory inv, MerchantOffer offer) {
        if (!hasMatchingCount(inv, offer.getItemCostA(), offer.getCostA().getCount())) {
            return false;
        }
        return offer.getItemCostB()
                .map(costB -> hasMatchingCount(inv, costB, costB.count()))
                .orElse(true);
    }

    private static boolean hasMatchingCount(Inventory inv, ItemCost cost, int needed) {
        int total = 0;
        for (ItemStack s : inv.items) {
            if (!s.isEmpty() && cost.test(s)) {
                total += s.getCount();
                if (total >= needed) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void returnMenuPaymentSlots(SyntheticPlayer companion, MerchantMenu menu) {
        for (int slotIdx = 0; slotIdx <= 1; slotIdx++) {
            ItemStack leftover = menu.getSlot(slotIdx).getItem();
            if (!leftover.isEmpty()) {
                giveOrDrop(companion, leftover.copy());
                menu.getSlot(slotIdx).set(ItemStack.EMPTY);
            }
        }
    }

    private static void returnMenuPaymentSlots(Inventory inv, MerchantMenu menu) {
        for (int slotIdx = 0; slotIdx <= 1; slotIdx++) {
            ItemStack leftover = menu.getSlot(slotIdx).getItem();
            if (!leftover.isEmpty()) {
                inv.add(leftover.copy());
                menu.getSlot(slotIdx).set(ItemStack.EMPTY);
            }
        }
    }

    private static void giveOrDrop(SyntheticPlayer companion, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        if (!companion.getInventory().add(stack)) {
            companion.drop(stack, false);
        }
    }

    @Nullable
    private AbstractVillager resolveVillager(SyntheticPlayer companion, ServerLevel level) {
        Integer targetId = request.entityId() != null ? request.entityId() : resolvedVillagerId;
        if (targetId != null) {
            Entity entity = level.getEntity(targetId);
            return entity instanceof AbstractVillager av ? av : null;
        }

        double radius = Math.clamp(request.radius(), 1.0, 48.0);
        String professionFilter = request.profession() != null ? request.profession().trim().toLowerCase(Locale.ROOT) : null;
        String itemFilter = request.itemId() != null ? request.itemId().trim().toLowerCase(Locale.ROOT) : null;

        List<AbstractVillager> candidates = level.getEntitiesOfClass(
                AbstractVillager.class,
                companion.getBoundingBox().inflate(radius),
                v -> v.isAlive() && !v.isRemoved()
        );
        return candidates.stream()
                .filter(v -> matchesProfession(v, professionFilter))
                .filter(v -> matchesOfferItem(v, itemFilter))
                .min(Comparator.comparingDouble(companion::distanceToSqr))
                .orElse(null);
    }

    private static boolean matchesProfession(AbstractVillager villager, @Nullable String filter) {
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        if (!(villager instanceof Villager v)) {
            return filter.contains("wandering");
        }
        String prof = BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession()).toString();
        return prof.equals(filter) || prof.endsWith(":" + filter);
    }

    private static boolean matchesOfferItem(AbstractVillager villager, @Nullable String itemFilter) {
        if (itemFilter == null || itemFilter.isEmpty()) {
            return true;
        }
        for (MerchantOffer offer : villager.getOffers()) {
            String resultId = BuiltInRegistries.ITEM.getKey(offer.getResult().getItem()).toString();
            if (resultId.equals(itemFilter)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> villagerMeta(AbstractVillager villager) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("entity_id", villager.getId());
        map.put("entity_type", BuiltInRegistries.ENTITY_TYPE.getKey(villager.getType()).toString());
        if (villager instanceof Villager v) {
            map.put("profession", BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession()).toString());
            map.put("villager_level", v.getVillagerData().getLevel());
        } else {
            map.put("profession", "wandering_trader");
        }
        return map;
    }

    private static Map<String, Object> stackSummary(ItemStack stack) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        map.put("count", stack.getCount());
        map.put("display_name", stack.getHoverName().getString());
        return map;
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("mode", request.mode());
        if (request.entityId() != null) {
            map.put("entity_id", request.entityId());
        }
        if (request.offerIndex() != null) {
            map.put("offer_index", request.offerIndex());
        }
        map.put("count", request.count());
        return map;
    }
}
