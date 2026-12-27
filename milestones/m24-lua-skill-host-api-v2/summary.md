# Delivery Summary - m24-lua-skill-host-api-v2

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Expanded the Cobalt Lua 5.2 skill runtime from Host API v1 (15 methods) to **Host API v2 (25 methods)** while keeping 100% backwards compatibility with all existing v1 skills and all stripped `FORBIDDEN_GLOBALS`.
- Added 5 synchronous `host.*` bindings in `LuaSandboxEngine` + `MinecraftSkillHostBridge`:
  - `host.inspect_block(x, y, z, opts?)` (delegating to `BlockInspector.inspect`, defaulting `include_nbt = false`, `include_container_data = true`).
  - `host.click_menu_button(x, y, z, button_id, opts?)` (validating `0..1024`, delegating to `ContainerInspector.clickMenuButton`).
  - `host.select_slot(slot)` (`0..8`, allowing empty slots via `EquipAction.selectHotbarSlot`).
  - `host.drop_item(opts)` (delegating to `DropAction.execute`).
  - `host.knowledge_recipe(item_id, opts?)` (read-only lookup against `ModpackKnowledgeService.searchRecipes`, `limit` clamped `1..25`).
- Added 5 yielding multi-tick `host.*` bindings (`ResumableVarArgFunction` -> `PendingHostOperation` -> `ActionBackedOperation`) without replacing `SkillRunAction` in `ActionRunner`:
  - `host.place_block(opts)` (`PlaceBlockAction`)
  - `host.mine_block(targets, opts?)` (`MineAction`, capped at 64 targets)
  - `host.interact_block(opts)` (`InteractAction`, supporting `face`, `hand`, `sneak`, `hit_offset` validated in `[0.0, 1.0]`, `entity_id`, and optional FTB Ultimine)
  - `host.use_item(opts?)` (`UseItemAction`, `hold_ticks` `0..200`)
  - `host.build_blueprint(opts)` (`BlueprintManager.prepareSkillBuild(...)` supporting saved `blueprint_id` or `inline_blueprint` compiled via `BlueprintPrimitiveCompiler`).
- Added `[skills].directBlueprintMaxBlocks` (default `64`, range `0..1024`) in `AureliaConfig` and pure-Java `SkillHostBridge.allowDirectBlueprint(...)` policy. Small blueprints execute directly inside the skill when `SafetyGuard` permits; larger blueprints broadcast a Ghost Preview and return `{ ok: false, error: "confirmation_required", requires_confirmation: true, preview_id, confirmation_id, total_blocks, direct_limit }` when untrusted/unapproved.
- Kept `SkillHostBridge` backwards-compatible with safe `default` implementations for all 10 new methods so existing offline v1 test doubles compile untouched.
- Updated `LuaStaticValidator` and `LuaSandboxEngine` unknown-method diagnostics to reference `Host API v2`.
- Bumped `mod_version` (`gradle.properties`) and OpenAPI `info.version` (`aurelia-openapi.yaml`) to `1.5.0`, documented all 25 Host API v2 methods and `directBlueprintMaxBlocks`, and synced `_shared/subsystems-advanced.md` plus impacted `map/` cards.

## Files Created or Changed

- `src/main/java/dev/aurelia/skills/LuaStaticValidator.java` — expanded `ALLOWED_HOST_METHODS` to 25 and updated diagnostics to `Host API v2`
- `src/main/java/dev/aurelia/skills/SkillHostBridge.java` — added pure-Java spec records, `allowDirectBlueprint(...)`, and 10 safe `default` v2 methods
- `src/main/java/dev/aurelia/skills/LuaSandboxEngine.java` — bound 5 sync + 5 yielding Host API v2 `host.*` functions with argument validation and `step_trace` recording
- `src/main/java/dev/aurelia/skills/MinecraftSkillHostBridge.java` — wired all 10 v2 methods to live Aurelia services/actions via overloaded constructor
- `src/main/java/dev/aurelia/builder/BlueprintManager.java` — added `prepareSkillBuild(...)` supporting saved/inline blueprints and `directBlueprintMaxBlocks` Ghost Preview gating without calling `actionRunner.start(...)`
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `[skills].directBlueprintMaxBlocks` (default `64`, clamped `0..1024`)
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — added `setSkillsDirectBlueprintMaxBlocksSupplier(...)` and passed `blueprintManager`, `knowledgeServiceSupplier`, direct limit, and trust supplier into `MinecraftSkillHostBridge`
- `src/main/java/dev/aurelia/AureliaMod.java` — wired `AureliaConfig::resolvedSkillsDirectBlueprintMaxBlocks` into `CompanionSessionManager`
- `gradle.properties` — bumped `mod_version` to `1.5.0`
- `src/main/resources/openapi/aurelia-openapi.yaml` — bumped `info.version` to `1.5.0` and documented Host API v2 in `/skills/save` and `/skills/run`
- `src/test/java/dev/aurelia/skills/LuaHostApiV2Test.java` — added 7 offline JUnit 5 tests for Host API v2 bindings, bounds, v1 defaults, direct blueprint threshold, multiblock/wrenching benchmark, and cancellation
- `src/test/java/dev/aurelia/skills/LuaStaticValidatorTest.java` — verified 25-method allow-list and `Host API v2` unknown-method diagnostic
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — updated OpenAPI version assertions to `1.5.0`
- `_shared/subsystems-advanced.md`, `map/objects/engine/lua-skill-runtime.md`, `map/objects/engine/blueprint-builder.md`, `map/objects/core/config-and-commands.md`, `map/effects/CONTEXT.md` — synced architecture docs and system map

## Verification Results

- `check.md` verdict: `pass`
- Pure-Java isolation: `0` forbidden imports across `LuaStaticValidator.java`, `SkillHostBridge.java`, and `LuaSandboxEngine.java`.
- Gradle build & tests: `.\gradlew.bat test build --no-daemon` passed (`suites=58 tests=268 failures=0 errors=0 skipped=0`).
- Live NeoForge 1.21.1 dedicated server smoke test: `OPENAPI 1.5.0`, all Host API v2 bindings executed end-to-end (`recipe_indexed=true`, `small_placed=4`, default vs opt-in `include_nbt`, `interact_block` with `sneak` + `hit_offset`, stonecutter `click_menu_button`, `drop_item`, `use_item`, `mine_block`), 75-block inline blueprint returned `confirmation_required` with preview/confirmation IDs (`direct_limit=64`), and `run/logs/latest.log` showed `0` Aurelia errors/warnings.

## Deviations & Follow-Ups

- Deviations from `spec.md`:
  - Wired `skillsDirectBlueprintMaxBlocksSupplier` into `CompanionSessionManager` via `setSkillsDirectBlueprintMaxBlocksSupplier(...)` (defaulting to `() -> 64`) instead of adding another 50-parameter constructor overload, preserving all existing constructor signatures.
  - Fixed a live bug found during the first smoke run: `ModpackKnowledgeService.envelope(st)` uses key `index_status` (not `status`), so `MinecraftSkillHostBridge.knowledgeRecipe(...)` now checks `raw.getOrDefault("index_status", raw.get("status"))` so `indexed` accurately reports `true` once ready.
- Follow-ups for next milestones:
  - Note: `AureliaMod.MOD_VERSION` constant is still `"1.0.0"` (reported in `/health` `mod_version`), while `gradle.properties` and OpenAPI `info.version` are `1.5.0`; consider reading `MOD_VERSION` from mod metadata in a future cleanup if desired.
  - `BuildBlueprintAction` `pauseWithReason(...)` currently returns `ActionTickResult.completed(...)` with `status: "paused"` (e.g., when missing materials); Lua callers inspecting `small.status` can detect pauses, and a future refinement could surface a dedicated flag if needed.
