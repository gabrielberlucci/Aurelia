package dev.aurelia.network;

import dev.aurelia.AureliaMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Optional S2C custom payload requesting a single downscaled frame from an Aurelia client's framebuffer.
 * Dist-safe: zero {@code net.minecraft.client.*} imports.
 */
public record VisionCaptureRequestPayload(
        String requestId,
        int maxWidth,
        int maxHeight,
        String format,
        float quality,
        int maxBytes,
        String reason
) implements CustomPacketPayload {

    public static final int MAX_ID_LENGTH = 64;
    public static final int MAX_FORMAT_LENGTH = 16;
    public static final int MAX_REASON_LENGTH = 128;

    public static final Type<VisionCaptureRequestPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(AureliaMod.MOD_ID, "vision_capture_request")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, VisionCaptureRequestPayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public VisionCaptureRequestPayload decode(RegistryFriendlyByteBuf buf) {
                    String requestId = ByteBufCodecs.stringUtf8(MAX_ID_LENGTH).decode(buf);
                    int maxWidth = buf.readVarInt();
                    int maxHeight = buf.readVarInt();
                    String format = ByteBufCodecs.stringUtf8(MAX_FORMAT_LENGTH).decode(buf);
                    float quality = buf.readFloat();
                    int maxBytes = buf.readVarInt();
                    String reason = ByteBufCodecs.stringUtf8(MAX_REASON_LENGTH).decode(buf);
                    return new VisionCaptureRequestPayload(
                            requestId, maxWidth, maxHeight, format, quality, maxBytes, reason
                    );
                }

                @Override
                public void encode(RegistryFriendlyByteBuf buf, VisionCaptureRequestPayload payload) {
                    ByteBufCodecs.stringUtf8(MAX_ID_LENGTH).encode(buf, payload.requestId());
                    buf.writeVarInt(payload.maxWidth());
                    buf.writeVarInt(payload.maxHeight());
                    ByteBufCodecs.stringUtf8(MAX_FORMAT_LENGTH).encode(buf, payload.format());
                    buf.writeFloat(payload.quality());
                    buf.writeVarInt(payload.maxBytes());
                    ByteBufCodecs.stringUtf8(MAX_REASON_LENGTH).encode(buf, payload.reason());
                }
            };

    public VisionCaptureRequestPayload {
        requestId = requestId == null ? "" : requestId;
        format = format == null || format.isBlank() ? "jpeg" : format;
        reason = reason == null ? "" : reason;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
