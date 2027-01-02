package dev.aurelia.autonomy;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.adapter.grave.GraveRecoveryGuard;
import dev.aurelia.combat.CombatController;
import dev.aurelia.combat.GearEvaluator;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.SkillTreeProvider;
import dev.aurelia.provider.SkillTreeRegistry;
import dev.aurelia.provider.StorageProvider;
import dev.aurelia.safety.ConfirmationManager;
import dev.aurelia.storage.UnifiedStorageService;
import dev.aurelia.survival.FoodSelector;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Builds compact, bounded {@link OpportunityItem.OpportunitySnapshot} payloads for {@code partner}
 * autonomy mode by querying live subsystems and optional adapters with full exception isolation.
 */
public final class OpportunitySnapshotBuilder {

    public static final double FULL_BOTTLENECK_RATIO = 0.85;
    public static final int LOW_FOOD_THRESHOLD = 8;
    public static final int LOW_TORCH_THRESHOLD = 8;
    public static final double LOW_DURABILITY_RATIO = 0.15;

    private final AdapterRegistry adapterRegistry;
    private final UnifiedStorageService storageService;
    private final WorldMemoryStore worldMemoryStore;
    private final ConfirmationManager confirmationManager;
    private final FoodSelector foodSelector;
    private final Supplier<Set<String>> rareItemsSupplier;
    private final BooleanSupplier preferNewFoodsSupplier;
    private final IntSupplier maxOpportunitiesSupplier;
    @Nullable
    private final SkillTreeRegistry skillTreeRegistry;

    public OpportunitySnapshotBuilder(
            AdapterRegistry adapterRegistry,
            UnifiedStorageService storageService,
            WorldMemoryStore worldMemoryStore,
            ConfirmationManager confirmationManager,
            FoodSelector foodSelector,
            Supplier<Set<String>> rareItemsSupplier,
            BooleanSupplier preferNewFoodsSupplier,
            IntSupplier maxOpportunitiesSupplier
    ) {
        this(
                adapterRegistry,
                storageService,
                worldMemoryStore,
                confirmationManager,
                foodSelector,
                rareItemsSupplier,
                preferNewFoodsSupplier,
                maxOpportunitiesSupplier,
                null
        );
    }

    public OpportunitySnapshotBuilder(
            AdapterRegistry adapterRegistry,
            UnifiedStorageService storageService,
            WorldMemoryStore worldMemoryStore,
            ConfirmationManager confirmationManager,
            FoodSelector foodSelector,
            Supplier<Set<String>> rareItemsSupplier,
            BooleanSupplier preferNewFoodsSupplier,
            IntSupplier maxOpportunitiesSupplier,
            @Nullable SkillTreeRegistry skillTreeRegistry
    ) {
        this.adapterRegistry = adapterRegistry;
        this.storageService = storageService;
        this.worldMemoryStore = worldMemoryStore;
        this.confirmationManager = confirmationManager;
        this.foodSelector = foodSelector;
        this.rareItemsSupplier = rareItemsSupplier;
        this.preferNewFoodsSupplier = preferNewFoodsSupplier;
        this.maxOpportunitiesSupplier = maxOpportunitiesSupplier;
        this.skillTreeRegistry = skillTreeRegistry;
    }

    /**
     * Captures a bounded {@link OpportunityItem.OpportunitySnapshot} on the Minecraft server thread.
     */
    public OpportunityItem.OpportunitySnapshot build(
            SyntheticPlayer companion,
            MinecraftServer server,
            String autonomyMode,
            boolean trustedMode,
            int idleSeconds
    ) {
        long gameTime = server.overworld().getGameTime();
        String nowIso = Instant.now().toString();
        Set<String> rareItems = rareItemsSupplier.get() == null ? Set.of() : rareItemsSupplier.get();
        int maxItems = Math.clamp(maxOpportunitiesSupplier.getAsInt(), 3, 25);

        List<OpportunityItem> candidates = new ArrayList<>();

        // 1. Base & safety alerts (highest priority)
        collectSafetyConfirmations(candidates, trustedMode);
        collectDeathAndGraveAlerts(candidates, companion, server, trustedMode);

        // 2. Open FTB Quests & unclaimed rewards
        collectQuestOpportunities(candidates, companion, trustedMode);

        // 3. Backpack & main inventory bottlenecks
        collectStorageBottlenecks(candidates, companion, rareItems, trustedMode);

        // 4. Gear upgrades (inventory + base_chest_map + optional Apotheosis metadata)
        collectGearUpgrades(candidates, companion, rareItems, trustedMode);

        // 5. Unspent Corail Tombstone perk points
        collectUnspentPerks(candidates, companion, server, trustedMode);

        // 6. Consumables, low durability, and uneaten food variety
        collectConsumablesAndDurability(candidates, companion, trustedMode);

        candidates.sort(Comparator.comparingInt(item -> priorityRank(item.priority())));
        List<OpportunityItem> bounded = candidates.size() > maxItems
                ? new ArrayList<>(candidates.subList(0, maxItems))
                : candidates;

        return new OpportunityItem.OpportunitySnapshot(
                gameTime,
                nowIso,
                autonomyMode,
                trustedMode,
                idleSeconds,
                bounded,
                OpportunityPolicy.computeSummaryCounts(bounded)
        );
    }

    private void collectSafetyConfirmations(List<OpportunityItem> out, boolean trustedMode) {
        try {
            List<ConfirmationManager.ConfirmationRequest> pending = confirmationManager.listPending();
            for (ConfirmationManager.ConfirmationRequest req : pending) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("confirmation_id", req.id());
                meta.put("action", req.action());
                meta.put("scope", req.scopeKey());
                meta.put("expires_at", req.expiresAt().toString());
                out.add(OpportunityPolicy.create(
                        "safety:confirm:" + req.id(),
                        "safety",
                        OpportunityPolicy.IMPACT_BASE_EXPENSIVE,
                        trustedMode,
                        "high",
                        "Pending safety confirmation " + req.id(),
                        req.summary(),
                        "remind_player_or_wait_for_confirmation",
                        meta
                ));
            }
        } catch (Throwable ignored) {
        }
    }

    private void collectDeathAndGraveAlerts(
            List<OpportunityItem> out,
            SyntheticPlayer companion,
            MinecraftServer server,
            boolean trustedMode
    ) {
        boolean awaitingRespawn = GraveRecoveryGuard.deferRecovery(companion);
        try {
            worldMemoryStore.latestDeath().ifPresent(death -> {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("dimension", death.dimension());
                meta.put("x", death.x());
                meta.put("y", death.y());
                meta.put("z", death.z());
                meta.put("cause", death.cause());
                meta.put("timestamp", death.timestamp());
                if (awaitingRespawn) {
                    meta.put("recovery_locked", true);
                    meta.put("await_respawn", true);
                }
                out.add(OpportunityPolicy.create(
                        "base:death:" + death.dimension(),
                        "base_alert",
                        OpportunityPolicy.IMPACT_PERSONAL_LOW,
                        trustedMode,
                        "high",
                        "Recent death location recorded",
                        String.format(Locale.ROOT, "Died in %s at (%.0f, %.0f, %.0f) from %s.",
                                death.dimension(), death.x(), death.y(), death.z(), death.cause())
                                + (awaitingRespawn
                                ? " Respawn first (POST /action/respawn); grave recovery is locked until respawn."
                                : ""),
                        awaitingRespawn ? "respawn_before_grave_recovery" : "check_grave_recovery",
                        meta
                ));
            });
        } catch (Throwable ignored) {
        }

        // Check active grave/corpse adapters safely
        for (String adapterId : List.of("tombstone", "corpse")) {
            try {
                AdapterRegistry.CallResult res = adapterRegistry.callAdapter(adapterId, "list_graves", Map.of(), companion, server);
                if (!res.ok()) {
                    continue;
                }
                Object gravesObj = res.data().get("graves");
                if (gravesObj instanceof List<?> list && !list.isEmpty()) {
                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("adapter_id", adapterId);
                    meta.put("grave_count", list.size());
                    if (awaitingRespawn) {
                        meta.put("recovery_locked", true);
                        meta.put("await_respawn", true);
                    }
                    out.add(OpportunityPolicy.create(
                            "base:grave:" + adapterId,
                            "base_alert",
                            OpportunityPolicy.IMPACT_PERSONAL_LOW,
                            trustedMode,
                            "high",
                            "Unrecovered grave/corpse (" + adapterId + ")",
                            list.size() + " recoverable grave(s)/corpse(s) detected via " + adapterId + "."
                                    + (awaitingRespawn
                                    ? " Locked until respawn: call POST /action/respawn first, then recover_grave."
                                    : ""),
                            awaitingRespawn ? "respawn_before_grave_recovery" : "recover_grave",
                            meta
                    ));
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void collectQuestOpportunities(List<OpportunityItem> out, SyntheticPlayer companion, boolean trustedMode) {
        try {
            MuseModAdapter.QuestOpportunitySummary qSummary = adapterRegistry.summarizeOpenQuests(companion, 3);
            if (qSummary == null) {
                return;
            }
            for (Map<String, Object> row : qSummary.unclaimedRewards()) {
                String qId = String.valueOf(row.get("quest_id"));
                String title = String.valueOf(row.get("title"));
                Map<String, Object> meta = new LinkedHashMap<>(row);
                meta.put("team_name", qSummary.teamName());
                out.add(OpportunityPolicy.create(
                        "quest:unclaimed:" + qId,
                        "quest",
                        OpportunityPolicy.IMPACT_PERSONAL_LOW,
                        trustedMode,
                        "high",
                        "Unclaimed quest reward: " + title,
                        row.get("unclaimed_rewards") + " reward(s) ready to claim in chapter '" + row.get("chapter_title") + "'.",
                        "POST /quests/claim",
                        meta
                ));
            }
            for (Map<String, Object> row : qSummary.openQuests()) {
                String qId = String.valueOf(row.get("quest_id"));
                String title = String.valueOf(row.get("title"));
                Map<String, Object> meta = new LinkedHashMap<>(row);
                meta.put("team_name", qSummary.teamName());
                out.add(OpportunityPolicy.create(
                        "quest:open:" + qId,
                        "quest",
                        OpportunityPolicy.IMPACT_PERSONAL_LOW,
                        trustedMode,
                        "medium",
                        "Open quest: " + title,
                        "Actionable quest in chapter '" + row.get("chapter_title") + "' (" + row.get("progress_pct") + "%).",
                        "GET /quests/progress?quest_id=" + qId,
                        meta
                ));
            }
        } catch (Throwable ignored) {
        }
    }

    private void collectStorageBottlenecks(
            List<OpportunityItem> out,
            SyntheticPlayer companion,
            Set<String> rareItems,
            boolean trustedMode
    ) {
        try {
            Inventory inv = companion.getInventory();
            int used = 0;
            int total = inv.items.size();
            for (int i = 0; i < total; i++) {
                if (!inv.items.get(i).isEmpty()) {
                    used++;
                }
            }
            if (total > 0 && ((double) used / total) >= FULL_BOTTLENECK_RATIO) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("used_slots", used);
                meta.put("total_slots", total);
                meta.put("fill_ratio", round2((double) used / total));
                out.add(OpportunityPolicy.create(
                        "inventory:full",
                        "inventory",
                        OpportunityPolicy.IMPACT_PERSONAL_LOW,
                        trustedMode,
                        "medium",
                        "Main inventory nearly full",
                        used + "/" + total + " inventory slots used; consider depositing surplus items.",
                        "organize_or_deposit_inventory",
                        meta
                ));
            }

            StorageProvider.BackpackStats bp = storageService.summarizeBackpacks(companion);
            if (bp != null && bp.totalSlots() > 0 && ((double) bp.usedSlots() / bp.totalSlots()) >= FULL_BOTTLENECK_RATIO) {
                boolean hasUpgradeMaterial = countItemInInventory(inv, "minecraft:iron_ingot") >= 8
                        || countItemInInventory(inv, "minecraft:gold_ingot") >= 8
                        || countItemInInventory(inv, "minecraft:diamond") >= 8;
                String upgradeImpact = hasUpgradeMaterial && OpportunityPolicy.isRareItem("minecraft:diamond", rareItems)
                        ? OpportunityPolicy.IMPACT_BASE_EXPENSIVE
                        : OpportunityPolicy.IMPACT_PERSONAL_LOW;
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("used_slots", bp.usedSlots());
                meta.put("total_slots", bp.totalSlots());
                meta.put("fill_ratio", round2((double) bp.usedSlots() / bp.totalSlots()));
                meta.put("sources", bp.sources());
                meta.put("upgrade_materials_hint", hasUpgradeMaterial);
                out.add(OpportunityPolicy.create(
                        "backpack:full",
                        "backpack",
                        upgradeImpact,
                        trustedMode,
                        "medium",
                        "Backpack nearly full",
                        bp.usedSlots() + "/" + bp.totalSlots() + " backpack slots used."
                                + (hasUpgradeMaterial ? " Upgrade materials may be available." : ""),
                        "organize_or_upgrade_backpack",
                        meta
                ));
            }
        } catch (Throwable ignored) {
        }
    }

    private void collectGearUpgrades(
            List<OpportunityItem> out,
            SyntheticPlayer companion,
            Set<String> rareItems,
            boolean trustedMode
    ) {
        try {
            // Check armor slots against inventory
            List<GearEvaluator.ItemGearProfile> invProfiles = CombatController.collectInventoryProfiles(companion);
            Map<EquipmentSlot, GearEvaluator.GearSlot> slotMap = Map.of(
                    EquipmentSlot.HEAD, GearEvaluator.GearSlot.HEAD,
                    EquipmentSlot.CHEST, GearEvaluator.GearSlot.CHEST,
                    EquipmentSlot.LEGS, GearEvaluator.GearSlot.LEGS,
                    EquipmentSlot.FEET, GearEvaluator.GearSlot.FEET
            );
            for (Map.Entry<EquipmentSlot, GearEvaluator.GearSlot> entry : slotMap.entrySet()) {
                ItemStack equipped = companion.getItemBySlot(entry.getKey());
                double currentScore = equipped.isEmpty()
                        ? -1.0
                        : GearEvaluator.scoreArmor(CombatController.buildGearProfile(companion, -1, equipped), entry.getValue());
                GearEvaluator.selectBestArmor(invProfiles, entry.getValue()).ifPresent(best -> {
                    if (best.score() > currentScore + 0.5) {
                        ItemStack candidate = companion.getInventory().getItem(best.item().inventorySlot());
                        MuseModAdapter.GearMetadata apothMeta = adapterRegistry.inspectGearMetadata(candidate);
                        String impact = OpportunityPolicy.classifyGearUpgrade(false, best.item().itemId(), rareItems);
                        Map<String, Object> meta = new LinkedHashMap<>();
                        meta.put("slot", entry.getKey().getName());
                        meta.put("item_id", best.item().itemId());
                        meta.put("inventory_slot", best.item().inventorySlot());
                        meta.put("current_score", round2(Math.max(0.0, currentScore)));
                        meta.put("candidate_score", round2(best.score()));
                        if (apothMeta != null) {
                            meta.put("apotheosis", apothMeta.toResponseMap());
                        }
                        out.add(OpportunityPolicy.create(
                                "gear:upgrade:" + entry.getKey().getName(),
                                "gear",
                                impact,
                                trustedMode,
                                "medium",
                                "Better " + entry.getKey().getName() + " armor in inventory",
                                best.item().itemId() + " scores " + round2(best.score())
                                        + " vs equipped " + round2(Math.max(0.0, currentScore))
                                        + (apothMeta != null && apothMeta.rarityId() != null ? " (" + apothMeta.rarityId() + ")" : "") + ".",
                                "POST /action/equip",
                                meta
                        ));
                    }
                });
            }

            // Check mainhand weapon upgrade
            ItemStack mainHand = companion.getMainHandItem();
            double currentWeaponScore = mainHand.isEmpty()
                    ? -1.0
                    : GearEvaluator.scoreMeleeWeapon(CombatController.buildGearProfile(companion, -1, mainHand), GearEvaluator.TargetType.GENERIC);
            GearEvaluator.selectBestMelee(invProfiles, GearEvaluator.TargetType.GENERIC).ifPresent(best -> {
                if (best.score() > currentWeaponScore + 1.0 && best.item().inventorySlot() != companion.getInventory().selected) {
                    ItemStack candidate = companion.getInventory().getItem(best.item().inventorySlot());
                    MuseModAdapter.GearMetadata apothMeta = adapterRegistry.inspectGearMetadata(candidate);
                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("slot", "mainhand");
                    meta.put("item_id", best.item().itemId());
                    meta.put("inventory_slot", best.item().inventorySlot());
                    meta.put("current_score", round2(Math.max(0.0, currentWeaponScore)));
                    meta.put("candidate_score", round2(best.score()));
                    if (apothMeta != null) {
                        meta.put("apotheosis", apothMeta.toResponseMap());
                    }
                    out.add(OpportunityPolicy.create(
                            "gear:upgrade:mainhand",
                            "gear",
                            OpportunityPolicy.IMPACT_PERSONAL_LOW,
                            trustedMode,
                            "medium",
                            "Stronger weapon in inventory",
                            best.item().itemId() + " scores " + round2(best.score())
                                    + " vs held " + round2(Math.max(0.0, currentWeaponScore))
                                    + (apothMeta != null && apothMeta.rarityId() != null ? " (" + apothMeta.rarityId() + ")" : "") + ".",
                            "POST /action/equip",
                            meta
                    ));
                }
            });

            // Check base_chest_map for rare/high-value upgrades stored in base chests
            for (String rareId : rareItems) {
                var search = storageService.search(companion,
                        new UnifiedStorageService.SearchRequest(rareId, null, 48.0,
                                List.of(UnifiedStorageService.TIER_BASE_CHEST_MAP), 1));
                if (!search.matches().isEmpty()) {
                    var match = search.matches().getFirst();
                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("item_id", match.itemId());
                    meta.put("count", match.count());
                    meta.put("dimension", match.dimension());
                    meta.put("source_tier", match.tier());
                    out.add(OpportunityPolicy.create(
                            "gear:base_rare:" + match.itemId(),
                            "gear",
                            OpportunityPolicy.IMPACT_BASE_EXPENSIVE,
                            trustedMode,
                            "low",
                            "Rare resource stored in base chest",
                            match.count() + "x " + match.itemId() + " indexed in base storage (requires approval/trust before using).",
                            "propose_use_to_player",
                            meta
                    ));
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void collectUnspentPerks(
            List<OpportunityItem> out,
            SyntheticPlayer companion,
            MinecraftServer server,
            boolean trustedMode
    ) {
        try {
            AdapterRegistry.CallResult res = adapterRegistry.callAdapter("tombstone", "list_perks", Map.of(), companion, server);
            if (!res.ok()) {
                return;
            }
            Object pointsObj = res.data().get("available_points");
            int points = pointsObj instanceof Number n ? n.intValue() : 0;
            if (points > 0) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("available_points", points);
                meta.put("adapter_id", "tombstone");
                out.add(OpportunityPolicy.create(
                        "perks:tombstone:unspent",
                        "perk",
                        OpportunityPolicy.IMPACT_PERSONAL_LOW,
                        trustedMode,
                        "medium",
                        "Unspent Corail Tombstone perk points",
                        points + " Knowledge of Death perk point(s) ready to allocate.",
                        "POST /adapters/call (tombstone:list_perks)",
                        meta
                ));
            }
        } catch (Throwable ignored) {
        }

        if (skillTreeRegistry != null) {
            try {
                for (SkillTreeProvider.UnspentPerkSummary summary : skillTreeRegistry.summarizeAllUnspent(companion)) {
                    if (summary.upgradeableCount() <= 0 && summary.availablePoints() <= 0) {
                        continue;
                    }
                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("provider_id", summary.providerId());
                    meta.put("available_points", summary.availablePoints());
                    meta.put("upgradeable_count", summary.upgradeableCount());
                    if (!summary.highlights().isEmpty()) {
                        meta.put("highlights", summary.highlights());
                    }
                    out.add(OpportunityPolicy.create(
                            "perks:" + summary.providerId() + ":unspent",
                            "perk",
                            OpportunityPolicy.IMPACT_PERSONAL_LOW,
                            trustedMode,
                            "medium",
                            "Unspent skill/ability upgrades (" + summary.providerId() + ")",
                            summary.availablePoints() + " point(s) available; "
                                    + summary.upgradeableCount() + " ability upgrade(s) ready in " + summary.providerId() + ".",
                            "POST /adapters/call (" + summary.providerId() + ":upgrade_ability)",
                            meta
                    ));
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void collectConsumablesAndDurability(
            List<OpportunityItem> out,
            SyntheticPlayer companion,
            boolean trustedMode
    ) {
        try {
            Inventory inv = companion.getInventory();
            int foodCount = 0;
            int torchCount = 0;
            @Nullable String uneatenFoodId = null;
            boolean checkNewFoods = preferNewFoodsSupplier.getAsBoolean();

            for (int i = 0; i < inv.items.size(); i++) {
                ItemStack stack = inv.items.get(i);
                if (stack.isEmpty()) {
                    continue;
                }
                if (stack.has(DataComponents.FOOD)) {
                    foodCount += stack.getCount();
                    if (checkNewFoods && uneatenFoodId == null) {
                        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                        if (!foodSelector.hasEaten(id)) {
                            uneatenFoodId = id;
                        }
                    }
                }
                if (stack.is(Items.TORCH) || stack.is(Items.SOUL_TORCH)) {
                    torchCount += stack.getCount();
                }
                checkLowDurability(out, stack, "inventory:" + i, trustedMode);
            }

            for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND}) {
                checkLowDurability(out, companion.getItemBySlot(slot), slot.getName(), trustedMode);
            }

            if (foodCount < LOW_FOOD_THRESHOLD) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("food_count", foodCount);
                meta.put("threshold", LOW_FOOD_THRESHOLD);
                out.add(OpportunityPolicy.create(
                        "consumable:low_food",
                        "consumable",
                        OpportunityPolicy.IMPACT_PERSONAL_LOW,
                        trustedMode,
                        "medium",
                        "Low food supply",
                        "Only " + foodCount + " food item(s) carried (threshold " + LOW_FOOD_THRESHOLD + ").",
                        "gather_or_craft_food",
                        meta
                ));
            }
            if (torchCount < LOW_TORCH_THRESHOLD) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("torch_count", torchCount);
                meta.put("threshold", LOW_TORCH_THRESHOLD);
                out.add(OpportunityPolicy.create(
                        "consumable:low_torches",
                        "consumable",
                        OpportunityPolicy.IMPACT_PERSONAL_LOW,
                        trustedMode,
                        "low",
                        "Low torch supply",
                        "Only " + torchCount + " torch(es) carried (threshold " + LOW_TORCH_THRESHOLD + ").",
                        "craft_torches",
                        meta
                ));
            }
            if (uneatenFoodId != null) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("item_id", uneatenFoodId);
                out.add(OpportunityPolicy.create(
                        "consumable:new_food:" + uneatenFoodId,
                        "consumable",
                        OpportunityPolicy.IMPACT_PERSONAL_LOW,
                        trustedMode,
                        "low",
                        "New food available for variety bonus",
                        uneatenFoodId + " has not been eaten yet.",
                        "eat_new_food",
                        meta
                ));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void checkLowDurability(
            List<OpportunityItem> out,
            ItemStack stack,
            String slotLabel,
            boolean trustedMode
    ) {
        if (stack == null || stack.isEmpty() || !stack.isDamageableItem()) {
            return;
        }
        int max = stack.getMaxDamage();
        if (max <= 0) {
            return;
        }
        int remaining = max - stack.getDamageValue();
        double ratio = (double) remaining / max;
        if (ratio <= LOW_DURABILITY_RATIO) {
            String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("slot", slotLabel);
            meta.put("item_id", itemId);
            meta.put("remaining", remaining);
            meta.put("max_durability", max);
            meta.put("ratio", round2(ratio));
            out.add(OpportunityPolicy.create(
                    "consumable:durability:" + slotLabel,
                    "consumable",
                    OpportunityPolicy.IMPACT_PERSONAL_LOW,
                    trustedMode,
                    "high",
                    "Low durability: " + itemId,
                    slotLabel + " has " + remaining + "/" + max + " durability left (" + Math.round(ratio * 100) + "%).",
                    "repair_or_swap_gear",
                    meta
            ));
        }
    }

    private static int countItemInInventory(Inventory inv, String itemId) {
        int total = 0;
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (!stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(itemId)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static int priorityRank(String priority) {
        return switch (priority == null ? "medium" : priority) {
            case "high" -> 0;
            case "medium" -> 1;
            default -> 2;
        };
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
