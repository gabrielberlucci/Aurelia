package dev.aurelia.network;

import dev.aurelia.AureliaMod;
import dev.aurelia.player.IdentityStore;
import dev.aurelia.player.IdentityValidator;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.Base64;
import java.util.UUID;

/**
 * S2C payload synchronizing Muse's fixed UUID, live display name, skin source/bytes, and arm model
 * ({@code slim} or {@code classic}) to connected clients.
 */
public record IdentitySyncPayload(
        UUID companionUuid,
        String displayName,
        String skinSource,
        String skinValue,
        byte[] skinPngBytes,
        String skinModel
) implements CustomPacketPayload {

    public static final Type<IdentitySyncPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(AureliaMod.MOD_ID, "identity_sync")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, IdentitySyncPayload> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC,
            IdentitySyncPayload::companionUuid,
            ByteBufCodecs.stringUtf8(64),
            IdentitySyncPayload::displayName,
            ByteBufCodecs.stringUtf8(32),
            IdentitySyncPayload::skinSource,
            ByteBufCodecs.stringUtf8(IdentityValidator.MAX_URL_LENGTH),
            IdentitySyncPayload::skinValue,
            ByteBufCodecs.byteArray(IdentityValidator.MAX_PNG_BYTES),
            IdentitySyncPayload::skinPngBytes,
            ByteBufCodecs.stringUtf8(16),
            IdentitySyncPayload::skinModel,
            IdentitySyncPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * Builds a network-safe payload from a persisted {@link IdentityStore.IdentityProfile},
     * decoding {@code png_base64} skin data into raw PNG bytes when applicable.
     */
    public static IdentitySyncPayload fromProfile(IdentityStore.IdentityProfile profile) {
        IdentityStore.SkinProfile skin = profile.skin();
        String source = skin.source();
        String value = skin.value();
        byte[] pngBytes = new byte[0];

        if (IdentityValidator.SOURCE_PNG_BASE64.equals(source) && value != null && !value.isBlank()) {
            try {
                byte[] decoded = Base64.getDecoder().decode(value);
                IdentityValidator.validatePngBytes(decoded);
                pngBytes = decoded;
                value = "";
            } catch (IllegalArgumentException ignored) {
                source = IdentityValidator.SOURCE_NONE;
                value = "";
                pngBytes = new byte[0];
            }
        } else if (value != null && value.length() > IdentityValidator.MAX_URL_LENGTH) {
            source = IdentityValidator.SOURCE_NONE;
            value = "";
        }

        return new IdentitySyncPayload(
                profile.uuid(),
                profile.username(),
                source,
                value == null ? "" : value,
                pngBytes,
                skin.model()
        );
    }
}
