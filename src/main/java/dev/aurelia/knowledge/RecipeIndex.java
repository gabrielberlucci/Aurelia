package dev.aurelia.knowledge;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable indexed view of {@code RecipeManager} recipes (plus optional client JEI/EMI extras)
 * with inverted lookup maps for fast lock-free searches and crafting-tree resolution.
 * Pure Java with no Minecraft runtime dependencies.
 */
public final class RecipeIndex {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;
    public static final int MAX_ITEMS_PER_INGREDIENT = 64;

    public static final String SOURCE_RECIPE_MANAGER = "recipe_manager";
    public static final String SOURCE_JEI = "jei";
    public static final String SOURCE_EMI = "emi";

    private final List<RecipeEntry> entries;
    private final Map<String, RecipeEntry> byId;
    private final Map<String, List<RecipeEntry>> byOutput;
    private final Map<String, List<RecipeEntry>> byInputItem;
    private final Map<String, List<RecipeEntry>> byInputTag;
    private final Map<String, List<RecipeEntry>> byMod;
    private final Map<String, List<RecipeEntry>> byType;
    private final Map<String, List<Integer>> tokenIndex;

    public RecipeIndex(List<RecipeEntry> rawEntries) {
        List<RecipeEntry> deduped = new ArrayList<>();
        Map<String, RecipeEntry> idMap = new LinkedHashMap<>();
        if (rawEntries != null) {
            for (RecipeEntry entry : rawEntries) {
                if (entry == null || entry.recipeId() == null || entry.recipeId().isBlank()) {
                    continue;
                }
                String normId = normalizeId(entry.recipeId());
                if (idMap.containsKey(normId)) {
                    continue;
                }
                RecipeEntry normalized = entry.normalized();
                idMap.put(normId, normalized);
                deduped.add(normalized);
            }
        }
        deduped.sort(Comparator.comparing(RecipeEntry::recipeId));

        Map<String, List<RecipeEntry>> outMap = new HashMap<>();
        Map<String, List<RecipeEntry>> inItemMap = new HashMap<>();
        Map<String, List<RecipeEntry>> inTagMap = new HashMap<>();
        Map<String, List<RecipeEntry>> modMap = new HashMap<>();
        Map<String, List<RecipeEntry>> typeMap = new HashMap<>();
        Map<String, List<Integer>> tokMap = new HashMap<>();

        for (int i = 0; i < deduped.size(); i++) {
            RecipeEntry entry = deduped.get(i);
            for (RecipeOutput out : entry.outputs()) {
                outMap.computeIfAbsent(out.itemId(), k -> new ArrayList<>()).add(entry);
            }
            Set<String> seenItems = new HashSet<>();
            Set<String> seenTags = new HashSet<>();
            for (RecipeIngredient ing : entry.ingredients()) {
                for (String item : ing.items()) {
                    if (seenItems.add(item)) {
                        inItemMap.computeIfAbsent(item, k -> new ArrayList<>()).add(entry);
                    }
                }
                for (String tag : ing.tags()) {
                    if (seenTags.add(tag)) {
                        inTagMap.computeIfAbsent(tag, k -> new ArrayList<>()).add(entry);
                    }
                }
            }
            modMap.computeIfAbsent(entry.modId(), k -> new ArrayList<>()).add(entry);
            typeMap.computeIfAbsent(entry.type(), k -> new ArrayList<>()).add(entry);

            String blob = buildSearchBlob(entry);
            for (String token : tokenize(blob)) {
                tokMap.computeIfAbsent(token, k -> new ArrayList<>()).add(i);
            }
        }

        this.entries = List.copyOf(deduped);
        this.byId = Collections.unmodifiableMap(idMap);
        this.byOutput = freezeLists(outMap);
        this.byInputItem = freezeLists(inItemMap);
        this.byInputTag = freezeLists(inTagMap);
        this.byMod = freezeLists(modMap);
        this.byType = freezeLists(typeMap);
        this.tokenIndex = Collections.unmodifiableMap(tokMap);
    }

    public static RecipeIndex empty() {
        return new RecipeIndex(List.of());
    }

    public int size() {
        return entries.size();
    }

    public List<RecipeEntry> entries() {
        return entries;
    }

    @Nullable
    public RecipeEntry byId(String recipeId) {
        if (recipeId == null || recipeId.isBlank()) {
            return null;
        }
        return byId.get(normalizeId(recipeId));
    }

    public List<RecipeEntry> recipesForOutput(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return List.of();
        }
        return byOutput.getOrDefault(normalizeItemId(itemId), List.of());
    }

    /**
     * Returns a new immutable {@link RecipeIndex} containing all existing recipes plus any
     * non-duplicate client extras (e.g. from JEI or EMI).
     */
    public RecipeIndex mergeExtras(List<RecipeEntry> extras) {
        if (extras == null || extras.isEmpty()) {
            return this;
        }
        List<RecipeEntry> combined = new ArrayList<>(this.entries.size() + extras.size());
        combined.addAll(this.entries);
        int added = 0;
        for (RecipeEntry extra : extras) {
            if (extra == null || extra.recipeId() == null || extra.recipeId().isBlank()) {
                continue;
            }
            if (!byId.containsKey(normalizeId(extra.recipeId()))) {
                combined.add(extra);
                added++;
            }
        }
        return added == 0 ? this : new RecipeIndex(combined);
    }

    /**
     * Resolves recipes for an item-oriented lookup (used by {@code host.knowledge_recipe}):
     * first matches outputs (exact when namespaced, suffix/substring for bare item paths), then
     * falls back to free-text matching against recipe IDs and display names (for example
     * "Acceleration Card" resolving to {@code ae2:materials/cardspeed}) when no output matches.
     */
    public ItemLookupResult lookupItem(@Nullable String itemQuery, @Nullable String type, int limit) {
        String cleanItem = clean(itemQuery);
        SearchResult byOutput = search(new SearchQuery(null, cleanItem, null, type, null, limit));
        if (byOutput.totalMatches() > 0 || cleanItem.isEmpty()) {
            return new ItemLookupResult(byOutput, "output");
        }
        SearchResult byText = search(new SearchQuery(cleanItem, null, null, type, null, limit));
        if (byText.totalMatches() > 0) {
            return new ItemLookupResult(byText, "text");
        }
        return new ItemLookupResult(byOutput, "none");
    }

    /**
     * Searches indexed recipes using optional structured filters and free-text query tokens.
     */
    public SearchResult search(SearchQuery query) {
        int limit = Math.clamp(query.limit() > 0 ? query.limit() : DEFAULT_LIMIT, 1, MAX_LIMIT);
        String q = clean(query.q());
        String output = clean(query.output());
        String input = clean(query.input());
        String type = clean(query.type());
        String mod = clean(query.mod());

        List<String> queryTokens = q.isEmpty() ? List.of() : tokenize(q);

        // Start from the most selective inverted index when possible
        Collection<RecipeEntry> candidates = selectCandidates(output, input, type, mod, queryTokens);

        List<ScoredRecipe> scored = new ArrayList<>();
        for (RecipeEntry entry : candidates) {
            if (!mod.isEmpty() && !entry.modId().equals(mod)) {
                continue;
            }
            if (!type.isEmpty() && !matchesType(entry.type(), type)) {
                continue;
            }
            if (!output.isEmpty() && !matchesOutput(entry, output)) {
                continue;
            }
            if (!input.isEmpty() && !matchesInput(entry, input)) {
                continue;
            }

            int score = 1;
            if (!queryTokens.isEmpty()) {
                score = scoreFreeText(entry, q, queryTokens);
                if (score <= 0) {
                    continue;
                }
            }
            if (!output.isEmpty() && entry.outputs().stream().anyMatch(o -> o.itemId().equals(normalizeItemId(output)))) {
                score += 10;
            }
            scored.add(new ScoredRecipe(entry, score));
        }

        scored.sort(Comparator.comparingInt(ScoredRecipe::score).reversed()
                .thenComparing(sr -> sr.entry().recipeId()));

        int totalMatches = scored.size();
        boolean truncated = totalMatches > limit;
        List<RecipeEntry> results = new ArrayList<>(Math.min(limit, totalMatches));
        for (int i = 0; i < Math.min(limit, totalMatches); i++) {
            results.add(scored.get(i).entry());
        }
        return new SearchResult(totalMatches, truncated, List.copyOf(results));
    }

    private Collection<RecipeEntry> selectCandidates(
            String output,
            String input,
            String type,
            String mod,
            List<String> queryTokens
    ) {
        if (!output.isEmpty() && output.contains(":")) {
            return byOutput.getOrDefault(output, List.of());
        }
        if (!input.isEmpty()) {
            if (input.startsWith("#")) {
                String tag = stripHash(input);
                if (tag.contains(":")) {
                    return byInputTag.getOrDefault(tag, List.of());
                }
            } else if (input.contains(":")) {
                return byInputItem.getOrDefault(input, List.of());
            }
        }
        if (!mod.isEmpty()) {
            return byMod.getOrDefault(mod, List.of());
        }
        if (!type.isEmpty() && type.contains(":")) {
            return byType.getOrDefault(type, List.of());
        }
        if (!queryTokens.isEmpty()) {
            // Intersect only on exact inverted token hits if every token matches something;
            // fall back to full scan for substring matches (e.g. partial item paths).
            List<Integer> shortest = null;
            for (String tok : queryTokens) {
                List<Integer> list = tokenIndex.get(tok);
                if (list == null) {
                    return entries;
                }
                if (shortest == null || list.size() < shortest.size()) {
                    shortest = list;
                }
            }
            if (shortest != null) {
                List<RecipeEntry> narrowed = new ArrayList<>(shortest.size());
                for (int idx : shortest) {
                    narrowed.add(entries.get(idx));
                }
                return narrowed;
            }
        }
        return entries;
    }

    private static boolean matchesType(String entryType, String filter) {
        if (filter.contains(":")) {
            return entryType.equals(filter);
        }
        return entryType.equals("minecraft:" + filter) || entryType.endsWith(":" + filter) || entryType.contains(filter);
    }

    private static boolean matchesOutput(RecipeEntry entry, String filter) {
        boolean hasNs = filter.contains(":");
        for (RecipeOutput out : entry.outputs()) {
            if (hasNs) {
                if (out.itemId().equals(filter)) {
                    return true;
                }
            } else if (out.itemId().equals("minecraft:" + filter)
                    || out.itemId().endsWith(":" + filter)
                    || out.itemId().contains(filter)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesInput(RecipeEntry entry, String filter) {
        if (filter.startsWith("#")) {
            String wantedTag = stripHash(filter);
            boolean hasNs = wantedTag.contains(":");
            for (RecipeIngredient ing : entry.ingredients()) {
                for (String tag : ing.tags()) {
                    if (hasNs ? tag.equals(wantedTag) : (tag.equals("minecraft:" + wantedTag) || tag.endsWith(":" + wantedTag))) {
                        return true;
                    }
                }
            }
            return false;
        }
        boolean hasNs = filter.contains(":");
        for (RecipeIngredient ing : entry.ingredients()) {
            for (String item : ing.items()) {
                if (hasNs ? item.equals(filter) : (item.equals("minecraft:" + filter) || item.endsWith(":" + filter) || item.contains(filter))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int scoreFreeText(RecipeEntry entry, String rawQuery, List<String> queryTokens) {
        String idLower = entry.recipeId().toLowerCase(Locale.ROOT);
        String nameLower = entry.displayName() == null ? "" : entry.displayName().toLowerCase(Locale.ROOT);
        String blob = buildSearchBlob(entry);

        int score = 0;
        for (String tok : queryTokens) {
            boolean matched = false;
            if (nameLower.contains(tok)) {
                score += nameLower.equals(tok) ? 8 : 5;
                matched = true;
            }
            if (idLower.contains(tok)) {
                score += 4;
                matched = true;
            }
            for (RecipeOutput out : entry.outputs()) {
                if (out.itemId().contains(tok)) {
                    score += out.itemId().endsWith(":" + tok) ? 7 : 4;
                    matched = true;
                    break;
                }
            }
            if (!matched && blob.contains(tok)) {
                score += 2;
                matched = true;
            }
            if (!matched) {
                return 0;
            }
        }
        if (nameLower.contains(rawQuery)) {
            score += 6;
        }
        return score;
    }

    private static String buildSearchBlob(RecipeEntry entry) {
        StringBuilder sb = new StringBuilder(128);
        sb.append(entry.recipeId()).append(' ');
        sb.append(entry.type()).append(' ');
        sb.append(entry.modId()).append(' ');
        if (entry.displayName() != null && !entry.displayName().isBlank()) {
            sb.append(entry.displayName().toLowerCase(Locale.ROOT)).append(' ');
        }
        for (RecipeOutput out : entry.outputs()) {
            sb.append(out.itemId()).append(' ');
        }
        for (RecipeIngredient ing : entry.ingredients()) {
            for (String tag : ing.tags()) {
                sb.append('#').append(tag).append(' ');
            }
            for (int i = 0; i < Math.min(ing.items().size(), 16); i++) {
                sb.append(ing.items().get(i)).append(' ');
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> tokens = new LinkedHashSet<>();
        String lower = text.toLowerCase(Locale.ROOT);
        int start = -1;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean keep = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (keep) {
                if (start < 0) {
                    start = i;
                }
            } else if (start >= 0) {
                if (i - start >= 2) {
                    tokens.add(lower.substring(start, i));
                }
                start = -1;
            }
        }
        if (start >= 0 && lower.length() - start >= 2) {
            tokens.add(lower.substring(start));
        }
        return List.copyOf(tokens);
    }

    private static Map<String, List<RecipeEntry>> freezeLists(Map<String, List<RecipeEntry>> mutable) {
        Map<String, List<RecipeEntry>> out = new HashMap<>(mutable.size());
        for (Map.Entry<String, List<RecipeEntry>> e : mutable.entrySet()) {
            out.put(e.getKey(), List.copyOf(e.getValue()));
        }
        return Collections.unmodifiableMap(out);
    }

    static String normalizeId(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    static String normalizeItemId(String raw) {
        String norm = normalizeId(raw);
        if (norm.isEmpty()) {
            return "";
        }
        return norm.contains(":") ? norm : "minecraft:" + norm;
    }

    static String stripHash(String raw) {
        String norm = normalizeId(raw);
        return norm.startsWith("#") ? norm.substring(1).trim() : norm;
    }

    private static String clean(@Nullable String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    public static Map<String, Object> toEntryMap(RecipeEntry entry) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("recipe_id", entry.recipeId());
        map.put("type", entry.type());
        map.put("mod_id", entry.modId());
        map.put("source", entry.source());
        if (entry.displayName() != null && !entry.displayName().isBlank()) {
            map.put("display_name", entry.displayName());
        }
        List<Map<String, Object>> outputs = new ArrayList<>(entry.outputs().size());
        for (RecipeOutput o : entry.outputs()) {
            Map<String, Object> om = new LinkedHashMap<>();
            om.put("item_id", o.itemId());
            om.put("count", o.count());
            outputs.add(om);
        }
        map.put("outputs", outputs);

        List<Map<String, Object>> ingredients = new ArrayList<>(entry.ingredients().size());
        for (RecipeIngredient ing : entry.ingredients()) {
            Map<String, Object> im = new LinkedHashMap<>();
            im.put("items", ing.items());
            im.put("tags", ing.tags());
            im.put("count", ing.count());
            ingredients.add(im);
        }
        map.put("ingredients", ingredients);
        return map;
    }

    public record RecipeOutput(String itemId, int count) {
        public RecipeOutput normalized() {
            return new RecipeOutput(normalizeItemId(itemId), Math.max(1, count));
        }
    }

    public record RecipeIngredient(List<String> items, List<String> tags, int count) {
        public RecipeIngredient normalized() {
            LinkedHashSet<String> normItems = new LinkedHashSet<>();
            if (items != null) {
                for (String it : items) {
                    if (it != null && !it.isBlank()) {
                        normItems.add(normalizeItemId(it));
                        if (normItems.size() >= MAX_ITEMS_PER_INGREDIENT) {
                            break;
                        }
                    }
                }
            }
            LinkedHashSet<String> normTags = new LinkedHashSet<>();
            if (tags != null) {
                for (String tag : tags) {
                    if (tag != null && !tag.isBlank()) {
                        normTags.add(stripHash(tag));
                    }
                }
            }
            return new RecipeIngredient(List.copyOf(normItems), List.copyOf(normTags), Math.max(1, count));
        }
    }

    public record RecipeEntry(
            String recipeId,
            String type,
            String modId,
            List<RecipeOutput> outputs,
            List<RecipeIngredient> ingredients,
            String source,
            @Nullable String displayName
    ) {
        public RecipeEntry normalized() {
            String normId = normalizeId(recipeId);
            String normType = normalizeItemId(type);
            String normMod = modId == null || modId.isBlank()
                    ? (normId.contains(":") ? normId.substring(0, normId.indexOf(':')) : "minecraft")
                    : modId.trim().toLowerCase(Locale.ROOT);
            String normSource = source == null || source.isBlank() ? SOURCE_RECIPE_MANAGER : source.trim().toLowerCase(Locale.ROOT);
            List<RecipeOutput> normOut = new ArrayList<>();
            if (outputs != null) {
                for (RecipeOutput o : outputs) {
                    if (o != null && o.itemId() != null && !o.itemId().isBlank()) {
                        normOut.add(o.normalized());
                    }
                }
            }
            List<RecipeIngredient> normIn = new ArrayList<>();
            if (ingredients != null) {
                for (RecipeIngredient i : ingredients) {
                    if (i != null && ((i.items() != null && !i.items().isEmpty()) || (i.tags() != null && !i.tags().isEmpty()))) {
                        normIn.add(i.normalized());
                    }
                }
            }
            return new RecipeEntry(
                    normId,
                    normType,
                    normMod,
                    List.copyOf(normOut),
                    List.copyOf(normIn),
                    normSource,
                    displayName == null || displayName.isBlank() ? null : displayName.trim()
            );
        }
    }

    public record SearchQuery(
            @Nullable String q,
            @Nullable String output,
            @Nullable String input,
            @Nullable String type,
            @Nullable String mod,
            int limit
    ) {
    }

    public record SearchResult(int totalMatches, boolean truncated, List<RecipeEntry> recipes) {
    }

    public record ItemLookupResult(SearchResult result, String matchMode) {
    }

    private record ScoredRecipe(RecipeEntry entry, int score) {
    }
}
