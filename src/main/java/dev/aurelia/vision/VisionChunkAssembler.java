package dev.aurelia.vision;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-Java payload chunk splitter and bounds-checked reassembler for encoded vision frames.
 * Zero Minecraft, NeoForge, or SLF4J dependencies.
 */
public final class VisionChunkAssembler {

    public static final int MAX_CHUNK_BYTES = 192 * 1024;
    public static final int MAX_CHUNKS = 8;
    public static final int MAX_TOTAL_BYTES = MAX_CHUNK_BYTES * MAX_CHUNKS;

    private final Map<String, PartialTransfer> partials = new ConcurrentHashMap<>();

    public record AssemblyResult(
            boolean complete,
            boolean error,
            String errorCode,
            String errorMessage,
            byte[] data
    ) {
        public static AssemblyResult incomplete() {
            return new AssemblyResult(false, false, null, null, null);
        }

        public static AssemblyResult complete(byte[] data) {
            return new AssemblyResult(true, false, null, null, data);
        }

        public static AssemblyResult error(String code, String message) {
            return new AssemblyResult(false, true, code, message, null);
        }
    }

    private static final class PartialTransfer {
        final int totalChunks;
        final byte[][] chunks;
        int receivedCount;
        int accumulatedBytes;

        PartialTransfer(int totalChunks) {
            this.totalChunks = totalChunks;
            this.chunks = new byte[totalChunks][];
        }
    }

    /**
     * Splits {@code data} into chunks each at most {@link #MAX_CHUNK_BYTES} bytes.
     */
    public static List<byte[]> split(byte[] data) {
        if (data == null || data.length == 0) {
            return List.of(new byte[0]);
        }
        if (data.length > MAX_TOTAL_BYTES) {
            throw new IllegalArgumentException(
                    "Payload size " + data.length + " exceeds maximum chunked capacity " + MAX_TOTAL_BYTES
            );
        }
        List<byte[]> chunks = new ArrayList<>();
        for (int offset = 0; offset < data.length; offset += MAX_CHUNK_BYTES) {
            int end = Math.min(data.length, offset + MAX_CHUNK_BYTES);
            chunks.add(Arrays.copyOfRange(data, offset, end));
        }
        return chunks;
    }

    /**
     * Accepts a single chunk for {@code requestId}, returning the assembled payload once all chunks arrive.
     */
    public AssemblyResult acceptChunk(
            String requestId,
            int chunkIndex,
            int totalChunks,
            byte[] chunk,
            int maxTotalBytes
    ) {
        if (requestId == null || requestId.isBlank()) {
            return AssemblyResult.error("invalid_chunk", "Missing requestId");
        }
        if (totalChunks < 1 || totalChunks > MAX_CHUNKS) {
            return AssemblyResult.error("invalid_chunk", "totalChunks out of range: " + totalChunks);
        }
        if (chunkIndex < 0 || chunkIndex >= totalChunks) {
            return AssemblyResult.error("invalid_chunk", "chunkIndex out of range: " + chunkIndex);
        }
        byte[] safeChunk = chunk == null ? new byte[0] : chunk;
        if (safeChunk.length > MAX_CHUNK_BYTES) {
            remove(requestId);
            return AssemblyResult.error("payload_too_large", "Chunk exceeds MAX_CHUNK_BYTES");
        }
        int effectiveMax = Math.max(1, Math.min(maxTotalBytes, MAX_TOTAL_BYTES));

        PartialTransfer partial = partials.computeIfAbsent(requestId, ignored -> new PartialTransfer(totalChunks));
        synchronized (partial) {
            if (partial.totalChunks != totalChunks) {
                partials.remove(requestId, partial);
                return AssemblyResult.error("invalid_chunk", "Inconsistent totalChunks for request " + requestId);
            }
            if (partial.chunks[chunkIndex] != null) {
                partials.remove(requestId, partial);
                return AssemblyResult.error("invalid_chunk", "Duplicate chunk index " + chunkIndex);
            }
            int nextSize = partial.accumulatedBytes + safeChunk.length;
            if (nextSize > effectiveMax) {
                partials.remove(requestId, partial);
                return AssemblyResult.error(
                        "payload_too_large",
                        "Reassembled image (" + nextSize + " bytes) exceeds limit (" + effectiveMax + ")"
                );
            }

            partial.chunks[chunkIndex] = safeChunk;
            partial.accumulatedBytes = nextSize;
            partial.receivedCount++;

            if (partial.receivedCount < partial.totalChunks) {
                return AssemblyResult.incomplete();
            }

            byte[] merged = new byte[partial.accumulatedBytes];
            int cursor = 0;
            for (byte[] part : partial.chunks) {
                System.arraycopy(part, 0, merged, cursor, part.length);
                cursor += part.length;
            }
            partials.remove(requestId, partial);
            return AssemblyResult.complete(merged);
        }
    }

    public void remove(String requestId) {
        if (requestId != null) {
            partials.remove(requestId);
        }
    }

    public void clear() {
        partials.clear();
    }

    public int pendingTransferCount() {
        return partials.size();
    }
}
