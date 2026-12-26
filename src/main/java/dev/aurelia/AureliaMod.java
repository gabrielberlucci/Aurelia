package dev.aurelia;

import dev.aurelia.bridge.BrainBridgeServer;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.bridge.ServerExecutor;
import dev.aurelia.command.MuseCommands;
import dev.aurelia.config.AureliaConfig;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Core server-safe entrypoint for the Aurelia NeoForge 1.21.1 companion mod.
 * Contains no client-only class references.
 */
@Mod(AureliaMod.MOD_ID)
public final class AureliaMod {

    public static final String MOD_ID = "aurelia";
    public static final String MOD_VERSION = "0.1.0";
    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private final BridgeState bridgeState = new BridgeState(
            MOD_VERSION,
            BridgeState.AutonomyMode.PARTNER,
            new EventQueue()
    );
    private BrainBridgeServer bridgeServer;

    public AureliaMod(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, AureliaConfig.SPEC);

        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onServerChat);

        LOGGER.info("Aurelia {} initialized (server-safe core)", MOD_VERSION);
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        MuseCommands.register(event.getDispatcher(), () -> bridgeState);
    }

    private void onServerStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        bridgeState.setAutonomyMode(AureliaConfig.resolvedAutonomyMode(), "config");

        if (!AureliaConfig.BRIDGE_ENABLED.get()) {
            LOGGER.info("Aurelia BrainBridge is disabled by config");
            return;
        }

        String host = AureliaConfig.BRIDGE_HOST.get();
        int port = AureliaConfig.BRIDGE_PORT.get();
        long timeoutMs = AureliaConfig.BRIDGE_REQUEST_TIMEOUT_MS.get();
        String apiKey = AureliaConfig.ensureApiKey();

        ServerExecutor serverExecutor = ServerExecutor.of(server, timeoutMs);
        BridgeState.WorldOperations worldOperations = new MinecraftWorldOperations(server);

        bridgeServer = new BrainBridgeServer(host, port, apiKey, bridgeState, serverExecutor, worldOperations);
        try {
            bridgeServer.start();
            LOGGER.info(
                    "Aurelia BrainBridge listening on http://{}:{} (X-Muse-Api-Key configured in aurelia-common.toml)",
                    host,
                    bridgeServer.boundPort()
            );
        } catch (IOException e) {
            bridgeServer = null;
            LOGGER.error("Failed to start Aurelia BrainBridge on {}:{}", host, port, e);
        }
    }

    private void onServerStopping(ServerStoppingEvent event) {
        if (bridgeServer != null) {
            bridgeServer.close();
            bridgeServer = null;
            LOGGER.info("Aurelia BrainBridge stopped");
        }
    }

    private void onServerChat(ServerChatEvent event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("player", event.getUsername());
        payload.put("uuid", event.getPlayer().getUUID().toString());
        payload.put("message", event.getRawText());
        bridgeState.eventQueue().publish("player_chat", payload);
    }

    private static final class MinecraftWorldOperations implements BridgeState.WorldOperations {

        private final MinecraftServer server;

        private MinecraftWorldOperations(MinecraftServer server) {
            this.server = server;
        }

        @Override
        public BridgeState.WorldSnapshot readWorldState() {
            List<String> dimensions = new ArrayList<>();
            for (ServerLevel level : server.getAllLevels()) {
                dimensions.add(level.dimension().location().toString());
            }

            ServerLevel overworld = server.overworld();
            long dayTime = overworld.getDayTime();
            long gameTime = overworld.getGameTime();
            String weather = overworld.isThundering()
                    ? "thunder"
                    : overworld.isRaining() ? "rain" : "clear";

            List<String> onlinePlayers = server.getPlayerList().getPlayers().stream()
                    .map(player -> player.getGameProfile().getName())
                    .toList();

            return new BridgeState.WorldSnapshot(dimensions, dayTime, gameTime, weather, onlinePlayers);
        }

        @Override
        public void broadcastChat(String sender, String message) {
            Component component = Component.literal("<" + sender + "> " + message);
            server.getPlayerList().broadcastSystemMessage(component, false);
        }
    }
}
