package dev.aurelia.player;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldStateSerializerTest {

    @Test
    void serializesOfflineWorldStateWithNullCompanion() {
        WorldStateSerializer.WorldStateData offline = new WorldStateSerializer.WorldStateData(
                false,
                false,
                "partner",
                List.of("minecraft:overworld", "minecraft:the_nether"),
                1000L,
                5000L,
                "clear",
                List.of("Owner"),
                4L,
                null
        );

        JsonObject json = JsonParser.parseString(WorldStateSerializer.toJson(offline)).getAsJsonObject();
        assertFalse(json.get("companion_online").getAsBoolean());
        assertFalse(json.get("world_paused").getAsBoolean());
        assertEquals("partner", json.get("autonomy_mode").getAsString());
        assertEquals("clear", json.get("weather").getAsString());
        assertEquals(1000L, json.get("day_time").getAsLong());
        assertEquals(5000L, json.get("game_time").getAsLong());
        assertEquals(4L, json.get("last_event_id").getAsLong());
        assertTrue(json.get("companion").isJsonNull() || !json.has("companion"));
    }

    @Test
    void serializesFullOnlineCompanionSnapshotMatchingContract() {
        WorldStateSerializer.CompanionStateData companion = new WorldStateSerializer.CompanionStateData(
                "11111111-2222-3333-4444-555555555555",
                "Muse",
                "minecraft:overworld",
                new WorldStateSerializer.Vec3Data(12.5, 64.0, -8.25),
                new WorldStateSerializer.RotationData(90.0, -15.5),
                18.5,
                20.0,
                19,
                4.2,
                7,
                true,
                false,
                "survival",
                new WorldStateSerializer.HeldItemsData(
                        new WorldStateSerializer.ItemStackData("minecraft:iron_sword", 1, "Iron Sword"),
                        new WorldStateSerializer.ItemStackData("minecraft:shield", 1, "Shield")
                ),
                new WorldStateSerializer.InventorySummaryData(
                        2,
                        34,
                        36,
                        List.of(
                                new WorldStateSerializer.ItemStackData("minecraft:iron_sword", 1, "Iron Sword"),
                                new WorldStateSerializer.ItemStackData("minecraft:bread", 12, "Bread")
                        )
                ),
                List.of(
                        new WorldStateSerializer.NearbyPlayerData(
                                "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                                "Owner",
                                4.5,
                                new WorldStateSerializer.Vec3Data(17.0, 64.0, -8.25)
                        )
                ),
                List.of(
                        new WorldStateSerializer.NearbyEntityData(
                                42,
                                "minecraft:cow",
                                "Cow",
                                "creature",
                                9.2,
                                new WorldStateSerializer.Vec3Data(21.7, 64.0, -8.25)
                        ),
                        new WorldStateSerializer.NearbyEntityData(
                                43,
                                "minecraft:sheep",
                                "Sheep",
                                "creature",
                                11.5,
                                new WorldStateSerializer.Vec3Data(23.7, 64.0, -8.25),
                                null,
                                "red"
                        )
                )
        );

        WorldStateSerializer.WorldStateData online = new WorldStateSerializer.WorldStateData(
                true,
                true,
                "assist",
                List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"),
                6000L,
                24000L,
                "rain",
                List.of("Owner", "Muse"),
                12L,
                companion
        );

        JsonObject root = JsonParser.parseString(WorldStateSerializer.toJson(online)).getAsJsonObject();
        assertTrue(root.get("companion_online").getAsBoolean());
        assertTrue(root.get("world_paused").getAsBoolean());
        assertEquals("rain", root.get("weather").getAsString());

        JsonObject c = root.getAsJsonObject("companion");
        assertEquals("Muse", c.get("username").getAsString());
        assertEquals("minecraft:overworld", c.get("dimension").getAsString());
        assertEquals(12.5, c.getAsJsonObject("position").get("x").getAsDouble());
        assertEquals(90.0, c.getAsJsonObject("rotation").get("yaw").getAsDouble());
        assertEquals(18.5, c.get("health").getAsDouble());
        assertEquals(19, c.get("food_level").getAsInt());
        assertEquals(4.2, c.get("saturation").getAsDouble());
        assertEquals("minecraft:iron_sword", c.getAsJsonObject("held_items").getAsJsonObject("main_hand").get("id").getAsString());
        assertEquals("minecraft:shield", c.getAsJsonObject("held_items").getAsJsonObject("off_hand").get("id").getAsString());

        JsonObject inv = c.getAsJsonObject("inventory_summary");
        assertEquals(2, inv.get("used_slots").getAsInt());
        assertEquals(34, inv.get("free_slots").getAsInt());
        assertEquals(36, inv.get("total_slots").getAsInt());
        assertEquals(2, inv.getAsJsonArray("items").size());

        JsonArray nearbyPlayers = c.getAsJsonArray("nearby_players");
        assertEquals(1, nearbyPlayers.size());
        assertEquals("Owner", nearbyPlayers.get(0).getAsJsonObject().get("name").getAsString());

        JsonArray nearbyEntities = c.getAsJsonArray("nearby_entities");
        assertEquals(2, nearbyEntities.size());
        JsonObject cow = nearbyEntities.get(0).getAsJsonObject();
        assertEquals("minecraft:cow", cow.get("type").getAsString());
        assertTrue(cow.get("variant").isJsonNull());
        assertTrue(cow.get("color").isJsonNull());
        JsonObject sheep = nearbyEntities.get(1).getAsJsonObject();
        assertEquals("minecraft:sheep", sheep.get("type").getAsString());
        assertTrue(sheep.get("variant").isJsonNull());
        assertEquals("red", sheep.get("color").getAsString());
    }

    @Test
    void unstuckEscapesOneByTwoHoleToOpenRim() {
        // World model: solid ground up to y=63, except a 1x2 hole carved at (0, 62) and (0, 63).
        // Standing at (0, 62, 0) has solid walls around it; y=64 on the rim is open ground.
        CompanionSessionManager.SafeSpotFinder.BlockPos3 holeOrigin = new CompanionSessionManager.SafeSpotFinder.BlockPos3(0, 62, 0);

        CompanionSessionManager.SafeSpotFinder.SpotPredicate passable = (x, y, z) -> {
            if (y >= 64) {
                return true;
            }
            return x == 0 && z == 0 && (y == 62 || y == 63);
        };
        CompanionSessionManager.SafeSpotFinder.SpotPredicate safeSpot = (x, y, z) ->
                !passable.test(x, y - 1, z) && passable.test(x, y, z) && passable.test(x, y + 1, z);

        Optional<CompanionSessionManager.SafeSpotFinder.BlockPos3> escaped = CompanionSessionManager.SafeSpotFinder.findSafeStandingSpot(
                holeOrigin,
                4,
                -2,
                4,
                true,
                safeSpot,
                passable
        );

        assertTrue(escaped.isPresent());
        CompanionSessionManager.SafeSpotFinder.BlockPos3 dest = escaped.get();
        assertEquals(64, dest.y(), "Expected relocation onto the open rim above the 1x2 hole");
        assertFalse(dest.x() == 0 && dest.z() == 0 && dest.y() == 62);
    }

    @Test
    void unstuckAvoidsHazardsAndReturnsEmptyWhenCompletelySealed() {
        CompanionSessionManager.SafeSpotFinder.BlockPos3 origin = new CompanionSessionManager.SafeSpotFinder.BlockPos3(0, 64, 0);
        Set<CompanionSessionManager.SafeSpotFinder.BlockPos3> safeOnly = Set.of(
                new CompanionSessionManager.SafeSpotFinder.BlockPos3(2, 64, 0)
        );

        Optional<CompanionSessionManager.SafeSpotFinder.BlockPos3> found = CompanionSessionManager.SafeSpotFinder.findSafeStandingSpot(
                origin,
                4,
                -1,
                2,
                true,
                (x, y, z) -> safeOnly.contains(new CompanionSessionManager.SafeSpotFinder.BlockPos3(x, y, z)),
                (x, y, z) -> x >= 2 && y >= 64
        );

        assertTrue(found.isPresent());
        assertEquals(new CompanionSessionManager.SafeSpotFinder.BlockPos3(2, 64, 0), found.get());

        Optional<CompanionSessionManager.SafeSpotFinder.BlockPos3> sealed = CompanionSessionManager.SafeSpotFinder.findSafeStandingSpot(
                origin,
                3,
                -1,
                2,
                true,
                (x, y, z) -> false,
                (x, y, z) -> false
        );
        assertTrue(sealed.isEmpty());
    }

    @Test
    void serializesSurvivalStatusAndLastDeathWhenPresent() {
        var survival = new WorldStateSerializer.SurvivalStatusData(
                "escape_lava", true, false, false, true, 99, "Zombie",
                true, true, 240, 300, 3, List.of()
        );
        var lastDeath = new WorldStateSerializer.LastDeathData(
                "minecraft:the_nether", 12.5, 40.0, -7.25, "lava", "2026-12-26T19:00:00Z"
        );
        var companion = new WorldStateSerializer.CompanionStateData(
                "11111111-2222-3333-4444-555555555555", "Muse", "minecraft:the_nether",
                new WorldStateSerializer.Vec3Data(10.0, 41.0, -5.0),
                new WorldStateSerializer.RotationData(0.0, 0.0),
                6.0, 20.0, 12, 3.0, 5, true, false, "survival",
                new WorldStateSerializer.HeldItemsData(null, null),
                new WorldStateSerializer.InventorySummaryData(0, 36, 36, List.of()),
                List.of(), List.of(), survival, lastDeath
        );
        var world = new WorldStateSerializer.WorldStateData(
                true, false, "partner", List.of("minecraft:overworld", "minecraft:the_nether"),
                100L, 200L, "clear", List.of("Muse"), 9L, companion
        );
        JsonObject root = JsonParser.parseString(WorldStateSerializer.toJson(world)).getAsJsonObject();
        JsonObject c = root.getAsJsonObject("companion");
        assertEquals("escape_lava", c.getAsJsonObject("survival").get("active_reflex").getAsString());
        assertTrue(c.getAsJsonObject("survival").get("combat_active").getAsBoolean());
        assertEquals(3, c.getAsJsonObject("survival").get("eaten_unique_foods").getAsInt());
        assertEquals("lava", c.getAsJsonObject("last_death").get("cause").getAsString());
        assertEquals("minecraft:the_nether", c.getAsJsonObject("last_death").get("dimension").getAsString());
        assertTrue(c.has("current_action") && c.get("current_action").isJsonNull());
    }

    @Test
    void serializesCurrentActionRunningSuspendedAndNullWhenIdle() {
        java.util.Map<String, Object> runningAction = new java.util.LinkedHashMap<>();
        runningAction.put("id", "act-7");
        runningAction.put("type", "move");
        runningAction.put("status", "moving");
        runningAction.put("elapsed_ticks", 42);
        runningAction.put("social_paused", false);
        runningAction.put("suspended", false);
        runningAction.put("suspended_reason", null);
        runningAction.put("details", java.util.Map.of("tolerance", 1.5));
        runningAction.put("progress", java.util.Map.of("distance_remaining", 12.5, "replans", 1, "stuck", false));

        var runningCompanion = new WorldStateSerializer.CompanionStateData(
                "11111111-2222-3333-4444-555555555555", "Muse", "minecraft:overworld",
                new WorldStateSerializer.Vec3Data(0.0, 64.0, 0.0),
                new WorldStateSerializer.RotationData(0.0, 0.0),
                20.0, 20.0, 20, 5.0, 0, true, false, "survival",
                new WorldStateSerializer.HeldItemsData(null, null),
                new WorldStateSerializer.InventorySummaryData(0, 36, 36, List.of()),
                List.of(), List.of(), null, null, null, null, runningAction
        );
        var runningWorld = new WorldStateSerializer.WorldStateData(
                true, false, "partner", List.of("minecraft:overworld"),
                100L, 200L, "clear", List.of("Muse"), 15L, runningCompanion
        );
        JsonObject runningJson = JsonParser.parseString(WorldStateSerializer.toJson(runningWorld))
                .getAsJsonObject().getAsJsonObject("companion").getAsJsonObject("current_action");
        assertEquals("act-7", runningJson.get("id").getAsString());
        assertEquals("move", runningJson.get("type").getAsString());
        assertEquals(42, runningJson.get("elapsed_ticks").getAsInt());
        assertFalse(runningJson.get("suspended").getAsBoolean());
        assertTrue(runningJson.get("suspended_reason").isJsonNull());
        assertEquals(12.5, runningJson.getAsJsonObject("progress").get("distance_remaining").getAsDouble());

        java.util.Map<String, Object> suspendedAction = new java.util.LinkedHashMap<>();
        suspendedAction.put("id", "act-8");
        suspendedAction.put("type", "follow");
        suspendedAction.put("status", "suspended");
        suspendedAction.put("elapsed_ticks", 120);
        suspendedAction.put("social_paused", false);
        suspendedAction.put("suspended", true);
        suspendedAction.put("suspended_reason", "combat");
        suspendedAction.put("details", java.util.Map.of("player", "Owner"));
        suspendedAction.put("progress", java.util.Map.of("stuck", false, "consecutive_failures", 0));

        var suspendedCompanion = new WorldStateSerializer.CompanionStateData(
                "11111111-2222-3333-4444-555555555555", "Muse", "minecraft:overworld",
                new WorldStateSerializer.Vec3Data(0.0, 64.0, 0.0),
                new WorldStateSerializer.RotationData(0.0, 0.0),
                14.0, 20.0, 20, 5.0, 0, true, false, "survival",
                new WorldStateSerializer.HeldItemsData(null, null),
                new WorldStateSerializer.InventorySummaryData(0, 36, 36, List.of()),
                List.of(), List.of(), null, null, null, null, suspendedAction
        );
        var suspendedWorld = new WorldStateSerializer.WorldStateData(
                true, false, "partner", List.of("minecraft:overworld"),
                100L, 200L, "clear", List.of("Muse"), 16L, suspendedCompanion
        );
        JsonObject suspendedJson = JsonParser.parseString(WorldStateSerializer.toJson(suspendedWorld))
                .getAsJsonObject().getAsJsonObject("companion").getAsJsonObject("current_action");
        assertEquals("act-8", suspendedJson.get("id").getAsString());
        assertEquals("suspended", suspendedJson.get("status").getAsString());
        assertTrue(suspendedJson.get("suspended").getAsBoolean());
        assertEquals("combat", suspendedJson.get("suspended_reason").getAsString());
    }

    @Test
    void serializesActiveEffectsAndBoundedItemComponents() {
        java.util.Map<String, Object> components = new java.util.LinkedHashMap<>();
        components.put("minecraft:custom_data", java.util.Map.of("charge", 4200));
        components.put("modid:pylon_card", java.util.Map.of("filled", 75, "capacity", 100));
        var pylonCard = new WorldStateSerializer.ItemStackData(
                "modid:pylon_card", 1, "Pylon Card", components
        );
        var speed = new WorldStateSerializer.StatusEffectData(
                "minecraft:speed", "Speed", 1, 600, false, false, true, true
        );
        var companion = new WorldStateSerializer.CompanionStateData(
                "11111111-2222-3333-4444-555555555555", "Muse", "minecraft:overworld",
                new WorldStateSerializer.Vec3Data(0.0, 64.0, 0.0),
                new WorldStateSerializer.RotationData(0.0, 0.0),
                20.0, 20.0, 20, 5.0, 0, true, false, "survival",
                new WorldStateSerializer.HeldItemsData(pylonCard, null),
                new WorldStateSerializer.InventorySummaryData(1, 35, 36, List.of(pylonCard)),
                List.of(), List.of(), null, null, null, null, null,
                0, true, false, false, List.of(speed)
        );
        var world = new WorldStateSerializer.WorldStateData(
                true, false, "partner", List.of("minecraft:overworld"),
                100L, 200L, "clear", List.of("Muse"), 17L, companion
        );

        JsonObject c = JsonParser.parseString(WorldStateSerializer.toJson(world))
                .getAsJsonObject().getAsJsonObject("companion");
        JsonArray effects = c.getAsJsonArray("effects");
        assertEquals(1, effects.size());
        JsonObject effect = effects.get(0).getAsJsonObject();
        assertEquals("minecraft:speed", effect.get("id").getAsString());
        assertEquals("Speed", effect.get("name").getAsString());
        assertEquals(1, effect.get("amplifier").getAsInt());
        assertEquals(600, effect.get("duration_ticks").getAsInt());
        assertFalse(effect.get("infinite").getAsBoolean());
        assertFalse(effect.get("ambient").getAsBoolean());
        assertTrue(effect.get("show_particles").getAsBoolean());
        assertTrue(effect.get("show_icon").getAsBoolean());

        JsonObject held = c.getAsJsonObject("held_items").getAsJsonObject("main_hand");
        assertEquals(75, held.getAsJsonObject("components")
                .getAsJsonObject("modid:pylon_card").get("filled").getAsInt());
        JsonObject invItem = c.getAsJsonObject("inventory_summary")
                .getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals(4200, invItem.getAsJsonObject("components")
                .getAsJsonObject("minecraft:custom_data").get("charge").getAsInt());
    }
}
