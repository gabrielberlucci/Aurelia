package dev.aurelia.builder;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure-Java parser, formatter, coordinate transformer, and property transformer
 * for canonical Minecraft blockstate strings ({@code mod:block[k=v,...]}).
 */
public final class BlockStateTransform {

    private BlockStateTransform() {
    }

    public static ParsedState parse(String rawState) {
        if (rawState == null || rawState.isBlank()) {
            return new ParsedState("minecraft:air", Map.of());
        }
        String trimmed = rawState.trim();
        int bracketOpen = trimmed.indexOf('[');
        if (bracketOpen < 0) {
            return new ParsedState(normalizeBlockId(trimmed), Map.of());
        }
        int bracketClose = trimmed.lastIndexOf(']');
        if (bracketClose <= bracketOpen) {
            throw new IllegalArgumentException("Malformed blockstate string: " + rawState);
        }
        String blockId = normalizeBlockId(trimmed.substring(0, bracketOpen));
        String propsPart = trimmed.substring(bracketOpen + 1, bracketClose).trim();
        if (propsPart.isEmpty()) {
            return new ParsedState(blockId, Map.of());
        }
        Map<String, String> props = new TreeMap<>();
        for (String pair : propsPart.split(",")) {
            String p = pair.trim();
            if (p.isEmpty()) {
                continue;
            }
            int eq = p.indexOf('=');
            if (eq <= 0 || eq >= p.length() - 1) {
                throw new IllegalArgumentException("Malformed blockstate property '" + p + "' in " + rawState);
            }
            String k = p.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String v = p.substring(eq + 1).trim().toLowerCase(Locale.ROOT);
            props.put(k, v);
        }
        return new ParsedState(blockId, Collections.unmodifiableMap(props));
    }

    public static String format(String blockId, Map<String, String> properties) {
        String id = normalizeBlockId(blockId);
        if (properties == null || properties.isEmpty()) {
            return id;
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                sorted.put(
                        entry.getKey().trim().toLowerCase(Locale.ROOT),
                        entry.getValue().trim().toLowerCase(Locale.ROOT)
                );
            }
        }
        if (sorted.isEmpty()) {
            return id;
        }
        StringBuilder sb = new StringBuilder(id).append('[');
        boolean first = true;
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        sb.append(']');
        return sb.toString();
    }

    public static String canonicalize(String rawState) {
        ParsedState parsed = parse(rawState);
        return format(parsed.blockId(), parsed.properties());
    }

    public static String extractBlockId(String rawState) {
        if (rawState == null || rawState.isBlank()) {
            return "minecraft:air";
        }
        String trimmed = rawState.trim();
        int idx = trimmed.indexOf('[');
        String id = idx >= 0 ? trimmed.substring(0, idx) : trimmed;
        return normalizeBlockId(id);
    }

    public static String normalizeBlockId(String rawId) {
        String trimmed = rawId == null ? "" : rawId.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return "minecraft:air";
        }
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    public static int normalizeRotation(int rotationDeg) {
        int r = ((rotationDeg % 360) + 360) % 360;
        return switch (r) {
            case 0, 90, 180, 270 -> r;
            default -> throw new IllegalArgumentException(
                    "Invalid rotation " + rotationDeg + ". Must be 0, 90, 180, or 270."
            );
        };
    }

    public static String normalizeMirror(String rawMirror) {
        if (rawMirror == null || rawMirror.isBlank()) {
            return "none";
        }
        String m = rawMirror.trim().toLowerCase(Locale.ROOT);
        return switch (m) {
            case "none", "x", "z" -> m;
            default -> throw new IllegalArgumentException(
                    "Invalid mirror '" + rawMirror + "'. Must be none, x, or z."
            );
        };
    }

    /**
     * Transforms a relative block coordinate with clockwise Y-rotation first, then optional mirroring.
     */
    public static Blueprint.BlockPos3 transformCoord(int x, int y, int z, int rotationDeg, String mirror) {
        int rot = normalizeRotation(rotationDeg);
        String mir = normalizeMirror(mirror);

        // Minecraft clockwise Y rotation looking down from +Y:
        // 0: (x, z), 90: (-z, x), 180: (-x, -z), 270: (z, -x)
        int rx = x;
        int rz = z;
        switch (rot) {
            case 90 -> {
                rx = -z;
                rz = x;
            }
            case 180 -> {
                rx = -x;
                rz = -z;
            }
            case 270 -> {
                rx = z;
                rz = -x;
            }
            default -> {
            }
        }

        if ("x".equals(mir)) {
            rx = -rx;
        } else if ("z".equals(mir)) {
            rz = -rz;
        }
        return new Blueprint.BlockPos3(rx, y, rz);
    }

    /**
     * Transforms directional blockstate properties to match {@link #transformCoord}.
     */
    public static String transformState(String rawState, int rotationDeg, String mirror) {
        int rot = normalizeRotation(rotationDeg);
        String mir = normalizeMirror(mirror);
        ParsedState parsed = parse(rawState);
        if (parsed.properties().isEmpty() || (rot == 0 && "none".equals(mir))) {
            return format(parsed.blockId(), parsed.properties());
        }

        Map<String, String> out = new TreeMap<>(parsed.properties());

        // Rotate first (clockwise steps of 90 degrees)
        int steps = rot / 90;
        for (int i = 0; i < steps; i++) {
            rotateClockwiseOnce(out);
        }

        // Mirror second
        if ("x".equals(mir)) {
            mirrorX(out);
        } else if ("z".equals(mir)) {
            mirrorZ(out);
        }

        return format(parsed.blockId(), out);
    }

    /**
     * Applies a {@code palette_remap} map matching either the exact canonical blockstate string
     * or the base block ID (preserving existing properties when the replacement omits explicit properties).
     */
    public static String applyPaletteRemap(String rawState, Map<String, String> remap) {
        if (remap == null || remap.isEmpty()) {
            return canonicalize(rawState);
        }
        String canonical = canonicalize(rawState);
        // 1. Exact full-state match
        for (Map.Entry<String, String> entry : remap.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                String k = entry.getKey().trim();
                if (k.contains("[") && canonicalize(k).equals(canonical)) {
                    return canonicalize(entry.getValue());
                }
            }
        }
        // 2. Base block ID match (preserve properties if target does not specify them)
        ParsedState parsed = parse(canonical);
        for (Map.Entry<String, String> entry : remap.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                String k = entry.getKey().trim();
                if (!k.contains("[") && normalizeBlockId(k).equals(parsed.blockId())) {
                    String replacement = entry.getValue().trim();
                    if (replacement.contains("[")) {
                        return canonicalize(replacement);
                    }
                    String targetId = normalizeBlockId(replacement);
                    if (Blueprint.isAirOrVoid(targetId)) {
                        return "minecraft:air";
                    }
                    return format(targetId, parsed.properties());
                }
            }
        }
        return canonical;
    }

    private static void rotateClockwiseOnce(Map<String, String> props) {
        String facing = props.get("facing");
        if (facing != null) {
            props.put("facing", rotateDirCw(facing));
        }

        String axis = props.get("axis");
        if (axis != null) {
            props.put("axis", switch (axis) {
                case "x" -> "z";
                case "z" -> "x";
                default -> axis;
            });
        }

        String rot = props.get("rotation");
        if (rot != null) {
            try {
                int v = Integer.parseInt(rot);
                props.put("rotation", String.valueOf((v + 4) & 15));
            } catch (NumberFormatException ignored) {
            }
        }

        String orientation = props.get("orientation");
        if (orientation != null) {
            int us = orientation.indexOf('_');
            if (us > 0) {
                String a = orientation.substring(0, us);
                String b = orientation.substring(us + 1);
                props.put("orientation", rotateDirCw(a) + "_" + rotateDirCw(b));
            }
        }

        // Rotate horizontal connection properties (fences, panes, walls, redstone)
        if (props.containsKey("north") || props.containsKey("east")
                || props.containsKey("south") || props.containsKey("west")) {
            String n = props.get("north");
            String e = props.get("east");
            String s = props.get("south");
            String w = props.get("west");
            if (n != null) props.put("east", n);
            if (e != null) props.put("south", e);
            if (s != null) props.put("west", s);
            if (w != null) props.put("north", w);
        }
    }

    private static void mirrorX(Map<String, String> props) {
        String facing = props.get("facing");
        if (facing != null) {
            props.put("facing", switch (facing) {
                case "east" -> "west";
                case "west" -> "east";
                default -> facing;
            });
        }
        String hinge = props.get("hinge");
        if (hinge != null) {
            props.put("hinge", switch (hinge) {
                case "left" -> "right";
                case "right" -> "left";
                default -> hinge;
            });
        }
        String rot = props.get("rotation");
        if (rot != null) {
            try {
                int v = Integer.parseInt(rot);
                props.put("rotation", String.valueOf((16 - v) & 15));
            } catch (NumberFormatException ignored) {
            }
        }
        if (props.containsKey("east") || props.containsKey("west")) {
            String e = props.get("east");
            String w = props.get("west");
            if (e != null) props.put("west", e);
            if (w != null) props.put("east", w);
        }
        // Mirroring X flips left/right rail/stair shape symmetry
        String shape = props.get("shape");
        if (shape != null) {
            props.put("shape", switch (shape) {
                case "inner_left" -> "inner_right";
                case "inner_right" -> "inner_left";
                case "outer_left" -> "outer_right";
                case "outer_right" -> "outer_left";
                case "ascending_east" -> "ascending_west";
                case "ascending_west" -> "ascending_east";
                default -> shape;
            });
        }
    }

    private static void mirrorZ(Map<String, String> props) {
        String facing = props.get("facing");
        if (facing != null) {
            props.put("facing", switch (facing) {
                case "north" -> "south";
                case "south" -> "north";
                default -> facing;
            });
        }
        String hinge = props.get("hinge");
        if (hinge != null) {
            props.put("hinge", switch (hinge) {
                case "left" -> "right";
                case "right" -> "left";
                default -> hinge;
            });
        }
        String rot = props.get("rotation");
        if (rot != null) {
            try {
                int v = Integer.parseInt(rot);
                props.put("rotation", String.valueOf(((8 - v) % 16 + 16) % 16));
            } catch (NumberFormatException ignored) {
            }
        }
        if (props.containsKey("north") || props.containsKey("south")) {
            String n = props.get("north");
            String s = props.get("south");
            if (n != null) props.put("south", n);
            if (s != null) props.put("north", s);
        }
        String shape = props.get("shape");
        if (shape != null) {
            props.put("shape", switch (shape) {
                case "inner_left" -> "inner_right";
                case "inner_right" -> "inner_left";
                case "outer_left" -> "outer_right";
                case "outer_right" -> "outer_left";
                case "ascending_north" -> "ascending_south";
                case "ascending_south" -> "ascending_north";
                default -> shape;
            });
        }
    }

    private static String rotateDirCw(String dir) {
        return switch (dir) {
            case "north" -> "east";
            case "east" -> "south";
            case "south" -> "west";
            case "west" -> "north";
            default -> dir;
        };
    }

    public record ParsedState(String blockId, Map<String, String> properties) {
        public Map<String, String> mutableProperties() {
            return new LinkedHashMap<>(properties);
        }
    }
}
