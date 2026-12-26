package dev.aurelia.knowledge;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable catalog of blocks with {@code VoxelShape} classification, tags, default
 * {@code BlockState} properties, and dominant RGB/HSL colors for decorative palette queries.
 * Pure Java with no Minecraft runtime dependencies.
 */
public final class BlockPaletteIndex {

    public static final int DEFAULT_LIMIT = 25;
    public static final int MAX_LIMIT = 100;

    public static final String COLOR_SOURCE_TEXTURE = "texture";
    public static final String COLOR_SOURCE_MAP_COLOR = "map_color";
    public static final String COLOR_SOURCE_CLIENT_TEXTURE = "client_texture";

    public static final Set<String> VALID_SHAPES = Set.of(
            "full_cube", "slab", "stairs", "wall_or_fence", "pane_or_bars", "carpet_or_thin", "non_solid", "custom"
    );

    private final List<BlockEntry> entries;

    public BlockPaletteIndex(List<BlockEntry> rawEntries) {
        Map<String, BlockEntry> dedup = new LinkedHashMap<>();
        if (rawEntries != null) {
            for (BlockEntry e : rawEntries) {
                if (e == null || e.blockId() == null || e.blockId().isBlank()) {
                    continue;
                }
                dedup.put(RecipeIndex.normalizeItemId(e.blockId()), e.normalized());
            }
        }
        List<BlockEntry> sorted = new ArrayList<>(dedup.values());
        sorted.sort(Comparator.comparing(BlockEntry::blockId));
        this.entries = List.copyOf(sorted);
    }

    public static BlockPaletteIndex empty() {
        return new BlockPaletteIndex(List.of());
    }

    public int size() {
        return entries.size();
    }

    public List<BlockEntry> entries() {
        return entries;
    }

    /**
     * Returns a new immutable {@link BlockPaletteIndex} applying optional client-sampled RGB colors
     * (from resource packs and {@code BlockColors} tints).
     */
    public BlockPaletteIndex mergeClientColors(Map<String, int[]> clientColors) {
        if (clientColors == null || clientColors.isEmpty()) {
            return this;
        }
        List<BlockEntry> updated = new ArrayList<>(entries.size());
        int changed = 0;
        for (BlockEntry entry : entries) {
            int[] rgb = clientColors.get(entry.blockId());
            if (rgb != null && rgb.length == 3) {
                double[] hsl = TextureColorExtractor.rgbToHsl(rgb[0], rgb[1], rgb[2]);
                String hex = TextureColorExtractor.rgbToHex(rgb[0], rgb[1], rgb[2]);
                updated.add(new BlockEntry(
                        entry.blockId(),
                        entry.modId(),
                        entry.displayName(),
                        entry.shapeClass(),
                        entry.tags(),
                        entry.stateProperties(),
                        entry.luminance(),
                        entry.occludes(),
                        entry.solid(),
                        new int[]{rgb[0], rgb[1], rgb[2]},
                        hex,
                        hsl,
                        COLOR_SOURCE_CLIENT_TEXTURE
                ));
                changed++;
            } else {
                updated.add(entry);
            }
        }
        return changed == 0 ? this : new BlockPaletteIndex(updated);
    }

    /**
     * Classifies a block's {@code VoxelShape} from its local bounding boxes ({@code [minX, minY, minZ, maxX, maxY, maxZ]}).
     */
    public static String classifyShape(List<double[]> aabbs, boolean solid, boolean empty) {
        if (empty || aabbs == null || aabbs.isEmpty()) {
            return "non_solid";
        }
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (double[] box : aabbs) {
            if (box == null || box.length < 6) {
                continue;
            }
            minX = Math.min(minX, box[0]);
            minY = Math.min(minY, box[1]);
            minZ = Math.min(minZ, box[2]);
            maxX = Math.max(maxX, box[3]);
            maxY = Math.max(maxY, box[4]);
            maxZ = Math.max(maxZ, box[5]);
        }
        if (!Double.isFinite(minX)) {
            return "non_solid";
        }
        double dx = maxX - minX;
        double dy = maxY - minY;
        double dz = maxZ - minZ;

        if (aabbs.size() == 1 && dx >= 0.98 && dy >= 0.98 && dz >= 0.98) {
            return "full_cube";
        }
        if (dx >= 0.9 && dz >= 0.9 && dy <= 0.2) {
            return "carpet_or_thin";
        }
        if (dx >= 0.9 && dz >= 0.9 && dy >= 0.4 && dy <= 0.6) {
            return "slab";
        }
        if (aabbs.size() >= 2 && dx >= 0.9 && dz >= 0.9 && dy >= 0.9) {
            return "stairs";
        }
        if (Math.min(dx, dz) <= 0.25 && dy >= 0.8 && Math.max(dx, dz) >= 0.65) {
            return "pane_or_bars";
        }
        if (dx <= 0.78 && dz <= 0.78 && dy >= 0.8) {
            return "wall_or_fence";
        }
        if (!solid) {
            return "non_solid";
        }
        return "custom";
    }

    public PaletteResult query(PaletteQuery query) {
        int limit = Math.clamp(query.limit() > 0 ? query.limit() : DEFAULT_LIMIT, 1, MAX_LIMIT);
        int[] targetRgb = null;
        if (query.color() != null && !query.color().isBlank()) {
            targetRgb = TextureColorExtractor.parseHex(query.color());
        }
        String shapeFilter = clean(query.shape());
        String tagFilter = clean(query.tag());
        if (tagFilter.startsWith("#")) {
            tagFilter = tagFilter.substring(1).trim();
        }
        String modFilter = clean(query.mod());
        String textQuery = clean(query.q());

        List<ScoredBlock> matched = new ArrayList<>();
        for (BlockEntry entry : entries) {
            if (!modFilter.isEmpty() && !entry.modId().equals(modFilter)) {
                continue;
            }
            if (!shapeFilter.isEmpty() && !entry.shapeClass().equals(shapeFilter)) {
                continue;
            }
            if (query.solid() != null && entry.solid() != query.solid()) {
                continue;
            }
            if (!tagFilter.isEmpty() && !matchesTag(entry.tags(), tagFilter)) {
                continue;
            }
            if (!textQuery.isEmpty() && !matchesText(entry, textQuery)) {
                continue;
            }

            double h = entry.hsl()[0];
            double s = entry.hsl()[1];
            double l = entry.hsl()[2];
            if (!matchesHue(h, query.hueMin(), query.hueMax())) {
                continue;
            }
            if (query.satMin() != null && s < query.satMin()) {
                continue;
            }
            if (query.satMax() != null && s > query.satMax()) {
                continue;
            }
            if (query.lightMin() != null && l < query.lightMin()) {
                continue;
            }
            if (query.lightMax() != null && l > query.lightMax()) {
                continue;
            }

            Double dist = null;
            if (targetRgb != null) {
                dist = TextureColorExtractor.perceptualDistance(targetRgb, entry.rgb());
                if (query.maxDistance() != null && dist > query.maxDistance()) {
                    continue;
                }
            }
            matched.add(new ScoredBlock(entry, dist));
        }

        if (targetRgb != null) {
            matched.sort(Comparator
                    .comparingDouble((ScoredBlock sb) -> sb.distance() != null ? sb.distance() : Double.MAX_VALUE)
                    .thenComparing(sb -> sb.entry().blockId()));
        } else {
            matched.sort(Comparator.comparing(sb -> sb.entry().blockId()));
        }

        int totalMatches = matched.size();
        boolean truncated = totalMatches > limit;
        List<ScoredBlock> limited = truncated ? List.copyOf(matched.subList(0, limit)) : List.copyOf(matched);
        return new PaletteResult(totalMatches, truncated, limited);
    }

    public static Map<String, Object> toBlockMap(BlockEntry entry, @Nullable Double distance) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("block_id", entry.blockId());
        map.put("mod_id", entry.modId());
        map.put("display_name", entry.displayName());
        map.put("shape_class", entry.shapeClass());
        map.put("tags", entry.tags());
        map.put("state_properties", entry.stateProperties());
        map.put("luminance", entry.luminance());
        map.put("occludes", entry.occludes());
        map.put("solid", entry.solid());
        map.put("rgb", List.of(entry.rgb()[0], entry.rgb()[1], entry.rgb()[2]));
        map.put("hex", entry.hex());
        map.put("hsl", List.of(entry.hsl()[0], entry.hsl()[1], entry.hsl()[2]));
        map.put("color_source", entry.colorSource());
        if (distance != null) {
            map.put("distance", distance);
        }
        return map;
    }

    private static boolean matchesTag(List<String> tags, String wanted) {
        boolean hasNs = wanted.contains(":");
        for (String t : tags) {
            if (hasNs ? t.equals(wanted) : (t.equals("minecraft:" + wanted) || t.endsWith(":" + wanted))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesText(BlockEntry entry, String q) {
        if (entry.blockId().contains(q)) {
            return true;
        }
        if (entry.displayName() != null && entry.displayName().toLowerCase(Locale.ROOT).contains(q)) {
            return true;
        }
        for (String tag : entry.tags()) {
            if (tag.contains(q)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesHue(double h, @Nullable Double min, @Nullable Double max) {
        if (min == null && max == null) {
            return true;
        }
        if (min != null && max != null) {
            if (min <= max) {
                return h >= min && h <= max;
            }
            // Wrap-around range across 360/0 degrees (e.g. reds: 340..20)
            return h >= min || h <= max;
        }
        if (min != null) {
            return h >= min;
        }
        return h <= max;
    }

    private static String clean(@Nullable String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    public record BlockEntry(
            String blockId,
            String modId,
            String displayName,
            String shapeClass,
            List<String> tags,
            Map<String, String> stateProperties,
            int luminance,
            boolean occludes,
            boolean solid,
            int[] rgb,
            String hex,
            double[] hsl,
            String colorSource
    ) {
        public BlockEntry normalized() {
            String id = RecipeIndex.normalizeItemId(blockId);
            String mod = modId == null || modId.isBlank()
                    ? (id.contains(":") ? id.substring(0, id.indexOf(':')) : "minecraft")
                    : modId.trim().toLowerCase(Locale.ROOT);
            int[] safeRgb = (rgb != null && rgb.length == 3)
                    ? new int[]{Math.clamp(rgb[0], 0, 255), Math.clamp(rgb[1], 0, 255), Math.clamp(rgb[2], 0, 255)}
                    : new int[]{128, 128, 128};
            double[] safeHsl = (hsl != null && hsl.length == 3)
                    ? new double[]{hsl[0], hsl[1], hsl[2]}
                    : TextureColorExtractor.rgbToHsl(safeRgb[0], safeRgb[1], safeRgb[2]);
            String safeHex = (hex != null && !hex.isBlank())
                    ? hex.trim().toLowerCase(Locale.ROOT)
                    : TextureColorExtractor.rgbToHex(safeRgb[0], safeRgb[1], safeRgb[2]);
            String safeShape = (shapeClass != null && VALID_SHAPES.contains(shapeClass.toLowerCase(Locale.ROOT)))
                    ? shapeClass.toLowerCase(Locale.ROOT)
                    : "custom";
            String safeColorSource = (colorSource != null && !colorSource.isBlank())
                    ? colorSource.toLowerCase(Locale.ROOT)
                    : COLOR_SOURCE_MAP_COLOR;
            return new BlockEntry(
                    id,
                    mod,
                    displayName == null || displayName.isBlank() ? id : displayName.trim(),
                    safeShape,
                    tags == null ? List.of() : List.copyOf(tags),
                    stateProperties == null ? Map.of() : Map.copyOf(stateProperties),
                    Math.max(0, luminance),
                    occludes,
                    solid,
                    safeRgb,
                    safeHex,
                    safeHsl,
                    safeColorSource
            );
        }
    }

    public record PaletteQuery(
            @Nullable String color,
            @Nullable Double maxDistance,
            @Nullable Double hueMin,
            @Nullable Double hueMax,
            @Nullable Double satMin,
            @Nullable Double satMax,
            @Nullable Double lightMin,
            @Nullable Double lightMax,
            @Nullable String shape,
            @Nullable String tag,
            @Nullable String mod,
            @Nullable Boolean solid,
            @Nullable String q,
            int limit
    ) {
    }

    public record ScoredBlock(BlockEntry entry, @Nullable Double distance) {
    }

    public record PaletteResult(int totalMatches, boolean truncated, List<ScoredBlock> blocks) {
    }
}
