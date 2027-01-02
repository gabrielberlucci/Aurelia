package dev.aurelia.bridge;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventQueueTest {

    @Test
    void assignsMonotonicIdsAndFiltersBySinceId() throws Exception {
        EventQueue queue = new EventQueue();
        EventQueue.BridgeEvent first = queue.publish("player_chat", Map.of("message", "one"));
        EventQueue.BridgeEvent second = queue.publish("player_chat", Map.of("message", "two"));
        EventQueue.BridgeEvent third = queue.publish("autonomy_changed", Map.of("mode", "assist"));

        assertEquals(1L, first.id());
        assertEquals(2L, second.id());
        assertEquals(3L, third.id());
        assertEquals(3L, queue.latestEventId());

        EventQueue.WaitResult result = queue.waitForEvents(1L, Duration.ofSeconds(1));
        assertFalse(result.timedOut());
        assertEquals(2, result.events().size());
        assertEquals(2L, result.events().get(0).id());
        assertEquals(3L, result.events().get(1).id());
        assertEquals(3L, result.lastId());
    }

    @Test
    void evictsOldestEventsWhenCapacityIsExceeded() throws Exception {
        EventQueue queue = new EventQueue(2);
        queue.publish("a", Map.of());
        queue.publish("b", Map.of());
        queue.publish("c", Map.of());

        EventQueue.WaitResult result = queue.waitForEvents(0L, Duration.ofSeconds(1));
        assertFalse(result.timedOut());
        assertEquals(2, result.events().size());
        assertEquals("b", result.events().get(0).type());
        assertEquals("c", result.events().get(1).type());
        assertEquals(3L, result.lastId());
    }

    @Test
    void timesOutCleanlyWhenNoEventsArrive() throws Exception {
        EventQueue queue = new EventQueue();
        EventQueue.WaitResult result = queue.waitForEvents(0L, Duration.ofMillis(120));
        assertTrue(result.timedOut());
        assertTrue(result.events().isEmpty());
        assertEquals(0L, result.lastId());
    }

    @Test
    void failureEventsCarryHintsWhileSuccessEventsStayLean() {
        EventQueue queue = new EventQueue();
        EventQueue.BridgeEvent failed = queue.publish("build_failed", Map.of(
                "code", "out_of_reach",
                "reason", "Build position is outside reach"
        ));
        assertTrue(String.valueOf(failed.payload().get("hint")).contains("Move the companion"));

        EventQueue.BridgeEvent ok = queue.publish("build_completed", Map.of("build_id", "bld-1"));
        assertFalse(ok.payload().containsKey("hint"));
    }

    @Test
    void wakesUpImmediatelyWhenEventIsPublishedConcurrently() throws Exception {
        EventQueue queue = new EventQueue();
        CompletableFuture<EventQueue.WaitResult> waiter = CompletableFuture.supplyAsync(() -> {
            try {
                return queue.waitForEvents(0L, Duration.ofSeconds(5));
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });

        Thread.sleep(80);
        long startNanos = System.nanoTime();
        queue.publish("player_chat", Map.of("player", "Tester", "message", "hello"));

        EventQueue.WaitResult result = waiter.get(2, TimeUnit.SECONDS);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        assertFalse(result.timedOut());
        assertEquals(1, result.events().size());
        assertEquals("player_chat", result.events().get(0).type());
        assertTrue(elapsedMs < 1000, "Expected prompt wake-up, took " + elapsedMs + "ms");
    }
}
