package dev.aurelia.network;

import dev.aurelia.AureliaMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Optional C2S payload carrying capped gzipped JSON chunks of client-enriched knowledge data
 * (JEI/EMI extra recipes and tinted/resource-pack dominant block colors).
 * Registered on an {@code optional()} channel so vanilla clients and dedicated servers are unaffected.
 */
public record KnowledgeClientSyncPayload(
        String clientModsSignature,
        int chunkIndex,
        int totalChunks,
        String payloadKind,
        byte[] gzippedJson
) implements CustomPacketPayload {

    public static final String KIND_RECIPES = "recipes";
    public static final String KIND_BLOCK_COLORS = "block_colors";
    public static final String KIND_COMPLETE = "complete";

    public static final int MAX_SIGNATURE_LENGTH = 128;
    public static final int MAX_KIND_LENGTH = 32;
    public static final int MAX_CHUNK_BYTES = 256 * 1024;

    public static final Type<KnowledgeClientSyncPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(AureliaMod.MOD_ID, "knowledge_client_sync")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, KnowledgeClientSyncPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.stringUtf8(MAX_SIGNATURE_LENGTH),
                    KnowledgeClientSyncPayload::clientModsSignature,
                    ByteBufCodecs.VAR_INT,
                    KnowledgeClientSyncPayload::chunkIndex,
                    ByteBufCodecs.VAR_INT,
                    KnowledgeClientSyncPayload::totalChunks,
                    ByteBufCodecs.stringUtf8(MAX_KIND_LENGTH),
                    KnowledgeClientSyncPayload::payloadKind,
                    ByteBufCodecs.byteArray(MAX_CHUNK_BYTES),
                    KnowledgeClientSyncPayload::gzippedJson,
                    KnowledgeClientSyncPayload::new
            );

    public KnowledgeClientSyncPayload {
        clientModsSignature = clientModsSignature == null ? "" : clientModsSignature.trim();
        payloadKind = payloadKind == null ? "" : payloadKind.trim();
        gzippedJson = gzippedJson == null ? new byte[0] : gzippedJson;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
