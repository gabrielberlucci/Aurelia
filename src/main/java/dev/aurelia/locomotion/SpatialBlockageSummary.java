package dev.aurelia.locomotion;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact diagnostic summary attached ONLY to terminal navigation, container inspection, or
 * blueprint placement failures (never serialized into {@code /world/state}).
 */
public record SpatialBlockageSummary(
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ,
        int enclosedVolume,
        List<String> dominantBlocks,
        List<String> blockedDirections,
        boolean breakingRequiresConfirmation,
        String reason
) {
    public SpatialBlockageSummary {
        dominantBlocks = dominantBlocks != null ? List.copyOf(dominantBlocks) : List.of();
        blockedDirections = blockedDirections != null ? List.copyOf(blockedDirections) : List.of();
        reason = reason != null ? reason : "Blocked by surrounding geometry";
    }

    public Map<String, Object> toMap() {
        Map<String, Object> min = new LinkedHashMap<>();
        min.put("x", minX);
        min.put("y", minY);
        min.put("z", minZ);

        Map<String, Object> max = new LinkedHashMap<>();
        max.put("x", maxX);
        max.put("y", maxY);
        max.put("z", maxZ);

        Map<String, Object> bounds = new LinkedHashMap<>();
        bounds.put("min", min);
        bounds.put("max", max);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bounds", bounds);
        out.put("enclosed_volume", enclosedVolume);
        out.put("dominant_blocks", dominantBlocks);
        out.put("blocked_directions", blockedDirections);
        out.put("breaking_requires_confirmation", breakingRequiresConfirmation);
        out.put("reason", reason);
        return out;
    }
}
