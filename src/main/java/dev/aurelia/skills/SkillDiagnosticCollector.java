package dev.aurelia.skills;

import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Server-side diagnostic snapshot collector invoked whenever a Lua skill fails, aborts, or
 * exceeds its tick/instruction budget. Captures companion vitals, compact 3x3x3 nearby blocks
 * and states, nearby {@code IItemHandler} capabilities, inventory occupancy, and the last
 * inspected container snapshot.
 */
public final class SkillDiagnosticCollector {

    private static final int CAPABILITY_SCAN_RADIUS = 4;
    private static final int MAX_CAPABILITY_ENTRIES = 16;

    private SkillDiagnosticCollector() {
    }

    public static Map<String, Object> collect(
            @Nullable SyntheticPlayer companion,
            @Nullable Map<String, Object> lastInspectedContainer
    ) {
        Map<String, Object> root = new LinkedHashMap<>();
        if (companion == null) {
            root.put("companion_online", false);
            root.put("last_inspected_container", lastInspectedContainer);
            return root;
        }

        ServerLevel level = companion.serverLevel();
        BlockPos origin = companion.blockPosition();
        String dim = level.dimension().location().toString();

        Map<String, Object> vitals = new LinkedHashMap<>();
        vitals.put("username", companion.companionUsername());
        vitals.put("dimension", dim);
        vitals.put("position", Map.of(
                "x", round2(companion.getX()),
                "y", round2(companion.getY()),
                "z", round2(companion.getZ())
        ));
        vitals.put("health", round2(companion.getHealth()));
        vitals.put("max_health", round2(companion.getMaxHealth()));
        vitals.put("food_level", companion.getFoodData().getFoodLevel());
        vitals.put("on_ground", companion.onGround());
        vitals.put("in_water", companion.isInWater());
        vitals.put("in_lava", companion.isInLava());
        vitals.put("main_hand", stackSummary(companion.getMainHandItem()));
        vitals.put("off_hand", stackSummary(companion.getOffhandItem()));
        root.put("companion", vitals);

        // Compact 3x3x3 surrounding blocks & BlockState properties
        List<Map<String, Object>> blocks3x3x3 = new ArrayList<>();
        int airCount = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(p)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(p);
                    if (state.isAir()) {
                        airCount++;
                        continue;
                    }
                    Map<String, Object> b = new LinkedHashMap<>();
                    b.put("dx", dx);
                    b.put("dy", dy);
                    b.put("dz", dz);
                    b.put("x", p.getX());
                    b.put("y", p.getY());
                    b.put("z", p.getZ());
                    b.put("block_id", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
                    Map<String, String> props = extractStateProperties(state);
                    if (!props.isEmpty()) {
                        b.put("properties", props);
                    }
                    blocks3x3x3.add(b);
                }
            }
        }
        Map<String, Object> surrounding = new LinkedHashMap<>();
        surrounding.put("center", Map.of("x", origin.getX(), "y", origin.getY(), "z", origin.getZ()));
        surrounding.put("air_count", airCount);
        surrounding.put("non_air_blocks", blocks3x3x3);
        root.put("surrounding_3x3x3", surrounding);

        // Nearby Capabilities.ItemHandler.BLOCK summary
        List<Map<String, Object>> itemHandlers = new ArrayList<>();
        outer:
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -CAPABILITY_SCAN_RADIUS; dx <= CAPABILITY_SCAN_RADIUS; dx++) {
                for (int dz = -CAPABILITY_SCAN_RADIUS; dz <= CAPABILITY_SCAN_RADIUS; dz++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(p)) {
                        continue;
                    }
                    BlockEntity be = level.getBlockEntity(p);
                    if (be == null) {
                        continue;
                    }
                    IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, p, null);
                    if (handler == null) {
                        continue;
                    }
                    int slots = handler.getSlots();
                    int used = 0;
                    for (int i = 0; i < slots; i++) {
                        if (!handler.getStackInSlot(i).isEmpty()) {
                            used++;
                        }
                    }
                    BlockState state = level.getBlockState(p);
                    Map<String, Object> cap = new LinkedHashMap<>();
                    cap.put("x", p.getX());
                    cap.put("y", p.getY());
                    cap.put("z", p.getZ());
                    cap.put("block_id", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
                    cap.put("slots", slots);
                    cap.put("used_slots", used);
                    itemHandlers.add(cap);
                    if (itemHandlers.size() >= MAX_CAPABILITY_ENTRIES) {
                        break outer;
                    }
                }
            }
        }
        root.put("nearby_item_handlers", itemHandlers);

        // Compact inventory summary
        root.put("inventory_summary", summarizeInventory(companion.getInventory()));
        root.put("last_inspected_container", lastInspectedContainer);
        return root;
    }

    private static Map<String, Object> summarizeInventory(Inventory inv) {
        int total = inv.items.size();
        int used = 0;
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < total; i++) {
            ItemStack s = inv.items.get(i);
            if (s.isEmpty()) {
                continue;
            }
            used++;
            String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
            counts.merge(id, s.getCount(), Integer::sum);
        }
        List<Map<String, Object>> items = new ArrayList<>(counts.size());
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            items.add(Map.of("item_id", entry.getKey(), "count", entry.getValue()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("used_slots", used);
        out.put("free_slots", total - used);
        out.put("total_slots", total);
        out.put("items", items);
        return out;
    }

    @Nullable
    private static Map<String, Object> stackSummary(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        return Map.of(
                "item_id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                "count", stack.getCount()
        );
    }

    private static Map<String, String> extractStateProperties(BlockState state) {
        Map<String, String> props = new LinkedHashMap<>();
        for (Property<?> prop : state.getProperties()) {
            props.put(prop.getName(), state.getValue(prop).toString());
            if (props.size() >= 8) {
                break;
            }
        }
        return props;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
