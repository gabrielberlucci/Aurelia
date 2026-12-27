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
import static org.junit.jupiter.api.Assertions.assertTrue;

class LuaSandboxEngineTest {

    @Test
    void stripsDangerousGlobalsAndProtectsHostProxy() throws Exception {
        String lua = """
                function run(params)
                    local stripped = {
                        os = os, io = io, package = package, require = require,
                        dofile = dofile, loadfile = loadfile, load = load, loadstring = loadstring,
                        debug = debug, collectgarbage = collectgarbage, luajava = luajava,
                        setfenv = setfenv, getfenv = getfenv, string_dump = string.dump
                    }
                    for k, v in pairs(stripped) do
                        if v ~= nil then
                            return { ok = false, summary = "leak: " .. k }
                        end
                    end
                    local write_ok = pcall(function() host.log = function() end end)
                    local unknown_ok = pcall(function() return host.nonexistent end)
                    return {
                        ok = (not write_ok) and (not unknown_ok),
                        summary = "sandbox_verified",
                        write_ok = write_ok,
                        unknown_ok = unknown_ok,
                        empty_list = host.empty_array(),
                        errors = {}
                    }
                end
                """;
        StubHostBridge bridge = new StubHostBridge();
        var session = LuaSandboxEngine.createSession(
                "run-sandbox", "sandbox_check", lua, new JsonObject(), bridge,
                SkillRecord.SkillRunConfig.defaults(), 100
        );
        var res = runToCompletion(session, 50);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertEquals(Boolean.TRUE, res.returnValue().get("ok"));
        assertEquals(Boolean.FALSE, res.returnValue().get("write_ok"));
        assertEquals(Boolean.FALSE, res.returnValue().get("unknown_ok"));
        // Both host.empty_array() and known list key 'errors' must convert to List ([]) not Map ({})
        assertTrue(res.returnValue().get("empty_list") instanceof List<?>);
        assertTrue(res.returnValue().get("errors") instanceof List<?>);
    }

    @Test
    void infiniteLoopTickSlicesCleanlyAndTerminatesOnInstructionBudgetEvenInsidePcall() throws Exception {
        String lua = """
                function run(params)
                    pcall(function()
                        while true do
                            local a = 1 + 1
                        end
                    end)
                    return { ok = true, summary = "should never reach" }
                end
                """;
        SkillRecord.SkillRunConfig cfg = new SkillRecord.SkillRunConfig(2_000, 10_000L, 100, 50, 10);
        var session = LuaSandboxEngine.createSession("run-inf", "inf_loop", lua, new JsonObject(), new StubHostBridge(), cfg, 100);

        int yieldedTicks = 0;
        LuaSandboxEngine.TickStepResult last = null;
        for (int i = 0; i < 20; i++) {
            last = session.stepTick();
            if (last.status() == LuaSandboxEngine.SessionStatus.YIELDED_TICK_SLICE) {
                yieldedTicks++;
            } else {
                break;
            }
        }
        assertNotNull(last);
        assertTrue(yieldedTicks >= 3, "Expected multiple tick slices before budget exhaustion, got " + yieldedTicks);
        assertEquals(LuaSandboxEngine.SessionStatus.FAILED, last.status());
        assertEquals("instruction_budget_exceeded", last.failureDiagnostics().errorCode());
        assertTrue(last.failureDiagnostics().luaLine() >= 3 && last.failureDiagnostics().luaLine() <= 5);
        assertFalse(last.failureDiagnostics().sourceSnippet().isEmpty());
    }

    @Test
    void yieldsAcrossMultiTickHostActionsAndResumesWithResults() throws Exception {
        String lua = """
                function run(params)
                    local m = host.move_to(10, 64, 20)
                    if not m.ok then return { ok = false, summary = "move failed" } end
                    host.sleep_ticks(3)
                    local c = host.craft("minecraft:chest", 1)
                    if not c.ok then return { ok = false, summary = "craft failed" } end
                    host.state_set("runs", (host.state_get("runs") or 0) + 1)
                    return { ok = true, summary = "done", crafted = c.crafted, runs = host.state_get("runs") }
                end
                """;
        StubHostBridge bridge = new StubHostBridge();
        bridge.moveTicks = 3;
        bridge.craftTicks = 2;

        var session = LuaSandboxEngine.createSession(
                "run-async", "async_test", lua, new JsonObject(), bridge,
                SkillRecord.SkillRunConfig.defaults(), 100
        );

        int waitingTicks = 0;
        LuaSandboxEngine.TickStepResult res = null;
        for (int i = 0; i < 30; i++) {
            res = session.stepTick();
            if (res.status() == LuaSandboxEngine.SessionStatus.YIELDED_WAITING_ACTION) {
                waitingTicks++;
            } else if (session.isFinished()) {
                break;
            }
        }
        assertNotNull(res);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, res.status());
        assertTrue(waitingTicks >= 6, "Expected multi-tick yielding across move+sleep+craft, got " + waitingTicks);
        assertEquals(Boolean.TRUE, res.returnValue().get("ok"));
        assertEquals(1, res.returnValue().get("crafted"));
        assertEquals(1, res.returnValue().get("runs"));
        assertTrue(session.stepCount() >= 5);
    }

    @Test
    void capturesRichDiagnosticsOnRuntimeErrorAndAbort() throws Exception {
        String lua = """
                function run(params)
                    host.log("info", "starting")
                    local insp = host.container_inspect(1, 64, 2)
                    local x = nil
                    return { ok = true, len = x.missing_field }
                end
                """;
        StubHostBridge bridge = new StubHostBridge();
        var session = LuaSandboxEngine.createSession(
                "run-err", "err_skill", lua, new JsonObject(), bridge,
                SkillRecord.SkillRunConfig.defaults(), 100
        );
        var res = runToCompletion(session, 20);
        assertEquals(LuaSandboxEngine.SessionStatus.FAILED, res.status());
        SkillRecord.FailureDiagnostics diag = res.failureDiagnostics();
        assertNotNull(diag);
        assertEquals("lua_runtime_error", diag.errorCode());
        assertEquals(5, diag.luaLine());
        assertFalse(diag.sourceSnippet().isEmpty());
        assertTrue(diag.sourceSnippet().stream().anyMatch(row -> Integer.valueOf(5).equals(row.get("line")) && Boolean.TRUE.equals(row.get("current"))));
        assertEquals(2, diag.stepTrace().size());
        assertEquals("host.container_inspect", diag.stepTrace().get(1).get("call"));
        assertNotNull(diag.environmentDiagnostics().get("last_inspected_container"));

        // Verify host.abort cannot be swallowed by pcall
        String abortLua = """
                function run(params)
                    pcall(function()
                        host.abort("safety_stop")
                    end)
                    return { ok = true, summary = "unreachable" }
                end
                """;
        var abortSession = LuaSandboxEngine.createSession(
                "run-abort", "abort_skill", abortLua, new JsonObject(), bridge,
                SkillRecord.SkillRunConfig.defaults(), 100
        );
        var abortRes = runToCompletion(abortSession, 20);
        assertEquals(LuaSandboxEngine.SessionStatus.FAILED, abortRes.status());
        assertEquals("aborted", abortRes.failureDiagnostics().errorCode());
        assertEquals("safety_stop", abortRes.failureDiagnostics().errorMessage());
        assertEquals(3, abortRes.failureDiagnostics().luaLine());
    }

    @Test
    void cancelAbortsPendingAsyncOperationCleanly() throws Exception {
        String lua = """
                function run(params)
                    host.move_to(100, 64, 100)
                    return { ok = true, summary = "done" }
                end
                """;
        StubHostBridge bridge = new StubHostBridge();
        bridge.moveTicks = 50;
        var session = LuaSandboxEngine.createSession(
                "run-cancel", "cancel_skill", lua, new JsonObject(), bridge,
                SkillRecord.SkillRunConfig.defaults(), 100
        );
        var first = session.stepTick();
        assertEquals(LuaSandboxEngine.SessionStatus.YIELDED_WAITING_ACTION, first.status());
        session.cancel();
        assertTrue(session.isFinished());
        assertEquals(LuaSandboxEngine.SessionStatus.CANCELLED, session.status());
        assertTrue(bridge.lastMoveCancelled.get());
    }

    private static LuaSandboxEngine.TickStepResult runToCompletion(
            LuaSandboxEngine.SkillExecutionSession session,
            int maxSteps
    ) {
        LuaSandboxEngine.TickStepResult res = null;
        for (int i = 0; i < maxSteps; i++) {
            res = session.stepTick();
            if (session.isFinished()) {
                return res;
            }
        }
        return res;
    }

    static class StubHostBridge implements SkillHostBridge {
        int moveTicks = 1;
        int craftTicks = 1;
        final List<String> logs = new ArrayList<>();
        final List<String> chats = new ArrayList<>();
        final Map<String, JsonElement> state = new LinkedHashMap<>();
        final AtomicBoolean lastMoveCancelled = new AtomicBoolean(false);

        @Override
        public void log(String level, String message) {
            logs.add(level + ":" + message);
        }

        @Override
        public boolean chat(String message) {
            chats.add(message);
            return true;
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
            Map<String, Object> slot0 = new LinkedHashMap<>();
            slot0.put("index", 0);
            slot0.put("empty", true);
            slot0.put("item_id", null);
            slot0.put("count", 0);
            slot0.put("max_stack", 64);
            slot0.put("role", "general");
            slot0.put("may_place_mode", "unrestricted");
            slot0.put("may_place", List.of("*"));
            return Map.of(
                    "ok", true,
                    "container_type", "minecraft:chest",
                    "pos", Map.of("x", x, "y", y, "z", z),
                    "slots", List.of(slot0)
            );
        }

        @Override
        public Map<String, Object> adapterCall(String adapterId, String action, Map<String, Object> params) {
            return Map.of("ok", false, "error", "adapter_inactive");
        }

        @Override
        public JsonElement stateGet(String skillId, String key) {
            return state.get(skillId + ":" + key);
        }

        @Override
        public void stateSet(String skillId, String key, JsonElement value) {
            state.put(skillId + ":" + key, value);
        }

        @Override
        public PendingHostOperation startMoveTo(double x, double y, double z) {
            lastMoveCancelled.set(false);
            return new PendingHostOperation() {
                int remaining = moveTicks;

                @Override
                public OperationTickResult tick() {
                    remaining--;
                    if (remaining <= 0) {
                        return OperationTickResult.completed(Map.of("ok", true));
                    }
                    return OperationTickResult.running();
                }

                @Override
                public void cancel() {
                    lastMoveCancelled.set(true);
                }
            };
        }

        @Override
        public PendingHostOperation startContainerTransfer(TransferSpec spec) {
            return () -> OperationTickResult.completed(Map.of("ok", true, "moved", spec.maxCount()));
        }

        @Override
        public PendingHostOperation startCraft(String itemId, int count) {
            return new PendingHostOperation() {
                int remaining = craftTicks;

                @Override
                public OperationTickResult tick() {
                    remaining--;
                    if (remaining <= 0) {
                        return OperationTickResult.completed(Map.of("ok", true, "crafted", count));
                    }
                    return OperationTickResult.running();
                }
            };
        }

        @Override
        public Map<String, Object> collectEnvironmentDiagnostics(Map<String, Object> lastInspectedContainer) {
            Map<String, Object> diag = new LinkedHashMap<>();
            diag.put("companion", Map.of("health", 20.0, "food_level", 20));
            diag.put("last_inspected_container", lastInspectedContainer);
            return diag;
        }
    }
}
