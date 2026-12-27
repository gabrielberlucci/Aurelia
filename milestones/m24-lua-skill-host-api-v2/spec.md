# Spec - m24-lua-skill-host-api-v2

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `LuaStaticValidator.ALLOWED_HOST_METHODS` expands from 15 (Host API v1) to **25** (Host API v2), adding `inspect_block`, `click_menu_button`, `select_slot`, `drop_item`, `knowledge_recipe`, `place_block`, `mine_block`, `interact_block`, `use_item`, and `build_blueprint` while keeping 100% backwards compatibility with all existing Host API v1 skills and forbidden-global sandbox checks.
- [ ] `LuaSandboxEngine` exposes all 10 new read-only `host.*` bindings:
  - 5 synchronous bindings (`inspect_block`, `click_menu_button`, `select_slot`, `drop_item`, `knowledge_recipe`) that validate arguments, record bounded entries in `SkillStepTrace`, and return Lua tables via `LuaJsonCodec`.
  - 5 yielding multi-tick bindings (`place_block`, `mine_block`, `interact_block`, `use_item`, `build_blueprint`) that suspend the Cobalt coroutine across 20 TPS `PendingHostOperation` ticks without replacing `SkillRunAction` in `ActionRunner`, cancelling cleanly on timeout, `/action/stop`, or survival/combat preemption.
- [ ] `host.inspect_block(x, y, z, opts?)` defaults `include_nbt` to `false` (matching `m23`) and exposes `block_state`, `capabilities_by_face`, `container_data`, and opt-in bounded `nbt`.
- [ ] `host.interact_block(opts)` supports `face`, `hand`, `sneak`, `hit_offset` (`{x, y, z}` validated in `[0.0, 1.0]`), `entity_id`, and optional FTB Ultimine fields, enabling Lua skills to hammer multiblocks (Immersive Engineering) and wrench exact pipe/cable arms (Pipez, Mekanism, EnderIO, AE2).
- [ ] `host.knowledge_recipe(item_id, opts?)` performs a lock-free read-only lookup against `ModpackKnowledgeService.searchRecipes(...)` (returning `{ ok, indexed, count, recipes }`) so Lua skills can query modded recipes dynamically without hardcoding ingredients.
- [ ] `host.build_blueprint(opts)` supports both saved `blueprint_id` and self-contained `inline_blueprint` (`primitives` + `palette` + `overrides` compiled via `BlueprintPrimitiveCompiler`) and enforces the configurable `[skills].directBlueprintMaxBlocks` threshold (default `64`, range `0..1024`):
  - Blueprints with `blockCount <= directBlueprintMaxBlocks` build directly inside the skill when `SafetyGuard` (FTB Chunks claims + player-block protection) permits.
  - Blueprints with `blockCount > directBlueprintMaxBlocks` require `/aurelia trust` or an approved `confirmation_id` (and broadcast a client 3D Ghost Preview + return `{ ok: false, error: "confirmation_required", requires_confirmation: true, preview_id, confirmation_id }` when unapproved).
- [ ] `SkillHostBridge` provides safe `default` implementations for all 10 new methods so existing offline test doubles remain source-compatible, while new offline JUnit 5 tests (`LuaHostApiV2Test`) verify static validation, argument bounds, `step_trace` logging, tick-yielding, small-vs-large blueprint confirmation gating, and an end-to-end modded multiblock + wrenching + machine inspection benchmark skill.
- [ ] `./gradlew.bat test build --no-daemon` passes cleanly; live vanilla `./gradlew.bat runServer --no-daemon` verifies Lua Host API v2 end-to-end with `0` Aurelia errors; `gradle.properties` (`mod_version`) and `aurelia-openapi.yaml` (`info.version`) are bumped to `1.5.0`, and impacted `map/` cards are synced.

## 2. In Scope

### 2.1 Static Validator & Host API v2 Allow-List (`LuaStaticValidator`)
- Expand `ALLOWED_HOST_METHODS` from 15 to 25 methods:
  - Keep all 15 v1 methods untouched: `log`, `chat`, `inventory_count`, `storage_search`, `find_blocks`, `move_to`, `container_inspect`, `container_transfer`, `craft`, `adapter_call`, `sleep_ticks`, `state_get`, `state_set`, `empty_array`, `abort`.
  - Add 10 v2 methods: `inspect_block`, `click_menu_button`, `select_slot`, `drop_item`, `knowledge_recipe`, `place_block`, `mine_block`, `interact_block`, `use_item`, `build_blueprint`.
- Keep all `FORBIDDEN_GLOBALS` (`os`, `io`, `package`, `require`, `dofile`, `loadfile`, `load`, `loadstring`, `debug`, `collectgarbage`, `luajava`, `setfenv`, `getfenv`) permanently blocked.
- Update unknown host method diagnostics to reference `Host API v2` consistently (updating any existing unit tests that assert the exact error string).

### 2.2 Pure-Java `SkillHostBridge` Contract Expansion
- Add typed pure-Java request records and `default` methods to `SkillHostBridge` (zero Minecraft/NeoForge/SLF4J imports):
  - `Map<String, Object> inspectBlock(int x, int y, int z, String dimension, boolean includeNbt, boolean includeContainerData)`
  - `Map<String, Object> clickMenuButton(int x, int y, int z, String dimension, int buttonId, String confirmationId)`
  - `Map<String, Object> selectSlot(int slot)`
  - `Map<String, Object> dropItem(DropSpec spec)`
  - `Map<String, Object> knowledgeRecipe(String itemId, String recipeType, int limit)`
  - `PendingHostOperation startPlaceBlock(PlaceSpec spec)`
  - `PendingHostOperation startMineBlock(MineSpec spec)`
  - `PendingHostOperation startInteractBlock(InteractSpec spec)`
  - `PendingHostOperation startUseItem(UseItemSpec spec)`
  - `PendingHostOperation startBuildBlueprint(BuildBlueprintSpec spec)`
- Add pure-Java `SkillBlueprintPolicy` (or helper method in `SkillRecord` / `LuaSandboxEngine`) validating `directBlueprintMaxBlocks` threshold decisions (`allowDirect(int blockCount, int directLimit, boolean trustedMode, boolean requirePreviewConfirmation, boolean confirmationApproved)`).

### 2.3 Cobalt Sandbox Bindings (`LuaSandboxEngine`)
- Wire all 10 new methods onto the read-only `host` proxy table inside `SkillExecutionSession`:
  - **Synchronous bindings:**
    1. `host.inspect_block(x, y, z, opts?)` — `opts`: `{ dimension?, include_nbt? (default false), include_container_data? (default true) }`.
    2. `host.click_menu_button(x, y, z, button_id, opts?)` — validates `button_id` via `BlockInspectionSupport` (`0..1024`); `opts`: `{ dimension?, confirmation_id? }`.
    3. `host.select_slot(slot)` — validates integer `0..8`; returns `{ ok, slot, previous_slot, empty, item }`.
    4. `host.drop_item(opts)` — `{ item_id?, inventory_slot?, count?, drop_all?, toward_player?, confirmation_id? }` (requires `item_id` or `inventory_slot`).
    5. `host.knowledge_recipe(item_id, opts?)` — `item_id` non-blank string; `opts`: `{ recipe_type?, limit? (clamped 1..25, default 10) }`.
  - **Yielding multi-tick bindings (`ResumableVarArgFunction` using the existing `yieldForOperation(...)` pattern):**
    6. `host.place_block(opts)` — `{ item_id, pos?: {x,y,z} (or top-level x/y/z), near?: "self"|"player", player?, face?, pull_from_storage? (default true), confirmation_id? }`.
    7. `host.mine_block(targets, opts?)` — accepts either a list of `{x, y, z}` tables (capped at `64` blocks per call) or a single `{x, y, z}` table; `opts`: `{ require_tool? (default false), collect_drops? (default true), ultimine? (default false), ultimine_shape?, direction?, confirmation_id? }`.
    8. `host.interact_block(opts)` — accepts `{ x, y, z }` or `{ block: {x, y, z} }` (or `{ entity_id }`), plus optional `face` (default `"up"`), `hand` (`"main"|"off"`, default `"main"`), `sneak` (default `false`), `hit_offset: {x, y, z}` (validated via `InteractHitMath.validateHitOffset(...)`), `ultimine?`, `ultimine_shape?`, `collect_drops?`, `confirmation_id?`.
    9. `host.use_item(opts?)` — `{ hand? ("main"|"off", default "main"), hold_ticks? (0..200, default 0), release_on_complete? (default true), look_at?: {x, y, z}, entity_id?, confirmation_id? }`.
    10. `host.build_blueprint(opts)` — `{ blueprint_id?, inline_blueprint?: { name?, primitives, palette?, overrides? }, origin: {x, y, z}, dimension?, rotation? (0|90|180|270, default 0), mirror? ("none"|"x"|"z", default "none"), clear_obstructions? (default false), palette_remap?, confirmation_id? }`.
- Every new binding records a concise, bounded `SkillStepTrace` entry (arguments, `ok`, elapsed ticks, summary, error code) so `skill_failed` diagnostics capture full traces across building, wrenching, and inspection steps.

### 2.4 Server-Side Wiring (`MinecraftSkillHostBridge`, `BlueprintManager`, `AureliaConfig`, `CompanionSessionManager`)
- Add config key under `[skills]` in `AureliaConfig`:
  - `directBlueprintMaxBlocks` (`int`, default `64`, range `0..1024`).
- Add `BlueprintManager.prepareSkillBuild(...)` (without hijacking `ActionRunner`):
  - Resolves either a stored `blueprint_id` via `BlueprintStore` OR compiles `inline_blueprint` via `BlueprintPrimitiveCompiler` (enforcing `maxBlocksSupplier`, validating claims via `checkClaimsForBlueprint(...)`, and checking unloaded blocks).
  - Applies the direct-build threshold:
    - If `transformed.blockCount() <= directBlueprintMaxBlocks` (and `directBlueprintMaxBlocks > 0`), skips preview confirmation while still enforcing FTB Chunks hard-deny and per-block `SafetyGuard` inside `BuildBlueprintAction`.
    - Otherwise, when `requirePreviewConfirmation` is `true` and `!bridgeState.isTrustedMode()` and `confirmationId` is not approved, broadcasts a Ghost Preview + registers a pending confirmation and returns an immediate `{ ok: false, error: "confirmation_required", requires_confirmation: true, preview_id, confirmation_id, total_blocks, direct_limit }` result.
  - Returns a ready `BuildBlueprintAction` wrapped in `ActionBackedOperation` so `SkillRunAction` ticks it at 20 TPS inside the existing `ActionRunner` slot and cancels cleanly on stop/timeout/preemption.
- Extend `MinecraftSkillHostBridge` constructor (passing `BlueprintManager`, `Supplier<ModpackKnowledgeService>`, `IntSupplier directBlueprintMaxBlocksSupplier`, and `BooleanSupplier trustedModeSupplier`, keeping a backwards-compatible overload if needed) and implement all 10 new bridge methods delegating through:
  - `BlockInspector.inspect(...)`
  - `ContainerInspector.clickMenuButton(...)`
  - `EquipAction.selectHotbarSlot(...)`
  - `DropAction.execute(...)`
  - `ModpackKnowledgeService.searchRecipes(...)` (returns `{ ok: false, error: "knowledge_unavailable" }` if service is null/disabled)
  - `PlaceBlockAction`, `MineAction`, `InteractAction`, `UseItemAction`, and `BuildBlueprintAction` (all wrapped in `ActionBackedOperation` with `onCancel` cleanup).
- Update `CompanionSessionManager` skill launch site to pass `blueprintManager`, `() -> modpackKnowledgeService`, `skillsDirectBlueprintMaxBlocksSupplier`, and `bridgeState::isTrustedMode` into `MinecraftSkillHostBridge`.

### 2.5 OpenAPI, Docs & System Map Sync
- Bump `mod_version` (`gradle.properties`) and `info.version` (`src/main/resources/openapi/aurelia-openapi.yaml`) to `1.5.0`.
- Document Host API v2 (all 25 `host.*` methods, argument shapes, and `directBlueprintMaxBlocks` behavior) in `aurelia-openapi.yaml` (`/skills/save`, `/skills/run` descriptions) and `_shared/subsystems-advanced.md`.
- Update `map/objects/engine/lua-skill-runtime.md`, `map/objects/engine/blueprint-builder.md`, `map/objects/core/config-and-commands.md`, and `map/effects/CONTEXT.md`.

## 3. Out of Scope

- Dynamic runtime JVM reflection or human-approved `BlockEntity` method invocation (`m25` candidate).
- Modifying Cobalt sandbox security restrictions (`os`, `io`, `luajava`, etc. stay permanently stripped).
- Adding new HTTP REST routes beyond updating existing `/skills/*` documentation in OpenAPI `1.5.0`.
- Auto-approving rare-item confirmations or bypassing FTB Chunks claims inside skills.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/skills/LuaStaticValidator.java` | edit | Expand `ALLOWED_HOST_METHODS` to all 25 Host API v2 methods |
| `src/main/java/dev/aurelia/skills/SkillHostBridge.java` | edit | Add pure-Java spec records and 10 default Host API v2 bridge methods |
| `src/main/java/dev/aurelia/skills/LuaSandboxEngine.java` | edit | Bind 5 synchronous + 5 yielding Host API v2 `host.*` functions with argument validation and `step_trace` recording |
| `src/main/java/dev/aurelia/skills/MinecraftSkillHostBridge.java` | edit | Wire all 10 Host API v2 methods to `BlockInspector`, `ContainerInspector`, `EquipAction`, `DropAction`, `ModpackKnowledgeService`, `PlaceBlockAction`, `MineAction`, `InteractAction`, `UseItemAction`, and `BlueprintManager` |
| `src/main/java/dev/aurelia/builder/BlueprintManager.java` | edit | Add `prepareSkillBuild(...)` supporting saved or inline blueprints with `directBlueprintMaxBlocks` gate and Ghost Preview fallback without replacing `ActionRunner` |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[skills].directBlueprintMaxBlocks` (default `64`, clamped `0..1024`) |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Pass `blueprintManager`, knowledge supplier, direct blueprint limit, and trust supplier into `MinecraftSkillHostBridge` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Wire `AureliaConfig.skillsDirectBlueprintMaxBlocks()` supplier into `CompanionSessionManager` |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Bump to `1.5.0` and document Host API v2 in `/skills/*` |
| `gradle.properties` | edit | Bump `mod_version` to `1.5.0` |
| `_shared/subsystems-advanced.md` | edit | Document Host API v2 skill capabilities and direct-blueprint threshold |
| `src/test/java/dev/aurelia/skills/LuaHostApiV2Test.java` | create | Offline JUnit 5 tests for all 10 Host API v2 bindings, static validation, tick-yielding, cancellation, `directBlueprintMaxBlocks` gate, and a multi-step multiblock + wrenching + inspect benchmark skill |
| `src/test/java/dev/aurelia/skills/LuaStaticValidatorTest.java` | edit | Verify v2 allow-list acceptance and unknown-method rejection |
| `src/test/java/dev/aurelia/skills/LuaSandboxEngineTest.java` | edit | Keep v1 regressions green and update any Host API version string assertion |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Update OpenAPI version assertion to `1.5.0` |
| `map/objects/engine/lua-skill-runtime.md`, `blueprint-builder.md`, `core/config-and-commands.md`, `map/effects/CONTEXT.md` | edit | Sync codebase system map with Host API v2 and `[skills].directBlueprintMaxBlocks` |

## 5. Architecture / Contract Impact

- Locked decisions affected: none — preserves the Cobalt Lua 5.2 sandbox, 20 TPS tick-slicing, `SafetyGuard`, and `ActionRunner` single-slot guarantees in `_shared/decisions.md`.
- Contract updates:
  - OpenAPI `1.5.0` documents the 10 new Lua `host.*` methods (Host API v2) and `[skills].directBlueprintMaxBlocks` (`default: 64`).
  - No breaking changes to existing HTTP routes or Host API v1 skills.

## 6. Verification Plan (for `02_deliver`)

1. Pure-Java isolation check on `LuaStaticValidator.java`, `SkillHostBridge.java`, and `LuaSandboxEngine.java` (zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports).
2. `./gradlew.bat test build --no-daemon` (all existing + new `LuaHostApiV2Test` tests pass, 0 failures).
3. Live NeoForge 1.21.1 dedicated server smoke test (`./gradlew.bat runServer --no-daemon`):
   - Verify `GET /openapi.yaml` reports `1.5.0`.
   - Save and run a Lua Host API v2 skill via `POST /skills/save` + `POST /skills/run` that:
     1. Calls `host.knowledge_recipe("minecraft:furnace")` and verifies recipe lookup succeeds.
     2. Calls `host.select_slot(0)`, `host.place_block(...)` (or `host.build_blueprint` with an inline `<= 64`-block blueprint), and `host.inspect_block(x, y, z)` verifying `block_state` and `capabilities_by_face` (with `nbt` omitted by default and populated when `include_nbt = true`).
     3. Calls `host.interact_block({ x, y, z, face = "north", sneak = true, hit_offset = { x = 0.5, y = 0.5, z = 0.1 } })` and `host.click_menu_button(...)` on a stonecutter.
     4. Calls `host.drop_item(...)` and `host.mine_block(...)` cleanly.
   - Verify a `host.build_blueprint` call exceeding `directBlueprintMaxBlocks` (e.g., `65+` blocks without `/aurelia trust`) returns `confirmation_required` cleanly instead of placing blocks.
   - Verify `0` Aurelia errors in `run/logs/latest.log`.
4. `python -I _tools/index.py _shared milestones && python -I _tools/links.py`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
