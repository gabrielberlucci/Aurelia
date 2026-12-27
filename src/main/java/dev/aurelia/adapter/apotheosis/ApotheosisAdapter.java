package dev.aurelia.adapter.apotheosis;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.autonomy.OpportunityPolicy;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import dev.shadowsoffire.apotheosis.Apoth;
import dev.shadowsoffire.apotheosis.affix.Affix;
import dev.shadowsoffire.apotheosis.affix.AffixHelper;
import dev.shadowsoffire.apotheosis.affix.AffixInstance;
import dev.shadowsoffire.apotheosis.affix.reforging.ReforgingRecipe;
import dev.shadowsoffire.apotheosis.affix.reforging.ReforgingTableTile;
import dev.shadowsoffire.apotheosis.loot.LootCategory;
import dev.shadowsoffire.apotheosis.loot.LootController;
import dev.shadowsoffire.apotheosis.loot.LootRarity;
import dev.shadowsoffire.apotheosis.loot.RarityRegistry;
import dev.shadowsoffire.apotheosis.socket.SocketHelper;
import dev.shadowsoffire.apotheosis.socket.SocketedGems;
import dev.shadowsoffire.apotheosis.socket.gem.GemInstance;
import dev.shadowsoffire.apotheosis.tiers.GenContext;
import dev.shadowsoffire.apotheosis.tiers.WorldTier;
import dev.shadowsoffire.placebo.reload.DynamicHolder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.util.AttributeTooltipContext;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Optional Apotheosis adapter loaded strictly when {@code ModList.get().isLoaded("apotheosis")}.
 * Synchronizes the companion's {@link WorldTier} with the host player, exposes affix/gem socket
 * inspection via RPC and {@link GearMetadataProvider}, and supports {@code ReforgingTableTile}
 * inspection and reforging guarded by {@link SafetyGuard}.
 */
public final class ApotheosisAdapter implements MuseModAdapter, MuseModAdapter.GearMetadataProvider, MuseModAdapter.ProviderAware {

    public static final String ADAPTER_ID = "apotheosis";
    public static final String TARGET_MOD_ID = "apotheosis";
    public static final int MAX_TABLE_SEARCH_RADIUS = 16;
    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-apotheosis");
    private static final Set<String> EXPENSIVE_RARITIES = Set.of("rare", "epic", "mythic", "ancient");

    @Nullable
    private SafetyGuard safetyGuard;
    @Nullable
    private AdapterRegistry adapterRegistry;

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
        return List.of("world_tier_sync", "gear_affix_inspect", "gear_socket_inspect", "reforging_table");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.safetyGuard = context.safetyGuard();
        this.adapterRegistry = context.adapterRegistry();
    }

    @Override
    public void onCompanionJoin(SyntheticPlayer companion, MinecraftServer server) {
        ServerPlayer host = findHostOrNearestRealPlayer(companion, server);
        if (host == null) {
            return;
        }
        syncCompanionTierToHost(companion, host);
    }

    @Override
    public void onRealPlayerJoin(ServerPlayer realPlayer, SyntheticPlayer companion, MinecraftServer server) {
        if (realPlayer == null || realPlayer instanceof SyntheticPlayer || companion == null) {
            return;
        }
        syncCompanionTierToHost(companion, realPlayer);
    }

    @Override
    @Nullable
    public GearMetadata inspectGear(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        DynamicHolder<LootRarity> rarityHolder = AffixHelper.getRarity(stack);
        Map<DynamicHolder<Affix>, AffixInstance> affixMap = AffixHelper.getAffixes(stack);
        int sockets = SocketHelper.getSockets(stack);
        SocketedGems gems = SocketHelper.getGems(stack);
        if (!rarityHolder.isBound() && affixMap.isEmpty() && sockets <= 0 && gems.isEmpty()) {
            return null;
        }
        String rarityId = rarityHolder.isBound() ? rarityHolder.getId().toString() : null;
        int rarityRank = rarityHolder.isBound() ? rarityHolder.get().sortIndex() : -1;

        List<Map<String, Object>> affixRows = new ArrayList<>();
        for (Map.Entry<DynamicHolder<Affix>, AffixInstance> entry : affixMap.entrySet()) {
            AffixInstance inst = entry.getValue();
            if (inst == null || !inst.isValid()) {
                continue;
            }
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("id", entry.getKey().getId().toString());
            a.put("name", inst.getName(false).getString());
            a.put("level", inst.level());
            affixRows.add(a);
        }

        List<Map<String, Object>> gemRows = new ArrayList<>();
        int validGems = 0;
        for (GemInstance gem : gems) {
            if (gem == null || !gem.isValid()) {
                continue;
            }
            validGems++;
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("id", gem.gem().getId().toString());
            g.put("purity", gem.purity().getSerializedName());
            g.put("category", gem.category() != null && gem.category().getKey() != null
                    ? gem.category().getKey().toString() : "none");
            gemRows.add(g);
        }
        int emptySockets = Math.max(0, sockets - validGems);
        return new GearMetadata(ADAPTER_ID, rarityId, rarityRank, affixRows.size(), sockets, emptySockets, affixRows, gemRows);
    }

    @Override
    public AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        if (companion == null) {
            return AdapterRegistry.CallResult.failure("companion_offline", "Companion must be online.", id(), action);
        }
        String normalized = action.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "get_world_tier" -> handleGetWorldTier(companion, server, action);
            case "sync_world_tier" -> handleSyncWorldTier(companion, server, params, action);
            case "inspect_item" -> handleInspectItem(companion, params, action);
            case "inspect_equipped" -> handleInspectEquipped(companion, action);
            case "inspect_reforging_table" -> handleInspectReforgingTable(companion, params, action);
            case "reforge_item" -> handleReforgeItem(companion, params, action);
            default -> AdapterRegistry.CallResult.unsupported(id(), action);
        };
    }

    private AdapterRegistry.CallResult handleGetWorldTier(SyntheticPlayer companion, MinecraftServer server, String action) {
        WorldTier companionTier = WorldTier.getTier(companion);
        ServerPlayer host = findHostOrNearestRealPlayer(companion, server);
        WorldTier hostTier = host != null ? WorldTier.getTier(host) : null;

        List<String> unlocked = new ArrayList<>();
        for (WorldTier tier : WorldTier.values()) {
            if (WorldTier.isUnlocked(companion, tier)) {
                unlocked.add(tier.getSerializedName());
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("companion_tier", companionTier != null ? companionTier.getSerializedName() : null);
        data.put("host_player", host != null ? host.getGameProfile().getName() : null);
        data.put("host_tier", hostTier != null ? hostTier.getSerializedName() : null);
        data.put("in_sync", hostTier == null || companionTier == hostTier);
        data.put("unlocked_tiers", unlocked);
        return AdapterRegistry.CallResult.success(id(), action, "Read Apotheosis world tier.", data);
    }

    private AdapterRegistry.CallResult handleSyncWorldTier(
            SyntheticPlayer companion,
            MinecraftServer server,
            Map<String, Object> params,
            String action
    ) {
        String requested = stringParam(params, "tier");
        WorldTier previous = WorldTier.getTier(companion);
        WorldTier target;
        String source;

        if (requested != null) {
            target = parseWorldTier(requested);
            if (target == null) {
                return AdapterRegistry.CallResult.failure("invalid_tier",
                        "Unknown world tier '" + requested + "'. Use: haven, frontier, ascent, summit, pinnacle.",
                        id(), action);
            }
            boolean force = boolParam(params, "force", false);
            if (!force && !WorldTier.isUnlocked(companion, target)) {
                return AdapterRegistry.CallResult.failure("tier_locked",
                        "World tier '" + target.getSerializedName() + "' is not unlocked for companion.",
                        id(), action);
            }
            source = "explicit";
        } else {
            ServerPlayer host = findHostOrNearestRealPlayer(companion, server);
            if (host == null) {
                return AdapterRegistry.CallResult.failure("no_host_player",
                        "No real player online to sync World Tier from.", id(), action);
            }
            target = WorldTier.getTier(host);
            source = "host:" + host.getGameProfile().getName();
        }

        if (target != null && target != previous) {
            WorldTier.setTier(companion, target);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("previous_tier", previous != null ? previous.getSerializedName() : null);
        data.put("companion_tier", target != null ? target.getSerializedName() : null);
        data.put("source", source);
        data.put("changed", target != previous);
        return AdapterRegistry.CallResult.success(id(), action,
                "Companion World Tier is now " + (target != null ? target.getSerializedName() : "unknown") + ".", data);
    }

    private AdapterRegistry.CallResult handleInspectItem(
            SyntheticPlayer companion,
            Map<String, Object> params,
            String action
    ) {
        Integer slot = optionalIntParam(params, "slot");
        String hand = stringParam(params, "hand");
        ItemStack stack;
        String location;
        if (slot != null) {
            if (slot < 0 || slot >= companion.getInventory().getContainerSize()) {
                return AdapterRegistry.CallResult.failure("invalid_slot",
                        "slot must be between 0 and " + (companion.getInventory().getContainerSize() - 1) + ".", id(), action);
            }
            stack = companion.getInventory().getItem(slot);
            location = "inventory:" + slot;
        } else if ("off".equalsIgnoreCase(hand) || "off_hand".equalsIgnoreCase(hand)) {
            stack = companion.getOffhandItem();
            location = "hand:off";
        } else {
            stack = companion.getMainHandItem();
            location = "hand:main";
        }

        if (stack.isEmpty()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("location", location);
            data.put("empty", true);
            return AdapterRegistry.CallResult.success(id(), action, "Slot is empty.", data);
        }
        Map<String, Object> data = serializeDetailedItem(companion, stack);
        data.put("location", location);
        data.put("empty", false);
        return AdapterRegistry.CallResult.success(id(), action, "Inspected Apotheosis metadata for item.", data);
    }

    private AdapterRegistry.CallResult handleInspectEquipped(SyntheticPlayer companion, String action) {
        Map<String, Object> equipped = new LinkedHashMap<>();
        equipped.put("main_hand", serializeIfNonEmpty(companion, companion.getMainHandItem()));
        equipped.put("off_hand", serializeIfNonEmpty(companion, companion.getOffhandItem()));
        equipped.put("head", serializeIfNonEmpty(companion, companion.getItemBySlot(EquipmentSlot.HEAD)));
        equipped.put("chest", serializeIfNonEmpty(companion, companion.getItemBySlot(EquipmentSlot.CHEST)));
        equipped.put("legs", serializeIfNonEmpty(companion, companion.getItemBySlot(EquipmentSlot.LEGS)));
        equipped.put("feet", serializeIfNonEmpty(companion, companion.getItemBySlot(EquipmentSlot.FEET)));

        List<Map<String, Object>> curiosList = new ArrayList<>();
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry entry : adapterRegistry.listCurioSlots(companion)) {
                if (entry.stack() == null || entry.stack().isEmpty()) {
                    continue;
                }
                Map<String, Object> c = serializeDetailedItem(companion, entry.stack());
                c.put("slot_type", entry.slotType());
                c.put("slot_index", entry.slotIndex());
                c.put("cosmetic", entry.cosmetic());
                curiosList.add(c);
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("equipped", equipped);
        data.put("curios", curiosList);
        return AdapterRegistry.CallResult.success(id(), action, "Inspected equipped Apotheosis gear.", data);
    }

    private AdapterRegistry.CallResult handleInspectReforgingTable(
            SyntheticPlayer companion,
            Map<String, Object> params,
            String action
    ) {
        LocatedTable located = locateReforgingTable(companion, params);
        if (located == null) {
            return AdapterRegistry.CallResult.failure("reforging_table_not_found",
                    "No Reforging Table found within " + MAX_TABLE_SEARCH_RADIUS + " blocks.", id(), action);
        }
        SafetyGuard.SafetyDecision perm = checkTablePermission(companion, located.pos);
        if (!perm.allowed()) {
            return AdapterRegistry.CallResult.failure(perm.code(), perm.reason(), id(), action);
        }

        BlockState state = companion.serverLevel().getBlockState(located.pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        IItemHandler inv = located.tile.getInventory();
        ItemStack matStack = inv.getSlots() > 0 ? inv.getStackInSlot(0) : ItemStack.EMPTY;
        ItemStack sigilStack = inv.getSlots() > 1 ? inv.getStackInSlot(1) : ItemStack.EMPTY;

        int sigilsInInventory = countItem(companion, Apoth.Items.SIGIL_OF_REBIRTH.value());
        List<Map<String, Object>> candidateRarities = new ArrayList<>();
        for (RecipeHolder<ReforgingRecipe> holder : companion.serverLevel().getRecipeManager().getAllRecipesFor(Apoth.RecipeTypes.REFORGING)) {
            ReforgingRecipe recipe = holder.value();
            if (!recipe.rarity().isBound()) {
                continue;
            }
            if (!recipe.tables().contains(state.getBlockHolder())) {
                continue;
            }
            LootRarity rarity = recipe.rarity().get();
            Item matItem = rarity.material() != null ? rarity.material().value() : null;
            String matItemId = matItem != null ? BuiltInRegistries.ITEM.getKey(matItem).toString() : null;
            int matInTable = matItem != null && matStack.is(matItem) ? matStack.getCount() : 0;
            int matInInv = matItem != null ? countItem(companion, matItem) : 0;

            Map<String, Object> rMap = new LinkedHashMap<>();
            rMap.put("rarity_id", recipe.rarity().getId().toString());
            rMap.put("sort_index", rarity.sortIndex());
            rMap.put("material_item", matItemId);
            rMap.put("mat_cost", recipe.matCost());
            rMap.put("sigil_cost", recipe.sigilCost());
            rMap.put("level_cost", recipe.levelCost());
            rMap.put("mat_available", matInTable + matInInv);
            rMap.put("sigil_available", sigilStack.getCount() + sigilsInInventory);
            rMap.put("xp_levels_available", companion.experienceLevel);
            rMap.put("can_afford",
                    (matInTable + matInInv) >= recipe.matCost()
                            && (sigilStack.getCount() + sigilsInInventory) >= recipe.sigilCost()
                            && companion.experienceLevel >= recipe.levelCost());
            candidateRarities.add(rMap);
        }

        Map<String, Object> posMap = new LinkedHashMap<>();
        posMap.put("x", located.pos.getX());
        posMap.put("y", located.pos.getY());
        posMap.put("z", located.pos.getZ());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("pos", posMap);
        data.put("block_id", blockId);
        data.put("table_material", describeStack(matStack));
        data.put("table_sigils", describeStack(sigilStack));
        data.put("companion_sigils", sigilsInInventory);
        data.put("companion_xp_levels", companion.experienceLevel);
        data.put("recipes", candidateRarities);
        return AdapterRegistry.CallResult.success(id(), action, "Inspected Reforging Table.", data);
    }

    private AdapterRegistry.CallResult handleReforgeItem(
            SyntheticPlayer companion,
            Map<String, Object> params,
            String action
    ) {
        Integer invSlot = optionalIntParam(params, "inventory_slot");
        if (invSlot == null) {
            invSlot = optionalIntParam(params, "slot");
        }
        if (invSlot == null || invSlot < 0 || invSlot >= companion.getInventory().getContainerSize()) {
            return AdapterRegistry.CallResult.failure("invalid_slot",
                    "inventory_slot is required and must be a valid companion inventory index.", id(), action);
        }
        ItemStack targetItem = companion.getInventory().getItem(invSlot);
        if (targetItem.isEmpty()) {
            return AdapterRegistry.CallResult.failure("empty_slot",
                    "Inventory slot " + invSlot + " is empty.", id(), action);
        }
        LootCategory category = LootCategory.forItem(targetItem);
        if (category == null || category.isNone()) {
            return AdapterRegistry.CallResult.failure("item_not_reforgeable",
                    "Item '" + BuiltInRegistries.ITEM.getKey(targetItem.getItem()) + "' cannot be reforged.", id(), action);
        }

        LocatedTable located = locateReforgingTable(companion, params);
        if (located == null) {
            return AdapterRegistry.CallResult.failure("reforging_table_not_found",
                    "No Reforging Table found within " + MAX_TABLE_SEARCH_RADIUS + " blocks.", id(), action);
        }
        SafetyGuard.SafetyDecision perm = checkTablePermission(companion, located.pos);
        if (!perm.allowed()) {
            return AdapterRegistry.CallResult.failure(perm.code(), perm.reason(), id(), action);
        }

        BlockState tableState = companion.serverLevel().getBlockState(located.pos);
        LootRarity targetRarity = resolveRequestedRarity(params, located.tile, tableState);
        if (targetRarity == null) {
            return AdapterRegistry.CallResult.failure("invalid_rarity",
                    "Could not resolve requested Apotheosis rarity for this Reforging Table.", id(), action);
        }
        ResourceLocation rarityId = RarityRegistry.INSTANCE.getKey(targetRarity);
        String rarityPath = rarityId != null ? rarityId.getPath().toLowerCase(Locale.ROOT) : "";
        ReforgingRecipe recipe = located.tile.getRecipeFor(targetRarity);
        if (recipe == null || !recipe.tables().contains(tableState.getBlockHolder())) {
            return AdapterRegistry.CallResult.failure("recipe_not_supported_by_table",
                    "This Reforging Table does not support rarity '" + rarityId + "'.", id(), action);
        }

        String confirmationId = stringParam(params, "confirmation_id");
        boolean isExpensive = EXPENSIVE_RARITIES.contains(rarityPath);
        if (isExpensive && safetyGuard != null) {
            SafetyGuard.SafetyDecision rarityDecision = safetyGuard.evaluateRareItem(
                    "apotheosis:reforge:" + rarityPath,
                    rarityPath,
                    confirmationId
            );
            if (!rarityDecision.allowed()) {
                return AdapterRegistry.CallResult.failure(
                        "confirmation_required",
                        "Reforging to '" + rarityId + "' is classified as " + OpportunityPolicy.IMPACT_BASE_EXPENSIVE
                                + ". Enable /aurelia trust on or pass a valid confirmation_id for scope '"
                                + SafetyGuard.itemScopeKey("apotheosis:reforge:" + rarityPath) + "'.",
                        id(),
                        action
                );
            }
        }

        Item matItem = targetRarity.material() != null ? targetRarity.material().value() : null;
        if (matItem == null) {
            return AdapterRegistry.CallResult.failure("missing_rarity_material",
                    "Rarity '" + rarityId + "' has no configured material item.", id(), action);
        }
        Item sigilItem = Apoth.Items.SIGIL_OF_REBIRTH.value();
        IItemHandler tableInv = located.tile.getInventory();
        int matAvail = countItemInHandler(tableInv, 0, matItem) + countItem(companion, matItem);
        int sigilAvail = countItemInHandler(tableInv, 1, sigilItem) + countItem(companion, sigilItem);

        if (matAvail < recipe.matCost()) {
            return AdapterRegistry.CallResult.failure("insufficient_materials",
                    "Need " + recipe.matCost() + "x " + BuiltInRegistries.ITEM.getKey(matItem)
                            + " (have " + matAvail + ").", id(), action);
        }
        if (sigilAvail < recipe.sigilCost()) {
            return AdapterRegistry.CallResult.failure("insufficient_sigils",
                    "Need " + recipe.sigilCost() + "x apotheosis:sigil_of_rebirth (have " + sigilAvail + ").", id(), action);
        }
        if (companion.experienceLevel < recipe.levelCost()) {
            return AdapterRegistry.CallResult.failure("insufficient_xp_levels",
                    "Need " + recipe.levelCost() + " XP levels (have " + companion.experienceLevel + ").", id(), action);
        }

        Map<String, Object> before = serializeDetailedItem(companion, targetItem);
        ItemStack baseCopy = targetItem.copy();
        AffixHelper.setAffixes(baseCopy, dev.shadowsoffire.apotheosis.affix.ItemAffixes.EMPTY);
        ItemStack reforged = LootController.createLootItem(baseCopy, category, targetRarity, GenContext.forPlayer(companion));
        if (reforged.isEmpty()) {
            return AdapterRegistry.CallResult.failure("reforge_failed",
                    "Apotheosis LootController returned an empty stack.", id(), action);
        }

        // Consume real materials, sigils, and XP levels
        consumeFromTableThenPlayer(tableInv, 0, companion, matItem, recipe.matCost());
        consumeFromTableThenPlayer(tableInv, 1, companion, sigilItem, recipe.sigilCost());
        if (recipe.levelCost() > 0) {
            companion.giveExperienceLevels(-recipe.levelCost());
        }
        located.tile.setChanged();
        companion.getInventory().setItem(invSlot, reforged);
        companion.getInventory().setChanged();

        Map<String, Object> after = serializeDetailedItem(companion, reforged);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("inventory_slot", invSlot);
        data.put("rarity_id", rarityId != null ? rarityId.toString() : null);
        data.put("consumed_materials", recipe.matCost());
        data.put("consumed_sigils", recipe.sigilCost());
        data.put("consumed_xp_levels", recipe.levelCost());
        data.put("before", before);
        data.put("after", after);
        return AdapterRegistry.CallResult.success(id(), action,
                "Reforged item into rarity '" + rarityId + "'.", data);
    }

    private void syncCompanionTierToHost(SyntheticPlayer companion, ServerPlayer host) {
        try {
            WorldTier hostTier = WorldTier.getTier(host);
            WorldTier companionTier = WorldTier.getTier(companion);
            if (hostTier != null && hostTier != companionTier) {
                WorldTier.setTier(companion, hostTier);
                LOGGER.info(
                        "ApotheosisAdapter: synced {}'s World Tier {} -> {} to match {}",
                        companion.companionUsername(),
                        companionTier != null ? companionTier.getSerializedName() : "none",
                        hostTier.getSerializedName(),
                        host.getGameProfile().getName()
                );
            }
        } catch (Throwable t) {
            LOGGER.warn("ApotheosisAdapter: failed to sync World Tier: {}", t.getMessage());
        }
    }

    private SafetyGuard.SafetyDecision checkTablePermission(SyntheticPlayer companion, BlockPos pos) {
        if (safetyGuard == null) {
            return SafetyGuard.SafetyDecision.allow("no_safety_guard", "No safety guard registered");
        }
        String dim = companion.serverLevel().dimension().location().toString();
        String blockId = BuiltInRegistries.BLOCK.getKey(companion.serverLevel().getBlockState(pos).getBlock()).toString();
        return safetyGuard.evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                dim, pos.getX(), pos.getY(), pos.getZ(), blockId, true, null
        );
    }

    @Nullable
    private LocatedTable locateReforgingTable(SyntheticPlayer companion, Map<String, Object> params) {
        ServerLevel level = companion.serverLevel();
        Object posObj = params.get("pos");
        if (posObj instanceof Map<?, ?> map) {
            Integer x = toInt(map.get("x"));
            Integer y = toInt(map.get("y"));
            Integer z = toInt(map.get("z"));
            if (x != null && y != null && z != null) {
                BlockPos pos = new BlockPos(x, y, z);
                BlockEntity be = level.getBlockEntity(pos);
                if (be instanceof ReforgingTableTile tile) {
                    return new LocatedTable(pos, tile);
                }
                return null;
            }
        }

        BlockPos origin = companion.blockPosition();
        LocatedTable best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -MAX_TABLE_SEARCH_RADIUS; dx <= MAX_TABLE_SEARCH_RADIUS; dx++) {
            for (int dy = -6; dy <= 6; dy++) {
                for (int dz = -MAX_TABLE_SEARCH_RADIUS; dz <= MAX_TABLE_SEARCH_RADIUS; dz++) {
                    BlockPos candidate = origin.offset(dx, dy, dz);
                    BlockEntity be = level.getBlockEntity(candidate);
                    if (be instanceof ReforgingTableTile tile) {
                        double distSq = origin.distSqr(candidate);
                        if (distSq < bestDistSq) {
                            bestDistSq = distSq;
                            best = new LocatedTable(candidate.immutable(), tile);
                        }
                    }
                }
            }
        }
        return best;
    }

    @Nullable
    private LootRarity resolveRequestedRarity(Map<String, Object> params, ReforgingTableTile tile, BlockState tableState) {
        String rarityParam = stringParam(params, "rarity");
        if (rarityParam != null) {
            ResourceLocation id = rarityParam.contains(":")
                    ? ResourceLocation.tryParse(rarityParam.toLowerCase(Locale.ROOT))
                    : ResourceLocation.fromNamespaceAndPath("apotheosis", rarityParam.toLowerCase(Locale.ROOT));
            if (id != null) {
                LootRarity found = RarityRegistry.INSTANCE.getValue(id);
                if (found != null) {
                    return found;
                }
            }
        }
        Integer tierIndex = optionalIntParam(params, "tier_index");
        if (tierIndex != null) {
            List<LootRarity> sorted = RarityRegistry.getSortedRarities();
            if (tierIndex >= 0 && tierIndex < sorted.size()) {
                return sorted.get(tierIndex);
            }
        }
        // Fallback: use rarity of material placed inside the table
        if (tile.getInventory().getSlots() > 0) {
            ItemStack matStack = tile.getInventory().getStackInSlot(0);
            if (!matStack.isEmpty()) {
                DynamicHolder<LootRarity> holder = RarityRegistry.getMaterialRarity(matStack.getItem());
                if (holder.isBound()) {
                    return holder.get();
                }
            }
        }
        return null;
    }

    @Nullable
    private Map<String, Object> serializeIfNonEmpty(SyntheticPlayer companion, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        return serializeDetailedItem(companion, stack);
    }

    private Map<String, Object> serializeDetailedItem(SyntheticPlayer companion, ItemStack stack) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("item_id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        map.put("display_name", stack.getHoverName().getString());
        map.put("count", stack.getCount());

        AttributeTooltipContext ctx = AttributeTooltipContext.of(
                companion,
                Item.TooltipContext.of(companion.level()),
                TooltipFlag.NORMAL
        );

        DynamicHolder<LootRarity> rarityHolder = AffixHelper.getRarity(stack);
        map.put("rarity_id", rarityHolder.isBound() ? rarityHolder.getId().toString() : null);

        List<Map<String, Object>> affixRows = new ArrayList<>();
        for (Map.Entry<DynamicHolder<Affix>, AffixInstance> entry : AffixHelper.getAffixes(stack).entrySet()) {
            AffixInstance inst = entry.getValue();
            if (inst == null || !inst.isValid()) {
                continue;
            }
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("id", entry.getKey().getId().toString());
            a.put("name", inst.getName(false).getString());
            a.put("level", inst.level());
            try {
                a.put("description", inst.getDescription(ctx).getString());
            } catch (Throwable ignored) {
                a.put("description", null);
            }
            affixRows.add(a);
        }
        map.put("affixes", affixRows);

        int sockets = SocketHelper.getSockets(stack);
        SocketedGems gems = SocketHelper.getGems(stack);
        List<Map<String, Object>> gemRows = new ArrayList<>();
        int validCount = 0;
        for (GemInstance gem : gems) {
            if (gem == null || !gem.isValid()) {
                continue;
            }
            validCount++;
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("id", gem.gem().getId().toString());
            g.put("purity", gem.purity().getSerializedName());
            g.put("category", gem.category() != null && gem.category().getKey() != null
                    ? gem.category().getKey().toString() : "none");
            try {
                g.put("bonus", gem.getSocketBonusTooltip(ctx).getString());
            } catch (Throwable ignored) {
                g.put("bonus", null);
            }
            gemRows.add(g);
        }
        map.put("socket_count", sockets);
        map.put("empty_socket_count", Math.max(0, sockets - validCount));
        map.put("gems", gemRows);
        return map;
    }

    @Nullable
    private static Map<String, Object> describeStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        m.put("count", stack.getCount());
        return m;
    }

    private static int countItemInHandler(IItemHandler handler, int slot, Item target) {
        if (handler == null || slot < 0 || slot >= handler.getSlots()) {
            return 0;
        }
        ItemStack stack = handler.getStackInSlot(slot);
        return !stack.isEmpty() && stack.is(target) ? stack.getCount() : 0;
    }

    private static int countItem(ServerPlayer player, Item target) {
        int total = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(target)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static void consumeFromTableThenPlayer(IItemHandler handler, int tableSlot, ServerPlayer player, Item target, int amount) {
        int remaining = amount;
        if (remaining > 0 && handler != null && tableSlot < handler.getSlots()) {
            ItemStack inTable = handler.getStackInSlot(tableSlot);
            if (!inTable.isEmpty() && inTable.is(target)) {
                ItemStack extracted = handler.extractItem(tableSlot, remaining, false);
                remaining -= extracted.getCount();
            }
        }
        for (int i = 0; i < player.getInventory().getContainerSize() && remaining > 0; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack.isEmpty() || !stack.is(target)) {
                continue;
            }
            int take = Math.min(remaining, stack.getCount());
            stack.shrink(take);
            remaining -= take;
        }
    }

    @Nullable
    private static WorldTier parseWorldTier(String raw) {
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (WorldTier tier : WorldTier.values()) {
            if (tier.getSerializedName().equalsIgnoreCase(normalized) || tier.name().equalsIgnoreCase(normalized)) {
                return tier;
            }
        }
        return null;
    }

    @Nullable
    private static ServerPlayer findHostOrNearestRealPlayer(SyntheticPlayer companion, MinecraftServer server) {
        ServerPlayer nearestSame = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ServerPlayer player : companion.serverLevel().players()) {
            if (player == companion || player instanceof SyntheticPlayer) {
                continue;
            }
            double distSq = companion.distanceToSqr(player);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                nearestSame = player;
            }
        }
        if (nearestSame != null) {
            return nearestSame;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player != companion && !(player instanceof SyntheticPlayer)) {
                return player;
            }
        }
        return null;
    }

    @Nullable
    private static String stringParam(Map<String, Object> params, String key) {
        Object v = params.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static boolean boolParam(Map<String, Object> params, String key, boolean fallback) {
        Object v = params.get(key);
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof String s) {
            return Boolean.parseBoolean(s.trim());
        }
        return fallback;
    }

    @Nullable
    private static Integer optionalIntParam(Map<String, Object> params, String key) {
        return toInt(params.get(key));
    }

    @Nullable
    private static Integer toInt(@Nullable Object v) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private record LocatedTable(BlockPos pos, ReforgingTableTile tile) {
    }
}
