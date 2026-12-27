package dev.aurelia.builder;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlueprintPrimitiveAndTransformTest {

    @Test
    void compilesCottageWithPrimitivesOverridesAndPaletteLookup() {
        String json = """
                {
                  "blueprint_id": "starter_cottage",
                  "name": "Starter Cottage",
                  "tags": ["house", "starter"],
                  "palette": {
                    "floor_mat": "minecraft:cobblestone",
                    "wall_mat": { "color_hex": "#A07840", "shape": "full_cube", "fallback": "minecraft:oak_planks" },
                    "pillar_mat": "minecraft:oak_log",
                    "roof_mat": "minecraft:spruce_stairs",
                    "torch": "minecraft:wall_torch[facing=south]"
                  },
                  "primitives": [
                    { "type": "floor", "from": [0, 0, 0], "to": [4, 0, 4], "material": "floor_mat" },
                    { "type": "walls", "from": [0, 1, 0], "to": [4, 3, 4], "material": "wall_mat" },
                    { "type": "pillar", "origin": [0, 1, 0], "height": 3, "material": "pillar_mat" },
                    { "type": "pillar", "origin": [4, 1, 0], "height": 3, "material": "pillar_mat" },
                    { "type": "roof_gable", "from": [0, 4, 0], "to": [4, 4, 4], "axis": "x", "material": "roof_mat" },
                    { "type": "stairs_run", "from": [2, 0, 5], "steps": 2, "width": 1, "facing": "north", "material": "minecraft:oak_stairs" },
                    { "type": "frame", "from": [6, 0, 0], "to": [8, 2, 2], "material": "minecraft:stone_bricks" },
                    { "type": "line", "from": [0, 0, 6], "to": [4, 0, 6], "material": "minecraft:gravel" },
                    { "type": "cylinder", "center": [10, 0, 10], "radius": 2, "height": 2, "hollow": true, "material": "minecraft:stone" },
                    { "type": "dome", "center": [10, 2, 10], "radius": 2, "hollow": true, "material": "minecraft:glass" }
                  ],
                  "overrides": [
                    { "x": 2, "y": 1, "z": 0, "material": "air" },
                    { "x": 2, "y": 2, "z": 0, "material": "air" },
                    { "x": 2, "y": 2, "z": 1, "material": "torch" }
                  ]
                }
                """;

        BlueprintPrimitiveCompiler.PaletteResolver resolver = lookup ->
                "#A07840".equalsIgnoreCase(lookup.colorHex()) ? "minecraft:spruce_planks" : lookup.fallback();

        Blueprint bp = BlueprintPrimitiveCompiler.compile(JsonParser.parseString(json).getAsJsonObject(), resolver, 65536);

        assertEquals("starter_cottage", bp.blueprintId());
        assertEquals(Blueprint.FORMAT_BLUEPRINT, bp.format());
        assertTrue(bp.blockCount() > 50);
        assertTrue(bp.palette().contains("minecraft:spruce_planks"));
        assertTrue(bp.palette().contains("minecraft:oak_log[axis=y]"));
        assertTrue(bp.palette().contains("minecraft:spruce_stairs[facing=south,half=bottom]"));
        assertTrue(bp.palette().contains("minecraft:spruce_stairs[facing=north,half=bottom]"));
        assertTrue(bp.palette().contains("minecraft:wall_torch[facing=south]"));

        // Door carving override removed (2,1,0) and (2,2,0)
        assertFalse(bp.blocks().stream().anyMatch(b -> b.x() == 2 && b.y() == 1 && b.z() == 0));
        assertFalse(bp.blocks().stream().anyMatch(b -> b.x() == 2 && b.y() == 2 && b.z() == 0));
    }

    @Test
    void rotatesAndMirrorsDirectionalBlockStatePropertiesDeterministically() {
        assertEquals(
                "minecraft:oak_stairs[facing=east,half=bottom]",
                BlockStateTransform.transformState("minecraft:oak_stairs[facing=north,half=bottom]", 90, "none")
        );
        assertEquals(
                "minecraft:oak_stairs[facing=south,half=bottom]",
                BlockStateTransform.transformState("minecraft:oak_stairs[facing=north,half=bottom]", 180, "none")
        );
        assertEquals(
                "minecraft:oak_stairs[facing=west,half=bottom]",
                BlockStateTransform.transformState("minecraft:oak_stairs[facing=north,half=bottom]", 270, "none")
        );
        assertEquals(
                "minecraft:oak_log[axis=z]",
                BlockStateTransform.transformState("minecraft:oak_log[axis=x]", 90, "none")
        );
        assertEquals(
                "minecraft:oak_door[facing=west,half=lower,hinge=right]",
                BlockStateTransform.transformState("minecraft:oak_door[facing=east,half=lower,hinge=left]", 0, "x")
        );
        assertEquals(
                "minecraft:oak_fence[east=true,north=false,south=true,west=false]",
                BlockStateTransform.transformState("minecraft:oak_fence[north=true,east=true,south=false,west=false]", 90, "none")
        );
    }

    @Test
    void blueprintTransformReNormalizesMinCornerAndPreservesPropertiesOnRemap() {
        Blueprint bp = Blueprint.fromPlacements(
                "stair_pair", "Stair Pair", Blueprint.FORMAT_BLUEPRINT,
                Map.of(
                        new Blueprint.BlockPos3(0, 0, 0), "minecraft:oak_stairs[facing=north,half=bottom]",
                        new Blueprint.BlockPos3(1, 0, 0), "minecraft:oak_planks"
                ),
                null, "tester", null, 100
        );

        Blueprint rotated = bp.transformed(90, "none", Map.of("minecraft:oak_stairs", "minecraft:stone_brick_stairs"));
        assertEquals(1, rotated.sizeX());
        assertEquals(1, rotated.sizeY());
        assertEquals(2, rotated.sizeZ());
        assertTrue(rotated.palette().contains("minecraft:stone_brick_stairs[facing=east,half=bottom]"));
        assertTrue(rotated.palette().contains("minecraft:oak_planks"));
    }
}
