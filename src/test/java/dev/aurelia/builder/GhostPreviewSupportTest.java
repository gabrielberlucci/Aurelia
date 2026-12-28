package dev.aurelia.builder;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GhostPreviewSupportTest {

    @Test
    void paletteIndexedJsonRoundTripsAndDeduplicates() {
        List<GhostPreviewSupport.RawBlockEntry> entries = List.of(
                new GhostPreviewSupport.RawBlockEntry(0, 0, 0, 0, "minecraft:oak_stairs[facing=east,half=bottom]"),
                new GhostPreviewSupport.RawBlockEntry(1, 0, 0, 0, "minecraft:oak_stairs[facing=east,half=bottom]"),
                new GhostPreviewSupport.RawBlockEntry(2, 0, 0, 1, "minecraft:glass"),
                new GhostPreviewSupport.RawBlockEntry(3, 0, 0, 0, null)
        );

        String json = GhostPreviewSupport.encodeBlocksJson(entries);
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        assertTrue(root.has("palette"));
        assertEquals(2, root.getAsJsonArray("palette").size());
        assertEquals(5, root.getAsJsonArray("blocks").get(0).getAsJsonArray().size());
        assertEquals(-1, root.getAsJsonArray("blocks").get(3).getAsJsonArray().get(4).getAsInt());

        List<GhostPreviewSupport.RawBlockEntry> decoded = GhostPreviewSupport.decodeBlocksJson(json);
        assertEquals(4, decoded.size());
        assertEquals("minecraft:oak_stairs[facing=east,half=bottom]", decoded.get(0).canonicalState());
        assertEquals("minecraft:oak_stairs[facing=east,half=bottom]", decoded.get(1).canonicalState());
        assertEquals("minecraft:glass", decoded.get(2).canonicalState());
        assertEquals(1, decoded.get(2).stateFlags());
        assertNull(decoded.get(3).canonicalState());
    }

    @Test
    void legacyFourTupleJsonRemainsCompatible() {
        List<GhostPreviewSupport.RawBlockEntry> legacyEntries = List.of(
                new GhostPreviewSupport.RawBlockEntry(1, 2, 3, 2, null),
                new GhostPreviewSupport.RawBlockEntry(4, 5, 6, 1, null)
        );
        String encoded = GhostPreviewSupport.encodeBlocksJson(legacyEntries);
        JsonObject root = JsonParser.parseString(encoded).getAsJsonObject();
        assertFalse(root.has("palette"));
        assertEquals(4, root.getAsJsonArray("blocks").get(0).getAsJsonArray().size());

        String rawLegacy = "{\"blocks\":[[1,2,3,2],[4,5,6,1]]}";
        List<GhostPreviewSupport.RawBlockEntry> decoded = GhostPreviewSupport.decodeBlocksJson(rawLegacy);
        assertEquals(2, decoded.size());
        assertEquals(1, decoded.get(0).relX());
        assertEquals(2, decoded.get(0).relY());
        assertEquals(3, decoded.get(0).relZ());
        assertEquals(2, decoded.get(0).stateFlags());
        assertNull(decoded.get(0).canonicalState());
    }

    @Test
    void viewOptionsJsonHandlesFullAndPartialPayloads() {
        String full = GhostPreviewSupport.encodeViewOptionsJson(
                new GhostPreviewSupport.ViewOptions("single", 3, null, "boxes")
        );
        GhostPreviewSupport.ViewOptions parsedFull = GhostPreviewSupport.decodeViewOptionsJson(full);
        assertEquals("single", parsedFull.layerMode());
        assertEquals(3, parsedFull.layerY());
        assertNull(parsedFull.layerDelta());
        assertEquals("boxes", parsedFull.renderMode());

        String partial = GhostPreviewSupport.encodeViewOptionsJson(
                new GhostPreviewSupport.ViewOptions(null, null, 1, null)
        );
        JsonObject obj = JsonParser.parseString(partial).getAsJsonObject();
        assertFalse(obj.has("layer_mode"));
        assertFalse(obj.has("render_mode"));
        assertEquals(1, obj.get("layer_delta").getAsInt());

        GhostPreviewSupport.ViewOptions parsedPartial = GhostPreviewSupport.decodeViewOptionsJson(partial);
        assertNull(parsedPartial.layerMode());
        assertNull(parsedPartial.layerY());
        assertEquals(1, parsedPartial.layerDelta());
        assertNull(parsedPartial.renderMode());
    }

    @Test
    void renderModeAndLayerFilterTransitionsAndClamping() {
        assertEquals(GhostPreviewSupport.RenderMode.MODELS, GhostPreviewSupport.RenderMode.parse(null));
        assertEquals(GhostPreviewSupport.RenderMode.MODELS, GhostPreviewSupport.RenderMode.parse("unknown"));
        assertEquals(GhostPreviewSupport.RenderMode.BOXES, GhostPreviewSupport.RenderMode.parse("BOXES"));
        assertEquals(GhostPreviewSupport.RenderMode.BOXES, GhostPreviewSupport.RenderMode.MODELS.toggle());

        assertEquals(GhostPreviewSupport.LayerMode.SINGLE, GhostPreviewSupport.LayerMode.ALL.next());
        assertEquals(GhostPreviewSupport.LayerMode.UPTO, GhostPreviewSupport.LayerMode.SINGLE.next());
        assertEquals(GhostPreviewSupport.LayerMode.ALL, GhostPreviewSupport.LayerMode.UPTO.next());

        GhostPreviewSupport.LayerFilter f = GhostPreviewSupport.LayerFilter.ALL;
        assertTrue(f.matches(0));
        assertTrue(f.matches(5));

        f = f.withMode(GhostPreviewSupport.LayerMode.SINGLE, null, 4);
        assertEquals(GhostPreviewSupport.LayerMode.SINGLE, f.mode());
        assertEquals(0, f.layerY());
        assertTrue(f.matches(0));
        assertFalse(f.matches(1));

        f = f.stepUp(4).stepUp(4).stepUp(4).stepUp(4);
        assertEquals(3, f.layerY());

        f = f.withMode(GhostPreviewSupport.LayerMode.UPTO, 2, 4);
        assertTrue(f.matches(0));
        assertTrue(f.matches(2));
        assertFalse(f.matches(3));

        f = f.stepDown(4).stepDown(4).stepDown(4);
        assertEquals(0, f.layerY());

        assertEquals("Y=3/3 (Single)", GhostPreviewSupport.LayerFilter.ALL.stepDown(4).formatLabel(4));
        assertEquals(GhostPreviewSupport.LayerFilter.ALL, f.withMode(GhostPreviewSupport.LayerMode.ALL, 2, 4));
    }

    @Test
    void raycastHitsAxisAlignedDiagonalInsideAndRespectsLayerFilterAndLimit() {
        Set<String> blocks = Set.of("2,0,2", "2,2,2", "4,0,2");
        GhostPreviewSupport.VoxelPredicate pred = (x, y, z) -> blocks.contains(x + "," + y + "," + z);

        // Axis-aligned ray along +X hits (2,0,2)
        GhostPreviewSupport.RaycastHit hitAxis = GhostPreviewSupport.raycast(
                8.0, 64.5, 22.5,
                1.0, 0.0, 0.0,
                20.0,
                10, 64, 20,
                6, 4, 6,
                pred
        );
        assertNotNull(hitAxis);
        assertEquals(2, hitAxis.relX());
        assertEquals(0, hitAxis.relY());
        assertEquals(2, hitAxis.relZ());
        assertEquals(4.0, hitAxis.distance(), 0.05);

        // Occlusion cap shorter than target returns null
        GhostPreviewSupport.RaycastHit occluded = GhostPreviewSupport.raycast(
                8.0, 64.5, 22.5,
                1.0, 0.0, 0.0,
                3.5,
                10, 64, 20,
                6, 4, 6,
                pred
        );
        assertNull(occluded);

        // Camera inside preview box pointing straight up hits (2,2,2)
        GhostPreviewSupport.RaycastHit insideUp = GhostPreviewSupport.raycast(
                12.5, 65.5, 22.5,
                0.0, 1.0, 0.0,
                10.0,
                10, 64, 20,
                6, 4, 6,
                pred
        );
        assertNotNull(insideUp);
        assertEquals(2, insideUp.relX());
        assertEquals(2, insideUp.relY());
        assertEquals(2, insideUp.relZ());

        // Layer-filtered predicate skips layer Y=0 and misses when pointing horizontally along Y=0
        GhostPreviewSupport.LayerFilter onlyY2 = new GhostPreviewSupport.LayerFilter(GhostPreviewSupport.LayerMode.SINGLE, 2);
        GhostPreviewSupport.RaycastHit filteredMiss = GhostPreviewSupport.raycast(
                8.0, 64.5, 22.5,
                1.0, 0.0, 0.0,
                20.0,
                10, 64, 20,
                6, 4, 6,
                (x, y, z) -> onlyY2.matches(y) && pred.test(x, y, z)
        );
        assertNull(filteredMiss);

        // Diagonal ray hits (2,0,2)
        GhostPreviewSupport.RaycastHit diagonal = GhostPreviewSupport.raycast(
                10.5, 64.5, 20.5,
                1.0, 0.0, 1.0,
                10.0,
                10, 64, 20,
                6, 4, 6,
                pred
        );
        assertNotNull(diagonal);
        assertEquals(2, diagonal.relX());
        assertEquals(0, diagonal.relY());
        assertEquals(2, diagonal.relZ());

        // Zero-length direction and NaN inputs return null safely
        assertNull(GhostPreviewSupport.raycast(10, 64, 20, 0, 0, 0, 10, 10, 64, 20, 6, 4, 6, pred));
        assertNull(GhostPreviewSupport.raycast(Double.NaN, 64, 20, 1, 0, 0, 10, 10, 64, 20, 6, 4, 6, pred));
    }

    @Test
    void formatCanonicalStateSortsPropertiesAndTruncatesSafely() {
        GhostPreviewSupport.FormattedBlockInfo stair = GhostPreviewSupport.formatCanonicalState(
                "minecraft:oak_stairs[waterlogged=false,half=top,facing=east]", 64
        );
        assertEquals("minecraft:oak_stairs", stair.blockId());
        assertEquals("facing=east, half=top, waterlogged=false", stair.propertiesSummary());

        GhostPreviewSupport.FormattedBlockInfo truncated = GhostPreviewSupport.formatCanonicalState(
                "minecraft:oak_stairs[waterlogged=false,half=top,facing=east]", 20
        );
        assertEquals("minecraft:oak_stairs", truncated.blockId());
        assertTrue(truncated.propertiesSummary().endsWith("..."));
        assertEquals(20, truncated.propertiesSummary().length());

        GhostPreviewSupport.FormattedBlockInfo plain = GhostPreviewSupport.formatCanonicalState("minecraft:glass", 48);
        assertEquals("minecraft:glass", plain.blockId());
        assertEquals("", plain.propertiesSummary());

        GhostPreviewSupport.FormattedBlockInfo bad = GhostPreviewSupport.formatCanonicalState("bad[unclosed", 48);
        assertEquals("bad[unclosed", bad.blockId());
        assertEquals("", bad.propertiesSummary());
    }

    @Test
    void inspectorModeParsesAndDefaultsSafely() {
        assertEquals(GhostPreviewSupport.InspectorMode.AUTO, GhostPreviewSupport.InspectorMode.parse(null));
        assertEquals(GhostPreviewSupport.InspectorMode.AUTO, GhostPreviewSupport.InspectorMode.parse(""));
        assertEquals(GhostPreviewSupport.InspectorMode.AUTO, GhostPreviewSupport.InspectorMode.parse("auto"));
        assertEquals(GhostPreviewSupport.InspectorMode.AUTO, GhostPreviewSupport.InspectorMode.parse("unknown"));
        assertEquals(GhostPreviewSupport.InspectorMode.ALWAYS, GhostPreviewSupport.InspectorMode.parse("ALWAYS"));
        assertEquals(GhostPreviewSupport.InspectorMode.ALWAYS, GhostPreviewSupport.InspectorMode.parse(" always "));
        assertEquals(GhostPreviewSupport.InspectorMode.NEVER, GhostPreviewSupport.InspectorMode.parse("never"));
        assertEquals(GhostPreviewSupport.InspectorMode.NEVER, GhostPreviewSupport.InspectorMode.parse("OFF"));
        assertEquals(GhostPreviewSupport.InspectorMode.NEVER, GhostPreviewSupport.InspectorMode.parse("none"));
        assertEquals("auto", GhostPreviewSupport.InspectorMode.AUTO.wireName());
        assertEquals("always", GhostPreviewSupport.InspectorMode.ALWAYS.wireName());
        assertEquals("never", GhostPreviewSupport.InspectorMode.NEVER.wireName());
    }

    @Test
    void inspectorDecisionMatrixCoversAutoAlwaysNeverAndExternalMods() {
        // Master toggle false disables both built-in card and Jade injection in every mode
        for (GhostPreviewSupport.InspectorMode mode : GhostPreviewSupport.InspectorMode.values()) {
            assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(false, mode, false, false, false));
            assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(false, mode, true, true, true));
            assertFalse(GhostPreviewSupport.shouldInjectJadeTooltip(false, mode, true));
            assertFalse(GhostPreviewSupport.shouldInjectJadeTooltip(false, mode, false));
        }

        // AUTO without any external HUD mod -> built-in card only
        assertTrue(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.AUTO, false, false, false));
        assertFalse(GhostPreviewSupport.shouldInjectJadeTooltip(true, GhostPreviewSupport.InspectorMode.AUTO, false));

        // AUTO with Jade (with or without WTHIT/TOP) -> inject into Jade and hide built-in card
        assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.AUTO, true, false, false));
        assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.AUTO, true, true, false));
        assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.AUTO, true, false, true));
        assertTrue(GhostPreviewSupport.shouldInjectJadeTooltip(true, GhostPreviewSupport.InspectorMode.AUTO, true));

        // AUTO with WTHIT or TOP (without Jade) -> hide built-in card and do not inject Jade
        assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.AUTO, false, true, false));
        assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.AUTO, false, false, true));
        assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.AUTO, false, true, true));
        assertFalse(GhostPreviewSupport.shouldInjectJadeTooltip(true, GhostPreviewSupport.InspectorMode.AUTO, false));

        // Null mode defaults safely to AUTO
        assertTrue(GhostPreviewSupport.shouldRenderBuiltInInspector(true, null, false, false, false));
        assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(true, null, true, false, false));
        assertTrue(GhostPreviewSupport.shouldInjectJadeTooltip(true, null, true));

        // ALWAYS -> always render built-in card and never double-inject into Jade
        assertTrue(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.ALWAYS, false, false, false));
        assertTrue(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.ALWAYS, true, false, false));
        assertTrue(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.ALWAYS, false, true, true));
        assertFalse(GhostPreviewSupport.shouldInjectJadeTooltip(true, GhostPreviewSupport.InspectorMode.ALWAYS, true));

        // NEVER -> disable both built-in card and Jade injection regardless of installed mods
        assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.NEVER, false, false, false));
        assertFalse(GhostPreviewSupport.shouldRenderBuiltInInspector(true, GhostPreviewSupport.InspectorMode.NEVER, true, true, true));
        assertFalse(GhostPreviewSupport.shouldInjectJadeTooltip(true, GhostPreviewSupport.InspectorMode.NEVER, true));
    }
}
