package dev.aurelia.builder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Immutable pure-Java representation of a normalized Aurelia blueprint or parsed schematic.
 * Free of Minecraft and SLF4J classes so unit tests run offline with zero bootstrap.
 */
public final class Blueprint {

    public static final int DEFAULT_MAX_BLOCKS = 65_536;
    public static final int MAX_AXIS_LENGTH = 128;

    public static final String FORMAT_BLUEPRINT = "blueprint";
    public static final String FORMAT_NBT = "nbt";
    public static final String FORMAT_LITEMATIC = "litematic";
    public static final String FORMAT_SCHEM = "schem";

    private static final Pattern VALID_ID = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,63}$");
    private static final HexFormat HEX = HexFormat.of();

    private final String blueprintId;
    private final String name;
    private final String format;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final List<String> palette;
    private final List<BlueprintBlock> blocks;
    private final List<String> tags;
    private final String author;
    private final String createdAt;
    private final String contentHash;

    public Blueprint(
            String blueprintId,
            String name,
            String format,
            int sizeX,
            int sizeY,
            int sizeZ,
            List<String> palette,
            List<BlueprintBlock> blocks,
            List<String> tags,
            String author,
            String createdAt,
            String contentHash
    ) {
        this.blueprintId = validateId(blueprintId);
        this.name = (name == null || name.isBlank()) ? this.blueprintId : name.trim();
        this.format = normalizeFormat(format);
        if (sizeX < 0 || sizeY < 0 || sizeZ < 0) {
            throw new IllegalArgumentException("Blueprint dimensions must be non-negative");
        }
        if (sizeX > MAX_AXIS_LENGTH || sizeY > MAX_AXIS_LENGTH || sizeZ > MAX_AXIS_LENGTH) {
            throw new IllegalArgumentException(
                    "Blueprint dimensions (" + sizeX + "x" + sizeY + "x" + sizeZ
                            + ") exceed max axis length " + MAX_AXIS_LENGTH
            );
        }
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.palette = palette == null ? List.of() : List.copyOf(palette);
        this.blocks = blocks == null ? List.of() : List.copyOf(blocks);
        if (this.blocks.size() > DEFAULT_MAX_BLOCKS) {
            throw new IllegalArgumentException(
                    "Blueprint block count (" + this.blocks.size() + ") exceeds limit " + DEFAULT_MAX_BLOCKS
            );
        }
        this.tags = tags == null ? List.of() : normalizeTags(tags);
        this.author = (author == null || author.isBlank()) ? "muse" : author.trim();
        this.createdAt = (createdAt == null || createdAt.isBlank()) ? Instant.now().toString() : createdAt.trim();
        this.contentHash = (contentHash == null || contentHash.isBlank())
                ? computeHash(this.sizeX, this.sizeY, this.sizeZ, this.palette, this.blocks)
                : contentHash.trim().toLowerCase(Locale.ROOT);
    }

    public static Blueprint of(
            String blueprintId,
            String name,
            String format,
            int sizeX,
            int sizeY,
            int sizeZ,
            List<String> palette,
            List<BlueprintBlock> blocks,
            List<String> tags,
            String author,
            String createdAt
    ) {
        return new Blueprint(
                blueprintId, name, format, sizeX, sizeY, sizeZ,
                palette, blocks, tags, author, createdAt, null
        );
    }

    public static Blueprint fromPlacements(
            String blueprintId,
            String name,
            String format,
            Map<BlockPos3, String> placements,
            List<String> tags,
            String author,
            String createdAt,
            int maxBlocks
    ) {
        int effectiveMax = maxBlocks > 0 ? Math.min(maxBlocks, DEFAULT_MAX_BLOCKS) : DEFAULT_MAX_BLOCKS;
        if (placements == null || placements.isEmpty()) {
            return new Blueprint(blueprintId, name, format, 0, 0, 0, List.of(), List.of(), tags, author, createdAt, null);
        }

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        List<Map.Entry<BlockPos3, String>> solidEntries = new ArrayList<>(placements.size());
        for (Map.Entry<BlockPos3, String> entry : placements.entrySet()) {
            String state = BlockStateTransform.canonicalize(entry.getValue());
            if (isAirOrVoid(state)) {
                continue;
            }
            BlockPos3 pos = entry.getKey();
            minX = Math.min(minX, pos.x());
            minY = Math.min(minY, pos.y());
            minZ = Math.min(minZ, pos.z());
            maxX = Math.max(maxX, pos.x());
            maxY = Math.max(maxY, pos.y());
            maxZ = Math.max(maxZ, pos.z());
            solidEntries.add(Map.entry(pos, state));
        }

        if (solidEntries.isEmpty()) {
            return new Blueprint(blueprintId, name, format, 0, 0, 0, List.of(), List.of(), tags, author, createdAt, null);
        }
        if (solidEntries.size() > effectiveMax) {
            throw new IllegalArgumentException(
                    "Blueprint block count (" + solidEntries.size() + ") exceeds limit " + effectiveMax
            );
        }

        int sizeX = (maxX - minX) + 1;
        int sizeY = (maxY - minY) + 1;
        int sizeZ = (maxZ - minZ) + 1;
        if (sizeX > MAX_AXIS_LENGTH || sizeY > MAX_AXIS_LENGTH || sizeZ > MAX_AXIS_LENGTH) {
            throw new IllegalArgumentException(
                    "Blueprint dimensions (" + sizeX + "x" + sizeY + "x" + sizeZ
                            + ") exceed max axis length " + MAX_AXIS_LENGTH
            );
        }

        Map<String, Integer> paletteLookup = new LinkedHashMap<>();
        List<String> palette = new ArrayList<>();
        List<BlueprintBlock> blocks = new ArrayList<>(solidEntries.size());
        for (Map.Entry<BlockPos3, String> entry : solidEntries) {
            String state = entry.getValue();
            int idx = paletteLookup.computeIfAbsent(state, s -> {
                int i = palette.size();
                palette.add(s);
                return i;
            });
            BlockPos3 p = entry.getKey();
            blocks.add(new BlueprintBlock(p.x() - minX, p.y() - minY, p.z() - minZ, idx));
        }

        blocks.sort((a, b) -> {
            int cmp = Integer.compare(a.y(), b.y());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(a.z(), b.z());
            if (cmp != 0) return cmp;
            return Integer.compare(a.x(), b.x());
        });

        return new Blueprint(blueprintId, name, format, sizeX, sizeY, sizeZ, palette, blocks, tags, author, createdAt, null);
    }

    public static String validateId(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            throw new IllegalArgumentException("blueprint_id must not be blank");
        }
        String id = rawId.trim().toLowerCase(Locale.ROOT);
        if (!VALID_ID.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    "Invalid blueprint_id '" + rawId + "'. Must match [a-z0-9][a-z0-9_-]{0,63}"
            );
        }
        return id;
    }

    public static String sanitizeSlug(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Name/slug must not be blank");
        }
        String base = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("\\.(blueprint\\.json|json|litematic|schem|nbt)$", "")
                .replaceAll("[^a-z0-9_-]+", "_")
                .replaceAll("^_+|_+$", "");
        if (base.isEmpty()) {
            base = "blueprint";
        }
        if (base.length() > 64) {
            base = base.substring(0, 64);
        }
        if (!Character.isLetterOrDigit(base.charAt(0))) {
            base = "b_" + (base.length() > 62 ? base.substring(0, 62) : base);
        }
        return validateId(base);
    }

    public static String normalizeFormat(String format) {
        if (format == null || format.isBlank()) {
            return FORMAT_BLUEPRINT;
        }
        String lower = format.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith(".")) {
            lower = lower.substring(1);
        }
        return switch (lower) {
            case FORMAT_BLUEPRINT, "json" -> FORMAT_BLUEPRINT;
            case FORMAT_NBT -> FORMAT_NBT;
            case FORMAT_LITEMATIC -> FORMAT_LITEMATIC;
            case FORMAT_SCHEM, "schematic" -> FORMAT_SCHEM;
            default -> throw new IllegalArgumentException("Unsupported blueprint format: " + format);
        };
    }

    public static boolean isAirOrVoid(String blockState) {
        if (blockState == null || blockState.isBlank()) {
            return true;
        }
        String base = BlockStateTransform.extractBlockId(blockState);
        return "minecraft:air".equals(base)
                || "minecraft:cave_air".equals(base)
                || "minecraft:void_air".equals(base)
                || "minecraft:structure_void".equals(base)
                || "air".equals(base);
    }

    public static String computeHash(int sizeX, int sizeY, int sizeZ, List<String> palette, List<BlueprintBlock> blocks) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((sizeX + "x" + sizeY + "x" + sizeZ + "\n").getBytes(StandardCharsets.UTF_8));
            for (String p : palette) {
                md.update(p.getBytes(StandardCharsets.UTF_8));
                md.update((byte) '\n');
            }
            for (BlueprintBlock b : blocks) {
                md.update((b.x() + "," + b.y() + "," + b.z() + "=" + b.paletteIndex() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            return HEX.formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static List<String> normalizeTags(List<String> raw) {
        List<String> out = new ArrayList<>();
        for (String tag : raw) {
            if (tag != null && !tag.isBlank()) {
                String clean = tag.trim().toLowerCase(Locale.ROOT);
                if (!out.contains(clean)) {
                    out.add(clean);
                }
            }
        }
        return List.copyOf(out);
    }

    public String stateAt(BlueprintBlock block) {
        return palette.get(block.paletteIndex());
    }

    /**
     * Applies optional Y-rotation (0|90|180|270), mirroring (none|x|z), and palette remapping,
     * returning a new normalized {@link Blueprint} with its own updated content hash.
     */
    public Blueprint transformed(int rotationDeg, String mirror, Map<String, String> paletteRemap) {
        int normRot = BlockStateTransform.normalizeRotation(rotationDeg);
        String normMirror = BlockStateTransform.normalizeMirror(mirror);
        boolean hasRemap = paletteRemap != null && !paletteRemap.isEmpty();
        if (normRot == 0 && "none".equals(normMirror) && !hasRemap) {
            return this;
        }

        Map<BlockPos3, String> mapped = new LinkedHashMap<>(blocks.size());
        for (BlueprintBlock block : blocks) {
            String state = palette.get(block.paletteIndex());
            if (hasRemap) {
                state = BlockStateTransform.applyPaletteRemap(state, paletteRemap);
            }
            if (isAirOrVoid(state)) {
                continue;
            }
            BlockPos3 transformedPos = BlockStateTransform.transformCoord(block.x(), block.y(), block.z(), normRot, normMirror);
            String transformedState = BlockStateTransform.transformState(state, normRot, normMirror);
            mapped.put(transformedPos, transformedState);
        }
        return fromPlacements(blueprintId, name, format, mapped, tags, author, createdAt, DEFAULT_MAX_BLOCKS);
    }

    public BlueprintMetadata metadata() {
        return new BlueprintMetadata(
                blueprintId, name, format, sizeX, sizeY, sizeZ,
                blocks.size(), palette.size(), tags, author, createdAt, contentHash
        );
    }

    public String blueprintId() {
        return blueprintId;
    }

    public String name() {
        return name;
    }

    public String format() {
        return format;
    }

    public int sizeX() {
        return sizeX;
    }

    public int sizeY() {
        return sizeY;
    }

    public int sizeZ() {
        return sizeZ;
    }

    public List<String> palette() {
        return palette;
    }

    public List<BlueprintBlock> blocks() {
        return blocks;
    }

    public int blockCount() {
        return blocks.size();
    }

    public List<String> tags() {
        return tags;
    }

    public String author() {
        return author;
    }

    public String createdAt() {
        return createdAt;
    }

    public String contentHash() {
        return contentHash;
    }

    public record BlueprintBlock(int x, int y, int z, int paletteIndex) {
    }

    public record BlockPos3(int x, int y, int z) {
    }

    public record BlueprintMetadata(
            String blueprintId,
            String name,
            String format,
            int sizeX,
            int sizeY,
            int sizeZ,
            int blockCount,
            int paletteSize,
            List<String> tags,
            String author,
            String createdAt,
            String contentHash
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("blueprint_id", blueprintId);
            map.put("name", name);
            map.put("format", format);
            map.put("dimensions", Map.of("x", sizeX, "y", sizeY, "z", sizeZ));
            map.put("block_count", blockCount);
            map.put("palette_size", paletteSize);
            map.put("tags", tags);
            map.put("author", author);
            map.put("created_at", createdAt);
            map.put("content_hash", contentHash);
            return map;
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Blueprint other)) return false;
        return Objects.equals(blueprintId, other.blueprintId)
                && Objects.equals(contentHash, other.contentHash);
    }

    @Override
    public int hashCode() {
        return Objects.hash(blueprintId, contentHash);
    }
}
