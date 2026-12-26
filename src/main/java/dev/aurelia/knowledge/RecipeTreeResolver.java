package dev.aurelia.knowledge;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.ToIntFunction;

/**
 * Resolves deterministic, cycle-safe recursive crafting dependency trees from a {@link RecipeIndex},
 * producing bottom-up crafting steps and aggregated raw material requirements optionally diffed
 * against live {@code UnifiedStorageService} stock counts.
 */
public final class RecipeTreeResolver {

    public static final int DEFAULT_DEPTH = 4;
    public static final int MAX_ABSOLUTE_DEPTH = 8;
    public static final int MAX_COUNT = 10000;
    public static final int MAX_DISTINCT_STORAGE_QUERIES = 128;

    private static final List<String> DEFAULT_TYPE_PRIORITY = List.of(
            "minecraft:crafting",
            "minecraft:crafting_shaped",
            "minecraft:crafting_shapeless",
            "minecraft:smelting",
            "minecraft:blasting",
            "minecraft:stonecutting",
            "minecraft:smoking",
            "minecraft:campfire_cooking",
            "minecraft:smithing"
    );

    private RecipeTreeResolver() {
    }

    /**
     * Resolves a crafting tree for {@code request}.
     *
     * @param index           immutable recipe index snapshot
     * @param request         target item, count, depth, storage flag, and preferred recipe types
     * @param maxAllowedDepth clamped server config ceiling ({@code 1..8})
     * @param storageLookup   optional callback returning total available quantity of an item ID
     */
    public static TreeResult resolve(
            RecipeIndex index,
            TreeRequest request,
            int maxAllowedDepth,
            @Nullable ToIntFunction<String> storageLookup
    ) {
        String targetItem = RecipeIndex.normalizeItemId(request.item());
        if (targetItem.isEmpty()) {
            throw new IllegalArgumentException("item must be a non-empty item ID");
        }
        int count = Math.clamp(request.count() > 0 ? request.count() : 1, 1, MAX_COUNT);
        int ceiling = Math.clamp(maxAllowedDepth, 1, MAX_ABSOLUTE_DEPTH);
        int maxDepth = Math.clamp(request.maxDepth() > 0 ? request.maxDepth() : DEFAULT_DEPTH, 1, ceiling);
        boolean checkStorage = request.includeStorage() && storageLookup != null;

        List<String> preferredTypes = new ArrayList<>();
        if (request.preferredTypes() != null) {
            for (String raw : request.preferredTypes()) {
                if (raw != null && !raw.isBlank()) {
                    preferredTypes.add(RecipeIndex.normalizeItemId(raw));
                }
            }
        }

        ResolverContext ctx = new ResolverContext(index, maxDepth, checkStorage, storageLookup, preferredTypes);
        int rootAvailable = checkStorage ? ctx.initialStock(targetItem) : 0;
        Set<String> visiting = new HashSet<>();
        TreeNode root = ctx.expand(targetItem, count, 0, visiting, true);

        // Build deterministic bottom-up steps list and aggregated raw materials
        List<Map<String, Object>> steps = new ArrayList<>(ctx.steps.size());
        for (int i = 0; i < ctx.steps.size(); i++) {
            CraftStep s = ctx.steps.get(i);
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("step", i + 1);
            sm.put("recipe_id", s.recipeId());
            sm.put("recipe_type", s.recipeType());
            sm.put("output_item", s.outputItem());
            sm.put("output_count", s.outputCount());
            sm.put("batches", s.batches());
            sm.put("total_output", s.totalOutput());
            sm.put("inputs", s.inputs());
            steps.add(sm);
        }

        List<RawMaterial> rawMaterials = new ArrayList<>(ctx.rawTotals.size());
        for (Map.Entry<String, Integer> entry : ctx.rawTotals.entrySet()) {
            String itemId = entry.getKey();
            int required = entry.getValue();
            int available = checkStorage ? ctx.initialStock(itemId) : 0;
            int missing = checkStorage ? Math.max(0, required - available) : required;
            rawMaterials.add(new RawMaterial(itemId, required, checkStorage ? available : null, missing));
        }

        return new TreeResult(
                targetItem,
                count,
                maxDepth,
                checkStorage,
                ctx.cycleDetected,
                Math.max(0, count - rootAvailable),
                checkStorage ? rootAvailable : null,
                root,
                List.copyOf(steps),
                List.copyOf(rawMaterials)
        );
    }

    public static Map<String, Object> toResponseMap(TreeResult result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("item", result.item());
        body.put("count", result.count());
        body.put("max_depth", result.maxDepth());
        body.put("storage_checked", result.storageChecked());
        body.put("cycle_detected", result.cycleDetected());
        body.put("root_available", result.rootAvailable());
        body.put("root_missing", result.rootMissing());
        body.put("root", nodeToMap(result.root()));
        body.put("steps", result.steps());

        List<Map<String, Object>> raws = new ArrayList<>(result.rawMaterials().size());
        for (RawMaterial rm : result.rawMaterials()) {
            Map<String, Object> rmMap = new LinkedHashMap<>();
            rmMap.put("item_id", rm.itemId());
            rmMap.put("required", rm.required());
            rmMap.put("available", rm.available());
            rmMap.put("missing", rm.missing());
            raws.add(rmMap);
        }
        body.put("raw_materials", raws);
        return body;
    }

    private static Map<String, Object> nodeToMap(@Nullable TreeNode node) {
        if (node == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("item_id", node.itemId());
        map.put("required", node.required());
        map.put("available", node.available());
        map.put("missing", node.missing());
        map.put("recipe_id", node.recipeId());
        map.put("recipe_type", node.recipeType());
        map.put("source", node.source());
        map.put("craft_batches", node.craftBatches());
        map.put("output_count", node.outputCount());
        map.put("surplus", node.surplus());
        map.put("leaf_reason", node.leafReason());
        if (!node.tags().isEmpty()) {
            map.put("tags", node.tags());
        }
        if (!node.alternatives().isEmpty()) {
            map.put("alternatives", node.alternatives());
        }
        List<Map<String, Object>> childMaps = new ArrayList<>(node.children().size());
        for (TreeNode child : node.children()) {
            childMaps.add(nodeToMap(child));
        }
        map.put("children", childMaps);
        return map;
    }

    private static final class ResolverContext {
        final RecipeIndex index;
        final int maxDepth;
        final boolean checkStorage;
        final @Nullable ToIntFunction<String> storageLookup;
        final List<String> preferredTypes;

        final Map<String, Integer> initialStockCache = new HashMap<>();
        final Map<String, Integer> remainingStock = new HashMap<>();
        final List<CraftStep> steps = new ArrayList<>();
        final Map<String, Integer> rawTotals = new TreeMap<>();
        boolean cycleDetected = false;

        ResolverContext(
                RecipeIndex index,
                int maxDepth,
                boolean checkStorage,
                @Nullable ToIntFunction<String> storageLookup,
                List<String> preferredTypes
        ) {
            this.index = index;
            this.maxDepth = maxDepth;
            this.checkStorage = checkStorage;
            this.storageLookup = storageLookup;
            this.preferredTypes = preferredTypes;
        }

        int initialStock(String itemId) {
            if (!checkStorage || storageLookup == null) {
                return 0;
            }
            Integer cached = initialStockCache.get(itemId);
            if (cached != null) {
                return cached;
            }
            if (initialStockCache.size() >= MAX_DISTINCT_STORAGE_QUERIES) {
                return 0;
            }
            int qty = 0;
            try {
                qty = Math.max(0, storageLookup.applyAsInt(itemId));
            } catch (Throwable ignored) {
                qty = 0;
            }
            initialStockCache.put(itemId, qty);
            remainingStock.put(itemId, qty);
            return qty;
        }

        int consumeStock(String itemId, int needed) {
            if (!checkStorage || needed <= 0) {
                return 0;
            }
            initialStock(itemId);
            int avail = remainingStock.getOrDefault(itemId, 0);
            int used = Math.min(avail, needed);
            remainingStock.put(itemId, avail - used);
            return used;
        }

        TreeNode expand(String itemId, int required, int depth, Set<String> visiting, boolean isRoot) {
            int available = checkStorage ? initialStock(itemId) : 0;
            int shortfall = required;

            if (!isRoot && checkStorage) {
                int used = consumeStock(itemId, required);
                shortfall = required - used;
                if (shortfall == 0) {
                    rawTotals.merge(itemId, required, Integer::sum);
                    return new TreeNode(itemId, required, available, 0, null, null, null,
                            0, 0, 0, "in_storage", List.of(), List.of(), List.of());
                }
            } else if (isRoot && checkStorage) {
                shortfall = required;
            }

            if (visiting.contains(itemId)) {
                cycleDetected = true;
                rawTotals.merge(itemId, required, Integer::sum);
                return new TreeNode(itemId, required, checkStorage ? available : null,
                        checkStorage ? Math.max(0, required - available) : required,
                        null, null, null, 0, 0, 0, "cycle", List.of(), List.of(), List.of());
            }

            if (depth >= maxDepth) {
                rawTotals.merge(itemId, required, Integer::sum);
                return new TreeNode(itemId, required, checkStorage ? available : null,
                        checkStorage ? Math.max(0, required - available) : required,
                        null, null, null, 0, 0, 0, "max_depth", List.of(), List.of(), List.of());
            }

            List<RecipeIndex.RecipeEntry> candidates = index.recipesForOutput(itemId);
            if (candidates.isEmpty()) {
                rawTotals.merge(itemId, required, Integer::sum);
                return new TreeNode(itemId, required, checkStorage ? available : null,
                        checkStorage ? Math.max(0, required - available) : required,
                        null, null, null, 0, 0, 0, "base_item", List.of(), List.of(), List.of());
            }

            RecipeIndex.RecipeEntry chosen = pickBestRecipe(itemId, candidates, visiting);
            if (chosen == null) {
                cycleDetected = true;
                rawTotals.merge(itemId, required, Integer::sum);
                return new TreeNode(itemId, required, checkStorage ? available : null,
                        checkStorage ? Math.max(0, required - available) : required,
                        null, null, null, 0, 0, 0, "cycle", List.of(), List.of(), List.of());
            }

            int outputPerBatch = outputCountFor(chosen, itemId);
            int batches = (shortfall + outputPerBatch - 1) / outputPerBatch;
            int totalProduced = batches * outputPerBatch;
            int surplus = Math.max(0, totalProduced - shortfall);

            // Collapse identical ingredient slots (e.g. 3 planks + 2 sticks in a shaped recipe)
            Map<String, Integer> aggregatedInputs = new LinkedHashMap<>();
            Map<String, List<String>> tagsByItem = new LinkedHashMap<>();
            Map<String, List<String>> alternativesByItem = new LinkedHashMap<>();

            visiting.add(itemId);
            for (RecipeIndex.RecipeIngredient ing : chosen.ingredients()) {
                String pickedItem = pickBestIngredientItem(ing, visiting);
                if (pickedItem == null) {
                    continue;
                }
                int neededForIng = ing.count() * batches;
                aggregatedInputs.merge(pickedItem, neededForIng, Integer::sum);
                if (!ing.tags().isEmpty()) {
                    tagsByItem.putIfAbsent(pickedItem, ing.tags());
                }
                if (ing.items().size() > 1) {
                    List<String> alts = new ArrayList<>();
                    for (String alt : ing.items()) {
                        if (!alt.equals(pickedItem) && alts.size() < 8) {
                            alts.add(alt);
                        }
                    }
                    if (!alts.isEmpty()) {
                        alternativesByItem.putIfAbsent(pickedItem, List.copyOf(alts));
                    }
                }
            }

            List<TreeNode> children = new ArrayList<>(aggregatedInputs.size());
            for (Map.Entry<String, Integer> inputEntry : aggregatedInputs.entrySet()) {
                String ingId = inputEntry.getKey();
                int ingQty = inputEntry.getValue();
                TreeNode child = expand(ingId, ingQty, depth + 1, visiting, false);
                List<String> tags = tagsByItem.getOrDefault(ingId, List.of());
                List<String> alts = alternativesByItem.getOrDefault(ingId, List.of());
                if (!tags.isEmpty() || !alts.isEmpty()) {
                    child = new TreeNode(
                            child.itemId(), child.required(), child.available(), child.missing(),
                            child.recipeId(), child.recipeType(), child.source(),
                            child.craftBatches(), child.outputCount(), child.surplus(),
                            child.leafReason(), tags, alts, child.children()
                    );
                }
                children.add(child);
            }
            visiting.remove(itemId);

            // Bottom-up step ordering: append after children have been expanded
            steps.add(new CraftStep(
                    chosen.recipeId(),
                    chosen.type(),
                    itemId,
                    outputPerBatch,
                    batches,
                    totalProduced,
                    Collections.unmodifiableMap(new LinkedHashMap<>(aggregatedInputs))
            ));

            return new TreeNode(
                    itemId,
                    required,
                    checkStorage ? available : null,
                    checkStorage ? Math.max(0, required - available) : required,
                    chosen.recipeId(),
                    chosen.type(),
                    chosen.source(),
                    batches,
                    outputPerBatch,
                    surplus,
                    null,
                    List.of(),
                    List.of(),
                    List.copyOf(children)
            );
        }

        @Nullable
        private RecipeIndex.RecipeEntry pickBestRecipe(
                String targetItem,
                List<RecipeIndex.RecipeEntry> candidates,
                Set<String> visiting
        ) {
            List<RecipeIndex.RecipeEntry> nonCyclic = new ArrayList<>();
            for (RecipeIndex.RecipeEntry candidate : candidates) {
                if (!createsImmediateCycle(candidate, targetItem, visiting)) {
                    nonCyclic.add(candidate);
                }
            }
            List<RecipeIndex.RecipeEntry> pool = nonCyclic.isEmpty() ? List.of() : nonCyclic;
            if (pool.isEmpty()) {
                return null;
            }
            return pool.stream()
                    .max(Comparator
                            .comparingInt((RecipeIndex.RecipeEntry r) -> storageHitScore(r))
                            .thenComparingInt(r -> isReversibleUnpacking(r, targetItem) ? 0 : 1)
                            .thenComparingInt(r -> -typeRank(r.type()))
                            .thenComparing(RecipeIndex.RecipeEntry::recipeId, Comparator.reverseOrder()))
                    .orElse(null);
        }

        private boolean isReversibleUnpacking(RecipeIndex.RecipeEntry recipe, String targetItem) {
            if (recipe.ingredients().size() != 1 || outputCountFor(recipe, targetItem) < 4) {
                return false;
            }
            RecipeIndex.RecipeIngredient only = recipe.ingredients().get(0);
            if (only.count() != 1 || only.items().size() != 1) {
                return false;
            }
            String inputItem = only.items().get(0);
            for (RecipeIndex.RecipeEntry reverse : index.recipesForOutput(inputItem)) {
                for (RecipeIndex.RecipeIngredient revIng : reverse.ingredients()) {
                    if (revIng.items().contains(targetItem)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private int typeRank(String type) {
            String norm = type.toLowerCase(Locale.ROOT);
            int prefIdx = preferredTypes.indexOf(norm);
            if (prefIdx >= 0) {
                return prefIdx;
            }
            int defIdx = DEFAULT_TYPE_PRIORITY.indexOf(norm);
            if (defIdx >= 0) {
                return 100 + defIdx;
            }
            return 1000;
        }

        private int storageHitScore(RecipeIndex.RecipeEntry recipe) {
            if (!checkStorage) {
                return 0;
            }
            int hits = 0;
            for (RecipeIndex.RecipeIngredient ing : recipe.ingredients()) {
                for (String item : ing.items()) {
                    if (initialStock(item) > 0) {
                        hits++;
                        break;
                    }
                }
            }
            return hits;
        }

        private static boolean createsImmediateCycle(
                RecipeIndex.RecipeEntry recipe,
                String targetItem,
                Set<String> visiting
        ) {
            for (RecipeIndex.RecipeIngredient ing : recipe.ingredients()) {
                if (ing.items().isEmpty()) {
                    continue;
                }
                boolean hasSafeOption = false;
                for (String item : ing.items()) {
                    if (!item.equals(targetItem) && !visiting.contains(item)) {
                        hasSafeOption = true;
                        break;
                    }
                }
                if (!hasSafeOption) {
                    return true;
                }
            }
            return false;
        }

        @Nullable
        private String pickBestIngredientItem(RecipeIndex.RecipeIngredient ing, Set<String> visiting) {
            if (ing.items().isEmpty()) {
                return ing.tags().isEmpty() ? null : "#" + ing.tags().get(0);
            }
            String best = null;
            int bestStock = -1;
            boolean bestVanilla = false;
            for (String item : ing.items()) {
                if (visiting.contains(item)) {
                    continue;
                }
                int stock = checkStorage ? remainingStock.getOrDefault(item, initialStock(item)) : 0;
                boolean vanilla = item.startsWith("minecraft:");
                if (best == null
                        || stock > bestStock
                        || (stock == bestStock && vanilla && !bestVanilla)
                        || (stock == bestStock && vanilla == bestVanilla && item.compareTo(best) < 0)) {
                    best = item;
                    bestStock = stock;
                    bestVanilla = vanilla;
                }
            }
            if (best == null) {
                cycleDetected = true;
                return ing.items().get(0);
            }
            return best;
        }

        private static int outputCountFor(RecipeIndex.RecipeEntry recipe, String itemId) {
            for (RecipeIndex.RecipeOutput out : recipe.outputs()) {
                if (out.itemId().equals(itemId)) {
                    return Math.max(1, out.count());
                }
            }
            return 1;
        }
    }

    public record TreeRequest(
            String item,
            int count,
            int maxDepth,
            boolean includeStorage,
            List<String> preferredTypes
    ) {
    }

    public record TreeNode(
            String itemId,
            int required,
            @Nullable Integer available,
            int missing,
            @Nullable String recipeId,
            @Nullable String recipeType,
            @Nullable String source,
            int craftBatches,
            int outputCount,
            int surplus,
            @Nullable String leafReason,
            List<String> tags,
            List<String> alternatives,
            List<TreeNode> children
    ) {
    }

    public record CraftStep(
            String recipeId,
            String recipeType,
            String outputItem,
            int outputCount,
            int batches,
            int totalOutput,
            Map<String, Integer> inputs
    ) {
    }

    public record RawMaterial(
            String itemId,
            int required,
            @Nullable Integer available,
            int missing
    ) {
    }

    public record TreeResult(
            String item,
            int count,
            int maxDepth,
            boolean storageChecked,
            boolean cycleDetected,
            int rootMissing,
            @Nullable Integer rootAvailable,
            TreeNode root,
            List<Map<String, Object>> steps,
            List<RawMaterial> rawMaterials
    ) {
    }
}
