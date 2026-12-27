package dev.aurelia.memory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Per-world spatial memory store persisted atomically as JSON under
 * {@code <world>/data/aurelia_world_memory.json}.
 *
 * <p>Pure Java + Gson + {@link System.Logger} so offline unit tests run without booting Minecraft
 * or adding SLF4J to the test runtime classpath.
 */
public final class WorldMemoryStore {

    public static final String FILE_NAME = "aurelia_world_memory.json";
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_WAYPOINTS = 256;
    public static final int MAX_CHESTS = 1024;
    public static final int MAX_DEATH_HISTORY = 20;
    public static final int MAX_NOTES = 200;
    public static final int MAX_NOTE_KEY_LENGTH = 128;
    public static final int MAX_NOTE_VALUE_LENGTH = 2048;
    public static final int MAX_SKILL_STATE_ENTRIES = 256;
    public static final int MAX_SKILL_STATE_VALUE_BYTES = 16_384;
    public static final int MAX_SKILL_STATE_KEY_LENGTH = 128;
    public static final int MAX_STORAGE_TERMINALS = 64;

    private static final System.Logger LOGGER = System.getLogger("aurelia-memory");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();

    private final Path filePath;
    private BaseCenter baseCenter;
    private final Map<String, Waypoint> waypoints = new LinkedHashMap<>();
    private final Map<String, ChestEntry> chests = new LinkedHashMap<>();
    private final List<DeathEntry> deathHistory = new ArrayList<>();
    private final Map<String, String> notes = new LinkedHashMap<>();
    private final Map<String, Map<String, JsonElement>> skillState = new LinkedHashMap<>();
    private final Map<String, StorageTerminalEntry> storageTerminals = new LinkedHashMap<>();
    private boolean dirty = false;

    public WorldMemoryStore(Path filePath) {
        this.filePath = Objects.requireNonNull(filePath, "filePath");
    }

    public Path filePath() {
        return filePath;
    }

    /**
     * Loads persisted spatial memory from disk if present. Backs up corrupted files cleanly and
     * starts from an empty memory state rather than crashing the server.
     */
    public synchronized void load() {
        clearInMemory();
        if (!Files.exists(filePath)) {
            return;
        }
        try {
            String raw = Files.readString(filePath, StandardCharsets.UTF_8);
            if (raw.isBlank()) {
                LOGGER.log(System.Logger.Level.WARNING, "World memory file {0} is empty; starting fresh", filePath);
                backupCorruptFile();
                return;
            }
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) {
                LOGGER.log(System.Logger.Level.WARNING, "World memory file {0} is not a JSON object; starting fresh", filePath);
                backupCorruptFile();
                return;
            }
            parseRoot(parsed.getAsJsonObject());
        } catch (IOException | JsonParseException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Failed to read world memory file " + filePath + "; starting fresh", e);
            backupCorruptFile();
            clearInMemory();
        }
    }

    /**
     * Reloads spatial memory directly from disk, discarding any unsaved in-memory state.
     */
    public synchronized void reload() {
        load();
    }

    /**
     * Persists pending changes atomically to disk when marked dirty.
     */
    public synchronized void flushIfDirty() {
        if (dirty) {
            saveNow();
        }
    }

    /**
     * Writes the complete memory snapshot atomically to disk.
     */
    public synchronized void saveNow() {
        try {
            Path parent = filePath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            JsonObject root = serializeRoot();
            String json = GSON.toJson(root) + System.lineSeparator();
            Path tmp = filePath.resolveSibling(filePath.getFileName() + ".tmp");
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, filePath, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.ERROR, "Failed to save world memory file " + filePath, e);
        }
    }

    // --- Base center ---

    public synchronized Optional<BaseCenter> baseCenter() {
        return Optional.ofNullable(baseCenter);
    }

    public synchronized BaseCenter setBaseCenter(String dimension, double x, double y, double z) {
        String dim = normalizeDimension(dimension);
        BaseCenter next = new BaseCenter(dim, round2(x), round2(y), round2(z), Instant.now().toString());
        this.baseCenter = next;
        this.dirty = true;
        saveNow();
        return next;
    }

    public synchronized boolean clearBaseCenter() {
        if (this.baseCenter == null) {
            return false;
        }
        this.baseCenter = null;
        this.dirty = true;
        saveNow();
        return true;
    }

    // --- Waypoints ---

    public synchronized List<Waypoint> listWaypoints(String dimensionFilter) {
        List<Waypoint> result = new ArrayList<>();
        for (Waypoint wp : waypoints.values()) {
            if (matchesDimension(wp.dimension(), dimensionFilter)) {
                result.add(wp);
            }
        }
        result.sort(Comparator.comparing(wp -> wp.name().toLowerCase(Locale.ROOT)));
        return List.copyOf(result);
    }

    public synchronized Optional<Waypoint> getWaypoint(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(waypoints.get(normalizeKey(name)));
    }

    public synchronized Waypoint upsertWaypoint(
            String name,
            String dimension,
            double x,
            double y,
            double z,
            String category,
            String note
    ) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Waypoint name must not be blank");
        }
        String trimmedName = name.trim();
        if (trimmedName.length() > 64) {
            throw new IllegalArgumentException("Waypoint name must be at most 64 characters");
        }
        String key = normalizeKey(trimmedName);
        if (!waypoints.containsKey(key) && waypoints.size() >= MAX_WAYPOINTS) {
            throw new IllegalArgumentException("Maximum waypoint limit reached (" + MAX_WAYPOINTS + ")");
        }
        String safeCategory = category == null || category.isBlank() ? null : truncate(category.trim(), 32);
        String safeNote = note == null || note.isBlank() ? null : truncate(note.trim(), 512);
        Waypoint wp = new Waypoint(
                trimmedName,
                normalizeDimension(dimension),
                round2(x),
                round2(y),
                round2(z),
                safeCategory,
                safeNote,
                Instant.now().toString()
        );
        waypoints.put(key, wp);
        dirty = true;
        saveNow();
        return wp;
    }

    public synchronized boolean deleteWaypoint(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        Waypoint removed = waypoints.remove(normalizeKey(name));
        if (removed != null) {
            dirty = true;
            saveNow();
            return true;
        }
        return false;
    }

    // --- Base Chest Map ---

    public static String chestKey(String dimension, int x, int y, int z) {
        return normalizeDimension(dimension) + "@" + x + "," + y + "," + z;
    }

    public synchronized List<ChestEntry> listChests(String dimensionFilter) {
        List<ChestEntry> result = new ArrayList<>();
        for (ChestEntry entry : chests.values()) {
            if (matchesDimension(entry.dimension(), dimensionFilter)) {
                result.add(entry);
            }
        }
        result.sort(Comparator.comparing(ChestEntry::key));
        return List.copyOf(result);
    }

    public synchronized Optional<ChestEntry> findChestCoveringPos(String dimension, int x, int y, int z) {
        String dim = normalizeDimension(dimension);
        String exactKey = chestKey(dim, x, y, z);
        ChestEntry direct = chests.get(exactKey);
        if (direct != null) {
            return Optional.of(direct);
        }
        for (ChestEntry entry : chests.values()) {
            if (entry.covers(dim, x, y, z)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    public synchronized ChestEntry upsertChest(ChestEntry entry) {
        ChestEntry stored = upsertChestNoSave(entry);
        saveNow();
        return stored;
    }

    /**
     * Inserts or updates a canonical chest entry without immediately flushing to disk.
     * Removes any prior entry whose primary or secondary coordinates overlap so double chests
     * that form or split are never double-counted.
     */
    public synchronized ChestEntry upsertChestNoSave(ChestEntry rawEntry) {
        Objects.requireNonNull(rawEntry, "entry");
        String dim = normalizeDimension(rawEntry.dimension());
        String key = chestKey(dim, rawEntry.x(), rawEntry.y(), rawEntry.z());

        // Remove any overlapping entries (e.g. a single chest paired into a double chest, or vice versa)
        List<String> keysToRemove = new ArrayList<>();
        for (Map.Entry<String, ChestEntry> existing : chests.entrySet()) {
            if (existing.getKey().equals(key)) {
                continue;
            }
            ChestEntry other = existing.getValue();
            if (other.covers(dim, rawEntry.x(), rawEntry.y(), rawEntry.z())
                    || (rawEntry.secondaryPos() != null
                        && other.covers(dim, rawEntry.secondaryPos().x(), rawEntry.secondaryPos().y(), rawEntry.secondaryPos().z()))) {
                keysToRemove.add(existing.getKey());
            }
        }
        for (String staleKey : keysToRemove) {
            chests.remove(staleKey);
        }

        if (!chests.containsKey(key) && chests.size() >= MAX_CHESTS) {
            evictOldestChest();
        }

        List<StoredItem> safeItems = rawEntry.items() == null ? List.of() : List.copyOf(rawEntry.items());
        ChestEntry normalized = new ChestEntry(
                key,
                dim,
                rawEntry.x(),
                rawEntry.y(),
                rawEntry.z(),
                rawEntry.secondaryPos(),
                rawEntry.blockId() == null ? "unknown" : rawEntry.blockId(),
                rawEntry.containerTitle(),
                Math.max(0, rawEntry.slotCount()),
                Math.max(0, rawEntry.usedSlots()),
                safeItems,
                rawEntry.lastUpdatedEpoch() > 0 ? rawEntry.lastUpdatedEpoch() : System.currentTimeMillis()
        );
        chests.put(key, normalized);
        dirty = true;
        return normalized;
    }

    public synchronized boolean removeChest(String dimension, int x, int y, int z) {
        boolean removed = removeChestCoveringPosNoSave(dimension, x, y, z);
        if (removed) {
            saveNow();
        }
        return removed;
    }

    public synchronized boolean removeChestCoveringPosNoSave(String dimension, int x, int y, int z) {
        String dim = normalizeDimension(dimension);
        String exactKey = chestKey(dim, x, y, z);
        if (chests.remove(exactKey) != null) {
            dirty = true;
            return true;
        }
        List<String> matching = new ArrayList<>();
        for (Map.Entry<String, ChestEntry> entry : chests.entrySet()) {
            if (entry.getValue().covers(dim, x, y, z)) {
                matching.add(entry.getKey());
            }
        }
        if (matching.isEmpty()) {
            return false;
        }
        for (String key : matching) {
            chests.remove(key);
        }
        dirty = true;
        return true;
    }

    public synchronized int pruneChests(Predicate<ChestEntry> shouldKeep) {
        Objects.requireNonNull(shouldKeep, "shouldKeep");
        int removed = 0;
        var it = chests.entrySet().iterator();
        while (it.hasNext()) {
            if (!shouldKeep.test(it.next().getValue())) {
                it.remove();
                removed++;
            }
        }
        if (removed > 0) {
            dirty = true;
            saveNow();
        }
        return removed;
    }

    // --- Death History (newest first, capped ring buffer) ---

    public synchronized DeathEntry recordDeath(String dimension, double x, double y, double z, String cause, String timestamp) {
        String safeCause = (cause == null || cause.isBlank()) ? "unknown" : cause.trim();
        String safeTimestamp = (timestamp == null || timestamp.isBlank()) ? Instant.now().toString() : timestamp.trim();
        DeathEntry entry = new DeathEntry(
                normalizeDimension(dimension),
                round2(x),
                round2(y),
                round2(z),
                safeCause,
                safeTimestamp
        );
        deathHistory.add(0, entry);
        while (deathHistory.size() > MAX_DEATH_HISTORY) {
            deathHistory.remove(deathHistory.size() - 1);
        }
        dirty = true;
        saveNow();
        return entry;
    }

    public synchronized List<DeathEntry> listDeathHistory(String dimensionFilter) {
        List<DeathEntry> result = new ArrayList<>();
        for (DeathEntry entry : deathHistory) {
            if (matchesDimension(entry.dimension(), dimensionFilter)) {
                result.add(entry);
            }
        }
        return List.copyOf(result);
    }

    public synchronized Optional<DeathEntry> latestDeath() {
        return deathHistory.isEmpty() ? Optional.empty() : Optional.of(deathHistory.get(0));
    }

    // --- Notes ---

    public synchronized Map<String, String> listNotes() {
        return Map.copyOf(notes);
    }

    public synchronized String upsertNote(String key, String value) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Note key must not be blank");
        }
        String trimmedKey = key.trim();
        if (trimmedKey.length() > MAX_NOTE_KEY_LENGTH) {
            throw new IllegalArgumentException("Note key must be at most " + MAX_NOTE_KEY_LENGTH + " characters");
        }
        if (value == null) {
            throw new IllegalArgumentException("Note value must not be null");
        }
        if (value.length() > MAX_NOTE_VALUE_LENGTH) {
            throw new IllegalArgumentException("Note value must be at most " + MAX_NOTE_VALUE_LENGTH + " characters");
        }
        if (!notes.containsKey(trimmedKey) && notes.size() >= MAX_NOTES) {
            throw new IllegalArgumentException("Maximum notes limit reached (" + MAX_NOTES + ")");
        }
        notes.put(trimmedKey, value);
        dirty = true;
        saveNow();
        return value;
    }

    public synchronized boolean deleteNote(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String removed = notes.remove(key.trim());
        if (removed != null) {
            dirty = true;
            saveNow();
            return true;
        }
        return false;
    }

    // --- Per-world Skill State (scoped by skill_id -> key -> JSON value) ---

    public synchronized Optional<JsonElement> getSkillState(String skillId, String key) {
        if (skillId == null || skillId.isBlank() || key == null || key.isBlank()) {
            return Optional.empty();
        }
        Map<String, JsonElement> scope = skillState.get(normalizeKey(skillId));
        if (scope == null) {
            return Optional.empty();
        }
        JsonElement val = scope.get(key.trim());
        return val == null || val.isJsonNull() ? Optional.empty() : Optional.of(val.deepCopy());
    }

    public synchronized void setSkillState(String skillId, String key, JsonElement value) {
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("skill_id must not be blank");
        }
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("skill_state key must not be blank");
        }
        String normSkill = normalizeKey(skillId);
        String trimmedKey = key.trim();
        if (normSkill.length() > 64) {
            throw new IllegalArgumentException("skill_id must be at most 64 characters");
        }
        if (trimmedKey.length() > MAX_SKILL_STATE_KEY_LENGTH) {
            throw new IllegalArgumentException("skill_state key must be at most " + MAX_SKILL_STATE_KEY_LENGTH + " characters");
        }
        if (value == null || value.isJsonNull()) {
            clearSkillState(normSkill, trimmedKey);
            return;
        }
        byte[] encoded = GSON.toJson(value).getBytes(StandardCharsets.UTF_8);
        if (encoded.length > MAX_SKILL_STATE_VALUE_BYTES) {
            throw new IllegalArgumentException("skill_state value exceeds maximum size of " + MAX_SKILL_STATE_VALUE_BYTES + " bytes");
        }

        Map<String, JsonElement> scope = skillState.get(normSkill);
        boolean alreadyExists = scope != null && scope.containsKey(trimmedKey);
        if (!alreadyExists && totalSkillStateEntries() >= MAX_SKILL_STATE_ENTRIES) {
            throw new IllegalArgumentException("Maximum skill_state entries limit reached (" + MAX_SKILL_STATE_ENTRIES + ")");
        }
        skillState.computeIfAbsent(normSkill, k -> new LinkedHashMap<>()).put(trimmedKey, value.deepCopy());
        dirty = true;
        saveNow();
    }

    public synchronized boolean clearSkillState(String skillId, String key) {
        if (skillId == null || skillId.isBlank()) {
            if (skillState.isEmpty()) {
                return false;
            }
            skillState.clear();
            dirty = true;
            saveNow();
            return true;
        }
        String normSkill = normalizeKey(skillId);
        Map<String, JsonElement> scope = skillState.get(normSkill);
        if (scope == null) {
            return false;
        }
        if (key == null || key.isBlank()) {
            skillState.remove(normSkill);
            dirty = true;
            saveNow();
            return true;
        }
        JsonElement removed = scope.remove(key.trim());
        if (removed != null) {
            if (scope.isEmpty()) {
                skillState.remove(normSkill);
            }
            dirty = true;
            saveNow();
            return true;
        }
        return false;
    }

    public synchronized Map<String, Map<String, Object>> listSkillState() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, JsonElement>> scope : skillState.entrySet()) {
            Map<String, Object> entries = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> kv : scope.getValue().entrySet()) {
                entries.put(kv.getKey(), jsonToPlainJava(kv.getValue()));
            }
            out.put(scope.getKey(), entries);
        }
        return out;
    }

    public synchronized int totalSkillStateEntries() {
        int count = 0;
        for (Map<String, JsonElement> scope : skillState.values()) {
            count += scope.size();
        }
        return count;
    }

    // --- Storage Network Terminals ---

    public static String storageTerminalKey(String networkType, String dimension, int x, int y, int z) {
        String normType = (networkType == null || networkType.isBlank()) ? "unknown" : networkType.trim().toLowerCase(Locale.ROOT);
        return normType + ":" + normalizeDimension(dimension) + "@" + x + "," + y + "," + z;
    }

    public synchronized StorageTerminalEntry upsertStorageTerminal(
            String networkType,
            String dimension,
            int x,
            int y,
            int z,
            String blockId,
            String label
    ) {
        if (networkType == null || networkType.isBlank()) {
            throw new IllegalArgumentException("networkType must not be blank");
        }
        String normType = networkType.trim().toLowerCase(Locale.ROOT);
        String normDim = normalizeDimension(dimension);
        String key = storageTerminalKey(normType, normDim, x, y, z);
        if (!storageTerminals.containsKey(key) && storageTerminals.size() >= MAX_STORAGE_TERMINALS) {
            evictOldestStorageTerminal();
        }
        String safeBlockId = (blockId == null || blockId.isBlank()) ? "unknown" : truncate(blockId.trim(), 128);
        String safeLabel = (label == null || label.isBlank()) ? null : truncate(label.trim(), 128);
        StorageTerminalEntry entry = new StorageTerminalEntry(
                normType,
                normDim,
                x,
                y,
                z,
                safeBlockId,
                safeLabel,
                Instant.now().toString()
        );
        storageTerminals.put(key, entry);
        dirty = true;
        saveNow();
        return entry;
    }

    public synchronized boolean removeStorageTerminal(String networkType, String dimension, int x, int y, int z) {
        String key = storageTerminalKey(networkType, dimension, x, y, z);
        if (storageTerminals.remove(key) != null) {
            dirty = true;
            saveNow();
            return true;
        }
        return false;
    }

    public synchronized List<StorageTerminalEntry> listStorageTerminals(String networkTypeFilter, String dimensionFilter) {
        String normType = (networkTypeFilter == null || networkTypeFilter.isBlank())
                ? null
                : networkTypeFilter.trim().toLowerCase(Locale.ROOT);
        List<StorageTerminalEntry> result = new ArrayList<>();
        for (StorageTerminalEntry entry : storageTerminals.values()) {
            if (normType != null && !entry.networkType().equals(normType)) {
                continue;
            }
            if (!matchesDimension(entry.dimension(), dimensionFilter)) {
                continue;
            }
            result.add(entry);
        }
        result.sort(Comparator
                .comparing(StorageTerminalEntry::networkType)
                .thenComparing(StorageTerminalEntry::dimension)
                .thenComparingInt(StorageTerminalEntry::x)
                .thenComparingInt(StorageTerminalEntry::y)
                .thenComparingInt(StorageTerminalEntry::z));
        return List.copyOf(result);
    }

    public synchronized List<StorageTerminalEntry> listStorageTerminalsSortedByDistance(
            String networkTypeFilter,
            String dimension,
            double originX,
            double originY,
            double originZ
    ) {
        List<StorageTerminalEntry> filtered = new ArrayList<>(listStorageTerminals(networkTypeFilter, dimension));
        filtered.sort(Comparator.comparingDouble(e -> {
            double dx = (e.x() + 0.5) - originX;
            double dy = (e.y() + 0.5) - originY;
            double dz = (e.z() + 0.5) - originZ;
            return dx * dx + dy * dy + dz * dz;
        }));
        return List.copyOf(filtered);
    }

    // --- Wire response serialization ---

    public synchronized Map<String, Object> toResponseMap(String sectionFilter, String dimensionFilter) {
        String section = (sectionFilter == null || sectionFilter.isBlank())
                ? "all"
                : sectionFilter.trim().toLowerCase(Locale.ROOT);
        String dim = (dimensionFilter == null || dimensionFilter.isBlank())
                ? null
                : normalizeDimension(dimensionFilter);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", true);
        root.put("version", SCHEMA_VERSION);
        root.put("section", section);
        if (dim != null) {
            root.put("dimension", dim);
        }

        boolean all = "all".equals(section);
        if (all || "base_center".equals(section)) {
            BaseCenter bc = (baseCenter != null && matchesDimension(baseCenter.dimension(), dim)) ? baseCenter : null;
            root.put("base_center", bc != null ? baseCenterToMap(bc) : null);
        }
        if (all || "waypoints".equals(section)) {
            List<Map<String, Object>> wpList = new ArrayList<>();
            for (Waypoint wp : listWaypoints(dim)) {
                wpList.add(waypointToMap(wp));
            }
            root.put("waypoints", wpList);
        }
        if (all || "chests".equals(section)) {
            List<Map<String, Object>> chestList = new ArrayList<>();
            for (ChestEntry c : listChests(dim)) {
                chestList.add(chestToMap(c));
            }
            root.put("chests", chestList);
        }
        if (all || "death_history".equals(section)) {
            List<Map<String, Object>> deaths = new ArrayList<>();
            for (DeathEntry d : listDeathHistory(dim)) {
                deaths.add(deathToMap(d));
            }
            root.put("death_history", deaths);
        }
        if (all || "notes".equals(section)) {
            root.put("notes", new LinkedHashMap<>(notes));
        }
        if (all || "skill_state".equals(section)) {
            root.put("skill_state", listSkillState());
        }
        if (all || "storage_terminals".equals(section)) {
            List<Map<String, Object>> terminals = new ArrayList<>();
            for (StorageTerminalEntry t : listStorageTerminals(null, dim)) {
                terminals.add(storageTerminalToMap(t));
            }
            root.put("storage_terminals", terminals);
        }

        return root;
    }

    // --- Serialization helpers ---

    private JsonObject serializeRoot() {
        JsonObject root = new JsonObject();
        root.addProperty("version", SCHEMA_VERSION);
        root.add("base_center", baseCenter != null ? GSON.toJsonTree(baseCenterToMap(baseCenter)) : null);

        JsonArray wpArray = new JsonArray();
        for (Waypoint wp : waypoints.values()) {
            wpArray.add(GSON.toJsonTree(waypointToMap(wp)));
        }
        root.add("waypoints", wpArray);

        JsonArray chestArray = new JsonArray();
        for (ChestEntry c : chests.values()) {
            chestArray.add(GSON.toJsonTree(chestToMap(c)));
        }
        root.add("chests", chestArray);

        JsonArray deathArray = new JsonArray();
        for (DeathEntry d : deathHistory) {
            deathArray.add(GSON.toJsonTree(deathToMap(d)));
        }
        root.add("death_history", deathArray);

        JsonObject notesObj = new JsonObject();
        for (Map.Entry<String, String> entry : notes.entrySet()) {
            notesObj.addProperty(entry.getKey(), entry.getValue());
        }
        root.add("notes", notesObj);

        JsonObject skillStateObj = new JsonObject();
        for (Map.Entry<String, Map<String, JsonElement>> scope : skillState.entrySet()) {
            JsonObject scopeObj = new JsonObject();
            for (Map.Entry<String, JsonElement> kv : scope.getValue().entrySet()) {
                scopeObj.add(kv.getKey(), kv.getValue().deepCopy());
            }
            skillStateObj.add(scope.getKey(), scopeObj);
        }
        root.add("skill_state", skillStateObj);

        JsonArray terminalArray = new JsonArray();
        for (StorageTerminalEntry t : storageTerminals.values()) {
            terminalArray.add(GSON.toJsonTree(storageTerminalToMap(t)));
        }
        root.add("storage_terminals", terminalArray);
        return root;
    }

    private void parseRoot(JsonObject root) {
        if (root.has("base_center") && root.get("base_center").isJsonObject()) {
            JsonObject bc = root.getAsJsonObject("base_center");
            String dim = getString(bc, "dimension");
            Double x = getDouble(bc, "x");
            Double y = getDouble(bc, "y");
            Double z = getDouble(bc, "z");
            if (dim != null && x != null && y != null && z != null) {
                baseCenter = new BaseCenter(
                        normalizeDimension(dim),
                        x,
                        y,
                        z,
                        getStringOrDefault(bc, "updated_at", "")
                );
            }
        }

        if (root.has("waypoints") && root.get("waypoints").isJsonArray()) {
            for (JsonElement elem : root.getAsJsonArray("waypoints")) {
                if (!elem.isJsonObject()) {
                    continue;
                }
                JsonObject obj = elem.getAsJsonObject();
                String name = getString(obj, "name");
                String dim = getString(obj, "dimension");
                Double x = getDouble(obj, "x");
                Double y = getDouble(obj, "y");
                Double z = getDouble(obj, "z");
                if (name == null || name.isBlank() || dim == null || x == null || y == null || z == null) {
                    continue;
                }
                if (waypoints.size() >= MAX_WAYPOINTS) {
                    break;
                }
                waypoints.put(normalizeKey(name), new Waypoint(
                        name.trim(),
                        normalizeDimension(dim),
                        x,
                        y,
                        z,
                        getString(obj, "category"),
                        getString(obj, "note"),
                        getStringOrDefault(obj, "updated_at", "")
                ));
            }
        }

        if (root.has("chests") && root.get("chests").isJsonArray()) {
            for (JsonElement elem : root.getAsJsonArray("chests")) {
                if (!elem.isJsonObject()) {
                    continue;
                }
                JsonObject obj = elem.getAsJsonObject();
                String dim = getString(obj, "dimension");
                Integer x = getInt(obj, "x");
                Integer y = getInt(obj, "y");
                Integer z = getInt(obj, "z");
                if (dim == null || x == null || y == null || z == null) {
                    continue;
                }
                BlockCoord secondary = null;
                if (obj.has("secondary_pos") && obj.get("secondary_pos").isJsonObject()) {
                    JsonObject sec = obj.getAsJsonObject("secondary_pos");
                    Integer sx = getInt(sec, "x");
                    Integer sy = getInt(sec, "y");
                    Integer sz = getInt(sec, "z");
                    if (sx != null && sy != null && sz != null) {
                        secondary = new BlockCoord(sx, sy, sz);
                    }
                }
                List<StoredItem> items = new ArrayList<>();
                if (obj.has("items") && obj.get("items").isJsonArray()) {
                    for (JsonElement itemEl : obj.getAsJsonArray("items")) {
                        if (!itemEl.isJsonObject()) {
                            continue;
                        }
                        JsonObject io = itemEl.getAsJsonObject();
                        String id = getString(io, "id");
                        Integer count = getInt(io, "count");
                        if (id == null || count == null || count <= 0) {
                            continue;
                        }
                        List<String> tags = new ArrayList<>();
                        if (io.has("tags") && io.get("tags").isJsonArray()) {
                            for (JsonElement tagEl : io.getAsJsonArray("tags")) {
                                if (tagEl.isJsonPrimitive() && tagEl.getAsJsonPrimitive().isString()) {
                                    tags.add(tagEl.getAsString());
                                }
                            }
                        }
                        items.add(new StoredItem(id, count, getStringOrDefault(io, "display_name", id), List.copyOf(tags)));
                    }
                }
                String normDim = normalizeDimension(dim);
                String key = chestKey(normDim, x, y, z);
                long updatedEpoch = getLong(obj, "last_updated_epoch") != null ? getLong(obj, "last_updated_epoch") : 0L;
                chests.put(key, new ChestEntry(
                        key,
                        normDim,
                        x,
                        y,
                        z,
                        secondary,
                        getStringOrDefault(obj, "block_id", "unknown"),
                        getString(obj, "container_title"),
                        getInt(obj, "slot_count") != null ? getInt(obj, "slot_count") : 0,
                        getInt(obj, "used_slots") != null ? getInt(obj, "used_slots") : 0,
                        List.copyOf(items),
                        updatedEpoch
                ));
            }
        }

        if (root.has("death_history") && root.get("death_history").isJsonArray()) {
            for (JsonElement elem : root.getAsJsonArray("death_history")) {
                if (!elem.isJsonObject() || deathHistory.size() >= MAX_DEATH_HISTORY) {
                    continue;
                }
                JsonObject obj = elem.getAsJsonObject();
                String dim = getString(obj, "dimension");
                Double x = getDouble(obj, "x");
                Double y = getDouble(obj, "y");
                Double z = getDouble(obj, "z");
                if (dim == null || x == null || y == null || z == null) {
                    continue;
                }
                deathHistory.add(new DeathEntry(
                        normalizeDimension(dim),
                        x,
                        y,
                        z,
                        getStringOrDefault(obj, "cause", "unknown"),
                        getStringOrDefault(obj, "timestamp", "")
                ));
            }
        }

        if (root.has("notes") && root.get("notes").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("notes").entrySet()) {
                if (notes.size() >= MAX_NOTES) {
                    break;
                }
                if (entry.getValue().isJsonPrimitive() && entry.getValue().getAsJsonPrimitive().isString()) {
                    notes.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        }

        if (root.has("skill_state") && root.get("skill_state").isJsonObject()) {
            int total = 0;
            for (Map.Entry<String, JsonElement> scopeEntry : root.getAsJsonObject("skill_state").entrySet()) {
                if (total >= MAX_SKILL_STATE_ENTRIES) {
                    break;
                }
                if (!scopeEntry.getValue().isJsonObject()) {
                    continue;
                }
                String normSkill = normalizeKey(scopeEntry.getKey());
                Map<String, JsonElement> scopeMap = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> kv : scopeEntry.getValue().getAsJsonObject().entrySet()) {
                    if (total >= MAX_SKILL_STATE_ENTRIES) {
                        break;
                    }
                    if (kv.getValue() == null || kv.getValue().isJsonNull()) {
                        continue;
                    }
                    byte[] encoded = GSON.toJson(kv.getValue()).getBytes(StandardCharsets.UTF_8);
                    if (encoded.length <= MAX_SKILL_STATE_VALUE_BYTES) {
                        scopeMap.put(kv.getKey(), kv.getValue().deepCopy());
                        total++;
                    }
                }
                if (!scopeMap.isEmpty()) {
                    skillState.put(normSkill, scopeMap);
                }
            }
        }

        if (root.has("storage_terminals") && root.get("storage_terminals").isJsonArray()) {
            for (JsonElement elem : root.getAsJsonArray("storage_terminals")) {
                if (!elem.isJsonObject() || storageTerminals.size() >= MAX_STORAGE_TERMINALS) {
                    continue;
                }
                JsonObject obj = elem.getAsJsonObject();
                String networkType = getString(obj, "network_type");
                String dim = getString(obj, "dimension");
                Integer x = getInt(obj, "x");
                Integer y = getInt(obj, "y");
                Integer z = getInt(obj, "z");
                if (networkType == null || networkType.isBlank() || dim == null || x == null || y == null || z == null) {
                    continue;
                }
                String normType = networkType.trim().toLowerCase(Locale.ROOT);
                String normDim = normalizeDimension(dim);
                String key = storageTerminalKey(normType, normDim, x, y, z);
                storageTerminals.put(key, new StorageTerminalEntry(
                        normType,
                        normDim,
                        x,
                        y,
                        z,
                        getStringOrDefault(obj, "block_id", "unknown"),
                        getString(obj, "label"),
                        getStringOrDefault(obj, "updated_at", "")
                ));
            }
        }
    }

    private void evictOldestStorageTerminal() {
        String oldestKey = null;
        String oldestUpdatedAt = null;
        for (Map.Entry<String, StorageTerminalEntry> entry : storageTerminals.entrySet()) {
            String ts = entry.getValue().updatedAt() == null ? "" : entry.getValue().updatedAt();
            if (oldestKey == null || ts.compareTo(oldestUpdatedAt) < 0) {
                oldestKey = entry.getKey();
                oldestUpdatedAt = ts;
            }
        }
        if (oldestKey != null) {
            storageTerminals.remove(oldestKey);
        }
    }

    private void evictOldestChest() {
        String oldestKey = null;
        long oldestEpoch = Long.MAX_VALUE;
        for (Map.Entry<String, ChestEntry> entry : chests.entrySet()) {
            if (entry.getValue().lastUpdatedEpoch() < oldestEpoch) {
                oldestEpoch = entry.getValue().lastUpdatedEpoch();
                oldestKey = entry.getKey();
            }
        }
        if (oldestKey != null) {
            chests.remove(oldestKey);
        }
    }

    private void clearInMemory() {
        baseCenter = null;
        waypoints.clear();
        chests.clear();
        deathHistory.clear();
        notes.clear();
        skillState.clear();
        storageTerminals.clear();
        dirty = false;
    }

    private static Object jsonToPlainJava(JsonElement elem) {
        if (elem == null || elem.isJsonNull()) {
            return null;
        }
        if (elem.isJsonPrimitive()) {
            var p = elem.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                double d = p.getAsDouble();
                if (Double.isFinite(d) && Math.floor(d) == d && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                    return (int) d;
                }
                if (Double.isFinite(d) && Math.floor(d) == d && d >= Long.MIN_VALUE && d <= Long.MAX_VALUE) {
                    return p.getAsLong();
                }
                return d;
            }
            return p.getAsString();
        }
        if (elem.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement child : elem.getAsJsonArray()) {
                list.add(jsonToPlainJava(child));
            }
            return list;
        }
        if (elem.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : elem.getAsJsonObject().entrySet()) {
                map.put(entry.getKey(), jsonToPlainJava(entry.getValue()));
            }
            return map;
        }
        return elem.toString();
    }

    private void backupCorruptFile() {
        try {
            Path backup = filePath.resolveSibling(filePath.getFileName() + ".corrupt");
            Files.copy(filePath, backup, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.log(System.Logger.Level.WARNING, "Backed up corrupted world memory file to {0}", backup);
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Failed to back up corrupted world memory file " + filePath, e);
        }
    }

    private static Map<String, Object> baseCenterToMap(BaseCenter bc) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("dimension", bc.dimension());
        map.put("x", bc.x());
        map.put("y", bc.y());
        map.put("z", bc.z());
        map.put("updated_at", bc.updatedAt());
        return map;
    }

    private static Map<String, Object> waypointToMap(Waypoint wp) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", wp.name());
        map.put("dimension", wp.dimension());
        map.put("x", wp.x());
        map.put("y", wp.y());
        map.put("z", wp.z());
        map.put("category", wp.category());
        map.put("note", wp.note());
        map.put("updated_at", wp.updatedAt());
        return map;
    }

    private static Map<String, Object> chestToMap(ChestEntry c) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("key", c.key());
        map.put("dimension", c.dimension());
        map.put("x", c.x());
        map.put("y", c.y());
        map.put("z", c.z());
        if (c.secondaryPos() != null) {
            Map<String, Object> sec = new LinkedHashMap<>();
            sec.put("x", c.secondaryPos().x());
            sec.put("y", c.secondaryPos().y());
            sec.put("z", c.secondaryPos().z());
            map.put("secondary_pos", sec);
        } else {
            map.put("secondary_pos", null);
        }
        map.put("block_id", c.blockId());
        map.put("container_title", c.containerTitle());
        map.put("slot_count", c.slotCount());
        map.put("used_slots", c.usedSlots());
        map.put("last_updated_epoch", c.lastUpdatedEpoch());
        List<Map<String, Object>> itemList = new ArrayList<>(c.items().size());
        for (StoredItem item : c.items()) {
            Map<String, Object> im = new LinkedHashMap<>();
            im.put("id", item.id());
            im.put("count", item.count());
            im.put("display_name", item.displayName());
            im.put("tags", item.tags());
            itemList.add(im);
        }
        map.put("items", itemList);
        return map;
    }

    private static Map<String, Object> deathToMap(DeathEntry d) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("dimension", d.dimension());
        map.put("x", d.x());
        map.put("y", d.y());
        map.put("z", d.z());
        map.put("cause", d.cause());
        map.put("timestamp", d.timestamp());
        return map;
    }

    private static Map<String, Object> storageTerminalToMap(StorageTerminalEntry t) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("network_type", t.networkType());
        map.put("dimension", t.dimension());
        map.put("x", t.x());
        map.put("y", t.y());
        map.put("z", t.z());
        map.put("block_id", t.blockId());
        map.put("label", t.label());
        map.put("updated_at", t.updatedAt());
        return map;
    }

    private static String normalizeDimension(String dimension) {
        if (dimension == null || dimension.isBlank()) {
            return "minecraft:overworld";
        }
        String trimmed = dimension.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    private static boolean matchesDimension(String entryDimension, String filter) {
        return filter == null || filter.isBlank() || entryDimension.equals(normalizeDimension(filter));
    }

    private static String normalizeKey(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String getString(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? el.getAsString() : null;
    }

    private static String getStringOrDefault(JsonObject obj, String key, String fallback) {
        String val = getString(obj, key);
        return val != null ? val : fallback;
    }

    private static Double getDouble(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        double val = el.getAsDouble();
        return Double.isFinite(val) ? val : null;
    }

    private static Integer getInt(JsonObject obj, String key) {
        Double d = getDouble(obj, key);
        if (d == null || Math.floor(d) != d || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
            return null;
        }
        return d.intValue();
    }

    private static Long getLong(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        try {
            return el.getAsLong();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public record BlockCoord(int x, int y, int z) {
    }

    public record BaseCenter(String dimension, double x, double y, double z, String updatedAt) {
    }

    public record Waypoint(
            String name,
            String dimension,
            double x,
            double y,
            double z,
            String category,
            String note,
            String updatedAt
    ) {
    }

    public record StoredItem(String id, int count, String displayName, List<String> tags) {
        public StoredItem {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    public record ChestEntry(
            String key,
            String dimension,
            int x,
            int y,
            int z,
            BlockCoord secondaryPos,
            String blockId,
            String containerTitle,
            int slotCount,
            int usedSlots,
            List<StoredItem> items,
            long lastUpdatedEpoch
    ) {
        public boolean covers(String targetDimension, int tx, int ty, int tz) {
            if (!dimension.equals(normalizeDimension(targetDimension))) {
                return false;
            }
            if (x == tx && y == ty && z == tz) {
                return true;
            }
            return secondaryPos != null && secondaryPos.x() == tx && secondaryPos.y() == ty && secondaryPos.z() == tz;
        }
    }

    public record DeathEntry(
            String dimension,
            double x,
            double y,
            double z,
            String cause,
            String timestamp
    ) {
    }

    public record StorageTerminalEntry(
            String networkType,
            String dimension,
            int x,
            int y,
            int z,
            String blockId,
            String label,
            String updatedAt
    ) {
    }
}
