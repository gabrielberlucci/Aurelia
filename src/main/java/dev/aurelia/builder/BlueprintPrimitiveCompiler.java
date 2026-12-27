package dev.aurelia.builder;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java compiler turning declarative geometric primitives, symbolic palettes
 * (with optional {@link PaletteResolver} wired to {@code BlockPaletteIndex}), and point overrides
 * into normalized {@link Blueprint} instances.
 */
public final class BlueprintPrimitiveCompiler {

    public static final Set<String> SUPPORTED_PRIMITIVES = Set.of(
            "box", "hollow_box", "walls", "floor", "line", "pillar",
            "cylinder", "dome", "roof_gable", "stairs_run", "frame"
    );

    private BlueprintPrimitiveCompiler() {
    }

    @FunctionalInterface
    public interface PaletteResolver {
        /**
         * Resolves a decor descriptor (e.g., {@code color_hex}, {@code hue_range}, {@code shape}, {@code mod_id}, {@code fallback})
         * into a canonical blockstate string.
         */
        String resolve(PaletteLookup lookup);

        static PaletteResolver fallbackOnly() {
            return lookup -> lookup.fallback() != null && !lookup.fallback().isBlank()
                    ? BlockStateTransform.canonicalize(lookup.fallback())
                    : "minecraft:stone";
        }
    }

    public record PaletteLookup(
            String colorHex,
            Double hueMin,
            Double hueMax,
            String shape,
            String modId,
            String fallback
    ) {
    }

    public static Blueprint compile(JsonObject spec, PaletteResolver resolver, int maxBlocks) {
        if (spec == null) {
            throw new IllegalArgumentException("Blueprint specification JSON must not be null");
        }
        PaletteResolver effectiveResolver = resolver != null ? resolver : PaletteResolver.fallbackOnly();

        String rawId = optString(spec, "blueprint_id");
        if (rawId == null || rawId.isBlank()) {
            rawId = optString(spec, "name");
        }
        String blueprintId = Blueprint.sanitizeSlug(rawId != null ? rawId : "blueprint");
        String name = optString(spec, "name");
        if (name == null || name.isBlank()) {
            name = blueprintId;
        }
        String author = optString(spec, "author");
        List<String> tags = optStringList(spec, "tags");

        Map<String, String> palette = compilePalette(spec.getAsJsonObject("palette"), effectiveResolver);
        Map<Blueprint.BlockPos3, String> canvas = new LinkedHashMap<>();

        if (spec.has("primitives") && spec.get("primitives").isJsonArray()) {
            JsonArray primitives = spec.getAsJsonArray("primitives");
            for (JsonElement elem : primitives) {
                if (!elem.isJsonObject()) {
                    throw new IllegalArgumentException("Each primitive entry must be a JSON object");
                }
                applyPrimitive(canvas, elem.getAsJsonObject(), palette, effectiveResolver, maxBlocks);
            }
        }

        if (spec.has("overrides") && spec.get("overrides").isJsonArray()) {
            JsonArray overrides = spec.getAsJsonArray("overrides");
            for (JsonElement elem : overrides) {
                if (!elem.isJsonObject()) {
                    throw new IllegalArgumentException("Each override entry must be a JSON object");
                }
                applyOverride(canvas, elem.getAsJsonObject(), palette, effectiveResolver);
            }
        }

        // Also accept pre-compiled sparse blocks if present
        if (spec.has("blocks") && spec.get("blocks").isJsonArray() && spec.has("palette") && spec.get("palette").isJsonArray()) {
            JsonArray palArr = spec.getAsJsonArray("palette");
            List<String> listPal = new ArrayList<>(palArr.size());
            for (JsonElement e : palArr) {
                listPal.add(BlockStateTransform.canonicalize(e.getAsString()));
            }
            for (JsonElement e : spec.getAsJsonArray("blocks")) {
                JsonObject b = e.getAsJsonObject();
                int x = reqInt(b, "x");
                int y = reqInt(b, "y");
                int z = reqInt(b, "z");
                int idx = b.has("palette_index") ? b.get("palette_index").getAsInt() : b.get("p").getAsInt();
                if (idx >= 0 && idx < listPal.size()) {
                    place(canvas, x, y, z, listPal.get(idx), maxBlocks);
                }
            }
        }

        return Blueprint.fromPlacements(
                blueprintId, name, Blueprint.FORMAT_BLUEPRINT,
                canvas, tags, author, Instant.now().toString(), maxBlocks
        );
    }

    private static Map<String, String> compilePalette(JsonObject paletteObj, PaletteResolver resolver) {
        Map<String, String> resolved = new LinkedHashMap<>();
        resolved.put("air", "minecraft:air");
        if (paletteObj == null) {
            return resolved;
        }
        for (Map.Entry<String, JsonElement> entry : paletteObj.entrySet()) {
            String key = entry.getKey().trim();
            if (key.isEmpty()) {
                continue;
            }
            resolved.put(key, resolveMaterialElement(entry.getValue(), resolver));
        }
        return resolved;
    }

    private static String resolveMaterial(
            JsonObject obj,
            String key,
            Map<String, String> palette,
            PaletteResolver resolver
    ) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            throw new IllegalArgumentException("Primitive missing required material field '" + key + "'");
        }
        JsonElement el = obj.get(key);
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String ref = el.getAsString().trim();
            if (palette.containsKey(ref)) {
                return palette.get(ref);
            }
            return BlockStateTransform.canonicalize(ref);
        }
        return resolveMaterialElement(el, resolver);
    }

    private static String resolveMaterialElement(JsonElement el, PaletteResolver resolver) {
        if (el == null || el.isJsonNull()) {
            return "minecraft:air";
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String raw = el.getAsString().trim();
            if ("air".equalsIgnoreCase(raw)) {
                return "minecraft:air";
            }
            return BlockStateTransform.canonicalize(raw);
        }
        if (el.isJsonObject()) {
            JsonObject d = el.getAsJsonObject();
            String colorHex = optString(d, "color_hex");
            Double hueMin = null;
            Double hueMax = null;
            if (d.has("hue_range") && d.get("hue_range").isJsonArray()) {
                JsonArray arr = d.getAsJsonArray("hue_range");
                if (arr.size() >= 2) {
                    hueMin = arr.get(0).getAsDouble();
                    hueMax = arr.get(1).getAsDouble();
                }
            }
            String shape = optString(d, "shape");
            String modId = optString(d, "mod_id");
            String fallback = optString(d, "fallback");
            String picked = resolver.resolve(new PaletteLookup(colorHex, hueMin, hueMax, shape, modId, fallback));
            return BlockStateTransform.canonicalize(picked);
        }
        throw new IllegalArgumentException("Material entry must be a string or decor descriptor object");
    }

    private static void applyPrimitive(
            Map<Blueprint.BlockPos3, String> canvas,
            JsonObject prim,
            Map<String, String> palette,
            PaletteResolver resolver,
            int maxBlocks
    ) {
        String type = optString(prim, "type");
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("Primitive missing 'type'");
        }
        String normType = type.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_PRIMITIVES.contains(normType)) {
            throw new IllegalArgumentException("Unsupported primitive type: " + type);
        }

        String materialKey = prim.has("material") ? "material" : "block";
        String state = resolveMaterial(prim, materialKey, palette, resolver);
        String axis = optString(prim, "axis");
        if (axis != null && !"roof_gable".equals(normType) && !Blueprint.isAirOrVoid(state)) {
            state = withProp(state, "axis", axis.toLowerCase(Locale.ROOT));
        }

        switch (normType) {
            case "box" -> {
                Bounds b = readBounds(prim);
                fillBox(canvas, b, state, false, false, maxBlocks);
            }
            case "hollow_box" -> {
                Bounds b = readBounds(prim);
                fillBox(canvas, b, state, true, false, maxBlocks);
            }
            case "walls" -> {
                Bounds b = readBounds(prim);
                fillBox(canvas, b, state, true, true, maxBlocks);
            }
            case "floor" -> {
                Bounds b = readBounds(prim);
                for (int x = b.x1; x <= b.x2; x++) {
                    for (int z = b.z1; z <= b.z2; z++) {
                        place(canvas, x, b.y1, z, state, maxBlocks);
                    }
                }
            }
            case "line" -> {
                int[] from = reqVec3(prim, "from");
                int[] to = reqVec3(prim, "to");
                drawLine(canvas, from[0], from[1], from[2], to[0], to[1], to[2], state, maxBlocks);
            }
            case "pillar" -> {
                int[] origin = prim.has("origin") ? reqVec3(prim, "origin") : reqVec3(prim, "from");
                int height = prim.has("height") ? prim.get("height").getAsInt() : 1;
                if (height <= 0 || height > Blueprint.MAX_AXIS_LENGTH) {
                    throw new IllegalArgumentException("pillar height must be between 1 and " + Blueprint.MAX_AXIS_LENGTH);
                }
                String pState = state;
                if (axis == null && !Blueprint.isAirOrVoid(state) && state.endsWith("_log")) {
                    pState = withProp(state, "axis", "y");
                }
                for (int dy = 0; dy < height; dy++) {
                    place(canvas, origin[0], origin[1] + dy, origin[2], pState, maxBlocks);
                }
            }
            case "cylinder" -> {
                int[] center = prim.has("center") ? reqVec3(prim, "center") : reqVec3(prim, "origin");
                int radius = prim.has("radius") ? prim.get("radius").getAsInt() : 2;
                int height = prim.has("height") ? prim.get("height").getAsInt() : 1;
                boolean hollow = optBool(prim, "hollow", true);
                if (radius < 0 || radius > 64 || height <= 0 || height > Blueprint.MAX_AXIS_LENGTH) {
                    throw new IllegalArgumentException("cylinder radius/height out of bounds");
                }
                double rOuter = radius + 0.5;
                double rInner = Math.max(0, radius - 0.5);
                for (int dy = 0; dy < height; dy++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            double dist = Math.sqrt(dx * dx + dz * dz);
                            if (dist <= rOuter && (!hollow || radius == 0 || dist >= rInner)) {
                                place(canvas, center[0] + dx, center[1] + dy, center[2] + dz, state, maxBlocks);
                            }
                        }
                    }
                }
            }
            case "dome" -> {
                int[] center = prim.has("center") ? reqVec3(prim, "center") : reqVec3(prim, "origin");
                int radius = prim.has("radius") ? prim.get("radius").getAsInt() : 3;
                boolean hollow = optBool(prim, "hollow", true);
                if (radius < 1 || radius > 64) {
                    throw new IllegalArgumentException("dome radius must be between 1 and 64");
                }
                double rOuter = radius + 0.45;
                double rInner = Math.max(0, radius - 0.55);
                for (int dy = 0; dy <= radius; dy++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                            if (dist <= rOuter && (!hollow || dist >= rInner)) {
                                place(canvas, center[0] + dx, center[1] + dy, center[2] + dz, state, maxBlocks);
                            }
                        }
                    }
                }
            }
            case "roof_gable" -> {
                Bounds b = readBounds(prim);
                String ridgeAxis = optString(prim, "axis");
                if (ridgeAxis == null || ridgeAxis.isBlank()) {
                    ridgeAxis = (b.x2 - b.x1) >= (b.z2 - b.z1) ? "x" : "z";
                }
                ridgeAxis = ridgeAxis.trim().toLowerCase(Locale.ROOT);
                boolean isStairs = BlockStateTransform.extractBlockId(state).endsWith("_stairs");

                if ("x".equals(ridgeAxis)) {
                    int span = b.z2 - b.z1;
                    int half = span / 2;
                    for (int step = 0; step <= half; step++) {
                        int y = b.y1 + step;
                        int zLow = b.z1 + step;
                        int zHigh = b.z2 - step;
                        String lowState = isStairs ? withProps(state, Map.of("facing", "south", "half", "bottom")) : state;
                        String highState = isStairs ? withProps(state, Map.of("facing", "north", "half", "bottom")) : state;
                        for (int x = b.x1; x <= b.x2; x++) {
                            place(canvas, x, y, zLow, lowState, maxBlocks);
                            if (zHigh != zLow) {
                                place(canvas, x, y, zHigh, highState, maxBlocks);
                            }
                        }
                    }
                } else {
                    int span = b.x2 - b.x1;
                    int half = span / 2;
                    for (int step = 0; step <= half; step++) {
                        int y = b.y1 + step;
                        int xLow = b.x1 + step;
                        int xHigh = b.x2 - step;
                        String lowState = isStairs ? withProps(state, Map.of("facing", "east", "half", "bottom")) : state;
                        String highState = isStairs ? withProps(state, Map.of("facing", "west", "half", "bottom")) : state;
                        for (int z = b.z1; z <= b.z2; z++) {
                            place(canvas, xLow, y, z, lowState, maxBlocks);
                            if (xHigh != xLow) {
                                place(canvas, xHigh, y, z, highState, maxBlocks);
                            }
                        }
                    }
                }
            }
            case "stairs_run" -> {
                int[] from = prim.has("from") ? reqVec3(prim, "from") : reqVec3(prim, "origin");
                int steps = prim.has("steps") ? prim.get("steps").getAsInt() : 4;
                int width = prim.has("width") ? prim.get("width").getAsInt() : 1;
                String facing = optString(prim, "facing");
                if (facing == null || facing.isBlank()) {
                    facing = "north";
                }
                facing = facing.trim().toLowerCase(Locale.ROOT);
                if (steps <= 0 || steps > Blueprint.MAX_AXIS_LENGTH || width <= 0 || width > 64) {
                    throw new IllegalArgumentException("stairs_run steps/width out of bounds");
                }
                int dx = 0, dz = 0, wx = 0, wz = 0;
                switch (facing) {
                    case "north" -> { dz = -1; wx = 1; }
                    case "south" -> { dz = 1; wx = -1; }
                    case "east" -> { dx = 1; wz = 1; }
                    case "west" -> { dx = -1; wz = -1; }
                    default -> throw new IllegalArgumentException("Invalid stairs_run facing: " + facing);
                }
                String stairState = BlockStateTransform.extractBlockId(state).endsWith("_stairs")
                        ? withProps(state, Map.of("facing", facing, "half", "bottom"))
                        : state;
                for (int i = 0; i < steps; i++) {
                    for (int w = 0; w < width; w++) {
                        place(canvas, from[0] + dx * i + wx * w, from[1] + i, from[2] + dz * i + wz * w, stairState, maxBlocks);
                    }
                }
            }
            case "frame" -> {
                Bounds b = readBounds(prim);
                for (int x = b.x1; x <= b.x2; x++) {
                    for (int y = b.y1; y <= b.y2; y++) {
                        for (int z = b.z1; z <= b.z2; z++) {
                            int edges = 0;
                            if (x == b.x1 || x == b.x2) edges++;
                            if (y == b.y1 || y == b.y2) edges++;
                            if (z == b.z1 || z == b.z2) edges++;
                            if (edges >= 2) {
                                place(canvas, x, y, z, state, maxBlocks);
                            }
                        }
                    }
                }
            }
            default -> throw new IllegalArgumentException("Unsupported primitive type: " + type);
        }
    }

    private static void applyOverride(
            Map<Blueprint.BlockPos3, String> canvas,
            JsonObject ov,
            Map<String, String> palette,
            PaletteResolver resolver
    ) {
        int x = reqInt(ov, "x");
        int y = reqInt(ov, "y");
        int z = reqInt(ov, "z");
        String matKey = ov.has("material") ? "material" : (ov.has("block") ? "block" : "material_or_block");
        String state = resolveMaterial(ov, matKey, palette, resolver);
        Blueprint.BlockPos3 pos = new Blueprint.BlockPos3(x, y, z);
        if (Blueprint.isAirOrVoid(state)) {
            canvas.remove(pos);
        } else {
            canvas.put(pos, state);
        }
    }

    private static void fillBox(
            Map<Blueprint.BlockPos3, String> canvas,
            Bounds b,
            String state,
            boolean hollow,
            boolean wallsOnly,
            int maxBlocks
    ) {
        for (int x = b.x1; x <= b.x2; x++) {
            for (int y = b.y1; y <= b.y2; y++) {
                for (int z = b.z1; z <= b.z2; z++) {
                    boolean onHorizBorder = (x == b.x1 || x == b.x2 || z == b.z1 || z == b.z2);
                    boolean onVertBorder = (y == b.y1 || y == b.y2);
                    if (wallsOnly && !onHorizBorder) {
                        continue;
                    }
                    if (hollow && !wallsOnly && !onHorizBorder && !onVertBorder) {
                        continue;
                    }
                    place(canvas, x, y, z, state, maxBlocks);
                }
            }
        }
    }

    private static void drawLine(
            Map<Blueprint.BlockPos3, String> canvas,
            int x1, int y1, int z1,
            int x2, int y2, int z2,
            String state,
            int maxBlocks
    ) {
        int dx = x2 - x1;
        int dy = y2 - y1;
        int dz = z2 - z1;
        int steps = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
        if (steps == 0) {
            place(canvas, x1, y1, z1, state, maxBlocks);
            return;
        }
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / (double) steps;
            int x = (int) Math.round(x1 + dx * t);
            int y = (int) Math.round(y1 + dy * t);
            int z = (int) Math.round(z1 + dz * t);
            place(canvas, x, y, z, state, maxBlocks);
        }
    }

    private static void place(
            Map<Blueprint.BlockPos3, String> canvas,
            int x, int y, int z,
            String state,
            int maxBlocks
    ) {
        Blueprint.BlockPos3 pos = new Blueprint.BlockPos3(x, y, z);
        if (Blueprint.isAirOrVoid(state)) {
            canvas.remove(pos);
            return;
        }
        int effectiveMax = maxBlocks > 0 ? Math.min(maxBlocks, Blueprint.DEFAULT_MAX_BLOCKS) : Blueprint.DEFAULT_MAX_BLOCKS;
        if (!canvas.containsKey(pos) && canvas.size() >= effectiveMax) {
            throw new IllegalArgumentException("Blueprint exceeds max block count " + effectiveMax);
        }
        canvas.put(pos, state);
    }

    private static String withProp(String state, String key, String value) {
        BlockStateTransform.ParsedState parsed = BlockStateTransform.parse(state);
        Map<String, String> props = parsed.mutableProperties();
        props.putIfAbsent(key, value);
        return BlockStateTransform.format(parsed.blockId(), props);
    }

    private static String withProps(String state, Map<String, String> additions) {
        BlockStateTransform.ParsedState parsed = BlockStateTransform.parse(state);
        Map<String, String> props = parsed.mutableProperties();
        for (Map.Entry<String, String> e : additions.entrySet()) {
            props.putIfAbsent(e.getKey(), e.getValue());
        }
        return BlockStateTransform.format(parsed.blockId(), props);
    }

    private static Bounds readBounds(JsonObject prim) {
        int x1, y1, z1, x2, y2, z2;
        if (prim.has("from") && prim.has("to")) {
            int[] f = reqVec3(prim, "from");
            int[] t = reqVec3(prim, "to");
            x1 = Math.min(f[0], t[0]);
            y1 = Math.min(f[1], t[1]);
            z1 = Math.min(f[2], t[2]);
            x2 = Math.max(f[0], t[0]);
            y2 = Math.max(f[1], t[1]);
            z2 = Math.max(f[2], t[2]);
        } else if (prim.has("origin") && prim.has("size")) {
            int[] o = reqVec3(prim, "origin");
            int[] s = reqVec3(prim, "size");
            if (s[0] <= 0 || s[1] <= 0 || s[2] <= 0) {
                throw new IllegalArgumentException("Primitive size axes must be positive");
            }
            x1 = o[0];
            y1 = o[1];
            z1 = o[2];
            x2 = o[0] + s[0] - 1;
            y2 = o[1] + s[1] - 1;
            z2 = o[2] + s[2] - 1;
        } else {
            throw new IllegalArgumentException("Primitive requires either (from, to) or (origin, size)");
        }
        if ((x2 - x1 + 1) > Blueprint.MAX_AXIS_LENGTH
                || (y2 - y1 + 1) > Blueprint.MAX_AXIS_LENGTH
                || (z2 - z1 + 1) > Blueprint.MAX_AXIS_LENGTH) {
            throw new IllegalArgumentException("Primitive bounds exceed max axis length " + Blueprint.MAX_AXIS_LENGTH);
        }
        return new Bounds(x1, y1, z1, x2, y2, z2);
    }

    private static int[] reqVec3(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            throw new IllegalArgumentException("Missing required coordinate field '" + key + "'");
        }
        JsonElement el = obj.get(key);
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() != 3) {
                throw new IllegalArgumentException(key + " array must have exactly 3 integers");
            }
            return new int[]{arr.get(0).getAsInt(), arr.get(1).getAsInt(), arr.get(2).getAsInt()};
        }
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            return new int[]{reqInt(o, "x"), reqInt(o, "y"), reqInt(o, "z")};
        }
        throw new IllegalArgumentException(key + " must be [x,y,z] or {x,y,z}");
    }

    private static int reqInt(JsonObject obj, String key) {
        if (!obj.has(key) || !obj.get(key).isJsonPrimitive()) {
            throw new IllegalArgumentException("Missing integer field '" + key + "'");
        }
        return obj.get(key).getAsInt();
    }

    private static String optString(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        return obj.get(key).getAsString();
    }

    private static boolean optBool(JsonObject obj, String key, boolean fallback) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }
        return obj.get(key).getAsBoolean();
    }

    private static List<String> optStringList(JsonObject obj, String key) {
        if (!obj.has(key) || !obj.get(key).isJsonArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonElement e : obj.getAsJsonArray(key)) {
            if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
                out.add(e.getAsString());
            }
        }
        return out;
    }

    private record Bounds(int x1, int y1, int z1, int x2, int y2, int z2) {
    }
}
