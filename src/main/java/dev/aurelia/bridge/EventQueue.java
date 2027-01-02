package dev.aurelia.bridge;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe bounded event ring buffer with monotonically increasing IDs,
 * priority classification, and condition-based long-polling wake-up.
 */
public final class EventQueue {

    public static final int DEFAULT_CAPACITY = 500;

    private static final Set<String> HIGH_PRIORITY_EVENTS = Set.of(
            "player_chat",
            "companion_died",
            "survival_alert",
            "safety_confirmation_requested",
            "mod_api_approval_requested"
    );

    private static final Set<String> TELEMETRY_EVENTS = Set.of(
            "companion_chat",
            "action_started",
            "action_resumed",
            "survival_ate",
            "survival_retreat",
            "combat_engaged",
            "combat_resolved",
            "companion_damaged",
            "spell_cast",
            "teleport_executed",
            "container_transferred",
            "quest_reward_claimed",
            "identity_updated",
            "build_started",
            "build_checkpoint_saved",
            "skill_started",
            "mod_api_invoked"
    );

    private final int capacity;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition eventAvailable = lock.newCondition();
    private final Deque<BridgeEvent> events = new ArrayDeque<>();
    private long nextEventId = 1L;

    public EventQueue() {
        this(DEFAULT_CAPACITY);
    }

    public EventQueue(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("EventQueue capacity must be positive");
        }
        this.capacity = capacity;
    }

    /**
     * Classifies an event type into {@link EventPriority#HIGH}, {@link EventPriority#NORMAL},
     * or {@link EventPriority#TELEMETRY}. Unknown future event types default to {@code NORMAL}
     * so nothing unexpected is silently suppressed.
     */
    public static EventPriority priorityFor(String type) {
        if (type == null || type.isBlank()) {
            return EventPriority.NORMAL;
        }
        String normalized = type.trim().toLowerCase(Locale.ROOT);
        if (HIGH_PRIORITY_EVENTS.contains(normalized)) {
            return EventPriority.HIGH;
        }
        if (TELEMETRY_EVENTS.contains(normalized)) {
            return EventPriority.TELEMETRY;
        }
        return EventPriority.NORMAL;
    }

    /**
     * Appends a new event to the queue and wakes all long-polling waiters.
     */
    public BridgeEvent publish(String type, Map<String, Object> payload) {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("Event type must not be blank");
        }
        Map<String, Object> safePayload = payload == null
                ? Map.of()
                : ErrorHintPolicy.withHintForEvent(type, new LinkedHashMap<>(payload));
        EventPriority priority = priorityFor(type);

        lock.lock();
        try {
            long id = nextEventId++;
            BridgeEvent event = new BridgeEvent(id, type, priority.wireName(), Instant.now().toString(), safePayload);
            if (events.size() >= capacity) {
                events.removeFirst();
            }
            events.addLast(event);
            eventAvailable.signalAll();
            return event;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Default long-poll wait using {@link WaitMode#IMPORTANT} without telemetry.
     */
    public WaitResult waitForEvents(long sinceId, Duration timeout) throws InterruptedException {
        return waitForEvents(sinceId, timeout, WaitMode.IMPORTANT, false);
    }

    /**
     * Waits for events strictly newer than {@code sinceId} according to {@code mode} and
     * {@code includeTelemetry}, returning immediately when {@code timeout} is zero or negative.
     */
    public WaitResult waitForEvents(
            long sinceId,
            Duration timeout,
            WaitMode mode,
            boolean includeTelemetry
    ) throws InterruptedException {
        WaitMode effectiveMode = mode == null ? WaitMode.IMPORTANT : mode;
        if (effectiveMode == WaitMode.IMPORTANT && includeTelemetry) {
            effectiveMode = WaitMode.ALL;
        }
        long remainingNanos = Math.max(0L, timeout.toNanos());

        lock.lock();
        try {
            while (true) {
                List<BridgeEvent> allAfter = collectAfterLocked(sinceId);
                WaitResult ready = buildWaitResult(allAfter, sinceId, effectiveMode, nextEventId - 1L);
                if (ready != null) {
                    return ready;
                }
                if (remainingNanos <= 0L) {
                    return buildTimeoutResult(allAfter, sinceId, effectiveMode, nextEventId - 1L);
                }
                remainingNanos = eventAvailable.awaitNanos(remainingNanos);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the most recently assigned event ID, or {@code 0} if no events have been published.
     */
    public long latestEventId() {
        lock.lock();
        try {
            return nextEventId - 1L;
        } finally {
            lock.unlock();
        }
    }

    private List<BridgeEvent> collectAfterLocked(long sinceId) {
        List<BridgeEvent> result = new ArrayList<>();
        for (BridgeEvent event : events) {
            if (event.id() > sinceId) {
                result.add(event);
            }
        }
        return result;
    }

    private static WaitResult buildWaitResult(
            List<BridgeEvent> allAfter,
            long sinceId,
            WaitMode effectiveMode,
            long latestAssignedId
    ) {
        if (allAfter.isEmpty()) {
            return null;
        }
        if (effectiveMode == WaitMode.CHAT) {
            List<BridgeEvent> chatEvents = new ArrayList<>();
            long lastChatId = sinceId;
            for (BridgeEvent event : allAfter) {
                if ("player_chat".equals(event.type())) {
                    chatEvents.add(event);
                    lastChatId = event.id();
                }
            }
            if (chatEvents.isEmpty()) {
                return null;
            }
            // Keep last_id at sinceId so unread non-chat important events are never skipped.
            return new WaitResult(chatEvents, chatEvents, sinceId, lastChatId, 0, false);
        }

        List<BridgeEvent> chatEvents = new ArrayList<>();
        List<BridgeEvent> otherHigh = new ArrayList<>();
        List<BridgeEvent> normal = new ArrayList<>();
        List<BridgeEvent> telemetry = new ArrayList<>();
        long lastChatId = sinceId;
        int suppressedTelemetry = 0;

        for (BridgeEvent event : allAfter) {
            if ("player_chat".equals(event.type())) {
                chatEvents.add(event);
                lastChatId = event.id();
            } else {
                EventPriority priority = priorityFor(event.type());
                switch (priority) {
                    case HIGH -> otherHigh.add(event);
                    case NORMAL -> normal.add(event);
                    case TELEMETRY -> {
                        if (effectiveMode == WaitMode.ALL) {
                            telemetry.add(event);
                        } else {
                            suppressedTelemetry++;
                        }
                    }
                }
            }
        }

        List<BridgeEvent> ordered = new ArrayList<>(
                chatEvents.size() + otherHigh.size() + normal.size() + telemetry.size()
        );
        ordered.addAll(chatEvents);
        ordered.addAll(otherHigh);
        ordered.addAll(normal);
        if (effectiveMode == WaitMode.ALL) {
            ordered.addAll(telemetry);
        }

        if (ordered.isEmpty()) {
            return null;
        }

        long lastId = allAfter.get(allAfter.size() - 1).id();
        return new WaitResult(ordered, chatEvents, lastId, lastChatId, suppressedTelemetry, false);
    }

    private static WaitResult buildTimeoutResult(
            List<BridgeEvent> allAfter,
            long sinceId,
            WaitMode effectiveMode,
            long latestAssignedId
    ) {
        if (effectiveMode == WaitMode.CHAT) {
            return new WaitResult(List.of(), List.of(), sinceId, sinceId, 0, true);
        }
        int suppressedTelemetry = 0;
        if (effectiveMode == WaitMode.IMPORTANT) {
            for (BridgeEvent event : allAfter) {
                if (priorityFor(event.type()) == EventPriority.TELEMETRY) {
                    suppressedTelemetry++;
                }
            }
        }
        long lastId = allAfter.isEmpty() ? latestAssignedId : allAfter.get(allAfter.size() - 1).id();
        return new WaitResult(List.of(), List.of(), lastId, sinceId, suppressedTelemetry, true);
    }

    public enum EventPriority {
        HIGH("high"),
        NORMAL("normal"),
        TELEMETRY("telemetry");

        private final String wireName;

        EventPriority(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    public enum WaitMode {
        IMPORTANT("important"),
        CHAT("chat"),
        ALL("all");

        private final String wireName;

        WaitMode(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public static WaitMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return IMPORTANT;
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            return switch (normalized) {
                case "important" -> IMPORTANT;
                case "chat" -> CHAT;
                case "all" -> ALL;
                default -> throw new IllegalArgumentException(
                        "mode must be one of: important, chat, all"
                );
            };
        }
    }

    public record BridgeEvent(
            long id,
            String type,
            String priority,
            String timestamp,
            Map<String, Object> payload
    ) {
    }

    public record WaitResult(
            List<BridgeEvent> events,
            List<BridgeEvent> chatEvents,
            long lastId,
            long lastChatId,
            int suppressedTelemetryCount,
            boolean timedOut
    ) {
    }
}
