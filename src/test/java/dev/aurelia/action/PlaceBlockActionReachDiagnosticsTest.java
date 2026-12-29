package dev.aurelia.action;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlaceBlockActionReachDiagnosticsTest {

    @Test
    void diagnosticPayloadAlwaysCarriesStructuredFailureFields() {
        Map<String, Object> target = Map.of("x", 10, "y", 65, "z", -3);
        Map<String, Object> blockage = Map.of("reason", "support obstructed");
        Map<String, Object> details = ReachDiagnostics.diagnosticPayload(
                "out_of_reach",
                "Target remains outside survival reach",
                6.238,
                4.5,
                target,
                blockage
        );
        assertEquals(false, details.get("ok"));
        assertEquals("out_of_reach", details.get("error"));
        assertEquals("Target remains outside survival reach", details.get("reason"));
        assertEquals(6.24, ((Number) details.get("distance")).doubleValue(), 1e-6);
        assertEquals(4.5, ((Number) details.get("max_reach")).doubleValue(), 1e-6);
        assertEquals(target, details.get("target_pos"));
        assertEquals(blockage, details.get("blockage"));
    }

    @Test
    void navigationFailureCodesMapToExplicitContractAndReachRetriesAreCapped() {
        assertEquals("trapped_in_enclosure", ReachDiagnostics.mapNavigationFailureCode("trapped_in_enclosure"));
        assertEquals("out_of_reach", ReachDiagnostics.mapNavigationFailureCode("out_of_reach"));
        assertEquals("target_unreachable", ReachDiagnostics.mapNavigationFailureCode("path_unreachable"));
        assertEquals("target_unreachable", ReachDiagnostics.mapNavigationFailureCode("stuck"));
        assertEquals("target_unreachable", ReachDiagnostics.mapNavigationFailureCode(null));

        int retries = 0;
        int ticks = 0;
        while (!ReachDiagnostics.shouldStopReachRetries(retries) && ticks++ < 100) {
            retries++;
        }
        assertTrue(ReachDiagnostics.shouldStopReachRetries(retries),
                "Post-arrival reach retries must terminate at a finite cap");
        assertTrue(ticks < 100, "Retry loop must not run unbounded");
        assertFalse(ReachDiagnostics.shouldStopReachRetries(0));
    }
}
