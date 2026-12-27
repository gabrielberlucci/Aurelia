# Spec - m10-lua-skill-runtime

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] **Cobalt Lua 5.2 runtime bundled cleanly:** `cc.tweaked:cobalt` (`0.9.x`, from `https://squiddev.cc/maven/`) is added via Gradle `implementation` + NeoForge `jarJar` + `additionalRuntimeClasspath` so Aurelia runs offline unit tests, `runServer`/`runClient`, and standalone modpack jars with zero external setup and zero GraalJS footprint.
- [ ] **Strict sandbox isolation & tick-sliced cycle budgets:** `LuaSandboxEngine` runs skills inside a Cobalt `LuaThread` coroutine stripped of `os`, `io`, `package`, `require`, `dofile`, `loadfile`, `load`, `loadstring`, `debug`, `collectgarbage`, `string.dump`, and Java reflection. Execution yields cleanly when hitting the per-tick instruction budget (`skills.instructionsPerTick`) or any yielding `host.*` call, resuming on subsequent server ticks with zero server-thread freezes, and terminates cleanly when exceeding `maxTotalInstructions`, `maxTicks`, `host.abort(reason)`, or `POST /action/stop`.
- [ ] **Static pre-validation before save and run:** `LuaStaticValidator` compiles Lua source via Cobalt without executing it and performs static safety/contract checks (syntax errors with line numbers, forbidden globals/APIs, source byte limit, presence of `function run(params)`, allow-listed `host.*` methods, and warnings for dynamic `host[...]` lookups or unbounded `while true` loops). `POST /skills/save` and `POST /skills/run` reject invalid scripts with structured line-numbered errors.
- [ ] **Locked Host API v1 (resolving all 6 Phase 0 contract ambiguities):** All 6 items documented in `poc/results.md` are enforced consistently across `LuaHostApi`, `ContainerInspector`, and OpenAPI docs (explicit `from_slot`/`to_slot`, attempt-counted bounded loops, explicit `may_place_mode` + `may_place`, standardized empty slot shape, partial-move return flags, and canonical `run(params)` entry point + unambiguous Lua-to-JSON array serialization via `host.empty_array()`).
- [ ] **Structured error step-trace with world/capability/slot diagnostics:** Every `host.*` invocation is recorded in a bounded ring buffer (`SkillStepTrace`). On any Lua error, `host.abort`, timeout, or budget overrun, Aurelia emits a `skill_failed` event (and stores the last trace on the skill record) containing: `error_code`, `error_message`, `lua_line`, `stack_trace`, `source_snippet` (±3 lines), `step_trace`, and `environment_diagnostics` (companion position/dimension/vitals, compact 3×3×3 nearby blocks & states, nearby `IItemHandler` block-entity capability summary, inventory occupancy summary, and last inspected container snapshot).
- [ ] **Global skill library + per-world skill state:** `SkillStore` persists global reusable skills atomically under `config/aurelia/skills/` keyed by `(mod_id, mod_version, skill_id)` with mod-compatibility matching; `WorldMemoryStore` persists per-world `skill_state` (`host.state_get` / `host.state_set`, scoped by `skill_id`) inside `<world>/data/aurelia_world_memory.json`.
- [ ] **BrainBridge endpoints, commands, OpenAPI & verification:** `POST /skills/save`, `GET /skills/list`, `POST /skills/run`, updated `GET/POST /memory/world` (`skill_state`), `[skills]` config keys, `/muse skills <list|status|stop>`, and `aurelia-openapi.yaml` (`0.7.0`) are implemented, covered by offline JUnit 5 tests (including all 3 Phase 0 benchmark skills executed directly on Cobalt), and verified live on a NeoForge 1.21.1 dedicated server.

## 2. In Scope

### 2.1 Build & Runtime Packaging
- Add SquidDev Maven (`https://squiddev.cc/maven/`, scoped to `cc.tweaked` / `org.squiddev`) to `build.gradle`.
- Depend on `cc.tweaked:cobalt:0.9.3` (or latest verified `0.9.x` available on SquidDev Maven during `02_deliver`) using `implementation`, `jarJar`, and `additionalRuntimeClasspath` so Cobalt is available in JUnit tests, dev runs, and packaged mod JARs.

### 2.2 Global Skill Store & Per-World Skill State
- **`SkillStore` (`dev.aurelia.skills.SkillStore`, pure Java + Gson + `System.Logger`):**
  - Persists global skills in `config/aurelia/skills/skills_index.json` (plus per-skill `.lua` source files or embedded JSON records written atomically via temp file + `ATOMIC_MOVE` fallback, with corrupt-file backup matching `WorldMemoryStore`).
  - **Keying & metadata (`SkillRecord`):** `skill_id` (`[a-z0-9_-]{1,64}`), `mod_id` (`"vanilla"` / `"global"` / mod id such as `"mekanism"`), `mod_version` (exact version string or `"*"` for version-agnostic skills), `title`, `description`, `source` (`<= 65536` bytes), `content_hash` (SHA-256), `tags`, `params_schema` (optional JSON object), `created_at`, `updated_at`, `last_run` (`run_id`, `status`, `finished_at`, `summary_or_error`).
  - Enforces hard bounds (`MAX_SKILLS = 256`, `MAX_SOURCE_BYTES = 65536`).
  - Supports `save(...)`, `get(skillId)`, `list(modIdFilter, modVersionFilter, tagFilter, compatibleModsMap, includeSource)` where compatibility matches `mod_id` in `{"vanilla", "global"}` or loaded mod with matching version or `mod_version == "*"`.
- **`WorldMemoryStore` per-world `skill_state` section:**
  - Adds a bounded `skill_state` section (`Map<String, Map<String, JsonElement>>`, keyed `skill_id -> state_key -> JSON value`; caps: `MAX_SKILL_STATE_ENTRIES = 256` total keys across skills, `MAX_SKILL_STATE_VALUE_BYTES = 16384` per value), backward-compatible with existing `aurelia_world_memory.json` files.
  - Exposes `getSkillState(skillId, key)`, `setSkillState(skillId, key, value)`, `clearSkillState(skillId, @Nullable key)`, and includes `skill_state` in `GET /memory/world` and `POST /memory/world` (`section: "skill_state"`, `op: "set" | "delete" | "clear"`).

### 2.3 Static Validator (`LuaStaticValidator`, pure Java)
- Executed synchronously on `POST /skills/save` and before starting `POST /skills/run`:
  1. **Size & identifier checks:** rejects empty source, oversized source (`> 65536` bytes), or invalid `skill_id`.
  2. **Cobalt syntax compilation:** compiles Lua source through Cobalt's chunk loader (`LoadState.load`) without executing any bytecode; captures exact line number and parser error on failure.
  3. **Forbidden symbol scan (comment/string-aware Lua lexer):** blocks access to `os`, `io`, `package`, `require`, `dofile`, `loadfile`, `load`, `loadstring`, `debug`, `collectgarbage`, `luajava`, `setfenv`, `getfenv`, and `string.dump`.
  4. **Entry-point & Host API validation:**
     - Requires a top-level `function run(params)` declaration (errors with `missing_entry_point` if absent).
     - Checks static `host.<name>` calls against the Host API v1 allow-list (errors with `unknown_host_method` + line number if an undocumented method is referenced).
     - Emits non-blocking `warnings` for dynamic `host[...]` indexing, deprecated `slot_index` usage, or `while true do` loops lacking an explicit `break`/`return`/`host.sleep_ticks`.

### 2.4 Sandboxed Cobalt VM, Tick-Slicing & Host API v1
- **`LuaSandboxEngine` & `SkillExecutionSession` (pure Java, decoupled from Minecraft via `SkillHostBridge` interface):**
  - Builds a clean Cobalt `LuaState` + `LuaThread` per run with only safe Lua 5.2 globals (`assert`, `error`, `ipairs`, `next`, `pairs`, `pcall`, `xpcall`, `select`, `tonumber`, `tostring`, `type`, `unpack`, `_VERSION`, `math`, `table`, and `string` minus `string.dump`) plus a read-only `host` proxy table.
  - **Instruction budget & tick slicing:** registers a Cobalt instruction-count debug/interrupt hook. Each `stepTick(instructionsPerTick)` resumes the `LuaThread` for at most `instructionsPerTick` instructions; hitting the tick slice suspends execution (`YIELDED_TICK_SLICE`) cleanly until the next server tick. Exceeding `maxTotalInstructions` or `maxTicks` terminates with `budget_exceeded` / `timeout`.
  - **Async action yielding:** long-running host calls (`host.move_to`, `host.container_transfer` when movement is needed, `host.craft`, `host.sleep_ticks`) yield the Cobalt coroutine (`YIELDED_WAITING_ACTION`) with a pending host operation descriptor; `SkillRunAction` ticks the underlying sub-action on the server thread and resumes the coroutine with the structured Lua result table once the sub-action completes or fails.
- **Locked Host API v1 (`SkillHostBridge` + `LuaHostApi`):**
  Resolves all 6 Phase 0 ambiguities from `poc/results.md`:
  1. **`host.container_transfer(from_pos, to_pos, filter, max_count)`:** uses explicit `from_slot` and `to_slot` (0-based integers) inside `filter = { item_id?, from_slot?, to_slot? }`. (Legacy `slot_index` is accepted only when unambiguous — maps to `to_slot` when `from_pos == "inventory"`, `from_slot` when `to_pos == "inventory"` — and logs a step-trace warning.) Returns `{ ok, moved, requested, partial, error?, reason? }`.
  2. **Attempt-counted loop semantics:** every `host.container_transfer` call reports exact `moved` and `requested` counts; skills bound loops by attempts rather than only successful moves.
  3. **Explicit `may_place` semantics:** `host.container_inspect(x, y, z, probe_items?)` returns `{ ok, container_type, pos, slots: [...], error? }` where each slot includes `may_place_mode` (`"unrestricted" | "allow_list" | "read_only"`) and `may_place` (`{ "*" }` when unrestricted, allowed IDs/tags when allow-listed, `{}` strictly for read-only/allow-none slots).
  4. **Standardized empty slot representation:** every slot has `index` (0-based int), `empty` (bool), `item_id` (`nil` when empty, `"mod:item"` when occupied), `count` (`0` when empty), `max_stack` (int `>= 1`), `role` (string), `may_place` (array), `may_place_mode` (string).
  5. **Partial/failed transfer semantics:** `moved > 0 && moved < requested` returns `{ ok = true, partial = true, moved, requested }`; `moved == 0` returns `{ ok = false, partial = false, moved = 0, requested, error = "..." }`, preventing cursor corruption on failure.
  6. **Canonical entry point & Lua-to-JSON conversion (`LuaJsonCodec`):** skills export global `function run(params)` returning `{ ok = bool, summary = string, ... }`. `host.empty_array()` returns a tagged empty table guaranteed to serialize as JSON `[]`; known list fields (`errors`, `missing`, `slots`, `items`, `blocks`) also serialize empty tables as `[]`.
  - **Full `host.*` methods (v1):**
    - `host.log(level, msg)`
    - `host.chat(msg)` (capped by `skills.maxChatMessagesPerRun`)
    - `host.inventory_count(item_id)` (checks inventory + integrated backpacks)
    - `host.storage_search(query)` (delegates to `UnifiedStorageService`)
    - `host.find_blocks(block_id, radius)` (clamped `radius <= 24`, delegates to `WorldScanner`)
    - `host.move_to(x, y, z)` (yielding; delegates to `MoveAction` + `SafetyGuard`)
    - `host.container_inspect(x, y, z, probe_items?)` (delegates to `ContainerInspector` + `SafetyGuard`)
    - `host.container_transfer(from_pos, to_pos, filter, max_count)` (yielding when travel needed; delegates to `ContainerInspector` / `ContainerTransferAction` + `SafetyGuard`)
    - `host.craft(item_id, count)` (yielding; delegates to `CraftAction` + `SafetyGuard`)
    - `host.adapter_call(adapter_id, action, params)` (delegates to `AdapterRegistry.callAdapter` + `SafetyGuard`)
    - `host.sleep_ticks(ticks)` (yielding; clamped `1..600` ticks)
    - `host.state_get(key)` / `host.state_set(key, value)` (per-world `WorldMemoryStore` scoped to `skill_id`)
    - `host.empty_array()` (tagged empty JSON array helper)
    - `host.abort(reason)` (immediate structured abort)

### 2.5 Structured Step-Trace & Diagnostic Environment Snapshot
- **`SkillStepTrace` (pure Java):**
  - Bounded FIFO ring buffer (`maxTraceSteps`, default `50`) recording each `host.*` invocation: `step`, `tick`, `lua_line`, `call`, compact `args`, `ok`, `duration_ticks`, `summary`, `error`.
- **Error Diagnostics (`SkillFailureDiagnostics`):**
  - Captured automatically on Lua runtime error, `host.abort`, timeout, or instruction budget exhaustion:
    - `error_code` (`lua_runtime_error` | `aborted` | `timeout` | `instruction_budget_exceeded` | `invalid_return` | `internal_error`)
    - `error_message`, `lua_line`, `stack_trace`, `source_snippet` (±3 numbered lines around `lua_line`)
    - `step_trace` (recent host call history)
    - `environment_diagnostics` (from `SkillDiagnosticCollector` in Minecraft or stub in offline tests): companion position/dimension/health/food/held item, compact 3×3×3 surrounding blocks & `BlockState` properties, nearby `Capabilities.ItemHandler.BLOCK` slot-count summaries, compact inventory summary (used/free slots + relevant stacks), and last inspected container pos/slot summary.

### 2.6 Server Integration, `ActionRunner`, REST Endpoints, Config & Commands
- **`SkillRunAction` (`dev.aurelia.skills.SkillRunAction`):** implements `CompanionAction` (`type = "skill_run"`), managed inside `ActionRunner` so survival reflexes and combat preempt cleanly, social chat pause applies, and `POST /action/stop` cancels active skills and cleans up sub-actions.
- **`MinecraftSkillHostBridge` (`dev.aurelia.skills.MinecraftSkillHostBridge`):** wires `SkillHostBridge` to live Aurelia services (`UnifiedStorageService`, `WorldScanner`, `LocomotionController`/`MoveAction`, `ContainerInspector`/`ContainerTransferAction`, `CraftAction`, `AdapterRegistry`, `SafetyGuard`, `WorldMemoryStore`, `CompanionSessionManager`). All world mutations go through `SafetyGuard` (FTB Chunks claims, player-block protection, rare-item confirmation lock).
- **Lifecycle Events (`EventQueue`):** `skill_started`, `skill_completed`, `skill_failed` (with full diagnostics), `skill_cancelled`.
- **BrainBridge Endpoints & OpenAPI (`0.7.0`):**
  - `POST /skills/save`: `{ skill_id, mod_id?, mod_version?, title?, description?, source, tags?, params_schema? }` -> validates statically; returns `200` with saved metadata + warnings, or `400` with `validation_errors`.
  - `GET /skills/list`: optional query params `mod_id`, `mod_version`, `tag`, `compatible_only` (`true|false`), `include_source` (`true|false`), `skill_id` (returns matching skills + active run summary + last trace if requested).
  - `POST /skills/run`: `{ skill_id?, source?, params?, max_ticks?, dry_validate_only? }` -> validates and starts `SkillRunAction` (or returns static validation result when `dry_validate_only: true`).
  - `GET/POST /memory/world`: include/mutate `skill_state` section.
- **Common Config (`[skills]` in `AureliaConfig`):**
  - `enabled` (default `true`)
  - `instructionsPerTick` (default `50000`, range `1000..500000`)
  - `maxTotalInstructions` (default `20000000`, range `10000..500000000`)
  - `defaultMaxTicks` (default `6000`, range `20..72000`)
  - `maxTraceSteps` (default `50`, range `10..200`)
  - `maxChatMessagesPerRun` (default `10`, range `0..50`)
- **Operator Commands (`MuseCommands`):**
  - `/muse skills list` — prints count and IDs of saved global skills.
  - `/muse skills status` — prints currently running skill (ticks/instructions/step count) or last completed/failed run summary.
  - `/muse skills stop` — cancels an active skill run cleanly.

## 3. Out of Scope

- Blueprint format (geometric primitives + palette + overrides), schematic parsers (`.nbt`/`.litematic`/`.schem`), Bill of Materials (BOM), palette remapping, anti-crash build checkpoints, and client 3D Ghost Preview (`m11-blueprint-schematics-builder`).
- Wave 2 mod adapters and `capture_player_view()` (Phase 5).
- Multi-skill parallel execution (single-slot `ActionRunner` runs one active skill at a time, consistent with Aurelia's action architecture).
- Auto-saving or auto-executing skills without an explicit `POST /skills/save` / `POST /skills/run` request from Muse.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `build.gradle` | edit | Add SquidDev Maven repository and `cc.tweaked:cobalt` (`implementation`, `jarJar`, `additionalRuntimeClasspath`) |
| `src/main/java/dev/aurelia/skills/SkillRecord.java` | create | Pure-Java immutable DTOs for skill metadata, validation results, run summaries, and failure diagnostics |
| `src/main/java/dev/aurelia/skills/SkillStore.java` | create | Pure-Java atomic global skill store under `config/aurelia/skills/` keyed by `mod_id` + `mod_version` + `skill_id` |
| `src/main/java/dev/aurelia/skills/LuaStaticValidator.java` | create | Pure-Java Cobalt syntax compiler + static security/entry-point/`host.*` validator |
| `src/main/java/dev/aurelia/skills/LuaJsonCodec.java` | create | Pure-Java bidirectional Gson <-> Cobalt `LuaValue` converter with unambiguous `empty_array` handling |
| `src/main/java/dev/aurelia/skills/SkillStepTrace.java` | create | Pure-Java bounded ring buffer of `host.*` calls + source-snippet extractor |
| `src/main/java/dev/aurelia/skills/SkillHostBridge.java` | create | Pure-Java host bridge & diagnostic collector interfaces decoupling Cobalt VM from Minecraft |
| `src/main/java/dev/aurelia/skills/LuaSandboxEngine.java` | create | Pure-Java Cobalt Lua 5.2 sandboxed coroutine engine with per-tick/total instruction budgets and yielding `host.*` bindings |
| `src/main/java/dev/aurelia/skills/SkillDiagnosticCollector.java` | create | Minecraft server-side collector for 3×3×3 blocks, `IItemHandler` capabilities, companion vitals, and inventory summary on error |
| `src/main/java/dev/aurelia/skills/MinecraftSkillHostBridge.java` | create | Server-side implementation of `SkillHostBridge` routing every `host.*` call through Aurelia services & `SafetyGuard` |
| `src/main/java/dev/aurelia/skills/SkillRunAction.java` | create | `CompanionAction` wrapper stepping `LuaSandboxEngine` at 20 TPS inside `ActionRunner` and publishing lifecycle events |
| `src/main/java/dev/aurelia/memory/WorldMemoryStore.java` | edit | Add bounded per-world `skill_state` section (`getSkillState`, `setSkillState`, `clearSkillState`) |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[skills]` configuration section and clamped resolvers |
| `src/main/java/dev/aurelia/command/MuseCommands.java` | edit | Add `/muse skills <list|status|stop>` subcommands |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add skill save/run/list request DTOs and `WorldOperations` callbacks |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Add `POST /skills/save`, `GET /skills/list`, `POST /skills/run`, and `skill_state` support on `/memory/world` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Own `SkillStore`, wire `startSkillRun` / `saveSkill` / `listSkills` / `stopSkill`, and wire `skill_state` in `/memory/world` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Pass `[skills]` config suppliers and wire skill `WorldOperations` callbacks |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Bump to `0.7.0`, document `/skills/save`, `/skills/list`, `/skills/run`, `skill_state`, and `skill_*` events |
| `src/test/java/dev/aurelia/skills/SkillStoreTest.java` | create | Unit tests for atomic global persistence, mod+version compatibility matching, bounds, and corrupt-file recovery |
| `src/test/java/dev/aurelia/skills/LuaStaticValidatorTest.java` | create | Unit tests for syntax errors, forbidden globals/APIs, entry-point check, unknown `host.*` calls, and warnings |
| `src/test/java/dev/aurelia/skills/LuaSandboxEngineTest.java` | create | Unit tests for sandbox escape blocking, tick-slicing (`while true` never hangs), instruction/tick budget caps, yielding async host calls, `empty_array` JSON encoding, and structured `step-trace` failure diagnostics |
| `src/test/java/dev/aurelia/skills/CobaltBenchmarkSkillsTest.java` | create | Re-verifies all 3 Phase 0 benchmark skills (Smelt/Gather Loop, Container Upgrade via Introspection, Bounded Chest Sorter) directly on Cobalt |
| `src/test/java/dev/aurelia/memory/WorldMemoryStoreTest.java` | edit | Add unit tests for per-world `skill_state` persistence, scoping, bounds, and clear/delete |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add offline HTTP tests for `POST /skills/save`, `GET /skills/list`, `POST /skills/run`, and validation errors |

## 5. Architecture / Contract Impact

- **Locked decisions affected:** none (implements the locked **Lua on Cobalt** runtime, static validation, structured diagnostic *step-trace*, global `mod_id` + version skill store, and per-world spatial/skill state from `_shared/decisions.md` and `_shared/subsystems-advanced.md`).
- **API contract impact:** implements the already-contracted endpoints `POST /skills/save`, `POST /skills/run`, and `GET /skills/list`, and extends `GET/POST /memory/world` with the `skill_state` section; bumps `aurelia-openapi.yaml` to `0.7.0`.
- **Phase 0 contract ambiguities resolved:** locks all 6 items from `poc/results.md` (`from_slot`/`to_slot`, attempt-counted bounds, `may_place_mode`, standardized empty slots, partial-move flags, and `run(params)` + `host.empty_array()`).

## 6. Verification Plan (for `02_deliver`)

1. **Offline unit tests & build:** `./gradlew.bat test build` — verify all existing and new test suites (`SkillStoreTest`, `LuaStaticValidatorTest`, `LuaSandboxEngineTest`, `CobaltBenchmarkSkillsTest`, `WorldMemoryStoreTest`, `BrainBridgeServerTest`) pass with 0 failures and 0 client-only imports in server-safe packages.
2. **Live NeoForge 1.21.1 dedicated server verification (`./gradlew.bat runServer`):**
   - Boot with 0 extra mods; verify 0 Aurelia errors and `GET /openapi.yaml` serves `0.7.0` including `/skills/*`.
   - Test `POST /skills/save` rejection on invalid syntax and forbidden globals (`os.execute`, `io.open`, `require`), returning HTTP `400` with exact line numbers.
   - Save a real container-inspection + stateful-counter Lua skill via `POST /skills/save` (`mod_id: "vanilla"`, `mod_version: "*"`), verify `GET /skills/list` returns it and it persists on disk under `config/aurelia/skills/`.
   - Join Muse (`POST /session/join`), place a chest with items, execute the skill via `POST /skills/run`, and verify `GET /events/wait` receives `skill_started` -> `skill_completed`, real container items moved, and `host.state_set` persisted into `<world>/data/aurelia_world_memory.json` (readable via `GET /memory/world`).
   - Run an intentional failing Lua skill (runtime error / `host.abort`) and an infinite-loop Lua skill (`while true do end`), verifying: (a) server TPS stays responsive (tick-sliced), (b) infinite loop terminates cleanly with `instruction_budget_exceeded` / `timeout`, and (c) `skill_failed` event contains exact `lua_line`, `source_snippet`, `step_trace`, and live `environment_diagnostics` (3×3×3 blocks, `IItemHandler` capability info, inventory summary).
   - Verify `/muse skills list`, `/muse skills status`, and `/muse skills stop` in server console/commands.
   - Verify `SafetyGuard` blocks a skill attempting to withdraw from a protected container or spend a rare item without `/muse trust`.
3. **Workspace integrity:** run `python -I _tools/index.py _shared milestones` and `python -I _tools/links.py`, and update impacted `map/` cards before closing.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
