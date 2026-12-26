package dev.aurelia.network;

import dev.aurelia.AureliaMod;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * S2C payload synchronizing Muse's online presence and subtle HUD/overhead status label
 * (e.g., {@code idle}, {@code thinking...}, {@code chatting}) to connected clients.
 */
public record StatusSyncPayload(
        UUID companionUuid,
        boolean companionOnline,
        String statusText
) implements CustomPacketPayload {

    public static final int MAX_STATUS_LENGTH = 64;

    public static final Type<StatusSyncPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(AureliaMod.MOD_ID, "status_sync")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, StatusSyncPayload> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC,
            StatusSyncPayload::companionUuid,
            ByteBufCodecs.BOOL,
            StatusSyncPayload::companionOnline,
            ByteBufCodecs.stringUtf8(MAX_STATUS_LENGTH),
            StatusSyncPayload::statusText,
            StatusSyncPayload::new
    );

    public StatusSyncPayload {
        statusText = statusText == null ? "" : statusText.trim();
        if (statusText.length() > MAX_STATUS_LENGTH) {
            statusText = statusText.substring(0, MAX_STATUS_LENGTH);
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
