package dev.aurelia.network;

import dev.aurelia.AureliaMod;
import dev.aurelia.vision.VisionChunkAssembler;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Optional C2S chunked custom payload carrying encoded framebuffer image bytes or a structured client error.
 * Dist-safe: zero {@code net.minecraft.client.*} imports.
 */
public record VisionCaptureResponsePayload(
        String requestId,
        String source,
        int chunkIndex,
        int totalChunks,
        int width,
        int height,
        int originalWidth,
        int originalHeight,
        String format,
        String errorCode,
        String errorMessage,
        byte[] dataChunk
) implements CustomPacketPayload {

    public static final int MAX_ID_LENGTH = 64;
    public static final int MAX_SOURCE_LENGTH = 16;
    public static final int MAX_FORMAT_LENGTH = 16;
    public static final int MAX_ERROR_CODE_LENGTH = 64;
    public static final int MAX_ERROR_MESSAGE_LENGTH = 256;

    public static final Type<VisionCaptureResponsePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(AureliaMod.MOD_ID, "vision_capture_response")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, VisionCaptureResponsePayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public VisionCaptureResponsePayload decode(RegistryFriendlyByteBuf buf) {
                    String requestId = ByteBufCodecs.stringUtf8(MAX_ID_LENGTH).decode(buf);
                    String source = ByteBufCodecs.stringUtf8(MAX_SOURCE_LENGTH).decode(buf);
                    int chunkIndex = buf.readVarInt();
                    int totalChunks = buf.readVarInt();
                    int width = buf.readVarInt();
                    int height = buf.readVarInt();
                    int originalWidth = buf.readVarInt();
                    int originalHeight = buf.readVarInt();
                    String format = ByteBufCodecs.stringUtf8(MAX_FORMAT_LENGTH).decode(buf);
                    String errorCode = ByteBufCodecs.stringUtf8(MAX_ERROR_CODE_LENGTH).decode(buf);
                    String errorMessage = ByteBufCodecs.stringUtf8(MAX_ERROR_MESSAGE_LENGTH).decode(buf);
                    byte[] dataChunk = ByteBufCodecs.byteArray(VisionChunkAssembler.MAX_CHUNK_BYTES).decode(buf);
                    return new VisionCaptureResponsePayload(
                            requestId, source, chunkIndex, totalChunks,
                            width, height, originalWidth, originalHeight,
                            format, errorCode, errorMessage, dataChunk
                    );
                }

                @Override
                public void encode(RegistryFriendlyByteBuf buf, VisionCaptureResponsePayload payload) {
                    ByteBufCodecs.stringUtf8(MAX_ID_LENGTH).encode(buf, payload.requestId());
                    ByteBufCodecs.stringUtf8(MAX_SOURCE_LENGTH).encode(buf, payload.source());
                    buf.writeVarInt(payload.chunkIndex());
                    buf.writeVarInt(payload.totalChunks());
                    buf.writeVarInt(payload.width());
                    buf.writeVarInt(payload.height());
                    buf.writeVarInt(payload.originalWidth());
                    buf.writeVarInt(payload.originalHeight());
                    ByteBufCodecs.stringUtf8(MAX_FORMAT_LENGTH).encode(buf, payload.format());
                    ByteBufCodecs.stringUtf8(MAX_ERROR_CODE_LENGTH).encode(buf, payload.errorCode());
                    ByteBufCodecs.stringUtf8(MAX_ERROR_MESSAGE_LENGTH).encode(buf, payload.errorMessage());
                    ByteBufCodecs.byteArray(VisionChunkAssembler.MAX_CHUNK_BYTES).encode(buf, payload.dataChunk());
                }
            };

    public VisionCaptureResponsePayload {
        requestId = requestId == null ? "" : requestId;
        source = source == null || source.isBlank() ? "api" : source;
        format = format == null ? "jpeg" : format;
        errorCode = errorCode == null ? "" : errorCode;
        errorMessage = errorMessage == null ? "" : errorMessage;
        dataChunk = dataChunk == null ? new byte[0] : dataChunk;
    }

    public static VisionCaptureResponsePayload error(String requestId, String source, String errorCode, String errorMessage) {
        return new VisionCaptureResponsePayload(
                requestId, source, 0, 1,
                0, 0, 0, 0,
                "jpeg", errorCode, errorMessage, new byte[0]
        );
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
