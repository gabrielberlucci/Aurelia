package dev.aurelia.builder;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchematicParserTest {

    @TempDir
    Path tempDir;

    @Test
    void parsesVanillaStructureNbtWithProperties() throws Exception {
        byte[] nbt = writeGzippedRootCompound(out -> {
            writeListHeader(out, "size", PureNbtReader.TAG_INT, 3);
            out.writeInt(2);
            out.writeInt(2);
            out.writeInt(1);

            writeListHeader(out, "palette", PureNbtReader.TAG_COMPOUND, 3);
            writeString(out, "Name", "minecraft:air");
            out.writeByte(PureNbtReader.TAG_END);

            writeString(out, "Name", "minecraft:stone");
            out.writeByte(PureNbtReader.TAG_END);

            writeString(out, "Name", "minecraft:oak_stairs");
            writeCompoundStart(out, "Properties");
            writeString(out, "facing", "east");
            writeString(out, "half", "bottom");
            out.writeByte(PureNbtReader.TAG_END);
            out.writeByte(PureNbtReader.TAG_END);

            writeListHeader(out, "blocks", PureNbtReader.TAG_COMPOUND, 2);
            writeListHeader(out, "pos", PureNbtReader.TAG_INT, 3);
            out.writeInt(0); out.writeInt(0); out.writeInt(0);
            writeInt(out, "state", 1);
            out.writeByte(PureNbtReader.TAG_END);

            writeListHeader(out, "pos", PureNbtReader.TAG_INT, 3);
            out.writeInt(1); out.writeInt(1); out.writeInt(0);
            writeInt(out, "state", 2);
            out.writeByte(PureNbtReader.TAG_END);
        });

        Blueprint bp = SchematicParser.parse("test_struct", "Test Struct", "nbt", nbt, 1000);
        assertEquals(Blueprint.FORMAT_NBT, bp.format());
        assertEquals(2, bp.blockCount());
        assertTrue(bp.palette().contains("minecraft:stone"));
        assertTrue(bp.palette().contains("minecraft:oak_stairs[facing=east,half=bottom]"));
    }

    @Test
    void parsesLitematicWithNegativeRegionSizeAndCrossLongBitPacking() throws Exception {
        // Palette size 6 -> bitsPerEntry = 3 (values cross 64-bit word boundaries!)
        int width = 5, height = 2, length = 5; // 50 blocks * 3 bits = 150 bits -> 3 longs
        int volume = width * height * length;
        int[] indices = new int[volume];
        // Place distinct palette entries including index 21 (21*3 = 63, spans bit 63..65 across long[0] and long[1]!)
        indices[0] = 1;  // stone
        indices[21] = 5; // diamond_block (spans long boundary 63..65)
        indices[42] = 4; // gold_block (42*3 = 126, spans bit 126..128 across long[1] and long[2])

        long[] packed = packTightly(indices, 3);

        byte[] litematic = writeGzippedRootCompound(out -> {
            writeCompoundStart(out, "Metadata");
            writeString(out, "Name", "CrossLongTest");
            writeString(out, "Author", "tester");
            out.writeByte(PureNbtReader.TAG_END);

            writeCompoundStart(out, "Regions");
            writeCompoundStart(out, "Main");

            writeCompoundStart(out, "Position");
            writeInt(out, "x", 4);
            writeInt(out, "y", 1);
            writeInt(out, "z", 4);
            out.writeByte(PureNbtReader.TAG_END);

            // Negative sizes on X and Z!
            writeCompoundStart(out, "Size");
            writeInt(out, "x", -width);
            writeInt(out, "y", height);
            writeInt(out, "z", -length);
            out.writeByte(PureNbtReader.TAG_END);

            writeListHeader(out, "BlockStatePalette", PureNbtReader.TAG_COMPOUND, 6);
            for (String block : List.of(
                    "minecraft:air",
                    "minecraft:stone",
                    "minecraft:cobblestone",
                    "minecraft:oak_planks",
                    "minecraft:gold_block",
                    "minecraft:diamond_block"
            )) {
                writeString(out, "Name", block);
                out.writeByte(PureNbtReader.TAG_END);
            }

            writeLongArray(out, "BlockStates", packed);
            out.writeByte(PureNbtReader.TAG_END);
            out.writeByte(PureNbtReader.TAG_END);
        });

        Blueprint bp = SchematicParser.parse("cross_long", "CrossLong", "litematic", litematic, 1000);
        assertEquals(Blueprint.FORMAT_LITEMATIC, bp.format());
        assertEquals(3, bp.blockCount());
        assertTrue(bp.palette().contains("minecraft:stone"));
        assertTrue(bp.palette().contains("minecraft:diamond_block"));
        assertTrue(bp.palette().contains("minecraft:gold_block"));
    }

    @Test
    void parsesSpongeSchemV2AndV3WithVarintBlockData() throws Exception {
        // v2 with varint palette ID 130 (2 bytes: 0x82, 0x01)
        byte[] v2Data = new byte[]{0, (byte) 0x82, 0x01, 1}; // 2x1x2
        byte[] v2Schem = writeGzippedRootCompound(out -> {
            writeInt(out, "Version", 2);
            writeShort(out, "Width", (short) 2);
            writeShort(out, "Height", (short) 1);
            writeShort(out, "Length", (short) 2);
            writeCompoundStart(out, "Palette");
            writeInt(out, "minecraft:air", 0);
            writeInt(out, "minecraft:stone", 1);
            writeInt(out, "minecraft:oak_log[axis=x]", 130);
            out.writeByte(PureNbtReader.TAG_END);
            writeByteArray(out, "BlockData", v2Data);
        });

        Blueprint bp2 = SchematicParser.parse("test_v2", "V2", "schem", v2Schem, 1000);
        assertEquals(2, bp2.blockCount());
        assertTrue(bp2.palette().contains("minecraft:oak_log[axis=x]"));
        assertTrue(bp2.palette().contains("minecraft:stone"));

        // v3 wrapped in Schematic compound with Blocks.Palette + Blocks.Data
        byte[] v3Data = new byte[]{1, 2, 0, 1};
        byte[] v3Schem = writeGzippedRootCompound(out -> {
            writeCompoundStart(out, "Schematic");
            writeInt(out, "Version", 3);
            writeShort(out, "Width", (short) 2);
            writeShort(out, "Height", (short) 1);
            writeShort(out, "Length", (short) 2);
            writeCompoundStart(out, "Blocks");
            writeCompoundStart(out, "Palette");
            writeInt(out, "minecraft:air", 0);
            writeInt(out, "minecraft:brick_stairs[facing=north]", 1);
            writeInt(out, "minecraft:glass", 2);
            out.writeByte(PureNbtReader.TAG_END);
            writeByteArray(out, "Data", v3Data);
            out.writeByte(PureNbtReader.TAG_END);
            out.writeByte(PureNbtReader.TAG_END);
        });

        Blueprint bp3 = SchematicParser.parse("test_v3", "V3", "schem", v3Schem, 1000);
        assertEquals(3, bp3.blockCount());
        assertTrue(bp3.palette().contains("minecraft:brick_stairs[facing=north]"));
        assertTrue(bp3.palette().contains("minecraft:glass"));
    }

    @Test
    void blueprintStoreSanitizesPathsAndPersistsRoundTrip() throws Exception {
        BlueprintStore store = new BlueprintStore(tempDir);
        assertThrows(IllegalArgumentException.class, () -> store.resolveSafeChild("../escape.nbt"));
        assertThrows(IllegalArgumentException.class, () -> BlueprintStore.sanitizeFilename("../evil.schem"));
        assertThrows(IllegalArgumentException.class, () -> BlueprintStore.sanitizeFilename("sub/evil.litematic"));

        Blueprint bp = Blueprint.fromPlacements(
                "mini_pad", "Mini Pad", Blueprint.FORMAT_BLUEPRINT,
                Map.of(new Blueprint.BlockPos3(0, 0, 0), "minecraft:stone"),
                List.of("pad"), "muse", null, 100
        );
        store.saveBlueprint(bp, true);

        Blueprint reloaded = store.load("mini_pad", 100).orElseThrow();
        assertEquals(bp.contentHash(), reloaded.contentHash());
        assertEquals(1, store.list("blueprint", "mini", true, 100).size());
    }

    private static long[] packTightly(int[] values, int bitsPerEntry) {
        int totalBits = values.length * bitsPerEntry;
        int longsNeeded = (totalBits + 63) / 64;
        long[] data = new long[longsNeeded];
        long mask = (1L << bitsPerEntry) - 1L;
        for (int i = 0; i < values.length; i++) {
            long val = values[i] & mask;
            long startBit = (long) i * bitsPerEntry;
            int startLong = (int) (startBit >>> 6);
            int offset = (int) (startBit & 63L);
            data[startLong] |= (val << offset);
            if (offset + bitsPerEntry > 64) {
                data[startLong + 1] |= (val >>> (64 - offset));
            }
        }
        return data;
    }

    @FunctionalInterface
    private interface NbtWriter {
        void write(DataOutputStream out) throws IOException;
    }

    private static byte[] writeGzippedRootCompound(NbtWriter writer) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(baos);
             DataOutputStream out = new DataOutputStream(gzip)) {
            out.writeByte(PureNbtReader.TAG_COMPOUND);
            out.writeShort(0);
            writer.write(out);
            out.writeByte(PureNbtReader.TAG_END);
        }
        return baos.toByteArray();
    }

    private static void writeName(DataOutputStream out, int type, String name) throws IOException {
        out.writeByte(type);
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    private static void writeCompoundStart(DataOutputStream out, String name) throws IOException {
        writeName(out, PureNbtReader.TAG_COMPOUND, name);
    }

    private static void writeString(DataOutputStream out, String name, String value) throws IOException {
        writeName(out, PureNbtReader.TAG_STRING, name);
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    private static void writeInt(DataOutputStream out, String name, int val) throws IOException {
        writeName(out, PureNbtReader.TAG_INT, name);
        out.writeInt(val);
    }

    private static void writeShort(DataOutputStream out, String name, short val) throws IOException {
        writeName(out, PureNbtReader.TAG_SHORT, name);
        out.writeShort(val);
    }

    private static void writeListHeader(DataOutputStream out, String name, int elemType, int length) throws IOException {
        writeName(out, PureNbtReader.TAG_LIST, name);
        out.writeByte(elemType);
        out.writeInt(length);
    }

    private static void writeByteArray(DataOutputStream out, String name, byte[] data) throws IOException {
        writeName(out, PureNbtReader.TAG_BYTE_ARRAY, name);
        out.writeInt(data.length);
        out.write(data);
    }

    private static void writeLongArray(DataOutputStream out, String name, long[] data) throws IOException {
        writeName(out, PureNbtReader.TAG_LONG_ARRAY, name);
        out.writeInt(data.length);
        for (long l : data) {
            out.writeLong(l);
        }
    }
}
