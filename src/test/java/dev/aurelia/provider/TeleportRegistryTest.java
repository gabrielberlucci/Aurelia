package dev.aurelia.provider;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeleportRegistryTest {

    @Test
    void returnsStructuredFailuresWhenEmptyOrProviderMissing() {
        TeleportRegistry registry = new TeleportRegistry();
        assertTrue(registry.isEmpty());
        assertEquals(List.of(), registry.listDestinationsOfflineForTest(null));

        TeleportProvider.TeleportResult empty = registry.teleportOfflineForTest(
                new TeleportProvider.TeleportRequest("home", null, null, null, null, null)
        );
        assertFalse(empty.ok());
        assertEquals("no_teleport_provider", empty.code());

        registry.registerOfflineForTest(
                "native",
                10,
                List::of,
                req -> TeleportProvider.TeleportCheck.denied("destination_not_found", "No match"),
                req -> TeleportProvider.TeleportResult.failure("destination_not_found", "No match", "native", req.destinationId())
        );

        TeleportProvider.TeleportResult missingProvider = registry.teleportOfflineForTest(
                new TeleportProvider.TeleportRequest("home", null, "waystones", null, null, null)
        );
        assertFalse(missingProvider.ok());
        assertEquals("provider_not_found", missingProvider.code());
    }

    @Test
    void ordersProvidersByPriorityAggregatesDestinationsAndIsolatesErrors() {
        TeleportRegistry registry = new TeleportRegistry();

        registry.registerOfflineForTest(
                "native",
                10,
                () -> List.of(new TeleportProvider.TeleportDestination(
                        "native:ender_pearl", "Ender Pearl", "native", "minecraft:overworld",
                        null, null, null, 0.0, 0.0, true, null, Map.of("count", 4)
                )),
                req -> "native:ender_pearl".equals(req.destinationId())
                        ? TeleportProvider.TeleportCheck.ok()
                        : TeleportProvider.TeleportCheck.denied("destination_not_found", "no match"),
                req -> TeleportProvider.TeleportResult.success(
                        "native", "native:ender_pearl", "minecraft:overworld",
                        new TeleportProvider.Vec3Target(1.0, 64.0, 2.0), "Threw pearl", Map.of()
                )
        );

        registry.registerOfflineForTest(
                "broken",
                100,
                () -> {
                    throw new RuntimeException("Exploded listing destinations");
                },
                req -> {
                    throw new RuntimeException("Exploded checking teleport");
                },
                req -> {
                    throw new RuntimeException("Exploded executing teleport");
                }
        );

        registry.registerOfflineForTest(
                "waystones",
                50,
                () -> List.of(new TeleportProvider.TeleportDestination(
                        "waystones:ws-1", "Base", "waystones", "minecraft:overworld",
                        10.0, 64.0, -5.0, 1.0, 0.0, true, null, Map.of()
                )),
                req -> "Base".equals(req.name()) || "waystones:ws-1".equals(req.destinationId())
                        ? TeleportProvider.TeleportCheck.ok()
                        : TeleportProvider.TeleportCheck.denied("destination_not_found", "no match"),
                req -> TeleportProvider.TeleportResult.success(
                        "waystones", "waystones:ws-1", "minecraft:overworld",
                        new TeleportProvider.Vec3Target(10.0, 64.0, -5.0), "Warped to Base", Map.of()
                )
        );

        // Highest priority first
        assertEquals(List.of("broken", "waystones", "native"), registry.providerIds());

        // Broken provider error is isolated; waystones + native destinations are returned
        List<TeleportProvider.TeleportDestination> all = registry.listDestinationsOfflineForTest(null);
        assertEquals(2, all.size());
        assertEquals("waystones:ws-1", all.get(0).id());
        assertEquals("native:ender_pearl", all.get(1).id());

        // Explicit filter selects only matching provider
        List<TeleportProvider.TeleportDestination> filtered = registry.listDestinationsOfflineForTest("waystones");
        assertEquals(1, filtered.size());
        assertEquals("Base", filtered.get(0).name());

        // Broken provider throws during canTeleport, yet request falls through cleanly to waystones
        TeleportProvider.TeleportResult warp = registry.teleportOfflineForTest(
                new TeleportProvider.TeleportRequest(null, "Base", null, null, null, null)
        );
        assertTrue(warp.ok());
        assertEquals("waystones", warp.providerId());
        assertEquals("waystones:ws-1", warp.destinationId());

        // Explicit native provider skips broken & waystones
        TeleportProvider.TeleportResult pearl = registry.teleportOfflineForTest(
                new TeleportProvider.TeleportRequest("native:ender_pearl", null, "native",
                        new TeleportProvider.Vec3Target(5.0, 64.0, 5.0), null, null)
        );
        assertTrue(pearl.ok());
        assertEquals("native", pearl.providerId());
    }

    @Test
    void replacesExistingProviderWithSameId() {
        TeleportRegistry registry = new TeleportRegistry();
        registry.registerOfflineForTest(
                "waystones", 20, List::of,
                req -> TeleportProvider.TeleportCheck.denied("destination_not_found", "old"),
                req -> TeleportProvider.TeleportResult.failure("old", "old", "waystones", null)
        );
        registry.registerOfflineForTest(
                "waystones", 80,
                () -> List.of(new TeleportProvider.TeleportDestination(
                        "waystones:new", "New", "waystones", "minecraft:the_nether",
                        0.0, 70.0, 0.0, 0.0, 0.0, true, null, Map.of()
                )),
                req -> TeleportProvider.TeleportCheck.ok(),
                req -> TeleportProvider.TeleportResult.success("waystones", "waystones:new", "minecraft:the_nether",
                        new TeleportProvider.Vec3Target(0.0, 70.0, 0.0), "Updated", Map.of())
        );

        assertEquals(List.of("waystones"), registry.providerIds());
        assertEquals("waystones:new", registry.listDestinationsOfflineForTest(null).get(0).id());
    }
}
