package dev.aurelia.action;

import dev.aurelia.locomotion.PursuitPolicy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FollowNavigationTest {
    @Test
    void pursuitStartsAboveMaximumAndStopsAtMinimum() {
        assertFalse(PursuitPolicy.shouldPursue(false, 6.0, 2.5, 6.0));
        assertTrue(PursuitPolicy.shouldPursue(false, 6.01, 2.5, 6.0));
        assertTrue(PursuitPolicy.shouldPursue(true, 3.0, 2.5, 6.0));
        assertFalse(PursuitPolicy.shouldPursue(true, 2.5, 2.5, 6.0));

        for (int tick = 0; tick < 40; tick++) {
            double distance = tick % 2 == 0 ? 2.45 : 2.65;
            assertFalse(PursuitPolicy.shouldPursue(false, distance, 2.5, 6.0));
        }
    }
}
