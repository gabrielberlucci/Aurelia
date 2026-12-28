package dev.aurelia.modapi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModApiApprovalStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void deduplicatesPendingSupportsOneShotGrantAndExpiry() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-28T00:00:00Z"));
        Path file = tempDir.resolve("approved_mod_methods.json");
        ModApiApprovalStore store = new ModApiApprovalStore(file, clock);

        String sig = "bigreactors|fake.bigreactors.FakeReactorController|getMultiblockController|setActive|boolean";
        var p1 = store.createPendingRequest(sig, "bigreactors", "bigreactors:controller", "getMultiblockController.setActive", List.of(true), false);
        var p2 = store.createPendingRequest(sig, "bigreactors", "bigreactors:controller", "getMultiblockController.setActive", List.of(true), false);
        assertEquals("ma1", p1.id());
        assertEquals(p1.id(), p2.id());

        var once = store.approveOnce(p1.id(), "Steve");
        assertTrue(once.ok());
        assertEquals("approved_once", once.status());
        assertFalse(once.permanent());
        assertFalse(store.isPermanentlyApproved(sig));

        // Grant works once and is consumed
        assertTrue(store.consumeOneShotGrant(p1.id(), sig));
        assertFalse(store.consumeOneShotGrant(p1.id(), sig));

        // Expired pending request is pruned
        var p3 = store.createPendingRequest(sig + ":2", "bigreactors", "bigreactors:controller", "m2", List.of(), false);
        clock.advanceSeconds(ModApiApprovalStore.PENDING_TTL_SECONDS + 1);
        var expired = store.tickExpiry();
        assertEquals(1, expired.size());
        assertEquals(p3.id(), expired.get(0).id());
        assertFalse(store.approveOnce(p3.id(), "Steve").ok());
    }

    @Test
    void persistsPermanentApprovalsRevokeClearAndRecoversCorruptJson() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-28T00:00:00Z"));
        Path file = tempDir.resolve("approved_mod_methods.json");
        ModApiApprovalStore store = new ModApiApprovalStore(file, clock);

        String sig = "bigreactors|fake.bigreactors.FakeReactorController|getMultiblockController|setAllControlRodInsertion|int";
        var p = store.createPendingRequest(sig, "bigreactors", "bigreactors:controller", "getMultiblockController.setAllControlRodInsertion", List.of(50), false);
        var always = store.approveAlways(p.id(), "Alex");
        assertTrue(always.ok());
        assertTrue(always.permanent());
        assertTrue(Files.exists(file));

        // Reload into a fresh instance
        ModApiApprovalStore reloaded = new ModApiApprovalStore(file, clock);
        reloaded.load();
        assertTrue(reloaded.isPermanentlyApproved(sig));
        assertEquals(1, reloaded.snapshotPublicMap().get("approved_count"));

        assertTrue(reloaded.revoke(sig));
        assertFalse(reloaded.isPermanentlyApproved(sig));

        var p2 = reloaded.createPendingRequest(sig, "bigreactors", "bigreactors:controller", "m", List.of(1), true);
        reloaded.approveAlways(p2.id(), "Alex");
        assertEquals(1, reloaded.clearAll());
        assertEquals(0, reloaded.snapshotPublicMap().get("approved_count"));

        // Corrupt JSON triggers backup and clean load
        Files.writeString(file, "{not valid json", StandardCharsets.UTF_8);
        ModApiApprovalStore recovered = new ModApiApprovalStore(file, clock);
        recovered.load();
        assertEquals(0, recovered.snapshotPublicMap().get("approved_count"));
        try (var stream = Files.list(tempDir)) {
            assertTrue(stream.anyMatch(pName -> pName.getFileName().toString().contains(".corrupt-")));
        }
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant start) {
            this.current = new AtomicReference<>(start);
        }

        void advanceSeconds(long seconds) {
            current.updateAndGet(i -> i.plusSeconds(seconds));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
