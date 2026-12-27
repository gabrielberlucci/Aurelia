package dev.aurelia.storage;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockInspectionSupportTest {

    @Test
    void sanitizesSmallTreeWithoutTruncation() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("BurnTime", (short) 200);
        raw.put("active", true);
        raw.put("name", "furnace");
        raw.put("items", List.of(Map.of("id", "minecraft:coal", "count", 8)));

        BlockInspectionSupport.SanitizedResult res = BlockInspectionSupport.sanitizeNbtTree(
                raw, BlockInspectionSupport.SanitizeLimits.DEFAULT
        );

        assertFalse(res.truncated());
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) res.value();
        assertEquals((short) 200, out.get("BurnTime"));
        assertEquals(true, out.get("active"));
        assertEquals("furnace", out.get("name"));
    }

    @Test
    void truncatesDepthOverMaxDepth() {
        Map<String, Object> d5 = Map.of("leaf", "too_deep");
        Map<String, Object> d4 = Map.of("d5", d5);
        Map<String, Object> d3 = Map.of("d4", d4);
        Map<String, Object> d2 = Map.of("d3", d3);
        Map<String, Object> d1 = Map.of("d2", d2);

        BlockInspectionSupport.SanitizedResult res = BlockInspectionSupport.sanitizeNbtTree(
                d1, BlockInspectionSupport.SanitizeLimits.DEFAULT
        );

        assertTrue(res.truncated());
        @SuppressWarnings("unchecked")
        Map<String, Object> m1 = (Map<String, Object>) res.value();
        @SuppressWarnings("unchecked")
        Map<String, Object> m2 = (Map<String, Object>) m1.get("d2");
        @SuppressWarnings("unchecked")
        Map<String, Object> m3 = (Map<String, Object>) m2.get("d3");
        @SuppressWarnings("unchecked")
        Map<String, Object> m4 = (Map<String, Object>) m3.get("d4");
        assertEquals("{depth_limit}", m4.get("d5"));
    }

    @Test
    void truncatesListsStringsAndCompoundKeys() {
        List<Integer> bigList = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            bigList.add(i);
        }
        Map<String, Object> bigMap = new LinkedHashMap<>();
        for (int i = 0; i < 50; i++) {
            bigMap.put("k" + i, i);
        }
        String longString = "x".repeat(400);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("list", bigList);
        root.put("text", longString);
        root.put("map", bigMap);

        BlockInspectionSupport.SanitizedResult res = BlockInspectionSupport.sanitizeNbtTree(
                root, BlockInspectionSupport.SanitizeLimits.DEFAULT
        );

        assertTrue(res.truncated());
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) res.value();
        @SuppressWarnings("unchecked")
        List<Object> outList = (List<Object>) out.get("list");
        assertEquals(BlockInspectionSupport.MAX_NBT_LIST_ITEMS, outList.size());
        assertEquals(BlockInspectionSupport.MAX_NBT_STRING_LEN, ((String) out.get("text")).length());
        @SuppressWarnings("unchecked")
        Map<String, Object> outMap = (Map<String, Object>) out.get("map");
        assertEquals(BlockInspectionSupport.MAX_NBT_COMPOUND_KEYS, outMap.size());
    }

    @Test
    void enforcesByteBudget() {
        Map<String, Object> big = new LinkedHashMap<>();
        for (int i = 0; i < 100; i++) {
            big.put("entry_" + i, "a".repeat(120));
        }

        BlockInspectionSupport.SanitizeLimits tight = new BlockInspectionSupport.SanitizeLimits(
                4, 16, 100, 160, 512
        );
        BlockInspectionSupport.SanitizedResult res = BlockInspectionSupport.sanitizeNbtTree(big, tight);

        assertTrue(res.truncated());
        assertTrue(res.estimatedBytes() <= 512);
    }

    @Test
    void validatesButtonIdBounds() {
        assertTrue(BlockInspectionSupport.isValidButtonId(0));
        assertTrue(BlockInspectionSupport.isValidButtonId(1024));
        assertFalse(BlockInspectionSupport.isValidButtonId(-1));
        assertFalse(BlockInspectionSupport.isValidButtonId(1025));

        BlockInspectionSupport.validateButtonId(0);
        BlockInspectionSupport.validateButtonId(1024);
        assertThrows(IllegalArgumentException.class, () -> BlockInspectionSupport.validateButtonId(-1));
        assertThrows(IllegalArgumentException.class, () -> BlockInspectionSupport.validateButtonId(1025));
    }

    @Test
    void handlesNonFiniteNumbersAndByteArrays() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("nan", Double.NaN);
        raw.put("inf", Float.POSITIVE_INFINITY);
        raw.put("bytes", new byte[]{1, 2, 3, 4});

        BlockInspectionSupport.SanitizedResult res = BlockInspectionSupport.sanitizeNbtTree(
                raw, BlockInspectionSupport.SanitizeLimits.DEFAULT
        );

        assertFalse(res.truncated());
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) res.value();
        assertEquals("NaN", out.get("nan"));
        assertEquals("Infinity", out.get("inf"));
        assertEquals(4, ((List<?>) out.get("bytes")).size());
    }
}
