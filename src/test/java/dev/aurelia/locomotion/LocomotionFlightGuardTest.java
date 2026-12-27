package dev.aurelia.locomotion;

import dev.aurelia.locomotion.LocomotionController.FlightProgressTracker;
import dev.aurelia.provider.FlightHierarchy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocomotionFlightGuardTest {

    @Test
    void scaffoldingIsNotReportedAsFlyingStatus() {
        assertFalse(FlightHierarchy.isFlyingProviderId(null));
        assertFalse(FlightHierarchy.isFlyingProviderId("scaffolding"));
        assertTrue(FlightHierarchy.isFlyingProviderId("creative_flight"));
        assertTrue(FlightHierarchy.isFlyingProviderId("elytra"));
        assertTrue(FlightHierarchy.isFlyingProviderId("mekanism_jetpack"));
        assertTrue(FlightHierarchy.isFlyingProviderId("ironjetpacks"));
    }

    @Test
    void detectsStuckWhenJumpingInPlaceInHole() {
        FlightProgressTracker tracker = new FlightProgressTracker(40, 1.5, 0.25);
        tracker.reset(0.0, 60.0, 0.0, 10.0);

        boolean stuck = false;
        for (int tick = 0; tick < 45; tick++) {
            // Simulate repeated vanilla jumps (apex ~1.25 blocks) failing to place a pillar block
            double yOffset = (tick % 12 < 6) ? (tick % 6) * 0.22 : 0.0;
            double distToGoal = Math.hypot(0.0, 10.0 - yOffset);
            stuck = tracker.recordTick(0.0, 60.0 + yOffset, 0.0, distToGoal);
            if (stuck) {
                break;
            }
        }
        assertTrue(stuck, "Repeated jumping in place without net progress must trigger flight_stuck");
    }

    @Test
    void allowsSteadyPillaringUpward() {
        FlightProgressTracker tracker = new FlightProgressTracker(40, 1.5, 0.25);
        double y = 60.0;
        tracker.reset(0.0, y, 0.0, 10.0);

        for (int tick = 1; tick <= 80; tick++) {
            if (tick % 12 == 0) {
                y += 1.0; // Places one pillar block every 12 ticks
            }
            assertFalse(tracker.recordTick(0.0, y, 0.0, Math.abs(70.0 - y)),
                    "Steady pillaring should not trigger flight_stuck at tick " + tick);
        }
    }

    @Test
    void allowsSlowFinalApproachTowardNearbyGoal() {
        FlightProgressTracker tracker = new FlightProgressTracker(40, 1.5, 0.25);
        tracker.reset(0.0, 60.0, 0.0, 2.0);

        for (int tick = 1; tick <= 60; tick++) {
            double dist = Math.max(0.5, 2.0 - tick * 0.02); // shrinks 0.26 every 13 ticks
            double x = 2.0 - dist;
            assertFalse(tracker.recordTick(x, 60.0, 0.0, dist),
                    "Closing in on goal should not trigger flight_stuck at tick " + tick);
        }
    }
}
