package dev.aurelia.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.aurelia.AureliaMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Optional S2C custom payload broadcasting chunked 3D Ghost Preview data to Aurelia clients.
 * Dist-safe: zero {@code net.minecraft.client.*} imports. Vanilla clients and headless dedicated
 * servers remain unaffected because it is registered on {@code AureliaPayloads}'s {@code optional()} channel.
 */
public record GhostPreviewPayload(
        String previewId,
        String action,
        String dimension,
        int originX,
        int originY,
        int originZ,
        int sizeX,
        int sizeY,
        int sizeZ,
        String confirmationId,
        int chunkIndex,
        int totalChunks,
        byte[] gzippedBlocksJson
) implements CustomPacketPayload {

    public static final String ACTION_SHOW = "SHOW";
    public static final String ACTION_UPDATE_PLACED = "UPDATE_PLACED";
    public static final String ACTION_CLEAR = "CLEAR";

    public static final int MAX_ID_LENGTH = 64;
    public static final int MAX_ACTION_LENGTH = 24;
    public static final int MAX_DIMENSION_LENGTH = 128;
    public static final int MAX_CHUNK_BYTES = 240 * 1024;
    public static final int ENTRIES_PER_CHUNK = 2000;

    public static final Type<GhostPreviewPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(AureliaMod.MOD_ID, "ghost_preview")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, GhostPreviewPayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public GhostPreviewPayload decode(RegistryFriendlyByteBuf buf) {
                    String previewId = ByteBufCodecs.stringUtf8(MAX_ID_LENGTH).decode(buf);
                    String action = ByteBufCodecs.stringUtf8(MAX_ACTION_LENGTH).decode(buf);
                    String dimension = ByteBufCodecs.stringUtf8(MAX_DIMENSION_LENGTH).decode(buf);
                    int originX = buf.readVarInt();
                    int originY = buf.readVarInt();
                    int originZ = buf.readVarInt();
                    int sizeX = buf.readVarInt();
                    int sizeY = buf.readVarInt();
                    int sizeZ = buf.readVarInt();
                    String confirmationId = ByteBufCodecs.stringUtf8(MAX_ID_LENGTH).decode(buf);
                    int chunkIndex = buf.readVarInt();
                    int totalChunks = buf.readVarInt();
                    byte[] gzipped = ByteBufCodecs.byteArray(MAX_CHUNK_BYTES).decode(buf);
                    return new GhostPreviewPayload(
                            previewId, action, dimension,
                            originX, originY, originZ,
                            sizeX, sizeY, sizeZ,
                            confirmationId, chunkIndex, totalChunks, gzipped
                    );
                }

                @Override
                public void encode(RegistryFriendlyByteBuf buf, GhostPreviewPayload payload) {
                    ByteBufCodecs.stringUtf8(MAX_ID_LENGTH).encode(buf, payload.previewId());
                    ByteBufCodecs.stringUtf8(MAX_ACTION_LENGTH).encode(buf, payload.action());
                    ByteBufCodecs.stringUtf8(MAX_DIMENSION_LENGTH).encode(buf, payload.dimension());
                    buf.writeVarInt(payload.originX());
                    buf.writeVarInt(payload.originY());
                    buf.writeVarInt(payload.originZ());
                    buf.writeVarInt(payload.sizeX());
                    buf.writeVarInt(payload.sizeY());
                    buf.writeVarInt(payload.sizeZ());
                    ByteBufCodecs.stringUtf8(MAX_ID_LENGTH).encode(buf, payload.confirmationId());
                    buf.writeVarInt(payload.chunkIndex());
                    buf.writeVarInt(payload.totalChunks());
                    ByteBufCodecs.byteArray(MAX_CHUNK_BYTES).encode(buf, payload.gzippedBlocksJson());
                }
            };

    public GhostPreviewPayload {
        previewId = previewId == null ? "" : previewId;
        action = action == null ? ACTION_CLEAR : action;
        dimension = dimension == null ? "" : dimension;
        confirmationId = confirmationId == null ? "" : confirmationId;
        gzippedBlocksJson = gzippedBlocksJson == null ? new byte[0] : gzippedBlocksJson;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static GhostPreviewPayload clearPayload(String previewId) {
        return new GhostPreviewPayload(
                previewId == null ? "" : previewId,
                ACTION_CLEAR,
                "",
                0, 0, 0, 0, 0, 0,
                "",
                0, 1,
                new byte[0]
        );
    }

    public static List<GhostPreviewPayload> chunkShowPayloads(
            String previewId,
            String dimension,
            int originX, int originY, int originZ,
            int sizeX, int sizeY, int sizeZ,
            String confirmationId,
            List<BlockEntry> entries
    ) {
        if (entries == null || entries.isEmpty()) {
            return List.of(new GhostPreviewPayload(
                    previewId, ACTION_SHOW, dimension,
                    originX, originY, originZ, sizeX, sizeY, sizeZ,
                    confirmationId, 0, 1, compressEntries(List.of())
            ));
        }

        List<List<BlockEntry>> batches = new ArrayList<>();
        for (int i = 0; i < entries.size(); i += ENTRIES_PER_CHUNK) {
            batches.add(entries.subList(i, Math.min(entries.size(), i + ENTRIES_PER_CHUNK)));
        }

        List<GhostPreviewPayload> payloads = new ArrayList<>(batches.size());
        int total = batches.size();
        for (int i = 0; i < total; i++) {
            byte[] compressed = compressEntries(batches.get(i));
            if (compressed.length > MAX_CHUNK_BYTES) {
                // Split aggressively if a single chunk ever exceeds limit
                List<BlockEntry> sub = batches.get(i);
                int mid = sub.size() / 2;
                batches.set(i, sub.subList(0, mid));
                batches.add(i + 1, sub.subList(mid, sub.size()));
                total = batches.size();
                compressed = compressEntries(batches.get(i));
            }
            payloads.add(new GhostPreviewPayload(
                    previewId, ACTION_SHOW, dimension,
                    originX, originY, originZ, sizeX, sizeY, sizeZ,
                    confirmationId, i, total, compressed
            ));
        }
        return payloads;
    }

    public static GhostPreviewPayload updatePlacedPayload(
            String previewId,
            String dimension,
            int originX, int originY, int originZ,
            int sizeX, int sizeY, int sizeZ,
            List<BlockEntry> updates
    ) {
        return new GhostPreviewPayload(
                previewId, ACTION_UPDATE_PLACED, dimension,
                originX, originY, originZ, sizeX, sizeY, sizeZ,
                "", 0, 1, compressEntries(updates)
        );
    }

    public static byte[] compressEntries(List<BlockEntry> entries) {
        JsonObject root = new JsonObject();
        JsonArray arr = new JsonArray();
        for (BlockEntry e : entries) {
            JsonArray row = new JsonArray();
            row.add(e.relX());
            row.add(e.relY());
            row.add(e.relZ());
            row.add(e.stateFlags());
            arr.add(row);
        }
        root.add("blocks", arr);
        byte[] raw = root.toString().getBytes(StandardCharsets.UTF_8);
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
            gzip.write(raw);
            gzip.finish();
            return baos.toByteArray();
        } catch (IOException ex) {
            return new byte[0];
        }
    }

    public static List<BlockEntry> decompressEntries(byte[] gzipped) {
        if (gzipped == null || gzipped.length == 0) {
            return List.of();
        }
        try (ByteArrayInputStream bais = new ByteArrayInputStream(gzipped);
             GZIPInputStream gzip = new GZIPInputStream(bais);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int read;
            while ((read = gzip.read(buf)) != -1) {
                total += read;
                if (total > 8 * 1024 * 1024) {
                    return List.of();
                }
                out.write(buf, 0, read);
            }
            JsonObject root = JsonParser.parseString(out.toString(StandardCharsets.UTF_8)).getAsJsonObject();
            JsonArray arr = root.getAsJsonArray("blocks");
            if (arr == null) {
                return List.of();
            }
            List<BlockEntry> result = new ArrayList<>(arr.size());
            for (var el : arr) {
                JsonArray row = el.getAsJsonArray();
                result.add(new BlockEntry(
                        row.get(0).getAsInt(),
                        row.get(1).getAsInt(),
                        row.get(2).getAsInt(),
                        row.get(3).getAsInt()
                ));
            }
            return result;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    /**
     * Compact state flags for ghost rendering:
     * 0 = pending placement (cyan/blue tint)
     * 1 = obstruction / mismatch (amber/red tint)
     * 2 = already placed (skipped during rendering)
     */
    public record BlockEntry(int relX, int relY, int relZ, int stateFlags) {
        public static final int FLAG_PENDING = 0;
        public static final int FLAG_OBSTRUCTION = 1;
        public static final int FLAG_PLACED = 2;
    }
}
