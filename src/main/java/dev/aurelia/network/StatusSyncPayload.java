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
        String statusText,
        float health,
        float maxHealth,
        int armor,
        int foodLevel,
        int experienceLevel
) implements CustomPacketPayload {

    public static final int MAX_STATUS_LENGTH = 64;

    public static final Type<StatusSyncPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(AureliaMod.MOD_ID, "status_sync")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, StatusSyncPayload> STREAM_CODEC = StreamCodec.of(
            (buf, payload) -> {
                UUIDUtil.STREAM_CODEC.encode(buf, payload.companionUuid());
                ByteBufCodecs.BOOL.encode(buf, payload.companionOnline());
                ByteBufCodecs.stringUtf8(MAX_STATUS_LENGTH).encode(buf, payload.statusText());
                ByteBufCodecs.FLOAT.encode(buf, payload.health());
                ByteBufCodecs.FLOAT.encode(buf, payload.maxHealth());
                ByteBufCodecs.INT.encode(buf, payload.armor());
                ByteBufCodecs.INT.encode(buf, payload.foodLevel());
                ByteBufCodecs.INT.encode(buf, payload.experienceLevel());
            },
            buf -> new StatusSyncPayload(
                    UUIDUtil.STREAM_CODEC.decode(buf),
                    ByteBufCodecs.BOOL.decode(buf),
                    ByteBufCodecs.stringUtf8(MAX_STATUS_LENGTH).decode(buf),
                    ByteBufCodecs.FLOAT.decode(buf),
                    ByteBufCodecs.FLOAT.decode(buf),
                    ByteBufCodecs.INT.decode(buf),
                    ByteBufCodecs.INT.decode(buf),
                    ByteBufCodecs.INT.decode(buf)
            )
    );

    public StatusSyncPayload(UUID companionUuid, boolean companionOnline, String statusText) {
        this(companionUuid, companionOnline, statusText, 0f, 20f, 0, 20, 0);
    }

    public StatusSyncPayload {
        statusText = statusText == null ? "" : statusText.trim();
        if (statusText.length() > MAX_STATUS_LENGTH) {
            statusText = statusText.substring(0, MAX_STATUS_LENGTH);
        }
        health = Math.max(0f, health);
        maxHealth = Math.max(1f, maxHealth);
        armor = Math.max(0, armor);
        foodLevel = Math.max(0, foodLevel);
        experienceLevel = Math.max(0, experienceLevel);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
