# Delivery Summary - m10-lua-skill-runtime

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Bundled Cobalt Lua 5.2 runtime (`cc.tweaked:cobalt:0.9.3`):** added SquidDev Maven and wired `implementation`, NeoForge `jarJar`, and `additionalRuntimeClasspath` in `build.gradle` so Cobalt ships inside the mod JAR with zero external runtime setup.
- **Pure-Java sandboxed skill engine & static validator:**
  - `LuaSandboxEngine` runs skills inside a Cobalt `LuaThread` coroutine stripped of `os`, `io`, `package`, `require`, `dofile`, `loadfile`, `load`, `loadstring`, `debug`, `collectgarbage`, `luajava`, `setfenv`, `getfenv`, `coroutine`, and `string.dump`, with protected `stringMetatable` and a read-only `host` proxy.
  - Enforces per-tick instruction slicing (`skills.instructionsPerTick`) and total caps (`maxTotalInstructions`, `maxTicks`) via Cobalt `DebugHook` + `InterruptAction.SUSPEND` (uncatchable by `pcall`), and yields cleanly across multi-tick host operations (`host.move_to`, `host.container_transfer`, `host.craft`, `host.sleep_ticks`).
  - `LuaStaticValidator` compiles Lua source via Cobalt without executing bytecode, rejects syntax errors, forbidden globals/APIs, missing `function run(params)`, and unknown `host.*` methods with line numbers, and emits non-blocking warnings for dynamic `host[...]` lookups, legacy `slot_index`, and unbounded `while true` loops.
  - Locked all 6 Phase 0 contract ambiguities (`from_slot`/`to_slot`, attempt-counted bounds, `may_place_mode`/`may_place`, standardized empty slots, partial-move flags, and `run(params)` + `host.empty_array()` via `LuaJsonCodec`).
- **Structured `step-trace` failure diagnostics:** `SkillStepTrace` and `SkillDiagnosticCollector` emit rich `skill_failed` events (and persist `last_run.diagnostics`) containing `lua_line`, `stack_trace`, numbered `±3` `source_snippet`, recent `host.*` `step_trace`, companion vitals, 3×3×3 blocks/states, nearby `IItemHandler` summaries, inventory occupancy, and last inspected container.
- **Global skill library & per-world `skill_state`:** `SkillStore` persists global skills atomically under `config/aurelia/skills/` keyed by `(mod_id, mod_version, skill_id)` with mod-compatibility matching; `WorldMemoryStore` adds bounded per-world `skill_state` (`host.state_get`/`host.state_set`, plus `GET/POST /memory/world`).
- **Server integration, BrainBridge `/skills/*`, OpenAPI `0.7.0`, config & commands:** wired `SkillRunAction` into `ActionRunner`, `MinecraftSkillHostBridge` through `SafetyGuard`, `[skills]` config in `AureliaConfig`, `/muse skills <list|status|stop>` in `MuseCommands`, and `POST /skills/save`, `GET /skills/list`, `POST /skills/run` in `BrainBridgeServer` & `aurelia-openapi.yaml` (`0.7.0`).

## Files Created or Changed

- `build.gradle` — added SquidDev Maven and `cc.tweaked:cobalt:0.9.3` (`implementation`, `jarJar`, `additionalRuntimeClasspath`)
- `src/main/java/dev/aurelia/skills/SkillRecord.java` — pure-Java immutable skill metadata, validation, run config, and failure diagnostic DTOs
- `src/main/java/dev/aurelia/skills/SkillStore.java` — atomic global skill store under `config/aurelia/skills/` with mod+version compatibility matching
- `src/main/java/dev/aurelia/skills/LuaStaticValidator.java` — Cobalt syntax checker + comment/string-aware Lua static security & Host API v1 validator
- `src/main/java/dev/aurelia/skills/LuaJsonCodec.java` — bidirectional Gson/Java <-> Cobalt `LuaValue` codec with metatable-tagged `empty_array()`
- `src/main/java/dev/aurelia/skills/SkillStepTrace.java` — bounded `host.*` ring buffer and numbered `±3` source-snippet extractor
- `src/main/java/dev/aurelia/skills/SkillHostBridge.java` — pure-Java host bridge contract decoupling Cobalt VM from Minecraft
- `src/main/java/dev/aurelia/skills/LuaSandboxEngine.java` — sandboxed Cobalt coroutine engine with tick slicing, instruction/tick budgets, and Host API v1 bindings
- `src/main/java/dev/aurelia/skills/SkillDiagnosticCollector.java` — live server-side 3×3×3 block, `IItemHandler`, vitals, and inventory diagnostic collector
- `src/main/java/dev/aurelia/skills/MinecraftSkillHostBridge.java` — live server-side `SkillHostBridge` routing all `host.*` calls through Aurelia services and `SafetyGuard`
- `src/main/java/dev/aurelia/skills/SkillRunAction.java` — `CompanionAction` (`skill_run`) ticking Cobalt sessions at 20 TPS inside `ActionRunner`
- `src/main/java/dev/aurelia/memory/WorldMemoryStore.java` — added bounded per-world `skill_state` section
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `[skills]` config section and clamped resolvers
- `src/main/java/dev/aurelia/command/MuseCommands.java` — added `/muse skills <list|status|stop>` subcommands
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added skill DTOs, `skill_state` mutation fields, and `WorldOperations` callbacks
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — added `POST /skills/save`, `GET /skills/list`, `POST /skills/run`, and `skill_state` `/memory/world` handling
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — wired `SkillStore`, skill execution lifecycle, and `skill_state` mutations
- `src/main/java/dev/aurelia/AureliaMod.java` — wired `config/aurelia/skills/`, `[skills]` config suppliers, and skill `WorldOperations`
- `src/main/resources/openapi/aurelia-openapi.yaml` — bumped to `0.7.0` with `/skills/*`, `skill_state`, and `skill_*` event schemas
- `src/test/java/dev/aurelia/skills/{SkillStoreTest,LuaStaticValidatorTest,LuaSandboxEngineTest,CobaltBenchmarkSkillsTest}.java` — unit & Phase 0 benchmark tests on Cobalt
- `src/test/java/dev/aurelia/memory/WorldMemoryStoreTest.java` & `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — added `skill_state` and `/skills/*` tests
- `map/objects/engine/lua-skill-runtime.md`, `map/effects/CONTEXT.md`, and impacted `map/objects/**` cards — updated codebase map

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `./gradlew.bat test build`: 118 tests across 27 suites, 0 failures, 0 client-only imports in server-safe packages, `cobalt-0.9.3.jar` verified inside `META-INF/jarjar/`.
  - Live NeoForge 1.21.1 dedicated server (`./gradlew.bat runServer`, 0 extra mods, 0 Aurelia errors): verified OpenAPI `0.7.0`, HTTP `400` static validation rejections with exact line numbers, global skill persistence & real chest withdrawal (`moved=4`, `errors=[]`), `skill_state` persistence in `aurelia_world_memory.json`, `skill_failed` diagnostics (`lua_line=5`, snippet, `step_trace`, 3×3×3 blocks, `IItemHandler`), tick-sliced infinite loop (`GET /world/state` responded in `77.5ms` -> `timeout`), `SafetyGuard` rare-item block (`rare_item_protected`), and `/muse skills list|status|stop`.

## Deviations & Follow-Ups

- Deviations from `spec.md`: none.
- Follow-ups for next milestones:
  - `m11-blueprint-schematics-builder` (unified Blueprint format, `.nbt`/`.litematic`/`.schem` parsers, BOM, palette remapping, checkpoints, client 3D Ghost Preview).
  - Phase 5 Wave 2 mega-mod adapters (`StorageNetworkAdapter`, `MekanismAdapter`, `IronsSpellsAdapter`, `ArsNouveauAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter`) and `capture_player_view()`.
