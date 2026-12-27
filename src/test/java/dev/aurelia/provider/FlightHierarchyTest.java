package dev.aurelia.provider;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlightHierarchyTest {

    @Test
    void selectsHighestPriorityAvailableProviderWithSafeFuelReserve() {
        FlightHierarchy hierarchy = new FlightHierarchy();
        hierarchy.registerOfflineForTest("scaffolding", FlightHierarchy.PRIORITY_SCAFFOLDING, true, false, 1.0);
        hierarchy.registerOfflineForTest("elytra", FlightHierarchy.PRIORITY_ELYTRA, true, false, 0.8);
        hierarchy.registerOfflineForTest("jetpack", FlightHierarchy.PRIORITY_JETPACK_SLOT, true, true, 0.02); // below 5% safe reserve
        hierarchy.registerOfflineForTest("creative_flight", FlightHierarchy.PRIORITY_CREATIVE_FLIGHT, false, true, 1.0);

        // Verify descending priority ordering
        assertEquals(List.of("creative_flight", "jetpack", "elytra", "scaffolding"), hierarchy.providerIds());

        // Creative unavailable, jetpack fuel below 5% reserve -> selects elytra
        Optional<String> selected = hierarchy.selectBestIdForTest(false);
        assertTrue(selected.isPresent());
        assertEquals("elytra", selected.get());

        // Requiring hover skips non-hover elytra/scaffolding and low-fuel jetpack -> none
        assertTrue(hierarchy.selectBestIdForTest(true).isEmpty());

        // Refueled jetpack wins over elytra and satisfies hover requirement
        hierarchy.registerOfflineForTest("jetpack", FlightHierarchy.PRIORITY_JETPACK_SLOT, true, true, 0.5);
        assertEquals("jetpack", hierarchy.selectBestIdForTest(false).orElseThrow());
        assertEquals("jetpack", hierarchy.selectBestIdForTest(true).orElseThrow());

        // Creative flight takes top precedence once available
        hierarchy.registerOfflineForTest("creative_flight", FlightHierarchy.PRIORITY_CREATIVE_FLIGHT, true, true, 1.0);
        assertEquals("creative_flight", hierarchy.selectBestIdForTest(false).orElseThrow());
    }

    @Test
    void fallsBackToScaffoldingWhenNoHigherFlightIsAvailable() {
        FlightHierarchy hierarchy = new FlightHierarchy();
        hierarchy.registerOfflineForTest("creative_flight", FlightHierarchy.PRIORITY_CREATIVE_FLIGHT, false, true, 1.0);
        hierarchy.registerOfflineForTest("elytra", FlightHierarchy.PRIORITY_ELYTRA, false, false, 0.0);
        hierarchy.registerOfflineForTest("scaffolding", FlightHierarchy.PRIORITY_SCAFFOLDING, true, false, 0.4);

        assertEquals("scaffolding", hierarchy.selectBestIdForTest(false).orElseThrow());
    }

    @Test
    void isolatesThrowingFlightProviderAndOrdersMekanismAboveIronJetpacks() {
        FlightHierarchy hierarchy = new FlightHierarchy();
        hierarchy.registerOfflineForTest("elytra", FlightHierarchy.PRIORITY_ELYTRA, true, false, 0.9);
        hierarchy.registerOfflineForTest("ironjetpacks", FlightHierarchy.PRIORITY_JETPACK_SLOT, true, true, 0.6);
        hierarchy.registerOfflineForTest("mekanism_jetpack", 78, true, true, 0.8);
        hierarchy.registerThrowingOfflineForTest("faulty_jetpack", 95);

        assertEquals(List.of("faulty_jetpack", "mekanism_jetpack", "ironjetpacks", "elytra"), hierarchy.providerIds());
        assertEquals("mekanism_jetpack", hierarchy.selectBestIdForTest(false).orElseThrow());
        assertEquals("mekanism_jetpack", hierarchy.selectBestIdForTest(true).orElseThrow());
    }
}
