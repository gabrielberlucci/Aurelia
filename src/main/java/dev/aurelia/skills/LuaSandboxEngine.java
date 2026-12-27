package dev.aurelia.skills;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaThread;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.UnwindThrowable;
import org.squiddev.cobalt.ValueFactory;
import org.squiddev.cobalt.Varargs;
import org.squiddev.cobalt.compiler.CompileException;
import org.squiddev.cobalt.compiler.LoadState;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.debug.DebugHelpers;
import org.squiddev.cobalt.debug.DebugHook;
import org.squiddev.cobalt.debug.DebugState;
import org.squiddev.cobalt.function.LuaClosure;
import org.squiddev.cobalt.function.ResumableVarArgFunction;
import org.squiddev.cobalt.function.VarArgFunction;
import org.squiddev.cobalt.interrupt.InterruptAction;
import org.squiddev.cobalt.lib.BaseLib;
import org.squiddev.cobalt.lib.MathLib;
import org.squiddev.cobalt.lib.StringLib;
import org.squiddev.cobalt.lib.TableLib;
import org.squiddev.cobalt.lib.Utf8Lib;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java Cobalt Lua 5.2 sandboxed skill execution engine with per-tick instruction slicing,
 * total instruction &amp; tick caps, yielding async host operations, Host API v1 bindings, and
 * structured error {@code step-trace} diagnostics.
 */
public final class LuaSandboxEngine {

    public static final int MIN_SLEEP_TICKS = 1;
    public static final int MAX_SLEEP_TICKS = 600;
    public static final int MAX_FIND_BLOCKS_RADIUS = 24;

    private static final String USER_CHUNK_NAME = "=skill";
    private static final String BOOTSTRAP_CHUNK_NAME = "=[aurelia_bootstrap]";
    private static final String BOOTSTRAP_SOURCE =
            "local __chunk, __params = ...; __chunk(); "
                    + "if type(run) ~= 'function' then error('missing_entry_point: global function run(params) not found', 0) end; "
                    + "return run(__params)";

    private static final List<String> STRIPPED_GLOBALS = List.of(
            "os", "io", "package", "require", "dofile", "loadfile",
            "load", "loadstring", "debug", "collectgarbage", "luajava",
            "setfenv", "getfenv", "coroutine"
    );

    private static final Pattern SKILL_LINE_PATTERN = Pattern.compile("skill:(\\d+):");

    private LuaSandboxEngine() {
    }

    /**
     * Starts a new sandboxed Lua execution session ready to be stepped via {@link SkillExecutionSession#stepTick()}.
     */
    public static SkillExecutionSession createSession(
            String runId,
            String skillId,
            String source,
            JsonObject params,
            SkillHostBridge bridge,
            SkillRecord.SkillRunConfig rawConfig,
            Integer maxTicksOverride
    ) throws CompileException, LuaError {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(bridge, "bridge");
        SkillRecord.SkillRunConfig config = (rawConfig != null ? rawConfig : SkillRecord.SkillRunConfig.defaults()).clamped();
        int effectiveMaxTicks = maxTicksOverride != null
                ? Math.clamp(maxTicksOverride, 20, 72_000)
                : config.defaultMaxTicks();
        String safeSkillId = (skillId == null || skillId.isBlank()) ? "inline" : skillId;
        return new SkillExecutionSession(runId, safeSkillId, source, params != null ? params : new JsonObject(), bridge, config, effectiveMaxTicks);
    }

    public enum SessionStatus {
        RUNNING,
        YIELDED_TICK_SLICE,
        YIELDED_WAITING_ACTION,
        COMPLETED,
        FAILED,
        CANCELLED
    }

    public record TickStepResult(
            SessionStatus status,
            Map<String, Object> returnValue,
            SkillRecord.FailureDiagnostics failureDiagnostics,
            int elapsedTicks,
            long totalInstructions
    ) {
    }

    /**
     * Stateful Cobalt coroutine session stepped once per server tick (or in tight test loops).
     */
    public static final class SkillExecutionSession {

        private final String runId;
        private final String skillId;
        private final String source;
        private final SkillHostBridge bridge;
        private final SkillRecord.SkillRunConfig config;
        private final int maxTicks;
        private final SkillStepTrace stepTrace;

        private final LuaState luaState;
        private final LuaThread coroutine;
        private final LuaClosure userChunk;
        private final LuaValue paramsLua;
        private final int hookStride;

        private boolean started = false;
        private boolean finished = false;
        private SessionStatus status = SessionStatus.RUNNING;
        private int elapsedTicks = 0;
        private long totalInstructions = 0;
        private int instructionsThisTick = 0;
        private int chatMessagesSent = 0;

        private boolean tickSliceExhausted = false;
        private boolean budgetExceeded = false;
        private String abortReason = null;
        private int abortLine = -1;

        private SkillHostBridge.PendingHostOperation pendingOperation = null;
        private PendingOpMeta pendingOpMeta = null;
        private Map<String, Object> lastInspectedContainer = null;

        private Map<String, Object> finalReturnValue = null;
        private SkillRecord.FailureDiagnostics finalDiagnostics = null;

        private SkillExecutionSession(
                String runId,
                String skillId,
                String source,
                JsonObject params,
                SkillHostBridge bridge,
                SkillRecord.SkillRunConfig config,
                int maxTicks
        ) throws CompileException, LuaError {
            this.runId = runId;
            this.skillId = skillId;
            this.source = source;
            this.bridge = bridge;
            this.config = config;
            this.maxTicks = maxTicks;
            this.stepTrace = new SkillStepTrace(config.maxTraceSteps());

            this.luaState = LuaState.builder()
                    .interruptHandler(() -> InterruptAction.SUSPEND)
                    .build();

            LuaTable globals = luaState.globals();
            installSandboxedGlobals(luaState, globals);
            globals.rawset("host", createReadOnlyHostProxy(luaState));

            this.userChunk = LoadState.load(
                    luaState,
                    new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)),
                    USER_CHUNK_NAME,
                    globals
            );
            LuaClosure bootstrap = LoadState.load(
                    luaState,
                    new ByteArrayInputStream(BOOTSTRAP_SOURCE.getBytes(StandardCharsets.UTF_8)),
                    BOOTSTRAP_CHUNK_NAME,
                    globals
            );

            this.paramsLua = LuaJsonCodec.jsonToLua(luaState, params);
            this.coroutine = new LuaThread(luaState, bootstrap);

            this.hookStride = (int) Math.max(1L, Math.min(500L, Math.min(config.instructionsPerTick(), config.maxTotalInstructions())));
            this.coroutine.getDebugState().setHook(new InstructionBudgetHook(), false, false, false, hookStride);
        }

        public String runId() {
            return runId;
        }

        public String skillId() {
            return skillId;
        }

        public SessionStatus status() {
            return status;
        }

        public int elapsedTicks() {
            return elapsedTicks;
        }

        public long totalInstructions() {
            return totalInstructions;
        }

        public int stepCount() {
            return stepTrace.totalSteps();
        }

        public SkillStepTrace stepTrace() {
            return stepTrace;
        }

        public boolean isFinished() {
            return finished;
        }

        public Map<String, Object> finalReturnValue() {
            return finalReturnValue;
        }

        public SkillRecord.FailureDiagnostics finalDiagnostics() {
            return finalDiagnostics;
        }

        /**
         * Cancels the session and any pending async host operation cleanly.
         */
        public void cancel() {
            if (finished) {
                return;
            }
            if (pendingOperation != null) {
                try {
                    pendingOperation.cancel();
                } catch (Throwable ignored) {
                }
                pendingOperation = null;
                pendingOpMeta = null;
            }
            finished = true;
            status = SessionStatus.CANCELLED;
        }

        /**
         * Advances the skill by one server tick (up to {@code instructionsPerTick} instructions or
         * one tick of a pending yielding host operation).
         */
        public TickStepResult stepTick() {
            if (finished) {
                return new TickStepResult(status, finalReturnValue, finalDiagnostics, elapsedTicks, totalInstructions);
            }

            elapsedTicks++;
            if (elapsedTicks > maxTicks) {
                cancelPendingOpQuietly();
                return failSession(
                        "timeout",
                        "Skill exceeded max_ticks limit (" + maxTicks + " ticks)",
                        currentLuaLine(coroutine),
                        safeTraceback(coroutine)
                );
            }

            Varargs resumeInput;
            if (pendingOperation != null) {
                SkillHostBridge.OperationTickResult opResult;
                try {
                    opResult = pendingOperation.tick();
                } catch (Throwable t) {
                    cancelPendingOpQuietly();
                    return failSession(
                            "internal_error",
                            "Host operation failed: " + t.getMessage(),
                            pendingOpMeta != null ? pendingOpMeta.luaLine() : currentLuaLine(coroutine),
                            safeTraceback(coroutine)
                    );
                }
                if (!opResult.done()) {
                    status = SessionStatus.YIELDED_WAITING_ACTION;
                    return new TickStepResult(status, null, null, elapsedTicks, totalInstructions);
                }

                Map<String, Object> completedMap = opResult.result();
                if (pendingOpMeta != null && pendingOpMeta.normalizeTransfer()) {
                    completedMap = normalizeTransferResult(completedMap, pendingOpMeta.requestedCount());
                }
                recordPendingCompletion(completedMap);
                pendingOperation = null;
                pendingOpMeta = null;

                resumeInput = completedMap != null && !completedMap.isEmpty()
                        ? LuaJsonCodec.javaToLua(luaState, completedMap)
                        : Constants.NIL;
            } else if (!started) {
                started = true;
                resumeInput = ValueFactory.varargsOf(userChunk, paramsLua);
            } else {
                resumeInput = Constants.NONE;
            }

            instructionsThisTick = 0;
            tickSliceExhausted = false;

            Varargs result;
            try {
                result = LuaThread.run(coroutine, resumeInput);
            } catch (LuaError e) {
                accountRemainderInstructions();
                int line = extractErrorLine(e, coroutine);
                String trace = safeTraceback(coroutine);
                String msg = e.getMessage() != null ? e.getMessage() : "Lua runtime error";
                String code = msg.startsWith("missing_entry_point:") ? "missing_entry_point" : "lua_runtime_error";
                return failSession(code, msg, line, trace);
            } catch (Throwable t) {
                accountRemainderInstructions();
                return failSession(
                        "internal_error",
                        t.getClass().getSimpleName() + ": " + (t.getMessage() != null ? t.getMessage() : "unexpected error"),
                        currentLuaLine(coroutine),
                        safeTraceback(coroutine)
                );
            }

            accountRemainderInstructions();

            if (abortReason != null) {
                cancelPendingOpQuietly();
                return failSession(
                        "aborted",
                        abortReason,
                        abortLine > 0 ? abortLine : currentLuaLine(coroutine),
                        safeTraceback(coroutine)
                );
            }

            if (budgetExceeded || totalInstructions >= config.maxTotalInstructions()) {
                cancelPendingOpQuietly();
                return failSession(
                        "instruction_budget_exceeded",
                        "Skill exceeded maxTotalInstructions budget (" + config.maxTotalInstructions() + ")",
                        currentLuaLine(coroutine),
                        safeTraceback(coroutine)
                );
            }

            LuaThread.Status threadStatus = coroutine.getStatus();
            if (threadStatus == LuaThread.Status.SUSPENDED) {
                if (pendingOperation != null) {
                    status = SessionStatus.YIELDED_WAITING_ACTION;
                } else {
                    status = SessionStatus.YIELDED_TICK_SLICE;
                }
                return new TickStepResult(status, null, null, elapsedTicks, totalInstructions);
            }

            // Coroutine finished (DEAD)
            return finishCompleted(result);
        }

        @SuppressWarnings("unchecked")
        private TickStepResult finishCompleted(Varargs result) {
            LuaValue first = result != null ? result.first() : Constants.NIL;
            if (first == null || first.isNil() || first.type() != Constants.TTABLE) {
                return failSession(
                        "invalid_return",
                        "run(params) must return a table { ok = bool, summary = string, ... } (got "
                                + (first == null ? "nil" : first.typeName()) + ")",
                        currentLuaLine(coroutine),
                        ""
                );
            }
            try {
                JsonElement json = LuaJsonCodec.luaToJson(luaState, first);
                if (!json.isJsonObject()) {
                    return failSession(
                            "invalid_return",
                            "run(params) must return a key-value table object, not an array",
                            currentLuaLine(coroutine),
                            ""
                    );
                }
                Map<String, Object> map = (Map<String, Object>) LuaJsonCodec.jsonElementToJava(json);
                if (!map.containsKey("ok")) {
                    map.put("ok", true);
                }
                this.finalReturnValue = map;
                this.finished = true;
                this.status = SessionStatus.COMPLETED;
                return new TickStepResult(status, map, null, elapsedTicks, totalInstructions);
            } catch (LuaError e) {
                return failSession("invalid_return", "Failed to serialize skill return value: " + e.getMessage(), 1, "");
            }
        }

        private TickStepResult failSession(String errorCode, String errorMessage, int luaLine, String stackTrace) {
            Map<String, Object> envDiag;
            try {
                envDiag = bridge.collectEnvironmentDiagnostics(lastInspectedContainer);
                if (envDiag == null) {
                    envDiag = Map.of();
                }
            } catch (Throwable t) {
                envDiag = Map.of("collector_error", t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
            }

            List<Map<String, Object>> snippet = SkillStepTrace.extractSourceSnippet(
                    source, luaLine, SkillStepTrace.DEFAULT_SNIPPET_RADIUS
            );
            this.finalDiagnostics = new SkillRecord.FailureDiagnostics(
                    errorCode,
                    errorMessage != null ? errorMessage : errorCode,
                    luaLine,
                    stackTrace != null ? stackTrace : "",
                    snippet,
                    stepTrace.toResponseList(),
                    envDiag
            );
            this.finished = true;
            this.status = SessionStatus.FAILED;
            return new TickStepResult(status, null, finalDiagnostics, elapsedTicks, totalInstructions);
        }

        private void cancelPendingOpQuietly() {
            if (pendingOperation != null) {
                try {
                    pendingOperation.cancel();
                } catch (Throwable ignored) {
                }
                pendingOperation = null;
                pendingOpMeta = null;
            }
        }

        private void accountRemainderInstructions() {
            DebugState ds = coroutine.getDebugState();
            if (ds != null && ds.hookCount > 0 && ds.hookPendingCount >= 0 && ds.hookPendingCount < ds.hookCount) {
                int remainder = ds.hookCount - ds.hookPendingCount;
                totalInstructions += remainder;
                ds.hookPendingCount = ds.hookCount;
            }
        }

        private void recordPendingCompletion(Map<String, Object> completedMap) {
            if (pendingOpMeta == null) {
                return;
            }
            int duration = Math.max(1, elapsedTicks - pendingOpMeta.startTick());
            boolean ok = completedMap == null || !Boolean.FALSE.equals(completedMap.get("ok"));
            String error = completedMap != null && completedMap.get("error") != null
                    ? String.valueOf(completedMap.get("error"))
                    : null;
            String summary = buildCallSummary(pendingOpMeta.call(), completedMap, pendingOpMeta.warning());
            stepTrace.record(
                    elapsedTicks,
                    pendingOpMeta.luaLine(),
                    pendingOpMeta.call(),
                    pendingOpMeta.args(),
                    ok,
                    duration,
                    summary,
                    error
            );
        }

        private void installSandboxedGlobals(LuaState state, LuaTable globals) throws LuaError {
            BaseLib.add(globals);
            TableLib.add(state, globals);
            StringLib.add(state, globals);
            MathLib.add(state, globals);
            Utf8Lib.add(state, globals);

            for (String stripped : STRIPPED_GLOBALS) {
                globals.rawset(stripped, Constants.NIL);
            }

            LuaValue stringVal = globals.rawget("string");
            if (stringVal instanceof LuaTable stringTable) {
                stringTable.rawset("dump", Constants.NIL);
            }

            if (state.stringMetatable != null) {
                state.stringMetatable.rawset("__metatable", ValueFactory.valueOf("protected"));
            }
        }

        private LuaTable createReadOnlyHostProxy(LuaState state) {
            LuaTable backing = new LuaTable();
            backing.rawset("log", new HostLogFn());
            backing.rawset("chat", new HostChatFn());
            backing.rawset("inventory_count", new HostInventoryCountFn());
            backing.rawset("storage_search", new HostStorageSearchFn());
            backing.rawset("find_blocks", new HostFindBlocksFn());
            backing.rawset("move_to", new HostMoveToFn());
            backing.rawset("container_inspect", new HostContainerInspectFn());
            backing.rawset("container_transfer", new HostContainerTransferFn());
            backing.rawset("craft", new HostCraftFn());
            backing.rawset("adapter_call", new HostAdapterCallFn());
            backing.rawset("sleep_ticks", new HostSleepTicksFn());
            backing.rawset("state_get", new HostStateGetFn());
            backing.rawset("state_set", new HostStateSetFn());
            backing.rawset("empty_array", new HostEmptyArrayFn());
            backing.rawset("abort", new HostAbortFn());

            LuaTable proxy = new LuaTable();
            LuaTable mt = new LuaTable();
            mt.rawset("__index", new VarArgFunction() {
                @Override
                public Varargs invoke(LuaState s, Varargs args) throws LuaError {
                    LuaValue key = args.arg(2);
                    LuaValue found = backing.rawget(key);
                    if (found.isNil()) {
                        throw new LuaError("unknown_host_method: host." + key + " is not in Host API v1");
                    }
                    return found;
                }
            });
            mt.rawset("__newindex", new VarArgFunction() {
                @Override
                public Varargs invoke(LuaState s, Varargs args) throws LuaError {
                    throw new LuaError("host table is read-only");
                }
            });
            mt.rawset("__metatable", ValueFactory.valueOf("protected"));
            proxy.setMetatable(state, mt);
            return proxy;
        }

        // --- Debug hook for per-tick and total instruction budgets ---

        private final class InstructionBudgetHook implements DebugHook {
            @Override
            public boolean inheritHook() {
                return true;
            }

            @Override
            public void onCount(LuaState state, DebugState ds, DebugFrame df) {
                instructionsThisTick += hookStride;
                totalInstructions += hookStride;
                if (totalInstructions >= config.maxTotalInstructions()) {
                    budgetExceeded = true;
                    state.interrupt();
                } else if (instructionsThisTick >= config.instructionsPerTick()) {
                    tickSliceExhausted = true;
                    state.interrupt();
                }
            }
        }

        // --- Host API v1 function implementations ---

        private final class HostLogFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                String level = args.arg(1).optString("info").trim().toLowerCase(Locale.ROOT);
                String msg = args.arg(2).optString("");
                int line = currentLuaLine(coroutine);
                bridge.log(level, msg);
                stepTrace.record(elapsedTicks, line, "host.log", Map.of("level", level, "msg", msg), true, 0, level + ": " + msg, null);
                return Constants.NIL;
            }
        }

        private final class HostChatFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                String msg = args.arg(1).checkString();
                int line = currentLuaLine(coroutine);
                if (chatMessagesSent >= config.maxChatMessagesPerRun()) {
                    stepTrace.record(
                            elapsedTicks, line, "host.chat", Map.of("msg", msg),
                            false, 0, "chat cap reached (" + config.maxChatMessagesPerRun() + ")", "chat_limit_exceeded"
                    );
                    return Constants.FALSE;
                }
                chatMessagesSent++;
                boolean sent = bridge.chat(msg);
                stepTrace.record(elapsedTicks, line, "host.chat", Map.of("msg", msg), sent, 0, sent ? "sent" : "suppressed", sent ? null : "chat_failed");
                return ValueFactory.valueOf(sent);
            }
        }

        private final class HostInventoryCountFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                String itemId = args.arg(1).checkString().trim();
                int line = currentLuaLine(coroutine);
                int count = Math.max(0, bridge.inventoryCount(itemId));
                stepTrace.record(elapsedTicks, line, "host.inventory_count", Map.of("item_id", itemId), true, 0, "count=" + count, null);
                return ValueFactory.valueOf(count);
            }
        }

        private final class HostStorageSearchFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                String query = args.arg(1).optString("").trim();
                int line = currentLuaLine(coroutine);
                List<Map<String, Object>> results = bridge.storageSearch(query);
                if (results == null) {
                    results = List.of();
                }
                stepTrace.record(elapsedTicks, line, "host.storage_search", Map.of("query", query), true, 0, "matches=" + results.size(), null);
                return LuaJsonCodec.javaToLua(state, results);
            }
        }

        private final class HostFindBlocksFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                String blockId = args.arg(1).checkString().trim();
                int rawRadius = args.arg(2).optInteger(16);
                int clampedRadius = Math.clamp(rawRadius, 1, MAX_FIND_BLOCKS_RADIUS);
                int line = currentLuaLine(coroutine);
                List<Map<String, Object>> found = bridge.findBlocks(blockId, clampedRadius);
                if (found == null) {
                    found = List.of();
                }
                stepTrace.record(
                        elapsedTicks, line, "host.find_blocks",
                        Map.of("block_id", blockId, "radius", clampedRadius),
                        true, 0, "found=" + found.size(), null
                );
                return LuaJsonCodec.javaToLua(state, found);
            }
        }

        private final class HostContainerInspectFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                int x = args.arg(1).checkInteger();
                int y = args.arg(2).checkInteger();
                int z = args.arg(3).checkInteger();
                List<String> probeItems = parseOptionalStringList(args.arg(4));
                int line = currentLuaLine(coroutine);

                Map<String, Object> raw = bridge.containerInspect(x, y, z, probeItems);
                Map<String, Object> normalized = normalizeInspectResult(raw, x, y, z);
                boolean ok = Boolean.TRUE.equals(normalized.get("ok"));
                if (ok) {
                    lastInspectedContainer = normalized;
                }
                int slotCount = normalized.get("slots") instanceof List<?> l ? l.size() : 0;
                String err = ok ? null : String.valueOf(normalized.getOrDefault("error", "inspect_failed"));
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("x", x);
                traceArgs.put("y", y);
                traceArgs.put("z", z);
                if (!probeItems.isEmpty()) {
                    traceArgs.put("probe_items", probeItems);
                }
                stepTrace.record(
                        elapsedTicks, line, "host.container_inspect", traceArgs,
                        ok, 0, ok ? ("slots=" + slotCount) : ("failed: " + err), err
                );
                return LuaJsonCodec.javaToLua(state, normalized);
            }
        }

        private final class HostAdapterCallFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                String adapterId = args.arg(1).checkString().trim();
                String action = args.arg(2).checkString().trim();
                Map<String, Object> params = parseOptionalObjectMap(state, args.arg(3));
                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.adapterCall(adapterId, action, params);
                if (result == null) {
                    result = Map.of("ok", false, "error", "adapter_null_response");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", result.getOrDefault("code", "adapter_error")));
                stepTrace.record(
                        elapsedTicks, line, "host.adapter_call",
                        Map.of("adapter_id", adapterId, "action", action),
                        ok, 0, ok ? "ok" : ("failed: " + err), err
                );
                return LuaJsonCodec.javaToLua(state, result);
            }
        }

        private final class HostStateGetFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                String key = args.arg(1).checkString().trim();
                int line = currentLuaLine(coroutine);
                JsonElement val = bridge.stateGet(skillId, key);
                stepTrace.record(
                        elapsedTicks, line, "host.state_get",
                        Map.of("key", key), true, 0,
                        (val == null || val.isJsonNull()) ? "nil" : "hit", null
                );
                return LuaJsonCodec.jsonToLua(state, val);
            }
        }

        private final class HostStateSetFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                String key = args.arg(1).checkString().trim();
                JsonElement val = LuaJsonCodec.luaToJson(state, args.arg(2));
                int line = currentLuaLine(coroutine);
                bridge.stateSet(skillId, key, val);
                stepTrace.record(elapsedTicks, line, "host.state_set", Map.of("key", key), true, 0, "saved", null);
                return Constants.NIL;
            }
        }

        private final class HostEmptyArrayFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) {
                return LuaJsonCodec.createEmptyArray(state);
            }
        }

        private final class HostAbortFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                String reason = args.arg(1).optString("Skill aborted");
                int line = currentLuaLine(coroutine);
                abortReason = reason;
                abortLine = line;
                stepTrace.record(elapsedTicks, line, "host.abort", Map.of("reason", reason), false, 0, "aborted: " + reason, reason);
                return LuaThread.yield(state, ValueFactory.varargsOf(ValueFactory.valueOf("__aurelia_abort__")));
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return Constants.NIL;
            }
        }

        private final class HostMoveToFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                double x = args.arg(1).checkDouble();
                double y = args.arg(2).checkDouble();
                double z = args.arg(3).checkDouble();
                int line = currentLuaLine(coroutine);
                Map<String, Object> traceArgs = Map.of("x", x, "y", y, "z", z);

                SkillHostBridge.PendingHostOperation op = bridge.startMoveTo(x, y, z);
                Map<String, Object> immediate = op != null ? op.tryCompleteImmediately() : Map.of("ok", false, "error", "move_unavailable");
                if (immediate != null) {
                    boolean ok = Boolean.TRUE.equals(immediate.get("ok"));
                    String err = ok ? null : String.valueOf(immediate.getOrDefault("error", "move_failed"));
                    stepTrace.record(elapsedTicks, line, "host.move_to", traceArgs, ok, 0, ok ? "arrived" : ("failed: " + err), err);
                    return LuaJsonCodec.javaToLua(state, immediate);
                }

                pendingOperation = op;
                pendingOpMeta = new PendingOpMeta("host.move_to", line, traceArgs, elapsedTicks, false, 0, null);
                return LuaThread.yield(state, ValueFactory.varargsOf(ValueFactory.valueOf("__aurelia_async__")));
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return value;
            }
        }

        private final class HostContainerTransferFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                SkillHostBridge.TransferEndpoint fromPos = parseTransferEndpoint(args.arg(1), "from_pos");
                SkillHostBridge.TransferEndpoint toPos = parseTransferEndpoint(args.arg(2), "to_pos");
                LuaValue filterVal = args.arg(3);
                int maxCount = Math.max(1, args.arg(4).optInteger(64));
                int line = currentLuaLine(coroutine);

                String itemId = null;
                Integer fromSlot = null;
                Integer toSlot = null;
                String warning = null;

                if (filterVal != null && !filterVal.isNil()) {
                    LuaTable filter = filterVal.checkTable();
                    LuaValue itemVal = filter.rawget("item_id");
                    if (!itemVal.isNil()) {
                        itemId = itemVal.checkString().trim();
                    }
                    LuaValue fromSlotVal = filter.rawget("from_slot");
                    if (!fromSlotVal.isNil()) {
                        fromSlot = fromSlotVal.checkInteger();
                    }
                    LuaValue toSlotVal = filter.rawget("to_slot");
                    if (!toSlotVal.isNil()) {
                        toSlot = toSlotVal.checkInteger();
                    }
                    LuaValue legacySlotVal = filter.rawget("slot_index");
                    if (!legacySlotVal.isNil() && fromSlot == null && toSlot == null) {
                        int legacySlot = legacySlotVal.checkInteger();
                        if (fromPos.isInventory() && !toPos.isInventory()) {
                            toSlot = legacySlot;
                            warning = "deprecated slot_index mapped to to_slot";
                        } else if (!fromPos.isInventory() && toPos.isInventory()) {
                            fromSlot = legacySlot;
                            warning = "deprecated slot_index mapped to from_slot";
                        } else {
                            Map<String, Object> ambiguous = new LinkedHashMap<>();
                            ambiguous.put("ok", false);
                            ambiguous.put("moved", 0);
                            ambiguous.put("requested", maxCount);
                            ambiguous.put("partial", false);
                            ambiguous.put("error", "ambiguous_slot_index");
                            ambiguous.put("reason", "Specify explicit from_slot and/or to_slot when transferring between two containers");
                            stepTrace.record(
                                    elapsedTicks, line, "host.container_transfer",
                                    Map.of("from", fromPos.toCompactObject(), "to", toPos.toCompactObject(), "slot_index", legacySlot, "max_count", maxCount),
                                    false, 0, "ambiguous_slot_index", "ambiguous_slot_index"
                            );
                            return LuaJsonCodec.javaToLua(state, ambiguous);
                        }
                    }
                }

                if (fromPos.isInventory() && toPos.isInventory()) {
                    Map<String, Object> invalid = Map.of(
                            "ok", false,
                            "moved", 0,
                            "requested", maxCount,
                            "partial", false,
                            "error", "invalid_endpoints",
                            "reason", "from_pos and to_pos cannot both be 'inventory'"
                    );
                    stepTrace.record(elapsedTicks, line, "host.container_transfer", Map.of("from", "inventory", "to", "inventory"), false, 0, "invalid_endpoints", "invalid_endpoints");
                    return LuaJsonCodec.javaToLua(state, invalid);
                }

                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("from", fromPos.toCompactObject());
                traceArgs.put("to", toPos.toCompactObject());
                if (itemId != null) {
                    traceArgs.put("item_id", itemId);
                }
                if (fromSlot != null) {
                    traceArgs.put("from_slot", fromSlot);
                }
                if (toSlot != null) {
                    traceArgs.put("to_slot", toSlot);
                }
                traceArgs.put("max_count", maxCount);

                SkillHostBridge.TransferSpec spec = new SkillHostBridge.TransferSpec(fromPos, toPos, itemId, fromSlot, toSlot, maxCount);
                SkillHostBridge.PendingHostOperation op = bridge.startContainerTransfer(spec);
                Map<String, Object> immediate = op != null ? op.tryCompleteImmediately() : Map.of("ok", false, "moved", 0, "error", "transfer_unavailable");
                if (immediate != null) {
                    Map<String, Object> normalized = normalizeTransferResult(immediate, maxCount);
                    boolean ok = Boolean.TRUE.equals(normalized.get("ok"));
                    String err = ok ? null : String.valueOf(normalized.getOrDefault("error", "transfer_failed"));
                    String summary = buildCallSummary("host.container_transfer", normalized, warning);
                    stepTrace.record(elapsedTicks, line, "host.container_transfer", traceArgs, ok, 0, summary, err);
                    return LuaJsonCodec.javaToLua(state, normalized);
                }

                pendingOperation = op;
                pendingOpMeta = new PendingOpMeta("host.container_transfer", line, traceArgs, elapsedTicks, true, maxCount, warning);
                return LuaThread.yield(state, ValueFactory.varargsOf(ValueFactory.valueOf("__aurelia_async__")));
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return value;
            }
        }

        private final class HostCraftFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                String itemId = args.arg(1).checkString().trim();
                int count = Math.max(1, args.arg(2).optInteger(1));
                int line = currentLuaLine(coroutine);
                Map<String, Object> traceArgs = Map.of("item_id", itemId, "count", count);

                SkillHostBridge.PendingHostOperation op = bridge.startCraft(itemId, count);
                Map<String, Object> immediate = op != null ? op.tryCompleteImmediately() : Map.of("ok", false, "crafted", 0, "error", "craft_unavailable");
                if (immediate != null) {
                    boolean ok = Boolean.TRUE.equals(immediate.get("ok"));
                    String err = ok ? null : String.valueOf(immediate.getOrDefault("error", "craft_failed"));
                    stepTrace.record(elapsedTicks, line, "host.craft", traceArgs, ok, 0, buildCallSummary("host.craft", immediate, null), err);
                    return LuaJsonCodec.javaToLua(state, immediate);
                }

                pendingOperation = op;
                pendingOpMeta = new PendingOpMeta("host.craft", line, traceArgs, elapsedTicks, false, 0, null);
                return LuaThread.yield(state, ValueFactory.varargsOf(ValueFactory.valueOf("__aurelia_async__")));
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return value;
            }
        }

        private final class HostSleepTicksFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                int requested = args.arg(1).checkInteger();
                int clamped = Math.clamp(requested, MIN_SLEEP_TICKS, MAX_SLEEP_TICKS);
                int line = currentLuaLine(coroutine);
                Map<String, Object> traceArgs = Map.of("ticks", clamped);

                pendingOperation = new SleepTicksOperation(clamped);
                pendingOpMeta = new PendingOpMeta("host.sleep_ticks", line, traceArgs, elapsedTicks, false, 0, null);
                return LuaThread.yield(state, ValueFactory.varargsOf(ValueFactory.valueOf("__aurelia_async__")));
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return Constants.NIL;
            }
        }

        private record PendingOpMeta(
                String call,
                int luaLine,
                Map<String, Object> args,
                int startTick,
                boolean normalizeTransfer,
                int requestedCount,
                String warning
        ) {
        }

        private static final class SleepTicksOperation implements SkillHostBridge.PendingHostOperation {
            private int remaining;

            SleepTicksOperation(int ticks) {
                this.remaining = Math.max(1, ticks);
            }

            @Override
            public SkillHostBridge.OperationTickResult tick() {
                remaining--;
                if (remaining <= 0) {
                    return SkillHostBridge.OperationTickResult.completed(Map.of());
                }
                return SkillHostBridge.OperationTickResult.running();
            }
        }
    }

    // --- Normalization & Parsing Helpers ---

    private static SkillHostBridge.TransferEndpoint parseTransferEndpoint(LuaValue val, String argName) throws LuaError {
        if (val == null || val.isNil()) {
            throw new LuaError(argName + " must be 'inventory' or { x, y, z }");
        }
        if (val.isString()) {
            String s = val.checkString().trim().toLowerCase(Locale.ROOT);
            if ("inventory".equals(s)) {
                return SkillHostBridge.TransferEndpoint.inventory();
            }
            throw new LuaError(argName + " string must be 'inventory' (got '" + s + "')");
        }
        if (val.type() == Constants.TTABLE) {
            LuaTable t = val.checkTable();
            int x = t.rawget("x").checkInteger();
            int y = t.rawget("y").checkInteger();
            int z = t.rawget("z").checkInteger();
            return SkillHostBridge.TransferEndpoint.block(x, y, z);
        }
        throw new LuaError(argName + " must be 'inventory' or { x, y, z }");
    }

    private static List<String> parseOptionalStringList(LuaValue val) throws LuaError {
        if (val == null || val.isNil()) {
            return List.of();
        }
        if (val.isString()) {
            return List.of(val.checkString().trim());
        }
        if (val.type() == Constants.TTABLE) {
            LuaTable t = val.checkTable();
            List<String> out = new ArrayList<>();
            int len = t.length();
            for (int i = 1; i <= len; i++) {
                LuaValue item = t.rawget(i);
                if (!item.isNil()) {
                    out.add(item.checkString().trim());
                }
            }
            return List.copyOf(out);
        }
        throw new LuaError("probe_items must be a string or list of strings");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseOptionalObjectMap(LuaState state, LuaValue val) throws LuaError {
        if (val == null || val.isNil()) {
            return Map.of();
        }
        Object converted = LuaJsonCodec.luaToJava(state, val);
        if (converted instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        throw new LuaError("params must be a table object");
    }

    /**
     * Enforces Phase 0 ambiguities #3 and #4 on every {@code host.container_inspect} response.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> normalizeInspectResult(Map<String, Object> raw, int x, int y, int z) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw == null) {
            out.put("ok", false);
            out.put("container_type", "unknown");
            out.put("pos", Map.of("x", x, "y", y, "z", z));
            out.put("slots", List.of());
            out.put("error", "inspect_failed");
            return out;
        }
        boolean ok = Boolean.TRUE.equals(raw.get("ok"));
        out.put("ok", ok);
        out.put("container_type", raw.getOrDefault("container_type", raw.getOrDefault("block_id", "unknown")));
        out.put("pos", raw.getOrDefault("pos", Map.of("x", x, "y", y, "z", z)));
        if (!ok) {
            out.put("slots", List.of());
            out.put("error", raw.getOrDefault("error", raw.getOrDefault("code", "inspect_failed")));
            if (raw.get("reason") != null || raw.get("message") != null) {
                out.put("reason", raw.getOrDefault("reason", raw.get("message")));
            }
            return out;
        }

        List<Map<String, Object>> normalizedSlots = new ArrayList<>();
        if (raw.get("slots") instanceof List<?> rawSlots) {
            for (int i = 0; i < rawSlots.size(); i++) {
                if (!(rawSlots.get(i) instanceof Map<?, ?> m)) {
                    continue;
                }
                Map<String, Object> sm = (Map<String, Object>) m;
                int index = sm.get("index") instanceof Number n ? n.intValue() : i;
                String itemId = sm.get("item_id") instanceof String s && !s.isBlank() && !"minecraft:air".equals(s) ? s : null;
                int count = sm.get("count") instanceof Number n ? Math.max(0, n.intValue()) : 0;
                boolean empty = itemId == null || count <= 0;
                if (empty) {
                    itemId = null;
                    count = 0;
                }
                int maxStack = sm.get("max_stack") instanceof Number n ? Math.max(1, n.intValue()) : 64;
                String role = sm.get("role") instanceof String s && !s.isBlank() ? s.toLowerCase(Locale.ROOT) : "general";

                List<String> mayPlace = new ArrayList<>();
                if (sm.get("may_place") instanceof List<?> mp) {
                    for (Object entry : mp) {
                        if (entry != null && !String.valueOf(entry).isBlank()) {
                            mayPlace.add(String.valueOf(entry));
                        }
                    }
                }
                String mayPlaceMode;
                if (sm.get("may_place_mode") instanceof String mode && !mode.isBlank()) {
                    mayPlaceMode = mode.toLowerCase(Locale.ROOT);
                } else if (mayPlace.contains("*")) {
                    mayPlaceMode = "unrestricted";
                } else if (!mayPlace.isEmpty()) {
                    mayPlaceMode = "allow_list";
                } else {
                    mayPlaceMode = "read_only";
                }
                if ("unrestricted".equals(mayPlaceMode) && mayPlace.isEmpty()) {
                    mayPlace = List.of("*");
                } else if ("read_only".equals(mayPlaceMode)) {
                    mayPlace = List.of();
                }

                Map<String, Object> slotOut = new LinkedHashMap<>();
                slotOut.put("index", index);
                slotOut.put("empty", empty);
                if (itemId != null) {
                    slotOut.put("item_id", itemId);
                }
                slotOut.put("count", count);
                slotOut.put("max_stack", maxStack);
                slotOut.put("role", role);
                slotOut.put("may_place_mode", mayPlaceMode);
                slotOut.put("may_place", List.copyOf(mayPlace));
                normalizedSlots.add(slotOut);
            }
        }
        out.put("slots", normalizedSlots);
        return out;
    }

    /**
     * Enforces Phase 0 ambiguities #2 and #5 on every {@code host.container_transfer} response.
     */
    static Map<String, Object> normalizeTransferResult(Map<String, Object> raw, int requestedCount) {
        Map<String, Object> out = new LinkedHashMap<>();
        int moved = 0;
        if (raw != null && raw.get("moved") instanceof Number n) {
            moved = Math.max(0, n.intValue());
        } else if (raw != null && raw.get("transferred_count") instanceof Number n) {
            moved = Math.max(0, n.intValue());
        }
        int requested = Math.max(1, requestedCount);
        boolean partial = moved > 0 && moved < requested;
        boolean ok = moved > 0;

        out.put("ok", ok);
        out.put("moved", moved);
        out.put("requested", requested);
        out.put("partial", partial);
        if (!ok) {
            Object err = raw != null ? raw.getOrDefault("error", raw.getOrDefault("code", "transfer_failed")) : "transfer_failed";
            out.put("error", err != null ? String.valueOf(err) : "transfer_failed");
            Object reason = raw != null ? raw.getOrDefault("reason", raw.get("message")) : "No items moved";
            if (reason != null) {
                out.put("reason", String.valueOf(reason));
            }
        } else if (partial && raw != null && raw.get("reason") != null) {
            out.put("reason", String.valueOf(raw.get("reason")));
        }
        return out;
    }

    private static String buildCallSummary(String call, Map<String, Object> result, String warning) {
        StringBuilder sb = new StringBuilder();
        if (result == null || result.isEmpty()) {
            sb.append("done");
        } else if ("host.container_transfer".equals(call)) {
            sb.append("moved=").append(result.getOrDefault("moved", 0))
                    .append("/").append(result.getOrDefault("requested", 0));
            if (Boolean.TRUE.equals(result.get("partial"))) {
                sb.append(" (partial)");
            }
        } else if ("host.craft".equals(call)) {
            sb.append("crafted=").append(result.getOrDefault("crafted", 0));
        } else if (Boolean.TRUE.equals(result.get("ok"))) {
            sb.append("ok");
        } else {
            sb.append("failed: ").append(result.getOrDefault("error", "error"));
        }
        if (warning != null && !warning.isBlank()) {
            sb.append(" [warn: ").append(warning).append("]");
        }
        return sb.toString();
    }

    private static int currentLuaLine(LuaThread thread) {
        if (thread == null) {
            return -1;
        }
        DebugState ds = thread.getDebugState();
        if (ds == null) {
            return -1;
        }
        for (int level = 0; level < 32; level++) {
            DebugFrame frame = ds.getFrame(level);
            if (frame == null) {
                break;
            }
            if (frame.closure != null) {
                String src = frame.closure.getPrototype().shortSource().toString();
                if (src.contains("aurelia_bootstrap")) {
                    continue;
                }
                int line = frame.currentLine();
                if (line > 0) {
                    return line;
                }
            }
        }
        return -1;
    }

    private static int extractErrorLine(LuaError error, LuaThread thread) {
        if (error != null && error.getMessage() != null) {
            Matcher m = SKILL_LINE_PATTERN.matcher(error.getMessage());
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return currentLuaLine(thread);
    }

    private static String safeTraceback(LuaThread thread) {
        if (thread == null) {
            return "";
        }
        try {
            String tb = DebugHelpers.traceback(thread, 0);
            return tb != null ? tb : "";
        } catch (Throwable t) {
            return "";
        }
    }
}
