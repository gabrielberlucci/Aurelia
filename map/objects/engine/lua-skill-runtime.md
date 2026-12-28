---
type: object
title: Lua Skill Runtime and Global Skill Store
description: Sandboxed Cobalt Lua 5.2 tick-sliced skill runtime, static validator, step-trace diagnostics, and global skill store
cluster: engine
universe: live
status: verified
verified: 2026-12-27 (commit 725b009 on main)
entity: src/main/java/dev/aurelia/skills/LuaSandboxEngine.java
---

# Lua Skill Runtime and Global Skill Store

Sandboxed **Lua 5.2 / Cobalt (`cc.tweaked:cobalt:0.9.3`)** skill execution subsystem providing static pre-validation, tick-sliced instruction budgets, yielding async `host.*` bindings (Host API v2+, 27 methods), structured `step-trace` failure diagnostics, and an atomic global skill library keyed by `(mod_id, mod_version, skill_id)`.

## Why this shape

Separating the pure-Java Cobalt core (`SkillRecord`, `SkillStore`, `LuaStaticValidator`, `LuaJsonCodec`, `SkillStepTrace`, `SkillHostBridge`, `LuaSandboxEngine`) from Minecraft adapters (`SkillDiagnosticCollector`, `MinecraftSkillHostBridge`, `SkillRunAction`) lets all sandbox security checks, tick-slicing tests, and all 3 Phase 0 benchmark skills run offline in JUnit 5, while wrapping live runs as a `CompanionAction` inside `ActionRunner` preserves 20 TPS survival/combat preemption, social pause, and `/action/stop`.

## Shape

- **Cobalt sandbox (`LuaSandboxEngine`):** strips `os`, `io`, `package`, `require`, `dofile`, `loadfile`, `load`, `loadstring`, `debug`, `collectgarbage`, `luajava`, `setfenv`, `getfenv`, `coroutine`, and `string.dump`; protects `stringMetatable` and wraps `host` in a read-only proxy; uses a `DebugHook` instruction counter + `InterruptAction.SUSPEND` so `while true do end` (even inside `pcall`) yields cleanly at `skills.instructionsPerTick` and terminates on `maxTotalInstructions` / `maxTicks`.
- **Static pre-validation (`LuaStaticValidator`):** compiles via Cobalt `LoadState.load` without executing bytecode, runs a comment/string-aware Lua lexer blocking forbidden APIs, enforces top-level `function run(params)`, checks `host.*` calls against the 27-method allow-list, and emits non-blocking warnings.
- **Locked Host API v2+ (`SkillHostBridge`, `MinecraftSkillHostBridge`, & `LuaJsonCodec`):** preserves all 15 v1 bindings and adds 7 synchronous (`inspect_block`, `click_menu_button`, `select_slot`, `drop_item`, `knowledge_recipe`, `inspect_block_api`, `invoke_block_api`) plus 5 yielding multi-tick bindings (`place_block`, `mine_block` max 64 targets, `interact_block` with `hit_offset`/`sneak`/`hand`/`face`/`entity_id`/`ultimine`, `use_item` `hold_ticks` `0..200`, and `build_blueprint` gated by `[skills].directBlueprintMaxBlocks`, default `64`, ticking via `BlueprintManager.prepareSkillBuild(...)` inside `ActionBackedOperation` without replacing `SkillRunAction`). Provides safe `default` methods on `SkillHostBridge` so offline v1 test doubles remain source-compatible; routes all world mutations through `SafetyGuard` (and mod API mutators through `ModApiBridge`).
- **Diagnostics (`SkillStepTrace` & `SkillDiagnosticCollector`):** records recent `host.*` calls in a bounded ring buffer and captures `lua_line`, `stack_trace`, `±3` numbered `source_snippet`, companion vitals, 3×3×3 blocks/states, nearby `IItemHandler` summaries, inventory occupancy, and last inspected container on `skill_failed`.
- **Persistence (`SkillStore` & `WorldMemoryStore.skill_state`):** global skills persist atomically under `config/aurelia/skills/` (`skills_index.json` + `<skill_id>.lua`), while per-world `host.state_get`/`host.state_set` persists in `<world>/data/aurelia_world_memory.json`.

Citations: `src/main/java/dev/aurelia/skills/LuaSandboxEngine.java:1-50`, `src/main/java/dev/aurelia/skills/LuaStaticValidator.java:1-60`, `src/main/java/dev/aurelia/skills/SkillStore.java:1-55`, `src/main/java/dev/aurelia/skills/MinecraftSkillHostBridge.java:1-60`, `src/main/java/dev/aurelia/skills/SkillRunAction.java:1-55`

## Connected to

- **owns:** `config/aurelia/skills/skills_index.json`, `config/aurelia/skills/<skill_id>.lua`, `LuaSandboxEngine.SkillExecutionSession`, `SkillStepTrace`
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md) (owns `SkillStore` and launches `SkillRunAction`)
- **joins:** [ActionRunner and CompanionActions](action-runner-and-actions.md), [SafetyGuard](safety-guard.md), [Blueprint Builder](blueprint-builder.md), [ContainerInspector](../storage-memory/container-inspector.md), [UnifiedStorageService](../storage-memory/unified-storage-service.md), [WorldMemoryStore](../storage-memory/world-memory-store.md), [AdapterRegistry](../providers-adapters/adapter-registry.md), [ModpackKnowledgeService](../core/modpack-knowledge.md), [BrainBridgeServer](../core/brain-bridge-server.md)
- **looks-like-but-is-not:** `poc/sandbox-benchmark/prompts.md` (Phase 0 benchmark prompts that motivated Cobalt selection)

## If you change this

- **Hits:** `LuaStaticValidator.ALLOWED_HOST_METHODS`, `LuaSandboxEngine` `host.*` proxy bindings, `MinecraftSkillHostBridge`, `BrainBridgeServer` (`/skills/*`), `aurelia-openapi.yaml`, `AureliaConfig` (`[skills]`), `AureliaCommands` (`/aurelia skills`), and `skills/*Test`.
- **Does not hit:** `AureliaClientMod`, mixins, or `IdentityStore`.

## Surfaces

| Surface | Role |
|---|---|
| `POST /skills/save`, `GET /skills/list`, `POST /skills/run` | saves, lists, dry-validates, and runs Lua skills |
| `/aurelia skills <list\|status\|stop>` | operator console inspection and cancellation |
| `EventQueue` (`skill_started`, `skill_completed`, `skill_failed`, `skill_cancelled`) | streams lifecycle and failure diagnostics to Muse |

## See

- Engine: [LuaSandboxEngine.java](../../../src/main/java/dev/aurelia/skills/LuaSandboxEngine.java)
- Validator: [LuaStaticValidator.java](../../../src/main/java/dev/aurelia/skills/LuaStaticValidator.java)
- Store: [SkillStore.java](../../../src/main/java/dev/aurelia/skills/SkillStore.java)
- Bridge & Action: [MinecraftSkillHostBridge.java](../../../src/main/java/dev/aurelia/skills/MinecraftSkillHostBridge.java), [SkillRunAction.java](../../../src/main/java/dev/aurelia/skills/SkillRunAction.java)
- Tests: [LuaHostApiV2Test.java](../../../src/test/java/dev/aurelia/skills/LuaHostApiV2Test.java), [LuaSandboxEngineTest.java](../../../src/test/java/dev/aurelia/skills/LuaSandboxEngineTest.java), [CobaltBenchmarkSkillsTest.java](../../../src/test/java/dev/aurelia/skills/CobaltBenchmarkSkillsTest.java), [LuaStaticValidatorTest.java](../../../src/test/java/dev/aurelia/skills/LuaStaticValidatorTest.java), [SkillStoreTest.java](../../../src/test/java/dev/aurelia/skills/SkillStoreTest.java)
