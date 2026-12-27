package dev.aurelia.combat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CombatTacticsTest {

    @Test
    void usesRangedBeyondRangedMinDistanceWithLineOfSightAndAmmo() {
        assertTrue(CombatTactics.shouldUseRanged(6.0, 0.0, true, true, false, false, 0));
        assertFalse(CombatTactics.shouldUseRanged(6.0, 0.0, false, true, false, false, 0));
        assertFalse(CombatTactics.shouldUseRanged(6.0, 0.0, true, false, false, false, 0));
    }

    @Test
    void fallsBackToRangedInDeadZoneWhenElevatedOrUnreachable() {
        // Inside dead zone (3.6 < dist <= 5.5), flat and recently reachable -> stay melee
        assertFalse(CombatTactics.shouldUseRanged(4.5, 0.5, true, true, false, false, 0));
        assertFalse(CombatTactics.shouldUseRanged(4.5, 1.8, true, true, false, false, 14));

        // Strongly elevated (deltaY > 1.8) -> switch to ranged
        assertTrue(CombatTactics.shouldUseRanged(4.5, 1.81, true, true, false, false, 0));

        // Unreachable by melee for >= 15 ticks -> switch to ranged
        assertTrue(CombatTactics.shouldUseRanged(4.5, 0.2, true, true, false, false, 15));

        // At or inside melee reach (<= 3.6) -> stay melee even if elevated or stuck counter is high
        assertFalse(CombatTactics.shouldUseRanged(3.6, 2.5, true, true, false, false, 20));
    }

    @Test
    void keepsBowChargingHysteresisUntilTargetClosesIntoStandingMeleeReach() {
        // Keep charging while inside dead zone or above standing melee deltaY
        assertTrue(CombatTactics.shouldUseRanged(4.2, 0.0, true, true, false, true, 0));
        assertTrue(CombatTactics.shouldUseRanged(3.2, 1.6, true, true, false, true, 0));

        // Abort when target closes into standing melee reach (dist <= 3.6 && deltaY <= 1.5)
        assertFalse(CombatTactics.shouldUseRanged(3.6, 1.5, true, true, false, true, 0));
        assertFalse(CombatTactics.shouldUseRanged(2.8, 0.0, true, true, false, true, 0));

        // Abort when line of sight is lost
        assertFalse(CombatTactics.shouldUseRanged(4.5, 2.0, false, true, false, true, 20));
    }

    @Test
    void forcesMeleeAgainstProjectileImmuneTargets() {
        // Powered Wither (Phase 2): never start or continue ranged
        assertFalse(CombatTactics.shouldUseRanged(8.0, 2.5, true, true, true, false, 30));
        assertFalse(CombatTactics.shouldUseRanged(8.0, 2.5, true, true, true, true, 30));
    }

    @Test
    void triggersJumpForModeratelyElevatedCloseMeleeTargets() {
        assertTrue(CombatTactics.shouldJumpForMeleeReach(2.5, 1.2, true));
        assertTrue(CombatTactics.shouldJumpForMeleeReach(3.6, 0.61, true));
        assertTrue(CombatTactics.shouldJumpForMeleeReach(3.6, 2.2, true));

        // Boundaries and negative cases
        assertFalse(CombatTactics.shouldJumpForMeleeReach(2.5, 1.2, false));
        assertFalse(CombatTactics.shouldJumpForMeleeReach(3.61, 1.2, true));
        assertFalse(CombatTactics.shouldJumpForMeleeReach(2.5, 0.6, true));
        assertFalse(CombatTactics.shouldJumpForMeleeReach(2.5, 2.21, true));
    }
}
