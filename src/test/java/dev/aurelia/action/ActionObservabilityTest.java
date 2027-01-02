package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionObservabilityTest {

    @Test
    void followStuckStreakEscalatesAfterThreeConsecutiveUnrecoveredFailures() {
        FollowAction.StuckStreakTracker tracker = new FollowAction.StuckStreakTracker(
                FollowAction.MAX_CONSECUTIVE_FAILURES,
                FollowAction.REPLAN_COOLDOWN_TICKS,
                FollowAction.REPLAN_RESET_MOVE_SQ
        );

        FollowAction.StuckDecision d1 = tracker.recordFailure(10.0, 64.0, 10.0, "path_unreachable", "blocked");
        assertTrue(d1.willRetry());
        assertEquals(1, d1.consecutiveFailures());
        assertEquals(FollowAction.REPLAN_COOLDOWN_TICKS, tracker.cooldownTicks());
        assertTrue(tracker.isStuck());

        // Still in cooldown if target barely moves (< 1.5 blocks)
        assertTrue(tracker.tickCooldown(10.5, 64.0, 10.5));
        assertEquals(FollowAction.REPLAN_COOLDOWN_TICKS - 1, tracker.cooldownTicks());

        FollowAction.StuckDecision d2 = tracker.recordFailure(10.2, 64.0, 10.2, "path_unreachable", "blocked");
        assertTrue(d2.willRetry());
        assertEquals(2, d2.consecutiveFailures());

        FollowAction.StuckDecision d3 = tracker.recordFailure(10.1, 64.0, 10.1, "path_unreachable", "blocked");
        assertFalse(d3.willRetry());
        assertEquals(3, d3.consecutiveFailures());
        assertEquals(0, tracker.cooldownTicks());
    }

    @Test
    void followStuckStreakResetsWhenTargetMovesMaterially() {
        FollowAction.StuckStreakTracker tracker = new FollowAction.StuckStreakTracker(3, 40, 1.5 * 1.5);

        tracker.recordFailure(0.0, 64.0, 0.0, "stuck", "wall");
        tracker.recordFailure(0.2, 64.0, 0.2, "stuck", "wall");
        assertEquals(2, tracker.consecutiveFailures());

        // Target moves >= 1.5 blocks -> cooldown ends immediately and streak resets
        assertFalse(tracker.tickCooldown(3.0, 64.0, 0.0));
        assertEquals(0, tracker.consecutiveFailures());
        assertFalse(tracker.isStuck());
        assertNull(tracker.lastErrorCode());

        // Moving target directly on failure also resets count before incrementing
        tracker.recordFailure(3.0, 64.0, 0.0, "stuck", "wall");
        tracker.recordFailure(3.0, 64.0, 0.0, "stuck", "wall");
        FollowAction.StuckDecision resetFail = tracker.recordFailure(6.0, 64.0, 0.0, "stuck", "new wall");
        assertTrue(resetFail.willRetry());
        assertEquals(1, resetFail.consecutiveFailures());
    }

    @Test
    void actionRunnerSummaryPreservesSuspendedStateAndAllowsNullReasonInBridgeState() {
        BridgeState bridgeState = new BridgeState("1.2.0", BridgeState.AutonomyMode.PARTNER, new EventQueue());

        Map<String, Object> running = ActionObservabilitySupport.buildActionSummary(
                "act-1", "follow", "following", 25, false, false, null,
                Map.of("player", "Owner"), Map.of("stuck", false, "consecutive_failures", 0)
        );
        bridgeState.setActiveActionSummary(running);
        Map<String, Object> storedRunning = bridgeState.activeActionSummary();
        assertNotNull(storedRunning);
        assertEquals("act-1", storedRunning.get("id"));
        assertEquals("following", storedRunning.get("status"));
        assertEquals(25, storedRunning.get("elapsed_ticks"));
        assertEquals(false, storedRunning.get("suspended"));
        assertNull(storedRunning.get("suspended_reason"));

        Map<String, Object> suspended = ActionObservabilitySupport.buildActionSummary(
                "act-1", "follow", "following", 40, false, true, "combat",
                Map.of("player", "Owner"), Map.of("stuck", false, "consecutive_failures", 0)
        );
        bridgeState.setActiveActionSummary(suspended);
        Map<String, Object> storedSuspended = bridgeState.activeActionSummary();
        assertNotNull(storedSuspended);
        assertEquals("suspended", storedSuspended.get("status"));
        assertEquals(true, storedSuspended.get("suspended"));
        assertEquals("combat", storedSuspended.get("suspended_reason"));

        Map<String, Object> survivalSuspended = ActionObservabilitySupport.buildActionSummary(
                "act-1", "follow", "following", 55, false, true, "survival:escape_lava",
                Map.of("player", "Owner"), Map.of()
        );
        assertEquals("survival:escape_lava", survivalSuspended.get("suspended_reason"));
    }

    @Test
    void actionStuckPayloadIncludesUniformEnvelopeAndFollowConvenienceFields() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("consecutive_failures", 2);
        details.put("target_distance", 9.75);
        details.put("target_position", Map.of("x", 10.0, "y", 64.0, "z", -2.0));
        details.put("will_retry", true);

        Map<String, Object> payload = ActionObservabilitySupport.buildActionStuckPayload(
                "act-9",
                "follow",
                "path_unreachable",
                "No safe path to target",
                "minecraft:overworld",
                Map.of("x", 0.5, "y", 64.0, "z", -2.0),
                details
        );

        assertEquals("act-9", payload.get("action_id"));
        assertEquals("follow", payload.get("type"));
        assertEquals("path_unreachable", payload.get("code"));
        assertEquals("No safe path to target", payload.get("reason"));
        assertEquals(2, payload.get("consecutive_failures"));
        assertEquals(9.75, payload.get("target_distance"));
        assertEquals(true, payload.get("will_retry"));
        assertNotNull(payload.get("target_position"));
        assertNotNull(payload.get("position"));
        assertNotNull(payload.get("details"));
        String hint = String.valueOf(payload.get("hint"));
        assertTrue(hint.contains("/skills/run"));
        assertTrue(hint.contains("/skills/host_api"));
    }

    @Test
    void stuckEventThrottleDeduplicatesWithinCooldownUnlessTerminalOrNewCode() {
        ActionObservabilitySupport.StuckEventThrottle throttle = new ActionObservabilitySupport.StuckEventThrottle(40);

        assertTrue(throttle.shouldEmit("act-1", "stuck", 10, true));
        assertFalse(throttle.shouldEmit("act-1", "stuck", 20, true));
        assertTrue(throttle.shouldEmit("act-1", "block_break_failed", 25, true));
        assertFalse(throttle.shouldEmit("act-1", "block_break_failed", 50, true));
        assertTrue(throttle.shouldEmit("act-1", "block_break_failed", 65, true));
        // Terminal failure (willRetry=false) always emits immediately
        assertTrue(throttle.shouldEmit("act-1", "block_break_failed", 66, false));
    }

    @Test
    void actionSummaryKeepsSocialPausedFalseForSchemaCompatibility() {
        Map<String, Object> summary = ActionObservabilitySupport.buildActionSummary(
                "act-42", "move", "moving", 12, false, false, null, Map.of(), Map.of()
        );
        assertEquals(false, summary.get("social_paused"));
        assertEquals("moving", summary.get("status"));
    }
}
