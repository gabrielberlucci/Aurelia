package dev.aurelia.locomotion;

import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.storage.BaseChestIndexer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Strider;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.common.Tags;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Bounded, tick-safe 3D perception service powering {@code POST /world/scan}.
 * Never force-loads chunks and caps returned block/entity payloads sorted by distance.
 */
public final class WorldScanner {

    public static final int DEFAULT_RADIUS = 16;
    public static final int MAX_BLOCKS_RETURNED = 256;
    public static final int MAX_ENTITIES_RETURNED = 64;

    private static final Set<String> KNOWN_CATEGORIES = Set.of(
            "ores", "containers", "hazards", "stations", "portals", "beds", "logs"
    );

    private WorldScanner() {
    }

    /**
     * Scans loaded blocks and nearby entities within a clamped 3D radius around {@code requestedCenter}
     * (or Muse's current position if omitted).
     */
    public static Map<String, Object> scan(
            SyntheticPlayer companion,
            @Nullable Vec3 requestedCenter,
            int requestedRadius,
            int maxScanRadius,
            List<String> blockFilters,
            boolean includeEntities
    ) {
        return scan(companion, requestedCenter, requestedRadius, maxScanRadius, blockFilters, includeEntities, null);
    }

    /**
     * Scans loaded blocks and nearby entities within a clamped 3D radius around {@code requestedCenter}
     * (or Muse's current position if omitted). When {@code memoryStore} is supplied, discovered
     * {@code Capabilities.ItemHandler} containers are auto-indexed into the Base Chest Map and stale
     * tracked entries inside the scanned sphere are pruned.
     */
    public static Map<String, Object> scan(
            SyntheticPlayer companion,
            @Nullable Vec3 requestedCenter,
            int requestedRadius,
            int maxScanRadius,
            List<String> blockFilters,
            boolean includeEntities,
            @Nullable WorldMemoryStore memoryStore
    ) {
        ServerLevel level = companion.serverLevel();
        Vec3 center = requestedCenter != null ? requestedCenter : companion.position();
        int effectiveMaxRadius = Math.clamp(maxScanRadius, 4, 48);
        int radius = Math.clamp(requestedRadius > 0 ? requestedRadius : DEFAULT_RADIUS, 1, effectiveMaxRadius);
        double radiusSq = (double) radius * radius;

        Set<String> categoryFilters = new HashSet<>();
        Set<String> exactBlockFilters = new HashSet<>();
        if (blockFilters != null) {
            for (String raw : blockFilters) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String normalized = raw.trim().toLowerCase(Locale.ROOT);
                if (KNOWN_CATEGORIES.contains(normalized)) {
                    categoryFilters.add(normalized);
                } else {
                    exactBlockFilters.add(normalized.contains(":") ? normalized : "minecraft:" + normalized);
                }
            }
        }
        boolean defaultPoiScan = categoryFilters.isEmpty() && exactBlockFilters.isEmpty();

        BlockPos centerBp = BlockPos.containing(center.x, center.y, center.z);
        int minY = Math.max(level.getMinBuildHeight(), centerBp.getY() - radius);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, centerBp.getY() + radius);

        List<ScannedBlock> matchedBlocks = new ArrayList<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        boolean scanContainers = defaultPoiScan || categoryFilters.contains("containers");
        Set<Long> indexedCanonicals = new HashSet<>();
        int indexedContainers = 0;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int horizSq = dx * dx + dz * dz;
                if (horizSq > radius * radius) {
                    continue;
                }
                int bx = centerBp.getX() + dx;
                int bz = centerBp.getZ() + dz;
                cursor.set(bx, centerBp.getY(), bz);
                if (!level.isLoaded(cursor)) {
                    continue;
                }
                for (int by = minY; by <= maxY; by++) {
                    int dy = by - centerBp.getY();
                    double distSq = (double) horizSq + (double) dy * dy;
                    if (distSq > radiusSq) {
                        continue;
                    }
                    cursor.set(bx, by, bz);
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir()) {
                        continue;
                    }
                    String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    String category = classifyBlock(level, cursor, state, blockId);
                    boolean isContainerCap = false;
                    if (scanContainers && state.hasBlockEntity()) {
                        isContainerCap = level.getCapability(Capabilities.ItemHandler.BLOCK, cursor, null) != null;
                    }

                    boolean matches = false;
                    if (exactBlockFilters.contains(blockId)) {
                        matches = true;
                    } else if (category != null) {
                        if (defaultPoiScan && !"logs".equals(category)) {
                            matches = true;
                        } else if (categoryFilters.contains(category)) {
                            matches = true;
                        } else if (categoryFilters.contains("containers") && isContainerCap) {
                            matches = true;
                        }
                    } else if (scanContainers && isContainerCap) {
                        matches = true;
                    }

                    if (memoryStore != null && isContainerCap) {
                        BaseChestIndexer.CanonicalContainer canonical = BaseChestIndexer.resolveCanonical(level, cursor);
                        long packed = canonical.primaryPos().asLong();
                        if (indexedCanonicals.add(packed)) {
                            if (BaseChestIndexer.indexPositionNoSave(level, canonical.primaryPos(), null, memoryStore) != null) {
                                indexedContainers++;
                            }
                        }
                    }

                    if (matches) {
                        String effectiveCategory = category != null
                                ? category
                                : (isContainerCap ? "containers" : "matched");
                        matchedBlocks.add(new ScannedBlock(
                                bx,
                                by,
                                bz,
                                blockId,
                                effectiveCategory,
                                Math.sqrt(distSq)
                        ));
                    }
                }
            }
        }

        int prunedContainers = 0;
        if (memoryStore != null && scanContainers) {
            prunedContainers = BaseChestIndexer.pruneStaleInSphereNoSave(level, center, radius, memoryStore);
            memoryStore.flushIfDirty();
        }

        matchedBlocks.sort(Comparator.comparingDouble(ScannedBlock::distance));
        int totalBlocksFound = matchedBlocks.size();
        boolean blocksTruncated = totalBlocksFound > MAX_BLOCKS_RETURNED;
        if (blocksTruncated) {
            matchedBlocks = matchedBlocks.subList(0, MAX_BLOCKS_RETURNED);
        }

        List<Map<String, Object>> blockEntries = new ArrayList<>(matchedBlocks.size());
        for (ScannedBlock b : matchedBlocks) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", b.id());
            entry.put("category", b.category());
            entry.put("x", b.x());
            entry.put("y", b.y());
            entry.put("z", b.z());
            entry.put("distance", round2(b.distance()));
            blockEntries.add(entry);
        }

        List<Map<String, Object>> entityEntries = new ArrayList<>();
        int totalEntitiesFound = 0;
        boolean entitiesTruncated = false;

        if (includeEntities) {
            AABB box = new AABB(
                    center.x - radius, Math.max(level.getMinBuildHeight(), center.y - radius), center.z - radius,
                    center.x + radius, Math.min(level.getMaxBuildHeight(), center.y + radius), center.z + radius
            );
            List<ScannedEntity> matchedEntities = new ArrayList<>();
            for (Entity entity : level.getEntities(companion, box, e -> !e.isSpectator() && e.isAlive())) {
                double distSq = entity.position().distanceToSqr(center);
                if (distSq > radiusSq) {
                    continue;
                }
                matchedEntities.add(new ScannedEntity(entity, Math.sqrt(distSq)));
            }
            matchedEntities.sort(Comparator.comparingDouble(ScannedEntity::distance));
            totalEntitiesFound = matchedEntities.size();
            entitiesTruncated = totalEntitiesFound > MAX_ENTITIES_RETURNED;
            if (entitiesTruncated) {
                matchedEntities = matchedEntities.subList(0, MAX_ENTITIES_RETURNED);
            }

            for (ScannedEntity se : matchedEntities) {
                Entity e = se.entity();
                ResourceLocation typeId = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("entity_id", e.getId());
                entry.put("type", typeId.toString());
                entry.put("name", e.getName().getString());
                entry.put("kind", classifyEntity(e));
                entry.put("distance", round2(se.distance()));
                Map<String, Object> pos = new LinkedHashMap<>();
                pos.put("x", round2(e.getX()));
                pos.put("y", round2(e.getY()));
                pos.put("z", round2(e.getZ()));
                entry.put("position", pos);

                if (e instanceof ServerPlayer sp) {
                    entry.put("uuid", sp.getUUID().toString());
                    if (sp.isPassenger() && sp.getVehicle() != null) {
                        entry.put("vehicle_entity_id", sp.getVehicle().getId());
                    }
                } else if (e instanceof ItemEntity itemEntity) {
                    entry.put("item_id", BuiltInRegistries.ITEM.getKey(itemEntity.getItem().getItem()).toString());
                    entry.put("item_count", itemEntity.getItem().getCount());
                } else if (isVehicleOrMount(e)) {
                    entry.put("is_vehicle", true);
                    entry.put("passenger_count", e.getPassengers().size());
                    entry.put("has_free_seat", hasFreeSeat(e));
                }
                entityEntries.add(entry);
            }
        }

        Map<String, Object> centerMap = new LinkedHashMap<>();
        centerMap.put("x", round2(center.x));
        centerMap.put("y", round2(center.y));
        centerMap.put("z", round2(center.z));

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", true);
        root.put("dimension", level.dimension().location().toString());
        root.put("center", centerMap);
        root.put("radius", radius);
        root.put("blocks", blockEntries);
        root.put("total_blocks_matched", totalBlocksFound);
        root.put("blocks_truncated", blocksTruncated);
        root.put("entities", entityEntries);
        root.put("total_entities_matched", totalEntitiesFound);
        root.put("entities_truncated", entitiesTruncated);
        if (memoryStore != null) {
            root.put("indexed_containers", indexedContainers);
            root.put("pruned_containers", prunedContainers);
        }
        return root;
    }

    @Nullable
    private static String classifyBlock(ServerLevel level, BlockPos pos, BlockState state, String blockId) {
        if (state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL) || state.is(Blocks.END_PORTAL_FRAME) || state.is(Blocks.END_GATEWAY)) {
            return "portals";
        }
        if (state.is(Blocks.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.WITHER_ROSE)) {
            return "hazards";
        }
        if (state.getBlock() instanceof BedBlock) {
            return "beds";
        }
        if (state.is(Tags.Blocks.ORES) || blockId.endsWith("_ore") || blockId.contains("ancient_debris")) {
            return "ores";
        }
        if (state.is(Blocks.CRAFTING_TABLE) || state.is(Blocks.FURNACE) || state.is(Blocks.BLAST_FURNACE)
                || state.is(Blocks.SMOKER) || state.is(Blocks.ENCHANTING_TABLE) || state.is(Blocks.ANVIL)
                || state.is(Blocks.CHIPPED_ANVIL) || state.is(Blocks.DAMAGED_ANVIL) || state.is(Blocks.SMITHING_TABLE)
                || state.is(Blocks.BREWING_STAND) || state.is(Blocks.GRINDSTONE) || state.is(Blocks.STONECUTTER)
                || state.is(Blocks.LOOM) || state.is(Blocks.CARTOGRAPHY_TABLE) || state.is(Blocks.BEACON)) {
            return "stations";
        }
        if (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST) || state.is(Blocks.ENDER_CHEST)
                || state.is(Blocks.BARREL) || state.is(BlockTags.SHULKER_BOXES) || state.is(Blocks.HOPPER)
                || blockId.contains("chest") || blockId.contains("barrel") || blockId.contains("drawer")
                || (level.getBlockEntity(pos) != null && (blockId.contains("storage") || blockId.contains("crate")))) {
            return "containers";
        }
        if (state.is(BlockTags.LOGS)) {
            return "logs";
        }
        return null;
    }

    private static String classifyEntity(Entity entity) {
        if (entity instanceof ServerPlayer) {
            return "player";
        }
        if (entity instanceof ItemEntity) {
            return "item";
        }
        if (entity instanceof Boat) {
            return "boat";
        }
        if (entity instanceof AbstractMinecart) {
            return "minecart";
        }
        if (entity instanceof AbstractHorse || entity instanceof Camel || entity instanceof Pig || entity instanceof Strider) {
            return "mount";
        }
        return entity.getType().getCategory().getName().toLowerCase(Locale.ROOT);
    }

    public static boolean isVehicleOrMount(Entity entity) {
        return entity instanceof Boat
                || entity instanceof AbstractMinecart
                || entity instanceof AbstractHorse
                || entity instanceof Camel
                || entity instanceof Pig
                || entity instanceof Strider;
    }

    public static boolean hasFreeSeat(Entity vehicle) {
        if (vehicle instanceof Boat) {
            return vehicle.getPassengers().size() < 2;
        }
        if (vehicle instanceof Camel) {
            return vehicle.getPassengers().size() < 2;
        }
        return vehicle.getPassengers().isEmpty();
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record ScannedBlock(int x, int y, int z, String id, String category, double distance) {
    }

    private record ScannedEntity(Entity entity, double distance) {
    }
}
