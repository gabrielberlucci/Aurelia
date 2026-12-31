package dev.aurelia.builder;

import dev.aurelia.locomotion.LocomotionController.TickOutcome.Status;
import org.jetbrains.annotations.Nullable;

/** Maps navigation outcomes to placement handling without touching the pending block. */
final class PlacementNavigation {
    private PlacementNavigation() {
    }

    enum Decision {
        CONTINUE,
        RETRY,
        DEFER,
        ESCAPE,
        PAUSE
    }

    static Decision next(Status status, boolean reached) {
        return switch (status) {
            case MOVING -> Decision.CONTINUE;
            case ARRIVED -> reached ? Decision.CONTINUE : Decision.RETRY;
            case FAILED -> Decision.PAUSE;
        };
    }

    /**
     * Context-aware build placement transition supporting defer, retry, escape, and pause.
     */
    static Decision nextWithContext(Status status, boolean reached, @Nullable String errorCode,
                                    boolean escapeAvailable) {
        if (status == Status.MOVING) {
            return Decision.CONTINUE;
        }
        if (status == Status.ARRIVED) {
            return reached ? Decision.CONTINUE : Decision.RETRY;
        }
        if ("trapped_in_enclosure".equals(errorCode)) {
            return escapeAvailable ? Decision.ESCAPE : Decision.DEFER;
        }
        if ("stuck".equals(errorCode) || "path_unreachable".equals(errorCode)
                || "placement_unreachable".equals(errorCode) || "flight_stuck".equals(errorCode)) {
            return Decision.DEFER;
        }
        return Decision.PAUSE;
    }
}
