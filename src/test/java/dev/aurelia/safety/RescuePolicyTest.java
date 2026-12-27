package dev.aurelia.safety;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RescuePolicyTest {

    private static final long NOW = 1_000_000L;

    @Test
    void rejectsDeadOrAwaitingRespawnCompanion() {
        RescuePolicy.RescueDecision dead = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "owner_request", "spawn", false, true, false, false,
                0L, 0L, 0L, false, true, true, 120, 10, NOW
        ));
        assertFalse(dead.allowed());
        assertEquals(RescuePolicy.CODE_COMPANION_DEAD, dead.code());
    }

    @Test
    void blocksCombatAndRecentDamageWindow() {
        RescuePolicy.RescueDecision activeCombat = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "stuck", "spawn", true, false, true, false,
                0L, 0L, NOW - 1000L, true, true, true, 120, 10, NOW
        ));
        assertFalse(activeCombat.allowed());
        assertEquals(RescuePolicy.CODE_IN_COMBAT, activeCombat.code());

        RescuePolicy.RescueDecision recentHit = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "stuck", "spawn", true, false, false, false,
                NOW - 4500L, 0L, NOW - 1000L, true, true, true, 120, 10, NOW
        ));
        assertFalse(recentHit.allowed());
        assertEquals(RescuePolicy.CODE_IN_COMBAT, recentHit.code());
        assertEquals(6, recentHit.retryAfterSeconds());
    }

    @Test
    void enforcesCooldownBetweenRescues() {
        RescuePolicy.RescueDecision cooling = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "stuck", "spawn", true, false, false, false,
                0L, NOW - 30_000L, NOW - 1000L, true, true, true, 120, 10, NOW
        ));
        assertFalse(cooling.allowed());
        assertEquals(RescuePolicy.CODE_RESCUE_COOLDOWN, cooling.code());
        assertEquals(90, cooling.retryAfterSeconds());
    }

    @Test
    void stuckReasonRequiresVerifiedStuckState() {
        RescuePolicy.RescueDecision notStuck = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "stuck", "spawn", true, false, false, false,
                0L, 0L, NOW - 120_000L, false, true, true, 120, 10, NOW
        ));
        assertFalse(notStuck.allowed());
        assertEquals(RescuePolicy.CODE_NOT_STUCK, notStuck.code());

        RescuePolicy.RescueDecision recentEvent = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "stuck", "unstuck", true, false, false, false,
                0L, 0L, NOW - 5_000L, false, false, false, 120, 10, NOW
        ));
        assertTrue(recentEvent.allowed());
        assertTrue(recentEvent.verifiedStuck());

        RescuePolicy.RescueDecision trapped = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "stuck", "spawn", true, false, false, false,
                0L, 0L, 0L, true, false, false, 120, 10, NOW
        ));
        assertTrue(trapped.allowed());
        assertTrue(trapped.verifiedStuck());
    }

    @Test
    void ownerRequestRequiresTrustOrConfirmation() {
        RescuePolicy.RescueDecision denied = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "owner_request", "spawn", true, false, false, false,
                0L, 0L, 0L, false, false, false, 120, 10, NOW
        ));
        assertFalse(denied.allowed());
        assertEquals(RescuePolicy.CODE_OWNER_CONFIRMATION_REQUIRED, denied.code());
        assertTrue(denied.requiresConfirmation());
        assertEquals("rescue", denied.scope());

        RescuePolicy.RescueDecision trusted = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "owner_request", "spawn", true, false, false, false,
                0L, 0L, 0L, false, true, false, 120, 10, NOW
        ));
        assertTrue(trusted.allowed());

        RescuePolicy.RescueDecision confirmed = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "owner_request", "unstuck", true, false, false, false,
                0L, 0L, 0L, false, false, true, 120, 10, NOW
        ));
        assertTrue(confirmed.allowed());
    }

    @Test
    void rejectsInvalidReasonAndMode() {
        RescuePolicy.RescueDecision badReason = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "bored", "spawn", true, false, false, false,
                0L, 0L, 0L, true, true, true, 120, 10, NOW
        ));
        assertEquals(RescuePolicy.CODE_INVALID_REASON, badReason.code());

        RescuePolicy.RescueDecision badMode = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                "stuck", "nether", true, false, false, false,
                0L, 0L, 0L, true, true, true, 120, 10, NOW
        ));
        assertEquals(RescuePolicy.CODE_INVALID_MODE, badMode.code());
    }
}
