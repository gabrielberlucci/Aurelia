package dev.aurelia.builder;

import dev.aurelia.locomotion.LocomotionController.TickOutcome.Status;

/** Maps navigation outcomes to placement handling without touching the pending block. */
final class PlacementNavigation {
    private PlacementNavigation() {
    }

    enum Decision {
        CONTINUE,
        RETRY,
        PAUSE
    }

    static Decision next(Status status, boolean reached) {
        return switch (status) {
            case MOVING -> Decision.CONTINUE;
            case ARRIVED -> reached ? Decision.CONTINUE : Decision.RETRY;
            case FAILED -> Decision.PAUSE;
        };
    }
}
