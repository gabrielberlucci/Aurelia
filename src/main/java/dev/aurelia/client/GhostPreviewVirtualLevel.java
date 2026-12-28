package dev.aurelia.client;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Strictly {@code Dist.CLIENT} lightweight {@link BlockAndTintGetter} backed by the currently
 * visible ghost preview blocks (unplaced and matching the active {@code LayerFilter}).
 *
 * <p>Returns {@link Blocks#AIR} for hidden layers, placed cells, and out-of-bounds positions so
 * {@code ModelBlockRenderer.tesselateBlock(..., checkSides = true, ...)} culls interior faces
 * while exposing sliced layer tops cleanly. Lighting is full-bright and biome/block tints
 * delegate to the real {@link ClientLevel}.
 */
final class GhostPreviewVirtualLevel implements BlockAndTintGetter {

    private final ClientLevel realLevel;
    private final Map<Long, BlockState> visibleStates;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;

    GhostPreviewVirtualLevel(
            ClientLevel realLevel,
            Map<Long, BlockState> visibleStates,
            int originX,
            int originY,
            int originZ,
            int sizeX,
            int sizeY,
            int sizeZ
    ) {
        this.realLevel = realLevel;
        this.visibleStates = visibleStates;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.maxX = originX + sizeX;
        this.maxY = originY + sizeY;
        this.maxZ = originZ + sizeZ;
    }

    @Override
    public float getShade(Direction direction, boolean shade) {
        return realLevel.getShade(direction, shade);
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return realLevel.getLightEngine();
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver colorResolver) {
        return realLevel.getBlockTint(pos, colorResolver);
    }

    @Override
    public int getBrightness(LightLayer lightLayer, BlockPos pos) {
        return 15;
    }

    @Override
    public int getRawBrightness(BlockPos pos, int amount) {
        return 15;
    }

    @Nullable
    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        if (x < originX || x >= maxX || y < originY || y >= maxY || z < originZ || z >= maxZ) {
            return Blocks.AIR.defaultBlockState();
        }
        BlockState state = visibleStates.get(pos.asLong());
        return state != null ? state : Blocks.AIR.defaultBlockState();
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public int getHeight() {
        return realLevel.getHeight();
    }

    @Override
    public int getMinBuildHeight() {
        return realLevel.getMinBuildHeight();
    }
}
