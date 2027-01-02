package dev.aurelia.storage;

import dev.aurelia.bridge.ErrorHintPolicy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-Java validation constants, bounded NBT sanitization helpers, and response builders
 * shared by {@code POST /world/inspect_block} and {@code POST /container/click_button}.
 *
 * <p>Kept strictly free of Minecraft, NeoForge, and SLF4J imports for offline JUnit 5 testing.
 */
public final class BlockInspectionSupport {

    public static final double MAX_INSPECT_RADIUS = 64.0;
    public static final double SURVIVAL_REACH = 4.5;

    public static final int MAX_NBT_DEPTH = 4;
    public static final int MAX_NBT_LIST_ITEMS = 16;
    public static final int MAX_NBT_COMPOUND_KEYS = 32;
    public static final int MAX_NBT_STRING_LEN = 160;
    public static final int MAX_NBT_BYTES = 8192;

    public static final int MAX_FLUID_TANKS = 32;
    public static final int MAX_ITEM_SAMPLES = 16;

    public static final int MIN_BUTTON_ID = 0;
    public static final int MAX_BUTTON_ID = 1024;

    private BlockInspectionSupport() {
    }

    /**
     * Hard caps applied when sanitizing read-only {@code BlockEntity} NBT payloads.
     */
    public record SanitizeLimits(
            int maxDepth,
            int maxListItems,
            int maxCompoundKeys,
            int maxStringLen,
            int maxBytes
    ) {
        public static final SanitizeLimits DEFAULT = new SanitizeLimits(
                MAX_NBT_DEPTH,
                MAX_NBT_LIST_ITEMS,
                MAX_NBT_COMPOUND_KEYS,
                MAX_NBT_STRING_LEN,
                MAX_NBT_BYTES
        );

        public SanitizeLimits {
            if (maxDepth < 0) {
                throw new IllegalArgumentException("maxDepth must be >= 0");
            }
            if (maxListItems < 0) {
                throw new IllegalArgumentException("maxListItems must be >= 0");
            }
            if (maxCompoundKeys < 0) {
                throw new IllegalArgumentException("maxCompoundKeys must be >= 0");
            }
            if (maxStringLen < 0) {
                throw new IllegalArgumentException("maxStringLen must be >= 0");
            }
            if (maxBytes < 0) {
                throw new IllegalArgumentException("maxBytes must be >= 0");
            }
        }
    }

    /**
     * Result of sanitizing a plain-Java NBT tree.
     */
    public record SanitizedResult(Object value, boolean truncated, int estimatedBytes) {
    }

    /**
     * Sanitizes an arbitrary plain-Java representation of an NBT tree ({@code Map}, {@code List},
     * {@code Collection}, primitive arrays, {@code String}, {@code Number}, {@code Boolean}, or
     * {@code null}) under the configured hard limits.
     */
    public static SanitizedResult sanitizeNbtTree(Object raw, SanitizeLimits limits) {
        SanitizeLimits effective = limits != null ? limits : SanitizeLimits.DEFAULT;
        AtomicBoolean truncated = new AtomicBoolean(false);
        AtomicInteger usedBytes = new AtomicInteger(0);
        Object value = sanitizeNode(raw, 0, effective, truncated, usedBytes);
        return new SanitizedResult(value, truncated.get(), usedBytes.get());
    }

    private static Object sanitizeNode(
            Object raw,
            int depth,
            SanitizeLimits limits,
            AtomicBoolean truncated,
            AtomicInteger usedBytes
    ) {
        if (raw == null) {
            chargeBytes(4, limits, truncated, usedBytes);
            return null;
        }
        if (raw instanceof Boolean b) {
            chargeBytes(b ? 4 : 5, limits, truncated, usedBytes);
            return b;
        }
        if (raw instanceof Number n) {
            if (n instanceof Double d && !Double.isFinite(d)) {
                return sanitizeString(String.valueOf(d), limits, truncated, usedBytes);
            }
            if (n instanceof Float f && !Float.isFinite(f)) {
                return sanitizeString(String.valueOf(f), limits, truncated, usedBytes);
            }
            chargeBytes(utf8Length(String.valueOf(n)), limits, truncated, usedBytes);
            return n;
        }
        if (raw instanceof String s) {
            return sanitizeString(s, limits, truncated, usedBytes);
        }
        if (raw instanceof byte[] bytes) {
            List<Object> list = new ArrayList<>(Math.min(bytes.length, limits.maxListItems()));
            for (byte b : bytes) {
                list.add(b);
            }
            return sanitizeList(list, depth, limits, truncated, usedBytes);
        }
        if (raw instanceof int[] ints) {
            List<Object> list = new ArrayList<>(Math.min(ints.length, limits.maxListItems()));
            for (int v : ints) {
                list.add(v);
            }
            return sanitizeList(list, depth, limits, truncated, usedBytes);
        }
        if (raw instanceof long[] longs) {
            List<Object> list = new ArrayList<>(Math.min(longs.length, limits.maxListItems()));
            for (long v : longs) {
                list.add(v);
            }
            return sanitizeList(list, depth, limits, truncated, usedBytes);
        }
        if (raw instanceof Collection<?> col) {
            return sanitizeList(col, depth, limits, truncated, usedBytes);
        }
        if (raw instanceof Map<?, ?> map) {
            return sanitizeMap(map, depth, limits, truncated, usedBytes);
        }
        return sanitizeString(String.valueOf(raw), limits, truncated, usedBytes);
    }

    private static Object sanitizeString(
            String raw,
            SanitizeLimits limits,
            AtomicBoolean truncated,
            AtomicInteger usedBytes
    ) {
        String s = raw;
        if (s.length() > limits.maxStringLen()) {
            s = s.substring(0, limits.maxStringLen());
            truncated.set(true);
        }
        int remaining = limits.maxBytes() - usedBytes.get();
        int quotedBytes = utf8Length(s) + 2;
        if (remaining < 2) {
            truncated.set(true);
            return "";
        }
        if (quotedBytes > remaining) {
            s = trimToUtf8Bytes(s, remaining - 2);
            truncated.set(true);
            usedBytes.addAndGet(utf8Length(s) + 2);
        } else {
            usedBytes.addAndGet(quotedBytes);
        }
        return s;
    }

    private static Object sanitizeList(
            Collection<?> col,
            int depth,
            SanitizeLimits limits,
            AtomicBoolean truncated,
            AtomicInteger usedBytes
    ) {
        if (depth >= limits.maxDepth()) {
            truncated.set(true);
            return "[depth_limit]";
        }
        if (!chargeBytes(2, limits, truncated, usedBytes)) {
            return List.of();
        }
        List<Object> out = new ArrayList<>(Math.min(col.size(), limits.maxListItems()));
        int index = 0;
        for (Object item : col) {
            if (index >= limits.maxListItems()) {
                truncated.set(true);
                break;
            }
            int separatorCost = index > 0 ? 1 : 0;
            if (usedBytes.get() + separatorCost >= limits.maxBytes()) {
                truncated.set(true);
                break;
            }
            usedBytes.addAndGet(separatorCost);
            out.add(sanitizeNode(item, depth + 1, limits, truncated, usedBytes));
            index++;
        }
        return out;
    }

    private static Object sanitizeMap(
            Map<?, ?> map,
            int depth,
            SanitizeLimits limits,
            AtomicBoolean truncated,
            AtomicInteger usedBytes
    ) {
        if (depth >= limits.maxDepth()) {
            truncated.set(true);
            return "{depth_limit}";
        }
        if (!chargeBytes(2, limits, truncated, usedBytes)) {
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        int index = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (index >= limits.maxCompoundKeys()) {
                truncated.set(true);
                break;
            }
            String key = entry.getKey() == null ? "null" : String.valueOf(entry.getKey());
            if (key.length() > limits.maxStringLen()) {
                key = key.substring(0, limits.maxStringLen());
                truncated.set(true);
            }
            int keyOverhead = (index > 0 ? 1 : 0) + utf8Length(key) + 3; // "," + "key":
            if (usedBytes.get() + keyOverhead > limits.maxBytes()) {
                truncated.set(true);
                break;
            }
            usedBytes.addAndGet(keyOverhead);
            Object sanitizedValue = sanitizeNode(entry.getValue(), depth + 1, limits, truncated, usedBytes);
            out.put(key, sanitizedValue);
            index++;
        }
        return out;
    }

    private static boolean chargeBytes(
            int bytes,
            SanitizeLimits limits,
            AtomicBoolean truncated,
            AtomicInteger usedBytes
    ) {
        int next = usedBytes.get() + bytes;
        if (next > limits.maxBytes()) {
            truncated.set(true);
            return false;
        }
        usedBytes.set(next);
        return true;
    }

    private static int utf8Length(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    private static String trimToUtf8Bytes(String s, int maxBytes) {
        if (maxBytes <= 0 || s.isEmpty()) {
            return "";
        }
        int bytes = 0;
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int charBytes = cp <= 0x7F ? 1 : cp <= 0x7FF ? 2 : cp <= 0xFFFF ? 3 : 4;
            if (bytes + charBytes > maxBytes) {
                break;
            }
            bytes += charBytes;
            i += Character.charCount(cp);
        }
        return s.substring(0, i);
    }

    /**
     * Validates a {@code AbstractContainerMenu#clickMenuButton} button id.
     */
    public static void validateButtonId(int buttonId) {
        if (!isValidButtonId(buttonId)) {
            throw new IllegalArgumentException(
                    "button_id must be between " + MIN_BUTTON_ID + " and " + MAX_BUTTON_ID
            );
        }
    }

    public static boolean isValidButtonId(int buttonId) {
        return buttonId >= MIN_BUTTON_ID && buttonId <= MAX_BUTTON_ID;
    }

    /**
     * Uniform error payload builder for block inspection and menu button operations.
     */
    public static Map<String, Object> errorResponse(String code, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", false);
        map.put("code", code);
        map.put("message", message);
        ErrorHintPolicy.attachHint(map, code);
        return map;
    }

    /**
     * Uniform integer block coordinate map builder.
     */
    public static Map<String, Object> posMap(int x, int y, int z) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("x", x);
        map.put("y", y);
        map.put("z", z);
        return map;
    }
}
