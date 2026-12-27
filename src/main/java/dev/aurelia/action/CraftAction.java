package dev.aurelia.action;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.storage.ContainerInspector;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Executes {@code POST /action/craft} across four vanilla station modes:
 * <ul>
 *   <li>{@code crafting}: 2x2 hand crafting and 3x3 Crafting Table recipes via {@link RecipeManager}</li>
 *   <li>{@code smelting}: Furnace / Blast Furnace / Smoker ({@code status}, {@code collect}, {@code smelt})</li>
 *   <li>{@code enchanting}: {@link EnchantmentMenu} ({@code list} and {@code apply} with Lapis &amp; XP)</li>
 *   <li>{@code anvil}: {@link AnvilMenu} ({@code preview} and {@code apply} combining/repairing/renaming)</li>
 * </ul>
 * Navigates within survival reach ({@code <= 4.5} blocks) when a station block is required and
 * enforces {@link SafetyGuard} rare-item locks and foreign-claim checks.
 */
public final class CraftAction implements CompanionAction {

    private static final double SURVIVAL_REACH = 4.5;
    private static final int STATION_SEARCH_RADIUS = 16;
    private static final int MAX_SMELT_WAIT_TICKS = 1200;
    private static final int MAX_PULL_ATTEMPTS = 24;

    private final String id;
    private final BridgeState.CraftActionRequest request;
    @Nullable
    private final UnifiedStorageService unifiedStorage;
    @Nullable
    private final AdapterRegistry adapterRegistry;

    private boolean navigating = false;
    @Nullable
    private BlockPos resolvedStationPos = null;
    private boolean furnaceLoaded = false;
    private int smeltWaitTicks = 0;
    private int smeltTargetCount = 0;
    private int smeltCollectedCount = 0;
    @Nullable
    private BlockPos pendingPullChestPos = null;
    @Nullable
    private String pendingPullItemId = null;
    private int pendingPullCount = 0;
    private int pullAttempts = 0;
    private final List<Map<String, Object>> pulledRecords = new ArrayList<>();

    public CraftAction(String id, BridgeState.CraftActionRequest request) {
        this(id, request, null, null);
    }

    public CraftAction(String id, BridgeState.CraftActionRequest request, @Nullable UnifiedStorageService unifiedStorage) {
        this(id, request, unifiedStorage, null);
    }

    public CraftAction(
            String id,
            BridgeState.CraftActionRequest request,
            @Nullable UnifiedStorageService unifiedStorage,
            @Nullable AdapterRegistry adapterRegistry
    ) {
        this.id = id;
        this.request = request;
        this.unifiedStorage = unifiedStorage;
        this.adapterRegistry = adapterRegistry;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "craft";
    }

    @Override
    public String statusLabel() {
        String station = normalizedStation();
        return switch (station) {
            case "smelting" -> "smelting";
            case "enchanting" -> "enchanting";
            case "anvil" -> "anvil";
            default -> "crafting";
        };
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();
        String station = normalizedStation();

        return switch (station) {
            case "crafting" -> tickCrafting(ctx, companion, level);
            case "smelting" -> tickSmelting(ctx, companion, level);
            case "enchanting" -> tickEnchanting(ctx, companion, level);
            case "anvil" -> tickAnvil(ctx, companion, level);
            default -> ActionTickResult.failed("invalid_station",
                    "Unknown station '" + station + "'. Use: crafting, smelting, enchanting, anvil", summary());
        };
    }

    // --- 1. Crafting (2x2 hand & 3x3 Crafting Table) ---

    private ActionTickResult tickCrafting(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        RecipeHolder<CraftingRecipe> holder = resolveCraftingRecipe(ctx, companion, level);
        if (holder == null) {
            return ActionTickResult.failed("recipe_not_found",
                    "No matching crafting recipe found for request", summary());
        }

        CraftingRecipe recipe = holder.value();
        Inventory inv = companion.getInventory();
        ItemStack previewResult = recipe.getResultItem(level.registryAccess());
        int yieldPerCraft = Math.max(1, previewResult.getCount());
        int desiredOutput = Math.clamp(request.count(), 1, 64);
        int craftsNeeded = (desiredOutput + yieldPerCraft - 1) / yieldPerCraft;

        // If pull_from_storage is enabled and ingredients are missing, pull from backpack/network/base_chest_map first
        if (request.pullFromStorage() && unifiedStorage != null) {
            if (pendingPullChestPos != null && pendingPullItemId != null) {
                return continueBaseChestPull(ctx, companion, level);
            }
            if (findRecipeAssignments(inv, recipe) == null && pullAttempts < MAX_PULL_ATTEMPTS) {
                MissingIngredient missing = findFirstMissingIngredient(inv, recipe);
                if (missing != null) {
                    ActionTickResult pullStep = attemptStoragePull(ctx, companion, level, missing.candidateItemIds(), Math.max(1, missing.neededPerCraft() * craftsNeeded));
                    if (pullStep != null) {
                        return pullStep;
                    }
                }
            }
        }

        boolean needsTable = !recipe.canCraftInDimensions(2, 2);
        BlockPos tablePos = null;
        String portableItemId = null;

        if (needsTable) {
            portableItemId = findPortableCraftingItem(companion, adapterRegistry);
            if (portableItemId == null) {
                tablePos = resolveStationBlock(companion, level, state -> state.is(Blocks.CRAFTING_TABLE));
                if (tablePos == null) {
                    return ActionTickResult.failed("station_not_found",
                            "No Crafting Table found within " + STATION_SEARCH_RADIUS + " blocks for 3x3 recipe " + holder.id(),
                            Map.of("recipe_id", holder.id().toString()));
                }
                ActionTickResult nav = ensureInReach(ctx, companion, level, tablePos);
                if (nav != null) {
                    return nav;
                }
            }
        }

        int craftsExecuted = 0;
        int totalProduced = 0;
        String outputItemId = BuiltInRegistries.ITEM.getKey(previewResult.getItem()).toString();
        String failureCode = null;
        String failureMsg = null;

        for (int c = 0; c < craftsNeeded; c++) {
            int[] slotAssignments = findRecipeAssignments(inv, recipe);
            if (slotAssignments == null) {
                failureCode = craftsExecuted == 0 ? "missing_ingredients" : null;
                failureMsg = craftsExecuted == 0 ? "Missing required ingredients for recipe " + holder.id() : null;
                break;
            }

            // Check SafetyGuard rare-item lock on every consumed slot
            for (int slotIdx : slotAssignments) {
                if (slotIdx < 0) {
                    continue;
                }
                ItemStack s = inv.items.get(slotIdx);
                if (s.isEmpty()) {
                    continue;
                }
                String itemId = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
                SafetyGuard.SafetyDecision d = ctx.safetyGuard().evaluateRareItem(itemId, s.getRarity().name(), request.confirmationId());
                if (!d.allowed()) {
                    if (craftsExecuted == 0) {
                        return ActionTickResult.failed(d.code(), d.reason(), Map.of(
                                "item_id", itemId,
                                "requires_confirmation", true,
                                "scope", SafetyGuard.itemScopeKey(itemId)
                        ));
                    }
                    failureCode = null;
                    slotAssignments = null;
                    break;
                }
            }
            if (slotAssignments == null) {
                break;
            }

            // Build authentic CraftingInput preserving exact shaped coordinates
            CraftingInput input = buildCraftingInput(inv, recipe, slotAssignments);
            if (!recipe.matches(input, level)) {
                failureCode = craftsExecuted == 0 ? "recipe_mismatch" : null;
                failureMsg = craftsExecuted == 0 ? "Recipe matching failed for " + holder.id() : null;
                break;
            }

            ItemStack assembled = recipe.assemble(input, level.registryAccess());
            if (assembled.isEmpty()) {
                failureCode = craftsExecuted == 0 ? "assemble_failed" : null;
                failureMsg = craftsExecuted == 0 ? "Recipe assembled an empty stack for " + holder.id() : null;
                break;
            }

            NonNullList<ItemStack> remainders = recipe.getRemainingItems(input);

            // Consume matched ingredients
            for (int slotIdx : slotAssignments) {
                if (slotIdx < 0) {
                    continue;
                }
                ItemStack stack = inv.items.get(slotIdx);
                stack.shrink(1);
                if (stack.isEmpty()) {
                    inv.items.set(slotIdx, ItemStack.EMPTY);
                }
            }

            // Return container remainders (buckets, glass bottles, etc.) and output
            for (ItemStack rem : remainders) {
                if (!rem.isEmpty()) {
                    giveOrDrop(companion, rem);
                }
            }
            outputItemId = BuiltInRegistries.ITEM.getKey(assembled.getItem()).toString();
            totalProduced += assembled.getCount();
            giveOrDrop(companion, assembled);
            craftsExecuted++;
        }

        if (craftsExecuted == 0) {
            return ActionTickResult.failed(
                    failureCode != null ? failureCode : "craft_failed",
                    failureMsg != null ? failureMsg : "Could not craft " + holder.id(),
                    Map.of("recipe_id", holder.id().toString())
            );
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("station", "crafting");
        details.put("recipe_id", holder.id().toString());
        details.put("item_id", outputItemId);
        details.put("crafts_executed", craftsExecuted);
        details.put("output_count", totalProduced);
        details.put("used_crafting_table", needsTable && portableItemId == null);
        if (needsTable) {
            if (portableItemId != null) {
                details.put("station_source", "portable_item");
                details.put("portable_item_id", portableItemId);
            } else {
                details.put("station_source", "block");
            }
        }
        if (tablePos != null) {
            details.put("station_pos", posMap(tablePos));
        }
        if (!pulledRecords.isEmpty()) {
            details.put("pulled_from_storage", List.copyOf(pulledRecords));
        }
        return ActionTickResult.completed(details);
    }

    @Nullable
    private RecipeHolder<CraftingRecipe> resolveCraftingRecipe(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        RecipeManager manager = ctx.server().getRecipeManager();
        if (request.recipeId() != null && !request.recipeId().isBlank()) {
            ResourceLocation key = ResourceLocation.tryParse(request.recipeId().trim());
            if (key == null) {
                return null;
            }
            Optional<RecipeHolder<?>> found = manager.byKey(key);
            if (found.isPresent() && found.get().value() instanceof CraftingRecipe cr) {
                return new RecipeHolder<>(found.get().id(), cr);
            }
            return null;
        }

        if (request.itemId() == null || request.itemId().isBlank()) {
            return null;
        }
        String wantedId = request.itemId().trim().toLowerCase(Locale.ROOT);
        Inventory inv = companion.getInventory();
        RecipeHolder<CraftingRecipe> fallback = null;
        RecipeHolder<CraftingRecipe> craftableFallback = null;
        RecipeHolder<CraftingRecipe> storageCraftableFallback = null;

        for (RecipeHolder<CraftingRecipe> holder : manager.getAllRecipesFor(RecipeType.CRAFTING)) {
            ItemStack out = holder.value().getResultItem(level.registryAccess());
            if (out.isEmpty()) {
                continue;
            }
            String outId = BuiltInRegistries.ITEM.getKey(out.getItem()).toString();
            if (!outId.equals(wantedId)) {
                continue;
            }
            if (fallback == null) {
                fallback = holder;
            }
            boolean canNow = findRecipeAssignments(inv, holder.value()) != null;
            if (canNow) {
                if (holder.value().canCraftInDimensions(2, 2)) {
                    return holder;
                }
                if (craftableFallback == null) {
                    craftableFallback = holder;
                }
                continue;
            }
            if (request.pullFromStorage() && unifiedStorage != null
                    && canCraftWithStorage(companion, inv, holder.value(), ctx.safetyGuard())) {
                if (holder.value().canCraftInDimensions(2, 2)) {
                    if (storageCraftableFallback == null || !storageCraftableFallback.value().canCraftInDimensions(2, 2)) {
                        storageCraftableFallback = holder;
                    }
                } else if (storageCraftableFallback == null) {
                    storageCraftableFallback = holder;
                }
            }
        }
        if (craftableFallback != null) {
            return craftableFallback;
        }
        if (storageCraftableFallback != null) {
            return storageCraftableFallback;
        }
        return fallback;
    }

    private boolean canCraftWithStorage(
            SyntheticPlayer companion,
            Inventory inv,
            CraftingRecipe recipe,
            SafetyGuard safetyGuard
    ) {
        if (unifiedStorage == null) {
            return false;
        }
        int[] counts = new int[inv.items.size()];
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            counts[i] = s.isEmpty() ? 0 : s.getCount();
        }
        Map<String, Integer> virtualStorage = new LinkedHashMap<>();
        for (Ingredient ing : recipe.getIngredients()) {
            if (ing.isEmpty()) {
                continue;
            }
            boolean matchedInv = false;
            for (int slot = 0; slot < inv.items.size(); slot++) {
                if (counts[slot] > 0 && ing.test(inv.items.get(slot))) {
                    counts[slot]--;
                    matchedInv = true;
                    break;
                }
            }
            if (matchedInv) {
                continue;
            }
            boolean foundInStorage = false;
            for (ItemStack candidate : ing.getItems()) {
                if (candidate.isEmpty()) {
                    continue;
                }
                String id = BuiltInRegistries.ITEM.getKey(candidate.getItem()).toString();
                if (!safetyGuard.evaluateRareItem(id, candidate.getRarity().name(), request.confirmationId()).allowed()) {
                    continue;
                }
                int available = virtualStorage.computeIfAbsent(id, key -> {
                    UnifiedStorageService.SearchResponse sr = unifiedStorage.search(
                            companion,
                            new UnifiedStorageService.SearchRequest(
                                    key,
                                    companion.serverLevel().dimension().location().toString(),
                                    UnifiedStorageService.DEFAULT_PULL_MAX_DISTANCE,
                                    List.of(
                                            UnifiedStorageService.TIER_BACKPACK,
                                            UnifiedStorageService.TIER_NETWORK,
                                            UnifiedStorageService.TIER_BASE_CHEST_MAP
                                    ),
                                    20
                            )
                    );
                    int exact = 0;
                    for (UnifiedStorageService.SearchMatchEntry m : sr.matches()) {
                        if (key.equals(m.itemId())) {
                            exact += m.count();
                        }
                    }
                    return exact;
                });
                if (available > 0) {
                    virtualStorage.put(id, available - 1);
                    foundInStorage = true;
                    break;
                }
            }
            if (!foundInStorage) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    private static int[] findRecipeAssignments(Inventory inv, CraftingRecipe recipe) {
        List<Ingredient> ingredients = recipe.getIngredients();
        int width;
        int height;
        if (recipe instanceof ShapedRecipe shaped) {
            width = shaped.getWidth();
            height = shaped.getHeight();
        } else {
            width = Math.min(3, Math.max(1, ingredients.size()));
            height = (ingredients.size() + width - 1) / width;
        }

        int[] counts = new int[inv.items.size()];
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            counts[i] = s.isEmpty() ? 0 : s.getCount();
        }

        int totalCells = Math.max(ingredients.size(), width * height);
        int[] assigned = new int[totalCells];
        for (int i = 0; i < assigned.length; i++) {
            assigned[i] = -1;
        }

        if (backtrackIngredients(inv, ingredients, counts, assigned, 0)) {
            return assigned;
        }
        return null;
    }

    private static boolean backtrackIngredients(
            Inventory inv,
            List<Ingredient> ingredients,
            int[] remainingCounts,
            int[] assigned,
            int index
    ) {
        if (index >= ingredients.size()) {
            return true;
        }
        Ingredient ing = ingredients.get(index);
        if (ing.isEmpty()) {
            assigned[index] = -1;
            return backtrackIngredients(inv, ingredients, remainingCounts, assigned, index + 1);
        }
        for (int slot = 0; slot < inv.items.size(); slot++) {
            if (remainingCounts[slot] <= 0) {
                continue;
            }
            ItemStack stack = inv.items.get(slot);
            if (!stack.isEmpty() && ing.test(stack)) {
                remainingCounts[slot]--;
                assigned[index] = slot;
                if (backtrackIngredients(inv, ingredients, remainingCounts, assigned, index + 1)) {
                    return true;
                }
                assigned[index] = -1;
                remainingCounts[slot]++;
            }
        }
        return false;
    }

    private static CraftingInput buildCraftingInput(Inventory inv, CraftingRecipe recipe, int[] assigned) {
        int width;
        int height;
        if (recipe instanceof ShapedRecipe shaped) {
            width = shaped.getWidth();
            height = shaped.getHeight();
        } else {
            int nonEmpty = 0;
            for (int slot : assigned) {
                if (slot >= 0) {
                    nonEmpty++;
                }
            }
            width = nonEmpty <= 1 ? 1 : (nonEmpty <= 4 ? 2 : 3);
            height = Math.max(1, (nonEmpty + width - 1) / width);
        }

        int size = width * height;
        List<ItemStack> grid = new ArrayList<>(Collections.nCopies(size, ItemStack.EMPTY));
        if (recipe instanceof ShapedRecipe) {
            for (int i = 0; i < Math.min(size, assigned.length); i++) {
                if (assigned[i] >= 0) {
                    grid.set(i, inv.items.get(assigned[i]).copyWithCount(1));
                }
            }
        } else {
            int cursor = 0;
            for (int slot : assigned) {
                if (slot >= 0 && cursor < size) {
                    grid.set(cursor++, inv.items.get(slot).copyWithCount(1));
                }
            }
        }
        return CraftingInput.of(width, height, grid);
    }

    // --- 2. Smelting (Furnace / Blast Furnace / Smoker) ---

    private ActionTickResult tickSmelting(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        BlockPos furnacePos = resolveStationBlock(companion, level, state ->
                state.is(Blocks.FURNACE) || state.is(Blocks.BLAST_FURNACE) || state.is(Blocks.SMOKER));
        if (furnacePos == null) {
            return ActionTickResult.failed("station_not_found",
                    "No Furnace, Blast Furnace, or Smoker found within " + STATION_SEARCH_RADIUS + " blocks", summary());
        }

        ActionTickResult nav = ensureInReach(ctx, companion, level, furnacePos);
        if (nav != null) {
            return nav;
        }

        BlockEntity be = level.getBlockEntity(furnacePos);
        if (!(be instanceof AbstractFurnaceBlockEntity furnace)) {
            return ActionTickResult.failed("invalid_station", "Target block is not a furnace", Map.of("station_pos", posMap(furnacePos)));
        }

        String mode = request.mode() == null || request.mode().isBlank()
                ? "smelt"
                : request.mode().trim().toLowerCase(Locale.ROOT);

        if ("status".equals(mode)) {
            return ActionTickResult.completed(furnaceStatusMap(furnacePos, furnace));
        }

        if ("collect".equals(mode)) {
            int collected = collectFurnaceOutput(companion, furnace);
            Map<String, Object> details = furnaceStatusMap(furnacePos, furnace);
            details.put("mode", "collect");
            details.put("collected_count", collected);
            return ActionTickResult.completed(details);
        }

        if (!"smelt".equals(mode)) {
            return ActionTickResult.failed("invalid_mode", "Unknown smelting mode '" + mode + "'. Use: smelt, collect, status", summary());
        }

        if (!furnaceLoaded) {
            if (request.pullFromStorage() && unifiedStorage != null) {
                if (pendingPullChestPos != null && pendingPullItemId != null) {
                    return continueBaseChestPull(ctx, companion, level);
                }
                String inputItemId = request.itemId() != null ? request.itemId().trim().toLowerCase(Locale.ROOT) : "";
                if (!inputItemId.isEmpty() && findItemSlot(companion.getInventory(), inputItemId) < 0 && pullAttempts < MAX_PULL_ATTEMPTS) {
                    ActionTickResult pullStep = attemptStoragePull(ctx, companion, level, Set.of(inputItemId), Math.clamp(request.count(), 1, 64));
                    if (pullStep != null) {
                        return pullStep;
                    }
                }
            }
            ActionTickResult loadError = loadFurnaceInputs(ctx, companion, level, furnacePos, furnace);
            if (loadError != null) {
                return loadError;
            }
            furnaceLoaded = true;
            smeltTargetCount = Math.clamp(request.count(), 1, 64);
            smeltWaitTicks = 0;
            smeltCollectedCount = 0;

            if (!request.collect()) {
                Map<String, Object> details = furnaceStatusMap(furnacePos, furnace);
                details.put("mode", "smelt");
                details.put("loaded", true);
                return ActionTickResult.completed(details);
            }
        }

        // Wait for smelting completion and collect output
        smeltWaitTicks++;
        ItemStack resultSlot = furnace.getItem(2);
        if (!resultSlot.isEmpty()) {
            smeltCollectedCount += collectFurnaceOutput(companion, furnace);
        }

        boolean done = smeltCollectedCount >= smeltTargetCount
                || (furnace.getItem(0).isEmpty() && furnace.getItem(2).isEmpty());
        if (done || smeltWaitTicks >= MAX_SMELT_WAIT_TICKS) {
            Map<String, Object> details = furnaceStatusMap(furnacePos, furnace);
            details.put("mode", "smelt");
            details.put("collected_count", smeltCollectedCount);
            details.put("waited_ticks", smeltWaitTicks);
            details.put("timed_out", !done);
            return ActionTickResult.completed(details);
        }
        return ActionTickResult.running();
    }

    @Nullable
    private ActionTickResult loadFurnaceInputs(
            ActionContext ctx,
            SyntheticPlayer companion,
            ServerLevel level,
            BlockPos furnacePos,
            AbstractFurnaceBlockEntity furnace
    ) {
        String inputItemId = request.itemId() != null ? request.itemId().trim().toLowerCase(Locale.ROOT) : "";
        if (inputItemId.isEmpty()) {
            return ActionTickResult.failed("missing_item_id", "item_id is required for station=smelting mode=smelt", summary());
        }

        RecipeType<? extends AbstractCookingRecipe> recipeType = furnace instanceof BlastFurnaceBlockEntity
                ? RecipeType.BLASTING
                : furnace instanceof SmokerBlockEntity ? RecipeType.SMOKING : RecipeType.SMELTING;

        Inventory inv = companion.getInventory();
        int inputSlot = findItemSlot(inv, inputItemId);
        if (inputSlot < 0) {
            return ActionTickResult.failed("missing_ingredients", "Item " + inputItemId + " not found in inventory", summary());
        }

        ItemStack candidateInput = inv.items.get(inputSlot);
        SafetyGuard.SafetyDecision rareInput = ctx.safetyGuard().evaluateRareItem(
                inputItemId, candidateInput.getRarity().name(), request.confirmationId()
        );
        if (!rareInput.allowed()) {
            return ActionTickResult.failed(rareInput.code(), rareInput.reason(), Map.of(
                    "item_id", inputItemId,
                    "requires_confirmation", true,
                    "scope", SafetyGuard.itemScopeKey(inputItemId)
            ));
        }

        Optional<? extends RecipeHolder<? extends AbstractCookingRecipe>> recipe = ctx.server().getRecipeManager()
                .getRecipeFor(recipeType, new SingleRecipeInput(candidateInput.copyWithCount(1)), level);
        if (recipe.isEmpty()) {
            return ActionTickResult.failed("recipe_not_found",
                    "Item " + inputItemId + " has no matching smelting recipe for " + BuiltInRegistries.BLOCK.getKey(furnace.getBlockState().getBlock()),
                    summary());
        }

        ItemStack existingInput = furnace.getItem(0);
        if (!existingInput.isEmpty() && !ItemStack.isSameItemSameComponents(existingInput, candidateInput)) {
            return ActionTickResult.failed("furnace_busy", "Furnace already contains a different input item", furnaceStatusMap(furnacePos, furnace));
        }

        int desiredCount = Math.clamp(request.count(), 1, 64);
        int space = existingInput.isEmpty() ? candidateInput.getMaxStackSize() : existingInput.getMaxStackSize() - existingInput.getCount();
        int moveCount = Math.min(Math.min(desiredCount, candidateInput.getCount()), space);
        if (moveCount <= 0) {
            return ActionTickResult.failed("furnace_full", "Furnace input slot is full", furnaceStatusMap(furnacePos, furnace));
        }

        ItemStack toInsert = candidateInput.copyWithCount(moveCount);
        candidateInput.shrink(moveCount);
        if (candidateInput.isEmpty()) {
            inv.items.set(inputSlot, ItemStack.EMPTY);
        }
        if (existingInput.isEmpty()) {
            furnace.setItem(0, toInsert);
        } else {
            existingInput.grow(moveCount);
            furnace.setItem(0, existingInput);
        }

        // Insert fuel if furnace is empty in fuel slot
        if (furnace.getItem(1).isEmpty()) {
            int fuelSlot = findFuelSlot(inv, request.fuelItem(), ctx.safetyGuard(), request.confirmationId());
            if (fuelSlot >= 0) {
                ItemStack fuelStack = inv.items.get(fuelSlot);
                String fuelId = BuiltInRegistries.ITEM.getKey(fuelStack.getItem()).toString();
                int fuelTake = Math.min(fuelStack.getCount(), Math.max(1, (moveCount + 7) / 8));
                // Prefer 1 coal/charcoal for up to 8 items, or more planks/sticks as needed
                if (fuelId.equals("minecraft:lava_bucket")) {
                    fuelTake = 1;
                } else if (fuelId.contains("planks") || fuelId.contains("log")) {
                    fuelTake = Math.min(fuelStack.getCount(), Math.max(1, moveCount));
                }
                furnace.setItem(1, fuelStack.copyWithCount(fuelTake));
                fuelStack.shrink(fuelTake);
                if (fuelStack.isEmpty()) {
                    inv.items.set(fuelSlot, ItemStack.EMPTY);
                }
            }
        }

        furnace.setChanged();
        return null;
    }

    private static int findFuelSlot(Inventory inv, @Nullable String preferredFuel, SafetyGuard safetyGuard, @Nullable String confirmationId) {
        if (preferredFuel != null && !preferredFuel.isBlank()) {
            int idx = findItemSlot(inv, preferredFuel.trim().toLowerCase(Locale.ROOT));
            if (idx >= 0 && AbstractFurnaceBlockEntity.isFuel(inv.items.get(idx))) {
                return idx;
            }
        }
        // Prefer coal/charcoal/coal block first, then any safe fuel
        int fallback = -1;
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (s.isEmpty() || !AbstractFurnaceBlockEntity.isFuel(s)) {
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
            if (!safetyGuard.evaluateRareItem(id, s.getRarity().name(), confirmationId).allowed()) {
                continue;
            }
            if (id.equals("minecraft:coal") || id.equals("minecraft:charcoal")) {
                return i;
            }
            if (fallback < 0) {
                fallback = i;
            }
        }
        return fallback;
    }

    private static int collectFurnaceOutput(SyntheticPlayer companion, AbstractFurnaceBlockEntity furnace) {
        ItemStack output = furnace.getItem(2);
        if (output.isEmpty()) {
            return 0;
        }
        int count = output.getCount();
        giveOrDrop(companion, output.copy());
        furnace.setItem(2, ItemStack.EMPTY);
        furnace.awardUsedRecipesAndPopExperience(companion);
        furnace.setChanged();
        return count;
    }

    private static Map<String, Object> furnaceStatusMap(BlockPos pos, AbstractFurnaceBlockEntity furnace) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("station", "smelting");
        map.put("station_pos", posMap(pos));
        map.put("input", stackSummaryOrNull(furnace.getItem(0)));
        map.put("fuel", stackSummaryOrNull(furnace.getItem(1)));
        map.put("result", stackSummaryOrNull(furnace.getItem(2)));
        return map;
    }

    // --- 3. Enchanting Table (EnchantmentMenu) ---

    private ActionTickResult tickEnchanting(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        BlockPos tablePos = resolveStationBlock(companion, level, state -> state.is(Blocks.ENCHANTING_TABLE));
        if (tablePos == null) {
            return ActionTickResult.failed("station_not_found",
                    "No Enchanting Table found within " + STATION_SEARCH_RADIUS + " blocks", summary());
        }

        ActionTickResult nav = ensureInReach(ctx, companion, level, tablePos);
        if (nav != null) {
            return nav;
        }

        String mode = request.mode() == null || request.mode().isBlank()
                ? "list"
                : request.mode().trim().toLowerCase(Locale.ROOT);

        Inventory inv = companion.getInventory();
        int targetInvSlot = resolveInventorySlot(inv, request.inventorySlot(), request.itemId());
        if (targetInvSlot < 0) {
            return ActionTickResult.failed("item_not_found", "Target item to enchant not found in inventory", summary());
        }

        ItemStack originalItem = inv.items.get(targetInvSlot);
        if (originalItem.isEmpty()) {
            return ActionTickResult.failed("empty_slot", "Inventory slot " + targetInvSlot + " is empty", summary());
        }
        String itemId = BuiltInRegistries.ITEM.getKey(originalItem.getItem()).toString();

        if ("apply".equals(mode)) {
            SafetyGuard.SafetyDecision rare = ctx.safetyGuard().evaluateRareItem(itemId, originalItem.getRarity().name(), request.confirmationId());
            if (!rare.allowed()) {
                return ActionTickResult.failed(rare.code(), rare.reason(), Map.of(
                        "item_id", itemId,
                        "requires_confirmation", true,
                        "scope", SafetyGuard.itemScopeKey(itemId)
                ));
            }
        }

        // Split 1 item out if stacked (e.g., books)
        ItemStack enchantTarget = originalItem.copyWithCount(1);
        originalItem.shrink(1);
        if (originalItem.isEmpty()) {
            inv.items.set(targetInvSlot, ItemStack.EMPTY);
        }

        int lapisSlot = findItemSlot(inv, "minecraft:lapis_lazuli");
        ItemStack lapisTaken = ItemStack.EMPTY;
        if (lapisSlot >= 0) {
            lapisTaken = inv.items.get(lapisSlot).copy();
            inv.items.set(lapisSlot, ItemStack.EMPTY);
        }

        EnchantmentMenu menu = new EnchantmentMenu(0, inv, ContainerLevelAccess.create(level, tablePos));
        try {
            menu.getSlot(0).set(enchantTarget);
            if (!lapisTaken.isEmpty()) {
                menu.getSlot(1).set(lapisTaken);
            }
            menu.slotsChanged(menu.getSlot(0).container);

            int lapisCount = menu.getGoldCount();
            List<Map<String, Object>> options = new ArrayList<>(3);
            var enchRegistry = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).asHolderIdMap();
            for (int i = 0; i < 3; i++) {
                int cost = menu.costs[i];
                int lapisCost = i + 1;
                Holder<Enchantment> clueHolder = enchRegistry.byId(menu.enchantClue[i]);
                String clueId = clueHolder != null
                        ? clueHolder.unwrapKey().map(k -> k.location().toString()).orElse("unknown")
                        : null;
                boolean affordable = cost > 0
                        && (companion.getAbilities().instabuild
                            || (companion.experienceLevel >= cost && lapisCount >= lapisCost));
                Map<String, Object> opt = new LinkedHashMap<>();
                opt.put("index", i);
                opt.put("level_cost", cost);
                opt.put("lapis_cost", lapisCost);
                opt.put("enchant_clue_id", clueId);
                opt.put("enchant_clue_level", menu.levelClue[i]);
                opt.put("affordable", affordable);
                options.add(opt);
            }

            if ("list".equals(mode)) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("station", "enchanting");
                details.put("mode", "list");
                details.put("station_pos", posMap(tablePos));
                details.put("item_id", itemId);
                details.put("experience_level", companion.experienceLevel);
                details.put("lapis_available", lapisCount);
                details.put("enchant_options", options);
                return ActionTickResult.completed(details);
            }

            if (!"apply".equals(mode)) {
                return ActionTickResult.failed("invalid_mode", "Unknown enchanting mode '" + mode + "'. Use: list, apply", summary());
            }

            Integer optIndex = request.optionIndex();
            if (optIndex == null || optIndex < 0 || optIndex > 2) {
                return ActionTickResult.failed("invalid_option_index", "option_index must be 0, 1, or 2 for enchanting apply", summary());
            }
            int requiredLevels = menu.costs[optIndex];
            int requiredLapis = optIndex + 1;
            if (requiredLevels <= 0) {
                return ActionTickResult.failed("option_unavailable", "Enchanting slot " + optIndex + " has no available enchantment", Map.of("enchant_options", options));
            }
            if (!companion.getAbilities().instabuild) {
                if (companion.experienceLevel < requiredLevels) {
                    return ActionTickResult.failed("insufficient_xp",
                            "Need XP level " + requiredLevels + " (have " + companion.experienceLevel + ")",
                            Map.of("required_levels", requiredLevels, "experience_level", companion.experienceLevel));
                }
                if (lapisCount < requiredLapis) {
                    return ActionTickResult.failed("insufficient_lapis",
                            "Need " + requiredLapis + " lapis lazuli (have " + lapisCount + ")",
                            Map.of("required_lapis", requiredLapis, "lapis_available", lapisCount));
                }
            }

            int xpBefore = companion.experienceLevel;
            boolean ok = menu.clickMenuButton(companion, optIndex);
            if (!ok) {
                return ActionTickResult.failed("enchant_failed", "Enchanting table rejected option " + optIndex, Map.of("enchant_options", options));
            }

            ItemStack enchantedItem = menu.getSlot(0).getItem();
            Map<String, Integer> applied = new LinkedHashMap<>();
            ItemEnchantments stored = enchantedItem.is(Items.ENCHANTED_BOOK)
                    ? enchantedItem.getOrDefault(DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY)
                    : enchantedItem.getEnchantments();
            for (var e : stored.entrySet()) {
                String enchId = e.getKey().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
                applied.put(enchId, e.getIntValue());
            }

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("station", "enchanting");
            details.put("mode", "apply");
            details.put("station_pos", posMap(tablePos));
            details.put("option_index", optIndex);
            details.put("result_item", BuiltInRegistries.ITEM.getKey(enchantedItem.getItem()).toString());
            details.put("applied_enchantments", applied);
            details.put("experience_level_before", xpBefore);
            details.put("experience_level_after", companion.experienceLevel);
            details.put("lapis_remaining", menu.getGoldCount());
            return ActionTickResult.completed(details);
        } finally {
            // Return both menu slots back cleanly before calling menu.removed(companion)
            ItemStack slot0 = menu.getSlot(0).getItem();
            if (!slot0.isEmpty()) {
                returnToPreferredSlotOrAdd(companion, slot0.copy(), targetInvSlot);
                menu.getSlot(0).set(ItemStack.EMPTY);
            }
            ItemStack slot1 = menu.getSlot(1).getItem();
            if (!slot1.isEmpty()) {
                returnToPreferredSlotOrAdd(companion, slot1.copy(), lapisSlot);
                menu.getSlot(1).set(ItemStack.EMPTY);
            }
            menu.removed(companion);
        }
    }

    // --- 4. Anvil (AnvilMenu) ---

    private ActionTickResult tickAnvil(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        BlockPos anvilPos = resolveStationBlock(companion, level, state -> state.is(BlockTags.ANVIL));
        if (anvilPos == null) {
            return ActionTickResult.failed("station_not_found",
                    "No Anvil found within " + STATION_SEARCH_RADIUS + " blocks", summary());
        }

        ActionTickResult nav = ensureInReach(ctx, companion, level, anvilPos);
        if (nav != null) {
            return nav;
        }

        String mode = request.mode() == null || request.mode().isBlank()
                ? "preview"
                : request.mode().trim().toLowerCase(Locale.ROOT);

        Inventory inv = companion.getInventory();
        int leftSlot = resolveInventorySlot(inv, request.leftSlot(), request.itemId());
        if (leftSlot < 0) {
            return ActionTickResult.failed("item_not_found", "Left anvil item not found in inventory", summary());
        }
        int rightSlot = request.rightSlot() != null ? request.rightSlot() : -1;
        if (request.rightSlot() != null && (rightSlot < 0 || rightSlot >= inv.items.size())) {
            return ActionTickResult.failed("invalid_slot", "right_slot out of range", summary());
        }
        if (rightSlot == leftSlot) {
            return ActionTickResult.failed("invalid_slot", "left_slot and right_slot must be distinct", summary());
        }

        ItemStack leftOrig = inv.items.get(leftSlot);
        if (leftOrig.isEmpty()) {
            return ActionTickResult.failed("empty_slot", "left_slot " + leftSlot + " is empty", summary());
        }
        ItemStack rightOrig = rightSlot >= 0 ? inv.items.get(rightSlot) : ItemStack.EMPTY;

        if ("apply".equals(mode)) {
            String leftId = BuiltInRegistries.ITEM.getKey(leftOrig.getItem()).toString();
            SafetyGuard.SafetyDecision dLeft = ctx.safetyGuard().evaluateRareItem(leftId, leftOrig.getRarity().name(), request.confirmationId());
            if (!dLeft.allowed()) {
                return ActionTickResult.failed(dLeft.code(), dLeft.reason(), Map.of(
                        "item_id", leftId,
                        "requires_confirmation", true,
                        "scope", SafetyGuard.itemScopeKey(leftId)
                ));
            }
            if (!rightOrig.isEmpty()) {
                String rightId = BuiltInRegistries.ITEM.getKey(rightOrig.getItem()).toString();
                SafetyGuard.SafetyDecision dRight = ctx.safetyGuard().evaluateRareItem(rightId, rightOrig.getRarity().name(), request.confirmationId());
                if (!dRight.allowed()) {
                    return ActionTickResult.failed(dRight.code(), dRight.reason(), Map.of(
                            "item_id", rightId,
                            "requires_confirmation", true,
                            "scope", SafetyGuard.itemScopeKey(rightId)
                    ));
                }
            }
        }

        ItemStack leftCopy = leftOrig.copy();
        ItemStack rightCopy = rightOrig.isEmpty() ? ItemStack.EMPTY : rightOrig.copy();
        inv.items.set(leftSlot, ItemStack.EMPTY);
        if (rightSlot >= 0) {
            inv.items.set(rightSlot, ItemStack.EMPTY);
        }

        AnvilMenu menu = new AnvilMenu(0, inv, ContainerLevelAccess.create(level, anvilPos));
        try {
            menu.getSlot(AnvilMenu.INPUT_SLOT).set(leftCopy);
            menu.getSlot(AnvilMenu.ADDITIONAL_SLOT).set(rightCopy);
            if (request.renameText() != null) {
                menu.setItemName(request.renameText());
            }
            menu.createResult();

            ItemStack result = menu.getSlot(AnvilMenu.RESULT_SLOT).getItem();
            int xpCost = menu.getCost();
            boolean valid = !result.isEmpty();
            boolean affordable = valid && (companion.getAbilities().instabuild || companion.experienceLevel >= xpCost);

            if ("preview".equals(mode)) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("station", "anvil");
                details.put("mode", "preview");
                details.put("station_pos", posMap(anvilPos));
                details.put("valid", valid);
                details.put("xp_cost", xpCost);
                details.put("repair_item_count_cost", menu.repairItemCountCost);
                details.put("affordable", affordable);
                details.put("experience_level", companion.experienceLevel);
                details.put("left_item", stackSummaryOrNull(leftCopy));
                details.put("right_item", stackSummaryOrNull(rightCopy));
                details.put("result_item", stackSummaryOrNull(result));
                return ActionTickResult.completed(details);
            }

            if (!"apply".equals(mode)) {
                return ActionTickResult.failed("invalid_mode", "Unknown anvil mode '" + mode + "'. Use: preview, apply", summary());
            }
            if (!valid) {
                return ActionTickResult.failed("invalid_anvil_operation", "Anvil produced no valid output for supplied items/rename", summary());
            }
            if (!affordable) {
                return ActionTickResult.failed("insufficient_xp",
                        "Need XP level " + xpCost + " (have " + companion.experienceLevel + ")",
                        Map.of("xp_cost", xpCost, "experience_level", companion.experienceLevel));
            }

            int xpBefore = companion.experienceLevel;
            ItemStack taken = result.copy();
            menu.getSlot(AnvilMenu.RESULT_SLOT).set(ItemStack.EMPTY);
            menu.getSlot(AnvilMenu.RESULT_SLOT).onTake(companion, taken);
            returnToPreferredSlotOrAdd(companion, taken, leftSlot);

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("station", "anvil");
            details.put("mode", "apply");
            details.put("station_pos", posMap(anvilPos));
            details.put("result_item", stackSummaryOrNull(taken));
            details.put("xp_cost", xpCost);
            details.put("experience_level_before", xpBefore);
            details.put("experience_level_after", companion.experienceLevel);
            return ActionTickResult.completed(details);
        } finally {
            ItemStack remLeft = menu.getSlot(AnvilMenu.INPUT_SLOT).getItem();
            if (!remLeft.isEmpty()) {
                returnToPreferredSlotOrAdd(companion, remLeft.copy(), leftSlot);
                menu.getSlot(AnvilMenu.INPUT_SLOT).set(ItemStack.EMPTY);
            }
            ItemStack remRight = menu.getSlot(AnvilMenu.ADDITIONAL_SLOT).getItem();
            if (!remRight.isEmpty()) {
                returnToPreferredSlotOrAdd(companion, remRight.copy(), rightSlot);
                menu.getSlot(AnvilMenu.ADDITIONAL_SLOT).set(ItemStack.EMPTY);
            }
            menu.removed(companion);
        }
    }

    // --- Shared station navigation and inventory helpers ---

    @Nullable
    private BlockPos resolveStationBlock(SyntheticPlayer companion, ServerLevel level, Predicate<BlockState> matcher) {
        if (request.stationPos() != null) {
            BlockPos pos = new BlockPos(request.stationPos().x(), request.stationPos().y(), request.stationPos().z());
            if (level.isLoaded(pos) && matcher.test(level.getBlockState(pos))) {
                return pos;
            }
            return null;
        }
        if (resolvedStationPos != null && level.isLoaded(resolvedStationPos) && matcher.test(level.getBlockState(resolvedStationPos))) {
            return resolvedStationPos;
        }

        BlockPos origin = companion.blockPosition();
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dx = -STATION_SEARCH_RADIUS; dx <= STATION_SEARCH_RADIUS; dx++) {
            for (int dz = -STATION_SEARCH_RADIUS; dz <= STATION_SEARCH_RADIUS; dz++) {
                if (dx * dx + dz * dz > STATION_SEARCH_RADIUS * STATION_SEARCH_RADIUS) {
                    continue;
                }
                for (int dy = -6; dy <= 6; dy++) {
                    cursor.set(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
                    if (!level.isLoaded(cursor)) {
                        continue;
                    }
                    if (matcher.test(level.getBlockState(cursor))) {
                        double d = cursor.distSqr(origin);
                        if (d < bestDistSq) {
                            bestDistSq = d;
                            best = cursor.immutable();
                        }
                    }
                }
            }
        }
        resolvedStationPos = best;
        return best;
    }

    @Nullable
    private ActionTickResult ensureInReach(ActionContext ctx, SyntheticPlayer companion, ServerLevel level, BlockPos targetPos) {
        BlockState state = level.getBlockState(targetPos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        SafetyGuard.SafetyDecision claim = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                level.dimension().location().toString(),
                targetPos.getX(),
                targetPos.getY(),
                targetPos.getZ(),
                blockId,
                level.getBlockEntity(targetPos) != null,
                request.confirmationId()
        );
        if (!claim.allowed()) {
            return ActionTickResult.failed(claim.code(), claim.reason(), Map.of("hard_denied", claim.hardDenied()));
        }

        Vec3 center = Vec3.atCenterOf(targetPos);
        if (companion.getEyePosition().distanceTo(center) > SURVIVAL_REACH) {
            if (!navigating) {
                ctx.locomotion().setTarget(center, 3.0, false, true, true, request.confirmationId());
                navigating = true;
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(center) > SURVIVAL_REACH) {
                    return ActionTickResult.failed(
                            outcome.errorCode() != null ? outcome.errorCode() : "station_unreachable",
                            outcome.message() != null ? outcome.message() : "Could not reach station at " + targetPos.toShortString(),
                            Map.of("station_pos", posMap(targetPos))
                    );
                }
            }
            return ActionTickResult.running();
        }
        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }
        LocomotionController.facePoint(companion, center);
        return null;
    }

    private String normalizedStation() {
        return request.station() == null || request.station().isBlank()
                ? "crafting"
                : request.station().trim().toLowerCase(Locale.ROOT);
    }

    private static int resolveInventorySlot(Inventory inv, @Nullable Integer explicitSlot, @Nullable String itemId) {
        if (explicitSlot != null) {
            return explicitSlot >= 0 && explicitSlot < inv.items.size() ? explicitSlot : -1;
        }
        if (itemId != null && !itemId.isBlank()) {
            return findItemSlot(inv, itemId.trim().toLowerCase(Locale.ROOT));
        }
        return -1;
    }

    @Nullable
    private static String findPortableCraftingItem(SyntheticPlayer companion, @Nullable AdapterRegistry adapterRegistry) {
        Inventory inv = companion.getInventory();
        for (ItemStack stack : inv.items) {
            if (!stack.isEmpty()) {
                String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                if (PortableCraftingMatcher.isPortableCraftingTable(itemId)) {
                    return itemId;
                }
            }
        }
        ItemStack offhand = companion.getOffhandItem();
        if (!offhand.isEmpty()) {
            String itemId = BuiltInRegistries.ITEM.getKey(offhand.getItem()).toString();
            if (PortableCraftingMatcher.isPortableCraftingTable(itemId)) {
                return itemId;
            }
        }
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry entry : adapterRegistry.listCurioSlots(companion)) {
                if (entry == null || entry.stack() == null || entry.stack().isEmpty()) {
                    continue;
                }
                String itemId = BuiltInRegistries.ITEM.getKey(entry.stack().getItem()).toString();
                if (PortableCraftingMatcher.isPortableCraftingTable(itemId)) {
                    return itemId;
                }
            }
        }
        return null;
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

    private static void returnToPreferredSlotOrAdd(SyntheticPlayer companion, ItemStack stack, int preferredSlot) {
        if (stack.isEmpty()) {
            return;
        }
        Inventory inv = companion.getInventory();
        if (preferredSlot >= 0 && preferredSlot < inv.items.size() && inv.items.get(preferredSlot).isEmpty()) {
            inv.items.set(preferredSlot, stack);
            return;
        }
        giveOrDrop(companion, stack);
    }

    private static void giveOrDrop(SyntheticPlayer companion, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        if (!companion.getInventory().add(stack)) {
            companion.drop(stack, false);
        }
    }

    private static Map<String, Object> posMap(BlockPos pos) {
        return Map.of("x", pos.getX(), "y", pos.getY(), "z", pos.getZ());
    }

    @Nullable
    private static Map<String, Object> stackSummaryOrNull(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        map.put("count", stack.getCount());
        map.put("display_name", stack.getHoverName().getString());
        if (stack.isDamageableItem()) {
            map.put("damage", stack.getDamageValue());
            map.put("max_damage", stack.getMaxDamage());
        }
        return map;
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("station", normalizedStation());
        if (request.mode() != null) {
            map.put("mode", request.mode());
        }
        if (request.recipeId() != null) {
            map.put("recipe_id", request.recipeId());
        }
        if (request.itemId() != null) {
            map.put("item_id", request.itemId());
        }
        map.put("count", request.count());
        if (request.pullFromStorage()) {
            map.put("pull_from_storage", true);
        }
        return map;
    }

    // --- Unified Storage ingredient sourcing (when pull_from_storage: true) ---

    @Nullable
    private ActionTickResult attemptStoragePull(
            ActionContext ctx,
            SyntheticPlayer companion,
            ServerLevel level,
            Set<String> candidateItemIds,
            int neededCount
    ) {
        if (unifiedStorage == null || candidateItemIds.isEmpty()) {
            return null;
        }
        // 1. Try backpack / network StorageProviders first (canonical priority order)
        for (String candidateId : candidateItemIds) {
            UnifiedStorageService.ProviderPullResult providerPull = unifiedStorage.pullFromProviders(
                    companion, candidateId, neededCount, ctx.safetyGuard(), request.confirmationId()
            );
            if (providerPull.pulledCount() > 0) {
                for (UnifiedStorageService.PullRecord rec : providerPull.records()) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("item_id", rec.itemId());
                    entry.put("count", rec.count());
                    entry.put("source_tier", rec.sourceTier());
                    entry.put("source_id", rec.sourceId());
                    pulledRecords.add(entry);
                }
                pullAttempts++;
                return ActionTickResult.running();
            }
        }

        // 2. Fall back to nearest safe indexed Base Chest Map container
        UnifiedStorageService.ChestSourceCandidate chest = unifiedStorage.findNearestBaseChestWithItem(
                companion,
                level,
                candidateItemIds,
                UnifiedStorageService.DEFAULT_PULL_MAX_DISTANCE,
                ctx.safetyGuard(),
                request.confirmationId()
        );
        if (chest == null) {
            return null;
        }
        this.pendingPullChestPos = chest.pos();
        this.pendingPullItemId = chest.itemId();
        this.pendingPullCount = Math.max(1, Math.min(chest.availableCount(), neededCount));
        return continueBaseChestPull(ctx, companion, level);
    }

    private ActionTickResult continueBaseChestPull(
            ActionContext ctx,
            SyntheticPlayer companion,
            ServerLevel level
    ) {
        BlockPos chestPos = this.pendingPullChestPos;
        String itemId = this.pendingPullItemId;
        int wantCount = this.pendingPullCount;
        if (chestPos == null || itemId == null || unifiedStorage == null) {
            clearPendingPull();
            return ActionTickResult.running();
        }
        if (!level.isLoaded(chestPos)) {
            clearPendingPull();
            pullAttempts++;
            return ActionTickResult.running();
        }

        ActionTickResult nav = ensureInReach(ctx, companion, level, chestPos);
        if (nav != null) {
            if (nav.state() == ActionTickResult.State.FAILED) {
                clearPendingPull();
                pullAttempts++;
                return ActionTickResult.running();
            }
            return nav;
        }

        int withdrawn = ContainerInspector.withdrawForCrafting(
                companion,
                chestPos,
                itemId,
                wantCount,
                ctx.safetyGuard(),
                request.confirmationId(),
                unifiedStorage.memoryStore()
        );
        if (withdrawn > 0) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("item_id", itemId);
            entry.put("count", withdrawn);
            entry.put("source_tier", UnifiedStorageService.TIER_BASE_CHEST_MAP);
            entry.put("source_id", level.dimension().location() + "@" + chestPos.getX() + "," + chestPos.getY() + "," + chestPos.getZ());
            pulledRecords.add(entry);
        }
        clearPendingPull();
        pullAttempts++;
        return ActionTickResult.running();
    }

    private void clearPendingPull() {
        this.pendingPullChestPos = null;
        this.pendingPullItemId = null;
        this.pendingPullCount = 0;
    }

    @Nullable
    private static MissingIngredient findFirstMissingIngredient(Inventory inv, CraftingRecipe recipe) {
        int[] counts = new int[inv.items.size()];
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            counts[i] = s.isEmpty() ? 0 : s.getCount();
        }

        List<Ingredient> ingredients = recipe.getIngredients();
        Ingredient firstMissing = null;
        int missingCount = 0;

        for (Ingredient ing : ingredients) {
            if (ing.isEmpty()) {
                continue;
            }
            boolean matched = false;
            for (int slot = 0; slot < inv.items.size(); slot++) {
                if (counts[slot] > 0 && ing.test(inv.items.get(slot))) {
                    counts[slot]--;
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                if (firstMissing == null) {
                    firstMissing = ing;
                    missingCount = 1;
                } else if (sameIngredientCandidates(firstMissing, ing)) {
                    missingCount++;
                }
            }
        }

        if (firstMissing == null) {
            return null;
        }
        Set<String> candidateIds = new LinkedHashSet<>();
        for (ItemStack stack : firstMissing.getItems()) {
            if (!stack.isEmpty()) {
                candidateIds.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            }
        }
        return candidateIds.isEmpty() ? null : new MissingIngredient(candidateIds, missingCount);
    }

    private static boolean sameIngredientCandidates(Ingredient a, Ingredient b) {
        ItemStack[] itemsA = a.getItems();
        ItemStack[] itemsB = b.getItems();
        if (itemsA.length != itemsB.length || itemsA.length == 0) {
            return false;
        }
        return BuiltInRegistries.ITEM.getKey(itemsA[0].getItem())
                .equals(BuiltInRegistries.ITEM.getKey(itemsB[0].getItem()));
    }

    private record MissingIngredient(Set<String> candidateItemIds, int neededPerCraft) {
    }
}
