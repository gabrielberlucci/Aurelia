package dev.aurelia.skills;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Re-verifies all 3 Phase 0 benchmark skills (from {@code poc/sandbox-benchmark/prompts.md} and
 * {@code poc/results.md}) directly on the real Cobalt 0.9.3 {@link LuaSandboxEngine} using the
 * locked Host API v1 contract.
 */
class CobaltBenchmarkSkillsTest {

    // --- Skill 1: Smelt / Gather Loop ---
    private static final String SKILL_1_SMELT_LOOP = """
            function run(params)
                local ore_id = params.ore_id
                local fuel_id = params.fuel_id
                local target = params.target_count or 8
                local chest = params.chest_pos
                local furnace = params.furnace_pos

                local have_ore = host.inventory_count(ore_id)
                local need_ore = math.max(0, target - have_ore)
                local need_fuel_total = math.ceil(target / 8)
                local have_fuel = host.inventory_count(fuel_id)
                local need_fuel = math.max(0, need_fuel_total - have_fuel)

                if need_ore > 0 or need_fuel > 0 then
                    local m = host.move_to(chest.x, chest.y, chest.z)
                    if not m.ok then
                        return { ok = false, summary = "failed to reach chest", moved_out = 0, error = m.error }
                    end
                    if need_ore > 0 then
                        host.container_transfer(chest, "inventory", { item_id = ore_id }, need_ore)
                    end
                    if need_fuel > 0 then
                        host.container_transfer(chest, "inventory", { item_id = fuel_id }, need_fuel)
                    end
                end

                local available_ore = host.inventory_count(ore_id)
                if available_ore <= 0 then
                    host.chat("No ore available to smelt: " .. ore_id)
                    return { ok = false, summary = "no_ore_available", moved_out = 0, error = "no_ore" }
                end

                local m2 = host.move_to(furnace.x, furnace.y, furnace.z)
                if not m2.ok then
                    return { ok = false, summary = "failed to reach furnace", moved_out = 0, error = m2.error }
                end

                local insp = host.container_inspect(furnace.x, furnace.y, furnace.z)
                if not insp.ok then
                    return { ok = false, summary = "furnace inspect failed", moved_out = 0, error = insp.error }
                end

                local to_smelt = math.min(available_ore, target)
                local in_res = host.container_transfer("inventory", furnace, { item_id = ore_id, to_slot = 0 }, to_smelt)
                if not in_res.ok then
                    return { ok = false, summary = "failed to load ore", moved_out = 0, error = in_res.error }
                end
                local fuel_loaded = math.min(host.inventory_count(fuel_id), need_fuel_total)
                if fuel_loaded > 0 then
                    host.container_transfer("inventory", furnace, { item_id = fuel_id, to_slot = 1 }, fuel_loaded)
                end

                local moved_out = 0
                for attempt = 1, 30 do
                    host.sleep_ticks(20)
                    local check = host.container_inspect(furnace.x, furnace.y, furnace.z)
                    if check.ok then
                        for _, slot in ipairs(check.slots) do
                            if slot.index == 2 and (not slot.empty) and slot.count > 0 then
                                local out_res = host.container_transfer(furnace, "inventory", { from_slot = 2 }, slot.count)
                                if out_res.ok then
                                    moved_out = moved_out + out_res.moved
                                end
                            end
                        end
                    end
                    if moved_out >= in_res.moved then
                        break
                    end
                end

                host.log("info", "Smelting loop collected " .. tostring(moved_out))
                return { ok = moved_out > 0, summary = "smelted " .. tostring(moved_out), moved_out = moved_out }
            end
            """;

    // --- Skill 2: Container Upgrade via Introspection ---
    private static final String SKILL_2_CONTAINER_UPGRADE = """
            local function slot_allows(slot, item_id)
                if slot.may_place_mode == "read_only" then
                    return false
                end
                if slot.may_place_mode == "unrestricted" then
                    return true
                end
                if slot.may_place then
                    for _, allowed in ipairs(slot.may_place) do
                        if allowed == "*" or allowed == item_id then
                            return true
                        end
                    end
                end
                return false
            end

            function run(params)
                local target = params.target_pos
                local upgrade_id = params.upgrade_item_id

                local m = host.move_to(target.x, target.y, target.z)
                if not m.ok then
                    return { ok = false, error = "move_failed", summary = m.error or "move failed" }
                end

                local insp = host.container_inspect(target.x, target.y, target.z, { upgrade_id })
                if not insp.ok then
                    return { ok = false, error = "inspect_failed", summary = insp.error or "inspect failed" }
                end

                local chosen_slot = nil
                local before_count = 0
                for _, slot in ipairs(insp.slots) do
                    if slot_allows(slot, upgrade_id) and (slot.empty or (slot.item_id == upgrade_id and slot.count < slot.max_stack)) then
                        chosen_slot = slot.index
                        before_count = slot.count
                        break
                    end
                end

                if chosen_slot == nil then
                    host.log("error", "No compatible upgrade slot for " .. upgrade_id)
                    return { ok = false, error = "no_compatible_slot", summary = "no compatible slot" }
                end

                if host.inventory_count(upgrade_id) < 1 then
                    local craft_res = host.craft(upgrade_id, 1)
                    if not craft_res.ok then
                        host.chat("Missing ingredients to craft " .. upgrade_id)
                        return {
                            ok = false,
                            error = "missing_ingredients",
                            missing = craft_res.missing or host.empty_array(),
                            summary = "missing ingredients"
                        }
                    end
                end

                local tx = host.container_transfer("inventory", target, { item_id = upgrade_id, to_slot = chosen_slot }, 1)
                if not tx.ok or tx.moved < 1 then
                    return { ok = false, error = tx.error or "transfer_failed", summary = "upgrade insert failed" }
                end

                local verify = host.container_inspect(target.x, target.y, target.z, { upgrade_id })
                local verified = false
                if verify.ok then
                    for _, slot in ipairs(verify.slots) do
                        if slot.index == chosen_slot and slot.item_id == upgrade_id and slot.count > before_count then
                            verified = true
                            break
                        end
                    end
                end
                if not verified then
                    return { ok = false, error = "verification_failed", summary = "upgrade not detected after insert" }
                end

                return { ok = true, slot_index = chosen_slot, summary = "installed " .. upgrade_id .. " into slot " .. tostring(chosen_slot) }
            end
            """;

    // --- Skill 3: Stateful Spatial Task (Bounded Chest Sorter) ---
    private static final String SKILL_3_CHEST_SORTER = """
            function run(params)
                local source_pos = params.source_pos
                local category_chests = params.category_chests or {}
                local max_attempts = params.max_moves_per_run or 4

                local saved = host.state_get("sorter_cursor")
                local cursor = (saved and saved.last_slot_index ~= nil) and saved.last_slot_index or -1

                local m = host.move_to(source_pos.x, source_pos.y, source_pos.z)
                if not m.ok then
                    return { ok = false, moved_total = 0, cursor = cursor, errors = { m.error or "move_failed" }, summary = "move failed" }
                end

                local insp = host.container_inspect(source_pos.x, source_pos.y, source_pos.z)
                if not insp.ok then
                    return { ok = false, moved_total = 0, cursor = cursor, errors = { insp.error or "inspect_failed" }, summary = "inspect failed" }
                end

                local slots = insp.slots or {}
                local n = #slots
                local errors = host.empty_array()
                local moved_total = 0
                local attempts = 0

                if n > 0 then
                    local start_offset = (cursor + 1) % n
                    for step = 0, n - 1 do
                        if attempts >= max_attempts then
                            break
                        end
                        local idx0 = (start_offset + step) % n
                        local slot = slots[idx0 + 1]
                        if slot and (not slot.empty) and slot.item_id ~= nil then
                            local dest = category_chests[slot.item_id]
                            if dest ~= nil then
                                attempts = attempts + 1
                                local tx = host.container_transfer(source_pos, dest, { item_id = slot.item_id, from_slot = slot.index }, slot.count)
                                if tx.ok and tx.moved > 0 then
                                    moved_total = moved_total + tx.moved
                                    if not tx.partial then
                                        cursor = slot.index
                                        host.state_set("sorter_cursor", { last_slot_index = cursor })
                                    end
                                else
                                    table.insert(errors, tx.error or "transfer_failed")
                                    -- Do not advance cursor on failed transfer so next run retries safely
                                end
                            end
                        end
                    end
                end

                return {
                    ok = #errors == 0,
                    moved_total = moved_total,
                    cursor = cursor,
                    errors = errors,
                    summary = "sorted " .. tostring(moved_total) .. " items"
                }
            end
            """;

    @Test
    void benchmarkSkill1SmeltGatherLoopRunsOnCobalt() throws Exception {
        assertTrue(LuaStaticValidator.validate(SKILL_1_SMELT_LOOP, "smelt_loop").ok());

        MockWorldBridge world = new MockWorldBridge();
        world.addContainer(0, 64, 0, "minecraft:chest", List.of(
                MockSlot.general(0, "minecraft:raw_iron", 16),
                MockSlot.general(1, "minecraft:coal", 4)
        ));
        world.addFurnace(2, 64, 0);

        JsonObject params = JsonParser.parseString("""
                {
                  "ore_id": "minecraft:raw_iron",
                  "fuel_id": "minecraft:coal",
                  "target_count": 8,
                  "chest_pos": { "x": 0, "y": 64, "z": 0 },
                  "furnace_pos": { "x": 2, "y": 64, "z": 0 }
                }
                """).getAsJsonObject();

        var session = LuaSandboxEngine.createSession("b1-ok", "smelt_loop", SKILL_1_SMELT_LOOP, params, world, SkillRecord.SkillRunConfig.defaults(), 500);
        var res = runAll(session, 500);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertEquals(Boolean.TRUE, res.returnValue().get("ok"));
        assertEquals(8, res.returnValue().get("moved_out"));
        assertEquals(8, world.inventoryCount("minecraft:iron_ingot"));

        // No-ore scenario
        MockWorldBridge emptyWorld = new MockWorldBridge();
        emptyWorld.addContainer(0, 64, 0, "minecraft:chest", List.of(MockSlot.emptyGeneral(0)));
        emptyWorld.addFurnace(2, 64, 0);
        var noOreSession = LuaSandboxEngine.createSession("b1-no-ore", "smelt_loop", SKILL_1_SMELT_LOOP, params, emptyWorld, SkillRecord.SkillRunConfig.defaults(), 200);
        var noOreRes = runAll(noOreSession, 200);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, noOreRes.status());
        assertEquals(Boolean.FALSE, noOreRes.returnValue().get("ok"));
        assertEquals("no_ore", noOreRes.returnValue().get("error"));
    }

    @Test
    void benchmarkSkill2ContainerUpgradeViaIntrospectionRunsOnCobalt() throws Exception {
        assertTrue(LuaStaticValidator.validate(SKILL_2_CONTAINER_UPGRADE, "container_upgrade").ok());

        JsonObject params = JsonParser.parseString("""
                {
                  "target_pos": { "x": 5, "y": 64, "z": 5 },
                  "upgrade_item_id": "mekanism:upgrade_speed"
                }
                """).getAsJsonObject();

        // Scenario A: craft missing upgrade and install into discovered upgrade slot index 1
        MockWorldBridge world = new MockWorldBridge();
        world.craftableItems.add("mekanism:upgrade_speed");
        world.addContainer(5, 64, 5, "mekanism:enrichment_chamber", List.of(
                MockSlot.readOnly(0, "minecraft:iron_ingot", 4),
                MockSlot.allowList(1, "upgrade", List.of("mekanism:upgrade_speed", "mekanism:upgrade_energy"))
        ));
        var s1 = LuaSandboxEngine.createSession("b2-ok", "container_upgrade", SKILL_2_CONTAINER_UPGRADE, params, world, SkillRecord.SkillRunConfig.defaults(), 200);
        var r1 = runAll(s1, 200);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, r1.status());
        assertEquals(Boolean.TRUE, r1.returnValue().get("ok"));
        assertEquals(1, r1.returnValue().get("slot_index"));

        // Scenario B: no compatible slot
        MockWorldBridge noSlotWorld = new MockWorldBridge();
        noSlotWorld.addContainer(5, 64, 5, "mekanism:locked_box", List.of(
                MockSlot.readOnly(0, null, 0)
        ));
        var s2 = LuaSandboxEngine.createSession("b2-noslot", "container_upgrade", SKILL_2_CONTAINER_UPGRADE, params, noSlotWorld, SkillRecord.SkillRunConfig.defaults(), 200);
        var r2 = runAll(s2, 200);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, r2.status());
        assertEquals(Boolean.FALSE, r2.returnValue().get("ok"));
        assertEquals("no_compatible_slot", r2.returnValue().get("error"));

        // Scenario C: missing ingredients when crafting fails
        MockWorldBridge noCraftWorld = new MockWorldBridge();
        noCraftWorld.addContainer(5, 64, 5, "mekanism:enrichment_chamber", List.of(
                MockSlot.allowList(1, "upgrade", List.of("mekanism:upgrade_speed"))
        ));
        var s3 = LuaSandboxEngine.createSession("b2-missing", "container_upgrade", SKILL_2_CONTAINER_UPGRADE, params, noCraftWorld, SkillRecord.SkillRunConfig.defaults(), 200);
        var r3 = runAll(s3, 200);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, r3.status());
        assertEquals(Boolean.FALSE, r3.returnValue().get("ok"));
        assertEquals("missing_ingredients", r3.returnValue().get("error"));
        assertTrue(r3.returnValue().get("missing") instanceof List<?>);
    }

    @Test
    void benchmarkSkill3BoundedChestSorterResumesCursorAndHandlesPartialAndFailure() throws Exception {
        assertTrue(LuaStaticValidator.validate(SKILL_3_CHEST_SORTER, "chest_sorter").ok());

        MockWorldBridge world = new MockWorldBridge();
        world.addContainer(0, 64, 0, "minecraft:chest", List.of(
                MockSlot.general(0, "minecraft:iron_ingot", 4),
                MockSlot.general(1, "minecraft:oak_log", 6),
                MockSlot.general(2, "minecraft:diamond", 2)
        ));
        world.addContainer(1, 64, 0, "minecraft:chest", List.of(MockSlot.emptyGeneral(0)));
        world.addContainer(2, 64, 0, "minecraft:chest", List.of(MockSlot.emptyGeneral(0)));
        world.addContainer(3, 64, 0, "minecraft:chest", List.of(MockSlot.emptyGeneral(0)));

        JsonObject params = JsonParser.parseString("""
                {
                  "source_pos": { "x": 0, "y": 64, "z": 0 },
                  "category_chests": {
                    "minecraft:iron_ingot": { "x": 1, "y": 64, "z": 0 },
                    "minecraft:oak_log": { "x": 2, "y": 64, "z": 0 },
                    "minecraft:diamond": { "x": 3, "y": 64, "z": 0 }
                  },
                  "max_moves_per_run": 2
                }
                """).getAsJsonObject();

        // Run 1: moves slots 0 and 1 (bounded by max_moves_per_run = 2), saves cursor = 1, errors = []
        var run1 = runAll(LuaSandboxEngine.createSession("b3-1", "chest_sorter", SKILL_3_CHEST_SORTER, params, world, SkillRecord.SkillRunConfig.defaults(), 200), 200);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, run1.status());
        assertEquals(Boolean.TRUE, run1.returnValue().get("ok"));
        assertEquals(10, run1.returnValue().get("moved_total"));
        assertEquals(1, run1.returnValue().get("cursor"));
        assertTrue(run1.returnValue().get("errors") instanceof List<?>);
        assertTrue(((List<?>) run1.returnValue().get("errors")).isEmpty());

        // Run 2: resumes at slot 2, moves 2 diamonds, saves cursor = 2
        var run2 = runAll(LuaSandboxEngine.createSession("b3-2", "chest_sorter", SKILL_3_CHEST_SORTER, params, world, SkillRecord.SkillRunConfig.defaults(), 200), 200);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, run2.status());
        assertEquals(Boolean.TRUE, run2.returnValue().get("ok"));
        assertEquals(2, run2.returnValue().get("moved_total"));
        assertEquals(2, run2.returnValue().get("cursor"));

        // Run 3: destination full / transfer failure -> leaves cursor uncorrupted at 2 and reports error
        world.containers.get("0,64,0").slots.get(0).itemId = "minecraft:iron_ingot";
        world.containers.get("0,64,0").slots.get(0).count = 5;
        world.failTransfersTo.add("1,64,0");
        var run3 = runAll(LuaSandboxEngine.createSession("b3-3", "chest_sorter", SKILL_3_CHEST_SORTER, params, world, SkillRecord.SkillRunConfig.defaults(), 200), 200);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, run3.status());
        assertEquals(Boolean.FALSE, run3.returnValue().get("ok"));
        assertEquals(0, run3.returnValue().get("moved_total"));
        assertEquals(2, run3.returnValue().get("cursor"), "Cursor must not advance on failed transfer");
        assertFalse(((List<?>) run3.returnValue().get("errors")).isEmpty());
    }

    private static LuaSandboxEngine.TickStepResult runAll(LuaSandboxEngine.SkillExecutionSession session, int limit) {
        LuaSandboxEngine.TickStepResult res = null;
        for (int i = 0; i < limit; i++) {
            res = session.stepTick();
            if (session.isFinished()) {
                return res;
            }
        }
        return res;
    }

    // --- Minimal in-memory Minecraft world simulator for Phase 0 benchmarks ---

    private static final class MockSlot {
        final int index;
        String itemId;
        int count;
        final int maxStack;
        final String role;
        final String mayPlaceMode;
        final List<String> mayPlace;

        MockSlot(int index, String itemId, int count, int maxStack, String role, String mayPlaceMode, List<String> mayPlace) {
            this.index = index;
            this.itemId = itemId;
            this.count = count;
            this.maxStack = maxStack;
            this.role = role;
            this.mayPlaceMode = mayPlaceMode;
            this.mayPlace = List.copyOf(mayPlace);
        }

        static MockSlot general(int index, String itemId, int count) {
            return new MockSlot(index, itemId, count, 64, "general", "unrestricted", List.of("*"));
        }

        static MockSlot emptyGeneral(int index) {
            return new MockSlot(index, null, 0, 64, "general", "unrestricted", List.of("*"));
        }

        static MockSlot readOnly(int index, String itemId, int count) {
            return new MockSlot(index, itemId, count, 64, "output", "read_only", List.of());
        }

        static MockSlot allowList(int index, String role, List<String> allowed) {
            return new MockSlot(index, null, 0, 64, role, "allow_list", allowed);
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("index", index);
            m.put("empty", itemId == null || count <= 0);
            m.put("item_id", (itemId == null || count <= 0) ? null : itemId);
            m.put("count", (itemId == null || count <= 0) ? 0 : count);
            m.put("max_stack", maxStack);
            m.put("role", role);
            m.put("may_place_mode", mayPlaceMode);
            m.put("may_place", mayPlace);
            return m;
        }
    }

    private static final class MockContainer {
        final String type;
        final boolean isFurnace;
        final List<MockSlot> slots;

        MockContainer(String type, boolean isFurnace, List<MockSlot> slots) {
            this.type = type;
            this.isFurnace = isFurnace;
            this.slots = new ArrayList<>(slots);
        }
    }

    private static final class MockWorldBridge implements SkillHostBridge {
        final Map<String, Integer> inventory = new LinkedHashMap<>();
        final Map<String, MockContainer> containers = new LinkedHashMap<>();
        final Map<String, JsonElement> skillState = new LinkedHashMap<>();
        final List<String> craftableItems = new ArrayList<>();
        final List<String> failTransfersTo = new ArrayList<>();

        void addContainer(int x, int y, int z, String type, List<MockSlot> slots) {
            containers.put(key(x, y, z), new MockContainer(type, false, slots));
        }

        void addFurnace(int x, int y, int z) {
            containers.put(key(x, y, z), new MockContainer("minecraft:furnace", true, List.of(
                    new MockSlot(0, null, 0, 64, "input", "unrestricted", List.of("*")),
                    new MockSlot(1, null, 0, 64, "fuel", "allow_list", List.of("minecraft:coal")),
                    new MockSlot(2, null, 0, 64, "output", "read_only", List.of())
            )));
        }

        private static String key(int x, int y, int z) {
            return x + "," + y + "," + z;
        }

        private void advanceFurnaces() {
            for (MockContainer c : containers.values()) {
                if (!c.isFurnace) {
                    continue;
                }
                MockSlot in = c.slots.get(0);
                MockSlot fuel = c.slots.get(1);
                MockSlot out = c.slots.get(2);
                if (in.itemId != null && in.count > 0 && fuel.itemId != null && fuel.count > 0) {
                    int smelted = in.count;
                    in.itemId = null;
                    in.count = 0;
                    out.itemId = "minecraft:iron_ingot";
                    out.count += smelted;
                }
            }
        }

        @Override
        public void log(String level, String message) {
        }

        @Override
        public boolean chat(String message) {
            return true;
        }

        @Override
        public int inventoryCount(String itemId) {
            return inventory.getOrDefault(itemId, 0);
        }

        @Override
        public List<Map<String, Object>> storageSearch(String query) {
            return List.of();
        }

        @Override
        public List<Map<String, Object>> findBlocks(String blockId, int radius) {
            return List.of();
        }

        @Override
        public Map<String, Object> containerInspect(int x, int y, int z, List<String> probeItems) {
            advanceFurnaces();
            MockContainer c = containers.get(key(x, y, z));
            if (c == null) {
                return Map.of("ok", false, "error", "not_a_container");
            }
            List<Map<String, Object>> slots = new ArrayList<>();
            for (MockSlot s : c.slots) {
                slots.add(s.toMap());
            }
            return Map.of("ok", true, "container_type", c.type, "pos", Map.of("x", x, "y", y, "z", z), "slots", slots);
        }

        @Override
        public Map<String, Object> adapterCall(String adapterId, String action, Map<String, Object> params) {
            return Map.of("ok", false, "error", "adapter_inactive");
        }

        @Override
        public JsonElement stateGet(String skillId, String key) {
            return skillState.get(skillId + ":" + key);
        }

        @Override
        public void stateSet(String skillId, String key, JsonElement value) {
            skillState.put(skillId + ":" + key, value);
        }

        @Override
        public PendingHostOperation startMoveTo(double x, double y, double z) {
            return new PendingHostOperation() {
                @Override
                public Map<String, Object> tryCompleteImmediately() {
                    return Map.of("ok", true);
                }

                @Override
                public OperationTickResult tick() {
                    return OperationTickResult.completed(Map.of("ok", true));
                }
            };
        }

        @Override
        public PendingHostOperation startContainerTransfer(TransferSpec spec) {
            return new PendingHostOperation() {
                @Override
                public Map<String, Object> tryCompleteImmediately() {
                    return executeTransfer(spec);
                }

                @Override
                public OperationTickResult tick() {
                    return OperationTickResult.completed(executeTransfer(spec));
                }
            };
        }

        private Map<String, Object> executeTransfer(TransferSpec spec) {
            if (!spec.toPos().isInventory() && failTransfersTo.contains(key(spec.toPos().x(), spec.toPos().y(), spec.toPos().z()))) {
                return Map.of("ok", false, "moved", 0, "error", "destination_full");
            }

            if (spec.fromPos().isInventory()) {
                MockContainer dst = containers.get(key(spec.toPos().x(), spec.toPos().y(), spec.toPos().z()));
                if (dst == null) {
                    return Map.of("ok", false, "moved", 0, "error", "not_a_container");
                }
                int have = inventory.getOrDefault(spec.itemId(), 0);
                int toMove = Math.min(have, spec.maxCount());
                if (toMove <= 0) {
                    return Map.of("ok", false, "moved", 0, "error", "item_not_found");
                }
                MockSlot target = spec.toSlot() != null ? dst.slots.stream().filter(s -> s.index == spec.toSlot()).findFirst().orElse(null) : dst.slots.get(0);
                if (target == null) {
                    return Map.of("ok", false, "moved", 0, "error", "invalid_slot");
                }
                inventory.put(spec.itemId(), have - toMove);
                target.itemId = spec.itemId();
                target.count += toMove;
                return Map.of("ok", true, "moved", toMove);
            }

            MockContainer src = containers.get(key(spec.fromPos().x(), spec.fromPos().y(), spec.fromPos().z()));
            if (src == null) {
                return Map.of("ok", false, "moved", 0, "error", "not_a_container");
            }
            MockSlot srcSlot = null;
            for (MockSlot s : src.slots) {
                if (spec.fromSlot() != null && s.index != spec.fromSlot()) {
                    continue;
                }
                if (spec.itemId() != null && !spec.itemId().equals(s.itemId)) {
                    continue;
                }
                if (s.itemId != null && s.count > 0) {
                    srcSlot = s;
                    break;
                }
            }
            if (srcSlot == null) {
                return Map.of("ok", false, "moved", 0, "error", "item_not_found");
            }
            int moved = Math.min(srcSlot.count, spec.maxCount());
            String movedItem = srcSlot.itemId;
            srcSlot.count -= moved;
            if (srcSlot.count <= 0) {
                srcSlot.itemId = null;
                srcSlot.count = 0;
            }

            if (spec.toPos().isInventory()) {
                inventory.merge(movedItem, moved, Integer::sum);
                return Map.of("ok", true, "moved", moved);
            }

            MockContainer dst = containers.get(key(spec.toPos().x(), spec.toPos().y(), spec.toPos().z()));
            if (dst == null) {
                return Map.of("ok", false, "moved", 0, "error", "not_a_container");
            }
            MockSlot dstSlot = dst.slots.get(0);
            dstSlot.itemId = movedItem;
            dstSlot.count += moved;
            return Map.of("ok", true, "moved", moved);
        }

        @Override
        public PendingHostOperation startCraft(String itemId, int count) {
            return new PendingHostOperation() {
                @Override
                public Map<String, Object> tryCompleteImmediately() {
                    if (craftableItems.contains(itemId)) {
                        inventory.merge(itemId, count, Integer::sum);
                        return Map.of("ok", true, "crafted", count);
                    }
                    return Map.of(
                            "ok", false,
                            "crafted", 0,
                            "error", "missing_ingredients",
                            "missing", List.of(Map.of("item_id", "mekanism:alloy_infused", "need", 2, "have", 0))
                    );
                }

                @Override
                public OperationTickResult tick() {
                    return OperationTickResult.completed(tryCompleteImmediately());
                }
            };
        }

        @Override
        public Map<String, Object> collectEnvironmentDiagnostics(Map<String, Object> lastInspectedContainer) {
            return Map.of("last_inspected_container", lastInspectedContainer != null ? lastInspectedContainer : Map.of());
        }
    }
}
