package dev.aurelia.safety;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Per-world {@link SavedData} stored on the Overworld persisting operator-controlled
 * runtime flags (such as {@code /aurelia trust}) across server restarts.
 */
public final class AureliaWorldState extends SavedData {

    private static final String DATA_NAME = "aurelia_world_state";
    private static final String TAG_TRUSTED_MODE = "trusted_mode";

    private static final SavedData.Factory<AureliaWorldState> FACTORY = new SavedData.Factory<>(
            AureliaWorldState::new,
            AureliaWorldState::load
    );

    private boolean trustedMode = false;

    public static AureliaWorldState get(ServerLevel overworld) {
        return overworld.getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    public boolean isTrustedMode() {
        return trustedMode;
    }

    public void setTrustedMode(boolean enabled) {
        if (this.trustedMode != enabled) {
            this.trustedMode = enabled;
            setDirty();
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putBoolean(TAG_TRUSTED_MODE, trustedMode);
        return tag;
    }

    private static AureliaWorldState load(CompoundTag tag, HolderLookup.Provider registries) {
        AureliaWorldState state = new AureliaWorldState();
        state.trustedMode = tag.getBoolean(TAG_TRUSTED_MODE);
        return state;
    }
}
