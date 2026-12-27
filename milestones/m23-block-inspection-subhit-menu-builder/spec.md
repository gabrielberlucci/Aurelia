# Spec - m23-block-inspection-subhit-menu-builder

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `POST /world/inspect_block` inspects any loaded block within bounded radius (`<= 64` blocks) without requiring a mod adapter, returning `block_id`, `pos`, `dimension`, full `block_state` properties, `has_block_entity`, `block_entity_type`, per-face NeoForge capabilities (`energy`, `fluids`, `items` across all 6 faces + `center`/`null`), optional `container_data` (`DataSlot` array when in survival reach `<= 4.5` and a `MenuProvider` exposes data slots), and **opt-in** bounded read-only `nbt` (`include_nbt: true`, default `false` to save tokens).
- [ ] Pure-Java `NbtSanitizer` (or bounded JSON sanitizer) enforces hard caps when `include_nbt: true` (max depth `4`, max list entries `16`, max compound keys `32`, max string length `160`, max serialized payload `8192` bytes) and reports `nbt_truncated: true` whenever any limit triggers.
- [ ] `POST /action/interact` accepts optional `hit_offset: { x, y, z }` (each coordinate validated in `[0.0, 1.0]`, default omitted = existing face-center behavior) so `InteractAction` computes exact sub-block `BlockHitResult` coordinates (critical for wrenching specific pipe/cable arms in Pipez, Mekanism, EnderIO, and AE2) and surfaces `hit_offset` in completion details.
- [ ] `POST /container/click_button` opens an in-reach (`<= 4.5` blocks) `MenuProvider` under `SafetyGuard` (`BlockOperation.INTERACT`), invokes `AbstractContainerMenu.clickMenuButton(companion, button_id)` (`button_id` validated in `0..1024`), calls `menu.broadcastChanges()`, closes the menu unconditionally in `finally`, and returns `{ ok, handled, block_id, pos, button_id, container_data_before, container_data_after, slots_changed }`.
- [ ] `BuildBlueprintAction` preserves the real consumed `ItemStack` copy (with its `DataComponents`) and, after placing non-multipart blocks, applies `BlockItem.updateCustomBlockEntityTag(...)`, invokes `block.setPlacedBy(level, pos, state, companion, placedStack)` inside an isolated `try/catch`, and notifies neighbors for `BlockEntity` blocks so modded machines, tanks, ownership hooks, and multiblock parts initialize authentically.
- [ ] Pure-Java offline unit tests cover `NbtSanitizer` depth/size/list/string truncation, `InteractHitMath` face-center vs `hit_offset` bounds and world coordinates, `MenuButtonValidation` bounds, and all new/updated HTTP routes in `BrainBridgeServerTest`; `./gradlew.bat test build --no-daemon` passes cleanly with zero regressions.
- [ ] `_shared/api-contract.md`, `src/main/resources/openapi/aurelia-openapi.yaml`, and impacted `map/` cards are updated; `mod_version` (`gradle.properties`) and OpenAPI `info.version` are bumped to `1.4.0`.

## 2. In Scope

### 2.1 `POST /world/inspect_block` (Generic Modded Block & Machine Perception)
- Add pure-Java `BlockInspectionSupport` in `dev.aurelia.storage` (zero Minecraft/NeoForge/SLF4J imports):
  - Validation constants: `MAX_INSPECT_RADIUS = 64.0`, `MAX_NBT_DEPTH = 4`, `MAX_NBT_LIST_ITEMS = 16`, `MAX_NBT_COMPOUND_KEYS = 32`, `MAX_NBT_STRING_LEN = 160`, `MAX_NBT_BYTES = 8192`.
  - `sanitizeNbtTree(Object raw, SanitizeLimits limits)` producing a bounded plain-Java structure (`Map`/`List`/primitive) + `boolean truncated` flag so oversized modded `BlockEntity` tags (e.g., AE2/Extreme Reactors/Mekanism) never blow up context tokens or HTTP memory.
  - Response builders for uniform error and success payloads.
- Add server-side `BlockInspector` in `dev.aurelia.storage`:
  - Request DTO `BridgeState.BlockInspectRequest(BlockPosInput pos, String dimension, boolean includeNbt, boolean includeContainerData)` (defaults: `includeNbt = false`, `includeContainerData = true`).
  - Validates target dimension (`unknown_dimension`), loaded chunk (`chunk_not_loaded` — never force-loads chunks), and bounded distance (`<= 64.0` blocks from companion -> `out_of_range`).
  - Extracts:
    - `block_id` (`BuiltInRegistries.BLOCK.getKey(...)`)
    - `block_state`: ordered `Map<String, String>` of every `Property<?>` and its serialized value (`facing`, `formed`, `lit`, pipe connection states, etc.)
    - `has_block_entity` and `block_entity_type` (registry key from `BuiltInRegistries.BLOCK_ENTITY_TYPE` when present, plus simple class name)
    - `capabilities_by_face`: map keyed by `"center"`, `"north"`, `"south"`, `"east"`, `"west"`, `"up"`, `"down"` (omitting faces with zero capabilities to keep JSON compact), where each populated face entry can include:
      - `energy`: `{ stored, max_stored, can_receive, can_extract }` from `Capabilities.EnergyStorage.BLOCK`
      - `fluids`: list of `{ tank, fluid_id, amount_mb, capacity_mb }` from `Capabilities.FluidHandler.BLOCK` (capped at `32` tanks)
      - `items`: `{ slots, occupied_slots, sample_items }` from `Capabilities.ItemHandler.BLOCK` (up to `16` non-empty sample items with `slot`, `item_id`, `count`)
    - `container_data`: when `include_container_data` is `true`, companion is alive and within `<= 4.5` blocks, and the block has a `MenuProvider` (safe non-player-locked read-only open, closed in `finally` without touching `ActionRunner`), reads all `DataSlot` integer values from the opened `AbstractContainerMenu` (via accessible field/accessor fallback isolated in `try/catch`); reports `container_data_skipped_reason` (e.g., `"out_of_reach"` or `"no_menu"`) when omitted.
    - `nbt`: **only populated when `include_nbt: true`** and `BlockEntity != null`; reads `be.saveWithoutMetadata(level.registryAccess())`, converts `Tag` recursively through `BlockInspectionSupport` caps, and includes `nbt_truncated: boolean`.
  - All capability and `BlockEntity` probes wrap per-probe `try/catch (Throwable)` so a buggy modded capability never breaks inspection of the remaining faces or fails the HTTP call.

### 2.2 Sub-Hit Precision (`hit_offset`) on `POST /action/interact`
- Add pure-Java `InteractHitMath` in `dev.aurelia.action`:
  - `validateHitOffset(Double x, Double y, Double z)`: rejects `NaN`/infinite or values outside `[0.0, 1.0]` with clear validation error.
  - `computeHitLocation(int blockX, int blockY, int blockZ, String faceName, Double offsetX, Double offsetY, Double offsetZ)`:
    - When `hit_offset` is null: returns the existing face-center point `(blockX + 0.5 + stepX * 0.5, blockY + 0.5 + stepY * 0.5, blockZ + 0.5 + stepZ * 0.5)`.
    - When `hit_offset` is provided: returns `(blockX + offsetX, blockY + offsetY, blockZ + offsetZ)` so callers can aim at exact pipe/cable sub-boxes (e.g., `{x: 0.5, y: 0.5, z: 0.1}` for a north pipe arm).
- Extend `BridgeState.InteractActionRequest` (preserving existing constructor overloads) with `@Nullable Vec3Input hitOffset`.
- Update `BrainBridgeServer` `POST /action/interact` parser to validate optional `hit_offset` (`400 Bad Request` if malformed or out of `[0.0, 1.0]`).
- Update `InteractAction` to use `InteractHitMath.computeHitLocation(...)` for `hitVec`, aim via `LocomotionController.facePoint(companion, hitVec)`, pass `hitVec` into `new BlockHitResult(hitVec, face, blockTarget, false)`, and include `hit_offset` in completion `details` when supplied.

### 2.3 `POST /container/click_button` (Generic Vanilla-Style Menu Button Interaction)
- Add pure-Java validation constants/helpers in `BlockInspectionSupport`: `MIN_BUTTON_ID = 0`, `MAX_BUTTON_ID = 1024`.
- Add `BridgeState.ContainerClickButtonRequest(BlockPosInput pos, String dimension, int buttonId, String confirmationId)`.
- Add `ContainerInspector.clickMenuButton(...)` in `dev.aurelia.storage`:
  - Validates alive companion (`companion_dead`), loaded chunk (`chunk_not_loaded`), survival reach `<= 4.5` (`out_of_reach` with `distance`), and `SafetyGuard.evaluateBlock(BlockOperation.INTERACT, ...)` (respecting FTB Chunks and player-block protection).
  - Resolves `MenuProvider` at `pos` (returns `no_menu_provider` if absent).
  - Opens the menu via `provider.createMenu(containerId, companion.getInventory(), companion)`, binds `companion.containerMenu`, snapshots `container_data_before` and container slot item fingerprints before the click, invokes `boolean handled = menu.clickMenuButton(companion, buttonId)`, calls `menu.broadcastChanges()`, snapshots `container_data_after` and computes `slots_changed` count, and unconditionally restores/closes the menu in `finally` (`menu.removed(companion)` + `companion.containerMenu = companion.inventoryMenu`).
  - Wraps modded `clickMenuButton` execution in `try/catch (Throwable)` returning a structured `{ ok: false, code: "menu_button_error", message }` instead of crashing the server tick.

### 2.4 Mod-Safe Blueprint Placement (`BuildBlueprintAction`)
- Update `BuildBlueprintAction` in `dev.aurelia.builder`:
  - Capture a 1-count copy of the exact `ItemStack` being consumed (preserving its `DataComponents` / custom block entity data) before decrementing from inventory.
  - Update `placeExactState(...)` to accept `(ServerLevel level, SyntheticPlayer companion, BlockPos pos, BlockState targetState, String canonicalState, ItemStack placedStack)`:
    - Keep existing multi-part door/bed/double-plant placement untouched.
    - After `level.setBlock(pos, stateToPlace, Block.UPDATE_ALL)`:
      - If `!placedStack.isEmpty() && placedStack.getItem() instanceof BlockItem`: invoke `BlockItem.updateCustomBlockEntityTag(level, companion, pos, placedStack)` (inside `try/catch`) so stored tank/machine/chest `DataComponents` transfer to the newly created `BlockEntity`.
      - Invoke `stateToPlace.getBlock().setPlacedBy(level, pos, stateToPlace, companion, placedStack)` inside an isolated `try/catch (Throwable)` logging a warning on fault so modded ownership, machine initialization, and multiblock assembly hooks run authentically.
      - If `stateToPlace.hasBlockEntity()`: call `level.blockUpdated(pos, stateToPlace.getBlock())` so adjacent cables and multiblock controllers see the placed block immediately.

### 2.5 Bridge Routes, OpenAPI, Contract & Version Metadata
- Register `POST /world/inspect_block` and `POST /container/click_button`, and add `hit_offset` to `POST /action/interact` in:
  - `BridgeState` (`WorldOperations` + DTOs)
  - `BrainBridgeServer` (routing, JSON validation, HTTP status mapping)
  - `CompanionSessionManager` + `AureliaMod` (`MinecraftWorldOperations`)
- Update `_shared/api-contract.md` and `src/main/resources/openapi/aurelia-openapi.yaml`, bumping `mod_version` (`gradle.properties`) and OpenAPI `info.version` to `1.4.0`.
- Update impacted `map/` cards (`brain-bridge-server.md`, `bridge-state-and-events.md`, `container-inspector.md`, `blueprint-builder.md`, `action-runner-and-actions.md`, `effects/CONTEXT.md`).

## 3. Out of Scope

- Adding new Lua `host.*` bindings (`m24-lua-skill-host-api-v2`).
- Dynamic runtime reflection / method invocation on modded `BlockEntity` classes (`m25` candidate).
- Auto-navigation on `POST /container/click_button` (callers move within reach first via `/action/move` or `m24` Lua `host.move_to`).
- Mutating `BlockEntity` NBT directly or bypassing `SafetyGuard` / survival reach.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/storage/BlockInspectionSupport.java` | create | Pure-Java bounded NBT sanitizer, capability DTO helpers, and button ID validator |
| `src/main/java/dev/aurelia/storage/BlockInspector.java` | create | Server-side `POST /world/inspect_block` implementation (BlockState, per-face Energy/Fluid/Item caps, ContainerData, opt-in NBT) |
| `src/main/java/dev/aurelia/action/InteractHitMath.java` | create | Pure-Java `hit_offset` validation and sub-block `BlockHitResult` coordinate math |
| `src/main/java/dev/aurelia/action/InteractAction.java` | edit | Support optional `hit_offset` when computing `hitVec` and `BlockHitResult` |
| `src/main/java/dev/aurelia/storage/ContainerInspector.java` | edit | Add `clickMenuButton(...)` and shared safe `ContainerData` snapshot helper |
| `src/main/java/dev/aurelia/builder/BuildBlueprintAction.java` | edit | Preserve consumed `ItemStack` copy, apply `updateCustomBlockEntityTag`, invoke `setPlacedBy`, and notify neighbors for `BlockEntity` blocks |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add `BlockInspectRequest`, `ContainerClickButtonRequest`, `hitOffset` on `InteractActionRequest`, and `WorldOperations` methods |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Route `POST /world/inspect_block`, `POST /container/click_button`, and parse/validate `hit_offset` on `POST /action/interact` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Wire `inspectBlock`, `clickContainerButton`, and pass `hitOffset` to `InteractAction` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Wire `MinecraftWorldOperations` callbacks for the two new endpoints |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Bump to `1.4.0` and document `/world/inspect_block`, `/container/click_button`, and `hit_offset` |
| `gradle.properties` | edit | Bump `mod_version` to `1.4.0` |
| `_shared/api-contract.md` | edit | Document `POST /world/inspect_block`, `POST /container/click_button`, and `hit_offset` on `/action/interact` |
| `src/test/java/dev/aurelia/storage/BlockInspectionSupportTest.java` | create | Offline JUnit 5 tests for NBT depth/list/key/string/byte caps and button validation |
| `src/test/java/dev/aurelia/action/InteractHitMathTest.java` | create | Offline JUnit 5 tests for face-center defaults, `hit_offset` coordinates, and out-of-range rejection |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | HTTP tests for `POST /world/inspect_block`, `POST /container/click_button`, `hit_offset` validation on `/action/interact`, and OpenAPI `1.4.0` |
| `map/objects/**` & `map/effects/CONTEXT.md` | edit | Keep codebase system map synced with new classes and endpoints |

## 5. Architecture / Contract Impact

- Locked decisions affected: none — aligns directly with the 95/5 generic introspection architecture in `_shared/decisions.md`.
- Contract additions in `_shared/api-contract.md` and `aurelia-openapi.yaml` (`1.4.0`):
  - `POST /world/inspect_block`
  - `POST /container/click_button`
  - Optional `hit_offset` field on `POST /action/interact` (strictly backwards-compatible)

## 6. Verification Plan (for `02_deliver`)

1. Pure-Java isolation check on `BlockInspectionSupport.java` and `InteractHitMath.java` (zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports).
2. `./gradlew.bat test build --no-daemon` (all existing + new unit tests pass, 0 failures).
3. Live NeoForge 1.21.1 server smoke test (`./gradlew.bat runServer --no-daemon`):
   - Verify `GET /openapi.yaml` reports `1.4.0`.
   - Verify `POST /world/inspect_block` on a furnace/chest returns `block_state` (`facing`, `lit`), `capabilities_by_face` (`items`), omits `nbt` by default, and returns bounded `nbt` when `include_nbt: true`.
   - Verify `POST /action/interact` with valid `hit_offset: {x: 0.5, y: 0.5, z: 0.1}` succeeds and invalid `hit_offset: {x: 1.5, y: 0.5, z: 0.5}` returns HTTP `400`.
   - Verify `POST /container/click_button` on a vanilla `MenuProvider` (e.g., Stonecutter or Lectern/Enchanting Table) cleanly opens, invokes `clickMenuButton`, and closes the menu with `0` errors in `run/logs/latest.log`.
   - Verify Blueprint placement of a `BlockEntity` block (e.g., chest/furnace) completes cleanly with `setPlacedBy` and `0` server errors.
4. `python -I _tools/index.py _shared milestones` and `python -I _tools/links.py`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
