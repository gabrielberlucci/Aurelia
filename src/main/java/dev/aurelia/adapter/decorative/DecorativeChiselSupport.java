package dev.aurelia.adapter.decorative;

import dev.aurelia.adapter.AdapterRegistry;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java shared helpers for decorative chiseling adapters ({@code chipped}, {@code rechiseled},
 * and {@code chisel}): Chipped workbench normalization, variant filtering/pagination, worth-ratio
 * conversion, lossless stack splitting, durability budgeting, and consistent RPC response builders.
 *
 * <p>Intentionally free of Minecraft imports so all unit tests run offline under JUnit 5.
 */
public final class DecorativeChiselSupport {

    public static final double SURVIVAL_REACH_BLOCKS = 4.5d;
    public static final int DEFAULT_VARIANT_LIMIT = 50;
    public static final int MAX_VARIANT_LIMIT = 200;
    public static final int MAX_CONVERT_COUNT = 2304;
    public static final int DEFAULT_BENCH_SCAN_RADIUS = 16;
    public static final int MAX_BENCH_SCAN_RADIUS = 32;

    private static final List<BenchDefinition> CHIPPED_BENCHES = List.of(
            new BenchDefinition("mason_table", "chipped:mason_table", "chipped:mason_table", "Mason Table"),
            new BenchDefinition("botanist_workbench", "chipped:botanist_workbench", "chipped:botanist_workbench", "Botanist Workbench"),
            new BenchDefinition("carpenters_table", "chipped:carpenters_table", "chipped:carpenters_table", "Carpenters Table"),
            new BenchDefinition("loom_table", "chipped:loom_table", "chipped:loom_table", "Loom Table"),
            new BenchDefinition("glassblower", "chipped:glassblower", "chipped:glassblower", "Glassblower"),
            new BenchDefinition("alchemy_bench", "chipped:alchemy_bench", "chipped:alchemy_bench", "Alchemy Bench"),
            new BenchDefinition("tinkering_table", "chipped:tinkering_table", "chipped:tinkering_table", "Tinkering Table")
    );

    private static final Map<String, BenchDefinition> BENCH_BY_ID;
    private static final Map<String, String> BENCH_ALIASES;

    static {
        Map<String, BenchDefinition> byId = new LinkedHashMap<>();
        for (BenchDefinition def : CHIPPED_BENCHES) {
            byId.put(def.id(), def);
        }
        BENCH_BY_ID = Map.copyOf(byId);

        Map<String, String> aliases = new LinkedHashMap<>();
        aliases.put("mason", "mason_table");
        aliases.put("mason_table", "mason_table");
        aliases.put("botanist", "botanist_workbench");
        aliases.put("botanist_table", "botanist_workbench");
        aliases.put("botanist_workbench", "botanist_workbench");
        aliases.put("carpenter", "carpenters_table");
        aliases.put("carpenters", "carpenters_table");
        aliases.put("carpenter_table", "carpenters_table");
        aliases.put("carpenters_table", "carpenters_table");
        aliases.put("loom", "loom_table");
        aliases.put("loom_table", "loom_table");
        aliases.put("glass", "glassblower");
        aliases.put("glassblower", "glassblower");
        aliases.put("glassblower_table", "glassblower");
        aliases.put("alchemy", "alchemy_bench");
        aliases.put("alchemy_table", "alchemy_bench");
        aliases.put("alchemy_bench", "alchemy_bench");
        aliases.put("tinker", "tinkering_table");
        aliases.put("tinkering", "tinkering_table");
        aliases.put("tinker_table", "tinkering_table");
        aliases.put("tinkering_table", "tinkering_table");
        BENCH_ALIASES = Map.copyOf(aliases);
    }

    private DecorativeChiselSupport() {
    }

    public record BenchDefinition(
            String id,
            String blockId,
            String recipeTypeId,
            String displayName
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("bench", id);
            map.put("block_id", blockId);
            map.put("recipe_type", recipeTypeId);
            map.put("display_name", displayName);
            return map;
        }
    }

    public record VariantEntry(
            String itemId,
            String displayName,
            @Nullable Boolean connecting,
            @Nullable String shape,
            @Nullable String groupId,
            @Nullable String benchId,
            @Nullable Float worth
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("item_id", itemId);
            map.put("display_name", displayName);
            if (connecting != null) {
                map.put("connecting", connecting);
            }
            if (shape != null && !shape.isBlank()) {
                map.put("shape", shape);
            }
            if (groupId != null && !groupId.isBlank()) {
                map.put("group_id", groupId);
            }
            if (benchId != null && !benchId.isBlank()) {
                map.put("bench", benchId);
            }
            if (worth != null) {
                map.put("worth", worth);
            }
            return map;
        }
    }

    public record VariantPage(
            int totalUnfiltered,
            int totalMatches,
            boolean truncated,
            List<VariantEntry> variants
    ) {
    }

    public record DurabilityPlan(
            boolean ok,
            boolean unbreakable,
            int remainingDurability,
            int maxConvertible,
            int durabilityToConsume,
            String reason
    ) {
    }

    public record WorthConversion(
            boolean ok,
            int consumedSource,
            int outputCount,
            String reason
    ) {
    }

    public static List<BenchDefinition> allChippedBenches() {
        return CHIPPED_BENCHES;
    }

    @Nullable
    public static String normalizeBenchId(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("chipped:")) {
            normalized = normalized.substring("chipped:".length());
        }
        normalized = normalized.replace('-', '_').replace(' ', '_');
        return BENCH_ALIASES.get(normalized);
    }

    @Nullable
    public static BenchDefinition benchById(@Nullable String raw) {
        String id = normalizeBenchId(raw);
        return id == null ? null : BENCH_BY_ID.get(id);
    }

    @Nullable
    public static BenchDefinition benchByBlockId(@Nullable String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return null;
        }
        String normalized = blockId.trim().toLowerCase(Locale.ROOT);
        if (!normalized.startsWith("chipped:")) {
            return null;
        }
        return benchById(normalized);
    }

    @Nullable
    public static BenchDefinition benchByRecipeTypeId(@Nullable String recipeTypeId) {
        return benchByBlockId(recipeTypeId);
    }

    public static String normalizeConnectingMode(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "any";
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "true", "yes", "1", "connecting", "connected", "ctm" -> "true";
            case "false", "no", "0", "regular", "normal", "unconnected" -> "false";
            default -> "any";
        };
    }

    public static int clampLimit(int raw) {
        if (raw <= 0) {
            return DEFAULT_VARIANT_LIMIT;
        }
        return Math.min(raw, MAX_VARIANT_LIMIT);
    }

    public static int clampRadius(int raw, int defaultRadius, int min, int max) {
        if (raw <= 0) {
            return defaultRadius;
        }
        return Math.max(min, Math.min(max, raw));
    }

    public static int clampConvertCount(@Nullable Integer requested, int available) {
        if (available <= 0) {
            return 0;
        }
        if (requested == null) {
            return Math.min(available, 64);
        }
        if (requested <= 0) {
            return 0;
        }
        return Math.min(Math.min(requested, MAX_CONVERT_COUNT), available);
    }

    public static VariantPage filterAndPaginate(
            List<VariantEntry> allVariants,
            @Nullable String query,
            @Nullable String connectingMode,
            int limit
    ) {
        if (allVariants == null || allVariants.isEmpty()) {
            return new VariantPage(0, 0, false, List.of());
        }
        String normalizedMode = normalizeConnectingMode(connectingMode);
        String[] tokens = tokenizeQuery(query);
        int effectiveLimit = clampLimit(limit);

        List<VariantEntry> matched = new ArrayList<>();
        for (VariantEntry entry : allVariants) {
            if (entry == null || entry.itemId() == null) {
                continue;
            }
            if ("true".equals(normalizedMode) && !Boolean.TRUE.equals(entry.connecting())) {
                continue;
            }
            if ("false".equals(normalizedMode) && Boolean.TRUE.equals(entry.connecting())) {
                continue;
            }
            if (!matchesTokens(entry, tokens)) {
                continue;
            }
            matched.add(entry);
        }

        matched.sort(Comparator.comparing(VariantEntry::itemId, String.CASE_INSENSITIVE_ORDER));
        int totalMatches = matched.size();
        boolean truncated = totalMatches > effectiveLimit;
        List<VariantEntry> page = truncated ? List.copyOf(matched.subList(0, effectiveLimit)) : List.copyOf(matched);
        return new VariantPage(allVariants.size(), totalMatches, truncated, page);
    }

    public static List<Integer> splitIntoStacks(int totalCount, int maxStackSize) {
        if (totalCount <= 0) {
            return List.of();
        }
        int stackCap = Math.max(1, maxStackSize);
        List<Integer> stacks = new ArrayList<>((totalCount + stackCap - 1) / stackCap);
        int remaining = totalCount;
        while (remaining > 0) {
            int chunk = Math.min(remaining, stackCap);
            stacks.add(chunk);
            remaining -= chunk;
        }
        return List.copyOf(stacks);
    }

    public static DurabilityPlan planDurability(
            int damage,
            int maxDamage,
            boolean damageable,
            int requestedOps,
            boolean allowBreak
    ) {
        if (requestedOps <= 0) {
            return new DurabilityPlan(false, !damageable || maxDamage <= 0, 0, 0, 0, "invalid_count");
        }
        if (!damageable || maxDamage <= 0) {
            return new DurabilityPlan(true, true, Integer.MAX_VALUE, requestedOps, 0, "unbreakable");
        }
        int remaining = Math.max(0, maxDamage - Math.max(0, damage));
        int safeBudget = allowBreak ? remaining : Math.max(0, remaining - 1);
        if (safeBudget < requestedOps) {
            return new DurabilityPlan(false, false, remaining, safeBudget, 0, "chisel_durability_low");
        }
        return new DurabilityPlan(true, false, remaining, safeBudget, requestedOps, "ok");
    }

    public static WorthConversion computeWorthConversion(
            int requestedSourceCount,
            float sourceWorth,
            float targetWorth
    ) {
        if (requestedSourceCount <= 0) {
            return new WorthConversion(false, 0, 0, "invalid_count");
        }
        if (sourceWorth <= 0f || targetWorth <= 0f) {
            return new WorthConversion(false, 0, 0, "invalid_worth");
        }
        if (Math.abs(sourceWorth - targetWorth) <= 1e-4f) {
            return new WorthConversion(true, requestedSourceCount, requestedSourceCount, "ok");
        }
        // Choose the largest source count <= requestedSourceCount that converts cleanly without losing worth.
        for (int consume = requestedSourceCount; consume >= 1; consume--) {
            double rawOutput = (consume * (double) sourceWorth) / (double) targetWorth;
            long rounded = Math.round(rawOutput);
            if (rounded >= 1 && Math.abs(rawOutput - rounded) <= 1e-3d && rounded <= MAX_CONVERT_COUNT * 4L) {
                return new WorthConversion(true, consume, (int) rounded, "ok");
            }
        }
        return new WorthConversion(false, 0, 0, "insufficient_worth");
    }

    public static AdapterRegistry.CallResult failureWithData(
            String code,
            String message,
            String adapterId,
            String action,
            Map<String, Object> data
    ) {
        return new AdapterRegistry.CallResult(
                false,
                code == null ? "adapter_error" : code,
                adapterId,
                action,
                message == null ? "Adapter call failed" : message,
                data == null ? Map.of() : data
        );
    }

    @Nullable
    public static String asString(@Nullable Map<String, Object> params, String... keys) {
        if (params == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            Object val = params.get(key);
            if (val != null) {
                String text = val.toString().trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return null;
    }

    @Nullable
    public static Integer asNullableInt(@Nullable Map<String, Object> params, String... keys) {
        if (params == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            Object val = params.get(key);
            if (val instanceof Number number) {
                return number.intValue();
            }
            if (val instanceof String text && !text.isBlank()) {
                try {
                    return Integer.parseInt(text.trim());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return null;
    }

    public static int asInt(@Nullable Map<String, Object> params, int defaultValue, String... keys) {
        Integer parsed = asNullableInt(params, keys);
        return parsed == null ? defaultValue : parsed;
    }

    public static boolean asBoolean(@Nullable Map<String, Object> params, boolean defaultValue, String... keys) {
        if (params == null || keys == null) {
            return defaultValue;
        }
        for (String key : keys) {
            Object val = params.get(key);
            if (val instanceof Boolean bool) {
                return bool;
            }
            if (val instanceof String text && !text.isBlank()) {
                String lower = text.trim().toLowerCase(Locale.ROOT);
                if ("true".equals(lower) || "1".equals(lower) || "yes".equals(lower)) {
                    return true;
                }
                if ("false".equals(lower) || "0".equals(lower) || "no".equals(lower)) {
                    return false;
                }
            }
        }
        return defaultValue;
    }

    public static String normalizeItemId(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    private static String[] tokenizeQuery(@Nullable String query) {
        if (query == null || query.isBlank()) {
            return new String[0];
        }
        String[] rawTokens = query.trim().toLowerCase(Locale.ROOT).split("\\s+");
        List<String> nonBlank = new ArrayList<>(rawTokens.length);
        for (String token : rawTokens) {
            if (!token.isBlank()) {
                nonBlank.add(token);
            }
        }
        return nonBlank.toArray(new String[0]);
    }

    private static boolean matchesTokens(VariantEntry entry, String[] tokens) {
        if (tokens.length == 0) {
            return true;
        }
        String haystack = (entry.itemId() + " "
                + (entry.displayName() == null ? "" : entry.displayName()) + " "
                + (entry.groupId() == null ? "" : entry.groupId()) + " "
                + (entry.benchId() == null ? "" : entry.benchId()) + " "
                + (entry.shape() == null ? "" : entry.shape())).toLowerCase(Locale.ROOT);
        for (String token : tokens) {
            if (!haystack.contains(token)) {
                return false;
            }
        }
        return true;
    }
}
