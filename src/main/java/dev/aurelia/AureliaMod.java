package dev.aurelia;

import dev.aurelia.bridge.BrainBridgeServer;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.bridge.ServerExecutor;
import dev.aurelia.command.MuseCommands;
import dev.aurelia.config.AureliaConfig;
import dev.aurelia.player.CompanionSessionManager;
import dev.aurelia.player.IdentityStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.player.WorldStateSerializer;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Core server-safe entrypoint for the Aurelia NeoForge 1.21.1 companion mod.
 * Contains no client-only class references.
 */
@Mod(AureliaMod.MOD_ID)
public final class AureliaMod {

    public static final String MOD_ID = "aurelia";
    public static final String MOD_VERSION = "0.1.0";
    public static final String IDENTITY_FILE_NAME = "muse_identity.json";
    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private final BridgeState bridgeState = new BridgeState(
            MOD_VERSION,
            BridgeState.AutonomyMode.PARTNER,
            new EventQueue()
    );
    private BrainBridgeServer bridgeServer;
    private CompanionSessionManager sessionManager;

    public AureliaMod(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, AureliaConfig.SPEC);

        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onServerTickPost);
        NeoForge.EVENT_BUS.addListener(this::onServerChat);
        NeoForge.EVENT_BUS.addListener(this::onLivingDamagePost);
        NeoForge.EVENT_BUS.addListener(this::onLivingDeath);

        LOGGER.info("Aurelia {} initialized (server-safe core)", MOD_VERSION);
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        MuseCommands.register(event.getDispatcher(), () -> bridgeState, () -> sessionManager);
    }

    private void onServerStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        bridgeState.setAutonomyMode(AureliaConfig.resolvedAutonomyMode(), "config");

        Path identityPath = FMLPaths.CONFIGDIR.get().resolve(IDENTITY_FILE_NAME);
        IdentityStore identityStore = new IdentityStore(identityPath);
        identityStore.loadOrCreate();

        sessionManager = new CompanionSessionManager(
                server,
                identityStore,
                bridgeState,
                AureliaConfig::resolvedMaxChunkRadius,
                AureliaConfig::resolvedNearbyScanRadius
        );

        if (!AureliaConfig.BRIDGE_ENABLED.get()) {
            LOGGER.info("Aurelia BrainBridge is disabled by config");
            return;
        }

        String host = AureliaConfig.BRIDGE_HOST.get();
        int port = AureliaConfig.BRIDGE_PORT.get();
        long timeoutMs = AureliaConfig.BRIDGE_REQUEST_TIMEOUT_MS.get();
        String apiKey = AureliaConfig.ensureApiKey();

        ServerExecutor serverExecutor = ServerExecutor.of(server, timeoutMs);
        BridgeState.WorldOperations worldOperations = new MinecraftWorldOperations(sessionManager);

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
        if (sessionManager != null) {
            sessionManager.leave("server_stopping");
            sessionManager = null;
        }
        if (bridgeServer != null) {
            bridgeServer.close();
            bridgeServer = null;
            LOGGER.info("Aurelia BrainBridge stopped");
        }
    }

    private void onServerTickPost(ServerTickEvent.Post event) {
        if (sessionManager != null) {
            sessionManager.onServerTick();
        }
    }

    private void onServerChat(ServerChatEvent event) {
        if (event.getPlayer() instanceof SyntheticPlayer) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("player", event.getUsername());
        payload.put("uuid", event.getPlayer().getUUID().toString());
        payload.put("message", event.getRawText());
        bridgeState.eventQueue().publish("player_chat", payload);
    }

    private void onLivingDamagePost(LivingDamageEvent.Post event) {
        if (sessionManager != null) {
            sessionManager.onLivingDamage(event);
        }
    }

    private void onLivingDeath(LivingDeathEvent event) {
        if (sessionManager != null) {
            sessionManager.onLivingDeath(event);
        }
    }

    private static final class MinecraftWorldOperations implements BridgeState.WorldOperations {

        private final CompanionSessionManager sessionManager;

        private MinecraftWorldOperations(CompanionSessionManager sessionManager) {
            this.sessionManager = sessionManager;
        }

        @Override
        public BridgeState.SessionJoinResult joinCompanion() {
            return sessionManager.join("api");
        }

        @Override
        public BridgeState.SessionLeaveResult leaveCompanion() {
            return sessionManager.leave("api");
        }

        @Override
        public WorldStateSerializer.WorldStateData readWorldState() {
            return sessionManager.captureWorldState();
        }

        @Override
        public String broadcastChat(String requestedSender, String message) {
            return sessionManager.broadcastChat(requestedSender, message);
        }
    }
}
