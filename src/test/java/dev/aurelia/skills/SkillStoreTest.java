package dev.aurelia.skills;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillStoreTest {

    @TempDir
    Path tempDir;

    private static final String VALID_LUA = """
            function run(params)
                return { ok = true, summary = "ok" }
            end
            """;

    @Test
    void persistsAtomicallyAndMatchesModVersionCompatibility() {
        SkillStore store = new SkillStore(tempDir);
        store.load();

        JsonObject schema = new JsonObject();
        schema.addProperty("target", "string");

        SkillRecord.StoredSkill vanilla = store.save(new SkillRecord.SkillSaveInput(
                "chest_sorter",
                "vanilla",
                "*",
                "Chest Sorter",
                "Bounded sorter",
                VALID_LUA,
                List.of("storage", "sorting", "STORAGE"),
                schema
        ));
        SkillRecord.StoredSkill mekExact = store.save(new SkillRecord.SkillSaveInput(
                "mek_enrichment",
                "mekanism",
                "10.7.1",
                "Mekanism Enrichment",
                "Loads enrichment chamber",
                VALID_LUA,
                List.of("mekanism", "processing"),
                null
        ));
        SkillRecord.StoredSkill mekWild = store.save(new SkillRecord.SkillSaveInput(
                "mek_generic",
                "mekanism",
                "*",
                "Mekanism Generic",
                "Any Mekanism version",
                VALID_LUA,
                List.of("mekanism"),
                null
        ));

        assertEquals(3, store.size());
        assertEquals(64, vanilla.contentHash().length());
        assertEquals(List.of("storage", "sorting"), vanilla.tags());
        assertTrue(Files.exists(store.indexPath()));
        assertTrue(Files.exists(store.luaSourcePath("chest_sorter")));

        // Record last run metadata
        store.recordLastRun("chest_sorter", new SkillRecord.LastRunSummary(
                "skill-1", "completed", "2026-12-26T00:00:00Z", "Sorted 12 items", 42, 8500L, null
        ));

        // Reload in a fresh store instance
        SkillStore reloaded = new SkillStore(tempDir);
        reloaded.load();
        assertEquals(3, reloaded.size());
        SkillRecord.StoredSkill reloadedSorter = reloaded.get("chest_sorter").orElseThrow();
        assertEquals(VALID_LUA, reloadedSorter.source());
        assertNotNull(reloadedSorter.lastRun());
        assertEquals("completed", reloadedSorter.lastRun().status());
        assertEquals(42, reloadedSorter.lastRun().ticks());

        // Compatibility checks
        Map<String, String> loadedNoMek = Map.of("minecraft", "1.21.1", "aurelia", "0.1.0");
        assertTrue(SkillStore.isCompatible("vanilla", "*", loadedNoMek));
        assertTrue(SkillStore.isCompatible("global", "*", loadedNoMek));
        assertFalse(SkillStore.isCompatible(mekExact.modId(), mekExact.modVersion(), loadedNoMek));
        assertFalse(SkillStore.isCompatible(mekWild.modId(), mekWild.modVersion(), loadedNoMek));

        Map<String, String> loadedOldMek = Map.of("mekanism", "10.6.0");
        assertFalse(SkillStore.isCompatible(mekExact.modId(), mekExact.modVersion(), loadedOldMek));
        assertTrue(SkillStore.isCompatible(mekWild.modId(), mekWild.modVersion(), loadedOldMek));

        Map<String, String> loadedExactMek = Map.of("mekanism", "10.7.1");
        assertTrue(SkillStore.isCompatible(mekExact.modId(), mekExact.modVersion(), loadedExactMek));

        // Filtering via list()
        assertEquals(1, reloaded.list(null, null, null, true, loadedNoMek, null).size());
        assertEquals(2, reloaded.list("mekanism", null, null, false, loadedNoMek, null).size());
        assertEquals(1, reloaded.list("mekanism", "10.6.0", null, true, loadedOldMek, null).size());
        assertEquals(1, reloaded.list(null, null, "processing", false, loadedExactMek, null).size());
    }

    @Test
    void enforcesValidationBoundsAndRecoversFromCorruptIndex() throws Exception {
        SkillStore store = new SkillStore(tempDir);
        store.load();

        assertThrows(IllegalArgumentException.class, () -> store.save(new SkillRecord.SkillSaveInput(
                "Invalid Skill ID!", "vanilla", "*", "t", "d", VALID_LUA, List.of(), null
        )));
        assertThrows(IllegalArgumentException.class, () -> store.save(new SkillRecord.SkillSaveInput(
                "too_big", "vanilla", "*", "t", "d", "a".repeat(SkillStore.MAX_SOURCE_BYTES + 1), List.of(), null
        )));

        store.save(new SkillRecord.SkillSaveInput(
                "temp_skill", "vanilla", "*", "Temp", "Temp", VALID_LUA, List.of(), null
        ));
        assertTrue(store.delete("temp_skill"));
        assertFalse(store.delete("temp_skill"));
        assertFalse(Files.exists(store.luaSourcePath("temp_skill")));

        // Corrupt index recovery
        Files.writeString(store.indexPath(), "{ broken json", StandardCharsets.UTF_8);
        SkillStore recovered = new SkillStore(tempDir);
        recovered.load();
        assertEquals(0, recovered.size());
        assertTrue(Files.exists(tempDir.resolve(SkillStore.INDEX_FILE_NAME + ".corrupt")));
    }
}
