package dev.aurelia.builder;

import dev.aurelia.locomotion.LocomotionController.TickOutcome.Status;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PlacementNavigationTest {
    @Test
    void failedAndInvalidArrivalsKeepThePendingPlacementForRetryOrResume() {
        assertEquals(PlacementNavigation.Decision.CONTINUE, PlacementNavigation.next(Status.MOVING, false));
        assertEquals(PlacementNavigation.Decision.RETRY, PlacementNavigation.next(Status.ARRIVED, false));
        assertEquals(PlacementNavigation.Decision.PAUSE, PlacementNavigation.next(Status.FAILED, false));
        assertEquals(PlacementNavigation.Decision.CONTINUE, PlacementNavigation.next(Status.ARRIVED, true));
    }

    @Test
    void contextAwareDecisionsSupportDeferRetryAndEscapeAlongsidePause() {
        assertEquals(PlacementNavigation.Decision.CONTINUE,
                PlacementNavigation.nextWithContext(Status.MOVING, false, null, false));
        assertEquals(PlacementNavigation.Decision.CONTINUE,
                PlacementNavigation.nextWithContext(Status.ARRIVED, true, null, false));
        assertEquals(PlacementNavigation.Decision.RETRY,
                PlacementNavigation.nextWithContext(Status.ARRIVED, false, null, false));
        assertEquals(PlacementNavigation.Decision.ESCAPE,
                PlacementNavigation.nextWithContext(Status.FAILED, false, "trapped_in_enclosure", true));
        assertEquals(PlacementNavigation.Decision.DEFER,
                PlacementNavigation.nextWithContext(Status.FAILED, false, "trapped_in_enclosure", false));
        assertEquals(PlacementNavigation.Decision.DEFER,
                PlacementNavigation.nextWithContext(Status.FAILED, false, "stuck", true));
        assertEquals(PlacementNavigation.Decision.DEFER,
                PlacementNavigation.nextWithContext(Status.FAILED, false, "path_unreachable", true));
        assertEquals(PlacementNavigation.Decision.PAUSE,
                PlacementNavigation.nextWithContext(Status.FAILED, false, "wrong_dimension", true));
        assertEquals(PlacementNavigation.Decision.PAUSE,
                PlacementNavigation.nextWithContext(Status.FAILED, false, null, true));
    }
}
