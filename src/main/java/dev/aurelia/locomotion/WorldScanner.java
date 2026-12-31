package dev.aurelia.locomotion;

import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.storage.BaseChestIndexer;
import dev.aurelia.locomotion.MultiblockGrouper.Bounds;
import dev.aurelia.locomotion.MultiblockGrouper.Pos;
import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.NodePos;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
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
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.common.Tags;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Bounded, tick-safe 3D perception service powering {@code POST /world/scan}.
 * Never force-loads chunks and caps returned block/entity payloads sorted by distance.
 */
public final class WorldScanner {

    public static final int DEFAULT_RADIUS = 16;
    public static final int MAX_BLOCKS_RETURNED = 256;
    public static final int MAX_ENTITIES_RETURNED = 64;
    public static final int MAX_MULTIBLOCKS_RETURNED = 32;

    private static final Set<String> KNOWN_CATEGORIES = Set.of(
            "ores", "containers", "hazards", "stations", "portals", "beds", "logs",
            "machines", "pipes_cables", "multiblocks"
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
        return scan(companion, requestedCenter, requestedRadius, maxScanRadius,
                blockFilters, includeEntities, memoryStore, false);
    }

    /**
     * Scans loaded blocks and nearby entities, optionally grouping connected multiblock structures
     * into compact {@code multiblocks} records and deduplicating their raw casing blocks.
     */
    public static Map<String, Object> scan(
            SyntheticPlayer companion,
            @Nullable Vec3 requestedCenter,
            int requestedRadius,
            int maxScanRadius,
            List<String> blockFilters,
            boolean includeEntities,
            @Nullable WorldMemoryStore memoryStore,
            boolean includeMultiblocks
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
        boolean effectiveIncludeMultiblocks = includeMultiblocks || categoryFilters.contains("multiblocks");

        BlockPos centerBp = BlockPos.containing(center.x, center.y, center.z);
        int minY = Math.max(level.getMinBuildHeight(), centerBp.getY() - radius);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, centerBp.getY() + radius);

        List<ScannedBlock> matchedBlocks = new ArrayList<>();
        List<MultiblockGrouper.Pos> multiblockSeeds = new ArrayList<>();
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
                    if (effectiveIncludeMultiblocks && MultiblockGrouper.isStructuralBlock(blockId)) {
                        multiblockSeeds.add(new MultiblockGrouper.Pos(bx, by, bz));
                    }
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

        List<Map<String, Object>> multiblockEntries = new ArrayList<>();
        Set<MultiblockGrouper.Pos> groupedMultiblockPositions = Set.of();
        if (effectiveIncludeMultiblocks && !multiblockSeeds.isEmpty()) {
            BlockPos companionBp = companion.blockPosition();
            MultiblockGrouper.GroupingResult grouped = MultiblockGrouper.group(
                    new LiveMultiblockView(level),
                    multiblockSeeds,
                    new MultiblockGrouper.Pos(companionBp.getX(), companionBp.getY(), companionBp.getZ()),
                    new ReflectionFormedProbe(level),
                    MultiblockGrouper.DEFAULT_MAX_VISITED
            );
            groupedMultiblockPositions = grouped.groupedPositions();
            List<MultiblockGrouper.Multiblock> ordered = new ArrayList<>(grouped.multiblocks());
            ordered.sort(Comparator.comparingDouble(mb -> mb.bounds().distanceTo(center.x, center.y, center.z)));
            int limit = Math.min(MAX_MULTIBLOCKS_RETURNED, ordered.size());
            for (int i = 0; i < limit; i++) {
                multiblockEntries.add(ordered.get(i).toMap());
            }
            if (!groupedMultiblockPositions.isEmpty()) {
                Set<MultiblockGrouper.Pos> groupedPositions = groupedMultiblockPositions;
                matchedBlocks.removeIf(b -> groupedPositions.contains(
                        new MultiblockGrouper.Pos(b.x(), b.y(), b.z())));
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
        if (effectiveIncludeMultiblocks) {
            root.put("multiblocks", multiblockEntries);
            root.put("deduplicated_multiblock_blocks", groupedMultiblockPositions.size());
        }
        if (memoryStore != null) {
            root.put("indexed_containers", indexedContainers);
            root.put("pruned_containers", prunedContainers);
        }
        return root;
    }

    /**
     * On-demand compact spatial surroundings summary for {@code POST /world/spatial_summary}
     * and Lua {@code host.spatial_summary}. Never force-loads chunks.
     */
    public static Map<String, Object> spatialSummary(
            SyntheticPlayer companion,
            @Nullable Vec3 requestedCenter,
            int requestedRadius,
            boolean includeMultiblocks
    ) {
        ServerLevel level = companion.serverLevel();
        Vec3 center = requestedCenter != null ? requestedCenter : companion.position();
        BlockPos companionBp = companion.blockPosition();
        return SpatialSurroundingsScanner.scan(
                new LiveSpatialWorld(level),
                center.x,
                center.y,
                center.z,
                requestedRadius,
                includeMultiblocks,
                true,
                new MultiblockGrouper.Pos(companionBp.getX(), companionBp.getY(), companionBp.getZ()),
                new ReflectionFormedProbe(level)
        );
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
        if (SpatialSurroundingsScanner.isPipeOrCableId(blockId)
                && isThinNonFullCube(state.getCollisionShape(level, pos))) {
            return "pipes_cables";
        }
        if (isMachineBlock(level, pos, state, blockId)) {
            return "machines";
        }
        if (state.is(BlockTags.LOGS)) {
            return "logs";
        }
        return null;
    }

    private static boolean isMachineBlock(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            String blockId
    ) {
        if (SpatialSurroundingsScanner.isMachineId(blockId)) {
            return true;
        }
        if (!state.hasBlockEntity()) {
            return false;
        }
        return level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, null) != null
                || level.getCapability(Capabilities.FluidHandler.BLOCK, pos, null) != null;
    }

    private static boolean isThinNonFullCube(VoxelShape shape) {
        if (shape.isEmpty()) {
            return true;
        }
        double dx = shape.max(Direction.Axis.X) - shape.min(Direction.Axis.X);
        double dy = shape.max(Direction.Axis.Y) - shape.min(Direction.Axis.Y);
        double dz = shape.max(Direction.Axis.Z) - shape.min(Direction.Axis.Z);
        return dx < 0.999 || dy < 0.999 || dz < 0.999;
    }

    private static final class LiveMultiblockView implements MultiblockGrouper.WorldView {
        private final ServerLevel level;

        LiveMultiblockView(ServerLevel level) {
            this.level = level;
        }

        @Override
        public boolean isLoaded(int x, int y, int z) {
            return level.isLoaded(new BlockPos(x, y, z));
        }

        @Override
        @Nullable
        public String blockId(int x, int y, int z) {
            if (!isLoaded(x, y, z)) {
                return null;
            }
            BlockPos pos = new BlockPos(x, y, z);
            return BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString();
        }
    }

    private static final class LiveSpatialWorld implements SpatialSurroundingsScanner.World {
        private final ServerLevel level;
        private final Map<NodePos, CellType> cellCache = new HashMap<>();
        private final Map<NodePos, String> idCache = new HashMap<>();
        private final Map<NodePos, SpatialSurroundingsScanner.BlockKind> kindCache = new HashMap<>();

        LiveSpatialWorld(ServerLevel level) {
            this.level = level;
        }

        @Override
        public String dimension() {
            return level.dimension().location().toString();
        }

        @Override
        public boolean isLoaded(int x, int y, int z) {
            return level.isLoaded(new BlockPos(x, y, z));
        }

        @Override
        public String blockIdAt(int x, int y, int z) {
            if (!isLoaded(x, y, z)) {
                return "minecraft:air";
            }
            NodePos key = new NodePos(x, y, z);
            String cached = idCache.get(key);
            if (cached != null) {
                return cached;
            }
            String id = BuiltInRegistries.BLOCK.getKey(level.getBlockState(new BlockPos(x, y, z)).getBlock()).toString();
            idCache.put(key, id);
            return id;
        }

        @Override
        public CellType cellAt(int x, int y, int z) {
            if (!isLoaded(x, y, z)) {
                return CellType.TALL_SOLID;
            }
            NodePos key = new NodePos(x, y, z);
            CellType cached = cellCache.get(key);
            if (cached != null) {
                return cached;
            }
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = level.getBlockState(pos);
            boolean isPortal = state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL)
                    || state.is(Blocks.END_PORTAL_FRAME) || state.is(Blocks.END_GATEWAY);
            boolean isHazard = state.is(Blocks.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                    || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CACTUS)
                    || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.POWDER_SNOW)
                    || state.is(Blocks.WITHER_ROSE);
            boolean isClimbable = state.is(BlockTags.CLIMBABLE);
            VoxelShape shape = state.getCollisionShape(level, pos);
            boolean hasFluid = !state.getFluidState().isEmpty();
            boolean isLava = hasFluid && state.getFluidState().is(FluidTags.LAVA);
            // Waterlogged solid blocks still collide; only empty shapes are true fluid cells.
            boolean isFluid = hasFluid && shape.isEmpty();
            boolean isDoor = state.getBlock() instanceof DoorBlock;
            boolean doorOpen = false;
            boolean doorHandOpenable = false;
            if (state.getBlock() instanceof DoorBlock door) {
                doorOpen = state.getValue(DoorBlock.OPEN);
                doorHandOpenable = door.type().canOpenByHand();
            }
            boolean isFenceGate = state.getBlock() instanceof FenceGateBlock;
            boolean gateOpen = isFenceGate && state.getValue(FenceGateBlock.OPEN);
            double collisionMaxY = shape.isEmpty() ? 0.0 : shape.max(Direction.Axis.Y);
            CellType type = BlockGeometryClassifier.classify(
                    isPortal, isHazard, isClimbable, isFluid, isLava,
                    isDoor, doorOpen, doorHandOpenable, isFenceGate, gateOpen, collisionMaxY
            );
            cellCache.put(key, type);
            return type;
        }

        @Override
        public boolean canHover(NodePos from, NodePos to) {
            if (!isLoaded(to.x(), to.y(), to.z())) {
                return false;
            }
            return isSpatialPassable(to.x(), to.y(), to.z())
                    && isSpatialPassable(to.x(), to.y() + 1, to.z());
        }

        @Override
        public SpatialSurroundingsScanner.BlockKind kindAt(int x, int y, int z) {
            if (!isLoaded(x, y, z)) {
                return SpatialSurroundingsScanner.BlockKind.OPEN;
            }
            NodePos key = new NodePos(x, y, z);
            SpatialSurroundingsScanner.BlockKind cached = kindCache.get(key);
            if (cached != null) {
                return cached;
            }
            String id = blockIdAt(x, y, z);
            SpatialSurroundingsScanner.BlockKind kind =
                    SpatialSurroundingsScanner.classifyBlockKind(id, cellAt(x, y, z));
            kindCache.put(key, kind);
            return kind;
        }

        private boolean isSpatialPassable(int x, int y, int z) {
            CellType type = cellAt(x, y, z);
            return type == CellType.OPEN || type == CellType.WATER
                    || type == CellType.CLIMBABLE || type == CellType.PARTIAL_STEP;
        }
    }

    private static final class ReflectionFormedProbe implements MultiblockGrouper.FormedProbe {
        private static final List<String> CONTAINER_GETTERS = List.of(
                "getMultiblock", "getMultiblockController", "getReactor", "getController",
                "getLogic", "getAssembly", "getSps"
        );
        private static final List<String> FORMED_GETTERS = List.of(
                "isFormed", "getFormed", "isAssembled", "getAssembled", "isValidMultiblock"
        );
        private static final List<String> BOUNDS_GETTERS = List.of(
                "getBounds", "getBoundingBox", "getMultiblockBounds"
        );
        private final ServerLevel level;

        ReflectionFormedProbe(ServerLevel level) {
            this.level = level;
        }

        @Override
        @Nullable
        public MultiblockGrouper.FormedInfo probe(int x, int y, int z, String blockId) {
            BlockPos pos = new BlockPos(x, y, z);
            if (!level.isLoaded(pos)) {
                return null;
            }
            Object root;
            try {
                root = level.getBlockEntity(pos);
            } catch (Throwable ignored) {
                return null;
            }
            if (root == null) {
                return null;
            }
            List<Object> candidates = new ArrayList<>();
            candidates.add(root);
            collectContainerCandidates(root, candidates);
            Boolean formed = null;
            Bounds bounds = null;
            for (Object candidate : candidates) {
                if (formed == null) {
                    formed = invokeBooleanGetter(candidate, FORMED_GETTERS);
                }
                if (bounds == null) {
                    bounds = invokeBoundsGetter(candidate);
                }
                if (formed != null && bounds != null) {
                    break;
                }
            }
            if (formed == null && bounds == null) {
                return null;
            }
            return new MultiblockGrouper.FormedInfo(formed, bounds);
        }

        private void collectContainerCandidates(Object root, List<Object> out) {
            for (String name : CONTAINER_GETTERS) {
                try {
                    Method m = root.getClass().getMethod(name);
                    if (!Modifier.isPublic(m.getModifiers()) || m.getParameterCount() != 0) {
                        continue;
                    }
                    Object value = unwrapOptional(m.invoke(root));
                    if (value != null && value != root && !out.contains(value)) {
                        out.add(value);
                        if (out.size() >= 4) {
                            return;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        private Object unwrapOptional(@Nullable Object value) {
            if (value == null) {
                return null;
            }
            if ("java.util.Optional".equals(value.getClass().getName())) {
                try {
                    Method isPresent = value.getClass().getMethod("isPresent");
                    if (Boolean.TRUE.equals(isPresent.invoke(value))) {
                        return value.getClass().getMethod("get").invoke(value);
                    }
                } catch (Throwable ignored) {
                    return null;
                }
                return null;
            }
            return value;
        }

        @Nullable
        private Boolean invokeBooleanGetter(Object target, List<String> names) {
            for (String name : names) {
                try {
                    Method m = target.getClass().getMethod(name);
                    if (!Modifier.isPublic(m.getModifiers()) || m.getParameterCount() != 0) {
                        continue;
                    }
                    Class<?> ret = m.getReturnType();
                    if (ret == boolean.class || ret == Boolean.class) {
                        Object val = m.invoke(target);
                        if (val instanceof Boolean bool) {
                            return bool;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return null;
        }

        @Nullable
        private Bounds invokeBoundsGetter(Object target) {
            for (String name : BOUNDS_GETTERS) {
                try {
                    Method m = target.getClass().getMethod(name);
                    if (!Modifier.isPublic(m.getModifiers()) || m.getParameterCount() != 0) {
                        continue;
                    }
                    Bounds parsed = toBounds(unwrapOptional(m.invoke(target)));
                    if (parsed != null) {
                        return parsed;
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                Method minMethod = target.getClass().getMethod("getMinPos");
                Method maxMethod = target.getClass().getMethod("getMaxPos");
                Pos min = toPos(unwrapOptional(minMethod.invoke(target)));
                Pos max = toPos(unwrapOptional(maxMethod.invoke(target)));
                if (min != null && max != null) {
                    return new Bounds(min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        @Nullable
        private Bounds toBounds(@Nullable Object value) {
            if (value == null) {
                return null;
            }
            if (value instanceof AABB aabb) {
                return new Bounds(
                        (int) Math.floor(aabb.minX), (int) Math.floor(aabb.minY), (int) Math.floor(aabb.minZ),
                        (int) Math.ceil(aabb.maxX) - 1, (int) Math.ceil(aabb.maxY) - 1, (int) Math.ceil(aabb.maxZ) - 1
                );
            }
            try {
                Pos min = toPos(invokeNoArg(value, "getMinPos"));
                if (min == null) min = toPos(invokeNoArg(value, "getMin"));
                Pos max = toPos(invokeNoArg(value, "getMaxPos"));
                if (max == null) max = toPos(invokeNoArg(value, "getMax"));
                if (min != null && max != null) {
                    return new Bounds(min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
                }
                Integer minX = toInt(invokeNoArg(value, "getMinX"));
                Integer maxX = toInt(invokeNoArg(value, "getMaxX"));
                Integer minY = toInt(invokeNoArg(value, "getMinY"));
                Integer maxY = toInt(invokeNoArg(value, "getMaxY"));
                Integer minZ = toInt(invokeNoArg(value, "getMinZ"));
                Integer maxZ = toInt(invokeNoArg(value, "getMaxZ"));
                if (minX != null && maxX != null && minY != null && maxY != null
                        && minZ != null && maxZ != null) {
                    return new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        @Nullable
        private Pos toPos(@Nullable Object value) {
            if (value == null) {
                return null;
            }
            if (value instanceof BlockPos bp) {
                return new Pos(bp.getX(), bp.getY(), bp.getZ());
            }
            Integer x = toInt(invokeNoArg(value, "getX"));
            Integer y = toInt(invokeNoArg(value, "getY"));
            Integer z = toInt(invokeNoArg(value, "getZ"));
            if (x != null && y != null && z != null) {
                return new Pos(x, y, z);
            }
            return null;
        }

        @Nullable
        private Object invokeNoArg(Object target, String name) {
            try {
                Method m = target.getClass().getMethod(name);
                if (!Modifier.isPublic(m.getModifiers()) || m.getParameterCount() != 0) {
                    return null;
                }
                return m.invoke(target);
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Nullable
        private Integer toInt(@Nullable Object value) {
            if (value instanceof Number number) {
                return number.intValue();
            }
            return null;
        }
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
