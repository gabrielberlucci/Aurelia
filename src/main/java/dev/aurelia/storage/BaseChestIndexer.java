package dev.aurelia.storage;

import dev.aurelia.memory.WorldMemoryStore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Nameable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Indexes containers exposing NeoForge {@link Capabilities.ItemHandler#BLOCK} into
 * {@link WorldMemoryStore}, canonicalizing vanilla double chests so halves are never double-counted
 * and auto-pruning stale entries when a tracked position no longer hosts an {@link IItemHandler}.
 */
public final class BaseChestIndexer {

    private BaseChestIndexer() {
    }

    /**
     * Resolves a canonical container identity for {@code pos}, pairing both halves of a vanilla
     * double chest in deterministic {@code (x, y, z)} order.
     */
    public static CanonicalContainer resolveCanonical(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (state.getBlock() instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE)) {
            ChestType type = state.getValue(ChestBlock.TYPE);
            if (type != ChestType.SINGLE) {
                Direction connected = ChestBlock.getConnectedDirection(state);
                BlockPos otherPos = pos.relative(connected);
                if (level.isLoaded(otherPos)) {
                    BlockState otherState = level.getBlockState(otherPos);
                    if (otherState.getBlock() == state.getBlock()
                            && otherState.hasProperty(ChestBlock.TYPE)
                            && otherState.getValue(ChestBlock.TYPE) == type.getOpposite()
                            && otherState.hasProperty(ChestBlock.FACING)
                            && otherState.getValue(ChestBlock.FACING) == state.getValue(ChestBlock.FACING)) {
                        if (comparePos(pos, otherPos) <= 0) {
                            return new CanonicalContainer(pos.immutable(), otherPos.immutable(), blockId);
                        }
                        return new CanonicalContainer(otherPos.immutable(), pos.immutable(), blockId);
                    }
                }
            }
        }
        return new CanonicalContainer(pos.immutable(), null, blockId);
    }

    /**
     * Returns {@code true} if {@code pos} currently hosts a live {@link IItemHandler} capability.
     */
    public static boolean hasItemHandler(ServerLevel level, BlockPos pos) {
        return level.isLoaded(pos) && level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null) != null;
    }

    /**
     * Indexes the container at {@code pos} into {@code store} (saving immediately), or prunes any
     * stale tracked entry covering {@code pos} if no {@link IItemHandler} is present.
     */
    @Nullable
    public static WorldMemoryStore.ChestEntry indexPosition(
            ServerLevel level,
            BlockPos pos,
            WorldMemoryStore store
    ) {
        WorldMemoryStore.ChestEntry entry = indexPositionNoSave(level, pos, null, store);
        store.flushIfDirty();
        return entry;
    }

    /**
     * Batched variant used during {@code WorldScanner} scans to avoid flushing JSON per block.
     */
    @Nullable
    public static WorldMemoryStore.ChestEntry indexPositionNoSave(
            ServerLevel level,
            BlockPos pos,
            @Nullable Direction side,
            WorldMemoryStore store
    ) {
        if (!level.isLoaded(pos)) {
            return null;
        }
        String dimension = level.dimension().location().toString();
        CanonicalContainer canonical = resolveCanonical(level, pos);
        BlockState primaryState = level.getBlockState(canonical.primaryPos());
        BlockEntity primaryBe = level.getBlockEntity(canonical.primaryPos());
        if (ContainerInspector.isLikelyPlayerContextContainer(primaryState, primaryBe, canonical.blockId())) {
            // Player-context instanced containers (e.g., Lootr) must only be indexed via authentic
            // player interaction; their backing IItemHandler (if any) is an empty dummy inventory.
            return null;
        }
        IItemHandler primaryHandler = level.getCapability(Capabilities.ItemHandler.BLOCK, canonical.primaryPos(), side);
        if (primaryHandler == null && side != null) {
            primaryHandler = level.getCapability(Capabilities.ItemHandler.BLOCK, canonical.primaryPos(), null);
        }
        if (primaryHandler == null) {
            store.removeChestCoveringPosNoSave(dimension, pos.getX(), pos.getY(), pos.getZ());
            return null;
        }

        List<ItemStack> stacks = new ArrayList<>();
        // NeoForge wraps vanilla double chests into a 54-slot CompoundContainer handler on each half.
        // Only append the secondary handler if a modded/uncombined handler reports fewer than 54 slots.
        collectStacks(primaryHandler, stacks);
        if (canonical.secondaryPos() != null && primaryHandler.getSlots() < 54 && level.isLoaded(canonical.secondaryPos())) {
            IItemHandler secondaryHandler = level.getCapability(Capabilities.ItemHandler.BLOCK, canonical.secondaryPos(), null);
            if (secondaryHandler != null && secondaryHandler != primaryHandler && secondaryHandler.getSlots() < 54) {
                collectStacks(secondaryHandler, stacks);
            }
        }

        String title = resolveContainerTitle(level, canonical.primaryPos());
        return store.upsertChestNoSave(buildEntry(dimension, canonical, title, stacks));
    }

    /**
     * Indexes a container directly from an already-opened menu's container slots so the Base Chest Map
     * updates immediately after {@code POST /container/inspect} or {@code POST /container/transfer}.
     */
    public static WorldMemoryStore.ChestEntry indexFromStacks(
            ServerLevel level,
            CanonicalContainer canonical,
            @Nullable String containerTitle,
            List<ItemStack> containerStacks,
            WorldMemoryStore store
    ) {
        String dimension = level.dimension().location().toString();
        WorldMemoryStore.ChestEntry entry = store.upsertChest(buildEntry(dimension, canonical, containerTitle, containerStacks));
        return entry;
    }

    /**
     * Prunes any tracked chest entries within {@code radius} of {@code center} in {@code level}
     * whose chunk is loaded and no longer exposes an {@link IItemHandler}. Does not flush yet.
     */
    public static int pruneStaleInSphereNoSave(
            ServerLevel level,
            Vec3 center,
            int radius,
            WorldMemoryStore store
    ) {
        String dimension = level.dimension().location().toString();
        double radiusSq = (double) radius * radius;
        int pruned = 0;
        for (WorldMemoryStore.ChestEntry entry : store.listChests(dimension)) {
            double dx = (entry.x() + 0.5) - center.x;
            double dy = (entry.y() + 0.5) - center.y;
            double dz = (entry.z() + 0.5) - center.z;
            if (dx * dx + dy * dy + dz * dz > radiusSq) {
                continue;
            }
            BlockPos pos = new BlockPos(entry.x(), entry.y(), entry.z());
            if (!level.isLoaded(pos)) {
                continue;
            }
            if (!hasItemHandler(level, pos)) {
                boolean secondaryAlive = entry.secondaryPos() != null
                        && hasItemHandler(level, new BlockPos(entry.secondaryPos().x(), entry.secondaryPos().y(), entry.secondaryPos().z()));
                if (!secondaryAlive) {
                    if (store.removeChestCoveringPosNoSave(dimension, entry.x(), entry.y(), entry.z())) {
                        pruned++;
                    }
                }
            }
        }
        return pruned;
    }

    /**
     * Prunes all loaded tracked chest entries across the server (or a single dimension) that no
     * longer host an {@link IItemHandler}.
     */
    public static int pruneLoadedChests(
            MinecraftServer server,
            @Nullable String dimensionFilter,
            WorldMemoryStore store
    ) {
        return store.pruneChests(entry -> {
            if (dimensionFilter != null && !dimensionFilter.isBlank() && !entry.dimension().equals(dimensionFilter)) {
                return true;
            }
            ServerLevel level = findLevel(server, entry.dimension());
            if (level == null) {
                return true;
            }
            BlockPos pos = new BlockPos(entry.x(), entry.y(), entry.z());
            if (!level.isLoaded(pos)) {
                return true;
            }
            if (hasItemHandler(level, pos)) {
                return true;
            }
            if (entry.secondaryPos() != null) {
                BlockPos sec = new BlockPos(entry.secondaryPos().x(), entry.secondaryPos().y(), entry.secondaryPos().z());
                return level.isLoaded(sec) && hasItemHandler(level, sec);
            }
            return false;
        });
    }

    /**
     * Extracts sorted unique item tag IDs (e.g. {@code minecraft:logs}, {@code minecraft:planks}).
     */
    public static List<String> collectItemTags(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return List.of();
        }
        Set<String> tags = new TreeSet<>();
        stack.getTags().forEach(tag -> tags.add(tag.location().toString()));
        return List.copyOf(tags);
    }

    private static void collectStacks(IItemHandler handler, List<ItemStack> out) {
        int slots = handler.getSlots();
        for (int i = 0; i < slots; i++) {
            out.add(handler.getStackInSlot(i));
        }
    }

    private static WorldMemoryStore.ChestEntry buildEntry(
            String dimension,
            CanonicalContainer canonical,
            @Nullable String title,
            List<ItemStack> stacks
    ) {
        int slotCount = stacks.size();
        int usedSlots = 0;
        Map<String, AggregatedItem> aggregated = new LinkedHashMap<>();

        for (ItemStack stack : stacks) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            usedSlots++;
            String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            String displayName = stack.getHoverName().getString();
            AggregatedItem agg = aggregated.computeIfAbsent(itemId, k -> new AggregatedItem(itemId, displayName));
            agg.count += stack.getCount();
            if (agg.tags.isEmpty()) {
                agg.tags.addAll(collectItemTags(stack));
            }
        }

        List<WorldMemoryStore.StoredItem> storedItems = new ArrayList<>(aggregated.size());
        for (AggregatedItem agg : aggregated.values()) {
            storedItems.add(new WorldMemoryStore.StoredItem(agg.id, agg.count, agg.displayName, List.copyOf(agg.tags)));
        }
        storedItems.sort(Comparator.comparing(WorldMemoryStore.StoredItem::id));

        WorldMemoryStore.BlockCoord secondary = canonical.secondaryPos() != null
                ? new WorldMemoryStore.BlockCoord(
                        canonical.secondaryPos().getX(),
                        canonical.secondaryPos().getY(),
                        canonical.secondaryPos().getZ())
                : null;

        return new WorldMemoryStore.ChestEntry(
                WorldMemoryStore.chestKey(dimension, canonical.primaryPos().getX(), canonical.primaryPos().getY(), canonical.primaryPos().getZ()),
                dimension,
                canonical.primaryPos().getX(),
                canonical.primaryPos().getY(),
                canonical.primaryPos().getZ(),
                secondary,
                canonical.blockId(),
                title,
                slotCount,
                usedSlots,
                storedItems,
                System.currentTimeMillis()
        );
    }

    @Nullable
    private static String resolveContainerTitle(ServerLevel level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof Nameable nameable) {
            return nameable.getDisplayName().getString();
        }
        return level.getBlockState(pos).getBlock().getName().getString();
    }

    @Nullable
    private static ServerLevel findLevel(MinecraftServer server, String dimension) {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().location().toString().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private static int comparePos(BlockPos a, BlockPos b) {
        int cx = Integer.compare(a.getX(), b.getX());
        if (cx != 0) {
            return cx;
        }
        int cy = Integer.compare(a.getY(), b.getY());
        if (cy != 0) {
            return cy;
        }
        return Integer.compare(a.getZ(), b.getZ());
    }

    private static final class AggregatedItem {
        final String id;
        final String displayName;
        int count = 0;
        final Set<String> tags = new TreeSet<>();

        AggregatedItem(String id, String displayName) {
            this.id = id;
            this.displayName = displayName;
        }
    }

    public record CanonicalContainer(
            BlockPos primaryPos,
            @Nullable BlockPos secondaryPos,
            String blockId
    ) {
    }
}
