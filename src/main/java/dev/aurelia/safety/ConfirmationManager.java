package dev.aurelia.safety;

import dev.aurelia.bridge.EventQueue;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

/**
 * Pure-Java manager for interactive safety confirmations ({@code POST /safety/request_confirmation},
 * {@code /aurelia confirm}, {@code /aurelia deny}, and single-prompt direct chat replies).
 * Free of Minecraft class references so lifecycle and expiry rules are unit-tested offline.
 */
public final class ConfirmationManager {

    public static final int DEFAULT_TIMEOUT_SECONDS = 60;
    public static final int MIN_TIMEOUT_SECONDS = 10;
    public static final int MAX_TIMEOUT_SECONDS = 600;
    public static final long APPROVAL_GRANT_TTL_SECONDS = 300;

    private static final Set<String> AFFIRMATIVE_REPLIES = Set.of("yes", "y", "confirm", "approve", "ok");
    private static final Set<String> NEGATIVE_REPLIES = Set.of("no", "n", "deny", "cancel", "reject");

    private final EventQueue eventQueue;
    private final IntSupplier defaultTimeoutSecondsSupplier;
    private final Clock clock;
    private final AtomicInteger nextId = new AtomicInteger(0);
    private final Map<String, PendingEntry> pending = new LinkedHashMap<>();
    private final Map<String, ApprovedGrant> approvedGrants = new LinkedHashMap<>();

    public ConfirmationManager(EventQueue eventQueue, IntSupplier defaultTimeoutSecondsSupplier) {
        this(eventQueue, defaultTimeoutSecondsSupplier, Clock.systemUTC());
    }

    public ConfirmationManager(EventQueue eventQueue, IntSupplier defaultTimeoutSecondsSupplier, Clock clock) {
        this.eventQueue = eventQueue;
        this.defaultTimeoutSecondsSupplier = Objects.requireNonNull(defaultTimeoutSecondsSupplier, "defaultTimeoutSecondsSupplier");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Creates a new pending confirmation request with a short ID ({@code c1}, {@code c2}, ...)
     * and publishes a {@code safety_confirmation_requested} event.
     */
    public synchronized ConfirmationRequest createRequest(
            String action,
            String summary,
            String scopeKey,
            Map<String, Object> details,
            Integer requestedTimeoutSeconds
    ) {
        tickExpiry();
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action must not be blank");
        }
        if (summary == null || summary.isBlank()) {
            throw new IllegalArgumentException("summary must not be blank");
        }

        int timeoutSec = requestedTimeoutSeconds != null
                ? Math.clamp(requestedTimeoutSeconds, MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS)
                : Math.clamp(defaultTimeoutSecondsSupplier.getAsInt(), MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS);

        String id = "c" + nextId.incrementAndGet();
        Instant now = clock.instant();
        Instant expiresAt = now.plusSeconds(timeoutSec);
        String normalizedScope = scopeKey == null ? "" : scopeKey.trim();
        Map<String, Object> safeDetails = details == null ? Map.of() : Map.copyOf(details);

        PendingEntry entry = new PendingEntry(id, action.trim(), summary.trim(), normalizedScope, safeDetails, now, expiresAt);
        pending.put(id, entry);

        if (eventQueue != null) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("id", id);
            payload.put("action", entry.action);
            payload.put("summary", entry.summary);
            if (!entry.scopeKey.isEmpty()) {
                payload.put("scope", entry.scopeKey);
            }
            payload.put("timeout_seconds", timeoutSec);
            payload.put("expires_at", expiresAt.toString());
            eventQueue.publish("safety_confirmation_requested", payload);
        }

        return entry.toPublicView(Status.PENDING, null, null);
    }

    /**
     * Resolves a pending confirmation by explicit ID, or resolves the sole active confirmation when
     * {@code requestedId} is {@code null} or blank.
     */
    public synchronized ResolutionResult resolve(String requestedId, boolean approved, String resolvedBy, String source) {
        tickExpiry();
        String actor = (resolvedBy == null || resolvedBy.isBlank()) ? "player" : resolvedBy.trim();

        PendingEntry target;
        if (requestedId == null || requestedId.isBlank()) {
            if (pending.isEmpty()) {
                return ResolutionResult.nonePending();
            }
            if (pending.size() > 1) {
                return ResolutionResult.ambiguous(List.copyOf(pending.keySet()));
            }
            target = pending.values().iterator().next();
        } else {
            String key = requestedId.trim().toLowerCase(Locale.ROOT);
            target = pending.get(key);
            if (target == null) {
                return ResolutionResult.notFound(key);
            }
        }

        pending.remove(target.id);
        Instant now = clock.instant();
        Status finalStatus = approved ? Status.APPROVED : Status.DENIED;

        if (approved) {
            Instant grantExpiry = now.plusSeconds(APPROVAL_GRANT_TTL_SECONDS);
            approvedGrants.put(target.id, new ApprovedGrant(target.id, target.action, target.scopeKey, grantExpiry));
        }

        long eventId = publishResolved(target, finalStatus, approved, actor, source);
        return ResolutionResult.resolved(target.toPublicView(finalStatus, actor, now), eventId);
    }

    /**
     * Checks whether a real player's raw chat message is a direct {@code yes}/{@code no} reply
     * when exactly one confirmation prompt is pending.
     */
    public synchronized Optional<ResolutionResult> tryHandleChatReply(String playerName, String rawMessage) {
        tickExpiry();
        if (pending.size() != 1 || rawMessage == null) {
            return Optional.empty();
        }
        String normalized = rawMessage.trim().toLowerCase(Locale.ROOT);
        if (AFFIRMATIVE_REPLIES.contains(normalized)) {
            return Optional.of(resolve(null, true, playerName, "chat_reply"));
        }
        if (NEGATIVE_REPLIES.contains(normalized)) {
            return Optional.of(resolve(null, false, playerName, "chat_reply"));
        }
        return Optional.empty();
    }

    /**
     * Expires any pending confirmations past their TTL and prunes expired approval grants.
     *
     * @return list of expired confirmation IDs
     */
    public synchronized List<String> tickExpiry() {
        Instant now = clock.instant();
        List<String> expiredIds = new ArrayList<>();

        var pendingIter = pending.entrySet().iterator();
        while (pendingIter.hasNext()) {
            PendingEntry entry = pendingIter.next().getValue();
            if (!now.isBefore(entry.expiresAt)) {
                pendingIter.remove();
                expiredIds.add(entry.id);
                publishResolved(entry, Status.EXPIRED, false, "timeout", "expiry");
            }
        }

        approvedGrants.entrySet().removeIf(e -> !now.isBefore(e.getValue().expiresAt));
        return expiredIds;
    }

    /**
     * Checks whether an explicit {@code confirmationId} or a recently approved grant covers the
     * requested scope (e.g., {@code block:minecraft:overworld:10,64,-4} or {@code item:minecraft:beacon}).
     */
    public synchronized boolean isApproved(String confirmationId, String scopeKey) {
        tickExpiry();
        if (confirmationId != null && !confirmationId.isBlank()) {
            String key = confirmationId.trim().toLowerCase(Locale.ROOT);
            ApprovedGrant grant = approvedGrants.get(key);
            if (grant != null) {
                return true;
            }
        }
        if (scopeKey != null && !scopeKey.isBlank()) {
            String normalized = scopeKey.trim();
            for (ApprovedGrant grant : approvedGrants.values()) {
                if (grant.scopeKey.isEmpty() || grant.scopeKey.equalsIgnoreCase(normalized)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns all currently pending confirmation requests.
     */
    public synchronized List<ConfirmationRequest> listPending() {
        tickExpiry();
        List<ConfirmationRequest> result = new ArrayList<>(pending.size());
        for (PendingEntry entry : pending.values()) {
            result.add(entry.toPublicView(Status.PENDING, null, null));
        }
        return List.copyOf(result);
    }

    public synchronized int pendingCount() {
        tickExpiry();
        return pending.size();
    }

    private long publishResolved(PendingEntry entry, Status status, boolean approved, String resolvedBy, String source) {
        if (eventQueue == null) {
            return 0L;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", entry.id);
        payload.put("action", entry.action);
        payload.put("summary", entry.summary);
        if (!entry.scopeKey.isEmpty()) {
            payload.put("scope", entry.scopeKey);
        }
        payload.put("status", status.wireName());
        payload.put("approved", approved);
        payload.put("resolved_by", resolvedBy);
        payload.put("source", source == null ? "command" : source);
        return eventQueue.publish("safety_confirmation_resolved", payload).id();
    }

    public enum Status {
        PENDING("pending"),
        APPROVED("approved"),
        DENIED("denied"),
        EXPIRED("expired");

        private final String wireName;

        Status(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    public record ConfirmationRequest(
            String id,
            String action,
            String summary,
            String scopeKey,
            Map<String, Object> details,
            Instant createdAt,
            Instant expiresAt,
            Status status,
            String resolvedBy,
            Instant resolvedAt
    ) {
    }

    public record ResolutionResult(
            boolean ok,
            String errorCode,
            List<String> pendingIds,
            ConfirmationRequest request,
            long eventId
    ) {
        static ResolutionResult resolved(ConfirmationRequest request, long eventId) {
            return new ResolutionResult(true, null, List.of(), request, eventId);
        }

        static ResolutionResult nonePending() {
            return new ResolutionResult(false, "no_pending_confirmation", List.of(), null, 0L);
        }

        static ResolutionResult notFound(String id) {
            return new ResolutionResult(false, "confirmation_not_found:" + id, List.of(), null, 0L);
        }

        static ResolutionResult ambiguous(List<String> pendingIds) {
            return new ResolutionResult(false, "ambiguous_confirmation", pendingIds, null, 0L);
        }
    }

    private record PendingEntry(
            String id,
            String action,
            String summary,
            String scopeKey,
            Map<String, Object> details,
            Instant createdAt,
            Instant expiresAt
    ) {
        ConfirmationRequest toPublicView(Status status, String resolvedBy, Instant resolvedAt) {
            return new ConfirmationRequest(id, action, summary, scopeKey, details, createdAt, expiresAt, status, resolvedBy, resolvedAt);
        }
    }

    private record ApprovedGrant(
            String id,
            String action,
            String scopeKey,
            Instant expiresAt
    ) {
    }
}
