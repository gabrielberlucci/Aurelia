package dev.aurelia.adapter.decorative;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Optional Rechiseled adapter loaded strictly when {@code ModList.get().isLoaded("rechiseled")}.
 * Queries Rechiseled's live server-side {@code ChiselingRecipeManager} reflectively so variants
 * registered by Rechiseled, Rechiseled: Create ({@code rechiseledcreate}), Rechipped
 * ({@code rechipped} / {@code rechiseled_chipped}), and any datapack addon work automatically
 * with zero static variant hardcoding.
 */
public final class RechiseledAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware {

    public static final String ADAPTER_ID = "rechiseled";
    public static final String TARGET_MOD_ID = "rechiseled";

    private static final String MANAGER_CLASS = "com.supermartijn642.rechiseled.api.chiseling.ChiselingRecipeManager";
    private static final String SHAPE_CLASS = "com.supermartijn642.rechiseled.api.chiseling.ChiselingBlockShape";
    private static final String CHISEL_ITEM_CLASS = "com.supermartijn642.rechiseled.ChiselItem";
    private static final String MECHANICAL_CHISEL_BLOCK_ID = "rechiseledcreate:mechanical_chisel";
    private static final double MECHANICAL_CHISEL_INSPECT_RANGE = 64.0d;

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
        return List.of("rechiseled_variants", "rechiseled_inventory", "rechiseled_world", "rechiseled_addons");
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
            case "status" -> handleStatus(action, params, companion);
            case "list_variants" -> handleListVariants(action, params, companion);
            case "chisel_inventory", "convert" -> handleChiselInventory(action, params, companion);
            case "chisel_block" -> handleChiselBlock(action, params, companion);
            case "inspect_mechanical_chisel" -> handleInspectMechanicalChisel(action, params, companion);
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private AdapterRegistry.CallResult handleStatus(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        ServerLevel level = companion.serverLevel();
        boolean createLoaded = isModLoaded("rechiseledcreate");
        boolean rechippedLoaded = isModLoaded("rechipped") || isModLoaded("rechiseled_chipped");

        Object manager = getRecipeManager(level);
        int recipeCount = readAllRecipesCount(manager);
        CarriedChisel chisel = findCarriedChisel(companion);

        Map<String, Object> addons = new LinkedHashMap<>();
        addons.put("rechiseledcreate", createLoaded);
        addons.put("rechipped", rechippedLoaded);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("addons_loaded", addons);
        data.put("recipe_count", recipeCount);
        data.put("has_chisel", chisel != null);
        data.put("chisel_slot", chisel != null ? chisel.slotLabel() : null);
        data.put("chisel_item_id", chisel != null ? chisel.itemId() : null);
        if (chisel != null) {
            boolean damageable = chisel.stack().isDamageableItem() && chisel.stack().getMaxDamage() > 0;
            data.put("chisel_unbreakable", !damageable);
            data.put("chisel_remaining_durability", damageable
                    ? Math.max(0, chisel.stack().getMaxDamage() - chisel.stack().getDamageValue())
                    : null);
        }

        int scanRadius = DecorativeChiselSupport.asInt(params, 0, "scan_radius", "radius");
        if (createLoaded && scanRadius > 0) {
            int clamped = DecorativeChiselSupport.clampRadius(scanRadius, 16, 1, DecorativeChiselSupport.MAX_BENCH_SCAN_RADIUS);
            data.put("mechanical_chisels", scanNearbyMechanicalChisels(level, companion, clamped));
        } else {
            data.put("mechanical_chisels", List.of());
        }

        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Rechiseled active with " + recipeCount + " chiseling recipe(s).",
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

        Object manager = getRecipeManager(level);
        if (manager == null) {
            return AdapterRegistry.CallResult.failure(
                    "api_unavailable", "Rechiseled ChiselingRecipeManager is unavailable.", ADAPTER_ID, action
            );
        }

        Object recipe = getRecipeForItem(manager, sourceItem);
        String sourceItemId = BuiltInRegistries.ITEM.getKey(sourceItem).toString();
        String connectingMode = DecorativeChiselSupport.normalizeConnectingMode(
                DecorativeChiselSupport.asString(params, "connecting")
        );
        String query = DecorativeChiselSupport.asString(params, "query", "search");
        int limit = DecorativeChiselSupport.clampLimit(
                DecorativeChiselSupport.asInt(params, DecorativeChiselSupport.DEFAULT_VARIANT_LIMIT, "limit")
        );

        List<DecorativeChiselSupport.VariantEntry> allVariants = recipe == null
                ? List.of()
                : extractRecipeVariants(recipe);
        DecorativeChiselSupport.VariantPage page =
                DecorativeChiselSupport.filterAndPaginate(allVariants, query, connectingMode, limit);

        List<Map<String, Object>> variantMaps = new ArrayList<>(page.variants().size());
        for (DecorativeChiselSupport.VariantEntry entry : page.variants()) {
            variantMaps.add(entry.toMap());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source_item", sourceItemId);
        data.put("connecting_filter", connectingMode);
        data.put("total_variants", page.totalUnfiltered());
        data.put("total_matches", page.totalMatches());
        data.put("truncated", page.truncated());
        data.put("variants", variantMaps);

        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Resolved " + page.totalMatches() + " Rechiseled variant(s) for " + sourceItemId + ".",
                data
        );
    }

    private AdapterRegistry.CallResult handleChiselInventory(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        CarriedChisel chisel = findCarriedChisel(companion);
        if (chisel == null) {
            return AdapterRegistry.CallResult.failure(
                    "no_chisel_tool",
                    "Companion must carry a Rechiseled chisel (rechiseled:chisel) in hands or inventory.",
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

        ServerLevel level = companion.serverLevel();
        Object manager = getRecipeManager(level);
        if (manager == null) {
            return AdapterRegistry.CallResult.failure(
                    "api_unavailable", "Rechiseled ChiselingRecipeManager is unavailable.", ADAPTER_ID, action
            );
        }

        Item sourceItem = sourceStack.getItem();
        Object recipe = getRecipeForItem(manager, sourceItem);
        if (recipe == null || !recipeContains(recipe, targetItem)) {
            return DecorativeChiselSupport.failureWithData(
                    "variant_not_in_group",
                    "Target '" + BuiltInRegistries.ITEM.getKey(targetItem) + "' is not in the same Rechiseled recipe as '"
                            + BuiltInRegistries.ITEM.getKey(sourceItem) + "'.",
                    ADAPTER_ID, action,
                    Map.of(
                            "source_item", BuiltInRegistries.ITEM.getKey(sourceItem).toString(),
                            "target_item", BuiltInRegistries.ITEM.getKey(targetItem).toString()
                    )
            );
        }

        // Optional connecting preference redirect within the same entry if caller requested it explicitly
        String connectingPref = DecorativeChiselSupport.asString(params, "connecting");
        if (connectingPref != null) {
            String mode = DecorativeChiselSupport.normalizeConnectingMode(connectingPref);
            if ("true".equals(mode) || "false".equals(mode)) {
                Item redirected = findSiblingConnectingVariant(recipe, targetItem, "true".equals(mode));
                if (redirected != null) {
                    targetItem = redirected;
                }
            }
        }

        String sourceItemId = BuiltInRegistries.ITEM.getKey(sourceItem).toString();
        String targetItemId = BuiltInRegistries.ITEM.getKey(targetItem).toString();
        if (sourceItem == targetItem) {
            return AdapterRegistry.CallResult.failure(
                    "same_item", "source_item and target_item are identical (" + sourceItemId + ").", ADAPTER_ID, action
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
        int requested = DecorativeChiselSupport.clampConvertCount(requestedCount, available);
        float sourceWorth = readWorth(recipe, sourceItem);
        float targetWorth = readWorth(recipe, targetItem);
        DecorativeChiselSupport.WorthConversion conversion =
                DecorativeChiselSupport.computeWorthConversion(requested, sourceWorth, targetWorth);
        if (!conversion.ok()) {
            return DecorativeChiselSupport.failureWithData(
                    conversion.reason(),
                    "Cannot convert " + requested + "x " + sourceItemId + " (worth=" + sourceWorth
                            + ") into " + targetItemId + " (worth=" + targetWorth + ").",
                    ADAPTER_ID, action,
                    Map.of("source_worth", sourceWorth, "target_worth", targetWorth)
            );
        }

        boolean allowBreak = DecorativeChiselSupport.asBoolean(params, false, "allow_break");
        ItemStack chiselStack = chisel.stack();
        DecorativeChiselSupport.DurabilityPlan durability = DecorativeChiselSupport.planDurability(
                chiselStack.getDamageValue(),
                chiselStack.getMaxDamage(),
                chiselStack.isDamageableItem(),
                conversion.outputCount(),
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

        int consumed = consumeSourceItems(companion.getInventory(), sourceItem, requestedSlot, conversion.consumedSource());
        if (consumed < conversion.consumedSource()) {
            return AdapterRegistry.CallResult.failure(
                    "missing_source_item", "Failed to consume expected source items.", ADAPTER_ID, action
            );
        }

        int droppedOverflow = deliverOutputStacks(companion, targetItem, conversion.outputCount());
        if (durability.durabilityToConsume() > 0) {
            damageChisel(companion, chisel, durability.durabilityToConsume());
        }
        companion.swing(InteractionHand.MAIN_HAND, true);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source_item", sourceItemId);
        data.put("target_item", targetItemId);
        data.put("consumed_count", consumed);
        data.put("output_count", conversion.outputCount());
        data.put("dropped_overflow", droppedOverflow);
        data.put("chisel_slot", chisel.slotLabel());
        data.put("chisel_unbreakable", durability.unbreakable());
        data.put("chisel_remaining_durability", durability.unbreakable()
                ? null
                : Math.max(0, chiselStack.getMaxDamage() - chiselStack.getDamageValue()));
        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Chiseled " + consumed + "x " + sourceItemId + " into " + conversion.outputCount() + "x " + targetItemId + ".",
                data
        );
    }

    private AdapterRegistry.CallResult handleChiselBlock(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        CarriedChisel chisel = findCarriedChisel(companion);
        if (chisel == null) {
            return AdapterRegistry.CallResult.failure(
                    "no_chisel_tool",
                    "Companion must carry a Rechiseled chisel (rechiseled:chisel) in hands or inventory.",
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

        Object manager = getRecipeManager(level);
        if (manager == null) {
            return AdapterRegistry.CallResult.failure(
                    "api_unavailable", "Rechiseled ChiselingRecipeManager is unavailable.", ADAPTER_ID, action
            );
        }

        Object recipe = getRecipeForItem(manager, sourceItem);
        if (recipe == null || !recipeContains(recipe, targetItem)) {
            return DecorativeChiselSupport.failureWithData(
                    "variant_not_in_group",
                    "Target block '" + BuiltInRegistries.BLOCK.getKey(targetBlock) + "' is not in the same Rechiseled recipe as '"
                            + BuiltInRegistries.BLOCK.getKey(sourceBlock) + "'.",
                    ADAPTER_ID, action,
                    Map.of(
                            "source_block", BuiltInRegistries.BLOCK.getKey(sourceBlock).toString(),
                            "target_block", BuiltInRegistries.BLOCK.getKey(targetBlock).toString()
                    )
            );
        }

        float sourceWorth = readWorth(recipe, sourceItem);
        float targetWorth = readWorth(recipe, targetItem);
        if (Math.abs(sourceWorth - targetWorth) > 1e-4f) {
            return DecorativeChiselSupport.failureWithData(
                    "incompatible_shape_worth",
                    "In-world chiseling requires matching block worth (source=" + sourceWorth + ", target=" + targetWorth + ").",
                    ADAPTER_ID, action,
                    Map.of("source_worth", sourceWorth, "target_worth", targetWorth)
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
        data.put("chisel_slot", chisel.slotLabel());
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

    private AdapterRegistry.CallResult handleInspectMechanicalChisel(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        if (!isModLoaded("rechiseledcreate")) {
            return AdapterRegistry.CallResult.failure(
                    "addon_not_loaded",
                    "Rechiseled: Create (rechiseledcreate) is not loaded.",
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
        if (dist > MECHANICAL_CHISEL_INSPECT_RANGE) {
            return DecorativeChiselSupport.failureWithData(
                    "out_of_range",
                    "Mechanical Chisel is beyond inspection range (" + String.format(Locale.ROOT, "%.2f", dist) + " > 64 blocks).",
                    ADAPTER_ID, action,
                    Map.of("distance", round2(dist), "max_range", MECHANICAL_CHISEL_INSPECT_RANGE)
            );
        }

        BlockState state = level.getBlockState(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (!MECHANICAL_CHISEL_BLOCK_ID.equals(blockId)) {
            return DecorativeChiselSupport.failureWithData(
                    "not_mechanical_chisel",
                    "Block at " + pos.toShortString() + " is '" + blockId + "', not " + MECHANICAL_CHISEL_BLOCK_ID + ".",
                    ADAPTER_ID, action,
                    Map.of("found_block", blockId)
            );
        }

        BlockEntity be = level.getBlockEntity(pos);
        List<Map<String, Object>> slots = new ArrayList<>();
        IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
        if (handler == null && be != null) {
            handler = readInventoryField(be);
        }
        if (handler != null) {
            int count = Math.min(handler.getSlots(), 32);
            for (int i = 0; i < count; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (!stack.isEmpty()) {
                    Map<String, Object> slotMap = new LinkedHashMap<>();
                    slotMap.put("slot", i);
                    slotMap.put("item_id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                    slotMap.put("count", stack.getCount());
                    slots.add(slotMap);
                }
            }
        }

        Map<String, Object> kinetic = new LinkedHashMap<>();
        String filterItem = null;
        if (be != null) {
            Float speed = invokeFloat(be, "getSpeed");
            Float theoreticalSpeed = invokeFloat(be, "getTheoreticalSpeed");
            Boolean overStressed = invokeBoolean(be, "isOverStressed");
            if (speed != null) {
                kinetic.put("speed", speed);
            }
            if (theoreticalSpeed != null) {
                kinetic.put("theoretical_speed", theoreticalSpeed);
            }
            if (overStressed != null) {
                kinetic.put("over_stressed", overStressed);
            }
            filterItem = extractFilterItem(be, level);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("block_id", blockId);
        data.put("x", pos.getX());
        data.put("y", pos.getY());
        data.put("z", pos.getZ());
        data.put("dimension", currentDim);
        data.put("distance", round2(dist));
        data.put("filter_item", filterItem);
        data.put("slots", slots);
        data.put("kinetic", kinetic);

        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Inspected Mechanical Chisel at " + pos.toShortString() + ".",
                data
        );
    }

    @Nullable
    private static Object getRecipeManager(ServerLevel level) {
        try {
            Class<?> cls = Class.forName(MANAGER_CLASS);
            try {
                Method getByBool = cls.getMethod("get", boolean.class);
                Object mgr = getByBool.invoke(null, false);
                if (mgr != null) {
                    return mgr;
                }
            } catch (ReflectiveOperationException ignored) {
            }
            Method getByLevel = cls.getMethod("get", LevelReader.class);
            return getByLevel.invoke(null, level);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    private static int readAllRecipesCount(@Nullable Object manager) {
        if (manager == null) {
            return 0;
        }
        try {
            Method method = manager.getClass().getMethod("getAllRecipes");
            Object raw = method.invoke(manager);
            if (raw instanceof List<?> list) {
                return list.size();
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return 0;
    }

    @Nullable
    private static Object getRecipeForItem(Object manager, Item item) {
        try {
            Method method = manager.getClass().getMethod("getRecipeForItem", ItemLike.class);
            return method.invoke(manager, item);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static boolean recipeContains(Object recipe, Item item) {
        try {
            Method method = recipe.getClass().getMethod("contains", ItemLike.class);
            Object res = method.invoke(recipe, item);
            return Boolean.TRUE.equals(res);
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private static float readWorth(Object recipe, Item item) {
        try {
            Method method = recipe.getClass().getMethod("getWorth", ItemLike.class);
            Object iw = method.invoke(recipe, item);
            if (iw != null) {
                Method worthMethod = iw.getClass().getMethod("worth");
                Object w = worthMethod.invoke(iw);
                if (w instanceof Number num) {
                    return num.floatValue();
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return 1.0f;
    }

    private static List<DecorativeChiselSupport.VariantEntry> extractRecipeVariants(Object recipe) {
        List<DecorativeChiselSupport.VariantEntry> variants = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try {
            Class<?> shapeClass = Class.forName(SHAPE_CLASS);
            Object[] shapes = shapeClass.getEnumConstants();
            Method entriesMethod = recipe.getClass().getMethod("entries");
            Object rawEntries = entriesMethod.invoke(recipe);
            if (!(rawEntries instanceof List<?> entries) || shapes == null) {
                return variants;
            }
            for (Object entry : entries) {
                if (entry == null) {
                    continue;
                }
                for (Object shape : shapes) {
                    String shapeName = shape.toString().toLowerCase(Locale.ROOT);
                    addItemWithWorth(entry, shape, shapeClass, shapeName, false, seen, variants);
                    addItemWithWorth(entry, shape, shapeClass, shapeName, true, seen, variants);
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return variants;
    }

    private static void addItemWithWorth(
            Object entry,
            Object shape,
            Class<?> shapeClass,
            String shapeName,
            boolean connecting,
            Set<String> seen,
            List<DecorativeChiselSupport.VariantEntry> out
    ) {
        try {
            String hasName = connecting ? "hasConnectingItem" : "hasRegularItem";
            String getName = connecting ? "getConnectingItem" : "getRegularItem";
            Method hasMethod = entry.getClass().getMethod(hasName, shapeClass);
            if (!Boolean.TRUE.equals(hasMethod.invoke(entry, shape))) {
                return;
            }
            Method getMethod = entry.getClass().getMethod(getName, shapeClass);
            Object iw = getMethod.invoke(entry, shape);
            if (iw == null) {
                return;
            }
            Item item = (Item) iw.getClass().getMethod("item").invoke(iw);
            if (item == null || item == Items.AIR) {
                return;
            }
            float worth = ((Number) iw.getClass().getMethod("worth").invoke(iw)).floatValue();
            String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
            if (!seen.add(itemId)) {
                return;
            }
            String displayName = new ItemStack(item).getHoverName().getString();
            out.add(new DecorativeChiselSupport.VariantEntry(
                    itemId, displayName, connecting, shapeName, null, null, worth
            ));
        } catch (ReflectiveOperationException ignored) {
        }
    }

    @Nullable
    private static Item findSiblingConnectingVariant(Object recipe, Item targetItem, boolean wantConnecting) {
        try {
            Class<?> shapeClass = Class.forName(SHAPE_CLASS);
            Object[] shapes = shapeClass.getEnumConstants();
            Method entriesMethod = recipe.getClass().getMethod("entries");
            Object rawEntries = entriesMethod.invoke(recipe);
            if (!(rawEntries instanceof List<?> entries) || shapes == null) {
                return null;
            }
            for (Object entry : entries) {
                if (entry == null) {
                    continue;
                }
                Method contains = entry.getClass().getMethod("contains", ItemLike.class);
                if (!Boolean.TRUE.equals(contains.invoke(entry, targetItem))) {
                    continue;
                }
                for (Object shape : shapes) {
                    Item reg = readEntryItem(entry, shape, shapeClass, false);
                    Item conn = readEntryItem(entry, shape, shapeClass, true);
                    if (targetItem == reg || targetItem == conn) {
                        return wantConnecting ? conn : reg;
                    }
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return null;
    }

    @Nullable
    private static Item readEntryItem(Object entry, Object shape, Class<?> shapeClass, boolean connecting) {
        try {
            String hasName = connecting ? "hasConnectingItem" : "hasRegularItem";
            String getName = connecting ? "getConnectingItem" : "getRegularItem";
            if (!Boolean.TRUE.equals(entry.getClass().getMethod(hasName, shapeClass).invoke(entry, shape))) {
                return null;
            }
            Object iw = entry.getClass().getMethod(getName, shapeClass).invoke(entry, shape);
            return iw == null ? null : (Item) iw.getClass().getMethod("item").invoke(iw);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    @Nullable
    private static CarriedChisel findCarriedChisel(SyntheticPlayer companion) {
        ItemStack main = companion.getMainHandItem();
        if (isRechiseledChisel(main)) {
            return new CarriedChisel(main, "mainhand", -1, BuiltInRegistries.ITEM.getKey(main.getItem()).toString());
        }
        ItemStack off = companion.getOffhandItem();
        if (isRechiseledChisel(off)) {
            return new CarriedChisel(off, "offhand", -1, BuiltInRegistries.ITEM.getKey(off.getItem()).toString());
        }
        Inventory inv = companion.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.getItem(i);
            if (isRechiseledChisel(stack)) {
                return new CarriedChisel(stack, "inventory:" + i, i, BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            }
        }
        return null;
    }

    private static boolean isRechiseledChisel(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (key != null && "rechiseled:chisel".equals(key.toString())) {
            return true;
        }
        try {
            Class<?> chiselClass = Class.forName(CHISEL_ITEM_CLASS);
            return chiselClass.isInstance(stack.getItem());
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return key != null && TARGET_MOD_ID.equals(key.getNamespace()) && key.getPath().contains("chisel");
        }
    }

    private static List<Map<String, Object>> scanNearbyMechanicalChisels(
            ServerLevel level,
            SyntheticPlayer companion,
            int radius
    ) {
        BlockPos center = companion.blockPosition();
        Vec3 eye = companion.getEyePosition();
        int vRadius = Math.min(radius, 8);
        List<Map<String, Object>> found = new ArrayList<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int dx = -radius; dx <= radius; dx++) {
            int bx = center.getX() + dx;
            for (int dz = -radius; dz <= radius; dz++) {
                int bz = center.getZ() + dz;
                if (!level.hasChunk(bx >> 4, bz >> 4)) {
                    continue;
                }
                for (int dy = -vRadius; dy <= vRadius; dy++) {
                    int by = center.getY() + dy;
                    if (by < level.getMinBuildHeight() || by >= level.getMaxBuildHeight()) {
                        continue;
                    }
                    cursor.set(bx, by, bz);
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir()) {
                        continue;
                    }
                    ResourceLocation key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                    if (key != null && MECHANICAL_CHISEL_BLOCK_ID.equals(key.toString())) {
                        BlockPos pos = cursor.immutable();
                        double dist = eye.distanceTo(Vec3.atCenterOf(pos));
                        Map<String, Object> map = new LinkedHashMap<>();
                        map.put("block_id", MECHANICAL_CHISEL_BLOCK_ID);
                        map.put("x", pos.getX());
                        map.put("y", pos.getY());
                        map.put("z", pos.getZ());
                        map.put("distance", round2(dist));
                        found.add(map);
                    }
                }
            }
        }
        found.sort(Comparator.comparingDouble(m -> ((Number) m.get("distance")).doubleValue()));
        return found;
    }

    @Nullable
    private static IItemHandler readInventoryField(BlockEntity be) {
        try {
            Field field = be.getClass().getField("inventory");
            Object val = field.get(be);
            if (val instanceof IItemHandler handler) {
                return handler;
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return null;
    }

    @Nullable
    private static String extractFilterItem(BlockEntity be, ServerLevel level) {
        try {
            CompoundTag tag = be.saveWithoutMetadata(level.registryAccess());
            if (tag.contains("Filter")) {
                CompoundTag filterTag = tag.getCompound("Filter");
                if (filterTag.contains("id")) {
                    return filterTag.getString("id");
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Nullable
    private static Float invokeFloat(Object target, String methodName) {
        try {
            Method m = target.getClass().getMethod(methodName);
            Object val = m.invoke(target);
            return val instanceof Number num ? num.floatValue() : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    @Nullable
    private static Boolean invokeBoolean(Object target, String methodName) {
        try {
            Method m = target.getClass().getMethod(methodName);
            Object val = m.invoke(target);
            return val instanceof Boolean b ? b : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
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

    private static boolean isModLoaded(String modId) {
        return ModList.get() != null && ModList.get().isLoaded(modId);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0d) / 100.0d;
    }

    private record CarriedChisel(
            ItemStack stack,
            String slotLabel,
            int inventorySlot,
            String itemId
    ) {
    }
}
