package dev.aurelia.bridge;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Pure-Java, thread-safe tracker of the Muse brain link lifecycle.
 *
 * <p>It observes {@code GET /events/wait} long-polls and authenticated HTTP tool calls to infer
 * whether Muse is parked and ready ({@code idle}), actively working (endpoint-aware labels or
 * {@code thinking...}), or disconnected ({@code brain paused}). It also stores the explicit status
 * label published through {@code POST /status} and {@code POST /chat/send}.
 *
 * <p>All time arithmetic uses a monotonic {@link LongSupplier} of nanoseconds so unit tests can
 * drive deterministic transitions without sleeping.
 */
public final class BrainActivityTracker {

    public static final long TOOL_LABEL_HOLD_MS = 5_000L;
    public static final long THINKING_CAP_MS = 90_000L;
    public static final long LINK_INACTIVE_MS = 90_000L;
    public static final long WAIT_RECONNECT_GRACE_MS = 4_000L;

    public static final int DEFAULT_EXPLICIT_TTL_SECONDS = 60;
    public static final int MIN_EXPLICIT_TTL_SECONDS = 1;
    public static final int MAX_EXPLICIT_TTL_SECONDS = 120;
    public static final int MAX_EXPLICIT_STATUS_LENGTH = 64;

    public static final String STATUS_IDLE = "idle";
    public static final String STATUS_THINKING = "thinking...";
    public static final String STATUS_BRAIN_PAUSED = "brain paused";

    private static final long TOOL_LABEL_HOLD_NANOS =
        TOOL_LABEL_HOLD_MS * 1_000_000L;
    private static final long THINKING_CAP_NANOS = THINKING_CAP_MS * 1_000_000L;
    private static final long LINK_INACTIVE_NANOS =
        LINK_INACTIVE_MS * 1_000_000L;
    private static final long WAIT_RECONNECT_GRACE_NANOS =
        WAIT_RECONNECT_GRACE_MS * 1_000_000L;
    private static final long NEVER = Long.MIN_VALUE;

    private final LongSupplier nanos;

    private final AtomicInteger activeWaiters = new AtomicInteger(0);
    private final AtomicLong lastWaitCompletedWithWorkNanos = new AtomicLong(
        NEVER
    );
    private final AtomicLong lastWaitTimedOutEmptyNanos = new AtomicLong(NEVER);
    private final AtomicLong lastHttpActivityNanos = new AtomicLong(NEVER);
    private final AtomicLong lastToolNanos = new AtomicLong(NEVER);
    private final AtomicReference<String> lastToolLabel = new AtomicReference<>(
        null
    );
    private final AtomicLong lastPlayerEventNanos = new AtomicLong(NEVER);

    private final AtomicReference<String> explicitStatus =
        new AtomicReference<>(null);
    private final AtomicLong explicitExpiresNanos = new AtomicLong(NEVER);
    private final AtomicBoolean explicitClearOnWait = new AtomicBoolean(false);
    private final AtomicBoolean linkLive = new AtomicBoolean(false);

    public BrainActivityTracker() {
        this(System::nanoTime);
    }

    public BrainActivityTracker(LongSupplier nanos) {
        this.nanos = Objects.requireNonNull(nanos, "nanos");
    }

    /**
     * Marks the brain link live and clears transient activity state on {@code POST /session/join}.
     */
    public void onSessionJoin() {
        long now = nanos.getAsLong();
        linkLive.set(true);
        activeWaiters.set(0);
        lastHttpActivityNanos.set(now);
        lastWaitCompletedWithWorkNanos.set(NEVER);
        lastWaitTimedOutEmptyNanos.set(NEVER);
        lastPlayerEventNanos.set(NEVER);
        lastToolNanos.set(NEVER);
        lastToolLabel.set(null);
        clearExplicitStatus();
    }

    /**
     * Resets all tracker state on {@code POST /session/leave}.
     */
    public void onSessionLeave() {
        linkLive.set(false);
        activeWaiters.set(0);
        lastHttpActivityNanos.set(NEVER);
        lastWaitCompletedWithWorkNanos.set(NEVER);
        lastWaitTimedOutEmptyNanos.set(NEVER);
        lastPlayerEventNanos.set(NEVER);
        lastToolNanos.set(NEVER);
        lastToolLabel.set(null);
        clearExplicitStatus();
    }

    /**
     * Records any authenticated non-{@code /health} request for link liveness and, when the route is
     * a read/planning/meta tool route, starts its endpoint-aware label hold.
     */
    public void onHttpActivity(String path) {
        long now = nanos.getAsLong();
        lastHttpActivityNanos.set(now);
        if (
            path == null ||
            "/events/wait".equals(path) ||
            "/health".equals(path)
        ) {
            return;
        }
        String label = labelForPath(path);
        if (label != null) {
            lastToolLabel.set(label);
            lastToolNanos.set(now);
        }
    }

    /**
     * Marks the start of a {@code GET /events/wait} long-poll. Re-entering the wait clears inferred
     * thinking state and, when configured, the explicit status label.
     */
    public void onWaitEntered() {
        long now = nanos.getAsLong();
        activeWaiters.incrementAndGet();
        lastHttpActivityNanos.set(now);
        lastWaitCompletedWithWorkNanos.set(NEVER);
        lastPlayerEventNanos.set(NEVER);
        lastToolNanos.set(NEVER);
        lastToolLabel.set(null);
        if (explicitClearOnWait.get()) {
            clearExplicitStatus();
        }
    }

    /**
     * Marks the end of a {@code GET /events/wait} long-poll. {@code hadWork} is {@code true} when the
     * wait returned events or an {@code opportunity_snapshot}.
     */
    public void onWaitExited(boolean hadWork) {
        long now = nanos.getAsLong();
        activeWaiters.updateAndGet(current -> Math.max(0, current - 1));
        lastHttpActivityNanos.set(now);
        if (hadWork) {
            lastWaitCompletedWithWorkNanos.set(now);
        } else {
            lastWaitTimedOutEmptyNanos.set(now);
        }
    }

    /**
     * Primes {@code thinking...} immediately when a real player queues an event (for example chat),
     * without waiting for the network round-trip to wake {@code GET /events/wait}.
     */
    public void onPlayerEventQueued() {
        lastPlayerEventNanos.set(nanos.getAsLong());
    }

    /**
     * Stores an explicit status label with a clamped TTL. Blank values and {@code "idle"} clear it.
     */
    public void setExplicitStatus(
        String status,
        int ttlSeconds,
        boolean clearOnWait
    ) {
        String normalized = status == null ? "" : status.trim();
        if (normalized.isEmpty() || STATUS_IDLE.equalsIgnoreCase(normalized)) {
            clearExplicitStatus();
            return;
        }
        if (normalized.length() > MAX_EXPLICIT_STATUS_LENGTH) {
            normalized = normalized.substring(0, MAX_EXPLICIT_STATUS_LENGTH);
        }
        int clampedTtl = Math.clamp(
            ttlSeconds,
            MIN_EXPLICIT_TTL_SECONDS,
            MAX_EXPLICIT_TTL_SECONDS
        );
        long now = nanos.getAsLong();
        explicitStatus.set(normalized);
        explicitExpiresNanos.set(now + clampedTtl * 1_000_000_000L);
        explicitClearOnWait.set(clearOnWait);
    }

    /**
     * Clears the explicit status label and its TTL/clear-on-wait metadata.
     */
    public void clearExplicitStatus() {
        explicitStatus.set(null);
        explicitExpiresNanos.set(NEVER);
        explicitClearOnWait.set(false);
    }

    /**
     * Returns the active explicit status label, lazily clearing it once its TTL has elapsed.
     */
    public String explicitStatus() {
        String current = explicitStatus.get();
        if (current == null) {
            return null;
        }
        long expires = explicitExpiresNanos.get();
        if (expires != NEVER && nanos.getAsLong() > expires) {
            clearExplicitStatus();
            return null;
        }
        return current;
    }

    /**
     * Returns the inferred status label ({@code null} when parked/idle or paused).
     */
    public String inferredStatus() {
        return inferredStatus(nanos.getAsLong());
    }

    /**
     * Returns whether the brain link is currently considered active.
     */
    public boolean brainLinkActive() {
        return brainLinkActive(nanos.getAsLong());
    }

    /**
     * Returns the tracker's effective status: explicit, else inferred, else {@code idle}.
     */
    public String effectiveStatus() {
        String explicit = explicitStatus();
        if (explicit != null) {
            return explicit;
        }
        String inferred = inferredStatus();
        if (inferred != null) {
            return inferred;
        }
        return brainLinkActive() ? STATUS_IDLE : STATUS_BRAIN_PAUSED;
    }

    /**
     * Returns a lightweight snapshot consumed by the server-side status resolver.
     */
    public BrainActivitySnapshot snapshot() {
        long now = nanos.getAsLong();
        return new BrainActivitySnapshot(
            explicitStatus(),
            inferredStatus(now),
            brainLinkActive(now)
        );
    }

    private String inferredStatus(long now) {
        String label = lastToolLabel.get();
        long toolNanos = lastToolNanos.get();
        if (
            label != null &&
            toolNanos != NEVER &&
            now - toolNanos <= TOOL_LABEL_HOLD_NANOS
        ) {
            return label;
        }
        long waitWorkNanos = lastWaitCompletedWithWorkNanos.get();
        long playerEventNanos = lastPlayerEventNanos.get();
        long anchor = Math.max(
            waitWorkNanos,
            Math.max(toolNanos, playerEventNanos)
        );
        if (anchor == NEVER || now - anchor > THINKING_CAP_NANOS) {
            return null;
        }
        boolean playerEventOverride =
            playerEventNanos != NEVER &&
            now - playerEventNanos <= THINKING_CAP_NANOS;
        if (activeWaiters.get() == 0 || playerEventOverride) {
            return STATUS_THINKING;
        }
        return null;
    }

    private boolean brainLinkActive(long now) {
        if (!linkLive.get()) {
            return false;
        }
        if (activeWaiters.get() > 0) {
            return true;
        }
        long lastHttp = lastHttpActivityNanos.get();
        if (lastHttp != NEVER && now - lastHttp <= LINK_INACTIVE_NANOS) {
            return true;
        }
        long lastEmptyTimeout = lastWaitTimedOutEmptyNanos.get();
        return (
            lastEmptyTimeout != NEVER &&
            now - lastEmptyTimeout <= WAIT_RECONNECT_GRACE_NANOS
        );
    }

    /**
     * Maps a non-wait HTTP route to its endpoint-aware activity label, or {@code null} when the route
     * is an action route already surfaced by {@code ActionRunner} or a meta route without a label.
     */
    public static String labelForPath(String path) {
        if (path == null) {
            return null;
        }
        if (
            path.equals("/world/scan") || path.equals("/world/spatial_summary")
        ) {
            return "scanning...";
        }
        if (
            path.equals("/world/inspect_block") ||
            path.equals("/world/inspect_block_api") ||
            path.equals("/world/invoke_block_api") ||
            path.equals("/container/inspect")
        ) {
            return "inspecting...";
        }
        if (path.startsWith("/knowledge/")) {
            return "researching...";
        }
        if (path.equals("/storage/search")) {
            return "checking storage...";
        }
        if (path.startsWith("/quests/")) {
            return "checking quests...";
        }
        if (
            path.startsWith("/build/blueprint/") ||
            path.startsWith("/build/schematic/") ||
            path.equals("/build/bom") ||
            path.equals("/build/preview")
        ) {
            return "planning build...";
        }
        if (path.startsWith("/vision/")) {
            return "looking at screen...";
        }
        if (
            path.equals("/skills/save") ||
            path.equals("/skills/list") ||
            path.equals("/skills/host_api")
        ) {
            return "writing skill...";
        }
        if (
            path.equals("/world/state") ||
            path.equals("/memory/world") ||
            path.startsWith("/adapters/") ||
            path.equals("/mod_api/approvals") ||
            path.equals("/action/commands")
        ) {
            return STATUS_THINKING;
        }
        return null;
    }

    /**
     * Lightweight snapshot consumed by {@code CompanionStatusResolver} every server tick.
     */
    public record BrainActivitySnapshot(
        String explicitStatus,
        String inferredStatus,
        boolean brainLinkActive
    ) {
        public static final BrainActivitySnapshot EMPTY =
            new BrainActivitySnapshot(null, null, false);
    }
}
