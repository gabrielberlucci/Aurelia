package dev.aurelia.player;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentityStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void createsPersistedDefaultProfileAndReusesFixedUuidAcrossReloads() throws Exception {
        Path file = tempDir.resolve("config").resolve("muse_identity.json");
        IdentityStore firstStore = new IdentityStore(file);
        IdentityStore.IdentityProfile created = firstStore.loadOrCreate();

        assertNotNull(created.uuid());
        assertEquals("Muse", created.username());
        assertEquals("none", created.skin().source());
        assertEquals("", created.skin().value());
        assertEquals("slim", created.skin().model());
        assertTrue(Files.exists(file));

        JsonObject raw = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(created.uuid().toString(), raw.get("uuid").getAsString());
        assertEquals("Muse", raw.get("username").getAsString());
        assertEquals("slim", raw.getAsJsonObject("skin").get("model").getAsString());

        IdentityStore reloadedStore = new IdentityStore(file);
        IdentityStore.IdentityProfile reloaded = reloadedStore.loadOrCreate();
        assertEquals(created.uuid(), reloaded.uuid());
        assertEquals(created.username(), reloaded.username());
        assertEquals(created.skin(), reloaded.skin());
    }

    @Test
    void profileUpdatesKeepFixedUuidStrictlyImmutable() {
        Path file = tempDir.resolve("muse_identity.json");
        IdentityStore store = new IdentityStore(file);
        UUID fixedUuid = store.loadOrCreate().uuid();

        IdentityStore.IdentityProfile renamed = store.updateUsername("AureliaBot");
        assertEquals(fixedUuid, renamed.uuid());
        assertEquals("AureliaBot", renamed.username());

        IdentityStore.IdentityProfile reskinned = store.updateSkin(
                new IdentityStore.SkinProfile("url", "https://example.invalid/skin.png", "classic")
        );
        assertEquals(fixedUuid, reskinned.uuid());
        assertEquals("url", reskinned.skin().source());
        assertEquals("classic", reskinned.skin().model());

        IdentityStore freshReader = new IdentityStore(file);
        IdentityStore.IdentityProfile persisted = freshReader.loadOrCreate();
        assertEquals(fixedUuid, persisted.uuid());
        assertEquals("AureliaBot", persisted.username());
        assertEquals("classic", persisted.skin().model());
    }

    @Test
    void recoversSafelyFromCorruptedJsonAndBacksUpFile() throws Exception {
        Path file = tempDir.resolve("muse_identity.json");
        Files.writeString(file, "{ not valid json !!!", StandardCharsets.UTF_8);

        IdentityStore store = new IdentityStore(file);
        IdentityStore.IdentityProfile recovered = store.loadOrCreate();

        assertNotNull(recovered.uuid());
        assertEquals("Muse", recovered.username());
        assertTrue(Files.exists(tempDir.resolve("muse_identity.json.corrupt")));

        IdentityStore reloaded = new IdentityStore(file);
        assertEquals(recovered.uuid(), reloaded.loadOrCreate().uuid());
    }

    @Test
    void repairsMissingOptionalFieldsWithoutChangingValidUuid() throws Exception {
        Path file = tempDir.resolve("muse_identity.json");
        UUID existingUuid = UUID.randomUUID();
        Files.writeString(file, "{\"uuid\": \"" + existingUuid + "\", \"username\": \"  \"}", StandardCharsets.UTF_8);

        IdentityStore store = new IdentityStore(file);
        IdentityStore.IdentityProfile repaired = store.loadOrCreate();

        assertEquals(existingUuid, repaired.uuid());
        assertEquals("Muse", repaired.username());
        assertEquals("slim", repaired.skin().model());
        assertNotEquals("", repaired.uuid().toString());
    }
}
