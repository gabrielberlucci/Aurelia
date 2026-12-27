package dev.aurelia.vision;

import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisionCaptureCoordinatorTest {

    @Test
    void completesApiCaptureAcrossMultipleChunks() throws Exception {
        AtomicLong clock = new AtomicLong(1000L);
        VisionCaptureCoordinator coordinator = new VisionCaptureCoordinator(clock::get);
        UUID playerUuid = UUID.randomUUID();
        VisionCaptureSpec spec = VisionCaptureSpec.normalize(
                null, 640, 360, "jpeg", 0.75f, 5000, "check chest", null, false, 640, 360, 5000
        );

        VisionCaptureCoordinator.BeginResult begin = coordinator.beginCapture(playerUuid, "Alice", spec, 1024, 1000L);
        assertTrue(begin.started());

        byte[] part1 = new byte[]{1, 2, 3};
        byte[] part2 = new byte[]{4, 5};
        coordinator.acceptResponseChunk(playerUuid, "Alice", begin.requestId(), "api", 0, 2,
                320, 180, 1280, 720, "jpeg", "", "", part1, 1024);
        assertFalse(begin.future().isDone());

        coordinator.acceptResponseChunk(playerUuid, "Alice", begin.requestId(), "api", 1, 2,
                320, 180, 1280, 720, "jpeg", "", "", part2, 1024);
        assertTrue(begin.future().isDone());

        VisionCaptureCoordinator.VisionCaptureOutcome outcome = begin.future().get(1, TimeUnit.SECONDS);
        assertTrue(outcome.ok());
        assertTrue(outcome.captured());
        assertEquals(5, outcome.bytes());
        assertEquals(Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4, 5}), outcome.imageBase64());
        assertEquals("check chest", outcome.reason());
    }

    @Test
    void handlesClientDeclineCooldownConcurrencyDisconnectAndTimeout() throws Exception {
        AtomicLong clock = new AtomicLong(10_000L);
        VisionCaptureCoordinator coordinator = new VisionCaptureCoordinator(clock::get);
        UUID p1 = UUID.randomUUID();
        VisionCaptureSpec spec = VisionCaptureSpec.normalize(
                null, 640, 360, "jpeg", 0.75f, 2000, null, null, false, 640, 360, 5000
        );

        // Client decline
        VisionCaptureCoordinator.BeginResult declined = coordinator.beginCapture(p1, "Alice", spec, 1024, 1000L);
        coordinator.acceptResponseChunk(p1, "Alice", declined.requestId(), "api", 0, 1,
                0, 0, 0, 0, "jpeg", "vision_disabled_by_client", "disabled", new byte[0], 1024);
        VisionCaptureCoordinator.VisionCaptureOutcome decOut = declined.future().get(1, TimeUnit.SECONDS);
        assertFalse(decOut.ok());
        assertFalse(decOut.available());
        assertEquals("vision_disabled_by_client", decOut.code());

        // Per-player cooldown
        VisionCaptureCoordinator.BeginResult cooled = coordinator.beginCapture(p1, "Alice", spec, 1024, 1000L);
        assertFalse(cooled.started());
        assertEquals("rate_limited", cooled.immediateError().code());

        // Advance past cooldown and test max concurrent (4)
        clock.addAndGet(1500L);
        for (int i = 0; i < VisionCaptureCoordinator.MAX_CONCURRENT_CAPTURES; i++) {
            VisionCaptureCoordinator.BeginResult r = coordinator.beginCapture(UUID.randomUUID(), "P" + i, spec, 1024, 1000L);
            assertTrue(r.started());
        }
        VisionCaptureCoordinator.BeginResult fifth = coordinator.beginCapture(UUID.randomUUID(), "P5", spec, 1024, 1000L);
        assertFalse(fifth.started());
        assertEquals("rate_limited", fifth.immediateError().code());

        // Timeout expiry
        clock.addAndGet(2500L);
        coordinator.pruneExpired();
        assertEquals(0, coordinator.pendingCount());

        // Disconnect cancellation
        VisionCaptureCoordinator.BeginResult disc = coordinator.beginCapture(p1, "Alice", spec, 1024, 1000L);
        coordinator.cancelForPlayer(p1);
        assertEquals("player_disconnected", disc.future().get(1, TimeUnit.SECONDS).code());
    }

    @Test
    void cachesHotkeyCapturesWithBoundedCapacityAndTtl() {
        AtomicLong clock = new AtomicLong(50_000L);
        VisionCaptureCoordinator coordinator = new VisionCaptureCoordinator(clock::get);
        UUID playerUuid = UUID.randomUUID();

        String firstId = null;
        String latestId = null;
        for (int i = 0; i < 5; i++) {
            clock.addAndGet(1000L);
            Optional<VisionCaptureCoordinator.CompletedHotkeyCapture> res = coordinator.acceptResponseChunk(
                    playerUuid, "Alice", "hkey-" + i, "hotkey", 0, 1,
                    320, 180, 1280, 720, "jpeg", "", "", new byte[]{(byte) i}, 1024
            );
            assertTrue(res.isPresent());
            if (firstId == null) {
                firstId = res.get().captureId();
            }
            latestId = res.get().captureId();
        }

        // First entry evicted when capacity (4) exceeded
        assertEquals("capture_not_found", coordinator.lookupHotkeyCapture(firstId, false).code());
        assertTrue(coordinator.lookupHotkeyCapture(null, true).ok());
        assertEquals(latestId, coordinator.lookupHotkeyCapture(null, true).captureId());

        // TTL expiry clears cache
        clock.addAndGet(VisionCaptureCoordinator.HOTKEY_CACHE_TTL_MS + 100L);
        assertEquals("capture_not_found", coordinator.lookupHotkeyCapture(latestId, false).code());
    }
}
