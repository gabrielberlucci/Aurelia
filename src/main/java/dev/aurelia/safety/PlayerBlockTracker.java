package dev.aurelia.safety;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Per-dimension {@link SavedData} storing block coordinates placed by real players so
 * {@link SafetyGuard} can protect player-built structures across server restarts.
 */
public final class PlayerBlockTracker extends SavedData {

    private static final String DATA_NAME = "aurelia_player_blocks";
    private static final String TAG_POSITIONS = "positions";
    private static final int MAX_TRACKED_POSITIONS = 200_000;

    private static final SavedData.Factory<PlayerBlockTracker> FACTORY = new SavedData.Factory<>(
            PlayerBlockTracker::new,
            PlayerBlockTracker::load
    );

    private final LongSet placedPositions = new LongOpenHashSet();

    public static PlayerBlockTracker get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    public void markPlaced(BlockPos pos) {
        if (pos == null) {
            return;
        }
        if (placedPositions.size() >= MAX_TRACKED_POSITIONS) {
            return;
        }
        if (placedPositions.add(pos.asLong())) {
            setDirty();
        }
    }

    public void markBroken(BlockPos pos) {
        if (pos == null) {
            return;
        }
        if (placedPositions.remove(pos.asLong())) {
            setDirty();
        }
    }

    public boolean isPlayerPlaced(BlockPos pos) {
        return pos != null && placedPositions.contains(pos.asLong());
    }

    public boolean isPlayerPlaced(int x, int y, int z) {
        return placedPositions.contains(BlockPos.asLong(x, y, z));
    }

    public int size() {
        return placedPositions.size();
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putLongArray(TAG_POSITIONS, placedPositions.toLongArray());
        return tag;
    }

    private static PlayerBlockTracker load(CompoundTag tag, HolderLookup.Provider registries) {
        PlayerBlockTracker tracker = new PlayerBlockTracker();
        long[] saved = tag.getLongArray(TAG_POSITIONS);
        for (long packed : saved) {
            tracker.placedPositions.add(packed);
        }
        return tracker;
    }
}
