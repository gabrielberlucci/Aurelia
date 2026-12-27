# Delivery Summary - m23-block-inspection-subhit-menu-builder

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Added adapter-free block and machine inspection via `POST /world/inspect_block` (`BlockInspector` + pure-Java `BlockInspectionSupport`):
  - Enforces loaded chunks and bounded radius (`<= 64.0`) without force-loading chunks.
  - Returns full `block_state` properties, `has_block_entity`, `block_entity_type`, `block_entity_class`, per-face NeoForge capabilities (`energy`, `fluids`, `items` across `center` + all 6 faces, each probe isolated in `try/catch (Throwable)`), optional `container_data` (`DataSlot` integers read when within survival reach `<= 4.5` and closed in `finally` without touching `ActionRunner`), and **opt-in** bounded read-only `nbt` (`include_nbt: false` by default; capped at depth `4`, list `16`, keys `32`, string `160`, `8192` bytes, reporting `nbt_truncated`).
- Added optional sub-block `hit_offset: { x, y, z }` targeting on `POST /action/interact` (`InteractHitMath` + `InteractAction` + `BridgeState.InteractActionRequest`):
  - Validates coordinates in `[0.0, 1.0]` with `HTTP 400` on invalid input; preserves existing face-center `hitVec` when omitted; includes `hit_offset` in completion `details`.
- Added `POST /container/click_button` (`ContainerInspector.clickMenuButton`):
  - Enforces alive companion, survival reach `<= 4.5`, `SafetyGuard` (`BlockOperation.INTERACT`), and `button_id` in `0..1024`.
  - Snapshots `container_data_before` / `container_data_after` and container slot fingerprints, catches `Throwable` around `clickMenuButton`, calls `menu.broadcastChanges()`, and always closes/restores `companion.containerMenu = companion.inventoryMenu` in `finally`.
- Hardened `BuildBlueprintAction` for modded `BlockEntity` placement:
  - Captures a 1-count `ItemStack` copy (preserving `DataComponents`) prior to `consumeItems(...)`.
  - For non-multipart blocks, applies `BlockItem.updateCustomBlockEntityTag(...)`, invokes `setPlacedBy(...)` inside an isolated `try/catch (Throwable)`, and calls `level.blockUpdated(...)` when `stateToPlace.hasBlockEntity()`.
- Bumped `mod_version` (`gradle.properties`) and OpenAPI `info.version` (`aurelia-openapi.yaml`) to `1.4.0`, and updated `_shared/api-contract.md`, `BrainBridgeServerTest`, and impacted `map/` cards.

## Files Created or Changed

- `src/main/java/dev/aurelia/storage/BlockInspectionSupport.java` — pure-Java limits, NBT sanitizer, button ID validator, and response helpers
- `src/main/java/dev/aurelia/storage/BlockInspector.java` — server-side `POST /world/inspect_block` implementation
- `src/main/java/dev/aurelia/action/InteractHitMath.java` — pure-Java `hit_offset` validation and hit-point math
- `src/main/java/dev/aurelia/action/InteractAction.java` — optional `hit_offset` `BlockHitResult` targeting and completion detail reporting
- `src/main/java/dev/aurelia/storage/ContainerInspector.java` — `clickMenuButton(...)` and shared reflective `readContainerDataSnapshot(...)` helper
- `src/main/java/dev/aurelia/builder/BuildBlueprintAction.java` — `ItemStack` copy capture, `updateCustomBlockEntityTag`, isolated `setPlacedBy`, and `blockUpdated`
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — `BlockInspectRequest`, `ContainerClickButtonRequest`, `hitOffset` on `InteractActionRequest`, and `WorldOperations` methods
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — routes `/world/inspect_block` and `/container/click_button`, validates `hit_offset` on `/action/interact`
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — wired `inspectBlock`, `clickContainerButton`, and `hitOffset`
- `src/main/java/dev/aurelia/AureliaMod.java` — wired `MinecraftWorldOperations` callbacks
- `src/main/resources/openapi/aurelia-openapi.yaml` — bumped to `1.4.0`, documented new routes and schemas
- `gradle.properties` — bumped `mod_version` to `1.4.0`
- `_shared/api-contract.md` — documented new endpoints and `hit_offset`
- `src/test/java/dev/aurelia/storage/BlockInspectionSupportTest.java` — offline JUnit 5 tests for NBT caps and button validation
- `src/test/java/dev/aurelia/action/InteractHitMathTest.java` — offline JUnit 5 tests for face-center defaults, `hit_offset` coordinates, and bounds
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — updated OpenAPI version assertions to `1.4.0` and added HTTP route/validation tests
- `map/objects/core/brain-bridge-server.md`, `map/objects/core/bridge-state-and-events.md`, `map/objects/storage-memory/container-inspector.md`, `map/objects/engine/blueprint-builder.md`, `map/objects/engine/action-runner-and-actions.md`, `map/effects/CONTEXT.md` — synced system map

## Verification Results

- `check.md` verdict: `pass`
- Pure-Java isolation: 0 forbidden imports in `BlockInspectionSupport.java` and `InteractHitMath.java`.
- Gradle build & tests: `.\gradlew.bat test build --no-daemon` passed (`260` tests, `0` failures, `0` errors, `0` skipped; `BUILD SUCCESSFUL in 32s`).
- Live NeoForge 1.21.1 server smoke checks: all 8 functional checks passed (OpenAPI `1.4.0`, furnace `inspect_block` with/without NBT, `interact` with valid/invalid `hit_offset`, stonecutter `click_button` valid/invalid, and blueprint furnace placement transferring `DataComponents.BLOCK_ENTITY_DATA` `Lock: "AureliaBE"`) with `0` Aurelia errors in `run/logs/latest.log`.

## Deviations & Follow-Ups

- Deviations from `spec.md`: none.
- Follow-ups for next milestones:
  - Expose `inspect_block`, `click_button`, and `hit_offset` in the Cobalt Lua sandbox in `m24-lua-skill-host-api-v2`.
  - Optionally call `BlockEntity.applyComponentsFromItemStack(placedStack)` in `BuildBlueprintAction` if `DataComponents.CUSTOM_NAME` (separate from `BLOCK_ENTITY_DATA` in Minecraft 1.21.1) also needs to transfer during blueprint placement.
