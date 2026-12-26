package dev.aurelia.knowledge;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockPaletteAndColorTest {

    private static byte[] createTestPng(int width, int height, int argb, int transparentBorder) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                boolean border = x < transparentBorder || y < transparentBorder
                        || x >= width - transparentBorder || y >= height - transparentBorder;
                img.setRGB(x, y, border ? 0x00000000 : argb);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void extractsDominantRgbIgnoringTransparentPixelsAndResolvesModelChain() throws Exception {
        byte[] plankPng = createTestPng(16, 16, 0xFF8B5A2B, 2);
        Map<String, byte[]> assets = Map.of(
                "assets/demo/blockstates/warm_planks.json",
                "{\"variants\":{\"\":{\"model\":\"demo:block/warm_planks\"}}}".getBytes(StandardCharsets.UTF_8),
                "assets/demo/models/block/warm_planks.json",
                "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"demo:block/warm_planks\"}}".getBytes(StandardCharsets.UTF_8),
                "assets/demo/textures/block/warm_planks.png",
                plankPng
        );

        int[] rgb = TextureColorExtractor.extractBlockTextureRgb("demo:warm_planks", assets::get);
        assertNotNull(rgb);
        assertArrayEquals(new int[]{0x8B, 0x5A, 0x2B}, rgb);
        assertEquals("#8b5a2b", TextureColorExtractor.rgbToHex(rgb[0], rgb[1], rgb[2]));

        double[] hsl = TextureColorExtractor.rgbToHsl(rgb[0], rgb[1], rgb[2]);
        assertTrue(hsl[0] >= 25.0 && hsl[0] <= 35.0); // warm brown hue ~29.4
        assertTrue(hsl[1] > 40.0);
        assertEquals(0.0, TextureColorExtractor.perceptualDistance(rgb, rgb));
        assertEquals(100.0, TextureColorExtractor.perceptualDistance(new int[]{0, 0, 0}, new int[]{255, 255, 255}));
    }

    @Test
    void classifiesVoxelShapesCleanly() {
        assertEquals("full_cube", BlockPaletteIndex.classifyShape(List.of(new double[]{0, 0, 0, 1, 1, 1}), true, false));
        assertEquals("slab", BlockPaletteIndex.classifyShape(List.of(new double[]{0, 0, 0, 1, 0.5, 1}), true, false));
        assertEquals("carpet_or_thin", BlockPaletteIndex.classifyShape(List.of(new double[]{0, 0, 0, 1, 0.0625, 1}), true, false));
        assertEquals("stairs", BlockPaletteIndex.classifyShape(List.of(
                new double[]{0, 0, 0, 1, 0.5, 1},
                new double[]{0, 0.5, 0.5, 1, 1, 1}
        ), true, false));
        assertEquals("pane_or_bars", BlockPaletteIndex.classifyShape(List.of(new double[]{0.4375, 0, 0, 0.5625, 1, 1}), true, false));
        assertEquals("wall_or_fence", BlockPaletteIndex.classifyShape(List.of(new double[]{0.25, 0, 0.25, 0.75, 1, 0.75}), true, false));
        assertEquals("non_solid", BlockPaletteIndex.classifyShape(List.of(), false, true));
    }

    @Test
    void filtersAndSortsPaletteByPerceptualColorDistanceHslShapeAndTag() {
        BlockPaletteIndex palette = new BlockPaletteIndex(List.of(
                makeBlock("minecraft:dark_oak_planks", "full_cube", List.of("minecraft:planks"), true, 66, 43, 20),
                makeBlock("minecraft:oak_planks", "full_cube", List.of("minecraft:planks"), true, 162, 130, 78),
                makeBlock("minecraft:oak_slab", "slab", List.of("minecraft:slabs"), true, 162, 130, 78),
                makeBlock("minecraft:red_terracotta", "full_cube", List.of("minecraft:terracotta"), true, 143, 61, 46),
                makeBlock("minecraft:lapis_block", "full_cube", List.of("minecraft:mineable/pickaxe"), true, 30, 67, 140)
        ));

        var nearestBrown = palette.query(new BlockPaletteIndex.PaletteQuery(
                "#8b5a2b", 25.0, null, null, null, null, null, null,
                "full_cube", null, null, true, null, 10
        ));
        assertEquals(3, nearestBrown.totalMatches());
        assertEquals("minecraft:red_terracotta", nearestBrown.blocks().get(0).entry().blockId());
        assertEquals("minecraft:oak_planks", nearestBrown.blocks().get(1).entry().blockId());
        assertEquals("minecraft:dark_oak_planks", nearestBrown.blocks().get(2).entry().blockId());
        assertTrue(nearestBrown.blocks().get(0).distance() <= nearestBrown.blocks().get(1).distance());
        assertTrue(nearestBrown.blocks().get(1).distance() <= nearestBrown.blocks().get(2).distance());
        assertTrue(nearestBrown.blocks().stream().noneMatch(b -> b.entry().blockId().equals("minecraft:lapis_block")));

        // Filter by tag as well
        var nearestPlanks = palette.query(new BlockPaletteIndex.PaletteQuery(
                "#8b5a2b", 35.0, null, null, null, null, null, null,
                "full_cube", "#minecraft:planks", null, true, null, 10
        ));
        assertEquals(2, nearestPlanks.totalMatches());
        assertEquals("minecraft:oak_planks", nearestPlanks.blocks().get(0).entry().blockId());

        // Hue wrap-around around red (345..25)
        var reds = palette.query(new BlockPaletteIndex.PaletteQuery(
                null, null, 345.0, 25.0, 30.0, 100.0, null, null,
                null, null, null, null, null, 10
        ));
        assertEquals(1, reds.totalMatches());
        assertEquals("minecraft:red_terracotta", reds.blocks().get(0).entry().blockId());

        // Client tint override changes color_source and rgb
        BlockPaletteIndex enriched = palette.mergeClientColors(Map.of("minecraft:lapis_block", new int[]{139, 90, 43}));
        var afterOverride = enriched.query(new BlockPaletteIndex.PaletteQuery(
                "#8b5a2b", 1.0, null, null, null, null, null, null,
                null, null, null, null, null, 5
        ));
        assertEquals(1, afterOverride.totalMatches());
        assertEquals("minecraft:lapis_block", afterOverride.blocks().get(0).entry().blockId());
        assertEquals(BlockPaletteIndex.COLOR_SOURCE_CLIENT_TEXTURE, afterOverride.blocks().get(0).entry().colorSource());
    }

    private static BlockPaletteIndex.BlockEntry makeBlock(
            String id, String shape, List<String> tags, boolean solid, int r, int g, int b
    ) {
        return new BlockPaletteIndex.BlockEntry(
                id,
                "minecraft",
                id,
                shape,
                tags,
                Map.of(),
                0,
                solid,
                solid,
                new int[]{r, g, b},
                TextureColorExtractor.rgbToHex(r, g, b),
                TextureColorExtractor.rgbToHsl(r, g, b),
                BlockPaletteIndex.COLOR_SOURCE_TEXTURE
        );
    }
}
