package dev.aurelia.locomotion;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;

/**
 * Explicit flight policy for navigation actions ({@code /action/move}, {@code /action/follow}).
 * Preserves full backwards compatibility with legacy {@code allow_flight: false} by mapping it to
 * {@link #GROUND_ONLY}.
 */
public enum FlightMode {
    AUTO("auto"),
    PREFER_FLIGHT("prefer_flight"),
    GROUND_ONLY("ground_only");

    private final String wireName;

    FlightMode(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public boolean allowsFlight() {
        return this != GROUND_ONLY;
    }

    public boolean prefersFlight() {
        return this == PREFER_FLIGHT;
    }

    public static Optional<FlightMode> fromWire(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (FlightMode mode : values()) {
            if (mode.wireName.equals(normalized)) {
                return Optional.of(mode);
            }
        }
        return Optional.empty();
    }

    /**
     * Resolves an optional wire {@code flight_mode} alongside the legacy {@code allow_flight} flag.
     * {@code allow_flight == false} always resolves to {@link #GROUND_ONLY} unless an explicit
     * override is rejected upstream; when {@code rawFlightMode} is absent, {@code allow_flight == true}
     * defaults to {@link #AUTO}.
     */
    public static FlightMode resolve(@Nullable String rawFlightMode, boolean allowFlight) {
        if (!allowFlight) {
            return GROUND_ONLY;
        }
        return fromWire(rawFlightMode).orElse(AUTO);
    }

    /**
     * Returns {@code true} only when routing may start in the airborne/hover state.
     * Swimming in water and climbing ladders both report {@code onGround() == false}, but they
     * must stay on the grounded/swim pathfinder; otherwise hover routing treats water as a
     * hazard and strands the companion.
     */
    public static boolean isAirborneForHoverRouting(
            boolean canHover,
            boolean activeFlight,
            boolean abilitiesFlying,
            boolean onGround,
            boolean inWater,
            boolean onClimbable
    ) {
        if (!canHover || inWater || onClimbable) {
            return false;
        }
        return activeFlight || abilitiesFlying || !onGround;
    }

    /**
     * Resolves the effective flight mode during {@code FollowAction} pursuit.
     * Under {@link #AUTO}, mirrors the followed owner's flight state or engages flight automatically
     * when separation exceeds {@code 12} blocks or vertical separation exceeds {@code 3.5} blocks.
     */
    public static FlightMode effectiveForFollow(
            FlightMode configured,
            boolean ownerFlying,
            double distanceToOwner,
            double verticalDeltaToOwner
    ) {
        FlightMode mode = configured != null ? configured : AUTO;
        if (mode == GROUND_ONLY) {
            return GROUND_ONLY;
        }
        if (mode == PREFER_FLIGHT) {
            return PREFER_FLIGHT;
        }
        if (ownerFlying || distanceToOwner >= 12.0 || Math.abs(verticalDeltaToOwner) >= 3.5) {
            return PREFER_FLIGHT;
        }
        return AUTO;
    }
}
