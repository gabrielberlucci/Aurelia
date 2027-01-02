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
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Optional Chipped adapter loaded strictly when {@code ModList.get().isLoaded("chipped")}.
 * Queries live {@link net.minecraft.world.item.crafting.RecipeManager} recipes across all 7 Chipped
 * workbenches so Muse can discover variants and convert blocks in 100% Survival mode without
 * relying on client-only stateless workbench GUI packets.
 */
public final class ChippedAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware {

    public static final String ADAPTER_ID = "chipped";
    public static final String TARGET_MOD_ID = "chipped";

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
        return List.of("chipped_benches", "chipped_variants", "chipped_convert");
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
            case "list_benches", "status" -> handleListBenches(action, params, companion);
            case "list_variants" -> handleListVariants(action, params, companion);
            case "convert", "craft" -> handleConvert(action, params, companion);
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private AdapterRegistry.CallResult handleListBenches(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        int radius = DecorativeChiselSupport.clampRadius(
                DecorativeChiselSupport.asInt(params, DecorativeChiselSupport.DEFAULT_BENCH_SCAN_RADIUS, "radius"),
                DecorativeChiselSupport.DEFAULT_BENCH_SCAN_RADIUS,
                1,
                DecorativeChiselSupport.MAX_BENCH_SCAN_RADIUS
        );
        ServerLevel level = companion.serverLevel();
        List<NearbyBench> nearby = scanNearbyBenches(level, companion, radius, null);

        List<Map<String, Object>> definitions = new ArrayList<>();
        for (DecorativeChiselSupport.BenchDefinition def : DecorativeChiselSupport.allChippedBenches()) {
            definitions.add(def.toMap());
        }
        List<Map<String, Object>> nearbyMaps = new ArrayList<>(nearby.size());
        for (NearbyBench bench : nearby) {
            nearbyMaps.add(bench.toMap());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("benches", definitions);
        data.put("nearby_benches", nearbyMaps);
        data.put("nearby_count", nearbyMaps.size());
        data.put("radius", radius);
        data.put("reach_limit", DecorativeChiselSupport.SURVIVAL_REACH_BLOCKS);
        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Found " + nearbyMaps.size() + " nearby Chipped bench(es) within " + radius + " blocks.",
                data
        );
    }

    private AdapterRegistry.CallResult handleListVariants(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        ItemStack sourceStack = resolveSourceItem(params, companion);
        if (sourceStack.isEmpty()) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_param",
                    "Provide a valid item_id or non-empty inventory_slot (0..35).",
                    ADAPTER_ID, action
            );
        }

        String rawBench = DecorativeChiselSupport.asString(params, "bench", "bench_id", "workbench");
        String benchFilter = null;
        if (rawBench != null) {
            benchFilter = DecorativeChiselSupport.normalizeBenchId(rawBench);
            if (benchFilter == null) {
                return AdapterRegistry.CallResult.failure(
                        "invalid_bench",
                        "Unknown Chipped bench '" + rawBench + "'.",
                        ADAPTER_ID, action
                );
            }
        }

        String query = DecorativeChiselSupport.asString(params, "query", "search");
        int limit = DecorativeChiselSupport.clampLimit(
                DecorativeChiselSupport.asInt(params, DecorativeChiselSupport.DEFAULT_VARIANT_LIMIT, "limit")
        );

        ServerLevel level = companion.serverLevel();
        Map<String, Set<Item>> variantsByBench = findVariantsByBench(level, sourceStack, benchFilter);

        List<DecorativeChiselSupport.VariantEntry> entries = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        List<Map<String, Object>> matchedBenches = new ArrayList<>();
        DecorativeChiselSupport.BenchDefinition primaryBench = null;

        for (Map.Entry<String, Set<Item>> entry : variantsByBench.entrySet()) {
            DecorativeChiselSupport.BenchDefinition def = DecorativeChiselSupport.benchById(entry.getKey());
            if (def == null || entry.getValue().isEmpty()) {
                continue;
            }
            if (primaryBench == null) {
                primaryBench = def;
            }
            Map<String, Object> benchInfo = new LinkedHashMap<>(def.toMap());
            benchInfo.put("variant_count", entry.getValue().size());
            matchedBenches.add(benchInfo);

            for (Item item : entry.getValue()) {
                String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
                String dedupKey = def.id() + "|" + itemId;
                if (!seenKeys.add(dedupKey)) {
                    continue;
                }
                String displayName = new ItemStack(item).getHoverName().getString();
                entries.add(new DecorativeChiselSupport.VariantEntry(
                        itemId, displayName, null, null, null, def.id(), null
                ));
            }
        }

        DecorativeChiselSupport.VariantPage page =
                DecorativeChiselSupport.filterAndPaginate(entries, query, "any", limit);
        List<Map<String, Object>> variantMaps = new ArrayList<>(page.variants().size());
        for (DecorativeChiselSupport.VariantEntry v : page.variants()) {
            variantMaps.add(v.toMap());
        }

        String sourceItemId = BuiltInRegistries.ITEM.getKey(sourceStack.getItem()).toString();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source_item", sourceItemId);
        data.put("bench", primaryBench != null ? primaryBench.id() : null);
        data.put("bench_block_id", primaryBench != null ? primaryBench.blockId() : null);
        data.put("matched_benches", matchedBenches);
        data.put("total_variants", page.totalUnfiltered());
        data.put("total_matches", page.totalMatches());
        data.put("truncated", page.truncated());
        data.put("variants", variantMaps);

        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Resolved " + page.totalMatches() + " Chipped variant(s) for " + sourceItemId + ".",
                data
        );
    }

    private AdapterRegistry.CallResult handleConvert(
            String action,
            Map<String, Object> params,
            SyntheticPlayer companion
    ) {
        Integer requestedSlot = DecorativeChiselSupport.asNullableInt(params, "inventory_slot", "slot");
        ItemStack sourceStack = resolveSourceItem(params, companion);
        if (sourceStack.isEmpty()) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_param",
                    "Provide a valid source_item (or item_id) or a non-empty inventory_slot (0..35).",
                    ADAPTER_ID, action
            );
        }

        String targetItemRaw = DecorativeChiselSupport.asString(params, "target_item", "target");
        if (targetItemRaw == null) {
            return AdapterRegistry.CallResult.failure("invalid_param", "target_item is required.", ADAPTER_ID, action);
        }
        Item targetItem = resolveItemById(targetItemRaw);
        if (targetItem == null || targetItem == Items.AIR) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_item", "Unknown target_item '" + targetItemRaw + "'.", ADAPTER_ID, action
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
        List<DecorativeChiselSupport.BenchDefinition> validBenches = findMatchingBenchesForPair(level, sourceStack, targetItem);
        if (validBenches.isEmpty()) {
            return DecorativeChiselSupport.failureWithData(
                    "variant_not_in_group",
                    "Target '" + targetItemId + "' is not a valid Chipped variant of '" + sourceItemId + "'.",
                    ADAPTER_ID, action,
                    Map.of("source_item", sourceItemId, "target_item", targetItemId)
            );
        }

        Set<String> validBenchIds = new LinkedHashSet<>();
        for (DecorativeChiselSupport.BenchDefinition def : validBenches) {
            validBenchIds.add(def.id());
        }

        // Resolve and validate bench position + survival reach
        Integer explicitX = DecorativeChiselSupport.asNullableInt(params, "x");
        Integer explicitY = DecorativeChiselSupport.asNullableInt(params, "y");
        Integer explicitZ = DecorativeChiselSupport.asNullableInt(params, "z");
        String requestedDim = DecorativeChiselSupport.asString(params, "dimension");
        String currentDim = level.dimension().location().toString();
        if (requestedDim != null && !requestedDim.equalsIgnoreCase(currentDim)) {
            return AdapterRegistry.CallResult.failure(
                    "wrong_dimension",
                    "Requested dimension '" + requestedDim + "' does not match companion dimension '" + currentDim + "'.",
                    ADAPTER_ID, action
            );
        }

        NearbyBench chosenBench;
        if (explicitX != null && explicitY != null && explicitZ != null) {
            BlockPos pos = new BlockPos(explicitX, explicitY, explicitZ);
            if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                return AdapterRegistry.CallResult.failure(
                        "chunk_unloaded", "Bench chunk at " + pos.toShortString() + " is not loaded.", ADAPTER_ID, action
                );
            }
            BlockState state = level.getBlockState(pos);
            String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            DecorativeChiselSupport.BenchDefinition def = DecorativeChiselSupport.benchByBlockId(blockId);
            if (def == null || !validBenchIds.contains(def.id())) {
                return DecorativeChiselSupport.failureWithData(
                        "invalid_bench",
                        "Block '" + blockId + "' at " + pos.toShortString() + " is not a valid Chipped bench for this conversion.",
                        ADAPTER_ID, action,
                        Map.of(
                                "found_block", blockId,
                                "required_benches", List.copyOf(validBenchIds)
                        )
                );
            }
            double dist = companion.getEyePosition().distanceTo(Vec3.atCenterOf(pos));
            if (dist > DecorativeChiselSupport.SURVIVAL_REACH_BLOCKS) {
                return DecorativeChiselSupport.failureWithData(
                        "out_of_reach",
                        "Chipped bench " + def.blockId() + " is out of survival reach (" + String.format(Locale.ROOT, "%.2f", dist) + " > 4.5 blocks).",
                        ADAPTER_ID, action,
                        Map.of(
                                "nearest_bench", new NearbyBench(def, pos, dist).toMap(),
                                "distance", round2(dist),
                                "max_reach", DecorativeChiselSupport.SURVIVAL_REACH_BLOCKS
                        )
                );
            }
            chosenBench = new NearbyBench(def, pos, dist);
        } else {
            List<NearbyBench> nearby = scanNearbyBenches(
                    level, companion, DecorativeChiselSupport.DEFAULT_BENCH_SCAN_RADIUS, validBenchIds
            );
            if (nearby.isEmpty()) {
                DecorativeChiselSupport.BenchDefinition primary = validBenches.get(0);
                return DecorativeChiselSupport.failureWithData(
                        "station_not_found",
                        "No matching Chipped bench (" + primary.blockId() + ") found within 16 blocks.",
                        ADAPTER_ID, action,
                        Map.of(
                                "required_bench", primary.id(),
                                "required_bench_block_id", primary.blockId(),
                                "required_benches", List.copyOf(validBenchIds)
                        )
                );
            }
            NearbyBench nearest = nearby.get(0);
            if (nearest.distance() > DecorativeChiselSupport.SURVIVAL_REACH_BLOCKS) {
                return DecorativeChiselSupport.failureWithData(
                        "out_of_reach",
                        "Nearest matching Chipped bench (" + nearest.bench().blockId() + ") is "
                                + String.format(Locale.ROOT, "%.2f", nearest.distance()) + " blocks away (max reach 4.5).",
                        ADAPTER_ID, action,
                        Map.of(
                                "nearest_bench", nearest.toMap(),
                                "distance", round2(nearest.distance()),
                                "max_reach", DecorativeChiselSupport.SURVIVAL_REACH_BLOCKS
                        )
                );
            }
            chosenBench = nearest;
        }

        String confirmationId = DecorativeChiselSupport.asString(params, "confirmation_id");
        if (safetyGuard != null) {
            BlockPos bp = chosenBench.pos();
            SafetyGuard.SafetyDecision benchDecision = safetyGuard.evaluateBlock(
                    SafetyGuard.BlockOperation.INTERACT,
                    currentDim,
                    bp.getX(), bp.getY(), bp.getZ(),
                    chosenBench.bench().blockId(),
                    false,
                    confirmationId
            );
            if (!benchDecision.allowed()) {
                return DecorativeChiselSupport.failureWithData(
                        benchDecision.code(),
                        benchDecision.reason(),
                        ADAPTER_ID, action,
                        Map.of("requires_confirmation", benchDecision.requiresConfirmation())
                );
            }

            SafetyGuard.SafetyDecision itemDecision = safetyGuard.evaluateRareItem(
                    sourceItemId,
                    sourceStack.getRarity().name(),
                    confirmationId
            );
            if (!itemDecision.allowed()) {
                return DecorativeChiselSupport.failureWithData(
                        itemDecision.code(),
                        itemDecision.reason(),
                        ADAPTER_ID, action,
                        Map.of("requires_confirmation", itemDecision.requiresConfirmation())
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

        int consumed = consumeSourceItems(companion.getInventory(), sourceItem, requestedSlot, toConvert);
        if (consumed <= 0) {
            return AdapterRegistry.CallResult.failure(
                    "missing_source_item", "Failed to consume source items from inventory.", ADAPTER_ID, action
            );
        }

        int droppedOverflow = deliverOutputStacks(companion, targetItem, consumed);
        companion.swing(InteractionHand.MAIN_HAND, true);

        Map<String, Object> posMap = new LinkedHashMap<>();
        posMap.put("x", chosenBench.pos().getX());
        posMap.put("y", chosenBench.pos().getY());
        posMap.put("z", chosenBench.pos().getZ());
        posMap.put("dimension", currentDim);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source_item", sourceItemId);
        data.put("target_item", targetItemId);
        data.put("converted_count", consumed);
        data.put("dropped_overflow", droppedOverflow);
        data.put("bench", chosenBench.bench().id());
        data.put("bench_block_id", chosenBench.bench().blockId());
        data.put("bench_pos", posMap);
        return AdapterRegistry.CallResult.success(
                ADAPTER_ID, action,
                "Converted " + consumed + "x " + sourceItemId + " into " + targetItemId + " at " + chosenBench.bench().blockId() + ".",
                data
        );
    }

    private static Map<String, Set<Item>> findVariantsByBench(
            ServerLevel level,
            ItemStack sourceStack,
            @Nullable String benchFilter
    ) {
        Map<String, Set<Item>> byBench = new LinkedHashMap<>();
        Collection<RecipeHolder<?>> allRecipes = level.getRecipeManager().getRecipes();
        for (RecipeHolder<?> holder : allRecipes) {
            Recipe<?> recipe = holder.value();
            ResourceLocation typeKey = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
            if (typeKey == null || !TARGET_MOD_ID.equals(typeKey.getNamespace())) {
                continue;
            }
            DecorativeChiselSupport.BenchDefinition bench = DecorativeChiselSupport.benchByRecipeTypeId(typeKey.toString());
            if (bench == null) {
                continue;
            }
            if (benchFilter != null && !benchFilter.equals(bench.id())) {
                continue;
            }
            Set<Item> family = extractMatchingFamily(recipe, sourceStack);
            if (!family.isEmpty()) {
                byBench.computeIfAbsent(bench.id(), ignored -> new LinkedHashSet<>()).addAll(family);
            }
        }
        return byBench;
    }

    private static List<DecorativeChiselSupport.BenchDefinition> findMatchingBenchesForPair(
            ServerLevel level,
            ItemStack sourceStack,
            Item targetItem
    ) {
        List<DecorativeChiselSupport.BenchDefinition> matched = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (RecipeHolder<?> holder : level.getRecipeManager().getRecipes()) {
            Recipe<?> recipe = holder.value();
            ResourceLocation typeKey = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
            if (typeKey == null || !TARGET_MOD_ID.equals(typeKey.getNamespace())) {
                continue;
            }
            DecorativeChiselSupport.BenchDefinition bench = DecorativeChiselSupport.benchByRecipeTypeId(typeKey.toString());
            if (bench == null || seen.contains(bench.id())) {
                continue;
            }
            Set<Item> family = extractMatchingFamily(recipe, sourceStack);
            if (family.contains(targetItem)) {
                seen.add(bench.id());
                matched.add(bench);
            }
        }
        return matched;
    }

    /**
     * Extracts the exact interchangeable Chipped variant family containing {@code sourceStack} from
     * a live {@code ChippedRecipe} instance without mixing unrelated families in the same recipe.
     */
    private static Set<Item> extractMatchingFamily(Recipe<?> recipe, ItemStack sourceStack) {
        Set<Item> result = new LinkedHashSet<>();

        // 1. Primary 1.21.1 Chipped API: ChippedRecipe#getResults(ItemStack) -> Stream<ItemStack>
        try {
            Method getResults = recipe.getClass().getMethod("getResults", ItemStack.class);
            Object raw = getResults.invoke(recipe, sourceStack);
            if (raw instanceof Stream<?> stream) {
                try (stream) {
                    stream.forEach(elem -> {
                        if (elem instanceof ItemStack stack && !stack.isEmpty()) {
                            result.add(stack.getItem());
                        }
                    });
                }
            }
            if (!result.isEmpty()) {
                result.add(sourceStack.getItem());
                return result;
            }
        } catch (ReflectiveOperationException ignored) {
        }

        // 2. Fallback: ChippedRecipe#ingredients() (1.21.1 record accessor) or Recipe#getIngredients()
        List<Ingredient> ingredients = readIngredients(recipe);
        for (Ingredient ingredient : ingredients) {
            if (ingredient != null && ingredient.test(sourceStack)) {
                for (ItemStack candidate : ingredient.getItems()) {
                    if (!candidate.isEmpty()) {
                        result.add(candidate.getItem());
                    }
                }
            }
        }
        if (!result.isEmpty()) {
            result.add(sourceStack.getItem());
            return result;
        }

        // 3. Secondary fallback for older/forked Chipped builds exposing tags() -> List<HolderSet<Item>>
        try {
            Method tagsMethod = recipe.getClass().getMethod("tags");
            Object rawTags = tagsMethod.invoke(recipe);
            if (rawTags instanceof Iterable<?> iterable) {
                for (Object elem : iterable) {
                    if (elem instanceof HolderSet<?> holderSet) {
                        Set<Item> group = new LinkedHashSet<>();
                        boolean containsSource = false;
                        for (Holder<?> holder : holderSet) {
                            if (holder.value() instanceof Item item) {
                                group.add(item);
                                if (item == sourceStack.getItem()) {
                                    containsSource = true;
                                }
                            }
                        }
                        if (containsSource) {
                            result.addAll(group);
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }

        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<Ingredient> readIngredients(Recipe<?> recipe) {
        try {
            Method method = recipe.getClass().getMethod("ingredients");
            Object raw = method.invoke(recipe);
            if (raw instanceof List<?> list && !list.isEmpty()) {
                List<Ingredient> out = new ArrayList<>(list.size());
                for (Object elem : list) {
                    if (elem instanceof Ingredient ing) {
                        out.add(ing);
                    }
                }
                return out;
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return recipe.getIngredients();
    }

    private static List<NearbyBench> scanNearbyBenches(
            ServerLevel level,
            SyntheticPlayer companion,
            int radius,
            @Nullable Set<String> benchFilter
    ) {
        BlockPos center = companion.blockPosition();
        Vec3 eye = companion.getEyePosition();
        int verticalRadius = Math.min(radius, 8);
        List<NearbyBench> found = new ArrayList<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int dx = -radius; dx <= radius; dx++) {
            int bx = center.getX() + dx;
            for (int dz = -radius; dz <= radius; dz++) {
                int bz = center.getZ() + dz;
                if (!level.hasChunk(bx >> 4, bz >> 4)) {
                    continue;
                }
                for (int dy = -verticalRadius; dy <= verticalRadius; dy++) {
                    int by = center.getY() + dy;
                    if (by < level.getMinBuildHeight() || by >= level.getMaxBuildHeight()) {
                        continue;
                    }
                    cursor.set(bx, by, bz);
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir()) {
                        continue;
                    }
                    ResourceLocation blockKey = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                    if (blockKey == null || !TARGET_MOD_ID.equals(blockKey.getNamespace())) {
                        continue;
                    }
                    DecorativeChiselSupport.BenchDefinition def = DecorativeChiselSupport.benchByBlockId(blockKey.toString());
                    if (def == null) {
                        continue;
                    }
                    if (benchFilter != null && !benchFilter.contains(def.id())) {
                        continue;
                    }
                    BlockPos immutable = cursor.immutable();
                    double dist = eye.distanceTo(Vec3.atCenterOf(immutable));
                    found.add(new NearbyBench(def, immutable, dist));
                }
            }
        }

        found.sort(Comparator.comparingDouble(NearbyBench::distance));
        return found;
    }

    private static ItemStack resolveSourceItem(Map<String, Object> params, SyntheticPlayer companion) {
        Integer slot = DecorativeChiselSupport.asNullableInt(params, "inventory_slot", "slot");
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

    private static double round2(double value) {
        return Math.round(value * 100.0d) / 100.0d;
    }

    private record NearbyBench(
            DecorativeChiselSupport.BenchDefinition bench,
            BlockPos pos,
            double distance
    ) {
        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("bench", bench.id());
            map.put("block_id", bench.blockId());
            map.put("x", pos.getX());
            map.put("y", pos.getY());
            map.put("z", pos.getZ());
            map.put("distance", round2(distance));
            map.put("in_reach", distance <= DecorativeChiselSupport.SURVIVAL_REACH_BLOCKS);
            return map;
        }
    }
}
