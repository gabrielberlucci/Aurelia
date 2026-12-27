package dev.aurelia.vision;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisionImageAndChunkTest {

    @Test
    void abgrToArgbSwapsRedAndBlueChannels() {
        // 0xAABBGGRR -> 0xAARRGGBB
        int abgr = 0xFF112233; // A=FF, B=11, G=22, R=33
        int argb = VisionImageEncoder.abgrToArgb(abgr);
        assertEquals(0xFF332211, argb);
    }

    @Test
    void computeTargetDimensionsPreservesAspectRatioWithoutUpscaling() {
        VisionImageEncoder.Dimensions down = VisionImageEncoder.computeTargetDimensions(1920, 1080, 640, 360);
        assertEquals(640, down.width());
        assertEquals(360, down.height());

        VisionImageEncoder.Dimensions tall = VisionImageEncoder.computeTargetDimensions(1080, 1920, 640, 360);
        assertEquals(203, tall.width());
        assertEquals(360, tall.height());

        VisionImageEncoder.Dimensions small = VisionImageEncoder.computeTargetDimensions(320, 180, 640, 360);
        assertEquals(320, small.width());
        assertEquals(180, small.height());
    }

    @Test
    void encodeArgbSupportsJpegAndPng() {
        int w = 64;
        int h = 36;
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = (x * 4) & 0xFF;
                int g = (y * 7) & 0xFF;
                int b = 128;
                pixels[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }

        VisionImageEncoder.EncodedImage jpeg = VisionImageEncoder.encodeArgb(
                pixels, w, h, "jpeg", 0.75f, 640, 360, 65536
        );
        assertTrue(jpeg.ok());
        assertEquals("jpeg", jpeg.format());
        assertEquals("image/jpeg", jpeg.mimeType());
        assertEquals(w, jpeg.width());
        assertEquals(h, jpeg.height());
        assertTrue(jpeg.bytes().length > 0);
        // JPEG SOI magic
        assertEquals((byte) 0xFF, jpeg.bytes()[0]);
        assertEquals((byte) 0xD8, jpeg.bytes()[1]);

        VisionImageEncoder.EncodedImage png = VisionImageEncoder.encodeArgb(
                pixels, w, h, "png", 0.75f, 32, 32, 65536
        );
        assertTrue(png.ok());
        assertEquals("png", png.format());
        assertEquals("image/png", png.mimeType());
        assertEquals(32, png.width());
        assertEquals(18, png.height());
        // PNG magic
        assertEquals((byte) 0x89, png.bytes()[0]);
        assertEquals((byte) 0x50, png.bytes()[1]);
    }

    @Test
    void encodeArgbFallsBackToLowerJpegQualityAndEnforcesMaxBytes() {
        int w = 400;
        int h = 300;
        int[] noise = new int[w * h];
        Random rng = new Random(42L);
        for (int i = 0; i < noise.length; i++) {
            noise[i] = 0xFF000000 | rng.nextInt(0x1000000);
        }

        VisionImageEncoder.EncodedImage high = VisionImageEncoder.encodeArgb(
                noise, w, h, "jpeg", 0.95f, w, h, 2 * 1024 * 1024
        );
        VisionImageEncoder.EncodedImage low = VisionImageEncoder.encodeArgb(
                noise, w, h, "jpeg", VisionImageEncoder.FALLBACK_JPEG_QUALITY, w, h, 2 * 1024 * 1024
        );
        assertTrue(high.bytes().length > low.bytes().length);

        int capBetween = (high.bytes().length + low.bytes().length) / 2;
        VisionImageEncoder.EncodedImage fallback = VisionImageEncoder.encodeArgb(
                noise, w, h, "jpeg", 0.95f, w, h, capBetween
        );
        assertTrue(fallback.ok());
        assertEquals(VisionImageEncoder.FALLBACK_JPEG_QUALITY, fallback.usedQuality(), 0.001f);
        assertTrue(fallback.bytes().length <= capBetween);

        VisionImageEncoder.EncodedImage tooLarge = VisionImageEncoder.encodeArgb(
                noise, w, h, "jpeg", 0.95f, w, h, 1024
        );
        assertFalse(tooLarge.ok());
        assertEquals("payload_too_large", tooLarge.errorCode());
    }

    @Test
    void chunkAssemblerSplitsAndReassemblesAndRejectsInvalidChunks() {
        byte[] data = new byte[VisionChunkAssembler.MAX_CHUNK_BYTES * 2 + 137];
        new Random(7L).nextBytes(data);

        List<byte[]> chunks = VisionChunkAssembler.split(data);
        assertEquals(3, chunks.size());

        VisionChunkAssembler assembler = new VisionChunkAssembler();
        assertFalse(assembler.acceptChunk("r1", 0, 3, chunks.get(0), data.length + 100).complete());
        assertFalse(assembler.acceptChunk("r1", 1, 3, chunks.get(1), data.length + 100).complete());
        VisionChunkAssembler.AssemblyResult done = assembler.acceptChunk("r1", 2, 3, chunks.get(2), data.length + 100);
        assertTrue(done.complete());
        assertArrayEquals(data, done.data());
        assertEquals(0, assembler.pendingTransferCount());

        // Duplicate chunk rejection
        assertFalse(assembler.acceptChunk("r2", 0, 2, new byte[]{1, 2}, 100).complete());
        VisionChunkAssembler.AssemblyResult dup = assembler.acceptChunk("r2", 0, 2, new byte[]{1, 2}, 100);
        assertTrue(dup.error());
        assertEquals("invalid_chunk", dup.errorCode());

        // Oversize reassembly rejection
        VisionChunkAssembler.AssemblyResult over = assembler.acceptChunk("r3", 0, 1, new byte[50], 10);
        assertTrue(over.error());
        assertEquals("payload_too_large", over.errorCode());

        // TotalChunks out of range
        assertTrue(assembler.acceptChunk("r4", 0, VisionChunkAssembler.MAX_CHUNKS + 1, new byte[1], 100).error());

        // Split oversize rejection
        assertThrows(IllegalArgumentException.class,
                () -> VisionChunkAssembler.split(new byte[VisionChunkAssembler.MAX_TOTAL_BYTES + 1]));
    }

    @Test
    void specNormalizeClampsAndTruncates() {
        String longReason = "x".repeat(120);
        VisionCaptureSpec spec = VisionCaptureSpec.normalize(
                "  Alice  ", 9999, 10, "jpg", 2.0f, 500, longReason, null, false, 640, 360, 5000
        );
        assertEquals("Alice", spec.player());
        assertEquals(VisionCaptureSpec.MAX_WIDTH, spec.maxWidth());
        assertEquals(VisionCaptureSpec.MIN_HEIGHT, spec.maxHeight());
        assertEquals("jpeg", spec.format());
        assertEquals(VisionCaptureSpec.MAX_QUALITY, spec.quality(), 0.001f);
        assertEquals(VisionCaptureSpec.MIN_TIMEOUT_MS, spec.timeoutMs());
        assertEquals(VisionCaptureSpec.MAX_REASON_LENGTH, spec.reason().length());

        assertThrows(IllegalArgumentException.class,
                () -> VisionCaptureSpec.normalize(null, 640, 360, "bmp", null, null, null, null, false, 640, 360, 5000));
    }
}
