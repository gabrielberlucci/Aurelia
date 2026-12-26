package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.TeleportProvider;
import dev.aurelia.provider.TeleportRegistry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Executes {@code POST /action/teleport} synchronously on the server thread across all registered
 * {@link TeleportProvider} instances (native Ender Pearl / Chorus Fruit / warp items and modded
 * networks such as Waystones).
 */
public final class TeleportAction {

    private TeleportAction() {
    }

    public static Map<String, Object> execute(
            SyntheticPlayer companion,
            BridgeState.TeleportActionRequest request,
            TeleportRegistry registry,
            EventQueue eventQueue
    ) {
        String mode = request.mode() == null || request.mode().isBlank()
                ? "list"
                : request.mode().trim().toLowerCase(Locale.ROOT);

        if ("list".equals(mode)) {
            List<TeleportProvider.TeleportDestination> destinations = registry.listDestinations(companion, request.provider());
            List<Map<String, Object>> serialized = new ArrayList<>(destinations.size());
            for (TeleportProvider.TeleportDestination dest : destinations) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", dest.id());
                entry.put("name", dest.name());
                entry.put("provider_id", dest.providerId());
                entry.put("dimension", dest.dimension());
                if (dest.x() != null && dest.y() != null && dest.z() != null) {
                    entry.put("position", Map.of("x", dest.x(), "y", dest.y(), "z", dest.z()));
                } else {
                    entry.put("position", null);
                }
                entry.put("xp_cost", dest.xpCost());
                entry.put("cooldown_seconds", dest.cooldownSeconds());
                entry.put("available", dest.available());
                entry.put("reason", dest.reason());
                entry.put("metadata", dest.metadata());
                serialized.add(entry);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", true);
            body.put("mode", "list");
            body.put("providers", registry.providerIds());
            body.put("count", serialized.size());
            body.put("destinations", serialized);
            return body;
        }

        if (!"teleport".equals(mode)) {
            throw new IllegalArgumentException("mode must be one of: list, teleport");
        }

        TeleportProvider.Vec3Target target = request.target() != null
                ? new TeleportProvider.Vec3Target(request.target().x(), request.target().y(), request.target().z())
                : null;

        TeleportProvider.TeleportRequest providerReq = new TeleportProvider.TeleportRequest(
                request.destinationId(),
                request.name(),
                request.provider(),
                target,
                request.itemId(),
                request.confirmationId()
        );

        TeleportProvider.TeleportResult result = registry.teleport(companion, providerReq);
        if (result.ok()) {
            Map<String, Object> eventPayload = new LinkedHashMap<>();
            eventPayload.put("provider_id", result.providerId());
            eventPayload.put("destination_id", result.destinationId());
            eventPayload.put("dimension", result.dimension());
            if (result.position() != null) {
                eventPayload.put("position", Map.of(
                        "x", result.position().x(),
                        "y", result.position().y(),
                        "z", result.position().z()
                ));
            }
            eventPayload.put("message", result.message());
            eventQueue.publish("teleport_executed", eventPayload);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", result.ok());
        body.put("mode", "teleport");
        body.put("code", result.code());
        body.put("message", result.message());
        body.put("provider_id", result.providerId());
        body.put("destination_id", result.destinationId());
        body.put("dimension", result.dimension());
        if (result.position() != null) {
            body.put("position", Map.of(
                    "x", result.position().x(),
                    "y", result.position().y(),
                    "z", result.position().z()
            ));
        } else {
            body.put("position", null);
        }
        body.put("details", result.details());
        return body;
    }
}
