package dev.aurelia.builder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Pure-Java disk store and scanner for {@code config/aurelia/schematics/}.
 * Persists compiled {@code .blueprint.json} files and uploaded {@code .nbt}/{@code .litematic}/{@code .schem}
 * schematics with strict path-traversal protection and mtime/size metadata caching.
 */
public final class BlueprintStore {

    public static final int MAX_UPLOAD_BYTES = 3 * 1024 * 1024;
    private static final System.Logger LOGGER = System.getLogger("aurelia-blueprint-store");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path schematicsDir;
    private final Map<String, CachedEntry> cache = new ConcurrentHashMap<>();

    public BlueprintStore(Path schematicsDir) {
        this.schematicsDir = schematicsDir.toAbsolutePath().normalize();
    }

    public Path directory() {
        return schematicsDir;
    }

    public void ensureDirectory() throws IOException {
        Files.createDirectories(schematicsDir);
    }

    public Blueprint saveBlueprint(Blueprint blueprint, boolean overwrite) throws IOException {
        ensureDirectory();
        String safeId = Blueprint.validateId(blueprint.blueprintId());
        Path target = resolveSafeChild(safeId + ".blueprint.json");
        if (!overwrite && Files.exists(target)) {
            throw new IllegalArgumentException("Blueprint '" + safeId + "' already exists. Pass overwrite=true to replace.");
        }

        JsonObject json = toJson(blueprint);
        writeAtomically(target, GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
        cacheEntry(target, blueprint);
        return blueprint;
    }

    public Blueprint saveUploadedSchematic(
            String rawFilename,
            String explicitFormat,
            byte[] content,
            boolean overwrite,
            int maxBlocks
    ) throws IOException {
        ensureDirectory();
        if (rawFilename == null || rawFilename.isBlank()) {
            throw new IllegalArgumentException("filename must not be blank");
        }
        String sanitizedFilename = sanitizeFilename(rawFilename);
        String format = detectFormat(sanitizedFilename, explicitFormat);
        if (Blueprint.FORMAT_BLUEPRINT.equals(format)) {
            String jsonText = new String(content, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(jsonText).getAsJsonObject();
            if (!obj.has("blueprint_id")) {
                obj.addProperty("blueprint_id", Blueprint.sanitizeSlug(sanitizedFilename));
            }
            Blueprint bp = BlueprintPrimitiveCompiler.compile(obj, null, maxBlocks);
            return saveBlueprint(bp, overwrite);
        }

        if (content.length == 0 || content.length > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("Schematic byte size must be between 1 and " + MAX_UPLOAD_BYTES);
        }
        String id = Blueprint.sanitizeSlug(sanitizedFilename);
        String ext = "." + format;
        Path target = resolveSafeChild(id + ext);
        if (!overwrite && Files.exists(target)) {
            throw new IllegalArgumentException("Schematic '" + id + "' already exists. Pass overwrite=true to replace.");
        }

        // Parse and validate strictly before persisting to disk
        Blueprint parsed = SchematicParser.parse(id, id, format, content, maxBlocks);
        writeAtomically(target, content);
        cacheEntry(target, parsed);
        return parsed;
    }

    public Optional<Blueprint> load(String rawId, int maxBlocks) throws IOException {
        ensureDirectory();
        String id = Blueprint.validateId(rawId);
        Path candidate = findFileById(id);
        if (candidate == null || !Files.isRegularFile(candidate)) {
            return Optional.empty();
        }
        return Optional.of(loadFile(candidate, maxBlocks));
    }

    public List<BlueprintSummary> list(String formatFilter, String queryFilter, boolean includePalette, int maxBlocks)
            throws IOException {
        ensureDirectory();
        String normFormat = (formatFilter == null || formatFilter.isBlank())
                ? null
                : Blueprint.normalizeFormat(formatFilter);
        String normQuery = (queryFilter == null || queryFilter.isBlank())
                ? null
                : queryFilter.trim().toLowerCase(Locale.ROOT);

        List<Path> files;
        try (Stream<Path> stream = Files.list(schematicsDir)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(BlueprintStore::isSupportedFile)
                    .sorted()
                    .toList();
        }

        List<BlueprintSummary> results = new ArrayList<>();
        for (Path file : files) {
            try {
                Blueprint bp = loadFile(file, maxBlocks);
                if (normFormat != null && !bp.format().equals(normFormat)) {
                    continue;
                }
                if (normQuery != null && !matchesQuery(bp, normQuery)) {
                    continue;
                }
                results.add(new BlueprintSummary(
                        bp.metadata(),
                        file.getFileName().toString(),
                        includePalette ? bp.palette() : null
                ));
            } catch (Exception e) {
                LOGGER.log(System.Logger.Level.WARNING, "Skipping unreadable schematic file {0}: {1}",
                        file.getFileName(), e.getMessage());
            }
        }
        results.sort(Comparator.comparing(s -> s.metadata().blueprintId()));
        return results;
    }

    private Blueprint loadFile(Path file, int maxBlocks) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
        long mtime = attrs.lastModifiedTime().toMillis();
        long size = attrs.size();
        String key = file.getFileName().toString();
        CachedEntry cached = cache.get(key);
        if (cached != null && cached.mtimeMillis == mtime && cached.size == size) {
            return cached.blueprint;
        }

        String lower = key.toLowerCase(Locale.ROOT);
        Blueprint bp;
        if (lower.endsWith(".blueprint.json") || lower.endsWith(".json")) {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
            bp = fromJson(obj, Blueprint.sanitizeSlug(key));
        } else {
            String format = detectFormat(key, null);
            String id = Blueprint.sanitizeSlug(key);
            byte[] bytes = Files.readAllBytes(file);
            bp = SchematicParser.parse(id, id, format, bytes, maxBlocks);
        }
        cache.put(key, new CachedEntry(mtime, size, bp));
        return bp;
    }

    private void cacheEntry(Path file, Blueprint bp) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
            cache.put(file.getFileName().toString(), new CachedEntry(attrs.lastModifiedTime().toMillis(), attrs.size(), bp));
        } catch (IOException ignored) {
        }
    }

    private Path findFileById(String id) {
        String[] exts = {".blueprint.json", ".litematic", ".schem", ".nbt", ".json"};
        for (String ext : exts) {
            Path p = resolveSafeChild(id + ext);
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    public Path resolveSafeChild(String filename) {
        if (filename == null || filename.isBlank()) {
            throw new IllegalArgumentException("Filename must not be blank");
        }
        if (filename.contains("..") || filename.contains("/") || filename.contains("\\") || filename.contains(":")) {
            throw new IllegalArgumentException("Path traversal or invalid characters in filename: " + filename);
        }
        Path resolved = schematicsDir.resolve(filename).normalize();
        if (!resolved.startsWith(schematicsDir) || !resolved.getParent().equals(schematicsDir)) {
            throw new IllegalArgumentException("Resolved path escapes schematics directory: " + filename);
        }
        return resolved;
    }

    public static String sanitizeFilename(String rawFilename) {
        if (rawFilename == null || rawFilename.isBlank()) {
            throw new IllegalArgumentException("filename must not be blank");
        }
        String trimmed = rawFilename.trim();
        if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\") || trimmed.startsWith(".")) {
            throw new IllegalArgumentException("Invalid filename (path traversal rejected): " + rawFilename);
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    private static String detectFormat(String filename, String explicitFormat) {
        if (explicitFormat != null && !explicitFormat.isBlank()) {
            return Blueprint.normalizeFormat(explicitFormat);
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".litematic")) return Blueprint.FORMAT_LITEMATIC;
        if (lower.endsWith(".schem") || lower.endsWith(".schematic")) return Blueprint.FORMAT_SCHEM;
        if (lower.endsWith(".nbt")) return Blueprint.FORMAT_NBT;
        if (lower.endsWith(".blueprint.json") || lower.endsWith(".json")) return Blueprint.FORMAT_BLUEPRINT;
        throw new IllegalArgumentException("Cannot infer format from filename '" + filename + "'. Specify format explicitly.");
    }

    private static boolean isSupportedFile(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".blueprint.json")
                || name.endsWith(".json")
                || name.endsWith(".litematic")
                || name.endsWith(".schem")
                || name.endsWith(".nbt");
    }

    private static boolean matchesQuery(Blueprint bp, String q) {
        if (bp.blueprintId().contains(q) || bp.name().toLowerCase(Locale.ROOT).contains(q)) {
            return true;
        }
        for (String tag : bp.tags()) {
            if (tag.contains(q)) {
                return true;
            }
        }
        return false;
    }

    private static JsonObject toJson(Blueprint bp) {
        JsonObject root = new JsonObject();
        root.addProperty("blueprint_id", bp.blueprintId());
        root.addProperty("name", bp.name());
        root.addProperty("format", bp.format());
        root.addProperty("author", bp.author());
        root.addProperty("created_at", bp.createdAt());
        root.addProperty("content_hash", bp.contentHash());

        JsonObject dims = new JsonObject();
        dims.addProperty("x", bp.sizeX());
        dims.addProperty("y", bp.sizeY());
        dims.addProperty("z", bp.sizeZ());
        root.add("dimensions", dims);

        JsonArray tags = new JsonArray();
        for (String t : bp.tags()) {
            tags.add(t);
        }
        root.add("tags", tags);

        JsonArray palette = new JsonArray();
        for (String p : bp.palette()) {
            palette.add(p);
        }
        root.add("palette", palette);

        // Compact tuple array [x, y, z, paletteIndex] for fast storage/reload
        JsonArray blocks = new JsonArray();
        for (Blueprint.BlueprintBlock b : bp.blocks()) {
            JsonArray tuple = new JsonArray();
            tuple.add(b.x());
            tuple.add(b.y());
            tuple.add(b.z());
            tuple.add(b.paletteIndex());
            blocks.add(tuple);
        }
        root.add("blocks", blocks);
        return root;
    }

    private static Blueprint fromJson(JsonObject root, String fallbackId) {
        String id = root.has("blueprint_id") ? root.get("blueprint_id").getAsString() : fallbackId;
        String name = root.has("name") ? root.get("name").getAsString() : id;
        String format = root.has("format") ? root.get("format").getAsString() : Blueprint.FORMAT_BLUEPRINT;
        String author = root.has("author") ? root.get("author").getAsString() : "muse";
        String createdAt = root.has("created_at") ? root.get("created_at").getAsString() : Instant.now().toString();
        String hash = root.has("content_hash") ? root.get("content_hash").getAsString() : null;

        List<String> tags = new ArrayList<>();
        if (root.has("tags") && root.get("tags").isJsonArray()) {
            for (JsonElement e : root.getAsJsonArray("tags")) {
                tags.add(e.getAsString());
            }
        }

        if (root.has("primitives") && root.get("primitives").isJsonArray()) {
            return BlueprintPrimitiveCompiler.compile(root, null, Blueprint.DEFAULT_MAX_BLOCKS);
        }

        JsonObject dims = root.getAsJsonObject("dimensions");
        int sx = dims != null ? dims.get("x").getAsInt() : 0;
        int sy = dims != null ? dims.get("y").getAsInt() : 0;
        int sz = dims != null ? dims.get("z").getAsInt() : 0;

        List<String> palette = new ArrayList<>();
        if (root.has("palette") && root.get("palette").isJsonArray()) {
            for (JsonElement e : root.getAsJsonArray("palette")) {
                palette.add(e.getAsString());
            }
        }

        List<Blueprint.BlueprintBlock> blocks = new ArrayList<>();
        if (root.has("blocks") && root.get("blocks").isJsonArray()) {
            for (JsonElement e : root.getAsJsonArray("blocks")) {
                if (e.isJsonArray()) {
                    JsonArray arr = e.getAsJsonArray();
                    blocks.add(new Blueprint.BlueprintBlock(
                            arr.get(0).getAsInt(), arr.get(1).getAsInt(), arr.get(2).getAsInt(), arr.get(3).getAsInt()
                    ));
                } else if (e.isJsonObject()) {
                    JsonObject obj = e.getAsJsonObject();
                    blocks.add(new Blueprint.BlueprintBlock(
                            obj.get("x").getAsInt(), obj.get("y").getAsInt(), obj.get("z").getAsInt(),
                            obj.has("palette_index") ? obj.get("palette_index").getAsInt() : obj.get("p").getAsInt()
                    ));
                }
            }
        }
        return new Blueprint(id, name, format, sx, sy, sz, palette, blocks, tags, author, createdAt, hash);
    }

    private static void writeAtomically(Path target, byte[] bytes) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private record CachedEntry(long mtimeMillis, long size, Blueprint blueprint) {
    }

    public record BlueprintSummary(Blueprint.BlueprintMetadata metadata, String filename, List<String> palette) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(metadata.toMap());
            map.put("filename", filename);
            if (palette != null) {
                map.put("palette", palette);
            }
            return map;
        }
    }
}
