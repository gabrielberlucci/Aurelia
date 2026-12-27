package dev.aurelia.skills;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Global disk-backed Lua skill library persisted atomically under {@code config/aurelia/skills/}.
 * Keyed by {@code (mod_id, mod_version, skill_id)} with mod-version compatibility matching.
 *
 * <p>Pure Java + Gson + {@link System.Logger} so unit tests run offline without booting Minecraft.
 */
public final class SkillStore {

    public static final String INDEX_FILE_NAME = "skills_index.json";
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_SKILLS = 256;
    public static final int MAX_SOURCE_BYTES = 65_536;
    public static final int MAX_TAGS = 16;
    public static final Pattern SKILL_ID_PATTERN = Pattern.compile("^[a-z0-9_-]{1,64}$");
    public static final Pattern MOD_ID_PATTERN = Pattern.compile("^[a-z0-9_.-]{1,64}$");

    private static final System.Logger LOGGER = System.getLogger("aurelia-skills");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final HexFormat HEX = HexFormat.of();

    private final Path rootDir;
    private final Path indexPath;
    private final Map<String, SkillRecord.StoredSkill> skills = new LinkedHashMap<>();

    public SkillStore(Path rootDir) {
        this.rootDir = Objects.requireNonNull(rootDir, "rootDir");
        this.indexPath = rootDir.resolve(INDEX_FILE_NAME);
    }

    public Path rootDir() {
        return rootDir;
    }

    public Path indexPath() {
        return indexPath;
    }

    public Path luaSourcePath(String skillId) {
        return rootDir.resolve(skillId + ".lua");
    }

    /**
     * Loads persisted global skills from disk. Recovers cleanly from empty or corrupt index files
     * by backing up the corrupt file and starting empty.
     */
    public synchronized void load() {
        skills.clear();
        if (!Files.exists(indexPath)) {
            return;
        }
        try {
            String raw = Files.readString(indexPath, StandardCharsets.UTF_8);
            if (raw.isBlank()) {
                LOGGER.log(System.Logger.Level.WARNING, "Skill index {0} is empty; starting fresh", indexPath);
                backupCorruptIndex();
                return;
            }
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) {
                LOGGER.log(System.Logger.Level.WARNING, "Skill index {0} is not a JSON object; starting fresh", indexPath);
                backupCorruptIndex();
                return;
            }
            parseIndex(parsed.getAsJsonObject());
        } catch (IOException | JsonParseException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Failed to read skill index " + indexPath + "; starting fresh", e);
            backupCorruptIndex();
            skills.clear();
        }
    }

    public synchronized int size() {
        return skills.size();
    }

    public synchronized Optional<SkillRecord.StoredSkill> get(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(skills.get(skillId.trim().toLowerCase(Locale.ROOT)));
    }

    /**
     * Saves or updates a skill record atomically to both {@code skills_index.json} and
     * {@code <skill_id>.lua}.
     */
    public synchronized SkillRecord.StoredSkill save(SkillRecord.SkillSaveInput input) {
        Objects.requireNonNull(input, "input");
        String skillId = normalizeSkillId(input.skillId());
        String source = input.source();
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("Skill source must not be empty");
        }
        byte[] sourceBytes = source.getBytes(StandardCharsets.UTF_8);
        if (sourceBytes.length > MAX_SOURCE_BYTES) {
            throw new IllegalArgumentException("Skill source exceeds maximum size of " + MAX_SOURCE_BYTES + " bytes");
        }
        if (!skills.containsKey(skillId) && skills.size() >= MAX_SKILLS) {
            throw new IllegalArgumentException("Maximum global skill limit reached (" + MAX_SKILLS + ")");
        }

        String modId = normalizeModId(input.modId());
        String modVersion = normalizeModVersion(input.modVersion());
        String title = input.title() == null || input.title().isBlank()
                ? skillId
                : truncate(input.title().trim(), 120);
        String description = input.description() == null
                ? ""
                : truncate(input.description().trim(), 1024);
        List<String> tags = normalizeTags(input.tags());
        JsonObject paramsSchema = input.paramsSchema() != null ? input.paramsSchema().deepCopy() : null;
        String hash = sha256Hex(sourceBytes);
        String now = Instant.now().toString();

        SkillRecord.StoredSkill existing = skills.get(skillId);
        String createdAt = existing != null && existing.createdAt() != null && !existing.createdAt().isBlank()
                ? existing.createdAt()
                : now;
        SkillRecord.LastRunSummary lastRun = existing != null ? existing.lastRun() : null;

        SkillRecord.StoredSkill stored = new SkillRecord.StoredSkill(
                skillId,
                modId,
                modVersion,
                title,
                description,
                source,
                hash,
                tags,
                paramsSchema,
                createdAt,
                now,
                lastRun
        );

        skills.put(skillId, stored);
        writeLuaFileAtomic(skillId, source);
        saveIndexAtomic();
        return stored;
    }

    /**
     * Records the latest execution summary (and optional failure diagnostics) on a saved skill.
     */
    public synchronized void recordLastRun(String skillId, SkillRecord.LastRunSummary lastRun) {
        if (skillId == null || skillId.isBlank() || lastRun == null) {
            return;
        }
        String normId = skillId.trim().toLowerCase(Locale.ROOT);
        SkillRecord.StoredSkill existing = skills.get(normId);
        if (existing == null) {
            return;
        }
        SkillRecord.StoredSkill updated = new SkillRecord.StoredSkill(
                existing.skillId(),
                existing.modId(),
                existing.modVersion(),
                existing.title(),
                existing.description(),
                existing.source(),
                existing.contentHash(),
                existing.tags(),
                existing.paramsSchema(),
                existing.createdAt(),
                existing.updatedAt(),
                lastRun
        );
        skills.put(normId, updated);
        saveIndexAtomic();
    }

    public synchronized boolean delete(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            return false;
        }
        String normId = skillId.trim().toLowerCase(Locale.ROOT);
        if (skills.remove(normId) == null) {
            return false;
        }
        try {
            Files.deleteIfExists(luaSourcePath(normId));
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Failed to delete skill source file for " + normId, e);
        }
        saveIndexAtomic();
        return true;
    }

    /**
     * Checks whether a skill's {@code (mod_id, mod_version)} is compatible with the loaded mods map.
     */
    public static boolean isCompatible(
            String modId,
            String modVersion,
            Map<String, String> loadedMods
    ) {
        String normMod = modId == null ? "vanilla" : modId.trim().toLowerCase(Locale.ROOT);
        if ("vanilla".equals(normMod) || "global".equals(normMod) || "minecraft".equals(normMod)) {
            return true;
        }
        if (loadedMods == null || loadedMods.isEmpty()) {
            return false;
        }
        String loadedVersion = loadedMods.get(normMod);
        if (loadedVersion == null) {
            return false;
        }
        String targetVer = modVersion == null || modVersion.isBlank() ? "*" : modVersion.trim();
        return "*".equals(targetVer) || targetVer.equalsIgnoreCase(loadedVersion.trim());
    }

    /**
     * Lists skills matching optional filters.
     */
    public synchronized List<SkillRecord.StoredSkill> list(
            String modIdFilter,
            String modVersionFilter,
            String tagFilter,
            boolean compatibleOnly,
            Map<String, String> loadedMods,
            String skillIdFilter
    ) {
        String normMod = normalizeFilter(modIdFilter);
        String normVer = modVersionFilter == null || modVersionFilter.isBlank() ? null : modVersionFilter.trim();
        String normTag = normalizeFilter(tagFilter);
        String normSkillId = normalizeFilter(skillIdFilter);

        List<SkillRecord.StoredSkill> result = new ArrayList<>();
        for (SkillRecord.StoredSkill skill : skills.values()) {
            if (normSkillId != null && !skill.skillId().equals(normSkillId)) {
                continue;
            }
            if (normMod != null && !skill.modId().equals(normMod)) {
                continue;
            }
            if (normVer != null && !"*".equals(skill.modVersion()) && !skill.modVersion().equalsIgnoreCase(normVer)) {
                continue;
            }
            if (normTag != null && !skill.tags().contains(normTag)) {
                continue;
            }
            if (compatibleOnly && !isCompatible(skill.modId(), skill.modVersion(), loadedMods)) {
                continue;
            }
            result.add(skill);
        }
        result.sort(Comparator.comparing(SkillRecord.StoredSkill::skillId));
        return List.copyOf(result);
    }

    public static String normalizeSkillId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("skill_id must not be blank");
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (!SKILL_ID_PATTERN.matcher(norm).matches()) {
            throw new IllegalArgumentException("skill_id must match ^[a-z0-9_-]{1,64}$");
        }
        return norm;
    }

    public static String normalizeModId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "vanilla";
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (!MOD_ID_PATTERN.matcher(norm).matches()) {
            throw new IllegalArgumentException("mod_id must match ^[a-z0-9_.-]{1,64}$");
        }
        return norm;
    }

    public static String normalizeModVersion(String raw) {
        if (raw == null || raw.isBlank()) {
            return "*";
        }
        return truncate(raw.trim(), 64);
    }

    private static List<String> normalizeTags(List<String> rawTags) {
        if (rawTags == null || rawTags.isEmpty()) {
            return List.of();
        }
        Set<String> dedup = new LinkedHashSet<>();
        for (String tag : rawTags) {
            if (tag == null || tag.isBlank()) {
                continue;
            }
            dedup.add(truncate(tag.trim().toLowerCase(Locale.ROOT), 32));
            if (dedup.size() >= MAX_TAGS) {
                break;
            }
        }
        return List.copyOf(dedup);
    }

    private void parseIndex(JsonObject root) {
        if (!root.has("skills") || !root.get("skills").isJsonArray()) {
            return;
        }
        for (JsonElement elem : root.getAsJsonArray("skills")) {
            if (!elem.isJsonObject() || skills.size() >= MAX_SKILLS) {
                continue;
            }
            JsonObject obj = elem.getAsJsonObject();
            String skillId = getString(obj, "skill_id");
            if (skillId == null || !SKILL_ID_PATTERN.matcher(skillId).matches()) {
                continue;
            }
            String source = getString(obj, "source");
            Path luaFile = luaSourcePath(skillId);
            if ((source == null || source.isBlank()) && Files.exists(luaFile)) {
                try {
                    source = Files.readString(luaFile, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    LOGGER.log(System.Logger.Level.WARNING, "Failed to read skill lua file " + luaFile, e);
                }
            }
            if (source == null || source.isBlank()) {
                continue;
            }
            if (source.getBytes(StandardCharsets.UTF_8).length > MAX_SOURCE_BYTES) {
                continue;
            }
            String modId = getStringOrDefault(obj, "mod_id", "vanilla");
            String modVersion = getStringOrDefault(obj, "mod_version", "*");
            String title = getStringOrDefault(obj, "title", skillId);
            String description = getStringOrDefault(obj, "description", "");
            String hash = getStringOrDefault(obj, "content_hash", sha256Hex(source.getBytes(StandardCharsets.UTF_8)));

            List<String> tags = new ArrayList<>();
            if (obj.has("tags") && obj.get("tags").isJsonArray()) {
                for (JsonElement t : obj.getAsJsonArray("tags")) {
                    if (t.isJsonPrimitive() && t.getAsJsonPrimitive().isString()) {
                        tags.add(t.getAsString());
                    }
                }
            }
            JsonObject paramsSchema = (obj.has("params_schema") && obj.get("params_schema").isJsonObject())
                    ? obj.getAsJsonObject("params_schema").deepCopy()
                    : null;
            String createdAt = getStringOrDefault(obj, "created_at", "");
            String updatedAt = getStringOrDefault(obj, "updated_at", "");
            SkillRecord.LastRunSummary lastRun = parseLastRun(obj);

            skills.put(skillId, new SkillRecord.StoredSkill(
                    skillId,
                    modId,
                    modVersion,
                    title,
                    description,
                    source,
                    hash,
                    List.copyOf(tags),
                    paramsSchema,
                    createdAt,
                    updatedAt,
                    lastRun
            ));
        }
    }

    private SkillRecord.LastRunSummary parseLastRun(JsonObject obj) {
        if (!obj.has("last_run") || !obj.get("last_run").isJsonObject()) {
            return null;
        }
        JsonObject lr = obj.getAsJsonObject("last_run");
        String runId = getStringOrDefault(lr, "run_id", "");
        String status = getStringOrDefault(lr, "status", "unknown");
        String finishedAt = getStringOrDefault(lr, "finished_at", "");
        String summaryOrError = getStringOrDefault(lr, "summary_or_error", "");
        int ticks = lr.has("ticks") && lr.get("ticks").isJsonPrimitive() ? lr.get("ticks").getAsInt() : 0;
        long instructions = lr.has("instructions") && lr.get("instructions").isJsonPrimitive()
                ? lr.get("instructions").getAsLong()
                : 0L;
        SkillRecord.FailureDiagnostics diag = parseDiagnostics(lr);
        return new SkillRecord.LastRunSummary(runId, status, finishedAt, summaryOrError, ticks, instructions, diag);
    }

    @SuppressWarnings("unchecked")
    private SkillRecord.FailureDiagnostics parseDiagnostics(JsonObject lr) {
        if (!lr.has("diagnostics") || !lr.get("diagnostics").isJsonObject()) {
            return null;
        }
        JsonObject d = lr.getAsJsonObject("diagnostics");
        String errorCode = getStringOrDefault(d, "error_code", "unknown");
        String errorMessage = getStringOrDefault(d, "error_message", "");
        int luaLine = d.has("lua_line") && d.get("lua_line").isJsonPrimitive() ? d.get("lua_line").getAsInt() : -1;
        String stackTrace = getStringOrDefault(d, "stack_trace", "");
        List<Map<String, Object>> snippet = new ArrayList<>();
        if (d.has("source_snippet") && d.get("source_snippet").isJsonArray()) {
            Object raw = LuaJsonCodec.jsonElementToJava(d.get("source_snippet"));
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> m) {
                        snippet.add((Map<String, Object>) m);
                    }
                }
            }
        }
        List<Map<String, Object>> trace = new ArrayList<>();
        if (d.has("step_trace") && d.get("step_trace").isJsonArray()) {
            Object raw = LuaJsonCodec.jsonElementToJava(d.get("step_trace"));
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> m) {
                        trace.add((Map<String, Object>) m);
                    }
                }
            }
        }
        Map<String, Object> env = Map.of();
        if (d.has("environment_diagnostics") && d.get("environment_diagnostics").isJsonObject()) {
            Object raw = LuaJsonCodec.jsonElementToJava(d.get("environment_diagnostics"));
            if (raw instanceof Map<?, ?> m) {
                env = (Map<String, Object>) m;
            }
        }
        return new SkillRecord.FailureDiagnostics(errorCode, errorMessage, luaLine, stackTrace, snippet, trace, env);
    }

    private void saveIndexAtomic() {
        try {
            Files.createDirectories(rootDir);
            JsonObject root = new JsonObject();
            root.addProperty("version", SCHEMA_VERSION);
            JsonArray arr = new JsonArray();
            for (SkillRecord.StoredSkill skill : skills.values()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("skill_id", skill.skillId());
                obj.addProperty("mod_id", skill.modId());
                obj.addProperty("mod_version", skill.modVersion());
                obj.addProperty("title", skill.title());
                obj.addProperty("description", skill.description());
                obj.addProperty("source", skill.source());
                obj.addProperty("content_hash", skill.contentHash());
                JsonArray tags = new JsonArray();
                for (String t : skill.tags()) {
                    tags.add(t);
                }
                obj.add("tags", tags);
                obj.add("params_schema", skill.paramsSchema() != null ? skill.paramsSchema() : JsonNull.INSTANCE);
                obj.addProperty("created_at", skill.createdAt());
                obj.addProperty("updated_at", skill.updatedAt());
                obj.add("last_run", skill.lastRun() != null
                        ? GSON.toJsonTree(skill.lastRun().toResponseMap())
                        : JsonNull.INSTANCE);
                arr.add(obj);
            }
            root.add("skills", arr);
            writeStringAtomic(indexPath, GSON.toJson(root) + System.lineSeparator());
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.ERROR, "Failed to save skill index " + indexPath, e);
        }
    }

    private void writeLuaFileAtomic(String skillId, String source) {
        try {
            Files.createDirectories(rootDir);
            writeStringAtomic(luaSourcePath(skillId), source);
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Failed to mirror lua source file for " + skillId, e);
        }
    }

    private static void writeStringAtomic(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void backupCorruptIndex() {
        try {
            Path backup = indexPath.resolveSibling(indexPath.getFileName() + ".corrupt");
            Files.copy(indexPath, backup, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.log(System.Logger.Level.WARNING, "Backed up corrupted skill index to {0}", backup);
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Failed to back up corrupted skill index " + indexPath, e);
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(digest.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String normalizeFilter(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private static String getString(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return null;
        }
        return obj.get(key).getAsString();
    }

    private static String getStringOrDefault(JsonObject obj, String key, String fallback) {
        String value = getString(obj, key);
        return value != null ? value : fallback;
    }
}
