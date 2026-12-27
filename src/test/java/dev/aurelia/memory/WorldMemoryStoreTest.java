package dev.aurelia.memory;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldMemoryStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void persistsBaseCenterWaypointsChestsNotesAndDeathsAtomically() {
        Path file = tempDir.resolve("data").resolve(WorldMemoryStore.FILE_NAME);
        WorldMemoryStore store = new WorldMemoryStore(file);
        store.load();

        store.setBaseCenter("minecraft:overworld", 10.5, 64.0, -20.25);
        store.upsertWaypoint("Storage", "minecraft:overworld", 12, 64, -18, "base", "Main chest wall");
        store.upsertWaypoint("NetherPortal", "the_nether", 2, 70, -4, "portal", "Hub");
        store.upsertNote("starter_goal", "Build iron farm");

        WorldMemoryStore.ChestEntry chest = new WorldMemoryStore.ChestEntry(
                WorldMemoryStore.chestKey("minecraft:overworld", 12, 64, -18),
                "minecraft:overworld",
                12, 64, -18,
                new WorldMemoryStore.BlockCoord(13, 64, -18),
                "minecraft:chest",
                "Large Chest",
                54,
                2,
                List.of(
                        new WorldMemoryStore.StoredItem("minecraft:oak_planks", 64, "Oak Planks", List.of("minecraft:planks")),
                        new WorldMemoryStore.StoredItem("minecraft:iron_ingot", 16, "Iron Ingot", List.of("c:ingots/iron"))
                ),
                1000L
        );
        store.upsertChest(chest);
        store.recordDeath("minecraft:overworld", 40.0, 62.0, 15.0, "mob", "2026-12-26T12:00:00Z");

        assertTrue(Files.exists(file));

        // Reload in a fresh store instance simulating server restart
        WorldMemoryStore reloaded = new WorldMemoryStore(file);
        reloaded.load();

        assertTrue(reloaded.baseCenter().isPresent());
        assertEquals(10.5, reloaded.baseCenter().get().x());
        assertEquals(2, reloaded.listWaypoints(null).size());
        assertEquals(1, reloaded.listWaypoints("minecraft:the_nether").size());
        assertEquals("Build iron farm", reloaded.listNotes().get("starter_goal"));
        assertEquals(1, reloaded.listChests(null).size());
        assertEquals(new WorldMemoryStore.BlockCoord(13, 64, -18), reloaded.listChests(null).get(0).secondaryPos());
        assertEquals(1, reloaded.listDeathHistory(null).size());
        assertEquals("mob", reloaded.latestDeath().get().cause());

        // Dimension and section filtering on toResponseMap
        Map<String, Object> filtered = reloaded.toResponseMap("waypoints", "minecraft:overworld");
        assertTrue(filtered.containsKey("waypoints"));
        assertFalse(filtered.containsKey("chests"));
        assertEquals(1, ((List<?>) filtered.get("waypoints")).size());
    }

    @Test
    void deduplicatesOverlappingDoubleChestEntriesAndPrunesByEitherHalf() {
        Path file = tempDir.resolve(WorldMemoryStore.FILE_NAME);
        WorldMemoryStore store = new WorldMemoryStore(file);
        store.load();

        // First indexed as two separate single chests
        store.upsertChest(new WorldMemoryStore.ChestEntry(
                "minecraft:overworld@0,64,0", "minecraft:overworld", 0, 64, 0, null,
                "minecraft:chest", "Chest", 27, 1,
                List.of(new WorldMemoryStore.StoredItem("minecraft:cobblestone", 32, "Cobblestone", List.of())),
                100L
        ));
        store.upsertChest(new WorldMemoryStore.ChestEntry(
                "minecraft:overworld@1,64,0", "minecraft:overworld", 1, 64, 0, null,
                "minecraft:chest", "Chest", 27, 1,
                List.of(new WorldMemoryStore.StoredItem("minecraft:dirt", 16, "Dirt", List.of())),
                101L
        ));
        assertEquals(2, store.listChests(null).size());

        // Then canonicalized as a double chest covering (0,64,0) + (1,64,0)
        store.upsertChest(new WorldMemoryStore.ChestEntry(
                "minecraft:overworld@0,64,0", "minecraft:overworld", 0, 64, 0,
                new WorldMemoryStore.BlockCoord(1, 64, 0),
                "minecraft:chest", "Large Chest", 54, 2,
                List.of(
                        new WorldMemoryStore.StoredItem("minecraft:cobblestone", 32, "Cobblestone", List.of()),
                        new WorldMemoryStore.StoredItem("minecraft:dirt", 16, "Dirt", List.of())
                ),
                200L
        ));
        assertEquals(1, store.listChests(null).size());
        assertTrue(store.findChestCoveringPos("minecraft:overworld", 1, 64, 0).isPresent());

        // Removing via secondary half removes the canonical entry cleanly
        assertTrue(store.removeChest("minecraft:overworld", 1, 64, 0));
        assertTrue(store.listChests(null).isEmpty());
    }

    @Test
    void capsDeathHistoryAndRecoversFromCorruptJson() throws Exception {
        Path file = tempDir.resolve(WorldMemoryStore.FILE_NAME);
        WorldMemoryStore store = new WorldMemoryStore(file);
        store.load();

        for (int i = 0; i < WorldMemoryStore.MAX_DEATH_HISTORY + 5; i++) {
            store.recordDeath("minecraft:overworld", i, 64, 0, "cause_" + i, "2026-12-26T00:00:" + i + "Z");
        }
        assertEquals(WorldMemoryStore.MAX_DEATH_HISTORY, store.listDeathHistory(null).size());
        // Most recent death stays at index 0
        assertEquals("cause_" + (WorldMemoryStore.MAX_DEATH_HISTORY + 4), store.latestDeath().get().cause());

        // Delete waypoint & note
        store.upsertWaypoint("Temp", "minecraft:overworld", 1, 2, 3, null, null);
        assertTrue(store.deleteWaypoint("temp"));
        assertFalse(store.deleteWaypoint("temp"));
        store.upsertNote("k", "v");
        assertTrue(store.deleteNote("k"));
        assertFalse(store.deleteNote("k"));

        // Corrupt file backup & recovery
        Files.writeString(file, "{not valid json", StandardCharsets.UTF_8);
        WorldMemoryStore recovered = new WorldMemoryStore(file);
        recovered.load();
        assertTrue(Files.exists(tempDir.resolve(WorldMemoryStore.FILE_NAME + ".corrupt")));
        assertTrue(recovered.listDeathHistory(null).isEmpty());
    }

    @Test
    void persistsPerWorldSkillStateWithScopingBoundsAndClear() {
        Path file = tempDir.resolve("data").resolve(WorldMemoryStore.FILE_NAME);
        WorldMemoryStore store = new WorldMemoryStore(file);
        store.load();

        JsonObject cursor = new JsonObject();
        cursor.addProperty("last_slot_index", 5);
        store.setSkillState("chest_sorter", "sorter_cursor", cursor);
        store.setSkillState("chest_sorter", "runs", new JsonPrimitive(3));
        store.setSkillState("smelt_loop", "runs", new JsonPrimitive(9));

        assertEquals(3, store.totalSkillStateEntries());
        assertEquals(5, store.getSkillState("chest_sorter", "sorter_cursor").orElseThrow().getAsJsonObject().get("last_slot_index").getAsInt());
        assertEquals(9, store.getSkillState("smelt_loop", "runs").orElseThrow().getAsInt());

        // Oversized value rejected
        assertThrows(IllegalArgumentException.class, () ->
                store.setSkillState("chest_sorter", "huge", new JsonPrimitive("x".repeat(WorldMemoryStore.MAX_SKILL_STATE_VALUE_BYTES + 10))));

        // Reload from disk preserves skill_state
        WorldMemoryStore reloaded = new WorldMemoryStore(file);
        reloaded.load();
        assertEquals(3, reloaded.totalSkillStateEntries());
        assertEquals(5, reloaded.getSkillState("chest_sorter", "sorter_cursor").orElseThrow().getAsJsonObject().get("last_slot_index").getAsInt());
        Map<String, Object> sectionResp = reloaded.toResponseMap("skill_state", null);
        assertTrue(sectionResp.containsKey("skill_state"));
        assertFalse(sectionResp.containsKey("waypoints"));

        // Delete single key and clear whole skill scope
        assertTrue(reloaded.clearSkillState("chest_sorter", "runs"));
        assertTrue(reloaded.getSkillState("chest_sorter", "runs").isEmpty());
        assertTrue(reloaded.getSkillState("chest_sorter", "sorter_cursor").isPresent());
        assertTrue(reloaded.clearSkillState("chest_sorter", null));
        assertTrue(reloaded.getSkillState("chest_sorter", "sorter_cursor").isEmpty());
        assertEquals(9, reloaded.getSkillState("smelt_loop", "runs").orElseThrow().getAsInt());
    }

    @Test
    void persistsStorageTerminalsCapsAt64AndStaysBackwardsCompatible() throws Exception {
        Path file = tempDir.resolve("data").resolve(WorldMemoryStore.FILE_NAME);
        Files.createDirectories(file.getParent());
        // Legacy JSON without storage_terminals key loads cleanly
        Files.writeString(file, "{\"version\":1,\"waypoints\":[],\"chests\":[],\"death_history\":[],\"notes\":{}}", StandardCharsets.UTF_8);

        WorldMemoryStore legacy = new WorldMemoryStore(file);
        legacy.load();
        assertTrue(legacy.listStorageTerminals(null, null).isEmpty());
        assertEquals(List.of(), legacy.toResponseMap("storage_terminals", null).get("storage_terminals"));

        // Persist, deduplicate, and distance-sort terminals
        legacy.upsertStorageTerminal("ae2", "minecraft:overworld", 10, 64, 0, "ae2:terminal", "Far");
        legacy.upsertStorageTerminal("ae2", "minecraft:overworld", 2, 64, 0, "ae2:terminal", "Near");
        legacy.upsertStorageTerminal("ae2", "minecraft:overworld", 2, 64, 0, "ae2:terminal", "Near Updated");
        legacy.upsertStorageTerminal("toms_storage", "minecraft:overworld", 5, 64, 0, "toms_storage:ts.storage_terminal", "Tom");

        WorldMemoryStore reloaded = new WorldMemoryStore(file);
        reloaded.load();
        assertEquals(3, reloaded.listStorageTerminals(null, null).size());
        List<WorldMemoryStore.StorageTerminalEntry> ae2Sorted =
                reloaded.listStorageTerminalsSortedByDistance("ae2", "minecraft:overworld", 0.0, 64.0, 0.0);
        assertEquals(2, ae2Sorted.size());
        assertEquals("Near Updated", ae2Sorted.get(0).label());
        assertEquals("Far", ae2Sorted.get(1).label());

        assertTrue(reloaded.removeStorageTerminal("toms_storage", "minecraft:overworld", 5, 64, 0));
        assertEquals(2, reloaded.listStorageTerminals(null, null).size());

        // Enforce MAX_STORAGE_TERMINALS cap (64)
        for (int i = 0; i < WorldMemoryStore.MAX_STORAGE_TERMINALS + 5; i++) {
            reloaded.upsertStorageTerminal("refinedstorage", "minecraft:overworld", i, 70, 0, "refinedstorage:grid", "Grid " + i);
        }
        assertEquals(WorldMemoryStore.MAX_STORAGE_TERMINALS, reloaded.listStorageTerminals(null, null).size());
    }
}
