package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * Category provider interface unifying native teleport items (Ender Pearl, Chorus Fruit,
 * bound warp scrolls / grave keys) and modded teleport networks (e.g., Waystones).
 * Registered into {@link TeleportRegistry} by core startup or {@code ModList}-guarded adapters.
 */
public interface TeleportProvider {

    /**
     * Unique stable provider identifier (e.g., {@code native}, {@code waystones}).
     */
    String id();

    /**
     * Higher priority providers are queried and selected first when no explicit provider is requested.
     */
    int priority();

    /**
     * Lists destinations or warp methods currently available to {@code player}.
     */
    List<TeleportDestination> listDestinations(SyntheticPlayer player);

    /**
     * Checks whether this provider can satisfy {@code request} for {@code player} right now.
     */
    TeleportCheck canTeleport(SyntheticPlayer player, TeleportRequest request);

    /**
     * Executes {@code request} using authentic server-side Minecraft or mod APIs.
     */
    TeleportResult executeTeleport(SyntheticPlayer player, TeleportRequest request);

    record Vec3Target(double x, double y, double z) {
    }

    record TeleportDestination(
            String id,
            String name,
            String providerId,
            @Nullable String dimension,
            @Nullable Double x,
            @Nullable Double y,
            @Nullable Double z,
            @Nullable Double xpCost,
            @Nullable Double cooldownSeconds,
            boolean available,
            @Nullable String reason,
            Map<String, Object> metadata
    ) {
        public TeleportDestination {
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }
    }

    record TeleportRequest(
            @Nullable String destinationId,
            @Nullable String name,
            @Nullable String providerId,
            @Nullable Vec3Target target,
            @Nullable String itemId,
            @Nullable String confirmationId
    ) {
    }

    record TeleportCheck(boolean allowed, String code, String message) {
        public static TeleportCheck ok() {
            return new TeleportCheck(true, "ok", "Teleport allowed");
        }

        public static TeleportCheck denied(String code, String message) {
            return new TeleportCheck(false, code == null ? "teleport_unavailable" : code,
                    message == null ? "Teleport unavailable" : message);
        }
    }

    record TeleportResult(
            boolean ok,
            String code,
            String message,
            @Nullable String providerId,
            @Nullable String destinationId,
            @Nullable String dimension,
            @Nullable Vec3Target position,
            Map<String, Object> details
    ) {
        public TeleportResult {
            details = details == null ? Map.of() : Map.copyOf(details);
        }

        public static TeleportResult success(
                String providerId,
                @Nullable String destinationId,
                @Nullable String dimension,
                @Nullable Vec3Target position,
                String message,
                Map<String, Object> details
        ) {
            return new TeleportResult(true, "teleported", message == null ? "Teleported" : message,
                    providerId, destinationId, dimension, position, details);
        }

        public static TeleportResult failure(
                String code,
                String message,
                @Nullable String providerId,
                @Nullable String destinationId
        ) {
            return new TeleportResult(false, code == null ? "teleport_failed" : code,
                    message == null ? "Teleport failed" : message, providerId, destinationId, null, null, Map.of());
        }
    }
}
