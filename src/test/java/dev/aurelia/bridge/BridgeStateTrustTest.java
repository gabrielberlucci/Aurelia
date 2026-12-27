package dev.aurelia.bridge;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeStateTrustTest {

    @Test
    void trustModeNotifiesPersistenceListenerAndRestoresSilently() {
        AtomicBoolean savedFlag = new AtomicBoolean(false);
        AtomicInteger saveCalls = new AtomicInteger(0);

        EventQueue queue = new EventQueue();
        BridgeState state = new BridgeState("0.1.0", BridgeState.AutonomyMode.PARTNER, queue);
        state.setTrustedModeListener(enabled -> {
            savedFlag.set(enabled);
            saveCalls.incrementAndGet();
        });

        assertFalse(state.isTrustedMode());
        state.setTrustedMode(true, "command");
        assertTrue(state.isTrustedMode());
        assertTrue(savedFlag.get());
        assertEquals(1, saveCalls.get());
        long eventsAfterEnable = queue.latestEventId();

        // Simulate server restart: fresh BridgeState restores saved flag without emitting a new event
        EventQueue restartedQueue = new EventQueue();
        BridgeState restarted = new BridgeState("0.1.0", BridgeState.AutonomyMode.PARTNER, restartedQueue);
        restarted.restoreTrustedMode(savedFlag.get());
        restarted.setTrustedModeListener(enabled -> {
            savedFlag.set(enabled);
            saveCalls.incrementAndGet();
        });

        assertTrue(restarted.isTrustedMode());
        assertEquals(0, restartedQueue.latestEventId());
        assertEquals(1, saveCalls.get());
        assertTrue(eventsAfterEnable > 0);

        restarted.setTrustedMode(false, "command");
        assertFalse(restarted.isTrustedMode());
        assertFalse(savedFlag.get());
        assertEquals(2, saveCalls.get());
    }
}
