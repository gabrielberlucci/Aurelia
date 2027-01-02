package dev.aurelia.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DropBallisticsTest {

    @Test
    void exactDiscreteItemEntitySimulationHitsTargetAcrossDistancesAndHeights() {
        double[][] cases = {
                // startX, startY, startZ, targetX, targetY, targetZ
                {0.5, 65.32, 0.5, 1.5, 64.5, 0.5},     // 1 block away (adjacent water pool)
                {0.5, 65.32, 0.5, 3.5, 64.5, 0.5},     // 3 blocks away (AE2 Fluix pool)
                {0.5, 65.32, 0.5, 2.5, 64.15, 2.5},    // diagonal floor under anvil
                {10.2, 70.32, -4.8, 14.5, 70.5, -2.5}, // level long toss
                {-3.0, 64.32, 8.0, -5.5, 66.0, 9.5},   // upward toss onto shelf
        };

        for (double[] c : cases) {
            DropBallistics.LaunchSolution sol = DropBallistics.computeVelocity(
                    c[0], c[1], c[2], c[3], c[4], c[5]
            );
            double x = c[0];
            double y = c[1];
            double z = c[2];
            double vx = sol.vx();
            double vy = sol.vy();
            double vz = sol.vz();

            for (int t = 0; t < sol.flightTicks(); t++) {
                vy -= DropBallistics.ITEM_GRAVITY;
                x += vx;
                y += vy;
                z += vz;
                vx *= DropBallistics.ITEM_DRAG;
                vy *= DropBallistics.ITEM_DRAG;
                vz *= DropBallistics.ITEM_DRAG;
            }

            assertEquals(c[3], x, 1e-9, "X mismatch for case " + java.util.Arrays.toString(c));
            assertEquals(c[4], y, 1e-9, "Y mismatch for case " + java.util.Arrays.toString(c));
            assertEquals(c[5], z, 1e-9, "Z mismatch for case " + java.util.Arrays.toString(c));
        }
    }

    @Test
    void straightDownDropHasZeroHorizontalVelocity() {
        DropBallistics.LaunchSolution sol = DropBallistics.computeVelocity(
                5.5, 65.32, -2.5, 5.51, 64.15, -2.49
        );
        assertEquals(0.0, sol.vx(), 1e-12);
        assertEquals(0.0, sol.vz(), 1e-12);
        assertTrue(sol.vy() <= 0.0);
    }

    @Test
    void shortTossStaysUnderLowAnvilCeiling() {
        // Player standing 2 blocks from an obsidian block at y=64 with an anvil hanging at y=66
        double startX = 0.5;
        double startY = 65.32;
        double startZ = 0.5;
        double targetX = 2.5;
        double targetY = 64.15;
        double targetZ = 0.5;

        DropBallistics.LaunchSolution sol = DropBallistics.computeVelocity(
                startX, startY, startZ, targetX, targetY, targetZ
        );
        double y = startY;
        double vy = sol.vy();
        double maxY = y;
        for (int t = 0; t < sol.flightTicks(); t++) {
            vy -= DropBallistics.ITEM_GRAVITY;
            y += vy;
            vy *= DropBallistics.ITEM_DRAG;
            maxY = Math.max(maxY, y);
        }
        assertTrue(maxY < 66.0, "Short arc should stay below anvil at y=66, reached y=" + maxY);
    }

    @Test
    void resolvesBlockAimPointAndEnforcesThrowReach() {
        double[] solidWithAirAbove = DropBallistics.resolveBlockAimPoint(4, 63, -2, true, true);
        assertEquals(4.5, solidWithAirAbove[0], 1e-9);
        assertEquals(64.15, solidWithAirAbove[1], 1e-9);
        assertEquals(-1.5, solidWithAirAbove[2], 1e-9);

        double[] waterCell = DropBallistics.resolveBlockAimPoint(4, 63, -2, false, true);
        assertEquals(4.5, waterCell[0], 1e-9);
        assertEquals(63.5, waterCell[1], 1e-9);
        assertEquals(-1.5, waterCell[2], 1e-9);

        assertTrue(DropBallistics.isWithinReach(0.0));
        assertTrue(DropBallistics.isWithinReach(DropBallistics.MAX_TARGETED_DROP_DISTANCE));
        assertFalse(DropBallistics.isWithinReach(DropBallistics.MAX_TARGETED_DROP_DISTANCE + 0.01));
        assertFalse(DropBallistics.isWithinReach(Double.NaN));
    }

    @Test
    void resolvesPickupDelayDefaultsAndValidatesBounds() {
        assertEquals(DropBallistics.VANILLA_DROP_PICKUP_DELAY_TICKS,
                DropBallistics.resolvePickupDelayTicks(null, false));
        assertEquals(DropBallistics.DEFAULT_TARGETED_PICKUP_DELAY_TICKS,
                DropBallistics.resolvePickupDelayTicks(null, true));
        assertEquals(0, DropBallistics.resolvePickupDelayTicks(0, true));
        assertEquals(200, DropBallistics.resolvePickupDelayTicks(200, false));
        assertEquals(DropBallistics.MAX_PICKUP_DELAY_TICKS,
                DropBallistics.resolvePickupDelayTicks(DropBallistics.MAX_PICKUP_DELAY_TICKS, true));

        assertThrows(IllegalArgumentException.class, () -> DropBallistics.resolvePickupDelayTicks(-1, true));
        assertThrows(IllegalArgumentException.class,
                () -> DropBallistics.resolvePickupDelayTicks(DropBallistics.MAX_PICKUP_DELAY_TICKS + 1, false));
    }

    @Test
    void detectsCompanionPickupDangerZone() {
        // Inside horizontal radius (<= 2.2) and vertical range (<= 1.75)
        assertTrue(DropBallistics.isInPickupZone(0.5, 64.0, 0.5, 2.0, 64.5, 0.5));
        assertTrue(DropBallistics.isInPickupZone(0.5, 64.0, 0.5, 2.7, 64.0, 0.5));
        // Outside horizontal radius (safe standoff >= 2.5)
        assertFalse(DropBallistics.isInPickupZone(0.5, 64.0, 0.5, 3.0, 64.5, 0.5));
        // Outside vertical range
        assertFalse(DropBallistics.isInPickupZone(0.5, 64.0, 0.5, 1.0, 66.0, 0.5));
        assertEquals(2.5, DropBallistics.SAFE_STANDOFF_DISTANCE, 1e-9);
    }
}
