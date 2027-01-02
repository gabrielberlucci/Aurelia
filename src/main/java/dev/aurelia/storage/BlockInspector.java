package dev.aurelia.storage;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Generic, adapter-free block and machine inspection for {@code POST /world/inspect_block}.
 *
 * <p>Reports full {@link BlockState} properties, {@link BlockEntity} identity, per-face NeoForge
 * capabilities (energy, fluids, items), optional {@code AbstractContainerMenu} {@code DataSlot}
 * integers when within survival reach, and opt-in bounded read-only NBT.
 */
public final class BlockInspector {

    private static final Direction[] PROBE_FACES = {
            null,
            Direction.NORTH,
            Direction.SOUTH,
            Direction.EAST,
            Direction.WEST,
            Direction.UP,
            Direction.DOWN
    };

    private BlockInspector() {
    }

    /**
     * Executes {@code POST /world/inspect_block} without force-loading chunks or mutating world state.
     */
    public static Map<String, Object> inspect(
            SyntheticPlayer companion,
            BridgeState.BlockInspectRequest request
    ) {
        String companionDim = companion.serverLevel().dimension().location().toString();
        String targetDim = normalizeDimension(request.dimension(), companionDim);
        ServerLevel level = resolveLevel(companion.getServer(), targetDim);
        if (level == null) {
            return BlockInspectionSupport.errorResponse(
                    "unknown_dimension",
                    "Dimension '" + targetDim + "' is not loaded"
            );
        }

        BlockPos pos = new BlockPos(request.pos().x(), request.pos().y(), request.pos().z());
        if (!level.isLoaded(pos)) {
            return BlockInspectionSupport.errorResponse(
                    "chunk_not_loaded",
                    "Block at (" + pos.toShortString() + ") in " + targetDim + " is not loaded"
            );
        }

        boolean sameDimension = targetDim.equals(companionDim);
        if (!sameDimension) {
            return BlockInspectionSupport.errorResponse(
                    "out_of_range",
                    "Companion is in " + companionDim + " but target block is in " + targetDim
            );
        }

        Vec3 blockCenter = Vec3.atCenterOf(pos);
        double distance = companion.getEyePosition().distanceTo(blockCenter);
        if (distance > BlockInspectionSupport.MAX_INSPECT_RADIUS) {
            Map<String, Object> err = BlockInspectionSupport.errorResponse(
                    "out_of_range",
                    "Block is " + round2(distance) + " blocks away (max inspect radius is "
                            + BlockInspectionSupport.MAX_INSPECT_RADIUS + ")"
            );
            err.put("distance", round2(distance));
            return err;
        }

        BlockState state = level.getBlockState(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        BlockEntity be = level.getBlockEntity(pos);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("dimension", targetDim);
        body.put("pos", BlockInspectionSupport.posMap(pos.getX(), pos.getY(), pos.getZ()));
        body.put("distance", round2(distance));
        body.put("block_id", blockId);
        body.put("block_state", extractBlockStateProperties(state));
        body.put("has_block_entity", be != null);

        if (be != null) {
            String beTypeKey = null;
            try {
                var key = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
                if (key != null) {
                    beTypeKey = key.toString();
                }
            } catch (Throwable ignored) {
                // Keep inspection resilient against modded BlockEntity types
            }
            body.put("block_entity_type", beTypeKey);
            body.put("block_entity_class", be.getClass().getSimpleName());
        } else {
            body.put("block_entity_type", null);
        }

        body.put("capabilities_by_face", probeCapabilitiesByFace(level, pos));

        if (request.includeContainerData()) {
            populateContainerData(companion, level, pos, state, be, blockId, distance, body);
        } else {
            body.put("container_data_skipped_reason", "disabled");
        }

        if (request.includeNbt()) {
            if (be == null) {
                body.put("nbt", null);
                body.put("nbt_truncated", false);
            } else {
                populateBoundedNbt(level, be, body);
            }
        }

        return body;
    }

    private static Map<String, String> extractBlockStateProperties(BlockState state) {
        Map<String, String> props = new LinkedHashMap<>();
        for (Property<?> prop : state.getProperties()) {
            props.put(prop.getName(), getPropertyValueName(state, prop));
        }
        return props;
    }

    private static <T extends Comparable<T>> String getPropertyValueName(BlockState state, Property<T> prop) {
        return prop.getName(state.getValue(prop));
    }

    private static Map<String, Object> probeCapabilitiesByFace(ServerLevel level, BlockPos pos) {
        Map<String, Object> byFace = new LinkedHashMap<>();
        for (Direction face : PROBE_FACES) {
            String faceKey = face == null ? "center" : face.getName();
            Map<String, Object> faceCaps = new LinkedHashMap<>();

            Map<String, Object> energy = probeEnergy(level, pos, face);
            if (energy != null) {
                faceCaps.put("energy", energy);
            }

            List<Map<String, Object>> fluids = probeFluids(level, pos, face);
            if (fluids != null) {
                faceCaps.put("fluids", fluids);
            }

            Map<String, Object> items = probeItems(level, pos, face);
            if (items != null) {
                faceCaps.put("items", items);
            }

            if (!faceCaps.isEmpty()) {
                byFace.put(faceKey, faceCaps);
            }
        }
        return byFace;
    }

    @Nullable
    private static Map<String, Object> probeEnergy(ServerLevel level, BlockPos pos, @Nullable Direction face) {
        try {
            IEnergyStorage storage = level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, face);
            if (storage == null) {
                return null;
            }
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("stored", storage.getEnergyStored());
            map.put("max_stored", storage.getMaxEnergyStored());
            map.put("can_receive", storage.canReceive());
            map.put("can_extract", storage.canExtract());
            return map;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static List<Map<String, Object>> probeFluids(ServerLevel level, BlockPos pos, @Nullable Direction face) {
        try {
            IFluidHandler handler = level.getCapability(Capabilities.FluidHandler.BLOCK, pos, face);
            if (handler == null) {
                return null;
            }
            int tanks = Math.min(Math.max(0, handler.getTanks()), BlockInspectionSupport.MAX_FLUID_TANKS);
            List<Map<String, Object>> out = new ArrayList<>(tanks);
            for (int t = 0; t < tanks; t++) {
                FluidStack stack = handler.getFluidInTank(t);
                String fluidId = stack.isEmpty()
                        ? "minecraft:empty"
                        : BuiltInRegistries.FLUID.getKey(stack.getFluid()).toString();
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("tank", t);
                entry.put("fluid_id", fluidId);
                entry.put("amount_mb", stack.getAmount());
                entry.put("capacity_mb", handler.getTankCapacity(t));
                out.add(entry);
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Map<String, Object> probeItems(ServerLevel level, BlockPos pos, @Nullable Direction face) {
        try {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, face);
            if (handler == null) {
                return null;
            }
            int totalSlots = Math.max(0, handler.getSlots());
            int occupied = 0;
            List<Map<String, Object>> samples = new ArrayList<>();
            for (int slot = 0; slot < totalSlots; slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (stack.isEmpty()) {
                    continue;
                }
                occupied++;
                if (samples.size() < BlockInspectionSupport.MAX_ITEM_SAMPLES) {
                    Map<String, Object> sample = new LinkedHashMap<>();
                    sample.put("slot", slot);
                    sample.put("item_id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                    sample.put("count", stack.getCount());
                    samples.add(sample);
                }
            }
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("slots", totalSlots);
            map.put("occupied_slots", occupied);
            map.put("sample_items", samples);
            return map;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void populateContainerData(
            SyntheticPlayer companion,
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            @Nullable BlockEntity be,
            String blockId,
            double distance,
            Map<String, Object> body
    ) {
        if (!companion.isAlive()) {
            body.put("container_data_skipped_reason", "companion_dead");
            return;
        }
        if (distance > BlockInspectionSupport.SURVIVAL_REACH) {
            body.put("container_data_skipped_reason", "out_of_reach");
            return;
        }
        if (ContainerInspector.isLikelyPlayerContextContainer(state, be, blockId)) {
            body.put("container_data_skipped_reason", "player_context_container");
            return;
        }

        MenuProvider provider = null;
        try {
            provider = state.getMenuProvider(level, pos);
            if (provider == null && be instanceof MenuProvider mp) {
                provider = mp;
            }
        } catch (Throwable ignored) {
            body.put("container_data_skipped_reason", "menu_error");
            return;
        }

        AbstractContainerMenu previousMenu = companion.containerMenu;
        AbstractContainerMenu menu = null;
        boolean openedViaInteraction = false;
        try {
            if (provider != null) {
                menu = provider.createMenu(1, companion.getInventory(), companion);
                if (menu != null) {
                    companion.containerMenu = menu;
                }
            }
            if (menu == null) {
                Map<String, Object> securityDenied = ContainerInspector.checkMekanismSecurityDenied(companion, level, pos, be);
                if (securityDenied != null) {
                    body.put("container_data_skipped_reason", "access_denied_security");
                    body.put("security", securityDenied);
                    return;
                }
                if (ContainerInspector.tryOpenMenuViaBlockInteraction(
                        companion, level, pos, Direction.NORTH, Vec3.atCenterOf(pos))) {
                    menu = companion.containerMenu;
                    openedViaInteraction = true;
                }
            }
            if (menu == null) {
                body.put("container_data_skipped_reason", "no_menu");
                return;
            }
            List<Integer> data = ContainerInspector.readContainerDataSnapshot(menu);
            body.put("container_data", data);
            body.put("menu_class", menu.getClass().getSimpleName());
        } catch (Throwable t) {
            body.put("container_data_skipped_reason", "menu_error");
        } finally {
            if (openedViaInteraction) {
                if (companion.containerMenu != companion.inventoryMenu) {
                    try {
                        companion.closeContainer();
                    } catch (Throwable ignored) {
                        // Isolate modded cleanup faults
                    }
                }
            } else if (menu != null) {
                try {
                    menu.removed(companion);
                } catch (Throwable ignored) {
                    // Isolate modded cleanup faults
                }
            }
            companion.containerMenu = previousMenu != null ? previousMenu : companion.inventoryMenu;
        }
    }

    private static void populateBoundedNbt(ServerLevel level, BlockEntity be, Map<String, Object> body) {
        try {
            CompoundTag rawTag = be.saveWithoutMetadata(level.registryAccess());
            AtomicBoolean preTruncated = new AtomicBoolean(false);
            Object plain = tagToPlainJava(
                    rawTag,
                    0,
                    BlockInspectionSupport.MAX_NBT_DEPTH,
                    BlockInspectionSupport.MAX_NBT_LIST_ITEMS,
                    BlockInspectionSupport.MAX_NBT_COMPOUND_KEYS,
                    preTruncated
            );
            BlockInspectionSupport.SanitizedResult sanitized = BlockInspectionSupport.sanitizeNbtTree(
                    plain, BlockInspectionSupport.SanitizeLimits.DEFAULT
            );
            body.put("nbt", sanitized.value());
            body.put("nbt_truncated", preTruncated.get() || sanitized.truncated());
        } catch (Throwable t) {
            body.put("nbt", null);
            body.put("nbt_truncated", false);
            body.put("nbt_error", t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : ""));
        }
    }

    private static Object tagToPlainJava(
            @Nullable Tag tag,
            int depth,
            int maxDepth,
            int maxListItems,
            int maxCompoundKeys,
            AtomicBoolean truncated
    ) {
        if (tag == null) {
            return null;
        }
        if (tag instanceof NumericTag numeric) {
            return numeric.getAsNumber();
        }
        if (tag instanceof StringTag str) {
            return str.getAsString();
        }
        if (tag instanceof CompoundTag compound) {
            if (depth >= maxDepth) {
                truncated.set(true);
                return "{depth_limit}";
            }
            Map<String, Object> out = new LinkedHashMap<>();
            int count = 0;
            for (String key : compound.getAllKeys()) {
                if (count >= maxCompoundKeys) {
                    truncated.set(true);
                    break;
                }
                out.put(key, tagToPlainJava(compound.get(key), depth + 1, maxDepth, maxListItems, maxCompoundKeys, truncated));
                count++;
            }
            return out;
        }
        if (tag instanceof ListTag listTag) {
            if (depth >= maxDepth) {
                truncated.set(true);
                return "[depth_limit]";
            }
            int limit = Math.min(listTag.size(), maxListItems);
            if (listTag.size() > maxListItems) {
                truncated.set(true);
            }
            List<Object> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                out.add(tagToPlainJava(listTag.get(i), depth + 1, maxDepth, maxListItems, maxCompoundKeys, truncated));
            }
            return out;
        }
        if (tag instanceof ByteArrayTag byteArray) {
            byte[] arr = byteArray.getAsByteArray();
            if (arr.length > maxListItems) {
                truncated.set(true);
            }
            int limit = Math.min(arr.length, maxListItems);
            List<Object> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                out.add(arr[i]);
            }
            return out;
        }
        if (tag instanceof IntArrayTag intArray) {
            int[] arr = intArray.getAsIntArray();
            if (arr.length > maxListItems) {
                truncated.set(true);
            }
            int limit = Math.min(arr.length, maxListItems);
            List<Object> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                out.add(arr[i]);
            }
            return out;
        }
        if (tag instanceof LongArrayTag longArray) {
            long[] arr = longArray.getAsLongArray();
            if (arr.length > maxListItems) {
                truncated.set(true);
            }
            int limit = Math.min(arr.length, maxListItems);
            List<Object> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                out.add(arr[i]);
            }
            return out;
        }
        return tag.getAsString();
    }

    @Nullable
    private static ServerLevel resolveLevel(@Nullable MinecraftServer server, String dimension) {
        if (server == null) {
            return null;
        }
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().location().toString().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private static String normalizeDimension(@Nullable String requested, String fallback) {
        if (requested == null || requested.isBlank()) {
            return fallback;
        }
        String trimmed = requested.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
