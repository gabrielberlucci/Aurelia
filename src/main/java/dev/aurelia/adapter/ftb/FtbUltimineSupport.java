package dev.aurelia.adapter.ftb;

import dev.aurelia.safety.SafetyGuard;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Pure-Java support logic for {@code FtbUltimineAdapter}: shape resolution, native result code
 * mapping, durability/food/XP resource guards, and batch {@link SafetyGuard} selection checks.
 *
 * <p>Contains zero Minecraft or FTB imports so all rules run in offline JUnit tests.
 */
public final class FtbUltimineSupport {

    public static final String DEFAULT_SHAPE = "shapeless";
    public static final int DEFAULT_BASE_DROP_TICKS = 120;
    public static final int MAX_SCALED_DROP_TICKS = 240;

    public static final String CODE_NOT_LOADED = "ultimine_not_loaded";
    public static final String CODE_DISABLED = "ultimine_disabled";
    public static final String CODE_UNKNOWN_SHAPE = "ultimine_unknown_shape";
    public static final String CODE_ON_COOLDOWN = "ultimine_on_cooldown";
    public static final String CODE_INSUFFICIENT_FOOD = "ultimine_insufficient_food";
    public static final String CODE_INSUFFICIENT_XP = "ultimine_insufficient_xp";
    public static final String CODE_INVALID_TOOL = "ultimine_invalid_tool";
    public static final String CODE_BLOCKED_TOOL = "ultimine_blocked_tool";
    public static final String CODE_LOW_TOOL_DURABILITY = "ultimine_low_tool_durability";
    public static final String CODE_EMPTY_SELECTION = "ultimine_empty_selection";
    public static final String CODE_NO_PERMISSION = "ultimine_no_permission";
    public static final String CODE_RESTRICTED = "ultimine_restricted";
    public static final String CODE_RIGHT_CLICK_NO_EFFECT = "ultimine_right_click_no_effect";
    public static final String CODE_REQUIRES_BLOCK_TARGET = "ultimine_requires_block_target";

    private FtbUltimineSupport() {
    }

    /**
     * Normalized shape query string (defaults to {@value #DEFAULT_SHAPE} when null or blank).
     */
    public static String normalizeShapeQuery(String requested) {
        if (requested == null || requested.isBlank()) {
            return DEFAULT_SHAPE;
        }
        return requested.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Extracts the short path segment of a registry ID (e.g., {@code ftbultimine:small_tunnel} -> {@code small_tunnel}).
     */
    public static String extractShortName(String shapeId) {
        if (shapeId == null) {
            return "";
        }
        String lower = shapeId.trim().toLowerCase(Locale.ROOT);
        int colon = lower.indexOf(':');
        return colon >= 0 && colon + 1 < lower.length() ? lower.substring(colon + 1) : lower;
    }

    /**
     * Matches a requested shape name or full {@code ResourceLocation} string against the registered shapes.
     * When {@code requested} is null/blank, resolves {@value #DEFAULT_SHAPE}, then any shape marked
     * {@code isDefault}, then the first shape in the list.
     */
    public static Optional<ShapeInfo> resolveShape(String requested, List<ShapeInfo> shapes) {
        if (shapes == null || shapes.isEmpty()) {
            return Optional.empty();
        }
        boolean explicit = requested != null && !requested.isBlank();
        String query = normalizeShapeQuery(requested);
        String queryShort = extractShortName(query);

        for (ShapeInfo shape : shapes) {
            if (shape == null) {
                continue;
            }
            String id = shape.id() == null ? "" : shape.id().trim().toLowerCase(Locale.ROOT);
            String shortName = shape.shortName() == null || shape.shortName().isBlank()
                    ? extractShortName(id)
                    : shape.shortName().trim().toLowerCase(Locale.ROOT);
            if (id.equals(query) || shortName.equals(query) || shortName.equals(queryShort)) {
                return Optional.of(shape);
            }
        }

        if (explicit) {
            return Optional.empty();
        }

        for (ShapeInfo shape : shapes) {
            if (shape != null && shape.isDefault()) {
                return Optional.of(shape);
            }
        }
        return Optional.ofNullable(shapes.get(0));
    }

    /**
     * Maps FTB Ultimine {@code CanUltimineResult} enum names to Aurelia structured error codes.
     */
    public static String mapCanUltimineResult(String enumName) {
        if (enumName == null || enumName.isBlank()) {
            return CODE_RESTRICTED;
        }
        return switch (enumName.trim().toUpperCase(Locale.ROOT)) {
            case "NO_FOOD" -> CODE_INSUFFICIENT_FOOD;
            case "NO_TOOL" -> CODE_INVALID_TOOL;
            case "BLOCKED_TOOL" -> CODE_BLOCKED_TOOL;
            case "ON_COOLDOWN" -> CODE_ON_COOLDOWN;
            case "NO_PERMISSION" -> CODE_NO_PERMISSION;
            case "NO_BLOCK_TARGETED" -> CODE_EMPTY_SELECTION;
            case "OTHER_RESTRICTION" -> CODE_RESTRICTED;
            default -> CODE_RESTRICTED;
        };
    }

    /**
     * Evaluates lightweight pre-selection guards (config enable flag and hunger level) before computing shapes.
     */
    public static GuardResult evaluatePreCheck(
            boolean enabled,
            boolean isCreative,
            int foodLevel,
            int minFoodLevel
    ) {
        if (!enabled) {
            return GuardResult.deny(
                    CODE_DISABLED,
                    "FTB Ultimine integration is disabled by config (adapters.ultimineEnabled=false).",
                    Map.of("ultimine_enabled", false)
            );
        }
        int effectiveMinFood = Math.max(1, minFoodLevel);
        if (!isCreative && (foodLevel <= 0 || foodLevel < effectiveMinFood)) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("food_level", foodLevel);
            details.put("min_food_level", effectiveMinFood);
            return GuardResult.deny(
                    CODE_INSUFFICIENT_FOOD,
                    "Companion food level (" + foodLevel + ") is below minimum required for Ultimine (" + effectiveMinFood + ").",
                    details
            );
        }
        return GuardResult.allow();
    }

    /**
     * Evaluates full resource guards for an Ultimine burst: enable flag, empty selection, hunger,
     * XP cost, and tool durability reserve (never breaks a damageable tool in survival mode).
     */
    public static GuardResult evaluateResourceGuards(
            boolean enabled,
            boolean isCreative,
            int foodLevel,
            int minFoodLevel,
            int playerXp,
            int xpPerBlock,
            int candidateCount,
            boolean toolDamageable,
            int toolRemainingDurability,
            int minToolDurability,
            int nativePreventToolBreak
    ) {
        GuardResult preCheck = evaluatePreCheck(enabled, isCreative, foodLevel, minFoodLevel);
        if (!preCheck.allowed()) {
            return preCheck;
        }
        if (candidateCount <= 0) {
            return GuardResult.deny(
                    CODE_EMPTY_SELECTION,
                    "FTB Ultimine selection contains no eligible blocks.",
                    Map.of("candidate_count", 0)
            );
        }
        if (isCreative) {
            return GuardResult.allow();
        }
        if (xpPerBlock > 0) {
            long requiredXp = (long) xpPerBlock * candidateCount;
            if (playerXp < requiredXp) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("player_xp", playerXp);
                details.put("required_xp", requiredXp);
                details.put("xp_per_block", xpPerBlock);
                details.put("candidate_count", candidateCount);
                return GuardResult.deny(
                        CODE_INSUFFICIENT_XP,
                        "Insufficient XP for Ultimine burst: have " + playerXp + ", need " + requiredXp + ".",
                        details
                );
            }
        }
        if (toolDamageable) {
            int reserve = Math.max(Math.max(0, minToolDurability), Math.max(0, nativePreventToolBreak));
            int requiredDurability = candidateCount + reserve;
            if (toolRemainingDurability < requiredDurability) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("remaining_durability", toolRemainingDurability);
                details.put("required_durability", requiredDurability);
                details.put("candidate_count", candidateCount);
                details.put("reserved_durability", reserve);
                return GuardResult.deny(
                        CODE_LOW_TOOL_DURABILITY,
                        "Tool durability (" + toolRemainingDurability + ") is too low for "
                                + candidateCount + " blocks (reserve " + reserve + ", need " + requiredDurability + ").",
                        details
                );
            }
        }
        return GuardResult.allow();
    }

    /**
     * Validates every block in an Ultimine candidate selection against {@link SafetyGuard}.
     * Uses strict all-or-nothing semantics: the first denied block aborts the entire selection
     * with offending coordinates, block ID, {@code hard_denied}, {@code requires_confirmation}, and {@code scope}.
     */
    public static GuardResult evaluateSelectionSafety(
            SafetyGuard safetyGuard,
            String dimension,
            List<CandidateBlock> candidates,
            SelectionMode mode,
            String confirmationId
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return GuardResult.deny(
                    CODE_EMPTY_SELECTION,
                    "FTB Ultimine selection contains no eligible blocks.",
                    Map.of("candidate_count", 0)
            );
        }
        SelectionMode effectiveMode = mode == null ? SelectionMode.STRICT_MUTATION : mode;
        SafetyGuard.BlockOperation op = effectiveMode == SelectionMode.CROP_HARVEST
                ? SafetyGuard.BlockOperation.INTERACT
                : SafetyGuard.BlockOperation.BREAK;

        for (CandidateBlock candidate : candidates) {
            SafetyGuard.SafetyDecision decision = safetyGuard.evaluateBlock(
                    op,
                    dimension,
                    candidate.x(),
                    candidate.y(),
                    candidate.z(),
                    candidate.blockId(),
                    candidate.hasBlockEntity(),
                    confirmationId
            );
            if (!decision.allowed()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("x", candidate.x());
                details.put("y", candidate.y());
                details.put("z", candidate.z());
                details.put("block_id", candidate.blockId());
                details.put("hard_denied", decision.hardDenied());
                details.put("requires_confirmation", decision.requiresConfirmation());
                details.put("scope", SafetyGuard.blockScopeKey(dimension, candidate.x(), candidate.y(), candidate.z()));
                details.put("selection_size", candidates.size());
                details.put("selection_mode", effectiveMode.wireName());
                return GuardResult.deny(decision.code(), decision.reason(), details);
            }
        }
        return GuardResult.allow();
    }

    /**
     * Scales the total drop-collection tick cap modestly above {@value #DEFAULT_BASE_DROP_TICKS}
     * when collecting drops across more than 8 Ultimine anchors, capped at {@value #MAX_SCALED_DROP_TICKS}.
     */
    public static int scaledMaxTotalDropTicks(int anchorCount, int baseMaxTotalTicks) {
        if (anchorCount <= 8) {
            return baseMaxTotalTicks;
        }
        return Math.min(MAX_SCALED_DROP_TICKS, baseMaxTotalTicks + (anchorCount - 8) * 10);
    }

    public enum SelectionMode {
        STRICT_MUTATION("strict_mutation"),
        CROP_HARVEST("crop_harvest");

        private final String wireName;

        SelectionMode(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    public record ShapeInfo(
            int index,
            String id,
            String shortName,
            boolean isDefault,
            boolean isIndeterminate
    ) {
        public Map<String, Object> toResponseMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("index", index);
            map.put("id", id);
            map.put("short_name", shortName);
            map.put("is_default", isDefault);
            map.put("is_indeterminate", isIndeterminate);
            return map;
        }
    }

    public record CandidateBlock(
            int x,
            int y,
            int z,
            String blockId,
            boolean hasBlockEntity
    ) {
    }

    public record GuardResult(
            boolean allowed,
            String code,
            String message,
            Map<String, Object> details
    ) {
        public static GuardResult allow() {
            return new GuardResult(true, "ok", "OK", Map.of());
        }

        public static GuardResult deny(String code, String message, Map<String, Object> details) {
            return new GuardResult(
                    false,
                    code == null ? CODE_RESTRICTED : code,
                    message == null ? "Ultimine guard rejected request" : message,
                    details == null ? Map.of() : Map.copyOf(details)
            );
        }
    }
}
