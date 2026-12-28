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
}
