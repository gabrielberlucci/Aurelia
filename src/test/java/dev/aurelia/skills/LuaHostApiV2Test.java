package dev.aurelia.skills;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LuaHostApiV2Test {

    @Test
    void unknownHostMethodErrorReferencesHostApiV2() throws Exception {
        String lua = """
                function run(params)
                    local ok, err = pcall(function() return host.nonexistent_v2 end)
                    return { ok = not ok, err = tostring(err) }
                end
                """;
        var session = LuaSandboxEngine.createSession(
                "v2-unknown", "unknown_v2", lua, new JsonObject(),
                new V2MockBridge(), SkillRecord.SkillRunConfig.defaults(), 50
        );
        var res = runToCompletion(session, 20);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertEquals(Boolean.TRUE, res.returnValue().get("ok"));
        String err = String.valueOf(res.returnValue().get("err"));
        assertTrue(err.contains("Host API v2"), "Expected Host API v2 reference, got: " + err);
    }

    @Test
    void synchronousHostApiV2BindingsValidateArgsAndRecordStepTrace() throws Exception {
        String lua = """
                function run(params)
                    local b_def = host.inspect_block(10, 64, 20)
                    local b_nbt = host.inspect_block(10, 64, 20, { include_nbt = true, include_container_data = false, dimension = "minecraft:overworld" })
                    local clk = host.click_menu_button(10, 64, 20, 3, { confirmation_id = "cfm-1" })
                    local sel = host.select_slot(4)
                    local drp = host.drop_item({ item_id = "minecraft:stone", count = 2, toward_player = "Alex" })
                    local rec = host.knowledge_recipe("minecraft:furnace", { recipe_type = "minecraft:crafting", limit = 99 })
                    return {
                        ok = true,
                        default_nbt = b_def.include_nbt,
                        default_cd = b_def.include_container_data,
                        opt_nbt = b_nbt.include_nbt,
                        opt_cd = b_nbt.include_container_data,
                        clicked_button = clk.button_id,
                        selected_slot = sel.slot,
                        dropped = drp.dropped_count,
                        recipe_count = rec.count,
                        recipe_limit = rec.limit
                    }
                end
                """;
        V2MockBridge bridge = new V2MockBridge();
        var session = LuaSandboxEngine.createSession(
                "v2-sync", "sync_v2", lua, new JsonObject(),
                bridge, SkillRecord.SkillRunConfig.defaults(), 50
        );
        var res = runToCompletion(session, 20);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertEquals(Boolean.FALSE, res.returnValue().get("default_nbt"));
        assertEquals(Boolean.TRUE, res.returnValue().get("default_cd"));
        assertEquals(Boolean.TRUE, res.returnValue().get("opt_nbt"));
        assertEquals(Boolean.FALSE, res.returnValue().get("opt_cd"));
        assertEquals(3, res.returnValue().get("clicked_button"));
        assertEquals(4, res.returnValue().get("selected_slot"));
        assertEquals(2, res.returnValue().get("dropped"));
        assertEquals(1, res.returnValue().get("recipe_count"));
        assertEquals(25, res.returnValue().get("recipe_limit")); // clamped 1..25

        List<Map<String, Object>> trace = session.stepTrace().toResponseList();
        assertEquals(6, trace.size());
        assertEquals("host.inspect_block", trace.get(0).get("call"));
        assertEquals("host.click_menu_button", trace.get(2).get("call"));
        assertEquals("host.select_slot", trace.get(3).get("call"));
        assertEquals("host.drop_item", trace.get(4).get("call"));
        assertEquals("host.knowledge_recipe", trace.get(5).get("call"));
    }

    @Test
    void equipAndUnequipHostBindingsValidateAndRecordStepTrace() throws Exception {
        String lua = """
                function run(params)
                    local eq = host.equip({ preset = "best_armor" })
                    local eqItem = host.equip({ item_id = "minecraft:diamond_chestplate", slot = "curio:back" })
                    local un = host.unequip({ slot = "chest" })
                    local unDrop = host.unequip({ slot = "armor", drop = true, slot_index = 2 })
                    return {
                        ok = eq.ok and eqItem.ok and un.ok and unDrop.ok,
                        equip_status = eq.status,
                        unequip_slot = un.slot,
                        dropped = unDrop.drop
                    }
                end
                """;
        V2MockBridge bridge = new V2MockBridge();
        var session = LuaSandboxEngine.createSession(
                "v2-equip", "equip_v2", lua, new JsonObject(),
                bridge, SkillRecord.SkillRunConfig.defaults(), 50
        );
        var res = runToCompletion(session, 20);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertEquals(Boolean.TRUE, res.returnValue().get("ok"));
        assertEquals("equipped", res.returnValue().get("equip_status"));
        assertEquals("chest", res.returnValue().get("unequip_slot"));
        assertEquals(Boolean.TRUE, res.returnValue().get("dropped"));

        List<Map<String, Object>> trace = session.stepTrace().toResponseList();
        assertEquals(4, trace.size());
        assertEquals("host.equip", trace.get(0).get("call"));
        assertEquals("host.equip", trace.get(1).get("call"));
        assertEquals("host.unequip", trace.get(2).get("call"));
        assertEquals("host.unequip", trace.get(3).get("call"));
    }

    @Test
    void enforcesArgumentBoundsForV2Methods() throws Exception {
        String[] invalidScripts = {
                "function run() host.select_slot(9); return { ok = true } end",
                "function run() host.select_slot(-1); return { ok = true } end",
                "function run() host.click_menu_button(0, 64, 0, 1025); return { ok = true } end",
                "function run() host.drop_item({}); return { ok = true } end",
                "function run() host.equip({}); return { ok = true } end",
                "function run() host.equip({ hotbar_slot = 9 }); return { ok = true } end",
                "function run() host.unequip({}); return { ok = true } end",
                "function run() host.unequip({ slot = \"chest\", slot_index = -1 }); return { ok = true } end",
                "function run() host.interact_block({ x = 0, y = 64, z = 0, hit_offset = { x = 1.2, y = 0.5, z = 0.5 } }); return { ok = true } end",
                "function run() host.use_item({ hold_ticks = 201 }); return { ok = true } end",
                "function run() local t = {}; for i = 1, 65 do t[i] = { x = i, y = 64, z = 0 } end; host.mine_block(t); return { ok = true } end",
                "function run() host.build_blueprint({ origin = { x = 0, y = 64, z = 0 } }); return { ok = true } end"
        };
        for (int i = 0; i < invalidScripts.length; i++) {
            var session = LuaSandboxEngine.createSession(
                    "v2-bounds-" + i, "bounds_" + i, invalidScripts[i], new JsonObject(),
                    new V2MockBridge(), SkillRecord.SkillRunConfig.defaults(), 30
            );
            var res = runToCompletion(session, 20);
            assertEquals(LuaSandboxEngine.SessionStatus.FAILED, res.status(),
                    "Expected script #" + i + " to fail validation: " + invalidScripts[i]);
            assertEquals("lua_runtime_error", res.failureDiagnostics().errorCode());
        }
    }

    @Test
    void modApiHostBindingsValidateAndRecordStepTrace() throws Exception {
        assertEquals(30, LuaStaticValidator.ALLOWED_HOST_METHODS.size());
        assertTrue(LuaStaticValidator.ALLOWED_HOST_METHODS.contains("inspect_block_api"));
        assertTrue(LuaStaticValidator.ALLOWED_HOST_METHODS.contains("invoke_block_api"));
        assertTrue(LuaStaticValidator.ALLOWED_HOST_METHODS.contains("spatial_summary"));

        String lua = """
                function run(params)
                    local info = host.inspect_block_api(10, 64, 20, { include_menu = true })
                    local needs = host.invoke_block_api(10, 64, 20, "setActive", { true })
                    local okCall = host.invoke_block_api(10, 64, 20, "setActive", { true }, { approval_id = "ma1" })
                    return {
                        ok = info.ok and (not needs.ok) and needs.requires_approval and okCall.ok,
                        method_count = info.method_count,
                        approval_id = needs.approval_id,
                        synced = okCall.synced
                    }
                end
                """;
        var validation = LuaStaticValidator.validate(lua, "mod_api_test");
        assertTrue(validation.ok(), () -> "Validation failed: " + validation.errors());

        V2MockBridge bridge = new V2MockBridge();
        var session = LuaSandboxEngine.createSession(
                "m26-lua", "mod_api_test", lua, new JsonObject(),
                bridge, SkillRecord.SkillRunConfig.defaults(), 50
        );
        var res = runToCompletion(session, 20);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertEquals(Boolean.TRUE, res.returnValue().get("ok"));
        assertEquals(2, res.returnValue().get("method_count"));
        assertEquals("ma1", res.returnValue().get("approval_id"));
        assertEquals(Boolean.TRUE, res.returnValue().get("synced"));

        List<Map<String, Object>> trace = session.stepTrace().toResponseList();
        assertEquals(3, trace.size());
        assertEquals("host.inspect_block_api", trace.get(0).get("call"));
        assertEquals("host.invoke_block_api", trace.get(1).get("call"));
        assertEquals("host.invoke_block_api", trace.get(2).get("call"));
    }

    @Test
    void defaultSkillHostBridgeMethodsFailGracefullyWithoutBreakingV1Doubles() throws Exception {
        SkillHostBridge v1Only = new V1OnlyMinimalBridge();
        String lua = """
                function run(params)
                    local i = host.inspect_block(0, 64, 0)
                    local c = host.click_menu_button(0, 64, 0, 0)
                    local s = host.select_slot(0)
                    local d = host.drop_item({ item_id = "minecraft:dirt" })
                    local r = host.knowledge_recipe("minecraft:furnace")
                    local p = host.place_block({ item_id = "minecraft:dirt", x = 0, y = 64, z = 0 })
                    local m = host.mine_block({ x = 0, y = 64, z = 0 })
                    local x = host.interact_block({ x = 0, y = 64, z = 0 })
                    local u = host.use_item()
                    local b = host.build_blueprint({ blueprint_id = "test", origin = { x = 0, y = 64, z = 0 } })
                    local ss = host.spatial_summary()
                    return {
                        ok = (not i.ok) and (not c.ok) and (not s.ok) and (not d.ok) and (not r.ok)
                            and (not p.ok) and (not m.ok) and (not x.ok) and (not u.ok) and (not b.ok)
                            and (not ss.ok)
                    }
                end
                """;
        var session = LuaSandboxEngine.createSession(
                "v2-default", "default_v2", lua, new JsonObject(),
                v1Only, SkillRecord.SkillRunConfig.defaults(), 50
        );
        var res = runToCompletion(session, 30);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertEquals(Boolean.TRUE, res.returnValue().get("ok"));
    }

    @Test
    void hostErrorsAndContainerInspectNormalizationCarryActionableHints() throws Exception {
        Map<String, Object> normalized = LuaSandboxEngine.normalizeInspectResult(
                Map.of("ok", false, "code", "not_a_container", "message", "no menu or handler"),
                1, 64, 2
        );
        String inspectHint = String.valueOf(normalized.get("hint"));
        assertTrue(inspectHint.contains("host.inspect_block_api"), "Got: " + inspectHint);
        assertTrue(inspectHint.contains("dedicated mod adapter"), "Got: " + inspectHint);

        String lua = """
                function run(params)
                    local p = host.place_block({ item_id = "minecraft:stone", x = 0, y = 64, z = 0 })
                    return { ok = not p.ok, error = p.error, hint = p.hint }
                end
                """;
        var session = LuaSandboxEngine.createSession(
                "v2-hint", "hint_v2", lua, new JsonObject(),
                new V1OnlyMinimalBridge(), SkillRecord.SkillRunConfig.defaults(), 50
        );
        var res = runToCompletion(session, 30);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertEquals(Boolean.TRUE, res.returnValue().get("ok"));
        assertEquals("place_block_unavailable", res.returnValue().get("error"));
        String hint = String.valueOf(res.returnValue().get("hint"));
        assertTrue(hint.contains("/skills/host_api"), "Got: " + hint);
        assertTrue(hint.contains("dedicated mod adapter is only needed"), "Got: " + hint);
    }

    @Test
    void directBlueprintPolicyMatchesSpecThresholdRules() {
        assertTrue(SkillHostBridge.allowDirectBlueprint(12, 64, false, true, false));
        assertTrue(SkillHostBridge.allowDirectBlueprint(64, 64, false, true, false));
        assertFalse(SkillHostBridge.allowDirectBlueprint(65, 64, false, true, false));
        assertTrue(SkillHostBridge.allowDirectBlueprint(120, 64, true, true, false));
        assertTrue(SkillHostBridge.allowDirectBlueprint(120, 64, false, true, true));
        assertTrue(SkillHostBridge.allowDirectBlueprint(120, 64, false, false, false));
        assertFalse(SkillHostBridge.allowDirectBlueprint(1, 0, false, true, false));
    }

    @Test
    void endToEndMultiblockWrenchingInspectAndLargeBlueprintConfirmationBenchmark() throws Exception {
        String lua = """
                function run(params)
                    -- 1. Dynamic recipe lookup
                    local rec = host.knowledge_recipe("immersiveengineering:blastbrick")
                    if not rec.ok or rec.count < 1 then
                        return { ok = false, summary = "recipe missing" }
                    end

                    -- 2. Build small inline multiblock (<= 64 blocks) directly
                    local small = host.build_blueprint({
                        inline_blueprint = {
                            name = "mini_blast_furnace",
                            primitives = {
                                { type = "box", from = { 0, 0, 0 }, to = { 2, 2, 2 }, block = "minecraft:bricks" }
                            }
                        },
                        origin = { x = 10, y = 64, z = 10 }
                    })
                    if not small.ok then
                        return { ok = false, summary = "small build failed" }
                    end

                    -- 3. Large inline blueprint (> 64 blocks) triggers confirmation_required
                    local large = host.build_blueprint({
                        inline_blueprint = {
                            name = "huge_factory",
                            primitives = {
                                { type = "box", from = { 0, 0, 0 }, to = { 4, 4, 4 }, block = "minecraft:iron_block" }
                            }
                        },
                        origin = { x = 30, y = 64, z = 30 }
                    })
                    if large.ok or large.error ~= "confirmation_required" or not large.requires_confirmation then
                        return { ok = false, summary = "expected confirmation_required" }
                    end

                    -- 4. Select engineer hammer slot and wrench exact sub-block hit_offset while sneaking
                    local slot = host.select_slot(0)
                    local placed = host.place_block({ item_id = "minecraft:lever", x = 11, y = 65, z = 9, face = "north" })
                    local wrenched = host.interact_block({
                        x = 11, y = 65, z = 10,
                        face = "north", hand = "main", sneak = true,
                        hit_offset = { x = 0.5, y = 0.5, z = 0.1 }
                    })

                    -- 5. Inspect formed machine (default include_nbt=false) + use item + mine + drop
                    local inspected = host.inspect_block(11, 65, 10)
                    local used = host.use_item({ hand = "main", hold_ticks = 2 })
                    local mined = host.mine_block({ { x = 10, y = 64, z = 10 } }, { collect_drops = true })
                    local dropped = host.drop_item({ item_id = "minecraft:bricks", count = 1 })

                    return {
                        ok = slot.ok and placed.ok and wrenched.ok and inspected.ok and used.ok and mined.ok and dropped.ok,
                        summary = "multiblock_benchmark_passed",
                        small_blocks = small.placed_count,
                        large_preview_id = large.preview_id,
                        large_confirmation_id = large.confirmation_id,
                        inspected_nbt = inspected.include_nbt,
                        wrenched_sneak = wrenched.sneak,
                        wrenched_hit_z = wrenched.hit_z
                    }
                end
                """;
        V2MockBridge bridge = new V2MockBridge();
        bridge.directBlueprintLimit = 64;
        bridge.trustedMode = false;

        var session = LuaSandboxEngine.createSession(
                "v2-bench", "multiblock_bench", lua, new JsonObject(),
                bridge, SkillRecord.SkillRunConfig.defaults(), 200
        );

        int waitingTicks = 0;
        LuaSandboxEngine.TickStepResult last = null;
        for (int i = 0; i < 80; i++) {
            last = session.stepTick();
            if (last.status() == LuaSandboxEngine.SessionStatus.YIELDED_WAITING_ACTION) {
                waitingTicks++;
            } else if (session.isFinished()) {
                break;
            }
        }
        assertNotNull(last);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, last.status(),
                () -> "Diagnostics: " + (session.finalDiagnostics() != null ? session.finalDiagnostics().toResponseMap() : "none"));
        assertTrue(waitingTicks >= 5, "Expected yielding across place/interact/use_item/mine/build_blueprint, got " + waitingTicks);
        assertEquals(Boolean.TRUE, last.returnValue().get("ok"));
        assertEquals(27, last.returnValue().get("small_blocks"));
        assertEquals("prv-1", last.returnValue().get("large_preview_id"));
        assertEquals("cfm-1", last.returnValue().get("large_confirmation_id"));
        assertEquals(Boolean.FALSE, last.returnValue().get("inspected_nbt"));
        assertEquals(Boolean.TRUE, last.returnValue().get("wrenched_sneak"));
        assertEquals(0.1, ((Number) last.returnValue().get("wrenched_hit_z")).doubleValue(), 1e-6);
        assertEquals(10, session.stepTrace().totalSteps());
    }

    @Test
    void cancellingSkillDuringPendingHostV2OperationCancelsUnderlyingAction() throws Exception {
        String lua = """
                function run(params)
                    host.build_blueprint({
                        inline_blueprint = {
                            primitives = {
                                { type = "box", from = { 0, 0, 0 }, to = { 1, 1, 1 }, block = "minecraft:stone" }
                            }
                        },
                        origin = { x = 0, y = 64, z = 0 }
                    })
                    return { ok = true }
                end
                """;
        V2MockBridge bridge = new V2MockBridge();
        bridge.buildTicks = 40;
        var session = LuaSandboxEngine.createSession(
                "v2-cancel", "cancel_build", lua, new JsonObject(),
                bridge, SkillRecord.SkillRunConfig.defaults(), 100
        );
        var first = session.stepTick();
        assertEquals(LuaSandboxEngine.SessionStatus.YIELDED_WAITING_ACTION, first.status());
        session.cancel();
        assertTrue(session.isFinished());
        assertEquals(LuaSandboxEngine.SessionStatus.CANCELLED, session.status());
        assertTrue(bridge.lastOpCancelled.get());
    }

    private static LuaSandboxEngine.TickStepResult runToCompletion(
            LuaSandboxEngine.SkillExecutionSession session,
            int maxSteps
    ) {
        LuaSandboxEngine.TickStepResult last = null;
        for (int i = 0; i < maxSteps; i++) {
            last = session.stepTick();
            if (session.isFinished()) {
                return last;
            }
        }
        assertNotNull(last);
        return last;
    }

    @Test
    void dropItemForwardsTargetBlockAndValidatesPickupDelay() throws Exception {
        V2MockBridge bridge = new V2MockBridge();
        String script = """
                function run()
                    local a = host.drop_item({
                        item_id = "ae2:certus_quartz_crystal",
                        count = 1,
                        block = { x = 10, y = 63, z = -4 },
                        pickup_delay_ticks = 200
                    })
                    local b = host.drop_item({
                        item_id = "minecraft:redstone",
                        count = 2,
                        target = { x = 1.5, y = 64.25, z = 2.5 }
                    })
                    return { ok = a.ok and b.ok, delay_a = a.pickup_delay_ticks, has_target_b = b.target ~= nil }
                end
                """;
        var session = LuaSandboxEngine.createSession(
                "drop-target-run", "drop_target", script, new JsonObject(),
                bridge, SkillRecord.SkillRunConfig.defaults(), 30
        );
        var res = runToCompletion(session, 20);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertEquals(2, bridge.recordedDrops.size());

        SkillHostBridge.DropSpec first = bridge.recordedDrops.get(0);
        assertEquals(10, first.block().x());
        assertEquals(63, first.block().y());
        assertEquals(-4, first.block().z());
        assertEquals(200, first.pickupDelayTicks());

        SkillHostBridge.DropSpec second = bridge.recordedDrops.get(1);
        assertEquals(1.5, second.target().x(), 1e-9);
        assertEquals(64.25, second.target().y(), 1e-9);
        assertEquals(2.5, second.target().z(), 1e-9);
        assertNull(second.pickupDelayTicks());

        assertEquals(200, ((Number) res.returnValue().get("delay_a")).intValue());
        assertEquals(Boolean.TRUE, res.returnValue().get("has_target_b"));

        // Reject out-of-range pickup_delay_ticks in Lua
        var badLow = LuaSandboxEngine.createSession(
                "drop-delay-low", "drop_delay_low",
                "function run() host.drop_item({ item_id = 'minecraft:dirt', pickup_delay_ticks = -1 }); return { ok = true } end",
                new JsonObject(), new V2MockBridge(), SkillRecord.SkillRunConfig.defaults(), 30
        );
        assertEquals(LuaSandboxEngine.SessionStatus.FAILED, runToCompletion(badLow, 20).status());

        var badHigh = LuaSandboxEngine.createSession(
                "drop-delay-high", "drop_delay_high",
                "function run() host.drop_item({ item_id = 'minecraft:dirt', pickup_delay_ticks = 1201 }); return { ok = true } end",
                new JsonObject(), new V2MockBridge(), SkillRecord.SkillRunConfig.defaults(), 30
        );
        assertEquals(LuaSandboxEngine.SessionStatus.FAILED, runToCompletion(badHigh, 20).status());
    }

    private static final class V2MockBridge implements SkillHostBridge {
        int directBlueprintLimit = 64;
        boolean trustedMode = false;
        int buildTicks = 2;
        final AtomicBoolean lastOpCancelled = new AtomicBoolean(false);

        @Override
        public void log(String level, String message) {
        }

        @Override
        public boolean chat(String message) {
            return true;
        }

        @Override
        public int inventoryCount(String itemId) {
            return 64;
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
            return Map.of("ok", false, "error", "not_container");
        }

        @Override
        public Map<String, Object> adapterCall(String adapterId, String action, Map<String, Object> params) {
            return Map.of("ok", false, "error", "unsupported");
        }

        @Override
        public JsonElement stateGet(String skillId, String key) {
            return null;
        }

        @Override
        public void stateSet(String skillId, String key, JsonElement value) {
        }

        @Override
        public PendingHostOperation startMoveTo(double x, double y, double z) {
            return delayedOp(1, Map.of("ok", true));
        }

        @Override
        public PendingHostOperation startContainerTransfer(TransferSpec spec) {
            return delayedOp(1, Map.of("ok", true, "moved", 1));
        }

        @Override
        public PendingHostOperation startCraft(String itemId, int count) {
            return delayedOp(1, Map.of("ok", true, "crafted", count));
        }

        @Override
        public Map<String, Object> collectEnvironmentDiagnostics(Map<String, Object> lastInspectedContainer) {
            return Map.of();
        }

        @Override
        public Map<String, Object> inspectBlockApi(int x, int y, int z, String dimension, boolean includeMenu) {
            return Map.of("ok", true, "method_count", 2, "include_menu", includeMenu, "methods", List.of());
        }

        @Override
        public Map<String, Object> invokeBlockApi(
                int x, int y, int z, String method, List<Object> args,
                String hopPath, List<String> paramTypes, String target,
                String dimension, String approvalId, String confirmationId
        ) {
            if (approvalId == null || approvalId.isBlank()) {
                return Map.of("ok", false, "error", "approval_required", "requires_approval", true, "approval_id", "ma1");
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("method", method);
            out.put("synced", true);
            out.put("return_value", null);
            return out;
        }

        @Override
        public Map<String, Object> inspectBlock(int x, int y, int z, String dimension, boolean includeNbt, boolean includeContainerData) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("pos", Map.of("x", x, "y", y, "z", z));
            out.put("include_nbt", includeNbt);
            out.put("include_container_data", includeContainerData);
            out.put("block_state", Map.of("block_id", "immersiveengineering:blast_furnace"));
            out.put("capabilities_by_face", Map.of("north", Map.of("has_item", true)));
            if (includeNbt) {
                out.put("nbt", Map.of("BurnTime", 100));
            }
            return out;
        }

        @Override
        public Map<String, Object> clickMenuButton(int x, int y, int z, String dimension, int buttonId, String confirmationId) {
            return Map.of("ok", true, "button_id", buttonId, "confirmation_id", confirmationId != null ? confirmationId : "");
        }

        @Override
        public Map<String, Object> selectSlot(int slot) {
            return Map.of("ok", true, "slot", slot, "previous_slot", 0, "empty", false);
        }

        final List<DropSpec> recordedDrops = new ArrayList<>();

        @Override
        public Map<String, Object> dropItem(DropSpec spec) {
            recordedDrops.add(spec);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("ok", true);
            res.put("dropped_count", spec.count() != null ? spec.count() : 1);
            if (spec.pickupDelayTicks() != null) {
                res.put("pickup_delay_ticks", spec.pickupDelayTicks());
            }
            if (spec.target() != null) {
                res.put("target", spec.target().toMap());
            }
            return res;
        }

        @Override
        public Map<String, Object> equip(EquipSpec spec) {
            return Map.of("ok", true, "status", "equipped", "equipped", List.of());
        }

        @Override
        public Map<String, Object> unequip(UnequipSpec spec) {
            return Map.of("ok", true, "status", "unequipped", "slot", spec.slot(), "drop", spec.drop(), "unequipped", List.of());
        }

        @Override
        public Map<String, Object> knowledgeRecipe(String itemId, String recipeType, int limit) {
            return Map.of(
                    "ok", true,
                    "indexed", true,
                    "count", 1,
                    "limit", limit,
                    "recipes", List.of(Map.of("output", itemId, "type", recipeType != null ? recipeType : "minecraft:crafting"))
            );
        }

        @Override
        public PendingHostOperation startPlaceBlock(PlaceSpec spec) {
            return delayedOp(1, Map.of("ok", true, "block_id", spec.itemId()));
        }

        @Override
        public PendingHostOperation startMineBlock(MineSpec spec) {
            List<Map<String, Object>> mined = new ArrayList<>();
            for (BlockPos3 p : spec.targets()) {
                mined.add(p.toMap());
            }
            return delayedOp(2, Map.of("ok", true, "mined_blocks", mined));
        }

        @Override
        public PendingHostOperation startInteractBlock(InteractSpec spec) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("ok", true);
            res.put("sneak", spec.sneak());
            res.put("face", spec.face());
            res.put("hit_z", spec.hitOffset() != null ? spec.hitOffset().z() : 0.5);
            return delayedOp(1, res);
        }

        @Override
        public PendingHostOperation startUseItem(UseItemSpec spec) {
            return delayedOp(Math.max(1, spec.holdTicks()), Map.of("ok", true, "hand", spec.hand(), "elapsed_ticks", spec.holdTicks()));
        }

        @Override
        public PendingHostOperation startBuildBlueprint(BuildBlueprintSpec spec) {
            int blocks = estimateBoxBlocks(spec.inlineBlueprint());
            boolean allowed = SkillHostBridge.allowDirectBlueprint(blocks, directBlueprintLimit, trustedMode, true, spec.confirmationId() != null);
            if (!allowed) {
                Map<String, Object> confirm = Map.of(
                        "ok", false,
                        "error", "confirmation_required",
                        "requires_confirmation", true,
                        "preview_id", "prv-1",
                        "confirmation_id", "cfm-1",
                        "total_blocks", blocks,
                        "direct_limit", directBlueprintLimit
                );
                return new PendingHostOperation() {
                    @Override
                    public Map<String, Object> tryCompleteImmediately() {
                        return confirm;
                    }

                    @Override
                    public OperationTickResult tick() {
                        return OperationTickResult.completed(confirm);
                    }
                };
            }
            return delayedOp(buildTicks, Map.of("ok", true, "placed_count", blocks));
        }

        private int estimateBoxBlocks(JsonObject inline) {
            if (inline == null || !inline.has("primitives")) {
                return 1;
            }
            var prim = inline.getAsJsonArray("primitives").get(0).getAsJsonObject();
            var from = prim.getAsJsonArray("from");
            var to = prim.getAsJsonArray("to");
            int dx = Math.abs(to.get(0).getAsInt() - from.get(0).getAsInt()) + 1;
            int dy = Math.abs(to.get(1).getAsInt() - from.get(1).getAsInt()) + 1;
            int dz = Math.abs(to.get(2).getAsInt() - from.get(2).getAsInt()) + 1;
            return dx * dy * dz;
        }

        private PendingHostOperation delayedOp(int ticks, Map<String, Object> result) {
            return new PendingHostOperation() {
                int remaining = ticks;

                @Override
                public OperationTickResult tick() {
                    remaining--;
                    return remaining <= 0 ? OperationTickResult.completed(result) : OperationTickResult.running();
                }

                @Override
                public void cancel() {
                    lastOpCancelled.set(true);
                }
            };
        }
    }

    private static final class V1OnlyMinimalBridge implements SkillHostBridge {
        @Override
        public void log(String level, String message) {
        }

        @Override
        public boolean chat(String message) {
            return false;
        }

        @Override
        public int inventoryCount(String itemId) {
            return 0;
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
            return Map.of("ok", false);
        }

        @Override
        public Map<String, Object> adapterCall(String adapterId, String action, Map<String, Object> params) {
            return Map.of("ok", false);
        }

        @Override
        public JsonElement stateGet(String skillId, String key) {
            return null;
        }

        @Override
        public void stateSet(String skillId, String key, JsonElement value) {
        }

        @Override
        public PendingHostOperation startMoveTo(double x, double y, double z) {
            return () -> OperationTickResult.completed(Map.of("ok", false));
        }

        @Override
        public PendingHostOperation startContainerTransfer(TransferSpec spec) {
            return () -> OperationTickResult.completed(Map.of("ok", false, "moved", 0));
        }

        @Override
        public PendingHostOperation startCraft(String itemId, int count) {
            return () -> OperationTickResult.completed(Map.of("ok", false, "crafted", 0));
        }

        @Override
        public Map<String, Object> collectEnvironmentDiagnostics(Map<String, Object> lastInspectedContainer) {
            return Map.of();
        }
    }
}
