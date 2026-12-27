package dev.aurelia.builder;

import dev.aurelia.builder.PureNbtReader.NbtCompound;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure-Java schematic parser converting vanilla Structure {@code .nbt}, Litematica {@code .litematic}
 * (including negative region sizes and cross-64-bit-word packed {@code BlockStates}), and Sponge
 * Schematic {@code .schem} (v2 and v3 varint {@code BlockData}) into normalized {@link Blueprint} instances.
 */
public final class SchematicParser {

    private SchematicParser() {
    }

    public static Blueprint parse(String blueprintId, String displayName, String format, byte[] data, int maxBlocks)
            throws IOException {
        String normFormat = Blueprint.normalizeFormat(format);
        NbtCompound root = PureNbtReader.read(data);
        return switch (normFormat) {
            case Blueprint.FORMAT_NBT -> parseVanillaStructure(blueprintId, displayName, root, maxBlocks);
            case Blueprint.FORMAT_LITEMATIC -> parseLitematic(blueprintId, displayName, root, maxBlocks);
            case Blueprint.FORMAT_SCHEM -> parseSpongeSchem(blueprintId, displayName, root, maxBlocks);
            default -> throw new IllegalArgumentException("Unsupported binary schematic format: " + format);
        };
    }

    /**
     * Vanilla Structure NBT ({@code size}, {@code palette} or {@code palettes[0]}, {@code blocks}).
     */
    public static Blueprint parseVanillaStructure(String blueprintId, String displayName, NbtCompound root, int maxBlocks)
            throws IOException {
        List<Object> paletteList = root.getList("palette");
        if (paletteList.isEmpty()) {
            List<Object> palettes = root.getList("palettes");
            if (!palettes.isEmpty() && palettes.get(0) instanceof List<?> first) {
                paletteList = new ArrayList<>(first);
            }
        }
        if (paletteList.isEmpty()) {
            throw new IOException("Structure NBT missing 'palette' or 'palettes[0]'");
        }

        List<String> palette = new ArrayList<>(paletteList.size());
        for (Object item : paletteList) {
            if (!(item instanceof NbtCompound entry)) {
                throw new IOException("Invalid palette entry in structure NBT");
            }
            palette.add(readStateCompound(entry));
        }

        List<Object> blocksList = root.getList("blocks");
        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        int effectiveMax = maxBlocks > 0 ? Math.min(maxBlocks, Blueprint.DEFAULT_MAX_BLOCKS) : Blueprint.DEFAULT_MAX_BLOCKS;

        for (Object item : blocksList) {
            if (!(item instanceof NbtCompound b)) {
                continue;
            }
            int stateIdx = b.getInt("state", -1);
            if (stateIdx < 0 || stateIdx >= palette.size()) {
                continue;
            }
            String state = palette.get(stateIdx);
            if (Blueprint.isAirOrVoid(state)) {
                continue;
            }
            List<Object> pos = b.getList("pos");
            if (pos.size() != 3) {
                continue;
            }
            int x = ((Number) pos.get(0)).intValue();
            int y = ((Number) pos.get(1)).intValue();
            int z = ((Number) pos.get(2)).intValue();
            if (placements.size() >= effectiveMax && !placements.containsKey(new Blueprint.BlockPos3(x, y, z))) {
                throw new IllegalArgumentException("Schematic exceeds max block count " + effectiveMax);
            }
            placements.put(new Blueprint.BlockPos3(x, y, z), state);
        }

        String author = root.getString("author", "schematic");
        return Blueprint.fromPlacements(
                blueprintId, displayName, Blueprint.FORMAT_NBT,
                placements, List.of("schematic", "nbt"), author, Instant.now().toString(), maxBlocks
        );
    }

    /**
     * Litematica {@code .litematic} parser supporting multiple regions, negative {@code Size} axes,
     * and tightly packed {@code BlockStates} {@code long[]} entries crossing 64-bit word boundaries.
     */
    public static Blueprint parseLitematic(String blueprintId, String displayName, NbtCompound root, int maxBlocks)
            throws IOException {
        NbtCompound regions = root.requireCompound("Regions");
        NbtCompound meta = root.getCompound("Metadata");
        String author = meta != null ? meta.getString("Author", "schematic") : "schematic";
        String metaName = meta != null ? meta.getString("Name", displayName) : displayName;
        String finalName = (displayName == null || displayName.isBlank()) ? metaName : displayName;

        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        int effectiveMax = maxBlocks > 0 ? Math.min(maxBlocks, Blueprint.DEFAULT_MAX_BLOCKS) : Blueprint.DEFAULT_MAX_BLOCKS;

        for (Map.Entry<String, Object> regionEntry : regions.entries().entrySet()) {
            if (!(regionEntry.getValue() instanceof NbtCompound region)) {
                continue;
            }
            NbtCompound posTag = region.requireCompound("Position");
            NbtCompound sizeTag = region.requireCompound("Size");

            int rx = posTag.getInt("x", 0);
            int ry = posTag.getInt("y", 0);
            int rz = posTag.getInt("z", 0);

            int sx = sizeTag.getInt("x", 0);
            int sy = sizeTag.getInt("y", 0);
            int sz = sizeTag.getInt("z", 0);
            if (sx == 0 || sy == 0 || sz == 0) {
                continue;
            }

            // Negative region sizes extend backwards from Position
            int minX = sx > 0 ? rx : rx + sx + 1;
            int minY = sy > 0 ? ry : ry + sy + 1;
            int minZ = sz > 0 ? rz : rz + sz + 1;
            int width = Math.abs(sx);
            int height = Math.abs(sy);
            int length = Math.abs(sz);

            if (width > Blueprint.MAX_AXIS_LENGTH || height > Blueprint.MAX_AXIS_LENGTH || length > Blueprint.MAX_AXIS_LENGTH) {
                throw new IllegalArgumentException(
                        "Litematica region '" + regionEntry.getKey() + "' dimensions ("
                                + width + "x" + height + "x" + length + ") exceed max axis length " + Blueprint.MAX_AXIS_LENGTH
                );
            }

            List<Object> paletteList = region.getList("BlockStatePalette");
            if (paletteList.isEmpty()) {
                throw new IOException("Litematica region '" + regionEntry.getKey() + "' missing BlockStatePalette");
            }
            List<String> palette = new ArrayList<>(paletteList.size());
            for (Object entry : paletteList) {
                if (!(entry instanceof NbtCompound stateTag)) {
                    throw new IOException("Invalid BlockStatePalette entry in region '" + regionEntry.getKey() + "'");
                }
                palette.add(readStateCompound(stateTag));
            }

            long[] blockStates = region.getLongArray("BlockStates");
            int paletteSize = palette.size();
            int bitsPerEntry = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, paletteSize - 1)));
            long entryMask = (1L << bitsPerEntry) - 1L;
            long volume = (long) width * (long) height * (long) length;

            for (long index = 0; index < volume; index++) {
                int paletteIdx = readTightlyPacked(blockStates, index, bitsPerEntry, entryMask);
                if (paletteIdx < 0 || paletteIdx >= paletteSize) {
                    continue;
                }
                String state = palette.get(paletteIdx);
                if (Blueprint.isAirOrVoid(state)) {
                    continue;
                }
                int x = (int) (index % width);
                long rem = index / width;
                int z = (int) (rem % length);
                int y = (int) (rem / length);

                Blueprint.BlockPos3 worldPos = new Blueprint.BlockPos3(minX + x, minY + y, minZ + z);
                if (placements.size() >= effectiveMax && !placements.containsKey(worldPos)) {
                    throw new IllegalArgumentException("Litematica exceeds max block count " + effectiveMax);
                }
                placements.put(worldPos, state);
            }
        }

        return Blueprint.fromPlacements(
                blueprintId, finalName, Blueprint.FORMAT_LITEMATIC,
                placements, List.of("schematic", "litematic"), author, Instant.now().toString(), maxBlocks
        );
    }

    /**
     * Sponge Schematic {@code .schem} parser supporting both v2 (root {@code Width}/{@code Height}/{@code Length}/
     * {@code Palette}/{@code BlockData}) and v3 ({@code Schematic} compound with {@code Version == 3},
     * {@code Blocks.Palette}, {@code Blocks.Data}).
     */
    public static Blueprint parseSpongeSchem(String blueprintId, String displayName, NbtCompound root, int maxBlocks)
            throws IOException {
        NbtCompound container = root.contains("Schematic") && root.getCompound("Schematic") != null
                ? root.getCompound("Schematic")
                : root;

        int version = container.getInt("Version", 2);
        int width = Short.toUnsignedInt(container.getShort("Width", (short) 0));
        int height = Short.toUnsignedInt(container.getShort("Height", (short) 0));
        int length = Short.toUnsignedInt(container.getShort("Length", (short) 0));
        if (width == 0 || height == 0 || length == 0) {
            throw new IOException("Sponge schematic has invalid dimensions " + width + "x" + height + "x" + length);
        }
        if (width > Blueprint.MAX_AXIS_LENGTH || height > Blueprint.MAX_AXIS_LENGTH || length > Blueprint.MAX_AXIS_LENGTH) {
            throw new IllegalArgumentException(
                    "Sponge schematic dimensions (" + width + "x" + height + "x" + length
                            + ") exceed max axis length " + Blueprint.MAX_AXIS_LENGTH
            );
        }

        NbtCompound paletteTag;
        byte[] blockData;
        if (version >= 3 && container.getCompound("Blocks") != null) {
            NbtCompound blocksTag = container.requireCompound("Blocks");
            paletteTag = blocksTag.requireCompound("Palette");
            blockData = blocksTag.getByteArray("Data");
        } else {
            paletteTag = container.requireCompound("Palette");
            blockData = container.getByteArray("BlockData");
        }

        Map<Integer, String> paletteById = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : paletteTag.entries().entrySet()) {
            if (e.getValue() instanceof Number n) {
                paletteById.put(n.intValue(), BlockStateTransform.canonicalize(e.getKey()));
            }
        }
        if (paletteById.isEmpty()) {
            throw new IOException("Sponge schematic has empty Palette");
        }

        long expectedVolume = (long) width * (long) height * (long) length;
        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        int effectiveMax = maxBlocks > 0 ? Math.min(maxBlocks, Blueprint.DEFAULT_MAX_BLOCKS) : Blueprint.DEFAULT_MAX_BLOCKS;

        int cursor = 0;
        long index = 0;
        while (cursor < blockData.length && index < expectedVolume) {
            int value = 0;
            int shift = 0;
            while (true) {
                if (cursor >= blockData.length) {
                    throw new IOException("Truncated varint in Sponge schematic BlockData at index " + index);
                }
                int b = blockData[cursor++] & 0xFF;
                value |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    break;
                }
                shift += 7;
                if (shift > 35) {
                    throw new IOException("Varint too large in Sponge schematic BlockData");
                }
            }

            String state = paletteById.get(value);
            if (state != null && !Blueprint.isAirOrVoid(state)) {
                int x = (int) (index % width);
                long rem = index / width;
                int z = (int) (rem % length);
                int y = (int) (rem / length);
                Blueprint.BlockPos3 pos = new Blueprint.BlockPos3(x, y, z);
                if (placements.size() >= effectiveMax && !placements.containsKey(pos)) {
                    throw new IllegalArgumentException("Sponge schematic exceeds max block count " + effectiveMax);
                }
                placements.put(pos, state);
            }
            index++;
        }

        String author = "schematic";
        NbtCompound meta = container.getCompound("Metadata");
        if (meta != null) {
            author = meta.getString("Author", author);
        }

        return Blueprint.fromPlacements(
                blueprintId, displayName, Blueprint.FORMAT_SCHEM,
                placements, List.of("schematic", "schem", "v" + version), author, Instant.now().toString(), maxBlocks
        );
    }

    /**
     * Reads a tightly bit-packed unsigned integer from a {@code long[]} array, cleanly handling
     * entries that span across two adjacent 64-bit longs (Litematica storage layout).
     */
    static int readTightlyPacked(long[] data, long index, int bitsPerEntry, long mask) {
        long startBit = index * (long) bitsPerEntry;
        int startLong = (int) (startBit >>> 6);
        int bitOffset = (int) (startBit & 63L);
        if (startLong < 0 || startLong >= data.length) {
            return -1;
        }
        long value = data[startLong] >>> bitOffset;
        int endBit = bitOffset + bitsPerEntry;
        if (endBit > 64 && startLong + 1 < data.length) {
            value |= data[startLong + 1] << (64 - bitOffset);
        }
        return (int) (value & mask);
    }

    private static String readStateCompound(NbtCompound tag) {
        String name = tag.getString("Name", "minecraft:air");
        NbtCompound propsTag = tag.getCompound("Properties");
        if (propsTag == null || propsTag.entries().isEmpty()) {
            return BlockStateTransform.normalizeBlockId(name);
        }
        Map<String, String> props = new TreeMap<>();
        for (Map.Entry<String, Object> e : propsTag.entries().entrySet()) {
            if (e.getValue() != null) {
                props.put(e.getKey().toLowerCase(Locale.ROOT), String.valueOf(e.getValue()).toLowerCase(Locale.ROOT));
            }
        }
        return BlockStateTransform.format(name, props);
    }
}
