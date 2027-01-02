package dev.aurelia.adapter.decorative;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Optional Chisel adapter loaded strictly when {@code ModList.get().isLoaded("chisel")}.
 * Supports 1.21.1 NeoForge {@code chisel} distributions (Chisel Reborn {@code com.periut.chisel.*}
 * and Chisel Modern) via an isolated runtime lookup that queries the live carving registry,
 * {@code chisel:*} recipes, and {@code chisel:*} item/block tags — supporting both GUI-equivalent
 * inventory conversion and non-breaking in-world chiseling without hitting blocks.
 */
public final class ChiselAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware {

    public static final String ADAPTER_ID = "chisel";
    public static final String TARGET_MOD_ID = "chisel";

    private static final String PERIUT_LOOKUP_CLASS = "com.periut.chisel.block.ChiselGroupLookup";
    private static final String PERIUT_CHISEL_ITEM_CLASS = "com.periut.chisel.item.ChiselItem";

    @Nullable
    private SafetyGuard safetyGuard;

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
        return List.of("chisel_variants", "chisel_inventory", "chisel_world");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.safetyGuard = context.safetyGuard();
    }

    @Override
    public AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        if (companion == null) {
            return AdapterRegistry.CallResult.failure("companion_offline", "Companion must be online.", ADAPTER_ID, action);
        }
        String normalized = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "status" -> handleStatus(action, companion);
            case "list_variants" -> handleListVariants(action, params, companion);
            case "chisel_inventory", "convert" -> handleChiselInventory(action, params, companion);
            case "chisel_block" -> handleChiselBlock(action, params, companion);
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private AdapterRegistry.CallResult handleStatus(String action, SyntheticPlayer companion) {
        ServerLevel level = companion.serverLevel();
        BackendInfo backend = detectBackend(level);
        CarriedChisel chisel = findBestCarriedChisel(companion);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("backend", backend.mode());
        data.put("group_count", backend.groupCount());
        data.put("has_chisel", chisel != null);
        if (chisel != null) {
            ItemStack stack = chisel.stack();
            boolean damageable = stack.isDamageableItem() && stack.getMaxDamage() > 0;
            data.put("chisel_slot", chisel.slotLabel());
            data.put("chisel_item_id", chisel.itemId());
            data.put("chisel_damage", damageable ? stack.getDamageValue() : 0);
            data.put("chisel_max_damage", damageable ? stack.getMaxDamage() : 0);
            data.put("chisel_unbreakable", !damageable);
            data.put("chisel_remaining_durability", damageable
                    ? Math.max(0, stack.getMaxDamage() - stack.getDamageValue())
                    : null);
        } else {
            data.put("chisel_slot", null);
            data.put("chisel_item_id", null);
            data.put("chisel_unbreakable", null);
            data.put("chisel_remaining_durability", null);
        }

        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Chisel active via " + backend.mode() + " backend (" + backend.groupCount() + " group(s)).",
                data
        );
    }

    private AdapterRegistry.CallResult handleListVariants(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        ServerLevel level = companion.serverLevel();
        Item sourceItem = resolveSourceItemOrBlock(params, companion, level);
        if (sourceItem == null || sourceItem == Items.AIR) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_param",
                    "Provide item_id, inventory_slot (0..35), or world coordinates (x, y, z).",
                    ADAPTER_ID, action
            );
        }

        GroupResolution group = resolveCarvingGroup(level, sourceItem);
        String query = DecorativeChiselSupport.asString(params, "query", "search");
        int limit = DecorativeChiselSupport.clampLimit(
                DecorativeChiselSupport.asInt(params, DecorativeChiselSupport.DEFAULT_VARIANT_LIMIT, "limit")
        );

        List<DecorativeChiselSupport.VariantEntry> entries = new ArrayList<>(group.items().size());
        for (Item item : group.items()) {
            String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
            String displayName = new ItemStack(item).getHoverName().getString();
            entries.add(new DecorativeChiselSupport.VariantEntry(
                    itemId, displayName, null, null, group.groupId(), null, null
            ));
        }

        DecorativeChiselSupport.VariantPage page =
                DecorativeChiselSupport.filterAndPaginate(entries, query, "any", limit);
        List<Map<String, Object>> variantMaps = new ArrayList<>(page.variants().size());
        for (DecorativeChiselSupport.VariantEntry v : page.variants()) {
            variantMaps.add(v.toMap());
        }

        String sourceItemId = BuiltInRegistries.ITEM.getKey(sourceItem).toString();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source_item", sourceItemId);
        data.put("backend", group.backend());
        data.put("group_id", group.groupId());
        data.put("total_variants", page.totalUnfiltered());
        data.put("total_matches", page.totalMatches());
        data.put("truncated", page.truncated());
        data.put("variants", variantMaps);

        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Resolved " + page.totalMatches() + " Chisel variant(s) for " + sourceItemId + ".",
                data
        );
    }

    private AdapterRegistry.CallResult handleChiselInventory(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        CarriedChisel chisel = findBestCarriedChisel(companion);
        if (chisel == null) {
            return AdapterRegistry.CallResult.failure(
                    "no_chisel_tool",
                    "Companion must carry a Chisel tool (chisel:*) in hands or inventory.",
                    ADAPTER_ID, action
            );
        }

        Integer requestedSlot = DecorativeChiselSupport.asNullableInt(params, "inventory_slot", "slot");
        ItemStack sourceStack = resolveInventorySourceStack(params, companion, requestedSlot);
        if (sourceStack.isEmpty()) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_param",
                    "Provide a valid source_item (or item_id) or a non-empty inventory_slot (0..35).",
                    ADAPTER_ID, action
            );
        }

        String targetRaw = DecorativeChiselSupport.asString(params, "target_item", "target");
        if (targetRaw == null) {
            return AdapterRegistry.CallResult.failure("invalid_param", "target_item is required.", ADAPTER_ID, action);
        }
        Item targetItem = resolveItemById(targetRaw);
        if (targetItem == null || targetItem == Items.AIR) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_item", "Unknown target_item '" + targetRaw + "'.", ADAPTER_ID, action
            );
        }

        Item sourceItem = sourceStack.getItem();
        String sourceItemId = BuiltInRegistries.ITEM.getKey(sourceItem).toString();
        String targetItemId = BuiltInRegistries.ITEM.getKey(targetItem).toString();
        if (sourceItem == targetItem) {
            return AdapterRegistry.CallResult.failure(
                    "same_item", "source_item and target_item are identical (" + sourceItemId + ").", ADAPTER_ID, action
            );
        }

        ServerLevel level = companion.serverLevel();
        GroupResolution group = resolveCarvingGroup(level, sourceItem);
        if (group.items().isEmpty() || !group.items().contains(targetItem)) {
            return DecorativeChiselSupport.failureWithData(
                    "variant_not_in_group",
                    "Target '" + targetItemId + "' is not in the same Chisel carving group as '" + sourceItemId + "'.",
                    ADAPTER_ID, action,
                    Map.of("source_item", sourceItemId, "target_item", targetItemId, "group_id", group.groupId() == null ? "" : group.groupId())
            );
        }

        String confirmationId = DecorativeChiselSupport.asString(params, "confirmation_id");
        if (safetyGuard != null) {
            SafetyGuard.SafetyDecision decision = safetyGuard.evaluateRareItem(
                    sourceItemId, sourceStack.getRarity().name(), confirmationId
            );
            if (!decision.allowed()) {
                return DecorativeChiselSupport.failureWithData(
                        decision.code(), decision.reason(), ADAPTER_ID, action,
                        Map.of("requires_confirmation", decision.requiresConfirmation())
                );
            }
        }

        int available = countAvailableSourceItems(companion.getInventory(), sourceItem, requestedSlot);
        if (available <= 0) {
            return DecorativeChiselSupport.failureWithData(
                    "missing_source_item",
                    "Companion does not have '" + sourceItemId + "' in inventory.",
                    ADAPTER_ID, action,
                    Map.of("source_item", sourceItemId)
            );
        }

        Integer requestedCount = DecorativeChiselSupport.asNullableInt(params, "count");
        int toConvert = DecorativeChiselSupport.clampConvertCount(requestedCount, available);
        if (toConvert <= 0) {
            return AdapterRegistry.CallResult.failure("invalid_param", "count must be >= 1.", ADAPTER_ID, action);
        }

        boolean allowBreak = DecorativeChiselSupport.asBoolean(params, false, "allow_break");
        ItemStack chiselStack = chisel.stack();
        DecorativeChiselSupport.DurabilityPlan durability = DecorativeChiselSupport.planDurability(
                chiselStack.getDamageValue(),
                chiselStack.getMaxDamage(),
                chiselStack.isDamageableItem(),
                toConvert,
                allowBreak
        );
        if (!durability.ok()) {
            return DecorativeChiselSupport.failureWithData(
                    durability.reason(),
                    "Chisel durability is too low (" + durability.remainingDurability() + " remaining; safe budget "
                            + durability.maxConvertible() + ").",
                    ADAPTER_ID, action,
                    Map.of(
                            "remaining_durability", durability.remainingDurability(),
                            "max_convertible", durability.maxConvertible()
                    )
            );
        }

        int consumed = consumeSourceItems(companion.getInventory(), sourceItem, requestedSlot, toConvert);
        if (consumed <= 0) {
            return AdapterRegistry.CallResult.failure(
                    "missing_source_item", "Failed to consume source items from inventory.", ADAPTER_ID, action
            );
        }

        int droppedOverflow = deliverOutputStacks(companion, targetItem, consumed);
        if (durability.durabilityToConsume() > 0) {
            damageChisel(companion, chisel, durability.durabilityToConsume());
        }
        companion.swing(InteractionHand.MAIN_HAND, true);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source_item", sourceItemId);
        data.put("target_item", targetItemId);
        data.put("group_id", group.groupId());
        data.put("backend", group.backend());
        data.put("converted_count", consumed);
        data.put("dropped_overflow", droppedOverflow);
        data.put("chisel_slot", chisel.slotLabel());
        data.put("chisel_item_id", chisel.itemId());
        data.put("chisel_unbreakable", durability.unbreakable());
        data.put("chisel_remaining_durability", durability.unbreakable()
                ? null
                : Math.max(0, chiselStack.getMaxDamage() - chiselStack.getDamageValue()));
        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Chiseled " + consumed + "x " + sourceItemId + " into " + targetItemId + " via " + chisel.itemId() + ".",
                data
        );
    }

    private AdapterRegistry.CallResult handleChiselBlock(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        CarriedChisel chisel = findBestCarriedChisel(companion);
        if (chisel == null) {
            return AdapterRegistry.CallResult.failure(
                    "no_chisel_tool",
                    "Companion must carry a Chisel tool (chisel:*) in hands or inventory.",
                    ADAPTER_ID, action
            );
        }

        Integer x = DecorativeChiselSupport.asNullableInt(params, "x");
        Integer y = DecorativeChiselSupport.asNullableInt(params, "y");
        Integer z = DecorativeChiselSupport.asNullableInt(params, "z");
        if (x == null || y == null || z == null) {
            return AdapterRegistry.CallResult.failure("invalid_param", "x, y, and z are required.", ADAPTER_ID, action);
        }

        ServerLevel level = companion.serverLevel();
        String currentDim = level.dimension().location().toString();
        String requestedDim = DecorativeChiselSupport.asString(params, "dimension");
        if (requestedDim != null && !requestedDim.equalsIgnoreCase(currentDim)) {
            return AdapterRegistry.CallResult.failure(
                    "wrong_dimension",
                    "Requested dimension '" + requestedDim + "' does not match companion dimension '" + currentDim + "'.",
                    ADAPTER_ID, action
            );
        }

        BlockPos pos = new BlockPos(x, y, z);
        if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return AdapterRegistry.CallResult.failure(
                    "chunk_unloaded", "Target block chunk is not loaded.", ADAPTER_ID, action
            );
        }

        double dist = companion.getEyePosition().distanceTo(Vec3.atCenterOf(pos));
        if (dist > DecorativeChiselSupport.SURVIVAL_REACH_BLOCKS) {
            return DecorativeChiselSupport.failureWithData(
                    "out_of_reach",
                    "Target block is out of survival reach (" + String.format(Locale.ROOT, "%.2f", dist) + " > 4.5 blocks).",
                    ADAPTER_ID, action,
                    Map.of("distance", round2(dist), "max_reach", DecorativeChiselSupport.SURVIVAL_REACH_BLOCKS)
            );
        }

        String targetRaw = DecorativeChiselSupport.asString(params, "target_item", "target_block", "target");
        if (targetRaw == null) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_param", "target_item (or target_block) is required.", ADAPTER_ID, action
            );
        }

        Block targetBlock = resolveBlockByIdOrItem(targetRaw);
        if (targetBlock == null) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_item", "Unknown target block/item '" + targetRaw + "'.", ADAPTER_ID, action
            );
        }

        BlockState currentState = level.getBlockState(pos);
        if (currentState.isAir()) {
            return AdapterRegistry.CallResult.failure("air_block", "Target position is air.", ADAPTER_ID, action);
        }

        Block sourceBlock = currentState.getBlock();
        Item sourceItem = sourceBlock.asItem();
        Item targetItem = targetBlock.asItem();
        if (sourceItem == Items.AIR || targetItem == Items.AIR) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_block", "Source or target block has no corresponding item form.", ADAPTER_ID, action
            );
        }

        GroupResolution group = resolveCarvingGroup(level, sourceItem);
        if (group.items().isEmpty() || !group.items().contains(targetItem)) {
            return DecorativeChiselSupport.failureWithData(
                    "variant_not_in_group",
                    "Target block '" + BuiltInRegistries.BLOCK.getKey(targetBlock) + "' is not in the same Chisel carving group as '"
                            + BuiltInRegistries.BLOCK.getKey(sourceBlock) + "'.",
                    ADAPTER_ID, action,
                    Map.of(
                            "source_block", BuiltInRegistries.BLOCK.getKey(sourceBlock).toString(),
                            "target_block", BuiltInRegistries.BLOCK.getKey(targetBlock).toString()
                    )
            );
        }

        String confirmationId = DecorativeChiselSupport.asString(params, "confirmation_id");
        if (safetyGuard != null) {
            String sourceBlockId = BuiltInRegistries.BLOCK.getKey(sourceBlock).toString();
            SafetyGuard.SafetyDecision decision = safetyGuard.evaluateBlock(
                    SafetyGuard.BlockOperation.PLACE,
                    currentDim,
                    pos.getX(), pos.getY(), pos.getZ(),
                    sourceBlockId,
                    level.getBlockEntity(pos) != null,
                    confirmationId
            );
            if (!decision.allowed()) {
                return DecorativeChiselSupport.failureWithData(
                        decision.code(), decision.reason(), ADAPTER_ID, action,
                        Map.of("requires_confirmation", decision.requiresConfirmation())
                );
            }
        }

        boolean allowBreak = DecorativeChiselSupport.asBoolean(params, false, "allow_break");
        ItemStack chiselStack = chisel.stack();
        DecorativeChiselSupport.DurabilityPlan durability = DecorativeChiselSupport.planDurability(
                chiselStack.getDamageValue(),
                chiselStack.getMaxDamage(),
                chiselStack.isDamageableItem(),
                1,
                allowBreak
        );
        if (!durability.ok()) {
            return DecorativeChiselSupport.failureWithData(
                    durability.reason(),
                    "Chisel durability is too low (" + durability.remainingDurability() + " remaining).",
                    ADAPTER_ID, action,
                    Map.of("remaining_durability", durability.remainingDurability())
            );
        }

        BlockState newState = copyMatchingProperties(currentState, targetBlock.defaultBlockState());
        boolean updated = level.setBlock(pos, newState, Block.UPDATE_ALL);
        if (!updated) {
            return AdapterRegistry.CallResult.failure(
                    "block_update_failed", "Failed to update block state at " + pos.toShortString() + ".", ADAPTER_ID, action
            );
        }

        tryPlayChiselSound(level, pos);
        if (durability.durabilityToConsume() > 0) {
            damageChisel(companion, chisel, durability.durabilityToConsume());
        }
        companion.swing(InteractionHand.MAIN_HAND, true);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("x", pos.getX());
        data.put("y", pos.getY());
        data.put("z", pos.getZ());
        data.put("dimension", currentDim);
        data.put("source_block", BuiltInRegistries.BLOCK.getKey(sourceBlock).toString());
        data.put("target_block", BuiltInRegistries.BLOCK.getKey(targetBlock).toString());
        data.put("group_id", group.groupId());
        data.put("backend", group.backend());
        data.put("chisel_slot", chisel.slotLabel());
        data.put("chisel_item_id", chisel.itemId());
        data.put("chisel_unbreakable", durability.unbreakable());
        data.put("chisel_remaining_durability", durability.unbreakable()
                ? null
                : Math.max(0, chiselStack.getMaxDamage() - chiselStack.getDamageValue()));
        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Chiseled block at " + pos.toShortString() + " to " + BuiltInRegistries.BLOCK.getKey(targetBlock) + ".",
                data
        );
    }

    private static BackendInfo detectBackend(ServerLevel level) {
        int registryGroups = countPeriutGroups();
        if (registryGroups > 0) {
            return new BackendInfo("registry", registryGroups);
        }
        int recipeGroups = countChiselRecipes(level);
        if (recipeGroups > 0) {
            return new BackendInfo("recipe", recipeGroups);
        }
        int tagGroups = countChiselTags();
        return new BackendInfo("tag", tagGroups);
    }

    private static GroupResolution resolveCarvingGroup(ServerLevel level, Item sourceItem) {
        // 1. Primary 1.21.1 Chisel Reborn runtime registry: com.periut.chisel.block.ChiselGroupLookup
        GroupResolution periut = resolveFromPeriutLookup(sourceItem);
        if (periut != null && !periut.items().isEmpty()) {
            return periut;
        }

        // 2. Secondary: recipes registered under the chisel namespace
        GroupResolution fromRecipes = resolveFromChiselRecipes(level, sourceItem);
        if (fromRecipes != null && !fromRecipes.items().isEmpty()) {
            return fromRecipes;
        }

        // 3. Fallback: chisel:* item and block tags
        GroupResolution fromTags = resolveFromChiselTags(sourceItem);
        if (fromTags != null && !fromTags.items().isEmpty()) {
            return fromTags;
        }

        return new GroupResolution("tag", null, Set.of());
    }

    @Nullable
    private static GroupResolution resolveFromPeriutLookup(Item sourceItem) {
        try {
            Class<?> lookupClass = Class.forName(PERIUT_LOOKUP_CLASS);
            Method getBlocks = lookupClass.getMethod("getBlocksInGroup", Item.class);
            Object raw = getBlocks.invoke(null, sourceItem);
            if (!(raw instanceof List<?> list) || list.isEmpty()) {
                return null;
            }
            Set<Item> items = new LinkedHashSet<>();
            for (Object elem : list) {
                if (elem instanceof Item item && item != Items.AIR) {
                    items.add(item);
                }
            }
            if (items.isEmpty()) {
                return null;
            }
            items.add(sourceItem);
            String groupName = findPeriutGroupName(lookupClass, sourceItem);
            return new GroupResolution("registry", groupName, items);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    @Nullable
    private static String findPeriutGroupName(Class<?> lookupClass, Item sourceItem) {
        try {
            Method getGroupIter = lookupClass.getMethod("getGroupNameIterator");
            Method getBlocksByName = lookupClass.getMethod("getBlocksInGroup", String.class);
            Object rawIter = getGroupIter.invoke(null);
            if (rawIter instanceof Iterator<?> iter) {
                while (iter.hasNext()) {
                    Object nameObj = iter.next();
                    if (nameObj instanceof String name) {
                        Object blocks = getBlocksByName.invoke(null, name);
                        if (blocks instanceof List<?> list && list.contains(sourceItem)) {
                            return name;
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return null;
    }

    private static int countPeriutGroups() {
        try {
            Class<?> lookupClass = Class.forName(PERIUT_LOOKUP_CLASS);
            Method getGroupIter = lookupClass.getMethod("getGroupNameIterator");
            Object rawIter = getGroupIter.invoke(null);
            int count = 0;
            if (rawIter instanceof Iterator<?> iter) {
                while (iter.hasNext()) {
                    iter.next();
                    count++;
                }
            }
            return count;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return 0;
        }
    }

    private static int countChiselRecipes(ServerLevel level) {
        int count = 0;
        for (RecipeHolder<?> holder : level.getRecipeManager().getRecipes()) {
            ResourceLocation typeKey = BuiltInRegistries.RECIPE_TYPE.getKey(holder.value().getType());
            if (typeKey != null && TARGET_MOD_ID.equals(typeKey.getNamespace())) {
                count++;
            }
        }
        return count;
    }

    @Nullable
    private static GroupResolution resolveFromChiselRecipes(ServerLevel level, Item sourceItem) {
        ItemStack sourceStack = new ItemStack(sourceItem, 1);
        Set<Item> found = new LinkedHashSet<>();
        String groupId = null;
        for (RecipeHolder<?> holder : level.getRecipeManager().getRecipes()) {
            Recipe<?> recipe = holder.value();
            ResourceLocation typeKey = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
            if (typeKey == null || !TARGET_MOD_ID.equals(typeKey.getNamespace())) {
                continue;
            }
            for (Ingredient ingredient : recipe.getIngredients()) {
                if (ingredient != null && ingredient.test(sourceStack)) {
                    if (groupId == null) {
                        groupId = holder.id().toString();
                    }
                    for (ItemStack candidate : ingredient.getItems()) {
                        if (!candidate.isEmpty()) {
                            found.add(candidate.getItem());
                        }
                    }
                }
            }
        }
        if (found.isEmpty()) {
            return null;
        }
        found.add(sourceItem);
        return new GroupResolution("recipe", groupId, found);
    }

    private static int countChiselTags() {
        return (int) BuiltInRegistries.ITEM.getTags()
                .filter(pair -> TARGET_MOD_ID.equals(pair.getFirst().location().getNamespace()))
                .count();
    }

    @Nullable
    private static GroupResolution resolveFromChiselTags(Item sourceItem) {
        Set<Item> items = new LinkedHashSet<>();
        String matchedTag = null;

        // Check chisel:* item tags
        List<TagKey<Item>> itemTags = BuiltInRegistries.ITEM.getTags()
                .filter(pair -> TARGET_MOD_ID.equals(pair.getFirst().location().getNamespace()))
                .filter(pair -> containsItem(pair.getSecond(), sourceItem))
                .map(pair -> pair.getFirst())
                .toList();
        for (TagKey<Item> tagKey : itemTags) {
            if (matchedTag == null) {
                matchedTag = tagKey.location().toString();
            }
            BuiltInRegistries.ITEM.getTag(tagKey).ifPresent(set -> {
                for (Holder<Item> holder : set) {
                    if (holder.value() != Items.AIR) {
                        items.add(holder.value());
                    }
                }
            });
        }

        // Also check chisel:* block tags if sourceItem is a BlockItem
        if (items.isEmpty() && sourceItem instanceof BlockItem blockItem) {
            Block sourceBlock = blockItem.getBlock();
            List<TagKey<Block>> blockTags = BuiltInRegistries.BLOCK.getTags()
                    .filter(pair -> TARGET_MOD_ID.equals(pair.getFirst().location().getNamespace()))
                    .filter(pair -> containsBlock(pair.getSecond(), sourceBlock))
                    .map(pair -> pair.getFirst())
                    .toList();
            for (TagKey<Block> tagKey : blockTags) {
                if (matchedTag == null) {
                    matchedTag = tagKey.location().toString();
                }
                BuiltInRegistries.BLOCK.getTag(tagKey).ifPresent(set -> {
                    for (Holder<Block> holder : set) {
                        Item asItem = holder.value().asItem();
                        if (asItem != Items.AIR) {
                            items.add(asItem);
                        }
                    }
                });
            }
        }

        if (items.isEmpty()) {
            return null;
        }
        items.add(sourceItem);
        return new GroupResolution("tag", matchedTag, items);
    }

    private static boolean containsItem(HolderSet.Named<Item> set, Item target) {
        for (Holder<Item> holder : set) {
            if (holder.value() == target) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsBlock(HolderSet.Named<Block> set, Block target) {
        for (Holder<Block> holder : set) {
            if (holder.value() == target) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static CarriedChisel findBestCarriedChisel(SyntheticPlayer companion) {
        List<CarriedChisel> candidates = new ArrayList<>();
        ItemStack main = companion.getMainHandItem();
        if (isChiselTool(main)) {
            candidates.add(new CarriedChisel(main, "mainhand", -1, BuiltInRegistries.ITEM.getKey(main.getItem()).toString()));
        }
        ItemStack off = companion.getOffhandItem();
        if (isChiselTool(off)) {
            candidates.add(new CarriedChisel(off, "offhand", -1, BuiltInRegistries.ITEM.getKey(off.getItem()).toString()));
        }
        Inventory inv = companion.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.getItem(i);
            if (isChiselTool(stack)) {
                candidates.add(new CarriedChisel(stack, "inventory:" + i, i, BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()));
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        // Prefer unbreakable chisels first, then highest remaining durability
        CarriedChisel best = candidates.get(0);
        long bestScore = chiselScore(best.stack());
        for (int i = 1; i < candidates.size(); i++) {
            CarriedChisel c = candidates.get(i);
            long score = chiselScore(c.stack());
            if (score > bestScore) {
                best = c;
                bestScore = score;
            }
        }
        return best;
    }

    private static long chiselScore(ItemStack stack) {
        if (!stack.isDamageableItem() || stack.getMaxDamage() <= 0) {
            return Long.MAX_VALUE;
        }
        return Math.max(0, stack.getMaxDamage() - stack.getDamageValue());
    }

    private static boolean isChiselTool(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        try {
            Class<?> chiselClass = Class.forName(PERIUT_CHISEL_ITEM_CLASS);
            if (chiselClass.isInstance(stack.getItem())) {
                return true;
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (key != null && TARGET_MOD_ID.equals(key.getNamespace())) {
            String path = key.getPath().toLowerCase(Locale.ROOT);
            if (path.contains("chisel")) {
                return true;
            }
            return stack.getItem().getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("chisel");
        }
        return false;
    }

    private static void tryPlayChiselSound(ServerLevel level, BlockPos pos) {
        try {
            Class<?> chiselClass = Class.forName(PERIUT_CHISEL_ITEM_CLASS);
            Method soundMethod = chiselClass.getMethod("chiselSound", Level.class, BlockPos.class);
            soundMethod.invoke(null, level, pos);
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
    }

    @Nullable
    private static Item resolveSourceItemOrBlock(Map<String, Object> params, SyntheticPlayer companion, ServerLevel level) {
        Integer slot = DecorativeChiselSupport.asNullableInt(params, "inventory_slot", "slot");
        if (slot != null && slot >= 0 && slot < companion.getInventory().items.size()) {
            ItemStack inSlot = companion.getInventory().getItem(slot);
            if (!inSlot.isEmpty()) {
                return inSlot.getItem();
            }
        }
        String rawId = DecorativeChiselSupport.asString(params, "item_id", "source_item", "item");
        if (rawId != null) {
            return resolveItemById(rawId);
        }
        Integer x = DecorativeChiselSupport.asNullableInt(params, "x");
        Integer y = DecorativeChiselSupport.asNullableInt(params, "y");
        Integer z = DecorativeChiselSupport.asNullableInt(params, "z");
        if (x != null && y != null && z != null) {
            BlockPos pos = new BlockPos(x, y, z);
            if (level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                BlockState state = level.getBlockState(pos);
                if (!state.isAir()) {
                    return state.getBlock().asItem();
                }
            }
        }
        return null;
    }

    private static ItemStack resolveInventorySourceStack(
            Map<String, Object> params,
            SyntheticPlayer companion,
            @Nullable Integer slot
    ) {
        if (slot != null && slot >= 0 && slot < companion.getInventory().items.size()) {
            ItemStack inSlot = companion.getInventory().getItem(slot);
            if (!inSlot.isEmpty()) {
                return inSlot.copyWithCount(1);
            }
        }
        String rawId = DecorativeChiselSupport.asString(params, "source_item", "item_id", "item");
        if (rawId != null) {
            Item item = resolveItemById(rawId);
            if (item != null && item != Items.AIR) {
                return new ItemStack(item, 1);
            }
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    private static Item resolveItemById(String rawId) {
        ResourceLocation loc = ResourceLocation.tryParse(DecorativeChiselSupport.normalizeItemId(rawId));
        if (loc == null || !BuiltInRegistries.ITEM.containsKey(loc)) {
            return null;
        }
        return BuiltInRegistries.ITEM.get(loc);
    }

    @Nullable
    private static Block resolveBlockByIdOrItem(String rawId) {
        ResourceLocation loc = ResourceLocation.tryParse(DecorativeChiselSupport.normalizeItemId(rawId));
        if (loc == null) {
            return null;
        }
        if (BuiltInRegistries.BLOCK.containsKey(loc)) {
            return BuiltInRegistries.BLOCK.get(loc);
        }
        if (BuiltInRegistries.ITEM.containsKey(loc)) {
            Item item = BuiltInRegistries.ITEM.get(loc);
            if (item instanceof BlockItem blockItem) {
                return blockItem.getBlock();
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState copyMatchingProperties(BlockState source, BlockState target) {
        BlockState result = target;
        for (Property prop : source.getProperties()) {
            if (result.hasProperty(prop)) {
                result = result.setValue(prop, source.getValue(prop));
            }
        }
        return result;
    }

    private static int countAvailableSourceItems(Inventory inv, Item sourceItem, @Nullable Integer specificSlot) {
        if (specificSlot != null && specificSlot >= 0 && specificSlot < inv.items.size()) {
            ItemStack stack = inv.getItem(specificSlot);
            return stack.is(sourceItem) ? stack.getCount() : 0;
        }
        int total = 0;
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.is(sourceItem)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static int consumeSourceItems(Inventory inv, Item sourceItem, @Nullable Integer specificSlot, int count) {
        int remaining = count;
        if (specificSlot != null && specificSlot >= 0 && specificSlot < inv.items.size()) {
            ItemStack stack = inv.getItem(specificSlot);
            if (stack.is(sourceItem)) {
                int take = Math.min(remaining, stack.getCount());
                stack.shrink(take);
                remaining -= take;
            }
            return count - remaining;
        }
        for (int i = 0; i < inv.items.size() && remaining > 0; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.is(sourceItem)) {
                int take = Math.min(remaining, stack.getCount());
                stack.shrink(take);
                remaining -= take;
            }
        }
        return count - remaining;
    }

    private static int deliverOutputStacks(SyntheticPlayer companion, Item targetItem, int count) {
        int dropped = 0;
        List<Integer> chunks = DecorativeChiselSupport.splitIntoStacks(count, targetItem.getDefaultMaxStackSize());
        for (int chunk : chunks) {
            ItemStack out = new ItemStack(targetItem, chunk);
            if (!companion.getInventory().add(out) && !out.isEmpty()) {
                dropped += out.getCount();
                companion.drop(out, false);
            }
        }
        return dropped;
    }

    private static void damageChisel(SyntheticPlayer companion, CarriedChisel chisel, int amount) {
        ItemStack stack = chisel.stack();
        if (!stack.isDamageableItem() || stack.getMaxDamage() <= 0 || amount <= 0) {
            return;
        }
        EquipmentSlot eqSlot = "offhand".equals(chisel.slotLabel()) ? EquipmentSlot.OFFHAND : EquipmentSlot.MAINHAND;
        stack.hurtAndBreak(amount, companion, eqSlot);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0d) / 100.0d;
    }

    private record BackendInfo(String mode, int groupCount) {
    }

    private record GroupResolution(String backend, @Nullable String groupId, Set<Item> items) {
    }

    private record CarriedChisel(
            ItemStack stack,
            String slotLabel,
            int inventorySlot,
            String itemId
    ) {
    }
}
