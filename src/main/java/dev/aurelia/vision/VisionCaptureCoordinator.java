package dev.aurelia.vision;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Pure-Java thread-safe coordinator for on-demand player view captures and manual hotkey shares.
 * Handles pending futures, cooldown/rate-limiting, concurrency cap, timeouts, disconnect cleanup,
 * and bounded hotkey capture caching. Zero Minecraft, NeoForge, or SLF4J dependencies.
 */
public final class VisionCaptureCoordinator {

    public static final int MAX_CONCURRENT_CAPTURES = 4;
    public static final int MAX_CACHED_HOTKEY_CAPTURES = 4;
    public static final long HOTKEY_CACHE_TTL_MS = 120_000L;

    public static final String SOURCE_API = "api";
    public static final String SOURCE_HOTKEY = "hotkey";

    private final LongSupplier clockMs;
    private final VisionChunkAssembler assembler = new VisionChunkAssembler();
    private final Map<String, PendingCapture> pending = new ConcurrentHashMap<>();
    private final Map<String, Long> lastRequestAtByPlayer = new ConcurrentHashMap<>();
    private final Deque<CachedHotkeyEntry> hotkeyCache = new LinkedList<>();
    private final AtomicLong requestSeq = new AtomicLong(0);
    private final AtomicLong captureSeq = new AtomicLong(0);

    public VisionCaptureCoordinator() {
        this(System::currentTimeMillis);
    }

    public VisionCaptureCoordinator(LongSupplier clockMs) {
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
    }

    public record VisionCaptureOutcome(
            boolean ok,
            boolean available,
            boolean captured,
            String code,
            String message,
            String requestId,
            String captureId,
            String source,
            String playerName,
            String playerUuid,
            int width,
            int height,
            int originalWidth,
            int originalHeight,
            String format,
            String mimeType,
            int bytes,
            String imageBase64,
            long capturedAtMs,
            String reason
    ) {
        public static VisionCaptureOutcome error(boolean available, String code, String message) {
            return new VisionCaptureOutcome(
                    false, available, false, code, message,
                    null, null, null, null, null,
                    0, 0, 0, 0, null, null, 0, null, 0L, null
            );
        }

        public static VisionCaptureOutcome error(boolean available, String code, String message, String requestId) {
            return new VisionCaptureOutcome(
                    false, available, false, code, message,
                    requestId, null, null, null, null,
                    0, 0, 0, 0, null, null, 0, null, 0L, null
            );
        }

        public Map<String, Object> toResponseMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", ok);
            out.put("available", available);
            out.put("captured", captured);
            if (!ok) {
                out.put("code", code);
                out.put("message", message);
                if (requestId != null) {
                    out.put("request_id", requestId);
                }
                return out;
            }
            out.put("request_id", requestId);
            out.put("capture_id", captureId);
            out.put("source", source);
            out.put("player", playerName);
            out.put("player_uuid", playerUuid);
            out.put("width", width);
            out.put("height", height);
            out.put("original_width", originalWidth);
            out.put("original_height", originalHeight);
            out.put("format", format);
            out.put("mime_type", mimeType);
            out.put("bytes", bytes);
            out.put("captured_at_ms", capturedAtMs);
            if (reason != null && !reason.isBlank()) {
                out.put("reason", reason);
            }
            out.put("image_base64", imageBase64);
            return out;
        }
    }

    public record BeginResult(
            boolean started,
            String requestId,
            CompletableFuture<VisionCaptureOutcome> future,
            VisionCaptureOutcome immediateError
    ) {
    }

    public record CompletedHotkeyCapture(
            String captureId,
            String playerName,
            String playerUuid,
            int width,
            int height,
            int originalWidth,
            int originalHeight,
            String format,
            String mimeType,
            int bytes,
            long capturedAtMs,
            int expiresInSeconds
    ) {
        public Map<String, Object> toEventPayload() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("capture_id", captureId);
            out.put("player", playerName);
            out.put("player_uuid", playerUuid);
            out.put("width", width);
            out.put("height", height);
            out.put("original_width", originalWidth);
            out.put("original_height", originalHeight);
            out.put("format", format);
            out.put("mime_type", mimeType);
            out.put("bytes", bytes);
            out.put("captured_at_ms", capturedAtMs);
            out.put("expires_in_seconds", expiresInSeconds);
            return out;
        }
    }

    private record PendingCapture(
            String requestId,
            UUID playerUuid,
            String playerName,
            String format,
            String reason,
            int maxBytes,
            long createdAtMs,
            long deadlineAtMs,
            CompletableFuture<VisionCaptureOutcome> future
    ) {
    }

    private record CachedHotkeyEntry(
            long expiresAtMs,
            VisionCaptureOutcome outcome
    ) {
    }

    /**
     * Begins a new API capture request for {@code playerUuid}, enforcing concurrency and cooldown limits.
     */
    public BeginResult beginCapture(
            UUID playerUuid,
            String playerName,
            VisionCaptureSpec spec,
            int maxBytes,
            long minCooldownMs
    ) {
        long now = clockMs.getAsLong();
        pruneExpired(now);

        if (pending.size() >= MAX_CONCURRENT_CAPTURES) {
            return new BeginResult(
                    false, null, null,
                    VisionCaptureOutcome.error(
                            true,
                            "rate_limited",
                            "Maximum concurrent vision captures (" + MAX_CONCURRENT_CAPTURES + ") reached"
                    )
            );
        }

        String playerKey = playerUuid.toString();
        Long lastAt = lastRequestAtByPlayer.get(playerKey);
        if (lastAt != null && (now - lastAt) < minCooldownMs) {
            long waitMs = Math.max(1L, minCooldownMs - (now - lastAt));
            return new BeginResult(
                    false, null, null,
                    VisionCaptureOutcome.error(
                            true,
                            "rate_limited",
                            "Vision capture cooldown active; retry in " + waitMs + "ms"
                    )
            );
        }

        String requestId = "vis-" + requestSeq.incrementAndGet();
        CompletableFuture<VisionCaptureOutcome> future = new CompletableFuture<>();
        PendingCapture entry = new PendingCapture(
                requestId,
                playerUuid,
                playerName,
                spec.format(),
                spec.reason(),
                maxBytes,
                now,
                now + spec.timeoutMs(),
                future
        );

        lastRequestAtByPlayer.put(playerKey, now);
        pending.put(requestId, entry);
        return new BeginResult(true, requestId, future, null);
    }

    /**
     * Processes an incoming C2S vision response chunk.
     * For {@code source="api"}, completes the matching pending future once all chunks arrive (or on client error).
     * For {@code source="hotkey"}, stores the completed image in the bounded TTL cache and returns metadata.
     */
    public Optional<CompletedHotkeyCapture> acceptResponseChunk(
            UUID playerUuid,
            String playerName,
            String requestId,
            String source,
            int chunkIndex,
            int totalChunks,
            int width,
            int height,
            int originalWidth,
            int originalHeight,
            String format,
            String errorCode,
            String errorMessage,
            byte[] dataChunk,
            int maxHotkeyBytes
    ) {
        long now = clockMs.getAsLong();
        pruneExpired(now);

        String normalizedSource = SOURCE_HOTKEY.equalsIgnoreCase(source) ? SOURCE_HOTKEY : SOURCE_API;
        if (SOURCE_HOTKEY.equals(normalizedSource)) {
            if (errorCode != null && !errorCode.isBlank()) {
                assembler.remove(requestId);
                return Optional.empty();
            }
            VisionChunkAssembler.AssemblyResult assembled = assembler.acceptChunk(
                    requestId, chunkIndex, totalChunks, dataChunk, maxHotkeyBytes
            );
            if (assembled.error() || !assembled.complete()) {
                return Optional.empty();
            }
            String safeFormat = normalizeSafeFormat(format);
            String captureId = "shr-" + captureSeq.incrementAndGet();
            String base64 = Base64.getEncoder().encodeToString(assembled.data());
            VisionCaptureOutcome outcome = new VisionCaptureOutcome(
                    true, true, true, null, null,
                    requestId, captureId, SOURCE_HOTKEY,
                    playerName, playerUuid.toString(),
                    width, height, originalWidth, originalHeight,
                    safeFormat, VisionCaptureSpec.mimeTypeFor(safeFormat),
                    assembled.data().length, base64, now, "manual_hotkey"
            );
            cacheHotkeyOutcome(outcome, now);
            return Optional.of(new CompletedHotkeyCapture(
                    captureId, playerName, playerUuid.toString(),
                    width, height, originalWidth, originalHeight,
                    safeFormat, VisionCaptureSpec.mimeTypeFor(safeFormat),
                    assembled.data().length, now, (int) (HOTKEY_CACHE_TTL_MS / 1000L)
            ));
        }

        // API response path
        PendingCapture target = pending.get(requestId);
        if (target == null) {
            assembler.remove(requestId);
            return Optional.empty();
        }
        if (!target.playerUuid().equals(playerUuid)) {
            return Optional.empty();
        }

        if (errorCode != null && !errorCode.isBlank()) {
            pending.remove(requestId, target);
            assembler.remove(requestId);
            boolean available = !"vision_disabled_by_client".equals(errorCode);
            target.future().complete(VisionCaptureOutcome.error(
                    available,
                    errorCode,
                    errorMessage == null || errorMessage.isBlank() ? errorCode : errorMessage,
                    requestId
            ));
            return Optional.empty();
        }

        VisionChunkAssembler.AssemblyResult assembled = assembler.acceptChunk(
                requestId, chunkIndex, totalChunks, dataChunk, target.maxBytes()
        );
        if (assembled.error()) {
            pending.remove(requestId, target);
            target.future().complete(VisionCaptureOutcome.error(
                    true,
                    assembled.errorCode(),
                    assembled.errorMessage(),
                    requestId
            ));
            return Optional.empty();
        }
        if (!assembled.complete()) {
            return Optional.empty();
        }

        pending.remove(requestId, target);
        String safeFormat = normalizeSafeFormat(format != null && !format.isBlank() ? format : target.format());
        String captureId = "cap-" + captureSeq.incrementAndGet();
        String base64 = Base64.getEncoder().encodeToString(assembled.data());
        target.future().complete(new VisionCaptureOutcome(
                true, true, true, null, null,
                requestId, captureId, SOURCE_API,
                target.playerName(), target.playerUuid().toString(),
                width, height, originalWidth, originalHeight,
                safeFormat, VisionCaptureSpec.mimeTypeFor(safeFormat),
                assembled.data().length, base64, now, target.reason()
        ));
        return Optional.empty();
    }

    /**
     * Looks up a previously shared hotkey capture by ID or returns the latest cached share.
     */
    public VisionCaptureOutcome lookupHotkeyCapture(String captureId, boolean useLatestShared) {
        long now = clockMs.getAsLong();
        pruneExpired(now);

        synchronized (hotkeyCache) {
            if (captureId != null && !captureId.isBlank()) {
                for (CachedHotkeyEntry entry : hotkeyCache) {
                    if (captureId.equals(entry.outcome().captureId())) {
                        return entry.outcome();
                    }
                }
                return VisionCaptureOutcome.error(
                        true,
                        "capture_not_found",
                        "No cached hotkey capture found for capture_id '" + captureId + "'"
                );
            }
            if (useLatestShared) {
                CachedHotkeyEntry latest = hotkeyCache.peekFirst();
                if (latest != null) {
                    return latest.outcome();
                }
            }
        }
        return VisionCaptureOutcome.error(
                true,
                "capture_not_found",
                "No recent hotkey-shared player view capture is available"
        );
    }

    /**
     * Fails any pending captures belonging to a disconnected player.
     */
    public void cancelForPlayer(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        List<PendingCapture> removed = new ArrayList<>();
        Iterator<Map.Entry<String, PendingCapture>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            PendingCapture entry = it.next().getValue();
            if (playerUuid.equals(entry.playerUuid())) {
                it.remove();
                removed.add(entry);
            }
        }
        for (PendingCapture entry : removed) {
            assembler.remove(entry.requestId());
            entry.future().complete(VisionCaptureOutcome.error(
                    false,
                    "player_disconnected",
                    "Player disconnected before vision capture completed",
                    entry.requestId()
            ));
        }
    }

    /**
     * Cancels all pending captures and clears caches (e.g. server stopping).
     */
    public void cancelAll(String code, String message) {
        List<PendingCapture> removed = new ArrayList<>(pending.values());
        pending.clear();
        for (PendingCapture entry : removed) {
            assembler.remove(entry.requestId());
            entry.future().complete(VisionCaptureOutcome.error(false, code, message, entry.requestId()));
        }
        assembler.clear();
        synchronized (hotkeyCache) {
            hotkeyCache.clear();
        }
    }

    public void pruneExpired() {
        pruneExpired(clockMs.getAsLong());
    }

    public void pruneExpired(long nowMs) {
        Iterator<Map.Entry<String, PendingCapture>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            PendingCapture entry = it.next().getValue();
            if (nowMs >= entry.deadlineAtMs()) {
                it.remove();
                assembler.remove(entry.requestId());
                entry.future().complete(VisionCaptureOutcome.error(
                        true,
                        "capture_timeout",
                        "Timed out waiting for client vision capture response",
                        entry.requestId()
                ));
            }
        }
        synchronized (hotkeyCache) {
            hotkeyCache.removeIf(entry -> nowMs >= entry.expiresAtMs());
        }
    }

    public int pendingCount() {
        return pending.size();
    }

    public int cachedHotkeyCount() {
        pruneExpired();
        synchronized (hotkeyCache) {
            return hotkeyCache.size();
        }
    }

    private void cacheHotkeyOutcome(VisionCaptureOutcome outcome, long nowMs) {
        synchronized (hotkeyCache) {
            hotkeyCache.addFirst(new CachedHotkeyEntry(nowMs + HOTKEY_CACHE_TTL_MS, outcome));
            while (hotkeyCache.size() > MAX_CACHED_HOTKEY_CAPTURES) {
                hotkeyCache.removeLast();
            }
        }
    }

    private static String normalizeSafeFormat(String raw) {
        try {
            return VisionCaptureSpec.normalizeFormat(raw);
        } catch (IllegalArgumentException ignored) {
            return VisionCaptureSpec.FORMAT_JPEG;
        }
    }
}
