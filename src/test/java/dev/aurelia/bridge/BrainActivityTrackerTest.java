package dev.aurelia.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class BrainActivityTrackerTest {

    private final AtomicLong nowNanos = new AtomicLong(0L);
    private final BrainActivityTracker tracker = new BrainActivityTracker(
        nowNanos::get
    );

    private void advanceMs(long ms) {
        nowNanos.addAndGet(ms * 1_000_000L);
    }

    @Test
    void parkedWaitResolvesIdleAndEmptyTimeoutGraceStaysIdle() {
        tracker.onSessionJoin();
        tracker.onWaitEntered();

        BrainActivityTracker.BrainActivitySnapshot parked = tracker.snapshot();
        assertNull(parked.explicitStatus());
        assertNull(parked.inferredStatus());
        assertTrue(parked.brainLinkActive());

        tracker.onWaitExited(false);
        advanceMs(2_000L);
        BrainActivityTracker.BrainActivitySnapshot grace = tracker.snapshot();
        assertNull(grace.inferredStatus());
        assertTrue(grace.brainLinkActive());
        assertEquals("idle", tracker.effectiveStatus());
    }

    @Test
    void wakeWithEventsShowsThinkingUntilWaitReentered() {
        tracker.onSessionJoin();
        tracker.onWaitEntered();
        tracker.onWaitExited(true);

        assertEquals("thinking...", tracker.snapshot().inferredStatus());
        advanceMs(5_000L);
        assertEquals("thinking...", tracker.snapshot().inferredStatus());

        tracker.onWaitEntered();
        assertNull(tracker.snapshot().inferredStatus());
        tracker.onWaitExited(false);
        assertNull(tracker.snapshot().inferredStatus());
    }

    @Test
    void toolEndpointLabelsHoldThenFallBackToThinking() {
        tracker.onSessionJoin();
        tracker.onHttpActivity("/world/scan");
        assertEquals("scanning...", tracker.snapshot().inferredStatus());

        advanceMs(4_999L);
        assertEquals("scanning...", tracker.snapshot().inferredStatus());

        advanceMs(2L);
        assertEquals("thinking...", tracker.snapshot().inferredStatus());

        advanceMs(90_000L);
        BrainActivityTracker.BrainActivitySnapshot stale = tracker.snapshot();
        assertNull(stale.inferredStatus());
        assertFalse(stale.brainLinkActive());
        assertEquals("brain paused", tracker.effectiveStatus());

        tracker.onHttpActivity("/world/state");
        BrainActivityTracker.BrainActivitySnapshot restored =
            tracker.snapshot();
        assertEquals("thinking...", restored.inferredStatus());
        assertTrue(restored.brainLinkActive());
    }

    @Test
    void labelMappingCoversReadPlanningAndMetaRoutes() {
        assertEquals(
            "scanning...",
            BrainActivityTracker.labelForPath("/world/scan")
        );
        assertEquals(
            "scanning...",
            BrainActivityTracker.labelForPath("/world/spatial_summary")
        );
        assertEquals(
            "inspecting...",
            BrainActivityTracker.labelForPath("/world/inspect_block")
        );
        assertEquals(
            "inspecting...",
            BrainActivityTracker.labelForPath("/world/inspect_block_api")
        );
        assertEquals(
            "inspecting...",
            BrainActivityTracker.labelForPath("/world/invoke_block_api")
        );
        assertEquals(
            "inspecting...",
            BrainActivityTracker.labelForPath("/container/inspect")
        );
        assertEquals(
            "researching...",
            BrainActivityTracker.labelForPath("/knowledge/recipes/search")
        );
        assertEquals(
            "checking storage...",
            BrainActivityTracker.labelForPath("/storage/search")
        );
        assertEquals(
            "checking quests...",
            BrainActivityTracker.labelForPath("/quests/progress")
        );
        assertEquals(
            "planning build...",
            BrainActivityTracker.labelForPath("/build/bom")
        );
        assertEquals(
            "planning build...",
            BrainActivityTracker.labelForPath("/build/blueprint/create")
        );
        assertEquals(
            "planning build...",
            BrainActivityTracker.labelForPath("/build/schematic/list")
        );
        assertEquals(
            "looking at screen...",
            BrainActivityTracker.labelForPath("/vision/capture_player_view")
        );
        assertEquals(
            "writing skill...",
            BrainActivityTracker.labelForPath("/skills/save")
        );
        assertEquals(
            "writing skill...",
            BrainActivityTracker.labelForPath("/skills/list")
        );
        assertEquals(
            "writing skill...",
            BrainActivityTracker.labelForPath("/skills/host_api")
        );
        assertEquals(
            "thinking...",
            BrainActivityTracker.labelForPath("/world/state")
        );
        assertEquals(
            "thinking...",
            BrainActivityTracker.labelForPath("/memory/world")
        );
        assertEquals(
            "thinking...",
            BrainActivityTracker.labelForPath("/adapters/list")
        );
        assertEquals(
            "thinking...",
            BrainActivityTracker.labelForPath("/mod_api/approvals")
        );
        assertEquals(
            "thinking...",
            BrainActivityTracker.labelForPath("/action/commands")
        );
        assertNull(BrainActivityTracker.labelForPath("/action/move"));
        assertNull(BrainActivityTracker.labelForPath("/build/execute"));
        assertNull(BrainActivityTracker.labelForPath("/events/wait"));
        assertNull(BrainActivityTracker.labelForPath("/health"));
    }

    @Test
    void explicitStatusRespectsTtlClearOnWaitAndIdle() {
        tracker.onSessionJoin();
        tracker.setExplicitStatus("building", 30, true);
        assertEquals("building", tracker.snapshot().explicitStatus());

        advanceMs(29_000L);
        assertEquals("building", tracker.explicitStatus());

        advanceMs(2_000L);
        assertNull(tracker.explicitStatus());

        tracker.setExplicitStatus("researching", 60, false);
        tracker.onWaitEntered();
        assertEquals("researching", tracker.explicitStatus());
        tracker.onWaitExited(false);

        tracker.setExplicitStatus("scanning", 60, true);
        tracker.onWaitEntered();
        assertNull(tracker.explicitStatus());
        tracker.onWaitExited(false);

        tracker.setExplicitStatus("idle", 60, true);
        assertNull(tracker.explicitStatus());

        tracker.setExplicitStatus("x", 0, true);
        assertEquals("x", tracker.explicitStatus());
        advanceMs(500L);
        assertEquals("x", tracker.explicitStatus());
        advanceMs(600L);
        assertNull(tracker.explicitStatus());
    }

    @Test
    void sessionLeaveResetsEverything() {
        tracker.onSessionJoin();
        tracker.setExplicitStatus("building", 60, true);
        tracker.onWaitEntered();
        tracker.onWaitExited(true);

        tracker.onSessionLeave();
        BrainActivityTracker.BrainActivitySnapshot snapshot =
            tracker.snapshot();
        assertNull(snapshot.explicitStatus());
        assertNull(snapshot.inferredStatus());
        assertFalse(snapshot.brainLinkActive());
        assertEquals("brain paused", tracker.effectiveStatus());
    }

    @Test
    void playerEventQueuedPrimesThinkingWhileParked() {
        tracker.onSessionJoin();
        tracker.onWaitEntered();
        tracker.onPlayerEventQueued();

        assertEquals("thinking...", tracker.snapshot().inferredStatus());

        tracker.onWaitExited(true);
        assertEquals("thinking...", tracker.snapshot().inferredStatus());

        tracker.onWaitEntered();
        assertNull(tracker.snapshot().inferredStatus());
    }

    @Test
    void effectiveStatusPrefersExplicitThenInferredThenBaseline() {
        tracker.onSessionJoin();
        assertEquals("idle", tracker.effectiveStatus());

        tracker.onHttpActivity("/world/scan");
        assertEquals("scanning...", tracker.effectiveStatus());

        tracker.setExplicitStatus("building", 60, true);
        assertEquals("building", tracker.effectiveStatus());

        tracker.clearExplicitStatus();
        assertEquals("scanning...", tracker.effectiveStatus());

        advanceMs(5_001L);
        assertEquals("thinking...", tracker.effectiveStatus());

        advanceMs(90_000L);
        assertEquals("brain paused", tracker.effectiveStatus());
    }
}
