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
    void classifiesEventPrioritiesAndDefaultsUnknownToNormal() {
        assertEquals(EventQueue.EventPriority.HIGH, EventQueue.priorityFor("player_chat"));
        assertEquals(EventQueue.EventPriority.HIGH, EventQueue.priorityFor("companion_died"));
        assertEquals(EventQueue.EventPriority.HIGH, EventQueue.priorityFor("survival_alert"));
        assertEquals(EventQueue.EventPriority.NORMAL, EventQueue.priorityFor("action_completed"));
        assertEquals(EventQueue.EventPriority.NORMAL, EventQueue.priorityFor("build_failed"));
        assertEquals(EventQueue.EventPriority.NORMAL, EventQueue.priorityFor("some_future_event"));
        assertEquals(EventQueue.EventPriority.TELEMETRY, EventQueue.priorityFor("companion_chat"));
        assertEquals(EventQueue.EventPriority.TELEMETRY, EventQueue.priorityFor("action_started"));
        assertEquals(EventQueue.EventPriority.TELEMETRY, EventQueue.priorityFor("survival_ate"));
        assertEquals(EventQueue.EventPriority.TELEMETRY, EventQueue.priorityFor("spell_cast"));
    }

    @Test
    void defaultImportantModeSuppressesTelemetryAndAdvancesLastId() throws Exception {
        EventQueue queue = new EventQueue();
        queue.publish("action_started", Map.of("action_id", "act-1")); // id 1 (telemetry)
        queue.publish("spell_cast", Map.of("spell", "fireball"));       // id 2 (telemetry)

        // With timeout=0, only telemetry is present so default important mode returns empty and advances last_id.
        EventQueue.WaitResult emptyResult = queue.waitForEvents(0L, Duration.ZERO);
        assertTrue(emptyResult.timedOut());
        assertTrue(emptyResult.events().isEmpty());
        assertTrue(emptyResult.chatEvents().isEmpty());
        assertEquals(2L, emptyResult.lastId());
        assertEquals(0L, emptyResult.lastChatId());
        assertEquals(2, emptyResult.suppressedTelemetryCount());

        // When telemetry arrives alongside normal + high + chat, player_chat comes first,
        // then other high, then normal; telemetry is suppressed unless include_telemetry=true.
        queue.publish("action_completed", Map.of("action_id", "act-1")); // id 3 (normal)
        queue.publish("survival_alert", Map.of("kind", "lava"));         // id 4 (high)
        queue.publish("companion_chat", Map.of("message", "ok"));        // id 5 (telemetry)
        queue.publish("player_chat", Map.of("message", "hey!"));         // id 6 (high/chat)

        EventQueue.WaitResult important = queue.waitForEvents(2L, Duration.ZERO, EventQueue.WaitMode.IMPORTANT, false);
        assertFalse(important.timedOut());
        assertEquals(3, important.events().size());
        assertEquals("player_chat", important.events().get(0).type());
        assertEquals("survival_alert", important.events().get(1).type());
        assertEquals("action_completed", important.events().get(2).type());
        assertEquals(1, important.chatEvents().size());
        assertEquals(6L, important.chatEvents().get(0).id());
        assertEquals(6L, important.lastId());
        assertEquals(6L, important.lastChatId());
        assertEquals(1, important.suppressedTelemetryCount());

        // mode=all (or include_telemetry=true) includes telemetry with player_chat still ordered first.
        EventQueue.WaitResult all = queue.waitForEvents(2L, Duration.ZERO, EventQueue.WaitMode.ALL, false);
        assertFalse(all.timedOut());
        assertEquals(4, all.events().size());
        assertEquals("player_chat", all.events().get(0).type());
        assertEquals("companion_chat", all.events().get(3).type());
        assertEquals(0, all.suppressedTelemetryCount());
    }

    @Test
    void defaultImportantModeStaysAsleepOnTelemetryUntilImportantEventArrives() throws Exception {
        EventQueue queue = new EventQueue();
        CompletableFuture<EventQueue.WaitResult> waiter = CompletableFuture.supplyAsync(() -> {
            try {
                return queue.waitForEvents(0L, Duration.ofSeconds(5));
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });

        Thread.sleep(60);
        queue.publish("action_started", Map.of("action_id", "act-1")); // id 1 (telemetry)
        queue.publish("survival_ate", Map.of("food", "bread"));          // id 2 (telemetry)
        Thread.sleep(60);
        assertFalse(waiter.isDone(), "waitForEvents in default mode must not wake on telemetry alone");

        queue.publish("action_completed", Map.of("action_id", "act-1")); // id 3 (normal)
        EventQueue.WaitResult result = waiter.get(2, TimeUnit.SECONDS);
        assertFalse(result.timedOut());
        assertEquals(1, result.events().size());
        assertEquals("action_completed", result.events().get(0).type());
        assertEquals(3L, result.lastId());
        assertEquals(2, result.suppressedTelemetryCount());
    }

    @Test
    void chatModeReturnsOnlyPlayerChatAndPreservesMainCursor() throws Exception {
        EventQueue queue = new EventQueue();
        queue.publish("action_failed", Map.of("code", "stuck"));         // id 1 (normal)
        queue.publish("action_started", Map.of("action_id", "act-2"));   // id 2 (telemetry)
        queue.publish("player_chat", Map.of("message", "ping"));         // id 3 (chat)

        EventQueue.WaitResult chat = queue.waitForEvents(0L, Duration.ZERO, EventQueue.WaitMode.CHAT, false);
        assertFalse(chat.timedOut());
        assertEquals(1, chat.events().size());
        assertEquals(1, chat.chatEvents().size());
        assertEquals(3L, chat.events().get(0).id());
        assertEquals(3L, chat.lastChatId());
        assertEquals(0L, chat.lastId(), "mode=chat must not advance main last_id past unread non-chat events");
        assertEquals(0, chat.suppressedTelemetryCount());

        // Subsequent non-blocking chat poll with since_id=3 returns empty and keeps cursors at 3.
        EventQueue.WaitResult emptyChat = queue.waitForEvents(3L, Duration.ZERO, EventQueue.WaitMode.CHAT, false);
        assertTrue(emptyChat.timedOut());
        assertTrue(emptyChat.events().isEmpty());
        assertTrue(emptyChat.chatEvents().isEmpty());
        assertEquals(3L, emptyChat.lastId());
        assertEquals(3L, emptyChat.lastChatId());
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
