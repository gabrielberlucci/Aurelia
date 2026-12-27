package dev.aurelia.network;

import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Registers Aurelia's optional S2C and C2S {@link CustomPacketPayload} channels and provides
 * dist-safe client/server handler hooks and server broadcast helpers.
 */
public final class AureliaPayloads {

    public static final String PROTOCOL_VERSION = "1";
    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-network");

    private static volatile Consumer<IdentitySyncPayload> identityClientHandler;
    private static volatile Consumer<StatusSyncPayload> statusClientHandler;
    private static volatile Consumer<GhostPreviewPayload> ghostPreviewClientHandler;
    private static volatile BiConsumer<ServerPlayer, KnowledgeClientSyncPayload> knowledgeServerHandler;
    private static volatile Consumer<VisionCaptureRequestPayload> visionClientHandler;
    private static volatile BiConsumer<ServerPlayer, VisionCaptureResponsePayload> visionServerHandler;

    private AureliaPayloads() {
    }

    /**
     * Called strictly from the dist-isolated client entrypoint ({@code AureliaClientMod})
     * so common/server classes never reference client-only types.
     */
    public static void registerClientHandlers(
            Consumer<IdentitySyncPayload> identityHandler,
            Consumer<StatusSyncPayload> statusHandler
    ) {
        identityClientHandler = identityHandler;
        statusClientHandler = statusHandler;
    }

    /**
     * Registers the optional dist-isolated client handler for {@link GhostPreviewPayload}.
     */
    public static void registerGhostPreviewClientHandler(Consumer<GhostPreviewPayload> handler) {
        ghostPreviewClientHandler = handler;
    }

    /**
     * Registers the server-side receiver for optional client knowledge enrichment chunks.
     */
    public static void registerKnowledgeServerHandler(
            BiConsumer<ServerPlayer, KnowledgeClientSyncPayload> handler
    ) {
        knowledgeServerHandler = handler;
    }

    /**
     * Registers the optional dist-isolated client handler for {@link VisionCaptureRequestPayload}.
     */
    public static void registerVisionClientHandler(Consumer<VisionCaptureRequestPayload> handler) {
        visionClientHandler = handler;
    }

    /**
     * Registers the server-side receiver for optional C2S {@link VisionCaptureResponsePayload} chunks.
     */
    public static void registerVisionServerHandler(
            BiConsumer<ServerPlayer, VisionCaptureResponsePayload> handler
    ) {
        visionServerHandler = handler;
    }

    public static void onRegisterPayloadHandlers(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(PROTOCOL_VERSION).optional();
        registrar.playToClient(
                IdentitySyncPayload.TYPE,
                IdentitySyncPayload.STREAM_CODEC,
                AureliaPayloads::handleIdentitySync
        );
        registrar.playToClient(
                StatusSyncPayload.TYPE,
                StatusSyncPayload.STREAM_CODEC,
                AureliaPayloads::handleStatusSync
        );
        registrar.playToClient(
                GhostPreviewPayload.TYPE,
                GhostPreviewPayload.STREAM_CODEC,
                AureliaPayloads::handleGhostPreview
        );
        registrar.playToServer(
                KnowledgeClientSyncPayload.TYPE,
                KnowledgeClientSyncPayload.STREAM_CODEC,
                AureliaPayloads::handleKnowledgeClientSync
        );
        registrar.playToClient(
                VisionCaptureRequestPayload.TYPE,
                VisionCaptureRequestPayload.STREAM_CODEC,
                AureliaPayloads::handleVisionCaptureRequest
        );
        registrar.playToServer(
                VisionCaptureResponsePayload.TYPE,
                VisionCaptureResponsePayload.STREAM_CODEC,
                AureliaPayloads::handleVisionCaptureResponse
        );
    }

    private static void handleVisionCaptureRequest(VisionCaptureRequestPayload payload, IPayloadContext context) {
        Consumer<VisionCaptureRequestPayload> handler = visionClientHandler;
        if (handler == null) {
            return;
        }
        context.enqueueWork(() -> handler.accept(payload));
    }

    private static void handleVisionCaptureResponse(VisionCaptureResponsePayload payload, IPayloadContext context) {
        BiConsumer<ServerPlayer, VisionCaptureResponsePayload> handler = visionServerHandler;
        if (handler == null) {
            return;
        }
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer serverPlayer && !(serverPlayer instanceof SyntheticPlayer)) {
                handler.accept(serverPlayer, payload);
            }
        });
    }

    private static void handleKnowledgeClientSync(KnowledgeClientSyncPayload payload, IPayloadContext context) {
        BiConsumer<ServerPlayer, KnowledgeClientSyncPayload> handler = knowledgeServerHandler;
        if (handler == null) {
            return;
        }
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer serverPlayer && !(serverPlayer instanceof SyntheticPlayer)) {
                handler.accept(serverPlayer, payload);
            }
        });
    }

    private static void handleIdentitySync(IdentitySyncPayload payload, IPayloadContext context) {
        Consumer<IdentitySyncPayload> handler = identityClientHandler;
        if (handler == null) {
            return;
        }
        context.enqueueWork(() -> handler.accept(payload));
    }

    private static void handleStatusSync(StatusSyncPayload payload, IPayloadContext context) {
        Consumer<StatusSyncPayload> handler = statusClientHandler;
        if (handler == null) {
            return;
        }
        context.enqueueWork(() -> handler.accept(payload));
    }

    private static void handleGhostPreview(GhostPreviewPayload payload, IPayloadContext context) {
        Consumer<GhostPreviewPayload> handler = ghostPreviewClientHandler;
        if (handler == null) {
            return;
        }
        context.enqueueWork(() -> handler.accept(payload));
    }

    /**
     * Returns whether the given real player's client supports the optional vision capture channel.
     */
    public static boolean hasVisionChannel(ServerPlayer player) {
        if (player == null || player instanceof SyntheticPlayer || player.connection == null) {
            return false;
        }
        try {
            return player.connection.hasChannel(VisionCaptureRequestPayload.TYPE);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Sends an optional S2C payload to a single real player if their client supports the channel.
     */
    public static void sendToRealPlayer(ServerPlayer player, CustomPacketPayload payload) {
        if (player == null || player instanceof SyntheticPlayer || player.connection == null) {
            return;
        }
        try {
            if (player.connection.hasChannel(payload.type())) {
                PacketDistributor.sendToPlayer(player, payload);
            }
        } catch (Throwable t) {
            LOGGER.debug("Skipping payload {} for player {}: {}", payload.type().id(), player.getGameProfile().getName(), t.getMessage());
        }
    }

    /**
     * Broadcasts an optional S2C payload to all connected real players whose clients support the channel.
     */
    public static void broadcastToRealPlayers(MinecraftServer server, CustomPacketPayload payload) {
        if (server == null || server.getPlayerList() == null) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            sendToRealPlayer(player, payload);
        }
    }
}
