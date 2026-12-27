package dev.aurelia.adapter;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdapterCallDispatchTest {

    @Test
    void returnsAdapterNotFoundForUnregisteredAdapter() {
        AdapterRegistry registry = new AdapterRegistry(modId -> false);
        AdapterRegistry.CallResult result = registry.callAdapterOfflineForTest("unknown_mod", "ping", Map.of());

        assertFalse(result.ok());
        assertEquals("adapter_not_found", result.code());
        assertEquals("unknown_mod", result.adapterId());
        assertEquals("ping", result.action());
    }

    @Test
    void returnsAdapterInactiveForUnloadedOrBrokenAdapter() {
        AdapterRegistry registry = new AdapterRegistry("broken"::equals);
        registry.registerOfflineCallHandlerForTest(
                "curios",
                "curios",
                List.of("curios_list_slots"),
                (action, params) -> AdapterRegistry.CallResult.success("curios", action, "ok", Map.of())
        );
        registry.register(
                "broken",
                "broken",
                List.of("cap"),
                () -> {
                    throw new NoSuchMethodError("API changed");
                }
        );

        AdapterRegistry.CallResult unloaded = registry.callAdapterOfflineForTest("curios", "list_slots", Map.of());
        assertFalse(unloaded.ok());
        assertEquals("adapter_inactive", unloaded.code());
        assertTrue(unloaded.message().contains("mod_loaded=false"));

        AdapterRegistry.CallResult broken = registry.callAdapterOfflineForTest("broken", "test", Map.of());
        assertFalse(broken.ok());
        assertEquals("adapter_inactive", broken.code());
        assertTrue(broken.message().contains("NoSuchMethodError"));
    }

    @Test
    void dispatchesParamsAndIsolatesExceptionsFromActiveAdapters() {
        Set<String> loaded = Set.of("throwing_adapter", "healthy_adapter");
        AdapterRegistry registry = new AdapterRegistry(loaded::contains);

        registry.registerOfflineCallHandlerForTest(
                "throwing_adapter",
                "throwing_adapter",
                List.of("boom"),
                (action, params) -> {
                    if ("boom".equals(action)) {
                        throw new LinkageError("Simulated linkage mismatch");
                    }
                    return AdapterRegistry.CallResult.unsupported("throwing_adapter", action);
                }
        );

        registry.registerOfflineCallHandlerForTest(
                "healthy_adapter",
                "healthy_adapter",
                List.of("echo", "list"),
                (action, params) -> {
                    if ("echo".equals(action)) {
                        return AdapterRegistry.CallResult.success("healthy_adapter", action, "Echoed", params);
                    }
                    return AdapterRegistry.CallResult.unsupported("healthy_adapter", action);
                }
        );

        // Broken call returns adapter_error cleanly without throwing
        AdapterRegistry.CallResult errored = registry.callAdapterOfflineForTest("throwing_adapter", "boom", Map.of());
        assertFalse(errored.ok());
        assertEquals("adapter_error", errored.code());
        assertTrue(errored.message().contains("LinkageError"));

        // Unsupported action returns clean code
        AdapterRegistry.CallResult unsupported = registry.callAdapterOfflineForTest("healthy_adapter", "nope", Map.of());
        assertFalse(unsupported.ok());
        assertEquals("unsupported_action", unsupported.code());

        // Healthy adapter remains completely unaffected and preserves params
        AdapterRegistry.CallResult echoed = registry.callAdapterOfflineForTest(
                "healthy_adapter",
                "echo",
                Map.of("slot", 2, "enabled", true)
        );
        assertTrue(echoed.ok());
        assertEquals("ok", echoed.code());
        assertEquals(2, echoed.data().get("slot"));
        assertEquals(true, echoed.data().get("enabled"));

        Map<String, Object> wire = echoed.toResponseMap();
        assertEquals(true, wire.get("ok"));
        assertEquals("healthy_adapter", wire.get("adapter_id"));
        assertEquals("echo", wire.get("action"));
    }

    @Test
    void rejectsBlankAdapterIdOrAction() {
        AdapterRegistry registry = new AdapterRegistry(modId -> true);
        assertEquals("adapter_not_found", registry.callAdapterOfflineForTest("  ", "list", Map.of()).code());
        assertEquals("unsupported_action", registry.callAdapterOfflineForTest("curios", "  ", Map.of()).code());
    }

    @Test
    void questAndApotheosisAdaptersDegradeGracefullyWhenUnloaded() {
        AdapterRegistry registry = new AdapterRegistry(modId -> false);
        registry.register(
                "ftbquests",
                "ftbquests",
                List.of("quest_chapters", "quest_progress", "quest_claim", "quest_opportunity_summary"),
                () -> {
                    throw new AssertionError("Should not instantiate ftbquests when mod is unloaded");
                }
        );
        registry.register(
                "apotheosis",
                "apotheosis",
                List.of("world_tier_sync", "gear_affix_inspect", "gear_socket_inspect", "reforging_table"),
                () -> {
                    throw new AssertionError("Should not instantiate apotheosis when mod is unloaded");
                }
        );

        assertFalse(registry.hasQuestAccess());
        assertFalse(registry.hasGearMetadata());

        Map<String, Object> chapters = registry.listQuestChaptersOfflineForTest(false, null, 30);
        assertEquals(false, chapters.get("available"));
        assertEquals("ftbquests_not_loaded", chapters.get("reason"));
        assertEquals(List.of(), chapters.get("chapters"));

        Map<String, Object> progress = registry.readQuestProgressOfflineForTest(null, null, "all", 30);
        assertEquals(false, progress.get("available"));
        assertEquals("ftbquests_not_loaded", progress.get("reason"));
        assertEquals(List.of(), progress.get("quests"));

        Map<String, Object> claim = registry.claimQuestRewardsOfflineForTest("1234", null, false);
        assertEquals(false, claim.get("ok"));
        assertEquals(false, claim.get("available"));
        assertEquals("ftbquests_not_loaded", claim.get("reason"));

        AdapterRegistry.CallResult apothCall = registry.callAdapterOfflineForTest("apotheosis", "get_world_tier", Map.of());
        assertFalse(apothCall.ok());
        assertEquals("adapter_inactive", apothCall.code());

        Map<String, Object> withNull = new java.util.LinkedHashMap<>();
        withNull.put("host_player", null);
        withNull.put("companion_tier", "haven");
        AdapterRegistry.CallResult nullSafe = AdapterRegistry.CallResult.success("apotheosis", "get_world_tier", "ok", withNull);
        assertTrue(nullSafe.ok());
        assertEquals("haven", nullSafe.data().get("companion_tier"));
        assertTrue(nullSafe.data().containsKey("host_player"));
        assertEquals(null, nullSafe.data().get("host_player"));
    }
}
