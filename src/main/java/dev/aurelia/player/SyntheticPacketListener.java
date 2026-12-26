package dev.aurelia.player;

import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.RelativeMovement;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;

/**
 * Safe {@link ServerGamePacketListenerImpl} for {@link SyntheticPlayer}.
 * Discards all vanilla and modded S2C packets without throwing and prevents
 * keepalive, floating, or idle timeouts from kicking the companion.
 */
public final class SyntheticPacketListener extends ServerGamePacketListenerImpl {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-listener");

    public SyntheticPacketListener(
            MinecraftServer server,
            Connection connection,
            ServerPlayer player,
            CommonListenerCookie cookie
    ) {
        super(server, connection, player, cookie);
    }

    @Override
    public void tick() {
        // Explicit ticking is driven by CompanionSessionManager via SyntheticPlayer#tickSyntheticServer().
        this.resetPosition();
    }

    @Override
    protected void keepConnectionAlive() {
        // Synthetic players have no remote client to answer keepalive packets.
    }

    @Override
    public void send(Packet<?> packet) {
        this.send(packet, null);
    }

    @Override
    public void send(Packet<?> packet, @Nullable PacketSendListener listener) {
        // Apply self-targeted motion packets (e.g., player/Mace knockback where vanilla
        // Player#attack restores pre-hit deltaMovement on ServerPlayer after sending S2C motion).
        if (packet instanceof ClientboundSetEntityMotionPacket motionPacket
                && motionPacket.getId() == this.player.getId()
                && this.player instanceof SyntheticPlayer syntheticPlayer) {
            syntheticPlayer.queueServerMotion(motionPacket.getXa(), motionPacket.getYa(), motionPacket.getZa());
        }
        // Safely discard all other outbound packets without triggering NetworkRegistry or Netty exceptions.
    }

    @Override
    public void disconnect(Component message) {
        LOGGER.debug("Ignored disconnect attempt on synthetic player {}: {}", this.player.getGameProfile().getName(), message.getString());
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        LOGGER.debug("Ignored disconnect attempt on synthetic player {}: {}", this.player.getGameProfile().getName(), details.reason().getString());
    }

    @Override
    public void teleport(double x, double y, double z, float yRot, float xRot, Set<RelativeMovement> relativeArguments) {
        super.teleport(x, y, z, yRot, xRot, relativeArguments);
        this.resetPosition();
    }
}
