package dev.aurelia.bridge;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe bounded event ring buffer with monotonically increasing IDs
 * and condition-based long-polling wake-up.
 */
public final class EventQueue {

    public static final int DEFAULT_CAPACITY = 500;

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
     * Appends a new event to the queue and wakes all long-polling waiters.
     */
    public BridgeEvent publish(String type, Map<String, Object> payload) {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("Event type must not be blank");
        }
        Map<String, Object> safePayload = payload == null
                ? Map.of()
                : ErrorHintPolicy.withHintForEvent(type, new LinkedHashMap<>(payload));

        lock.lock();
        try {
            long id = nextEventId++;
            BridgeEvent event = new BridgeEvent(id, type, Instant.now().toString(), safePayload);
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
     * Returns immediately if events strictly newer than {@code sinceId} are queued;
     * otherwise blocks until a new event arrives or {@code timeout} elapses.
     */
    public WaitResult waitForEvents(long sinceId, Duration timeout) throws InterruptedException {
        long remainingNanos = Math.max(0L, timeout.toNanos());

        lock.lock();
        try {
            while (true) {
                List<BridgeEvent> matching = collectAfterLocked(sinceId);
                if (!matching.isEmpty()) {
                    long lastId = matching.get(matching.size() - 1).id();
                    return new WaitResult(matching, lastId, false);
                }
                if (remainingNanos <= 0L) {
                    return new WaitResult(List.of(), nextEventId - 1L, true);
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

    public record BridgeEvent(
            long id,
            String type,
            String timestamp,
            Map<String, Object> payload
    ) {
    }

    public record WaitResult(
            List<BridgeEvent> events,
            long lastId,
            boolean timedOut
    ) {
    }
}
