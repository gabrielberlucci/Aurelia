# Delivery Summary - m22-fine-grained-control-verbs-and-rescue

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **`POST /action/look`** (`LookMath`, `LookAction`): synchronous aiming by coordinates (`target`), block + optional `face`, entity (`entity_id`), online player (`player`, checking dimension), or explicit `yaw`/`pitch`, returning normalized `yaw`/`pitch` and `distance` without cancelling the active runner task.
- **`POST /action/use_item`** (`UseItemTracker`, `UseItemAction`): instant (`hold_ticks = 0`) and timed hold-and-release (`1..200`) item use with optional aim target, rare-item `SafetyGuard` checks, early natural completion detection, and guaranteed `stopUsingItem()` cleanup on cancel or combat pause.
- **Free hotbar selection** (`POST /action/hotbar`, `EquipAction.selectHotbarSlot`, `hotbar_slot` on `POST /action/equip`): allows selecting any slot `0..8`, including empty slots. `GET /world/state` now includes `companion.selected_hotbar_slot`, `companion.alive`, `companion.awaiting_respawn`, and `companion.sleeping`.
- **`POST /action/sleep`** (`SleepOutcomeMapper`, `SleepAction`, `CompanionCoopHandler`): navigates to a specified or nearby free bed (normalizing `FOOT` -> `HEAD`), pre-checks `BedBlock.canSetSpawn(level)` to avoid Nether/End explosions, isolates explicit sleep from co-op auto-wake, supports `{ "wake": true }`, and maps every vanilla `BedSleepingProblem` to stable error codes.
- **Configurable `autoRespawn` & strict `POST /action/respawn`** (`SyntheticPlayer`, `AureliaConfig`, `CompanionSessionManager`, `AureliaCommands`): replaces unconditional `consumePendingRespawn()` with `awaitingRespawn` gated by `[survival].autoRespawn` (default `false`), cancels active actions on death, adds `/aurelia respawn`, emits `companion_respawned`, strictly rejects living companions with `code: "not_dead"`, and maps `companion_dead:` on live-only actions to HTTP `409`.
- **`POST /action/rescue`** (`RescuePolicy`, `AureliaConfig`, `CompanionSessionManager`): guarded return-to-spawn/bed or local `unstuck` relocation with dead rejection (`companion_dead`), combat-escape lockout (`[safety].rescueCombatLockSeconds`, default `10s`), cooldown (`[safety].rescueCooldownSeconds`, default `120s`), verified stuck (`action_stuck` within 60s or physically trapped) vs owner confirmation/trust (`scope: "rescue"`), and `companion_rescued` event.
- **`POST /action/input`** (`InputPulseSpec`, `InputPulseAction`): bounded `1..100` tick jump/sneak/sprint/forward/strafe pulses firing real server-side `jumpFromGround()` (`LivingJumpEvent` for Elevators / Travel Anchors), suppressing sprint while sneaking, reporting `delta_y`/`moved_distance`/`teleported`, and unconditionally resetting input flags on completion, cancel, or combat pause.
- **Metadata & contract**: bumped `mod_version` (`gradle.properties`) and OpenAPI `info.version` (`aurelia-openapi.yaml`) to `1.3.0`, added all 7 routes to `_shared/api-contract.md` and `aurelia-openapi.yaml`, and preserved backward-compatible constructors on `WorldStateSerializer.CompanionStateData`, `CompanionSessionManager`, and `BridgeState.EquipActionRequest`.

## Files Created or Changed

- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `[survival].autoRespawn`, `[safety].rescueCooldownSeconds`, `[safety].rescueCombatLockSeconds` and resolvers
- `src/main/java/dev/aurelia/player/SyntheticPlayer.java` — replaced `pendingRespawn` with `awaitingRespawn` (`isAwaitingRespawn()`, `markAwaitingRespawn()`)
- `src/main/java/dev/aurelia/player/CompanionCoopHandler.java` — added explicit-sleep isolation (`markExplicitSleep`, `isExplicitSleepActive`) and nullable `realPlayerPos` on `findNearestFreeBedHead`
- `src/main/java/dev/aurelia/player/WorldStateSerializer.java` — added `selected_hotbar_slot`, `alive`, `awaiting_respawn`, and `sleeping` with backward-compatible constructor overloads
- `src/main/java/dev/aurelia/action/LookMath.java` — pure-Java yaw/pitch math and block-face aim offsets
- `src/main/java/dev/aurelia/action/LookAction.java` — synchronous `POST /action/look` executor
- `src/main/java/dev/aurelia/action/UseItemTracker.java` — pure-Java validation and hold/release state machine
- `src/main/java/dev/aurelia/action/UseItemAction.java` — 20 TPS `POST /action/use_item` action
- `src/main/java/dev/aurelia/action/EquipAction.java` — added `selectHotbarSlot` (`0..8`, empty allowed) and `hotbar_slot` support
- `src/main/java/dev/aurelia/action/SleepOutcomeMapper.java` — pure-Java `BedSleepingProblem` -> wire error mapper
- `src/main/java/dev/aurelia/action/SleepAction.java` — 20 TPS `POST /action/sleep` navigation + safe bed sleep/wake action
- `src/main/java/dev/aurelia/safety/RescuePolicy.java` — pure-Java rescue policy evaluator
- `src/main/java/dev/aurelia/action/InputPulseSpec.java` — pure-Java motor pulse validator and velocity helper
- `src/main/java/dev/aurelia/action/InputPulseAction.java` — 20 TPS `POST /action/input` bounded motor pulse action
- `src/main/java/dev/aurelia/action/ActionRunner.java` — added `setStuckListener` hook to record `lastStuckEventAtMs`
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — wired `autoRespawn`, `requireAliveCompanion()`, `respawnAction()`, `rescueAction()`, timestamps, new action starters, and backward-compatible constructor
- `src/main/java/dev/aurelia/command/AureliaCommands.java` — added `/aurelia respawn`
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added 7 request records, `WorldOperations` methods, and backward-compatible `EquipActionRequest` overload
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — routed/validated all 7 endpoints and mapped `companion_dead:` -> HTTP `409`
- `src/main/java/dev/aurelia/AureliaMod.java` — wired new `AureliaConfig` resolvers and `MinecraftWorldOperations` methods
- `src/main/resources/openapi/aurelia-openapi.yaml` — documented all 7 routes, new events, new `world/state` fields, and bumped `info.version` to `1.3.0`
- `_shared/api-contract.md` — added all 7 endpoints
- `gradle.properties` — bumped `mod_version` to `1.3.0`
- `src/test/java/dev/aurelia/action/LookMathTest.java` — unit tests for look math
- `src/test/java/dev/aurelia/action/UseItemTrackerTest.java` — unit tests for use-item state machine
- `src/test/java/dev/aurelia/action/SleepOutcomeMapperTest.java` — unit tests for sleep error mapping
- `src/test/java/dev/aurelia/safety/RescuePolicyTest.java` — unit tests for rescue safeguards
- `src/test/java/dev/aurelia/action/InputPulseSpecTest.java` — unit tests for input pulse validation and vectors
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — route/validation/`409` tests for all 7 endpoints, `1.3.0` version assertions, and async-faithful `fakeExecutor`
- `map/objects/companion/synthetic-player-and-net.md`, `map/objects/engine/action-runner-and-actions.md`, `map/objects/core/brain-bridge-server.md` — updated to reflect m22 changes

## Verification Results

- `check.md` verdict: `pass`
- Targeted new unit tests + `BrainBridgeServerTest`: `BUILD SUCCESSFUL in 18s`
- Full `./gradlew.bat test build`: `BUILD SUCCESSFUL in 15s` — `250` tests across `55` suites, `0` failures, `0` errors
- Artifact built: `build/libs/aurelia-1.3.0.jar` (`2,003,900` bytes)
- OpenAPI parity check: `57` routes in `BrainBridgeServer.java`, all present in `aurelia-openapi.yaml` (`version: 1.3.0`)

## Deviations & Follow-Ups

- Deviations from `spec.md`: none. Only the 3 loaded `map/` cards were updated (`synthetic-player-and-net.md`, `action-runner-and-actions.md`, `brain-bridge-server.md`) to avoid scanning outside the requested context; `session-manager.md`, `coop-and-inventory-ui.md`, and `safety-guard.md` can be refreshed in a later map pass if desired.
- Follow-ups:
  - In-game smoke test of explicit `/action/sleep` with no real player sleeping, `autoRespawn = false` death -> `POST /action/respawn` / `/aurelia respawn`, `/action/rescue` combat-lock + cooldown, and `/action/input` jump/sneak on modded Elevators/Travel Anchors.
  - Optional future Lua `host.*` bindings for the new verbs if skills need them.
