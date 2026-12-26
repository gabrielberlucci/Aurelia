package dev.aurelia.player;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Persistent identity store for the single Muse companion backed by {@code config/muse_identity.json}.
 * Guarantees fixed UUID stability across restarts, worlds, and profile updates.
 * Pure Java + Gson so it can be unit-tested offline without loading Minecraft classes.
 */
public final class IdentityStore {

    public static final String DEFAULT_USERNAME = "Muse";
    public static final String DEFAULT_SKIN_SOURCE = "none";
    public static final String DEFAULT_SKIN_VALUE = "";
    public static final String DEFAULT_SKIN_MODEL = "slim";

    private static final System.Logger LOGGER = System.getLogger("aurelia-identity");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern VALID_USERNAME = Pattern.compile("^[A-Za-z0-9_]{1,16}$");

    private final Path filePath;
    private IdentityProfile cachedProfile;

    public IdentityStore(Path filePath) {
        this.filePath = Objects.requireNonNull(filePath, "filePath");
    }

    public Path filePath() {
        return filePath;
    }

    /**
     * Loads the persisted identity profile from disk, creating a new one with a fresh fixed UUID
     * on first run. Recovers safely if the file is corrupted.
     */
    public synchronized IdentityProfile loadOrCreate() {
        if (cachedProfile != null) {
            return cachedProfile;
        }

        if (Files.exists(filePath)) {
            LoadOutcome outcome = tryReadExisting();
            if (outcome.profile() != null) {
                cachedProfile = outcome.profile();
                if (outcome.repaired()) {
                    writeQuietly(cachedProfile);
                }
                return cachedProfile;
            }
            backupCorruptFile();
        }

        IdentityProfile created = new IdentityProfile(
                UUID.randomUUID(),
                DEFAULT_USERNAME,
                SkinProfile.defaultSkin()
        );
        cachedProfile = created;
        writeQuietly(created);
        LOGGER.log(System.Logger.Level.INFO,
                "Generated new persistent Muse identity UUID={0} username={1}",
                created.uuid(), created.username());
        return created;
    }

    /**
     * Returns the current cached identity, loading or creating it if needed.
     */
    public synchronized IdentityProfile current() {
        return loadOrCreate();
    }

    /**
     * Updates the companion's username while keeping the fixed UUID strictly immutable.
     * Intended as a clean persistence hook for {@code PATCH /identity} in m03.
     */
    public synchronized IdentityProfile updateUsername(String newUsername) {
        IdentityProfile current = loadOrCreate();
        String sanitized = sanitizeUsername(newUsername);
        IdentityProfile updated = new IdentityProfile(current.uuid(), sanitized, current.skin());
        cachedProfile = updated;
        writeQuietly(updated);
        return updated;
    }

    /**
     * Updates the companion's skin metadata while keeping the fixed UUID strictly immutable.
     * Intended as a clean persistence hook for {@code PATCH /identity} in m03.
     */
    public synchronized IdentityProfile updateSkin(SkinProfile newSkin) {
        IdentityProfile current = loadOrCreate();
        SkinProfile sanitized = sanitizeSkin(newSkin);
        IdentityProfile updated = new IdentityProfile(current.uuid(), current.username(), sanitized);
        cachedProfile = updated;
        writeQuietly(updated);
        return updated;
    }

    /**
     * Updates both username and skin metadata atomically while preserving the fixed UUID.
     */
    public synchronized IdentityProfile updateProfile(String newUsername, SkinProfile newSkin) {
        IdentityProfile current = loadOrCreate();
        String sanitizedName = newUsername == null ? current.username() : sanitizeUsername(newUsername);
        SkinProfile sanitizedSkin = newSkin == null ? current.skin() : sanitizeSkin(newSkin);
        IdentityProfile updated = new IdentityProfile(current.uuid(), sanitizedName, sanitizedSkin);
        cachedProfile = updated;
        writeQuietly(updated);
        return updated;
    }

    /**
     * Sanitizes a candidate Minecraft username to 1-16 alphanumeric/underscore characters,
     * falling back to {@link #DEFAULT_USERNAME} if blank or invalid.
     */
    public static String sanitizeUsername(String raw) {
        if (raw == null) {
            return DEFAULT_USERNAME;
        }
        String trimmed = raw.trim();
        if (VALID_USERNAME.matcher(trimmed).matches()) {
            return trimmed;
        }
        String cleaned = trimmed.replaceAll("[^A-Za-z0-9_]", "");
        if (cleaned.length() > 16) {
            cleaned = cleaned.substring(0, 16);
        }
        return cleaned.isEmpty() ? DEFAULT_USERNAME : cleaned;
    }

    /**
     * Normalizes skin metadata, ensuring model is either {@code slim} or {@code classic}.
     */
    public static SkinProfile sanitizeSkin(SkinProfile skin) {
        if (skin == null) {
            return SkinProfile.defaultSkin();
        }
        String source = skin.source() == null || skin.source().isBlank()
                ? DEFAULT_SKIN_SOURCE
                : skin.source().trim().toLowerCase(Locale.ROOT);
        String value = skin.value() == null ? DEFAULT_SKIN_VALUE : skin.value().trim();
        String rawModel = skin.model() == null ? "" : skin.model().trim().toLowerCase(Locale.ROOT);
        String model = "classic".equals(rawModel) ? "classic" : DEFAULT_SKIN_MODEL;
        return new SkinProfile(source, value, model);
    }

    private LoadOutcome tryReadExisting() {
        try {
            String raw = Files.readString(filePath, StandardCharsets.UTF_8);
            if (raw.isBlank()) {
                LOGGER.log(System.Logger.Level.WARNING, "Identity file {0} is empty; regenerating", filePath);
                return new LoadOutcome(null, false);
            }
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) {
                LOGGER.log(System.Logger.Level.WARNING, "Identity file {0} is not a JSON object; regenerating", filePath);
                return new LoadOutcome(null, false);
            }
            JsonObject obj = parsed.getAsJsonObject();
            String rawUuid = getStringOrNull(obj, "uuid");
            if (rawUuid == null || rawUuid.isBlank()) {
                LOGGER.log(System.Logger.Level.WARNING, "Identity file {0} is missing required uuid; regenerating", filePath);
                return new LoadOutcome(null, false);
            }
            UUID uuid;
            try {
                uuid = UUID.fromString(rawUuid.trim());
            } catch (IllegalArgumentException e) {
                LOGGER.log(System.Logger.Level.WARNING, "Identity file {0} has invalid uuid; regenerating", filePath);
                return new LoadOutcome(null, false);
            }

            boolean repaired = false;
            String rawUsername = getStringOrNull(obj, "username");
            String username = sanitizeUsername(rawUsername);
            if (rawUsername == null || !rawUsername.equals(username)) {
                repaired = true;
            }

            SkinProfile skin;
            if (obj.has("skin") && obj.get("skin").isJsonObject()) {
                JsonObject skinObj = obj.getAsJsonObject("skin");
                String src = getStringOrNull(skinObj, "source");
                String val = getStringOrNull(skinObj, "value");
                String mdl = getStringOrNull(skinObj, "model");
                skin = sanitizeSkin(new SkinProfile(src, val, mdl));
                if (src == null || val == null || mdl == null
                        || !skin.source().equals(src)
                        || !skin.value().equals(val)
                        || !skin.model().equals(mdl)) {
                    repaired = true;
                }
            } else {
                skin = SkinProfile.defaultSkin();
                repaired = true;
            }

            return new LoadOutcome(new IdentityProfile(uuid, username, skin), repaired);
        } catch (IOException | JsonParseException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Failed to read identity file " + filePath + "; regenerating", e);
            return new LoadOutcome(null, false);
        }
    }

    private static String getStringOrNull(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return null;
        }
        return el.getAsString();
    }

    private void backupCorruptFile() {
        try {
            Path backup = filePath.resolveSibling(filePath.getFileName() + ".corrupt");
            Files.copy(filePath, backup, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.log(System.Logger.Level.WARNING, "Backed up corrupted identity file to {0}", backup);
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not back up corrupted identity file " + filePath, e);
        }
    }

    private void writeQuietly(IdentityProfile profile) {
        try {
            Path parent = filePath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            JsonObject root = new JsonObject();
            root.addProperty("uuid", profile.uuid().toString());
            root.addProperty("username", profile.username());

            JsonObject skinObj = new JsonObject();
            skinObj.addProperty("source", profile.skin().source());
            skinObj.addProperty("value", profile.skin().value());
            skinObj.addProperty("model", profile.skin().model());
            root.add("skin", skinObj);

            String json = GSON.toJson(root) + System.lineSeparator();
            Path tmp = filePath.resolveSibling(filePath.getFileName() + ".tmp");
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, filePath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.ERROR, "Failed to write identity file " + filePath, e);
        }
    }

    private record LoadOutcome(IdentityProfile profile, boolean repaired) {
    }

    public record SkinProfile(String source, String value, String model) {
        public static SkinProfile defaultSkin() {
            return new SkinProfile(DEFAULT_SKIN_SOURCE, DEFAULT_SKIN_VALUE, DEFAULT_SKIN_MODEL);
        }
    }

    public record IdentityProfile(UUID uuid, String username, SkinProfile skin) {
        public IdentityProfile {
            Objects.requireNonNull(uuid, "uuid");
            username = sanitizeUsername(username);
            skin = sanitizeSkin(skin);
        }
    }
}
