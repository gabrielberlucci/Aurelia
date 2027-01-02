package dev.aurelia.adapter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdapterRegistryTest {

    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    @Test
    void skipsAdapterFactoryWhenTargetModIsNotLoaded() {
        AtomicBoolean factoryInvoked = new AtomicBoolean(false);
        AdapterRegistry registry = new AdapterRegistry(modId -> false);

        AdapterRegistry.AdapterStatus status = registry.register(
                "ftbteams",
                "ftbteams",
                List.of("party_auto_join"),
                () -> {
                    factoryInvoked.set(true);
                    throw new AssertionError("Factory must not run when mod is absent");
                }
        );

        assertFalse(factoryInvoked.get());
        assertFalse(status.modLoaded());
        assertFalse(status.active());
        assertNull(status.error());
        assertEquals(List.of("party_auto_join"), status.capabilities());
    }

    @Test
    void isolatesFactoryAndLifecycleExceptionsSoHealthyAdaptersKeepWorking() {
        List<String> events = new ArrayList<>();
        Set<String> loadedMods = Set.of("broken_init", "throwing_hook", "healthy_mod");
        AdapterRegistry registry = new AdapterRegistry(loadedMods::contains);

        AdapterRegistry.AdapterStatus brokenStatus = registry.register(
                "broken_init",
                "broken_init",
                List.of("cap_a"),
                () -> {
                    throw new NoSuchMethodError("Simulated incompatible mod API");
                }
        );
        assertTrue(brokenStatus.modLoaded());
        assertFalse(brokenStatus.active());
        assertNotNull(brokenStatus.error());
        assertTrue(brokenStatus.error().contains("NoSuchMethodError"));

        registry.registerOfflineHooks(
                "throwing_hook",
                "throwing_hook",
                List.of("cap_b"),
                () -> new AdapterRegistry.OfflineHooks(
                        () -> {
                            throw new RuntimeException("Hook exploded on join");
                        },
                        () -> {
                            throw new RuntimeException("Hook exploded on leave");
                        },
                        () -> {
                            throw new RuntimeException("Hook exploded on real player join");
                        }
                )
        );

        registry.registerOfflineHooks(
                "healthy_mod",
                "healthy_mod",
                List.of("party_auto_join"),
                () -> new AdapterRegistry.OfflineHooks(
                        () -> events.add("join"),
                        () -> events.add("leave"),
                        () -> events.add("real_join")
                )
        );

        // Dispatch all lifecycle hooks: exceptions in throwing_hook must not block healthy_mod
        registry.dispatchOfflineJoinForTest();
        registry.dispatchOfflineRealPlayerJoinForTest();
        registry.dispatchOfflineLeaveForTest();

        assertEquals(List.of("join", "real_join", "leave"), events);
    }

    @Test
    void serializesAdaptersListResponseMatchingBridgeContract() {
        AdapterRegistry registry = new AdapterRegistry("ftbteams"::equals);
        registry.registerOfflineHooks(
                "ftbteams",
                "ftbteams",
                List.of("party_auto_create", "party_auto_invite", "party_auto_join"),
                AdapterRegistry.OfflineHooks::noop
        );
        registry.register(
                "curios",
                "curios",
                List.of("equipment_slots"),
                () -> {
                    throw new AssertionError("Should not load unloaded mod");
                }
        );

        String jsonText = GSON.toJson(registry.toResponseMap());
        JsonObject root = JsonParser.parseString(jsonText).getAsJsonObject();

        assertEquals(1, root.get("active_count").getAsInt());
        assertEquals(2, root.get("total_count").getAsInt());

        JsonArray adapters = root.getAsJsonArray("adapters");
        assertEquals(2, adapters.size());

        JsonObject ftb = adapters.get(0).getAsJsonObject();
        assertEquals("ftbteams", ftb.get("id").getAsString());
        assertEquals("ftbteams", ftb.get("mod_id").getAsString());
        assertTrue(ftb.get("mod_loaded").getAsBoolean());
        assertTrue(ftb.get("active").getAsBoolean());
        assertEquals(3, ftb.getAsJsonArray("capabilities").size());
        assertTrue(ftb.get("error").isJsonNull());

        JsonObject curios = adapters.get(1).getAsJsonObject();
        assertEquals("curios", curios.get("id").getAsString());
        assertFalse(curios.get("mod_loaded").getAsBoolean());
        assertFalse(curios.get("active").getAsBoolean());
        assertTrue(curios.get("error").isJsonNull());
    }

    @Test
    void registersAllBuiltinsIncludingWave2TechAndEndgameAsInactiveWhenModsAbsent() {
        AdapterRegistry registry = new AdapterRegistry(modId -> false);
        registry.registerBuiltins();

        List<AdapterRegistry.AdapterStatus> list = registry.listAdapters();
        assertEquals(24, list.size());

        AdapterRegistry.AdapterStatus ultimineStatus = list.stream()
                .filter(s -> s.id().equals("ftbultimine"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing ftbultimine adapter"));
        assertFalse(ultimineStatus.modLoaded());
        assertFalse(ultimineStatus.active());
        assertNull(ultimineStatus.error());
        assertEquals(
                List.of("ultimine_mine", "ultimine_right_click", "ultimine_shapes", "ultimine_preview"),
                ultimineStatus.capabilities()
        );
        assertFalse(registry.hasUltimineAccess());
        AdapterRegistry.CallResult ultimineCall = registry.callOffline("ftbultimine", "status", java.util.Map.of());
        assertFalse(ultimineCall.ok());
        assertEquals("adapter_inactive", ultimineCall.code());

        List<String> wave2Ids = List.of(
                "ae2", "refinedstorage", "toms_storage", "integrateddynamics",
                "irons_spellbooks", "ars_nouveau",
                "ironjetpacks", "mekanism", "relics", "draconicevolution",
                "chipped", "rechiseled", "chisel"
        );
        for (String id : wave2Ids) {
            AdapterRegistry.AdapterStatus status = list.stream()
                    .filter(s -> s.id().equals(id))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Missing Wave 2 adapter: " + id));
            assertFalse(status.modLoaded());
            assertFalse(status.active());
            assertNull(status.error());

            AdapterRegistry.CallResult res = registry.callOffline(id, "status", java.util.Map.of());
            assertFalse(res.ok());
            assertEquals("adapter_inactive", res.code());
        }
    }
}
