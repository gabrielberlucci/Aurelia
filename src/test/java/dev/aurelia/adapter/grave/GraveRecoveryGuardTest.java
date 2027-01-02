package dev.aurelia.adapter.grave;

import dev.aurelia.adapter.AdapterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraveRecoveryGuardTest {

    @Test
    void defersRecoveryForDeadOrAwaitingRespawnCompanions() {
        assertFalse(GraveRecoveryGuard.deferRecovery(null));
        assertFalse(GraveRecoveryGuard.deferRecovery(false, false));
        assertTrue(GraveRecoveryGuard.deferRecovery(true, false));
        assertTrue(GraveRecoveryGuard.deferRecovery(false, true));
        assertTrue(GraveRecoveryGuard.deferRecovery(true, true));
    }

    @Test
    void deferredResultCarriesCompanionDeadCodeHintAndLockMetadata() {
        AdapterRegistry.CallResult result = GraveRecoveryGuard.deferredResult("tombstone", "recover_grave");
        assertFalse(result.ok());
        assertEquals("companion_dead", result.code());
        assertEquals("tombstone", result.adapterId());
        assertEquals("recover_grave", result.action());
        assertTrue(result.message().contains("POST /action/respawn"));
        assertEquals(true, result.data().get("recovery_locked"));
        assertEquals(true, result.data().get("await_respawn"));
        assertEquals(true, result.data().get("grave_intact"));

        Map<String, Object> wire = result.toResponseMap();
        assertEquals(false, wire.get("ok"));
        assertEquals("companion_dead", wire.get("code"));
        String hint = String.valueOf(wire.get("hint"));
        assertTrue(hint.contains("POST /action/respawn"), "Got: " + hint);
        assertTrue(hint.toLowerCase().contains("grave"), "Got: " + hint);
    }
}
