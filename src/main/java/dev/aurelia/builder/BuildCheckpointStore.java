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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Pure-Java atomic per-world build checkpoint store persisted to
 * {@code <world>/data/aurelia_build_checkpoints.json}.
 * Survives crashes/restarts and tracks exact placed-block bitmasks for deduplicated resuming.
 */
public final class BuildCheckpointStore {

    public static final String FILE_NAME = "aurelia_build_checkpoints.json";
    public static final int MAX_CHECKPOINTS = 32;

    public static final String STATUS_IN_PROGRESS = "in_progress";
    public static final String STATUS_PAUSED = "paused";
    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_CANCELLED = "cancelled";

    private static final System.Logger LOGGER = System.getLogger("aurelia-build-checkpoints");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path filePath;
    private final Map<String, BuildCheckpoint> checkpoints = new LinkedHashMap<>();

    public BuildCheckpointStore(Path filePath) {
        this.filePath = filePath.toAbsolutePath().normalize();
    }

    public Path filePath() {
        return filePath;
    }

    public synchronized void load() {
        checkpoints.clear();
        if (!Files.exists(filePath)) {
            return;
        }
        try {
            String raw = Files.readString(filePath, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
            JsonArray arr = root.getAsJsonArray("checkpoints");
            if (arr == null) {
                return;
            }
            for (JsonElement elem : arr) {
                if (elem.isJsonObject()) {
                    BuildCheckpoint cp = fromJson(elem.getAsJsonObject());
                    checkpoints.put(cp.buildId(), cp);
                }
            }
        } catch (Exception e) {
            LOGGER.log(System.Logger.Level.WARNING, "Corrupt build checkpoints file; backing up and resetting: {0}", e.getMessage());
            backupCorruptFile();
        }
    }

    public synchronized void upsertAndSave(BuildCheckpoint checkpoint) {
        checkpoints.put(checkpoint.buildId(), checkpoint);
        trimToMax();
        save();
    }

    public synchronized Optional<BuildCheckpoint> get(String buildId) {
        if (buildId == null || buildId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(checkpoints.get(buildId.trim()));
    }

    public synchronized Optional<BuildCheckpoint> latestActive() {
        return checkpoints.values().stream()
                .filter(cp -> STATUS_IN_PROGRESS.equals(cp.status()) || STATUS_PAUSED.equals(cp.status()))
                .max(Comparator.comparing(BuildCheckpoint::updatedAt));
    }

    public synchronized List<BuildCheckpoint> listAll() {
        List<BuildCheckpoint> list = new ArrayList<>(checkpoints.values());
        list.sort(Comparator.comparing(BuildCheckpoint::updatedAt).reversed());
        return List.copyOf(list);
    }

    public synchronized void save() {
        try {
            Files.createDirectories(filePath.getParent());
            JsonObject root = new JsonObject();
            root.addProperty("schema_version", 1);
            root.addProperty("updated_at", Instant.now().toString());
            JsonArray arr = new JsonArray();
            for (BuildCheckpoint cp : listAll()) {
                arr.add(toJson(cp));
            }
            root.add("checkpoints", arr);

            Path tmp = filePath.resolveSibling(filePath.getFileName().toString() + ".tmp");
            Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, filePath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.ERROR, "Failed to persist build checkpoints to {0}: {1}", filePath, e.getMessage());
        }
    }

    private void trimToMax() {
        if (checkpoints.size() <= MAX_CHECKPOINTS) {
            return;
        }
        List<BuildCheckpoint> sorted = listAll();
        // Keep active/paused entries preferentially while removing oldest terminal records
        List<String> toRemove = new ArrayList<>();
        for (int i = sorted.size() - 1; i >= 0 && (checkpoints.size() - toRemove.size()) > MAX_CHECKPOINTS; i--) {
            BuildCheckpoint cp = sorted.get(i);
            if (!STATUS_IN_PROGRESS.equals(cp.status()) && !STATUS_PAUSED.equals(cp.status())) {
                toRemove.add(cp.buildId());
            }
        }
        for (int i = sorted.size() - 1; i >= 0 && (checkpoints.size() - toRemove.size()) > MAX_CHECKPOINTS; i--) {
            String id = sorted.get(i).buildId();
            if (!toRemove.contains(id)) {
                toRemove.add(id);
            }
        }
        for (String id : toRemove) {
            checkpoints.remove(id);
        }
    }

    private void backupCorruptFile() {
        try {
            Path backup = filePath.resolveSibling(FILE_NAME + ".corrupt-" + System.currentTimeMillis());
            Files.move(filePath, backup, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
        }
    }

    public static byte[] newBitmask(int totalBlocks) {
        return new byte[(Math.max(0, totalBlocks) + 7) / 8];
    }

    public static boolean isBitSet(byte[] bitmask, int index) {
        int byteIdx = index >>> 3;
        if (bitmask == null || byteIdx < 0 || byteIdx >= bitmask.length) {
            return false;
        }
        return (bitmask[byteIdx] & (1 << (index & 7))) != 0;
    }

    public static void setBit(byte[] bitmask, int index) {
        int byteIdx = index >>> 3;
        if (bitmask == null || byteIdx < 0 || byteIdx >= bitmask.length) {
            return;
        }
        bitmask[byteIdx] |= (byte) (1 << (index & 7));
    }

    public static void clearBit(byte[] bitmask, int index) {
        int byteIdx = index >>> 3;
        if (bitmask == null || byteIdx < 0 || byteIdx >= bitmask.length) {
            return;
        }
        bitmask[byteIdx] &= (byte) ~(1 << (index & 7));
    }

    public static String encodeBitmask(byte[] bitmask) {
        return Base64.getEncoder().encodeToString(bitmask == null ? new byte[0] : bitmask);
    }

    public static byte[] decodeBitmask(String base64, int totalBlocks) {
        byte[] expected = newBitmask(totalBlocks);
        if (base64 == null || base64.isBlank()) {
            return expected;
        }
        byte[] decoded = Base64.getDecoder().decode(base64);
        System.arraycopy(decoded, 0, expected, 0, Math.min(decoded.length, expected.length));
        return expected;
    }

    private static JsonObject toJson(BuildCheckpoint cp) {
        JsonObject o = new JsonObject();
        o.addProperty("build_id", cp.buildId());
        o.addProperty("blueprint_id", cp.blueprintId());
        o.addProperty("content_hash", cp.contentHash());
        o.addProperty("dimension", cp.dimension());
        o.addProperty("origin_x", cp.originX());
        o.addProperty("origin_y", cp.originY());
        o.addProperty("origin_z", cp.originZ());
        o.addProperty("rotation", cp.rotation());
        o.addProperty("mirror", cp.mirror());
        o.addProperty("clear_obstructions", cp.clearObstructions());
        if (cp.paletteRemap() != null && !cp.paletteRemap().isEmpty()) {
            JsonObject remap = new JsonObject();
            cp.paletteRemap().forEach(remap::addProperty);
            o.add("palette_remap", remap);
        }
        o.addProperty("status", cp.status());
        o.addProperty("total_blocks", cp.totalBlocks());
        o.addProperty("placed_count", cp.placedCount());
        o.addProperty("skipped_count", cp.skippedCount());
        o.addProperty("current_layer_y", cp.currentLayerY());
        o.addProperty("placed_bitmask_base64", cp.placedBitmaskBase64());
        o.addProperty("created_at", cp.createdAt());
        o.addProperty("updated_at", cp.updatedAt());
        if (cp.lastError() != null) {
            o.addProperty("last_error", cp.lastError());
        }
        return o;
    }

    private static BuildCheckpoint fromJson(JsonObject o) {
        Map<String, String> remap = new LinkedHashMap<>();
        if (o.has("palette_remap") && o.get("palette_remap").isJsonObject()) {
            for (var e : o.getAsJsonObject("palette_remap").entrySet()) {
                remap.put(e.getKey(), e.getValue().getAsString());
            }
        }
        return new BuildCheckpoint(
                o.get("build_id").getAsString(),
                o.get("blueprint_id").getAsString(),
                o.has("content_hash") ? o.get("content_hash").getAsString() : "",
                o.get("dimension").getAsString(),
                o.get("origin_x").getAsInt(),
                o.get("origin_y").getAsInt(),
                o.get("origin_z").getAsInt(),
                o.has("rotation") ? o.get("rotation").getAsInt() : 0,
                o.has("mirror") ? o.get("mirror").getAsString() : "none",
                o.has("clear_obstructions") && o.get("clear_obstructions").getAsBoolean(),
                Map.copyOf(remap),
                o.get("status").getAsString(),
                o.get("total_blocks").getAsInt(),
                o.get("placed_count").getAsInt(),
                o.get("skipped_count").getAsInt(),
                o.get("current_layer_y").getAsInt(),
                o.has("placed_bitmask_base64") ? o.get("placed_bitmask_base64").getAsString() : "",
                o.get("created_at").getAsString(),
                o.get("updated_at").getAsString(),
                o.has("last_error") && !o.get("last_error").isJsonNull() ? o.get("last_error").getAsString() : null
        );
    }

    public record BuildCheckpoint(
            String buildId,
            String blueprintId,
            String contentHash,
            String dimension,
            int originX,
            int originY,
            int originZ,
            int rotation,
            String mirror,
            boolean clearObstructions,
            Map<String, String> paletteRemap,
            String status,
            int totalBlocks,
            int placedCount,
            int skippedCount,
            int currentLayerY,
            String placedBitmaskBase64,
            String createdAt,
            String updatedAt,
            String lastError
    ) {
        public Map<String, Object> toPublicMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("build_id", buildId);
            map.put("blueprint_id", blueprintId);
            map.put("dimension", dimension);
            map.put("origin", Map.of("x", originX, "y", originY, "z", originZ));
            map.put("rotation", rotation);
            map.put("mirror", mirror);
            map.put("clear_obstructions", clearObstructions);
            map.put("palette_remap", paletteRemap);
            map.put("status", status);
            map.put("total_blocks", totalBlocks);
            map.put("placed_count", placedCount);
            map.put("skipped_count", skippedCount);
            int done = placedCount + skippedCount;
            double pct = totalBlocks > 0 ? Math.round((done * 1000.0) / totalBlocks) / 10.0 : 100.0;
            map.put("progress_percent", Math.min(100.0, pct));
            map.put("current_layer_y", currentLayerY);
            map.put("created_at", createdAt);
            map.put("updated_at", updatedAt);
            if (lastError != null) {
                map.put("last_error", lastError);
            }
            return map;
        }
    }
}
