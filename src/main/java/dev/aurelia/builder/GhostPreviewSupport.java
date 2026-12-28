package dev.aurelia.builder;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java support utilities for Aurelia's 3D Ghost Preview:
 * render/layer modes, Y-layer slicing, chunk-local palette JSON encoding/decoding,
 * view-options payload JSON, 3D voxel DDA raycasting, and inspector formatting.
 *
 * <p>Strictly zero {@code net.minecraft.*}, {@code net.neoforged.*}, or {@code org.slf4j.*} imports.
 */
public final class GhostPreviewSupport {

    private static final double EPS = 1e-6;
    private static final double DIR_EPS = 1e-12;

    private GhostPreviewSupport() {
    }

    public enum RenderMode {
        MODELS("models"),
        BOXES("boxes");

        private final String wireName;

        RenderMode(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public RenderMode toggle() {
            return this == MODELS ? BOXES : MODELS;
        }

        public static RenderMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return MODELS;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "boxes", "box", "legacy" -> BOXES;
                default -> MODELS;
            };
        }
    }

    public enum InspectorMode {
        AUTO("auto"),
        ALWAYS("always"),
        NEVER("never");

        private final String wireName;

        InspectorMode(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public static InspectorMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return AUTO;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "always" -> ALWAYS;
                case "never", "off", "none" -> NEVER;
                default -> AUTO;
            };
        }
    }

    public static boolean shouldRenderBuiltInInspector(
            boolean inspectorEnabled,
            InspectorMode mode,
            boolean jadeLoaded,
            boolean wthitLoaded,
            boolean topLoaded
    ) {
        if (!inspectorEnabled) {
            return false;
        }
        InspectorMode effective = mode == null ? InspectorMode.AUTO : mode;
        return switch (effective) {
            case ALWAYS -> true;
            case NEVER -> false;
            case AUTO -> !jadeLoaded && !wthitLoaded && !topLoaded;
        };
    }

    public static boolean shouldInjectJadeTooltip(
            boolean inspectorEnabled,
            InspectorMode mode,
            boolean jadeLoaded
    ) {
        if (!inspectorEnabled || !jadeLoaded) {
            return false;
        }
        InspectorMode effective = mode == null ? InspectorMode.AUTO : mode;
        return effective == InspectorMode.AUTO;
    }

    public enum LayerMode {
        ALL("all"),
        SINGLE("single"),
        UPTO("upto");

        private final String wireName;

        LayerMode(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public LayerMode next() {
            return switch (this) {
                case ALL -> SINGLE;
                case SINGLE -> UPTO;
                case UPTO -> ALL;
            };
        }

        public static LayerMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return ALL;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "single", "slice", "layer" -> SINGLE;
                case "upto", "up_to", "below", "lte" -> UPTO;
                default -> ALL;
            };
        }
    }

    public record LayerFilter(LayerMode mode, int layerY) {

        public static final LayerFilter ALL = new LayerFilter(LayerMode.ALL, 0);

        public LayerFilter {
            mode = mode == null ? LayerMode.ALL : mode;
        }

        public boolean matches(int relY) {
            return switch (mode) {
                case ALL -> true;
                case SINGLE -> relY == layerY;
                case UPTO -> relY <= layerY;
            };
        }

        public LayerFilter clamped(int sizeY) {
            if (sizeY <= 0) {
                return new LayerFilter(mode, 0);
            }
            int maxY = sizeY - 1;
            int clampedY = Math.max(0, Math.min(maxY, layerY));
            return clampedY == layerY ? this : new LayerFilter(mode, clampedY);
        }

        public LayerFilter stepUp(int sizeY) {
            if (mode == LayerMode.ALL) {
                return new LayerFilter(LayerMode.SINGLE, 0).clamped(sizeY);
            }
            int maxY = Math.max(0, sizeY - 1);
            int nextY = Math.max(0, Math.min(maxY, layerY + 1));
            return new LayerFilter(mode, nextY);
        }

        public LayerFilter stepDown(int sizeY) {
            if (mode == LayerMode.ALL) {
                return new LayerFilter(LayerMode.SINGLE, Math.max(0, sizeY - 1));
            }
            int maxY = Math.max(0, sizeY - 1);
            int nextY = Math.max(0, Math.min(maxY, layerY - 1));
            return new LayerFilter(mode, nextY);
        }

        public LayerFilter withMode(LayerMode newMode, Integer explicitY, int sizeY) {
            LayerMode target = newMode == null ? LayerMode.ALL : newMode;
            if (target == LayerMode.ALL) {
                return ALL;
            }
            int y = explicitY != null ? explicitY : (mode == LayerMode.ALL ? 0 : layerY);
            return new LayerFilter(target, y).clamped(sizeY);
        }

        public String formatLabel(int sizeY) {
            return switch (mode) {
                case ALL -> "All";
                case SINGLE -> sizeY > 0
                        ? "Y=" + layerY + "/" + (sizeY - 1) + " (Single)"
                        : "Y=" + layerY + " (Single)";
                case UPTO -> sizeY > 0
                        ? "<= Y=" + layerY + "/" + (sizeY - 1)
                        : "<= Y=" + layerY;
            };
        }
    }

    public record RawBlockEntry(int relX, int relY, int relZ, int stateFlags, String canonicalState) {
    }

    public record ViewOptions(String layerMode, Integer layerY, Integer layerDelta, String renderMode) {
    }

    @FunctionalInterface
    public interface VoxelPredicate {
        boolean test(int relX, int relY, int relZ);
    }

    public record RaycastHit(int relX, int relY, int relZ, double distance) {
    }

    public record FormattedBlockInfo(String blockId, String propertiesSummary) {
    }

    public static String encodeBlocksJson(List<RawBlockEntry> entries) {
        JsonObject root = new JsonObject();
        List<RawBlockEntry> safe = entries == null ? List.of() : entries;

        List<String> palette = new ArrayList<>();
        Map<String, Integer> paletteIndex = new LinkedHashMap<>();
        for (RawBlockEntry e : safe) {
            if (e != null && e.canonicalState() != null && !e.canonicalState().isBlank()) {
                String state = e.canonicalState();
                if (!paletteIndex.containsKey(state)) {
                    paletteIndex.put(state, palette.size());
                    palette.add(state);
                }
            }
        }

        boolean hasPalette = !palette.isEmpty();
        if (hasPalette) {
            JsonArray paletteArr = new JsonArray();
            for (String state : palette) {
                paletteArr.add(state);
            }
            root.add("palette", paletteArr);
        }

        JsonArray blocksArr = new JsonArray();
        for (RawBlockEntry e : safe) {
            if (e == null) {
                continue;
            }
            JsonArray row = new JsonArray();
            row.add(e.relX());
            row.add(e.relY());
            row.add(e.relZ());
            row.add(e.stateFlags());
            if (hasPalette) {
                String state = e.canonicalState();
                int idx = (state != null && !state.isBlank()) ? paletteIndex.getOrDefault(state, -1) : -1;
                row.add(idx);
            }
            blocksArr.add(row);
        }
        root.add("blocks", blocksArr);
        return root.toString();
    }

    public static List<RawBlockEntry> decodeBlocksJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return List.of();
            }
            JsonObject root = parsed.getAsJsonObject();

            List<String> palette = List.of();
            if (root.has("palette") && root.get("palette").isJsonArray()) {
                JsonArray palArr = root.getAsJsonArray("palette");
                List<String> tmp = new ArrayList<>(palArr.size());
                for (JsonElement el : palArr) {
                    tmp.add(el != null && el.isJsonPrimitive() ? el.getAsString() : null);
                }
                palette = tmp;
            }

            if (!root.has("blocks") || !root.get("blocks").isJsonArray()) {
                return List.of();
            }
            JsonArray blocksArr = root.getAsJsonArray("blocks");
            List<RawBlockEntry> result = new ArrayList<>(blocksArr.size());
            for (JsonElement el : blocksArr) {
                if (el == null || !el.isJsonArray()) {
                    continue;
                }
                JsonArray row = el.getAsJsonArray();
                if (row.size() < 4) {
                    continue;
                }
                int relX = row.get(0).getAsInt();
                int relY = row.get(1).getAsInt();
                int relZ = row.get(2).getAsInt();
                int flags = row.get(3).getAsInt();
                String state = null;
                if (row.size() >= 5 && row.get(4) != null && !row.get(4).isJsonNull()) {
                    int idx = row.get(4).getAsInt();
                    if (idx >= 0 && idx < palette.size()) {
                        state = palette.get(idx);
                    }
                }
                result.add(new RawBlockEntry(relX, relY, relZ, flags, state));
            }
            return result;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    public static String encodeViewOptionsJson(ViewOptions opts) {
        JsonObject root = new JsonObject();
        if (opts != null) {
            if (opts.layerMode() != null && !opts.layerMode().isBlank()) {
                root.addProperty("layer_mode", opts.layerMode());
            }
            if (opts.layerY() != null) {
                root.addProperty("layer_y", opts.layerY());
            }
            if (opts.layerDelta() != null) {
                root.addProperty("layer_delta", opts.layerDelta());
            }
            if (opts.renderMode() != null && !opts.renderMode().isBlank()) {
                root.addProperty("render_mode", opts.renderMode());
            }
        }
        return root.toString();
    }

    public static ViewOptions decodeViewOptionsJson(String json) {
        if (json == null || json.isBlank()) {
            return new ViewOptions(null, null, null, null);
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return new ViewOptions(null, null, null, null);
            }
            JsonObject root = parsed.getAsJsonObject();
            String layerMode = getOptionalString(root, "layer_mode");
            Integer layerY = getOptionalInt(root, "layer_y");
            Integer layerDelta = getOptionalInt(root, "layer_delta");
            String renderMode = getOptionalString(root, "render_mode");
            return new ViewOptions(layerMode, layerY, layerDelta, renderMode);
        } catch (Exception ignored) {
            return new ViewOptions(null, null, null, null);
        }
    }

    /**
     * 3D Amanatides &amp; Woo voxel DDA raycaster constrained to the preview bounding box
     * {@code [origin, origin + size)}. Safely handles axis-aligned rays and cameras positioned
     * inside the bounding box without NaN or infinite loops.
     */
    public static RaycastHit raycast(
            double eyeX, double eyeY, double eyeZ,
            double dirX, double dirY, double dirZ,
            double maxDistance,
            int originX, int originY, int originZ,
            int sizeX, int sizeY, int sizeZ,
            VoxelPredicate isHit
    ) {
        if (isHit == null || sizeX <= 0 || sizeY <= 0 || sizeZ <= 0 || !Double.isFinite(maxDistance) || maxDistance <= 0.0) {
            return null;
        }
        if (!Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)
                || !Double.isFinite(dirX) || !Double.isFinite(dirY) || !Double.isFinite(dirZ)) {
            return null;
        }
        double lenSq = dirX * dirX + dirY * dirY + dirZ * dirZ;
        if (!Double.isFinite(lenSq) || lenSq <= DIR_EPS) {
            return null;
        }
        double invLen = 1.0 / Math.sqrt(lenSq);
        double dx = dirX * invLen;
        double dy = dirY * invLen;
        double dz = dirZ * invLen;

        double minX = originX;
        double minY = originY;
        double minZ = originZ;
        double maxX = originX + sizeX;
        double maxY = originY + sizeY;
        double maxZ = originZ + sizeZ;

        double[] tRange = {0.0, maxDistance};
        if (!intersectSlab(eyeX, dx, minX, maxX, tRange)
                || !intersectSlab(eyeY, dy, minY, maxY, tRange)
                || !intersectSlab(eyeZ, dz, minZ, maxZ, tRange)) {
            return null;
        }

        double tStart = Math.max(0.0, tRange[0]);
        double tEnd = Math.min(maxDistance, tRange[1]);
        if (tStart > tEnd + EPS) {
            return null;
        }

        // Step slightly inside the box boundary to avoid floating-point edge ambiguity
        double probeT = Math.min(tEnd, tStart + EPS);
        double px = eyeX + dx * probeT;
        double py = eyeY + dy * probeT;
        double pz = eyeZ + dz * probeT;

        int vx = clampInt((int) Math.floor(px) - originX, 0, sizeX - 1);
        int vy = clampInt((int) Math.floor(py) - originY, 0, sizeY - 1);
        int vz = clampInt((int) Math.floor(pz) - originZ, 0, sizeZ - 1);

        int stepX = dx > DIR_EPS ? 1 : (dx < -DIR_EPS ? -1 : 0);
        int stepY = dy > DIR_EPS ? 1 : (dy < -DIR_EPS ? -1 : 0);
        int stepZ = dz > DIR_EPS ? 1 : (dz < -DIR_EPS ? -1 : 0);

        double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dx);
        double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dy);
        double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dz);

        double tMaxX = initialTMax(eyeX, dx, originX + vx, stepX);
        double tMaxY = initialTMax(eyeY, dy, originY + vy, stepY);
        double tMaxZ = initialTMax(eyeZ, dz, originZ + vz, stepZ);

        double tCurrent = tStart;
        int maxSteps = sizeX + sizeY + sizeZ + 16;

        for (int i = 0; i < maxSteps; i++) {
            if (vx < 0 || vx >= sizeX || vy < 0 || vy >= sizeY || vz < 0 || vz >= sizeZ) {
                break;
            }
            if (tCurrent > tEnd + EPS) {
                break;
            }
            if (isHit.test(vx, vy, vz)) {
                return new RaycastHit(vx, vy, vz, Math.max(0.0, tCurrent));
            }
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                tCurrent = tMaxX;
                vx += stepX;
                tMaxX += tDeltaX;
            } else if (tMaxY <= tMaxZ) {
                tCurrent = tMaxY;
                vy += stepY;
                tMaxY += tDeltaY;
            } else {
                tCurrent = tMaxZ;
                vz += stepZ;
                tMaxZ += tDeltaZ;
            }
        }
        return null;
    }

    public static FormattedBlockInfo formatCanonicalState(String canonicalState, int maxPropsLength) {
        if (canonicalState == null || canonicalState.isBlank()) {
            return new FormattedBlockInfo("minecraft:air", "");
        }
        BlockStateTransform.ParsedState parsed;
        try {
            parsed = BlockStateTransform.parse(canonicalState);
        } catch (IllegalArgumentException e) {
            return new FormattedBlockInfo(canonicalState.trim(), "");
        }
        Map<String, String> props = parsed.properties();
        if (props.isEmpty()) {
            return new FormattedBlockInfo(parsed.blockId(), "");
        }
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> entry : props.entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        String summary = sb.toString();
        if (maxPropsLength > 3 && summary.length() > maxPropsLength) {
            summary = summary.substring(0, maxPropsLength - 3) + "...";
        }
        return new FormattedBlockInfo(parsed.blockId(), summary);
    }

    private static boolean intersectSlab(double origin, double dir, double minBound, double maxBound, double[] tRange) {
        if (Math.abs(dir) < DIR_EPS) {
            return origin >= minBound && origin <= maxBound;
        }
        double inv = 1.0 / dir;
        double t1 = (minBound - origin) * inv;
        double t2 = (maxBound - origin) * inv;
        if (t1 > t2) {
            double tmp = t1;
            t1 = t2;
            t2 = tmp;
        }
        if (t1 > tRange[0]) {
            tRange[0] = t1;
        }
        if (t2 < tRange[1]) {
            tRange[1] = t2;
        }
        return tRange[0] <= tRange[1];
    }

    private static double initialTMax(double eye, double dir, int voxelWorldMin, int step) {
        if (step == 0) {
            return Double.POSITIVE_INFINITY;
        }
        double nextBoundary = step > 0 ? (voxelWorldMin + 1.0) : (double) voxelWorldMin;
        return (nextBoundary - eye) / dir;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String getOptionalString(JsonObject obj, String key) {
        if (obj.has(key) && !obj.get(key).isJsonNull() && obj.get(key).isJsonPrimitive()) {
            String value = obj.get(key).getAsString();
            return value.isBlank() ? null : value;
        }
        return null;
    }

    private static Integer getOptionalInt(JsonObject obj, String key) {
        if (obj.has(key) && !obj.get(key).isJsonNull() && obj.get(key).isJsonPrimitive()) {
            try {
                return obj.get(key).getAsInt();
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
