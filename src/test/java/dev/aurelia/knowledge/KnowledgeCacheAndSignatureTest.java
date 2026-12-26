package dev.aurelia.knowledge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnowledgeCacheAndSignatureTest {

    @TempDir
    Path tempDir;

    @Test
    void signatureIsDeterministicRegardlessOfInputOrder() {
        String sigA = ModpackSignature.compute(
                1,
                List.of("patchouli=1.21-88", "minecraft=1.21.1", "aurelia=0.1.0"),
                List.of("mod/patchouli", "vanilla")
        );
        String sigB = ModpackSignature.compute(
                1,
                List.of("aurelia=0.1.0", "minecraft=1.21.1", "patchouli=1.21-88"),
                List.of("vanilla", "mod/patchouli")
        );
        assertEquals(sigA, sigB);
        assertEquals(64, sigA.length());
    }

    @Test
    void signatureChangesWhenModVersionPackOrSchemaChanges() {
        String base = ModpackSignature.compute(1, List.of("minecraft=1.21.1", "aurelia=0.1.0"), List.of("vanilla"));
        String bumpedMod = ModpackSignature.compute(1, List.of("minecraft=1.21.1", "aurelia=0.2.0"), List.of("vanilla"));
        String extraPack = ModpackSignature.compute(1, List.of("minecraft=1.21.1", "aurelia=0.1.0"), List.of("vanilla", "custom_pack"));
        String bumpedSchema = ModpackSignature.compute(2, List.of("minecraft=1.21.1", "aurelia=0.1.0"), List.of("vanilla"));

        assertNotEquals(base, bumpedMod);
        assertNotEquals(base, extraPack);
        assertNotEquals(base, bumpedSchema);

        String modsOnlyA = ModpackSignature.computeModsOnly(1, List.of("minecraft=1.21.1", "aurelia=0.1.0"));
        String modsOnlyB = ModpackSignature.computeModsOnly(1, List.of("aurelia=0.1.0", "minecraft=1.21.1"));
        assertEquals(modsOnlyA, modsOnlyB);
    }

    @Test
    void cacheRoundTripsAtomicallyAndAppliesClientDelta() throws Exception {
        KnowledgeCacheStore store = new KnowledgeCacheStore(tempDir);
        String sig = ModpackSignature.compute(ModpackSignature.SCHEMA_VERSION, List.of("minecraft=1.21.1"), List.of("vanilla"));
        String modsSig = ModpackSignature.computeModsOnly(ModpackSignature.SCHEMA_VERSION, List.of("minecraft=1.21.1"));

        RecipeIndex.RecipeEntry recipe = new RecipeIndex.RecipeEntry(
                "minecraft:stick",
                "minecraft:crafting",
                "minecraft",
                List.of(new RecipeIndex.RecipeOutput("minecraft:stick", 4)),
                List.of(new RecipeIndex.RecipeIngredient(List.of("minecraft:oak_planks"), List.of("minecraft:planks"), 2)),
                RecipeIndex.SOURCE_RECIPE_MANAGER,
                "Stick"
        );
        BookIndex.BookEntry book = new BookIndex.BookEntry(
                "patchouli:demo:guide:intro",
                "patchouli",
                "demo",
                "guide",
                "Demo Guide",
                "Basics",
                "Intro",
                "Hello world",
                List.of("minecraft:stick"),
                "data/demo/patchouli_books/guide/entries/intro.json"
        );
        BlockPaletteIndex.BlockEntry block = new BlockPaletteIndex.BlockEntry(
                "minecraft:oak_planks",
                "minecraft",
                "Oak Planks",
                "full_cube",
                List.of("minecraft:planks"),
                Map.of(),
                0,
                true,
                true,
                new int[]{162, 130, 78},
                "#a2824e",
                new double[]{37.1, 35.0, 47.1},
                BlockPaletteIndex.COLOR_SOURCE_TEXTURE
        );

        KnowledgeCacheStore.CacheMeta meta = new KnowledgeCacheStore.CacheMeta(
                ModpackSignature.SCHEMA_VERSION, sig, modsSig, 123456L, 1, 1, 1, 1, 1
        );
        store.save(meta, List.of(recipe), List.of(book), List.of(block));

        Optional<KnowledgeCacheStore.CachedSnapshot> loaded = store.load(sig);
        assertTrue(loaded.isPresent());
        assertEquals(1, loaded.get().recipes().size());
        assertEquals("minecraft:stick", loaded.get().recipes().get(0).recipeId());
        assertEquals(1, loaded.get().books().size());
        assertEquals(1, loaded.get().blocks().size());
        assertFalse(store.hasClientEnrichment(sig, modsSig));

        // Save optional client delta and verify it loads alongside the base snapshot
        KnowledgeCacheStore.ClientDelta delta = new KnowledgeCacheStore.ClientDelta(
                ModpackSignature.SCHEMA_VERSION,
                modsSig,
                222222L,
                List.of(new RecipeIndex.RecipeEntry(
                        "emi:custom_alloy",
                        "emi:alloy",
                        "emi",
                        List.of(new RecipeIndex.RecipeOutput("demo:alloy", 1)),
                        List.of(new RecipeIndex.RecipeIngredient(List.of("minecraft:iron_ingot"), List.of(), 1)),
                        RecipeIndex.SOURCE_EMI,
                        "Alloy"
                )),
                Map.of("minecraft:grass_block", new int[]{110, 175, 70})
        );
        store.saveClientDelta(sig, delta);
        assertTrue(store.hasClientEnrichment(sig, modsSig));

        Optional<KnowledgeCacheStore.CachedSnapshot> loadedWithDelta = store.load(sig);
        assertTrue(loadedWithDelta.isPresent());
        assertTrue(loadedWithDelta.get().clientDelta() != null);
        assertEquals(1, loadedWithDelta.get().clientDelta().extraRecipes().size());
        assertArrayEquals(new int[]{110, 175, 70}, loadedWithDelta.get().clientDelta().blockColors().get("minecraft:grass_block"));
    }

    @Test
    void corruptedCacheFallsBackToEmptyAndCorruptedDeltaIsIgnored() throws Exception {
        KnowledgeCacheStore store = new KnowledgeCacheStore(tempDir);
        String sig = ModpackSignature.compute(ModpackSignature.SCHEMA_VERSION, List.of("minecraft=1.21.1"), List.of("vanilla"));
        String modsSig = ModpackSignature.computeModsOnly(ModpackSignature.SCHEMA_VERSION, List.of("minecraft=1.21.1"));

        store.save(
                new KnowledgeCacheStore.CacheMeta(ModpackSignature.SCHEMA_VERSION, sig, modsSig, 1L, 1, 1, 0, 0, 0),
                List.of(),
                List.of(),
                List.of()
        );

        // Corrupt client delta only -> base cache must still load cleanly
        Files.writeString(store.signatureDir(sig).resolve(KnowledgeCacheStore.CLIENT_DELTA_FILE), "not-gzip", StandardCharsets.UTF_8);
        Optional<KnowledgeCacheStore.CachedSnapshot> withBadDelta = store.load(sig);
        assertTrue(withBadDelta.isPresent());
        assertTrue(withBadDelta.get().clientDelta() == null);

        // Corrupt recipes.json.gz -> base cache load returns empty cleanly
        Files.writeString(store.signatureDir(sig).resolve(KnowledgeCacheStore.RECIPES_FILE), "corrupt", StandardCharsets.UTF_8);
        assertTrue(store.load(sig).isEmpty());
    }

    @Test
    void gunzipBoundedRejectsOversizedPayloads() throws Exception {
        byte[] raw = "a".repeat(2048).getBytes(StandardCharsets.UTF_8);
        byte[] gz = KnowledgeCacheStore.gzipBytes(raw);
        assertEquals(2048, KnowledgeCacheStore.gunzipBounded(gz, 4096).length);
        boolean threw = false;
        try {
            KnowledgeCacheStore.gunzipBounded(gz, 1024);
        } catch (Exception expected) {
            threw = true;
        }
        assertTrue(threw);
    }
}
