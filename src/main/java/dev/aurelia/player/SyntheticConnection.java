package dev.aurelia.player;

import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fake in-memory {@link Connection} backed by a Netty {@link EmbeddedChannel}.
 * Safely discards all outbound S2C packets and never triggers socket disconnects
 * or keepalive timeouts.
 */
public final class SyntheticConnection extends Connection {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-connection");

    private final EmbeddedChannel embeddedChannel;
    private volatile PacketListener syntheticListener;
    private volatile ProtocolInfo<?> syntheticInboundProtocol;
    private volatile boolean syntheticClosed = false;

    public SyntheticConnection() {
        super(PacketFlow.SERVERBOUND);
        this.embeddedChannel = new EmbeddedChannel(this);
        try {
            NetworkRegistry.configureMockConnection(this);
        } catch (Throwable t) {
            LOGGER.warn("Could not apply NeoForge mock connection attributes; continuing with no-op packet sink", t);
        }
    }

    public void setSyntheticListener(PacketListener listener) {
        this.syntheticListener = listener;
    }

    @Override
    public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocolInfo, T listener) {
        // Store protocol and listener without mutating Netty decoder handlers that do not exist on EmbeddedChannel.
        this.syntheticInboundProtocol = protocolInfo;
        this.syntheticListener = listener;
    }

    @Override
    public void setupOutboundProtocol(ProtocolInfo<?> protocolInfo) {
        // No outbound Netty encoder pipeline is attached; packets are discarded directly.
    }

    @Override
    public void setListenerForServerboundHandshake(PacketListener listener) {
        this.syntheticListener = listener;
    }

    @Override
    @Nullable
    public PacketListener getPacketListener() {
        return syntheticListener != null ? syntheticListener : super.getPacketListener();
    }

    @Override
    @Nullable
    public ProtocolInfo<?> getInboundProtocol() {
        return syntheticInboundProtocol != null ? syntheticInboundProtocol : super.getInboundProtocol();
    }

    @Override
    public void send(Packet<?> packet) {
        // Intentionally discard S2C packets to avoid buffering in EmbeddedChannel.
    }

    @Override
    public void send(Packet<?> packet, @Nullable PacketSendListener sendListener) {
        // Intentionally discard S2C packets.
    }

    @Override
    public void send(Packet<?> packet, @Nullable PacketSendListener sendListener, boolean flush) {
        // Intentionally discard S2C packets.
    }

    @Override
    public void flushChannel() {
        // No-op for synthetic connection.
    }

    @Override
    public void tick() {
        // SyntheticPlayer is ticked explicitly on the server tick without keepalive timeouts.
    }

    @Override
    public void setReadOnly() {
        // No-op so stray disconnect attempts cannot lock the channel.
    }

    @Override
    public void disconnect(Component message) {
        LOGGER.debug("Ignored stray synthetic disconnect (component): {}", message.getString());
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        LOGGER.debug("Ignored stray synthetic disconnect (details): {}", details.reason().getString());
    }

    @Override
    public void handleDisconnection() {
        // Managed explicitly by CompanionSessionManager.leave().
    }

    @Override
    public boolean isConnected() {
        return !syntheticClosed && embeddedChannel.isOpen();
    }

    @Override
    public boolean isMemoryConnection() {
        return true;
    }

    @Override
    public String getLoggableAddress(boolean logIps) {
        return "local-synthetic";
    }

    /**
     * Explicitly closes and releases the underlying {@link EmbeddedChannel} when Muse leaves the world.
     */
    public void closeSynthetic() {
        if (syntheticClosed) {
            return;
        }
        syntheticClosed = true;
        try {
            embeddedChannel.finishAndReleaseAll();
        } catch (Throwable t) {
            LOGGER.debug("Error while releasing synthetic EmbeddedChannel", t);
        }
    }
}
