package dev.aurelia.modapi;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-Java persistence and lifecycle store for governed mod API approvals.
 *
 * <p>Persists permanent approvals atomically to {@code config/aurelia/approved_mod_methods.json},
 * manages short-lived pending approval requests ({@code ma1}, {@code ma2}, ...), supports one-shot
 * grants ({@code 300s} TTL, consumed on use), and recovers cleanly from corrupt JSON files.
 * Zero {@code net.minecraft.*}, {@code net.neoforged.*}, or {@code org.slf4j.*} imports.
 */
public final class ModApiApprovalStore {

    public static final long PENDING_TTL_SECONDS = 120L;
    public static final long ONE_SHOT_GRANT_TTL_SECONDS = 300L;
    private static final int SCHEMA_VERSION = 1;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path storageFile;
    private final Clock clock;
    private final AtomicInteger nextId = new AtomicInteger(0);
    private final Map<String, ApprovedMethodRecord> permanent = new LinkedHashMap<>();
    private final Map<String, PendingApprovalRecord> pending = new LinkedHashMap<>();
    private final Map<String, OneShotGrant> oneShotGrants = new LinkedHashMap<>();

    public ModApiApprovalStore(Path storageFile) {
        this(storageFile, Clock.systemUTC());
    }

    public ModApiApprovalStore(Path storageFile, Clock clock) {
        this.storageFile = Objects.requireNonNull(storageFile, "storageFile");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Path storageFile() {
        return storageFile;
    }

    /**
     * Loads permanently approved signatures from disk. If the file is corrupted or unreadable,
     * renames it to {@code <filename>.corrupt-<epochMs>.bak} and starts with an empty store.
     */
    public synchronized void load() {
        permanent.clear();
        if (!Files.exists(storageFile)) {
            return;
        }
        try {
            String content = Files.readString(storageFile, StandardCharsets.UTF_8);
            if (content == null || content.isBlank()) {
                return;
            }
            JsonElement parsed = JsonParser.parseString(content);
            if (!parsed.isJsonObject()) {
                throw new JsonParseException("Root element must be a JSON object");
            }
            JsonObject root = parsed.getAsJsonObject();
            JsonArray list = root.has("approved") && root.get("approved").isJsonArray()
                    ? root.getAsJsonArray("approved")
                    : new JsonArray();
            for (JsonElement elem : list) {
                if (!elem.isJsonObject()) {
                    continue;
                }
                JsonObject obj = elem.getAsJsonObject();
                String sig = stringOrNull(obj, "signature");
                if (sig == null || sig.isBlank()) {
                    continue;
                }
                ApprovedMethodRecord rec = new ApprovedMethodRecord(
                        sig,
                        stringOrDefault(obj, "mod_id", ""),
                        stringOrDefault(obj, "block_id", ""),
                        stringOrDefault(obj, "method", ""),
                        stringOrDefault(obj, "approved_by", "player"),
                        stringOrDefault(obj, "approved_at", clock.instant().toString()),
                        obj.has("cheat_warning") && obj.get("cheat_warning").getAsBoolean()
                );
                permanent.put(sig, rec);
            }
        } catch (JsonParseException | IOException | IllegalStateException e) {
            backupCorruptFile();
            permanent.clear();
        }
    }

    /**
     * Atomically writes permanent approvals to disk via a sibling {@code .tmp} file.
     */
    public synchronized void save() {
        try {
            Path parent = storageFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            JsonObject root = new JsonObject();
            root.addProperty("schema_version", SCHEMA_VERSION);
            JsonArray arr = new JsonArray();
            for (ApprovedMethodRecord rec : permanent.values()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("signature", rec.signature());
                obj.addProperty("mod_id", rec.modId());
                obj.addProperty("block_id", rec.blockId());
                obj.addProperty("method", rec.method());
                obj.addProperty("approved_by", rec.approvedBy());
                obj.addProperty("approved_at", rec.approvedAt());
                obj.addProperty("cheat_warning", rec.cheatWarning());
                arr.add(obj);
            }
            root.add("approved", arr);

            Path tmp = storageFile.resolveSibling(storageFile.getFileName().toString() + ".tmp");
            Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
            Files.move(tmp, storageFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // Fallback to non-atomic move if filesystem does not support ATOMIC_MOVE
            try {
                Path tmp = storageFile.resolveSibling(storageFile.getFileName().toString() + ".tmp");
                if (Files.exists(tmp)) {
                    Files.move(tmp, storageFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ignored) {
                // Keep in-memory state consistent even if disk write fails
            }
        }
    }

    public synchronized boolean isPermanentlyApproved(String signature) {
        if (signature == null || signature.isBlank()) {
            return false;
        }
        return permanent.containsKey(signature);
    }

    /**
     * Consumes a one-shot approval grant matching both {@code approvalId} and {@code signature}.
     */
    public synchronized boolean consumeOneShotGrant(String approvalId, String signature) {
        tickExpiry();
        if (approvalId == null || approvalId.isBlank() || signature == null || signature.isBlank()) {
            return false;
        }
        String key = approvalId.trim().toLowerCase(Locale.ROOT);
        OneShotGrant grant = oneShotGrants.get(key);
        if (grant == null) {
            return false;
        }
        if (!grant.signature().equals(signature)) {
            return false;
        }
        oneShotGrants.remove(key);
        return true;
    }

    /**
     * Creates a new pending approval request ({@code ma1}, {@code ma2}, ...), deduplicating
     * identical active pending requests for the exact same canonical signature.
     */
    public synchronized PendingApprovalRecord createPendingRequest(
            String signature,
            String modId,
            String blockId,
            String displayMethod,
            List<Object> argsPreview,
            boolean cheatWarning
    ) {
        tickExpiry();
        for (PendingApprovalRecord existing : pending.values()) {
            if (existing.signature().equals(signature)) {
                return existing;
            }
        }
        String id = "ma" + nextId.incrementAndGet();
        Instant now = clock.instant();
        Instant expiresAt = now.plusSeconds(PENDING_TTL_SECONDS);
        List<String> preview = new ArrayList<>();
        if (argsPreview != null) {
            for (Object a : argsPreview) {
                preview.add(String.valueOf(a));
            }
        }
        PendingApprovalRecord rec = new PendingApprovalRecord(
                id,
                signature,
                modId == null ? "" : modId,
                blockId == null ? "" : blockId,
                displayMethod == null ? "" : displayMethod,
                List.copyOf(preview),
                cheatWarning,
                now,
                expiresAt
        );
        pending.put(id, rec);
        return rec;
    }

    public synchronized ResolutionResult approveOnce(String id, String actor) {
        tickExpiry();
        String key = normalizeId(id);
        PendingApprovalRecord target = pending.remove(key);
        if (target == null) {
            return ResolutionResult.notFound(key);
        }
        Instant now = clock.instant();
        String who = normalizeActor(actor);
        oneShotGrants.put(target.id(), new OneShotGrant(target.id(), target.signature(), now.plusSeconds(ONE_SHOT_GRANT_TTL_SECONDS)));
        return ResolutionResult.ok("approved_once", true, false, target, who);
    }

    public synchronized ResolutionResult approveAlways(String id, String actor) {
        tickExpiry();
        String key = normalizeId(id);
        PendingApprovalRecord target = pending.remove(key);
        if (target == null) {
            return ResolutionResult.notFound(key);
        }
        Instant now = clock.instant();
        String who = normalizeActor(actor);
        ApprovedMethodRecord approved = new ApprovedMethodRecord(
                target.signature(),
                target.modId(),
                target.blockId(),
                target.method(),
                who,
                now.toString(),
                target.cheatWarning()
        );
        permanent.put(target.signature(), approved);
        save();
        return ResolutionResult.ok("approved_always", true, true, target, who);
    }

    public synchronized ResolutionResult deny(String id, String actor) {
        tickExpiry();
        String key = normalizeId(id);
        PendingApprovalRecord target = pending.remove(key);
        if (target == null) {
            return ResolutionResult.notFound(key);
        }
        return ResolutionResult.ok("denied", false, false, target, normalizeActor(actor));
    }

    /**
     * Revokes a permanently approved signature by exact match (or case-insensitive match).
     */
    public synchronized boolean revoke(String signature) {
        if (signature == null || signature.isBlank()) {
            return false;
        }
        String trimmed = signature.trim();
        if (permanent.remove(trimmed) != null) {
            save();
            return true;
        }
        String foundKey = null;
        for (String key : permanent.keySet()) {
            if (key.equalsIgnoreCase(trimmed)) {
                foundKey = key;
                break;
            }
        }
        if (foundKey != null) {
            permanent.remove(foundKey);
            save();
            return true;
        }
        return false;
    }

    /**
     * Clears all permanent approvals and persists the empty file.
     *
     * @return number of permanent approvals removed
     */
    public synchronized int clearAll() {
        int removed = permanent.size();
        permanent.clear();
        save();
        return removed;
    }

    /**
     * Removes expired pending requests and one-shot grants.
     *
     * @return list of expired pending approval records
     */
    public synchronized List<PendingApprovalRecord> tickExpiry() {
        Instant now = clock.instant();
        List<PendingApprovalRecord> expired = new ArrayList<>();
        var pendingIter = pending.entrySet().iterator();
        while (pendingIter.hasNext()) {
            PendingApprovalRecord rec = pendingIter.next().getValue();
            if (!now.isBefore(rec.expiresAt())) {
                pendingIter.remove();
                expired.add(rec);
            }
        }
        oneShotGrants.entrySet().removeIf(e -> !now.isBefore(e.getValue().expiresAt()));
        return expired;
    }

    public synchronized Map<String, Object> snapshotPublicMap() {
        tickExpiry();
        List<Map<String, Object>> approvedList = new ArrayList<>(permanent.size());
        for (ApprovedMethodRecord rec : permanent.values()) {
            approvedList.add(rec.toMap());
        }
        List<Map<String, Object>> pendingList = new ArrayList<>(pending.size());
        for (PendingApprovalRecord rec : pending.values()) {
            pendingList.add(rec.toMap());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("approved_count", approvedList.size());
        body.put("pending_count", pendingList.size());
        body.put("approved", approvedList);
        body.put("pending", pendingList);
        return body;
    }

    private void backupCorruptFile() {
        try {
            String backupName = storageFile.getFileName().toString() + ".corrupt-" + clock.instant().toEpochMilli() + ".bak";
            Path backup = storageFile.resolveSibling(backupName);
            Files.move(storageFile, backup, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Best-effort backup
        }
    }

    private static String normalizeId(String id) {
        return id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeActor(String actor) {
        return (actor == null || actor.isBlank()) ? "player" : actor.trim();
    }

    private static String stringOrNull(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        return obj.get(key).getAsString();
    }

    private static String stringOrDefault(JsonObject obj, String key, String fallback) {
        String s = stringOrNull(obj, key);
        return s == null ? fallback : s;
    }

    public record ApprovedMethodRecord(
            String signature,
            String modId,
            String blockId,
            String method,
            String approvedBy,
            String approvedAt,
            boolean cheatWarning
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("signature", signature);
            map.put("mod_id", modId);
            map.put("block_id", blockId);
            map.put("method", method);
            map.put("approved_by", approvedBy);
            map.put("approved_at", approvedAt);
            map.put("cheat_warning", cheatWarning);
            return map;
        }
    }

    public record PendingApprovalRecord(
            String id,
            String signature,
            String modId,
            String blockId,
            String method,
            List<String> argsPreview,
            boolean cheatWarning,
            Instant createdAt,
            Instant expiresAt
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("approval_id", id);
            map.put("signature", signature);
            map.put("mod_id", modId);
            map.put("block_id", blockId);
            map.put("method", method);
            map.put("args_preview", argsPreview);
            map.put("cheat_warning", cheatWarning);
            map.put("created_at", createdAt.toString());
            map.put("expires_at", expiresAt.toString());
            return map;
        }
    }

    public record ResolutionResult(
            boolean ok,
            String errorCode,
            String status,
            boolean approved,
            boolean permanent,
            PendingApprovalRecord request,
            String resolvedBy
    ) {
        static ResolutionResult ok(String status, boolean approved, boolean permanent, PendingApprovalRecord request, String resolvedBy) {
            return new ResolutionResult(true, null, status, approved, permanent, request, resolvedBy);
        }

        static ResolutionResult notFound(String id) {
            return new ResolutionResult(false, "approval_not_found:" + id, "not_found", false, false, null, null);
        }
    }

    private record OneShotGrant(String id, String signature, Instant expiresAt) {
    }
}
