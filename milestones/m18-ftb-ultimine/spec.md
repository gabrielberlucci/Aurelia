# Spec - m18-ftb-ultimine

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] Optional `FtbUltimineAdapter` (`id = "ftbultimine"`, `modId = "ftbultimine"`) is compiled strictly against `compileOnly 'dev.ftb.mods:ftb-ultimine-neoforge:2101.1.17'`, registered in `AdapterRegistry` under `ModList.get().isLoaded("ftbultimine")`, and never loads FTB Ultimine classes when the mod is absent.
- [ ] `POST /adapters/call` with `adapter_id: "ftbultimine"` supports `status`, `list_shapes`, and `preview` actions (returning active config limits, registered shape IDs/indices, cooldown state, Aurelia guard settings, and dry-run candidate block lists with `SafetyGuard` validation).
- [ ] `POST /action/mine` supports optional `ultimine` (boolean, default `false`), `ultimine_shape` (string, optional, default `"shapeless"`), and `direction` / `face` (optional `Direction` hint for directional shapes such as `small_tunnel`, `large_tunnel`, `mining_tunnel`, `escape_tunnel`, `small_square`), keeping support for `1..16` targets (skipping already-broken air positions and re-validating safety/food/durability on every remaining solid target).
- [ ] `POST /action/interact` supports optional `ultimine` (boolean, default `false`), `ultimine_shape` (string, optional, default `"shapeless"`), and `collect_drops` (boolean, optional, default `true` when `ultimine=true`, `false` otherwise) to trigger FTB Ultimine area right-click handlers (crop harvesting, hoe tilling, axe stripping, shovel flattening) cleanly via `FTBUltimine.blockRightClick(...)`.
- [ ] Before any Ultimine break or right-click fires, **every** block in the computed FTB Ultimine candidate selection is validated against `SafetyGuard`:
  - For mining (`BREAK`) and mutating right-clicks (axe stripping, hoe tilling, shovel flattening, or non-crop right-click handlers): any foreign FTB Chunks claim, player-placed block (without `/aurelia trust` or approval), or functional/base block aborts the entire Ultimine operation with structured error details naming the offending block coordinates and scope.
  - For crop harvesting (`CropLikeRegistry` match): foreign FTB Chunks claims still hard-deny the entire selection, while player-placed crops are permitted without `/aurelia trust`.
- [ ] When `ultimine: true` cannot activate (mod not loaded, disabled in `AureliaConfig`, unknown shape, cooldown active, insufficient hunger/XP, invalid/blocked tool, insufficient tool durability, or empty selection), the action fails explicitly with a structured error code (`ultimine_not_loaded`, `ultimine_disabled`, `ultimine_unknown_shape`, `ultimine_on_cooldown`, `ultimine_insufficient_food`, `ultimine_insufficient_xp`, `ultimine_invalid_tool`, `ultimine_blocked_tool`, `ultimine_low_tool_durability`, `ultimine_empty_selection`, `ultimine_no_permission`, `ultimine_restricted`, or `ultimine_right_click_no_effect`) rather than silently falling back to single-block execution.
- [ ] FTB Ultimine `pressed` state on `SyntheticPlayer` is strictly scoped inside `try { ... } finally { setPressed(false); clearCache(); }` around the single break/right-click invocation (and defensively cleared on companion leave) so destructive pathfinding, combat, building, or cancelled actions can never trigger Ultimine accidentally.
- [ ] Post-action drop collection (`BoundedDropCollector`) uses **all** positions actually broken or harvested during the Ultimine burst as scan anchors (for both `MineAction` and `InteractAction` when `collect_drops=true`), and `action_completed` reports every affected block in `mined_blocks` / `affected_blocks` plus `ultimine_used: true` and `ultimine_shape`.
- [ ] Pure-Java unit tests cover `FtbUltimineSupport` (shape resolution, error-code mapping, durability/food/XP guard logic, batch `SafetyGuard` evaluation for break vs crop-harvest vs mutating right-click) and `BrainBridgeServerTest` covers request parsing for the new fields; `./gradlew test build` passes and `aurelia-openapi.yaml`, `_shared/api-contract.md`, and `_shared/adapters.md` are updated in sync.

## 2. In Scope

### 2.1 Gradle Dependency & Adapter Isolation (`build.gradle`, `MuseModAdapter`, `AdapterRegistry`)
- Add `compileOnly 'dev.ftb.mods:ftb-ultimine-neoforge:2101.1.17'` to `build.gradle` (using the existing FTB Maven repository; zero runtime requirement).
- Add `MuseModAdapter.UltimineProvider` optional capability interface (and supporting result records) to `MuseModAdapter.java`, with delegating helpers on `AdapterRegistry` (`hasUltimineAccess()`, `executeUltimineBreak(...)`, `executeUltimineRightClick(...)`, `clearUltimineState(...)`) using standard `Throwable` error isolation.
- Register `ftbultimine` (`dev.aurelia.adapter.ftb.FtbUltimineAdapter`) in `AdapterRegistry.registerBuiltins()` guarded by `ModList.get().isLoaded("ftbultimine")` with capabilities: `ultimine_mine`, `ultimine_right_click`, `ultimine_shapes`, `ultimine_preview`.

### 2.2 Pure-Java Guard & Support Logic (`FtbUltimineSupport`)
- Pure-Java class (zero Minecraft/FTB imports so it runs in offline JUnit tests):
  - **Shape matching:** matches exact `ResourceLocation` (e.g. `ftbultimine:small_tunnel`) or short path name (`small_tunnel`, `shapeless`, `large_tunnel`, `mining_tunnel`, `escape_tunnel`, `small_square`), case-insensitively, defaulting to `shapeless` when omitted.
  - **Guard checks (`evaluateResourceGuards`):**
    - Enforces `AureliaConfig` `adapters.ultimineEnabled` (default `true`).
    - Enforces `adapters.ultimineMinFoodLevel` (default `4`, bypassed in creative mode) in addition to FTB Ultimine's native `foodLevel > 0` / exhaustion checks.
    - Enforces `adapters.ultimineMinToolDurability` (default `5`, bypassed for non-damageable tools or creative mode): requires `remainingDurability >= candidateCount + minToolDurability` (or when FTB Ultimine's `PREVENT_TOOL_BREAK` is higher, uses `Math.max(minToolDurability, preventToolBreak)`) so an Ultimine burst never destroys a tool.
  - **Batch `SafetyGuard` evaluation (`evaluateSelectionSafety`):**
    - Iterates every candidate block in selection order and evaluates `SafetyGuard.evaluateBlock(...)`.
    - Supports two modes:
      - `STRICT_MUTATION` (used for `BREAK` and non-crop right-click mutations such as axe stripping, hoe tilling, shovel flattening): passes `BlockOperation.BREAK` so foreign claims (`foreign_claim`), player-placed blocks (`player_placed_block`), and functional/base blocks (`functional_block`) all block unless trusted/confirmed.
      - `CROP_HARVEST` (used when the right-click target matches `CropLikeRegistry` and `RIGHT_CLICK_HARVESTING` is enabled): passes `BlockOperation.INTERACT` so foreign claims hard-deny while player-placed crops remain harvestable without `/aurelia trust`.
    - Returns the first denied decision along with the offending coordinate, block ID, `hard_denied`, `requires_confirmation`, and `scope` key.
  - **Native `CanUltimineResult` mapping:** maps `NO_FOOD` -> `ultimine_insufficient_food`, `NO_TOOL` -> `ultimine_invalid_tool`, `BLOCKED_TOOL` -> `ultimine_blocked_tool`, `ON_COOLDOWN` -> `ultimine_on_cooldown`, `NO_PERMISSION` -> `ultimine_no_permission`, `NO_BLOCK_TARGETED` -> `ultimine_empty_selection`, `OTHER_RESTRICTION` -> `ultimine_restricted`.

### 2.3 `FtbUltimineAdapter` (Live Integration with Verified 2101.1.17 API)
- **RPC actions (`POST /adapters/call`):**
  - `status`: returns `loaded`, `enabled`, native `FTBUltimineServerConfig` values (`max_blocks`, `exhaustion_per_block`, `experience_per_block`, `require_tool`, `require_valid_tool_for_block`, `prevent_tool_break`, `cooldown_ms`, right-click feature flags), live companion cooldown (`on_cooldown`, `cooldown_remaining_ms`), Aurelia config guards, and registered shapes.
  - `list_shapes`: enumerates `ShapeRegistry.INSTANCE` (`index`, `id`, `short_name`, `is_default`, `is_indeterminate`).
  - `preview`: requires `x`, `y`, `z` (optional `shape`, `direction`/`face`, `mode`: `"mine"` | `"interact"` default `"mine"`, `confirmation_id`); computes candidate positions via `FTBUltiminePlayerData.updateBlocks(companion, pos, resolvedFace, false, maxBlocks)` without mutating world state, runs `canUltimine`, resource guards, and `evaluateSelectionSafety`, and returns candidate coordinates + validation outcome.
- **Break execution (`executeUltimineBreak`):**
  - Resolves shape index in `ShapeRegistry.INSTANCE`, checks `AureliaConfig`, `FTBUltimine.getInstance().canUltimine(companion, pos, state)`, XP (`XPUtils.getPlayerXP` vs `getExperiencePerBlock * candidates.size()`), food, and tool durability.
  - Ensures companion look ray (`FTBUltiminePlayerData.rayTrace(companion)`) resolves to a valid `BlockHitResult` on the target block (aiming at the requested `direction`/`face` surface point if provided, or the nearest visible face toward the companion's eye position).
  - Populates candidates via `data.updateBlocks(companion, pos, hitDirection, false, maxBlocks)` and runs `evaluateSelectionSafety(STRICT_MUTATION, ...)`. Aborts cleanly if empty or any block is denied.
  - Snapshots `(BlockPos -> blockId, BlockState)` for every candidate position before breaking.
  - Executes inside strict `try { data.setShapeIndex(shapeIdx); data.setPressed(true); companion.gameMode.destroyBlock(pos); } finally { data.setPressed(false); data.clearCache(); }`.
  - **Verified bytecode detail:** `FTBUltimine.blockBroken(...)` returns `EventResult.interruptFalse()` after breaking all blocks in `breakBlocksInShape(...)`, causing `ServerPlayerGameMode.destroyBlock(pos)` to return `false` on success. Success is verified by diffing the snapshotted candidate blocks post-call (counting every block that changed or became air) and returning the exact list of broken `(pos, blockId)` entries.
- **Right-click execution (`executeUltimineRightClick`):**
  - Checks `AureliaConfig`, cooldown (`CooldownTracker.isOnCooldown`), food (`foodLevel > 0` + `ultimineMinFoodLevel`), shape lookup, and whether the anchor block + held item qualifies as crop harvesting (`CropLikeRegistry.INSTANCE.getHandlerFor(...)` + `RIGHT_CLICK_HARVESTING`) or mutating right-click (`RIGHT_CLICK_AXE`, `RIGHT_CLICK_HOE`, `RIGHT_CLICK_SHOVEL`, etc.).
  - Aims at the target face so `FTBUltiminePlayerData.rayTrace(companion)` returns a valid `BlockHitResult` on the target block.
  - Computes candidates via `data.updateBlocks(companion, pos, resolvedFace, false, maxBlocks)`, enforces `evaluateSelectionSafety` (`CROP_HARVEST` vs `STRICT_MUTATION`), XP cost, and tool durability (for damageable right-click tools like axe/hoe/shovel).
  - **Verified bytecode detail:** `ServerPlayerGameMode.useItemOn(...)` does not fire Architectury's `InteractionEvent.RIGHT_CLICK_BLOCK` (which NeoForge fires in `ServerGamePacketListenerImpl`). Therefore `FtbUltimineAdapter` invokes `FTBUltimine.getInstance().blockRightClick(companion, hand, pos, resolvedFace)` directly inside `try { data.setShapeIndex(shapeIdx); data.setPressed(true); ... } finally { data.setPressed(false); data.clearCache(); }`, preserving FTB Ultimine's native `RightClickDispatcher`, cooldown, hand swing, exhaustion, and pending XP accounting.
  - Diffs candidate states (and checks `EventResult.interruptsFurtherEvaluation()`) to report every affected `(pos, blockId)` entry; if no handler acted (`EventResult.pass()`), fails explicitly with `ultimine_right_click_no_effect`.
- **Lifecycle safety:** `onCompanionLeave` defensively sets `pressed = false` and clears cache on the companion's `FTBUltiminePlayerData`.

### 2.4 Action & Config Integration (`MineAction`, `InteractAction`, `AureliaConfig`, `BrainBridgeServer`)
- **`AureliaConfig` (`adapters` section):**
  - `adapters.ultimineEnabled` (boolean, default `true`)
  - `adapters.ultimineMinToolDurability` (int, default `5`, range `0..100`)
  - `adapters.ultimineMinFoodLevel` (int, default `4`, range `1..20`)
- **`POST /action/mine` & `MineAction`:**
  - Add optional request fields: `ultimine` (boolean, default `false`), `ultimine_shape` (string, optional, default `"shapeless"`), `direction` (optional `north|south|east|west|up|down`, alias `face`).
  - Pass `AdapterRegistry` into `MineAction` (via `ActionContext` or constructor).
  - When `ultimine == true`:
    - If `!adapterRegistry.hasUltimineAccess()`, fail immediately with `ultimine_not_loaded`.
    - On each solid target in `targets` (after navigating within reach and selecting the best tool + checking `require_tool`), pre-validate via `UltimineProvider` **before** ticking break progress (or immediately upon reach) so failures (`ultimine_insufficient_food`, `player_placed_block`, etc.) surface fast without wasting break ticks; then tick authentic survival break progress on the anchor block and trigger `executeUltimineBreak(...)` at `breakProgress >= 1.0f`.
    - Record all broken blocks into `minedBlocks` and all broken positions into `minedPositions`.
    - Pass all `minedPositions` to `BoundedDropCollector` (scaling total drop-collection tick cap modestly up to `240` ticks when `minedPositions.size() > 8` while keeping `MAX_TICKS_PER_DROP = 60`).
    - Include `ultimine_used: true` and `ultimine_shape` in `action_completed` details.
- **`POST /action/interact` & `InteractAction`:**
  - Add optional request fields: `ultimine` (boolean, default `false`), `ultimine_shape` (string, optional, default `"shapeless"`), `collect_drops` (boolean, optional — defaults to `true` when `ultimine == true`, `false` otherwise).
  - When `ultimine == true`:
    - Reject entity targets cleanly (`ultimine_requires_block_target`).
    - If `!adapterRegistry.hasUltimineAccess()`, fail immediately with `ultimine_not_loaded`.
    - Navigate within reach, face the target face, invoke `executeUltimineRightClick(...)`, and if `collect_drops` is enabled and positions were affected, run `MineAction.BoundedDropCollector` over all affected positions before returning `action_completed` with `ultimine_used: true`, `ultimine_shape`, `affected_count`, and `affected_blocks`.

### 2.5 Docs & OpenAPI Sync
- Update `src/main/resources/openapi/aurelia-openapi.yaml` with the new optional fields on `/action/mine` and `/action/interact`, and document `ftbultimine` RPC actions on `/adapters/call`.
- Update `_shared/adapters.md` to list `FtbUltimineAdapter` and `_shared/api-contract.md` if needed (existing endpoint paths remain unchanged).

## 3. Out of Scope

- Heuristic/automatic Ultimine activation without explicit `ultimine: true`.
- Partial selection filtering (breaking safe subset when a protected block is inside the selection).
- Silent fallback to 1-block mine/interact on Ultimine precondition failure.
- Exposing new `host.mine` / `host.interact` Lua skill primitives.
- Modifying FTB Ultimine's own server configuration or registering custom Ultimine shapes.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `build.gradle` | edit | Add `compileOnly 'dev.ftb.mods:ftb-ultimine-neoforge:2101.1.17'` |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `adapters.ultimineEnabled`, `adapters.ultimineMinToolDurability`, `adapters.ultimineMinFoodLevel` |
| `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` | edit | Add `UltimineProvider` capability interface and result/request records |
| `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` | edit | Register `ftbultimine` builtin adapter and add error-isolated `UltimineProvider` dispatchers |
| `src/main/java/dev/aurelia/adapter/ftb/FtbUltimineSupport.java` | create | Pure-Java shape matching, resource/durability/food guards, error-code mapping, and batch `SafetyGuard` evaluation |
| `src/main/java/dev/aurelia/adapter/ftb/FtbUltimineAdapter.java` | create | `ModList`-guarded FTB Ultimine adapter implementing `MuseModAdapter`, `UltimineProvider`, and `status`/`list_shapes`/`preview` RPCs |
| `src/main/java/dev/aurelia/action/MineAction.java` | edit | Support `ultimine`, `ultimineShape`, optional `direction`/`face`, multi-block recording, and scaled multi-anchor `BoundedDropCollector` |
| `src/main/java/dev/aurelia/action/InteractAction.java` | edit | Support `ultimine`, `ultimineShape`, `collectDrops`, area right-click execution, and post-harvest drop collection |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Extend `MineActionRequest` and `InteractActionRequest` records with Ultimine fields (preserving backward-compatible overloads) |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Parse `ultimine`, `ultimine_shape`, `direction`/`face` on `/action/mine` and `ultimine`, `ultimine_shape`, `collect_drops` on `/action/interact` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Pass `AdapterRegistry` and new Ultimine fields when constructing `MineAction` and `InteractAction` |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document new optional parameters and response fields on `/action/mine` and `/action/interact` |
| `_shared/adapters.md` | edit | List `FtbUltimineAdapter` under Wave 1 / Infrastructure adapters |
| `src/test/java/dev/aurelia/adapter/ftb/FtbUltimineSupportTest.java` | create | Offline unit tests for shape resolution, food/durability/XP guards, error mapping, and batch `SafetyGuard` rules (break vs crop harvest vs mutating right-click) |
| `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` | edit | Verify `ftbultimine` mod-gating and isolation when `ftbultimine` is absent |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Test request parsing/validation for Ultimine fields on `/action/mine` and `/action/interact` |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none** (`_shared/decisions.md` unchanged; `FtbUltimineAdapter` follows the existing `ModList`-guarded `MuseModAdapter` pattern and strictly server-side execution).
- `_shared/api-contract.md`: **no new endpoint paths**; optional backward-compatible fields added to `POST /action/mine` and `POST /action/interact`, plus `ftbultimine` exposed under `GET /adapters/list` and `POST /adapters/call`.
- `_shared/adapters.md`: adds `FtbUltimineAdapter` to the adapter catalog.

## 6. Verification Plan (for `02_deliver`)

1. `./gradlew test build` (all existing + new offline JUnit tests pass and NeoForge JAR compiles cleanly against `compileOnly` FTB Ultimine `2101.1.17`).
2. `python -I _tools/index.py _shared milestones && python -I _tools/links.py` (indexes current, zero broken links).
3. Verify offline unit test coverage for:
   - Missing `ftbultimine` mod -> `ultimine_not_loaded` and zero class-loading failures.
   - Batch `SafetyGuard` rejection when a secondary block is in a foreign claim, player-placed (without trust), or a functional block (chest/furnace).
   - Right-click distinction: player-placed crops allowed when unclaimed; player-placed logs/dirt blocked for axe stripping / hoe tilling / shovel flattening unless trusted/confirmed.
   - Tool durability reserve and minimum hunger guard checks.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
