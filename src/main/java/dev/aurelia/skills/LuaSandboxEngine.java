package dev.aurelia.skills;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.aurelia.action.InteractHitMath;
import dev.aurelia.action.UseItemTracker;
import dev.aurelia.bridge.ErrorHintPolicy;
import dev.aurelia.storage.BlockInspectionSupport;
import org.jetbrains.annotations.Nullable;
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
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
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
 * total instruction &amp; tick caps, yielding async host operations, Host API v2 bindings, and
 * structured error {@code step-trace} diagnostics.
 */
public final class LuaSandboxEngine {

    public static final int MIN_SLEEP_TICKS = 1;
    public static final int MAX_SLEEP_TICKS = 600;
    public static final int MAX_FIND_BLOCKS_RADIUS = 24;
    public static final int MAX_MINE_TARGETS = 64;
    public static final int MIN_HOTBAR_SLOT = 0;
    public static final int MAX_HOTBAR_SLOT = 8;
    public static final int MIN_RECIPE_LIMIT = 1;
    public static final int MAX_RECIPE_LIMIT = 25;
    public static final int DEFAULT_RECIPE_LIMIT = 10;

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
        private final List<String> registeredHostMethodNames;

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
            HostProxy hostProxy = createReadOnlyHostProxy(luaState);
            globals.rawset("host", hostProxy.table());
            this.registeredHostMethodNames = hostProxy.registeredMethods();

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
         * Exact set of {@code host.*} method names registered on this session's read-only host proxy.
         * Used by the catalog parity test as the authoritative runtime binding list.
         */
        public List<String> registeredHostMethodNames() {
            return registeredHostMethodNames;
        }

        /**
         * Bounded summary of failed {@code host.*} calls recorded during this run (even if Lua ignored res.ok).
         */
        public List<Map<String, Object>> hostFailures() {
            return stepTrace.failureSummaries();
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
                        ? LuaJsonCodec.javaToLua(luaState, ErrorHintPolicy.withHint(completedMap))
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
                    error,
                    extractFailureDetails(completedMap)
            );
        }

        private static Map<String, Object> extractFailureDetails(@Nullable Map<String, Object> result) {
            if (result == null || Boolean.TRUE.equals(result.get("ok"))) {
                return null;
            }
            Map<String, Object> details = new LinkedHashMap<>();
            for (String key : List.of("error", "reason", "code", "message", "distance", "max_reach",
                    "target_pos", "blockage", "item_id")) {
                if (result.containsKey(key) && result.get(key) != null) {
                    details.put(key, result.get(key));
                }
            }
            return details.isEmpty() ? null : details;
        }

        private void installSandboxedGlobals(LuaState state, LuaTable globals) throws LuaError {
            invokeCobaltLibAdd(BaseLib.class, state, globals, true);
            invokeCobaltLibAdd(TableLib.class, state, globals, false);
            invokeCobaltLibAdd(StringLib.class, state, globals, false);
            invokeCobaltLibAdd(MathLib.class, state, globals, false);
            invokeCobaltLibAdd(Utf8Lib.class, state, globals, false);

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

        private static void invokeCobaltLibAdd(
                Class<?> libClass,
                LuaState state,
                LuaTable globals,
                boolean legacyBaseLib
        ) throws LuaError {
            // Supports both Cobalt 0.9.9+ (add(LuaState)) and Cobalt 0.9.3–0.9.8
            // (BaseLib.add(LuaTable) / *Lib.add(LuaState, LuaTable)) when another mod
            // such as CC:Tweaked upgrades the Jar-in-Jar Cobalt version at runtime.
            try {
                Method method;
                Object[] args;
                try {
                    method = libClass.getMethod("add", LuaState.class);
                    args = new Object[]{state};
                } catch (NoSuchMethodException ignored) {
                    if (legacyBaseLib) {
                        method = libClass.getMethod("add", LuaTable.class);
                        args = new Object[]{globals};
                    } else {
                        method = libClass.getMethod("add", LuaState.class, LuaTable.class);
                        args = new Object[]{state, globals};
                    }
                }
                method.invoke(null, args);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof LuaError luaError) {
                    throw luaError;
                }
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("Failed to initialize Cobalt library " + libClass.getName(), cause);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Incompatible Cobalt library API for " + libClass.getName(), e);
            }
        }

        private record HostProxy(LuaTable table, List<String> registeredMethods) {
        }

        private HostProxy createReadOnlyHostProxy(LuaState state) {
            LuaTable backing = new LuaTable();
            Map<String, LuaValue> bindings = new LinkedHashMap<>();
            bindings.put("log", new HostLogFn());
            bindings.put("chat", new HostChatFn());
            bindings.put("inventory_count", new HostInventoryCountFn());
            bindings.put("storage_search", new HostStorageSearchFn());
            bindings.put("find_blocks", new HostFindBlocksFn());
            bindings.put("move_to", new HostMoveToFn());
            bindings.put("container_inspect", new HostContainerInspectFn());
            bindings.put("container_transfer", new HostContainerTransferFn());
            bindings.put("craft", new HostCraftFn());
            bindings.put("adapter_call", new HostAdapterCallFn());
            bindings.put("sleep_ticks", new HostSleepTicksFn());
            bindings.put("state_get", new HostStateGetFn());
            bindings.put("state_set", new HostStateSetFn());
            bindings.put("empty_array", new HostEmptyArrayFn());
            bindings.put("abort", new HostAbortFn());
            // Host API v2
            bindings.put("inspect_block", new HostInspectBlockFn());
            bindings.put("click_menu_button", new HostClickMenuButtonFn());
            bindings.put("select_slot", new HostSelectSlotFn());
            bindings.put("drop_item", new HostDropItemFn());
            bindings.put("equip", new HostEquipFn());
            bindings.put("unequip", new HostUnequipFn());
            bindings.put("knowledge_recipe", new HostKnowledgeRecipeFn());
            bindings.put("place_block", new HostPlaceBlockFn());
            bindings.put("mine_block", new HostMineBlockFn());
            bindings.put("interact_block", new HostInteractBlockFn());
            bindings.put("use_item", new HostUseItemFn());
            bindings.put("build_blueprint", new HostBuildBlueprintFn());
            // Dynamic Mod API Bridge (m26)
            bindings.put("inspect_block_api", new HostInspectBlockApiFn());
            bindings.put("invoke_block_api", new HostInvokeBlockApiFn());
            // On-demand spatial surroundings (m29)
            bindings.put("spatial_summary", new HostSpatialSummaryFn());

            List<String> registeredNames = new ArrayList<>(bindings.size());
            for (Map.Entry<String, LuaValue> entry : bindings.entrySet()) {
                backing.rawset(entry.getKey(), entry.getValue());
                registeredNames.add("host." + entry.getKey());
            }

            LuaTable proxy = new LuaTable();
            LuaTable mt = new LuaTable();
            mt.rawset("__index", new VarArgFunction() {
                @Override
                public Varargs invoke(LuaState s, Varargs args) throws LuaError {
                    LuaValue key = args.arg(2);
                    LuaValue found = backing.rawget(key);
                    if (found.isNil()) {
                        throw new LuaError("unknown_host_method: host." + key + " is not in Host API v2");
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
            return new HostProxy(proxy, List.copyOf(registeredNames));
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
                return resultToLua(state, normalized);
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
                return resultToLua(state, result);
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
                    return resultToLua(state, immediate);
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
                            return resultToLua(state, ambiguous);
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
                    return resultToLua(state, invalid);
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
                    return resultToLua(state, normalized);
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
                    return resultToLua(state, immediate);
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

        // --- Host API v2 synchronous functions ---

        private final class HostInspectBlockFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                int x = args.arg(1).checkInteger();
                int y = args.arg(2).checkInteger();
                int z = args.arg(3).checkInteger();
                String dimension = null;
                boolean includeNbt = false;
                boolean includeContainerData = true;

                LuaValue optsVal = args.arg(4);
                if (optsVal != null && !optsVal.isNil()) {
                    LuaTable opts = optsVal.checkTable();
                    dimension = optNonBlankString(opts.rawget("dimension"));
                    LuaValue nbtVal = opts.rawget("include_nbt");
                    if (!nbtVal.isNil()) {
                        includeNbt = nbtVal.checkBoolean();
                    }
                    LuaValue cdVal = opts.rawget("include_container_data");
                    if (!cdVal.isNil()) {
                        includeContainerData = cdVal.checkBoolean();
                    }
                }

                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.inspectBlock(x, y, z, dimension, includeNbt, includeContainerData);
                if (result == null) {
                    result = Map.of("ok", false, "error", "inspect_block_failed");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", result.getOrDefault("code", "inspect_block_failed")));
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("x", x);
                traceArgs.put("y", y);
                traceArgs.put("z", z);
                if (dimension != null) {
                    traceArgs.put("dimension", dimension);
                }
                traceArgs.put("include_nbt", includeNbt);
                traceArgs.put("include_container_data", includeContainerData);
                stepTrace.record(
                        elapsedTicks, line, "host.inspect_block", traceArgs,
                        ok, 0, ok ? "inspected" : ("failed: " + err), err
                );
                return resultToLua(state, result);
            }
        }

        private final class HostClickMenuButtonFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                int x = args.arg(1).checkInteger();
                int y = args.arg(2).checkInteger();
                int z = args.arg(3).checkInteger();
                int buttonId = args.arg(4).checkInteger();
                try {
                    BlockInspectionSupport.validateButtonId(buttonId);
                } catch (IllegalArgumentException e) {
                    throw new LuaError(e.getMessage());
                }
                String dimension = null;
                String confirmationId = null;
                LuaValue optsVal = args.arg(5);
                if (optsVal != null && !optsVal.isNil()) {
                    LuaTable opts = optsVal.checkTable();
                    dimension = optNonBlankString(opts.rawget("dimension"));
                    confirmationId = optNonBlankString(opts.rawget("confirmation_id"));
                }

                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.clickMenuButton(x, y, z, dimension, buttonId, confirmationId);
                if (result == null) {
                    result = Map.of("ok", false, "error", "click_menu_button_failed");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", result.getOrDefault("code", "click_menu_button_failed")));
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("x", x);
                traceArgs.put("y", y);
                traceArgs.put("z", z);
                traceArgs.put("button_id", buttonId);
                if (dimension != null) {
                    traceArgs.put("dimension", dimension);
                }
                stepTrace.record(
                        elapsedTicks, line, "host.click_menu_button", traceArgs,
                        ok, 0, ok ? ("clicked=" + buttonId) : ("failed: " + err), err
                );
                return resultToLua(state, result);
            }
        }

        private final class HostSelectSlotFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                int slot = args.arg(1).checkInteger();
                if (slot < MIN_HOTBAR_SLOT || slot > MAX_HOTBAR_SLOT) {
                    throw new LuaError("slot must be between " + MIN_HOTBAR_SLOT + " and " + MAX_HOTBAR_SLOT);
                }
                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.selectSlot(slot);
                if (result == null) {
                    result = Map.of("ok", false, "error", "select_slot_failed");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", "select_slot_failed"));
                boolean empty = Boolean.TRUE.equals(result.get("empty"));
                stepTrace.record(
                        elapsedTicks, line, "host.select_slot",
                        Map.of("slot", slot), ok, 0,
                        ok ? ("slot=" + slot + (empty ? " (empty)" : "")) : ("failed: " + err), err
                );
                return resultToLua(state, result);
            }
        }

        private final class HostDropItemFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                LuaTable opts = args.arg(1).checkTable();
                String itemId = optNonBlankString(opts.rawget("item_id"));
                Integer inventorySlot = opts.rawget("inventory_slot").isNil() ? null : opts.rawget("inventory_slot").checkInteger();
                if (itemId == null && inventorySlot == null) {
                    throw new LuaError("drop_item requires item_id or inventory_slot");
                }
                Integer count = opts.rawget("count").isNil() ? null : Math.max(1, opts.rawget("count").checkInteger());
                boolean dropAll = !opts.rawget("drop_all").isNil() && opts.rawget("drop_all").checkBoolean();
                String towardPlayer = optNonBlankString(opts.rawget("toward_player"));
                String confirmationId = optNonBlankString(opts.rawget("confirmation_id"));
                SkillHostBridge.Vec3d target = parseOptionalVec3d(opts.rawget("target"), "drop_item.target");
                SkillHostBridge.BlockPos3 block = parseOptionalBlockPos(opts.rawget("block"), opts, false);

                Integer pickupDelayTicks = opts.rawget("pickup_delay_ticks").isNil()
                        ? null
                        : opts.rawget("pickup_delay_ticks").checkInteger();
                if (pickupDelayTicks != null
                        && (pickupDelayTicks < dev.aurelia.action.DropBallistics.MIN_PICKUP_DELAY_TICKS
                        || pickupDelayTicks > dev.aurelia.action.DropBallistics.MAX_PICKUP_DELAY_TICKS)) {
                    throw new LuaError("drop_item pickup_delay_ticks must be between "
                            + dev.aurelia.action.DropBallistics.MIN_PICKUP_DELAY_TICKS + " and "
                            + dev.aurelia.action.DropBallistics.MAX_PICKUP_DELAY_TICKS);
                }

                SkillHostBridge.DropSpec spec = new SkillHostBridge.DropSpec(
                        itemId, inventorySlot, count, dropAll, towardPlayer, confirmationId, target, block, pickupDelayTicks
                );
                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.dropItem(spec);
                if (result == null) {
                    result = Map.of("ok", false, "error", "drop_item_failed");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", result.getOrDefault("status", "drop_item_failed")));
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                if (itemId != null) {
                    traceArgs.put("item_id", itemId);
                }
                if (inventorySlot != null) {
                    traceArgs.put("inventory_slot", inventorySlot);
                }
                if (count != null) {
                    traceArgs.put("count", count);
                }
                if (dropAll) {
                    traceArgs.put("drop_all", true);
                }
                if (towardPlayer != null) {
                    traceArgs.put("toward_player", towardPlayer);
                }
                if (target != null) {
                    traceArgs.put("target", target.toMap());
                }
                if (block != null) {
                    traceArgs.put("block", block.toMap());
                }
                if (pickupDelayTicks != null) {
                    traceArgs.put("pickup_delay_ticks", pickupDelayTicks);
                }
                Object dropped = result.getOrDefault("dropped_count", result.getOrDefault("dropped", 0));
                stepTrace.record(
                        elapsedTicks, line, "host.drop_item", traceArgs,
                        ok, 0, ok ? ("dropped=" + dropped) : ("failed: " + err), err
                );
                return resultToLua(state, result);
            }
        }

        private final class HostEquipFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                LuaTable opts = args.arg(1).checkTable();
                String preset = optNonBlankString(opts.rawget("preset"));
                String itemId = optNonBlankString(opts.rawget("item_id"));
                Integer inventorySlot = opts.rawget("inventory_slot").isNil()
                        ? null
                        : opts.rawget("inventory_slot").checkInteger();
                Integer hotbarSlot = opts.rawget("hotbar_slot").isNil()
                        ? null
                        : opts.rawget("hotbar_slot").checkInteger();
                String targetSlot = optNonBlankString(opts.rawget("slot"));
                if (targetSlot == null) {
                    targetSlot = optNonBlankString(opts.rawget("target_slot"));
                }
                if (preset == null && itemId == null && inventorySlot == null && hotbarSlot == null) {
                    throw new LuaError("equip requires one of preset, item_id, inventory_slot, or hotbar_slot");
                }
                if (inventorySlot != null && (inventorySlot < 0 || inventorySlot > 35)) {
                    throw new LuaError("inventory_slot must be between 0 and 35");
                }
                if (hotbarSlot != null && (hotbarSlot < MIN_HOTBAR_SLOT || hotbarSlot > MAX_HOTBAR_SLOT)) {
                    throw new LuaError("hotbar_slot must be between " + MIN_HOTBAR_SLOT + " and " + MAX_HOTBAR_SLOT);
                }

                SkillHostBridge.EquipSpec spec = new SkillHostBridge.EquipSpec(
                        preset, itemId, inventorySlot, targetSlot, hotbarSlot
                );
                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.equip(spec);
                if (result == null) {
                    result = Map.of("ok", false, "error", "equip_failed");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", result.getOrDefault("status", "equip_failed")));
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                if (preset != null) {
                    traceArgs.put("preset", preset);
                }
                if (itemId != null) {
                    traceArgs.put("item_id", itemId);
                }
                if (inventorySlot != null) {
                    traceArgs.put("inventory_slot", inventorySlot);
                }
                if (hotbarSlot != null) {
                    traceArgs.put("hotbar_slot", hotbarSlot);
                }
                if (targetSlot != null) {
                    traceArgs.put("slot", targetSlot);
                }
                String status = String.valueOf(result.getOrDefault("status", "equipped"));
                stepTrace.record(
                        elapsedTicks, line, "host.equip", traceArgs,
                        ok, 0, ok ? ("status=" + status) : ("failed: " + err), err
                );
                return resultToLua(state, result);
            }
        }

        private final class HostUnequipFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                LuaTable opts = args.arg(1).checkTable();
                String slot = optNonBlankString(opts.rawget("slot"));
                if (slot == null) {
                    throw new LuaError("unequip requires slot");
                }
                Integer slotIndex = opts.rawget("slot_index").isNil()
                        ? null
                        : opts.rawget("slot_index").checkInteger();
                if (slotIndex != null && slotIndex < 0) {
                    throw new LuaError("slot_index must be >= 0");
                }
                boolean drop = !opts.rawget("drop").isNil() && opts.rawget("drop").checkBoolean();
                String confirmationId = optNonBlankString(opts.rawget("confirmation_id"));

                SkillHostBridge.UnequipSpec spec = new SkillHostBridge.UnequipSpec(
                        slot, slotIndex, drop, confirmationId
                );
                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.unequip(spec);
                if (result == null) {
                    result = Map.of("ok", false, "error", "unequip_failed");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", result.getOrDefault("status", "unequip_failed")));
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("slot", slot);
                if (slotIndex != null) {
                    traceArgs.put("slot_index", slotIndex);
                }
                if (drop) {
                    traceArgs.put("drop", true);
                }
                String status = String.valueOf(result.getOrDefault("status", "unequipped"));
                stepTrace.record(
                        elapsedTicks, line, "host.unequip", traceArgs,
                        ok, 0, ok ? ("status=" + status) : ("failed: " + err), err
                );
                return resultToLua(state, result);
            }
        }

        private final class HostKnowledgeRecipeFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                String itemId = args.arg(1).checkString().trim();
                if (itemId.isEmpty()) {
                    throw new LuaError("knowledge_recipe requires a non-empty item_id");
                }
                String recipeType = null;
                int limit = DEFAULT_RECIPE_LIMIT;
                LuaValue optsVal = args.arg(2);
                if (optsVal != null && !optsVal.isNil()) {
                    LuaTable opts = optsVal.checkTable();
                    recipeType = optNonBlankString(opts.rawget("recipe_type"));
                    LuaValue limitVal = opts.rawget("limit");
                    if (!limitVal.isNil()) {
                        limit = Math.clamp(limitVal.checkInteger(), MIN_RECIPE_LIMIT, MAX_RECIPE_LIMIT);
                    }
                }

                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.knowledgeRecipe(itemId, recipeType, limit);
                if (result == null) {
                    result = Map.of("ok", false, "indexed", false, "count", 0, "recipes", List.of(), "error", "knowledge_unavailable");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", "knowledge_unavailable"));
                Object count = result.getOrDefault("count", result.get("recipes") instanceof List<?> l ? l.size() : 0);
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("item_id", itemId);
                if (recipeType != null) {
                    traceArgs.put("recipe_type", recipeType);
                }
                traceArgs.put("limit", limit);
                stepTrace.record(
                        elapsedTicks, line, "host.knowledge_recipe", traceArgs,
                        ok, 0, ok ? ("recipes=" + count) : ("failed: " + err), err
                );
                return resultToLua(state, result);
            }
        }

        private final class HostInspectBlockApiFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                int x = args.arg(1).checkInteger();
                int y = args.arg(2).checkInteger();
                int z = args.arg(3).checkInteger();
                String dimension = null;
                boolean includeMenu = false;

                LuaValue optsVal = args.arg(4);
                if (optsVal != null && !optsVal.isNil()) {
                    LuaTable opts = optsVal.checkTable();
                    dimension = optNonBlankString(opts.rawget("dimension"));
                    LuaValue menuVal = opts.rawget("include_menu");
                    if (!menuVal.isNil()) {
                        includeMenu = menuVal.checkBoolean();
                    }
                }

                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.inspectBlockApi(x, y, z, dimension, includeMenu);
                if (result == null) {
                    result = Map.of("ok", false, "error", "inspect_block_api_failed");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", "inspect_block_api_failed"));
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("x", x);
                traceArgs.put("y", y);
                traceArgs.put("z", z);
                if (dimension != null) {
                    traceArgs.put("dimension", dimension);
                }
                if (includeMenu) {
                    traceArgs.put("include_menu", true);
                }
                Object methodCount = result.getOrDefault("method_count", 0);
                stepTrace.record(
                        elapsedTicks, line, "host.inspect_block_api", traceArgs,
                        ok, 0, ok ? ("methods=" + methodCount) : ("failed: " + err), err
                );
                return resultToLua(state, result);
            }
        }

        private final class HostInvokeBlockApiFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                int x = args.arg(1).checkInteger();
                int y = args.arg(2).checkInteger();
                int z = args.arg(3).checkInteger();
                String method = args.arg(4).checkString().trim();
                if (method.isEmpty()) {
                    throw new LuaError("invoke_block_api requires a non-empty method name");
                }

                List<Object> callArgs = List.of();
                LuaValue argsVal = args.arg(5);
                if (argsVal != null && !argsVal.isNil()) {
                    Object decoded = LuaJsonCodec.jsonElementToJava(LuaJsonCodec.luaToJson(state, argsVal));
                    if (decoded instanceof List<?> list) {
                        callArgs = new ArrayList<>(list);
                    } else {
                        throw new LuaError("invoke_block_api args must be an array");
                    }
                }

                String hopPath = null;
                List<String> paramTypes = List.of();
                String target = "block_entity";
                String dimension = null;
                String approvalId = null;
                String confirmationId = null;
                LuaValue optsVal = args.arg(6);
                if (optsVal != null && !optsVal.isNil()) {
                    LuaTable opts = optsVal.checkTable();
                    hopPath = optNonBlankString(opts.rawget("hop_path"));
                    paramTypes = parseOptionalStringList(opts.rawget("param_types"));
                    String reqTarget = optNonBlankString(opts.rawget("target"));
                    if (reqTarget != null) {
                        target = reqTarget;
                    }
                    dimension = optNonBlankString(opts.rawget("dimension"));
                    approvalId = optNonBlankString(opts.rawget("approval_id"));
                    confirmationId = optNonBlankString(opts.rawget("confirmation_id"));
                }

                int line = currentLuaLine(coroutine);
                Map<String, Object> result = bridge.invokeBlockApi(
                        x, y, z, method, callArgs, hopPath, paramTypes, target, dimension, approvalId, confirmationId
                );
                if (result == null) {
                    result = Map.of("ok", false, "error", "invoke_block_api_failed");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", "invoke_block_api_failed"));
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("x", x);
                traceArgs.put("y", y);
                traceArgs.put("z", z);
                traceArgs.put("method", method);
                if (hopPath != null) {
                    traceArgs.put("hop_path", hopPath);
                }
                if (approvalId != null) {
                    traceArgs.put("approval_id", approvalId);
                }
                stepTrace.record(
                        elapsedTicks, line, "host.invoke_block_api", traceArgs,
                        ok, 0, ok ? "invoked" : ("failed: " + err), err
                );
                return resultToLua(state, result);
            }
        }

        // --- Host API v2 yielding multi-tick functions ---

        private final class HostPlaceBlockFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                LuaTable opts = args.arg(1).checkTable();
                String itemId = optNonBlankString(opts.rawget("item_id"));
                if (itemId == null) {
                    throw new LuaError("place_block requires a non-empty item_id");
                }
                SkillHostBridge.BlockPos3 pos = parseOptionalBlockPos(opts.rawget("pos"), opts, false);
                String near = optNonBlankString(opts.rawget("near"));
                String player = optNonBlankString(opts.rawget("player"));
                String face = optNonBlankString(opts.rawget("face"));
                boolean pullFromStorage = opts.rawget("pull_from_storage").isNil() || opts.rawget("pull_from_storage").checkBoolean();
                String confirmationId = optNonBlankString(opts.rawget("confirmation_id"));

                SkillHostBridge.PlaceSpec spec = new SkillHostBridge.PlaceSpec(
                        itemId, pos, near, player, face, pullFromStorage, confirmationId
                );
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("item_id", itemId);
                if (pos != null) {
                    traceArgs.put("pos", pos.toMap());
                } else if (near != null) {
                    traceArgs.put("near", near);
                }
                if (face != null) {
                    traceArgs.put("face", face);
                }
                return startOrYield(state, "host.place_block", traceArgs, bridge.startPlaceBlock(spec), "place_block_unavailable");
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return value;
            }
        }

        private final class HostMineBlockFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                List<SkillHostBridge.BlockPos3> targets = parseMineTargets(args.arg(1));
                boolean requireTool = false;
                boolean collectDrops = true;
                boolean ultimine = false;
                String ultimineShape = null;
                String direction = null;
                String confirmationId = null;

                LuaValue optsVal = args.arg(2);
                if (optsVal != null && !optsVal.isNil()) {
                    LuaTable opts = optsVal.checkTable();
                    if (!opts.rawget("require_tool").isNil()) {
                        requireTool = opts.rawget("require_tool").checkBoolean();
                    }
                    if (!opts.rawget("collect_drops").isNil()) {
                        collectDrops = opts.rawget("collect_drops").checkBoolean();
                    }
                    if (!opts.rawget("ultimine").isNil()) {
                        ultimine = opts.rawget("ultimine").checkBoolean();
                    }
                    ultimineShape = optNonBlankString(opts.rawget("ultimine_shape"));
                    direction = optNonBlankString(opts.rawget("direction"));
                    confirmationId = optNonBlankString(opts.rawget("confirmation_id"));
                }

                SkillHostBridge.MineSpec spec = new SkillHostBridge.MineSpec(
                        targets, requireTool, collectDrops, ultimine, ultimineShape, direction, confirmationId
                );
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("target_count", targets.size());
                traceArgs.put("first_pos", targets.get(0).toMap());
                if (ultimine) {
                    traceArgs.put("ultimine", true);
                }
                return startOrYield(state, "host.mine_block", traceArgs, bridge.startMineBlock(spec), "mine_block_unavailable");
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return value;
            }
        }

        private final class HostInteractBlockFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                LuaTable opts = args.arg(1).checkTable();
                SkillHostBridge.BlockPos3 block = parseOptionalBlockPos(opts.rawget("block"), opts, false);
                Integer entityId = opts.rawget("entity_id").isNil() ? null : opts.rawget("entity_id").checkInteger();
                if (block == null && entityId == null) {
                    throw new LuaError("interact_block requires x/y/z, block={x,y,z}, or entity_id");
                }
                String face = optNonBlankString(opts.rawget("face"));
                if (face == null) {
                    face = "up";
                }
                String hand;
                try {
                    hand = UseItemTracker.normalizeHand(optNonBlankString(opts.rawget("hand")));
                } catch (IllegalArgumentException e) {
                    throw new LuaError(e.getMessage());
                }
                boolean sneak = !opts.rawget("sneak").isNil() && opts.rawget("sneak").checkBoolean();
                SkillHostBridge.HitOffset hitOffset = parseOptionalHitOffset(opts.rawget("hit_offset"));
                boolean ultimine = !opts.rawget("ultimine").isNil() && opts.rawget("ultimine").checkBoolean();
                String ultimineShape = optNonBlankString(opts.rawget("ultimine_shape"));
                boolean collectDrops = !opts.rawget("collect_drops").isNil() && opts.rawget("collect_drops").checkBoolean();
                String confirmationId = optNonBlankString(opts.rawget("confirmation_id"));

                SkillHostBridge.InteractSpec spec = new SkillHostBridge.InteractSpec(
                        block, entityId, face, hand, sneak, hitOffset, ultimine, ultimineShape, collectDrops, confirmationId
                );
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                if (block != null) {
                    traceArgs.put("block", block.toMap());
                }
                if (entityId != null) {
                    traceArgs.put("entity_id", entityId);
                }
                traceArgs.put("face", face);
                traceArgs.put("hand", hand);
                traceArgs.put("sneak", sneak);
                if (hitOffset != null) {
                    traceArgs.put("hit_offset", hitOffset.toMap());
                }
                return startOrYield(state, "host.interact_block", traceArgs, bridge.startInteractBlock(spec), "interact_block_unavailable");
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return value;
            }
        }

        private final class HostUseItemFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                String hand = "main";
                int holdTicks = 0;
                boolean releaseOnComplete = true;
                SkillHostBridge.Vec3d lookAt = null;
                Integer entityId = null;
                String confirmationId = null;

                LuaValue optsVal = args.arg(1);
                if (optsVal != null && !optsVal.isNil()) {
                    LuaTable opts = optsVal.checkTable();
                    try {
                        hand = UseItemTracker.normalizeHand(optNonBlankString(opts.rawget("hand")));
                    } catch (IllegalArgumentException e) {
                        throw new LuaError(e.getMessage());
                    }
                    LuaValue holdVal = opts.rawget("hold_ticks");
                    if (!holdVal.isNil()) {
                        try {
                            holdTicks = UseItemTracker.validateHoldTicks(holdVal.checkInteger());
                        } catch (IllegalArgumentException e) {
                            throw new LuaError(e.getMessage());
                        }
                    }
                    if (!opts.rawget("release_on_complete").isNil()) {
                        releaseOnComplete = opts.rawget("release_on_complete").checkBoolean();
                    }
                    lookAt = parseOptionalVec3d(opts.rawget("look_at"), "look_at");
                    entityId = opts.rawget("entity_id").isNil() ? null : opts.rawget("entity_id").checkInteger();
                    confirmationId = optNonBlankString(opts.rawget("confirmation_id"));
                }

                SkillHostBridge.UseItemSpec spec = new SkillHostBridge.UseItemSpec(
                        hand, holdTicks, releaseOnComplete, lookAt, entityId, confirmationId
                );
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("hand", hand);
                traceArgs.put("hold_ticks", holdTicks);
                if (entityId != null) {
                    traceArgs.put("entity_id", entityId);
                }
                return startOrYield(state, "host.use_item", traceArgs, bridge.startUseItem(spec), "use_item_unavailable");
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return value;
            }
        }

        private final class HostSpatialSummaryFn extends VarArgFunction {
            @Override
            public Varargs invoke(LuaState state, Varargs args) throws LuaError {
                SkillHostBridge.Vec3d center = null;
                int radius = 8;
                boolean includeMultiblocks = true;
                LuaValue optsVal = args.arg(1);
                if (optsVal != null && !optsVal.isNil()) {
                    LuaTable opts = optsVal.checkTable();
                    center = parseOptionalVec3d(opts.rawget("center"), "center");
                    LuaValue radiusVal = opts.rawget("radius");
                    if (!radiusVal.isNil()) {
                        radius = radiusVal.checkInteger();
                    }
                    LuaValue multiblocksVal = opts.rawget("include_multiblocks");
                    if (!multiblocksVal.isNil()) {
                        includeMultiblocks = multiblocksVal.checkBoolean();
                    }
                }
                int line = currentLuaLine(coroutine);
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                traceArgs.put("radius", radius);
                traceArgs.put("include_multiblocks", includeMultiblocks);
                if (center != null) {
                    traceArgs.put("center", center.toMap());
                }
                Map<String, Object> result = bridge.spatialSummary(center, radius, includeMultiblocks);
                if (result == null) {
                    result = Map.of("ok", false, "error", "spatial_summary_failed");
                }
                boolean ok = Boolean.TRUE.equals(result.get("ok"));
                String err = ok ? null : String.valueOf(result.getOrDefault("error", "spatial_summary_failed"));
                Object enclosed = result.get("enclosed");
                Object exits = result.get("exits");
                int exitCount = exits instanceof List<?> list ? list.size() : 0;
                stepTrace.record(
                        elapsedTicks, line, "host.spatial_summary", traceArgs,
                        ok, 0,
                        ok ? ("enclosed=" + enclosed + " exits=" + exitCount) : ("failed: " + err),
                        err,
                        extractFailureDetails(result)
                );
                return resultToLua(state, result);
            }
        }

        private final class HostBuildBlueprintFn extends ResumableVarArgFunction<Object> {
            @Override
            protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args) throws LuaError, UnwindThrowable {
                LuaTable opts = args.arg(1).checkTable();
                String blueprintId = optNonBlankString(opts.rawget("blueprint_id"));
                JsonObject inlineBlueprint = null;
                LuaValue inlineVal = opts.rawget("inline_blueprint");
                if (!inlineVal.isNil()) {
                    JsonElement converted = LuaJsonCodec.luaToJson(state, inlineVal);
                    if (!converted.isJsonObject()) {
                        throw new LuaError("inline_blueprint must be a table object");
                    }
                    inlineBlueprint = converted.getAsJsonObject();
                }
                if (blueprintId == null && inlineBlueprint == null) {
                    throw new LuaError("build_blueprint requires blueprint_id or inline_blueprint");
                }
                SkillHostBridge.BlockPos3 origin = parseRequiredBlockPos(opts.rawget("origin"), "origin");
                String dimension = optNonBlankString(opts.rawget("dimension"));
                int rotation = opts.rawget("rotation").isNil() ? 0 : opts.rawget("rotation").checkInteger();
                if (rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270) {
                    throw new LuaError("rotation must be 0, 90, 180, or 270");
                }
                String mirror = optNonBlankString(opts.rawget("mirror"));
                if (mirror == null) {
                    mirror = "none";
                } else {
                    mirror = mirror.toLowerCase(Locale.ROOT);
                    if (!"none".equals(mirror) && !"x".equals(mirror) && !"z".equals(mirror)) {
                        throw new LuaError("mirror must be 'none', 'x', or 'z'");
                    }
                }
                boolean clearObstructions = !opts.rawget("clear_obstructions").isNil() && opts.rawget("clear_obstructions").checkBoolean();
                Map<String, String> paletteRemap = parseOptionalStringMap(state, opts.rawget("palette_remap"), "palette_remap");
                String confirmationId = optNonBlankString(opts.rawget("confirmation_id"));

                SkillHostBridge.BuildBlueprintSpec spec = new SkillHostBridge.BuildBlueprintSpec(
                        blueprintId, inlineBlueprint, origin, dimension, rotation, mirror, clearObstructions, paletteRemap, confirmationId
                );
                Map<String, Object> traceArgs = new LinkedHashMap<>();
                if (blueprintId != null) {
                    traceArgs.put("blueprint_id", blueprintId);
                } else {
                    traceArgs.put("inline_blueprint", true);
                }
                traceArgs.put("origin", origin.toMap());
                traceArgs.put("rotation", rotation);
                traceArgs.put("mirror", mirror);
                return startOrYield(state, "host.build_blueprint", traceArgs, bridge.startBuildBlueprint(spec), "build_blueprint_unavailable");
            }

            @Override
            public Varargs resume(LuaState state, Object stateObj, Varargs value) {
                return value;
            }
        }

        private Varargs startOrYield(
                LuaState state,
                String callName,
                Map<String, Object> traceArgs,
                SkillHostBridge.PendingHostOperation op,
                String unavailableError
        ) throws LuaError, UnwindThrowable {
            int line = currentLuaLine(coroutine);
            Map<String, Object> immediate = op != null
                    ? op.tryCompleteImmediately()
                    : Map.of("ok", false, "error", unavailableError);
            if (immediate != null) {
                boolean ok = Boolean.TRUE.equals(immediate.get("ok"));
                String err = ok ? null : String.valueOf(immediate.getOrDefault("error", unavailableError));
                stepTrace.record(elapsedTicks, line, callName, traceArgs, ok, 0,
                        buildCallSummary(callName, immediate, null), err, extractFailureDetails(immediate));
                return resultToLua(state, immediate);
            }
            pendingOperation = op;
            pendingOpMeta = new PendingOpMeta(callName, line, traceArgs, elapsedTicks, false, 0, null);
            return LuaThread.yield(state, ValueFactory.varargsOf(ValueFactory.valueOf("__aurelia_async__")));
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
        String expected = argName + " (positional arg) must be 'inventory' or { x = int, y = int, z = int } — signature: host.container_transfer(from_pos, to_pos, filter, max_count)";
        if (val == null || val.isNil()) {
            throw new LuaError(expected);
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
            if (t.rawget("x").isNil() || t.rawget("y").isNil() || t.rawget("z").isNil()) {
                throw new LuaError(expected);
            }
            int x = t.rawget("x").checkInteger();
            int y = t.rawget("y").checkInteger();
            int z = t.rawget("z").checkInteger();
            return SkillHostBridge.TransferEndpoint.block(x, y, z);
        }
        throw new LuaError(expected);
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

    private static String optNonBlankString(LuaValue val) throws LuaError {
        if (val == null || val.isNil()) {
            return null;
        }
        String s = val.checkString().trim();
        return s.isEmpty() ? null : s;
    }

    private static SkillHostBridge.BlockPos3 parseRequiredBlockPos(LuaValue val, String label) throws LuaError {
        if (val == null || val.isNil() || val.type() != Constants.TTABLE) {
            throw new LuaError(label + " must be a { x, y, z } table");
        }
        LuaTable t = val.checkTable();
        return new SkillHostBridge.BlockPos3(
                t.rawget("x").checkInteger(),
                t.rawget("y").checkInteger(),
                t.rawget("z").checkInteger()
        );
    }

    private static SkillHostBridge.BlockPos3 parseOptionalBlockPos(
            LuaValue nested,
            LuaTable parent,
            boolean required
    ) throws LuaError {
        if (nested != null && !nested.isNil()) {
            return parseRequiredBlockPos(nested, "pos");
        }
        LuaValue x = parent.rawget("x");
        LuaValue y = parent.rawget("y");
        LuaValue z = parent.rawget("z");
        if (!x.isNil() || !y.isNil() || !z.isNil()) {
            return new SkillHostBridge.BlockPos3(x.checkInteger(), y.checkInteger(), z.checkInteger());
        }
        if (required) {
            throw new LuaError("Missing required { x, y, z } coordinates");
        }
        return null;
    }

    private static List<SkillHostBridge.BlockPos3> parseMineTargets(LuaValue val) throws LuaError {
        if (val == null || val.isNil() || val.type() != Constants.TTABLE) {
            throw new LuaError("mine_block targets must be { x, y, z } or a list of { x, y, z } tables");
        }
        LuaTable t = val.checkTable();
        if (!t.rawget("x").isNil() && !t.rawget("y").isNil() && !t.rawget("z").isNil()) {
            return List.of(new SkillHostBridge.BlockPos3(
                    t.rawget("x").checkInteger(),
                    t.rawget("y").checkInteger(),
                    t.rawget("z").checkInteger()
            ));
        }
        int len = t.length();
        if (len <= 0) {
            throw new LuaError("mine_block requires at least 1 target coordinate");
        }
        if (len > MAX_MINE_TARGETS) {
            throw new LuaError("mine_block target count " + len + " exceeds max " + MAX_MINE_TARGETS);
        }
        List<SkillHostBridge.BlockPos3> out = new ArrayList<>(len);
        for (int i = 1; i <= len; i++) {
            out.add(parseRequiredBlockPos(t.rawget(i), "targets[" + i + "]"));
        }
        return List.copyOf(out);
    }

    private static SkillHostBridge.HitOffset parseOptionalHitOffset(LuaValue val) throws LuaError {
        if (val == null || val.isNil()) {
            return null;
        }
        LuaTable t = val.checkTable();
        double hx = t.rawget("x").checkDouble();
        double hy = t.rawget("y").checkDouble();
        double hz = t.rawget("z").checkDouble();
        try {
            InteractHitMath.validateHitOffset(hx, hy, hz);
        } catch (IllegalArgumentException e) {
            throw new LuaError(e.getMessage());
        }
        return new SkillHostBridge.HitOffset(hx, hy, hz);
    }

    private static SkillHostBridge.Vec3d parseOptionalVec3d(LuaValue val, String label) throws LuaError {
        if (val == null || val.isNil()) {
            return null;
        }
        if (val.type() != Constants.TTABLE) {
            throw new LuaError(label + " must be a { x, y, z } table");
        }
        LuaTable t = val.checkTable();
        double x = t.rawget("x").checkDouble();
        double y = t.rawget("y").checkDouble();
        double z = t.rawget("z").checkDouble();
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new LuaError(label + " coordinates must be finite numbers");
        }
        return new SkillHostBridge.Vec3d(x, y, z);
    }

    private static Map<String, String> parseOptionalStringMap(LuaState state, LuaValue val, String label) throws LuaError {
        if (val == null || val.isNil()) {
            return Map.of();
        }
        Object converted = LuaJsonCodec.luaToJava(state, val);
        if (!(converted instanceof Map<?, ?> map)) {
            throw new LuaError(label + " must be a string-to-string table");
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                out.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        return out;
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
            ErrorHintPolicy.attachHint(out, "inspect_failed");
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
            String errorCode = String.valueOf(out.get("error"));
            if (raw.get("hint") instanceof String rawHint && !rawHint.isBlank()) {
                out.put("hint", rawHint);
            } else {
                ErrorHintPolicy.attachHint(out, errorCode);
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
            String errorCode = err != null ? String.valueOf(err) : "transfer_failed";
            out.put("error", errorCode);
            Object reason = raw != null ? raw.getOrDefault("reason", raw.get("message")) : "No items moved";
            if (reason != null) {
                out.put("reason", String.valueOf(reason));
            }
            if (raw != null && raw.get("hint") instanceof String rawHint && !rawHint.isBlank()) {
                out.put("hint", rawHint);
            } else {
                ErrorHintPolicy.attachHint(out, errorCode);
            }
        } else if (partial && raw != null && raw.get("reason") != null) {
            out.put("reason", String.valueOf(raw.get("reason")));
        }
        return out;
    }

    private static LuaValue resultToLua(LuaState state, @Nullable Map<String, Object> result) {
        return LuaJsonCodec.javaToLua(state, ErrorHintPolicy.withHint(result));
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
        } else if ("host.place_block".equals(call) && Boolean.TRUE.equals(result.get("ok"))) {
            sb.append("placed=").append(result.getOrDefault("block_id", "ok"));
        } else if ("host.mine_block".equals(call) && Boolean.TRUE.equals(result.get("ok"))) {
            Object mined = result.get("mined_blocks");
            int count = mined instanceof List<?> l ? l.size() : 0;
            sb.append("mined=").append(count);
        } else if ("host.build_blueprint".equals(call) && Boolean.TRUE.equals(result.get("ok"))) {
            sb.append("placed=").append(result.getOrDefault("placed_count", result.getOrDefault("placed", "ok")));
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
