package dev.aurelia.player;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure Java data contract and compact JSON serializer for {@code GET /world/state}.
 * Free of Minecraft class references so contract compliance can be unit-tested offline.
 */
public final class WorldStateSerializer {

    public static final int MAX_NEARBY_ENTITIES = 32;
    public static final int MAX_NEARBY_PLAYERS = 32;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    private WorldStateSerializer() {
    }

    /**
     * Converts a {@link WorldStateData} snapshot into a wire-contract JSON map suitable for Gson serialization.
     */
    public static Map<String, Object> toResponseMap(WorldStateData data) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("companion_online", data.companionOnline());
        root.put("world_paused", data.worldPaused());
        root.put("autonomy_mode", data.autonomyMode());
        root.put("dimensions", data.dimensions());
        root.put("day_time", data.dayTime());
        root.put("game_time", data.gameTime());
        root.put("weather", data.weather());
        root.put("online_players", data.onlinePlayers());
        root.put("last_event_id", data.lastEventId());
        root.put("companion", data.companion() != null ? toCompanionMap(data.companion()) : null);
        return root;
    }

    /**
     * Serializes a {@link WorldStateData} snapshot to compact JSON (preserving explicit {@code null} fields).
     */
    public static String toJson(WorldStateData data) {
        return GSON.toJson(toResponseMap(data));
    }

    private static Map<String, Object> toCompanionMap(CompanionStateData c) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("uuid", c.uuid());
        map.put("username", c.username());
        map.put("dimension", c.dimension());
        map.put("position", toVec3Map(c.position()));
        map.put("rotation", toRotationMap(c.rotation()));
        map.put("health", c.health());
        map.put("max_health", c.maxHealth());
        map.put("food_level", c.foodLevel());
        map.put("saturation", c.saturation());
        map.put("experience_level", c.experienceLevel());
        map.put("on_ground", c.onGround());
        map.put("in_water", c.inWater());
        map.put("game_mode", c.gameMode());
        map.put("selected_hotbar_slot", c.selectedHotbarSlot());
        map.put("alive", c.alive());
        map.put("awaiting_respawn", c.awaitingRespawn());
        map.put("sleeping", c.sleeping());
        map.put("effects", c.effects() != null
                ? c.effects().stream().map(WorldStateSerializer::toEffectMap).toList()
                : List.of());

        Map<String, Object> held = new LinkedHashMap<>();
        held.put("main_hand", c.heldItems().mainHand() != null ? toItemMap(c.heldItems().mainHand()) : null);
        held.put("off_hand", c.heldItems().offHand() != null ? toItemMap(c.heldItems().offHand()) : null);
        map.put("held_items", held);

        Map<String, Object> inv = new LinkedHashMap<>();
        inv.put("used_slots", c.inventorySummary().usedSlots());
        inv.put("free_slots", c.inventorySummary().freeSlots());
        inv.put("total_slots", c.inventorySummary().totalSlots());
        inv.put("items", c.inventorySummary().items().stream().map(WorldStateSerializer::toItemMap).toList());
        map.put("inventory_summary", inv);

        map.put("nearby_players", c.nearbyPlayers().stream().map(WorldStateSerializer::toNearbyPlayerMap).toList());
        map.put("nearby_entities", c.nearbyEntities().stream().map(WorldStateSerializer::toNearbyEntityMap).toList());
        map.put("survival", c.survival() != null ? toSurvivalMap(c.survival()) : null);
        map.put("last_death", c.lastDeath() != null ? toLastDeathMap(c.lastDeath()) : null);
        map.put("curios", c.curios() != null ? c.curios().stream().map(WorldStateSerializer::toCurioSlotMap).toList() : null);
        map.put("backpack", c.backpack() != null ? toBackpackMap(c.backpack()) : null);
        map.put("current_action", c.currentAction());
        return map;
    }

    private static Map<String, Object> toCurioSlotMap(CurioSlotData slot) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("slot_type", slot.slotType());
        map.put("slot_index", slot.slotIndex());
        map.put("cosmetic", slot.cosmetic());
        map.put("item", slot.item() != null ? toItemMap(slot.item()) : null);
        return map;
    }

    private static Map<String, Object> toBackpackMap(BackpackSummaryData bp) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("count", bp.count());
        map.put("used_slots", bp.usedSlots());
        map.put("total_slots", bp.totalSlots());
        map.put("sources", bp.sources());
        return map;
    }

    private static Map<String, Object> toSurvivalMap(SurvivalStatusData s) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("active_reflex", s.activeReflex());
        map.put("retreating", s.retreating());
        map.put("eating", s.eating());
        map.put("drinking_potion", s.drinkingPotion());
        map.put("combat_active", s.combatActive());
        map.put("combat_target_id", s.combatTargetId());
        map.put("combat_target_name", s.combatTargetName());
        map.put("in_lava", s.inLava());
        map.put("on_fire", s.onFire());
        map.put("air_supply", s.airSupply());
        map.put("max_air_supply", s.maxAirSupply());
        map.put("eaten_unique_foods", s.eatenUniqueFoods());
        map.put("spell_providers", s.spellProviders());
        return map;
    }

    private static Map<String, Object> toLastDeathMap(LastDeathData d) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("dimension", d.dimension());
        map.put("x", d.x());
        map.put("y", d.y());
        map.put("z", d.z());
        map.put("cause", d.cause());
        map.put("timestamp", d.timestamp());
        return map;
    }

    private static Map<String, Object> toVec3Map(Vec3Data v) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("x", v.x());
        map.put("y", v.y());
        map.put("z", v.z());
        return map;
    }

    private static Map<String, Object> toRotationMap(RotationData r) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("yaw", r.yaw());
        map.put("pitch", r.pitch());
        return map;
    }

    private static Map<String, Object> toEffectMap(StatusEffectData effect) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", effect.id());
        map.put("name", effect.name());
        map.put("amplifier", effect.amplifier());
        map.put("duration_ticks", effect.durationTicks());
        map.put("infinite", effect.infinite());
        map.put("ambient", effect.ambient());
        map.put("show_particles", effect.showParticles());
        map.put("show_icon", effect.showIcon());
        return map;
    }

    private static Map<String, Object> toItemMap(ItemStackData item) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", item.id());
        map.put("count", item.count());
        map.put("display_name", item.displayName());
        map.put("components", item.components() != null && !item.components().isEmpty()
                ? item.components()
                : null);
        return map;
    }

    private static Map<String, Object> toNearbyPlayerMap(NearbyPlayerData p) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("uuid", p.uuid());
        map.put("name", p.name());
        map.put("distance", p.distance());
        map.put("position", toVec3Map(p.position()));
        return map;
    }

    private static Map<String, Object> toNearbyEntityMap(NearbyEntityData e) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", e.id());
        map.put("type", e.type());
        map.put("name", e.name());
        map.put("category", e.category());
        map.put("variant", e.variant());
        map.put("color", e.color());
        map.put("distance", e.distance());
        map.put("position", toVec3Map(e.position()));
        return map;
    }

    public record Vec3Data(double x, double y, double z) {
    }

    public record RotationData(double yaw, double pitch) {
    }

    public record ItemStackData(String id, int count, String displayName, Map<String, Object> components) {
        public ItemStackData(String id, int count, String displayName) {
            this(id, count, displayName, null);
        }
    }

    public record HeldItemsData(ItemStackData mainHand, ItemStackData offHand) {
    }

    public record InventorySummaryData(int usedSlots, int freeSlots, int totalSlots, List<ItemStackData> items) {
    }

    public record NearbyPlayerData(String uuid, String name, double distance, Vec3Data position) {
    }

    public record NearbyEntityData(
            int id,
            String type,
            String name,
            String category,
            double distance,
            Vec3Data position,
            String variant,
            String color
    ) {
        public NearbyEntityData(int id, String type, String name, String category, double distance, Vec3Data position) {
            this(id, type, name, category, distance, position, null, null);
        }
    }

    public record SurvivalStatusData(
            String activeReflex,
            boolean retreating,
            boolean eating,
            boolean drinkingPotion,
            boolean combatActive,
            Integer combatTargetId,
            String combatTargetName,
            boolean inLava,
            boolean onFire,
            int airSupply,
            int maxAirSupply,
            int eatenUniqueFoods,
            List<String> spellProviders
    ) {
    }

    public record LastDeathData(
            String dimension,
            double x,
            double y,
            double z,
            String cause,
            String timestamp
    ) {
    }

    public record CurioSlotData(
            String slotType,
            int slotIndex,
            boolean cosmetic,
            ItemStackData item
    ) {
    }

    public record BackpackSummaryData(
            int count,
            int usedSlots,
            int totalSlots,
            List<String> sources
    ) {
    }

    public record StatusEffectData(
            String id,
            String name,
            int amplifier,
            int durationTicks,
            boolean infinite,
            boolean ambient,
            boolean showParticles,
            boolean showIcon
    ) {
    }

    public record CompanionStateData(
            String uuid,
            String username,
            String dimension,
            Vec3Data position,
            RotationData rotation,
            double health,
            double maxHealth,
            int foodLevel,
            double saturation,
            int experienceLevel,
            boolean onGround,
            boolean inWater,
            String gameMode,
            HeldItemsData heldItems,
            InventorySummaryData inventorySummary,
            List<NearbyPlayerData> nearbyPlayers,
            List<NearbyEntityData> nearbyEntities,
            SurvivalStatusData survival,
            LastDeathData lastDeath,
            List<CurioSlotData> curios,
            BackpackSummaryData backpack,
            Map<String, Object> currentAction,
            int selectedHotbarSlot,
            boolean alive,
            boolean awaitingRespawn,
            boolean sleeping,
            List<StatusEffectData> effects
    ) {
        public CompanionStateData(
                String uuid,
                String username,
                String dimension,
                Vec3Data position,
                RotationData rotation,
                double health,
                double maxHealth,
                int foodLevel,
                double saturation,
                int experienceLevel,
                boolean onGround,
                boolean inWater,
                String gameMode,
                HeldItemsData heldItems,
                InventorySummaryData inventorySummary,
                List<NearbyPlayerData> nearbyPlayers,
                List<NearbyEntityData> nearbyEntities,
                SurvivalStatusData survival,
                LastDeathData lastDeath,
                List<CurioSlotData> curios,
                BackpackSummaryData backpack,
                Map<String, Object> currentAction,
                int selectedHotbarSlot,
                boolean alive,
                boolean awaitingRespawn,
                boolean sleeping
        ) {
            this(uuid, username, dimension, position, rotation, health, maxHealth, foodLevel, saturation,
                    experienceLevel, onGround, inWater, gameMode, heldItems, inventorySummary, nearbyPlayers,
                    nearbyEntities, survival, lastDeath, curios, backpack, currentAction,
                    selectedHotbarSlot, alive, awaitingRespawn, sleeping, List.of());
        }

        public CompanionStateData(
                String uuid,
                String username,
                String dimension,
                Vec3Data position,
                RotationData rotation,
                double health,
                double maxHealth,
                int foodLevel,
                double saturation,
                int experienceLevel,
                boolean onGround,
                boolean inWater,
                String gameMode,
                HeldItemsData heldItems,
                InventorySummaryData inventorySummary,
                List<NearbyPlayerData> nearbyPlayers,
                List<NearbyEntityData> nearbyEntities,
                SurvivalStatusData survival,
                LastDeathData lastDeath,
                List<CurioSlotData> curios,
                BackpackSummaryData backpack,
                Map<String, Object> currentAction
        ) {
            this(uuid, username, dimension, position, rotation, health, maxHealth, foodLevel, saturation,
                    experienceLevel, onGround, inWater, gameMode, heldItems, inventorySummary, nearbyPlayers,
                    nearbyEntities, survival, lastDeath, curios, backpack, currentAction,
                    0, true, false, false, List.of());
        }

        public CompanionStateData(
                String uuid,
                String username,
                String dimension,
                Vec3Data position,
                RotationData rotation,
                double health,
                double maxHealth,
                int foodLevel,
                double saturation,
                int experienceLevel,
                boolean onGround,
                boolean inWater,
                String gameMode,
                HeldItemsData heldItems,
                InventorySummaryData inventorySummary,
                List<NearbyPlayerData> nearbyPlayers,
                List<NearbyEntityData> nearbyEntities,
                SurvivalStatusData survival,
                LastDeathData lastDeath,
                List<CurioSlotData> curios,
                BackpackSummaryData backpack
        ) {
            this(uuid, username, dimension, position, rotation, health, maxHealth, foodLevel, saturation,
                    experienceLevel, onGround, inWater, gameMode, heldItems, inventorySummary, nearbyPlayers,
                    nearbyEntities, survival, lastDeath, curios, backpack, null,
                    0, true, false, false, List.of());
        }

        public CompanionStateData(
                String uuid,
                String username,
                String dimension,
                Vec3Data position,
                RotationData rotation,
                double health,
                double maxHealth,
                int foodLevel,
                double saturation,
                int experienceLevel,
                boolean onGround,
                boolean inWater,
                String gameMode,
                HeldItemsData heldItems,
                InventorySummaryData inventorySummary,
                List<NearbyPlayerData> nearbyPlayers,
                List<NearbyEntityData> nearbyEntities,
                SurvivalStatusData survival,
                LastDeathData lastDeath
        ) {
            this(uuid, username, dimension, position, rotation, health, maxHealth, foodLevel, saturation,
                    experienceLevel, onGround, inWater, gameMode, heldItems, inventorySummary, nearbyPlayers,
                    nearbyEntities, survival, lastDeath, null, null, null, 0, true, false, false, List.of());
        }

        public CompanionStateData(
                String uuid,
                String username,
                String dimension,
                Vec3Data position,
                RotationData rotation,
                double health,
                double maxHealth,
                int foodLevel,
                double saturation,
                int experienceLevel,
                boolean onGround,
                boolean inWater,
                String gameMode,
                HeldItemsData heldItems,
                InventorySummaryData inventorySummary,
                List<NearbyPlayerData> nearbyPlayers,
                List<NearbyEntityData> nearbyEntities
        ) {
            this(uuid, username, dimension, position, rotation, health, maxHealth, foodLevel, saturation,
                    experienceLevel, onGround, inWater, gameMode, heldItems, inventorySummary, nearbyPlayers,
                    nearbyEntities, null, null, null, null, null, 0, true, false, false, List.of());
        }
    }

    public record WorldStateData(
            boolean companionOnline,
            boolean worldPaused,
            String autonomyMode,
            List<String> dimensions,
            long dayTime,
            long gameTime,
            String weather,
            List<String> onlinePlayers,
            long lastEventId,
            CompanionStateData companion
    ) {
    }
}
