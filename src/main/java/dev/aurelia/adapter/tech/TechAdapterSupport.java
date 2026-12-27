package dev.aurelia.adapter.tech;

import dev.aurelia.provider.SkillTreeProvider;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Pure-Java validators, normalizers, and ranking helpers shared by Wave 2 tech and endgame
 * adapters (Mekanism, Draconic Evolution, Relics). Zero Minecraft, NeoForge, or SLF4J imports.
 */
public final class TechAdapterSupport {

    public static final Set<String> MEKANISM_TRANSMISSIONS = Set.of(
            "item", "fluid", "chemical", "energy", "heat", "pigment", "slurry"
    );

    public static final Set<String> MEKANISM_RELATIVE_SIDES = Set.of(
            "front", "back", "left", "right", "top", "bottom"
    );

    public static final Set<String> MEKANISM_SIDE_MODES = Set.of(
            "none", "input", "output", "input_output", "input_1", "input_2", "extra", "energy"
    );

    public static final Set<String> MEKANISM_REDSTONE_MODES = Set.of(
            "disabled", "high", "low", "pulse"
    );

    private TechAdapterSupport() {
    }

    /**
     * Normalizes a Mekanism transmission type ({@code gas} aliases to {@code chemical}).
     */
    public static Optional<String> normalizeTransmission(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if ("gas".equals(norm)) {
            norm = "chemical";
        } else if ("items".equals(norm)) {
            norm = "item";
        } else if ("fluids".equals(norm)) {
            norm = "fluid";
        } else if ("power".equals(norm) || "fe".equals(norm)) {
            norm = "energy";
        }
        return MEKANISM_TRANSMISSIONS.contains(norm) ? Optional.of(norm) : Optional.empty();
    }

    /**
     * Normalizes a Mekanism relative machine side.
     */
    public static Optional<String> normalizeRelativeSide(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return MEKANISM_RELATIVE_SIDES.contains(norm) ? Optional.of(norm) : Optional.empty();
    }

    /**
     * Normalizes a Mekanism Side Config data mode.
     */
    public static Optional<String> normalizeSideMode(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if ("io".equals(norm) || "both".equals(norm) || "in_out".equals(norm)) {
            norm = "input_output";
        } else if ("off".equals(norm) || "disabled".equals(norm)) {
            norm = "none";
        }
        return MEKANISM_SIDE_MODES.contains(norm) ? Optional.of(norm) : Optional.empty();
    }

    /**
     * Normalizes a Mekanism machine redstone control mode.
     */
    public static Optional<String> normalizeRedstoneMode(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if ("ignored".equals(norm) || "ignore".equals(norm) || "off".equals(norm)) {
            norm = "disabled";
        }
        return MEKANISM_REDSTONE_MODES.contains(norm) ? Optional.of(norm) : Optional.empty();
    }

    /**
     * Validates placing a Draconic Evolution module rectangle inside a 2D modular grid.
     */
    public static GridValidationResult validateGridPlacement(
            int gridW,
            int gridH,
            int hostTier,
            @Nullable List<PlacedModule> existing,
            int x,
            int y,
            int modW,
            int modH,
            int modTier
    ) {
        if (gridW <= 0 || gridH <= 0) {
            return GridValidationResult.invalid("invalid_grid", "Grid dimensions must be positive.");
        }
        if (modW <= 0 || modH <= 0) {
            return GridValidationResult.invalid("invalid_module_size", "Module dimensions must be positive.");
        }
        if (x < 0 || y < 0) {
            return GridValidationResult.invalid("out_of_bounds", "Module coordinates must be non-negative.");
        }
        if (x + modW > gridW || y + modH > gridH) {
            return GridValidationResult.invalid(
                    "out_of_bounds",
                    "Module (" + modW + "x" + modH + ") at (" + x + "," + y + ") exceeds grid (" + gridW + "x" + gridH + ")."
            );
        }
        if (modTier > hostTier) {
            return GridValidationResult.invalid(
                    "tier_too_high",
                    "Module tier " + modTier + " exceeds host equipment tier " + hostTier + "."
            );
        }
        if (existing != null) {
            for (PlacedModule other : existing) {
                if (other == null) {
                    continue;
                }
                boolean overlapX = x < other.x() + other.width() && x + modW > other.x();
                boolean overlapY = y < other.y() + other.height() && y + modH > other.y();
                if (overlapX && overlapY) {
                    return GridValidationResult.invalid(
                            "module_overlap",
                            "Module at (" + x + "," + y + ") overlaps existing module '" + other.moduleId()
                                    + "' at (" + other.x() + "," + other.y() + ")."
                    );
                }
            }
        }
        return GridValidationResult.ok();
    }

    /**
     * Filters upgradeable Relic/skill nodes affordable with {@code availableXpPoints} and sorts
     * them deterministically by lowest current level, lowest upgrade cost, then node ID.
     */
    public static List<SkillTreeProvider.SkillNode> rankUpgradeableAbilities(
            @Nullable List<SkillTreeProvider.SkillNode> nodes,
            int availableXpPoints
    ) {
        if (nodes == null || nodes.isEmpty() || availableXpPoints < 0) {
            return List.of();
        }
        List<SkillTreeProvider.SkillNode> ranked = new ArrayList<>();
        for (SkillTreeProvider.SkillNode node : nodes) {
            if (node == null || !node.upgradeable()) {
                continue;
            }
            if (node.level() >= node.maxLevel() && node.maxLevel() > 0) {
                continue;
            }
            if (node.upgradeCost() > availableXpPoints) {
                continue;
            }
            ranked.add(node);
        }
        ranked.sort(Comparator.comparingInt(SkillTreeProvider.SkillNode::level)
                .thenComparingInt(SkillTreeProvider.SkillNode::upgradeCost)
                .thenComparing(SkillTreeProvider.SkillNode::nodeId));
        return List.copyOf(ranked);
    }

    @Nullable
    public static String stringParam(@Nullable Map<String, Object> params, String key) {
        if (params == null || key == null) {
            return null;
        }
        Object raw = params.get(key);
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }

    @Nullable
    public static Integer optionalIntParam(@Nullable Map<String, Object> params, String key) {
        if (params == null || key == null) {
            return null;
        }
        Object raw = params.get(key);
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public static int intParam(@Nullable Map<String, Object> params, String key, int defaultValue) {
        Integer value = optionalIntParam(params, key);
        return value != null ? value : defaultValue;
    }

    @Nullable
    public static Boolean optionalBooleanParam(@Nullable Map<String, Object> params, String key) {
        if (params == null || key == null) {
            return null;
        }
        Object raw = params.get(key);
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s && !s.isBlank()) {
            String lower = s.trim().toLowerCase(Locale.ROOT);
            if ("true".equals(lower) || "1".equals(lower) || "yes".equals(lower)) {
                return Boolean.TRUE;
            }
            if ("false".equals(lower) || "0".equals(lower) || "no".equals(lower)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    public static double doubleParam(@Nullable Map<String, Object> params, String key, double defaultValue) {
        if (params == null || key == null) {
            return defaultValue;
        }
        Object raw = params.get(key);
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    public record PlacedModule(
            String moduleId,
            int x,
            int y,
            int width,
            int height,
            int tier
    ) {
    }

    public record GridValidationResult(boolean valid, String code, String message) {
        public static GridValidationResult ok() {
            return new GridValidationResult(true, "ok", "Grid placement valid.");
        }

        public static GridValidationResult invalid(String code, String message) {
            return new GridValidationResult(false, code, message);
        }
    }
}
