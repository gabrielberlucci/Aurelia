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

    @Test
    void requiresLineOfSightForPassiveAutoCombatAndRespectsReengageCooldown() {
        // Passive cave mob without LOS is ignored
        assertFalse(CombatTactics.shouldConsiderThreat(false, false, false, true, true, false, false));
        // Passive mob with LOS engages when autoCombat is on and cooldown expired
        assertTrue(CombatTactics.shouldConsiderThreat(false, false, false, true, true, true, false));
        // Re-engage cooldown suppresses passive hostiles and mobs targeting real players
        assertFalse(CombatTactics.shouldConsiderThreat(false, false, false, true, true, true, true));
        assertFalse(CombatTactics.shouldConsiderThreat(false, false, true, false, true, true, true));
        // Mob targeting real player requires LOS and autoCombat
        assertFalse(CombatTactics.shouldConsiderThreat(false, false, true, false, true, false, false));
        assertTrue(CombatTactics.shouldConsiderThreat(false, false, true, false, true, true, false));
        assertFalse(CombatTactics.shouldConsiderThreat(false, false, true, false, false, true, false));
        // Direct attackers and mobs targeting the companion bypass LOS, autoCombat, and cooldown
        assertTrue(CombatTactics.shouldConsiderThreat(true, false, false, true, false, false, true));
        assertTrue(CombatTactics.shouldConsiderThreat(false, true, false, true, false, false, true));
    }

    @Test
    void retainsCurrentTargetWithLosGraceAndRadiusMargin() {
        // Inactive or non-current entity is never retained via hysteresis
        assertFalse(CombatTactics.shouldKeepCurrentTarget(false, true, 5.0, 16.0, true, 0));
        assertFalse(CombatTactics.shouldKeepCurrentTarget(true, false, 5.0, 16.0, true, 0));

        // Kept within combatRadius + DISENGAGE_RADIUS_MARGIN (16 + 2 = 18) with LOS
        assertTrue(CombatTactics.shouldKeepCurrentTarget(true, true, 18.0, 16.0, true, 25));
        // Dropped beyond radius + margin
        assertFalse(CombatTactics.shouldKeepCurrentTarget(true, true, 18.01, 16.0, true, 0));

        // Kept during temporary LOS loss (< 20 ticks), dropped at 20 ticks
        assertTrue(CombatTactics.shouldKeepCurrentTarget(true, true, 10.0, 16.0, false, 0));
        assertTrue(CombatTactics.shouldKeepCurrentTarget(true, true, 10.0, 16.0, false, 19));
        assertFalse(CombatTactics.shouldKeepCurrentTarget(true, true, 10.0, 16.0, false, 20));
    }

    @Test
    void excludesOccludedGlassWallMobsAndPassiveEnemiesFromCombatAndRetreat() {
        // Enemy visible through glass/fence (hasLineOfSight=true) but physically occluded (physicallyClear=false):
        // must NOT trigger fresh combat engagement or survival retreat!
        assertFalse(CombatTactics.shouldConsiderThreat(false, false, false, true, true, true, false, false));
        assertFalse(CombatTactics.shouldContributeToSurvivalRetreat(false, false, false, true, true, false, false));
        // Even a creeper sealed behind glass cannot trigger phantom retreat
        assertFalse(CombatTactics.shouldContributeToSurvivalRetreat(false, false, false, true, true, true, false));

        // Neutral/passive modded Enemy not targeting companion/owner and not aggressive: must NOT trigger retreat
        assertFalse(CombatTactics.shouldContributeToSurvivalRetreat(false, false, false, true, false, false, true));

        // Reachable actively hostile attacker or imminent reachable creeper STILL triggers retreat
        assertTrue(CombatTactics.shouldContributeToSurvivalRetreat(false, true, false, true, true, false, true));
        assertTrue(CombatTactics.shouldContributeToSurvivalRetreat(false, false, false, true, false, true, true));
        assertTrue(CombatTactics.shouldContributeToSurvivalRetreat(true, false, false, true, true, false, true));
    }
}
