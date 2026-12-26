package dev.aurelia.bridge;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Shared runtime state for the BrainBridge HTTP server and {@code /muse} commands.
 */
public final class BridgeState {

    private final String modVersion;
    private final EventQueue eventQueue;
    private final AtomicReference<AutonomyMode> autonomyMode;
    private final AtomicBoolean serverRunning = new AtomicBoolean(false);
    private final AtomicBoolean companionOnline = new AtomicBoolean(false);
    private final AtomicReference<String> bindAddress = new AtomicReference<>("stopped");

    public BridgeState(String modVersion, AutonomyMode initialAutonomy, EventQueue eventQueue) {
        this.modVersion = modVersion;
        this.autonomyMode = new AtomicReference<>(initialAutonomy != null ? initialAutonomy : AutonomyMode.PARTNER);
        this.eventQueue = eventQueue != null ? eventQueue : new EventQueue();
    }

    public String modVersion() {
        return modVersion;
    }

    public EventQueue eventQueue() {
        return eventQueue;
    }

    public AutonomyMode autonomyMode() {
        return autonomyMode.get();
    }

    /**
     * Updates the active autonomy mode and emits an {@code autonomy_changed} event.
     */
    public AutonomyChange setAutonomyMode(AutonomyMode newMode, String source) {
        if (newMode == null) {
            throw new IllegalArgumentException("Autonomy mode must not be null");
        }
        AutonomyMode previous = autonomyMode.getAndSet(newMode);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("previous_mode", previous.wireName());
        payload.put("mode", newMode.wireName());
        payload.put("source", source == null ? "unknown" : source);
        EventQueue.BridgeEvent event = eventQueue.publish("autonomy_changed", payload);
        return new AutonomyChange(previous, newMode, event.id());
    }

    public boolean isServerRunning() {
        return serverRunning.get();
    }

    public void setServerRunning(boolean running) {
        serverRunning.set(running);
    }

    /**
     * Returns whether the synthetic companion player is currently connected.
     * Always {@code false} until {@code m02-synthetic-player}.
     */
    public boolean isCompanionOnline() {
        return companionOnline.get();
    }

    public String bindAddress() {
        return bindAddress.get();
    }

    public void setBindAddress(String address) {
        bindAddress.set(address == null ? "stopped" : address);
    }

    public enum AutonomyMode {
        OFF("off"),
        ASSIST("assist"),
        PARTNER("partner");

        private final String wireName;

        AutonomyMode(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public static Optional<AutonomyMode> fromWire(String value) {
            if (value == null) {
                return Optional.empty();
            }
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            for (AutonomyMode mode : values()) {
                if (mode.wireName.equals(normalized)) {
                    return Optional.of(mode);
                }
            }
            return Optional.empty();
        }
    }

    public record AutonomyChange(AutonomyMode previousMode, AutonomyMode newMode, long eventId) {
    }

    /**
     * World-touching callbacks invoked via {@link ServerExecutor} on the Minecraft server thread.
     */
    public interface WorldOperations {
        WorldSnapshot readWorldState();

        void broadcastChat(String sender, String message);
    }

    public record WorldSnapshot(
            List<String> dimensions,
            long dayTime,
            long gameTime,
            String weather,
            List<String> onlinePlayers
    ) {
    }
}
