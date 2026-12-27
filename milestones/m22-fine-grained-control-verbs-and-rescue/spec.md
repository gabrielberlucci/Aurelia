# Spec - m22-fine-grained-control-verbs-and-rescue

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `POST /action/look` aims Muse's head/body synchronously toward coordinates (`target`), a block (`block`, optional `face`), an entity (`entity_id`), an online player (`player`), or explicit `yaw`/`pitch` degrees, returning the normalized resulting `yaw` and `pitch`.
- [ ] `POST /action/use_item` supports both instant item activation (`hold_ticks = 0`) and timed hold-and-release (`hold_ticks` in `1..200`, e.g., bows, crossbows, shields, potions, tridents, and modded chargeable items) with optional aim target, rare-item `SafetyGuard` checks, early-completion detection, and guaranteed `stopUsingItem()` cleanup on cancel or combat pause.
- [ ] Free hotbar slot selection (`0..8`, including **empty** slots) works via `POST /action/hotbar` and via optional `hotbar_slot` on `POST /action/equip`, and `GET /world/state` exposes `companion.selected_hotbar_slot`, `companion.alive`, `companion.awaiting_respawn`, and `companion.sleeping`.
- [ ] `POST /action/sleep` navigates to a specified or nearby free bed (normalizing FOOT/HEAD halves and never triggering bed explosions in non-spawn dimensions), enters sleep without `CompanionCoopHandler` immediately waking her when no real player is sleeping, supports `{ "wake": true }`, and maps every vanilla `BedSleepingProblem` to clear machine-readable codes (`not_night_or_storm`, `monsters_nearby`, `bed_obstructed`, `bed_occupied`, `bed_explodes_dimension`, `no_bed_found`, `bed_unreachable`).
- [ ] `POST /action/respawn` strictly respawns Muse **only** when dead or awaiting respawn (rejecting a living companion with `ok: false, code: "not_dead"`), paired with `[survival].autoRespawn` (default `false` so Muse/owner can inspect `companion_died` and coordinates before respawning), `/aurelia respawn` owner command, and `companion_respawned` event.
- [ ] `POST /action/rescue` provides an explicit return-to-bed/spawn (or `mode: "unstuck"`) relocation that is never disguised as respawn, guarded by pure-Java `RescuePolicy`: rejects dead companion (`companion_dead`), blocks combat escape (`in_combat` while combat active or within `[safety].rescueCombatLockSeconds`), enforces `[safety].rescueCooldownSeconds` (`rescue_cooldown`), requires either verified stuck state (`reason: "stuck"`) or owner confirmation/trust (`reason: "owner_request"`), and emits `companion_rescued`.
- [ ] `POST /action/input` executes bounded 20 TPS motor pulses (`jump`, `sneak`, `sprint`, plus optional bounded `forward`/`strafe` stride) for `1..100` ticks — firing real server-side jump (`jumpFromGround()` / `LivingJumpEvent`) and crouch/sneak transitions for modded blocks such as Elevators and Travel Anchors, reporting `delta_y`/`teleported`, and always resetting all input flags on completion, cancel, or combat pause.
- [ ] Pure-Java offline unit tests cover look math, use-item state machine, hotbar/equip empty-slot selection, sleep problem mapping, respawn/autoRespawn policy, rescue safeguards, input pulse bounds, and all 7 new routes in `BrainBridgeServerTest`; `./gradlew.bat test build` passes cleanly.
- [ ] `_shared/api-contract.md` and `aurelia-openapi.yaml` document all 7 new endpoints, new events (`companion_respawned`, `companion_rescued`), and new `world/state` fields; `mod_version` and OpenAPI `info.version` are bumped to `1.3.0`.

## 2. In Scope

### 2.1 `POST /action/look` (Synchronous Aiming)
- Add pure-Java `LookMath` in `dev.aurelia.action`:
  - `computeAngles(eyeX, eyeY, eyeZ, targetX, targetY, targetZ)` returning normalized `(yaw, pitch)` matching Minecraft conventions (`yaw` wrapped to `[-180, 180)`, `pitch` clamped to `[-90, 90]`).
  - `normalizeYaw(double)` and `clampPitch(double)` helpers.
- Add synchronous `LookAction` in `dev.aurelia.action`:
  - Accepts one target mode: `target` (`{x, y, z}`), `block` (`{x, y, z}` + optional `face`), `entity_id` (int), `player` (string username/UUID), or explicit `yaw` and/or `pitch` (preserving the omitted axis from current rotation).
  - Validates same-dimension target (`entity_not_found`, `player_not_found`, `wrong_dimension`) and requires a living companion (`companion_dead`).
  - Applies `setYRot`, `setXRot`, `setYHeadRot`, `setYBodyRot` directly on the server thread without cancelling the active `ActionRunner` task.
  - Returns `{ ok, target_kind, yaw, pitch, distance }`.

### 2.2 `POST /action/use_item` (Instant & Timed Hold-and-Release)
- Add pure-Java `UseItemTracker` in `dev.aurelia.action` handling validation (`hold_ticks` clamped/validated `0..200`, `hand` in `main|off`, `release_on_complete` default `true`), tick counting, early natural finish vs timed release transitions.
- Add tick-based `UseItemAction` (`type = "use_item"`, `statusLabel = "using item"`) in `dev.aurelia.action`:
  - Rejects empty hand (`empty_hand`) and evaluates `SafetyGuard.evaluateRareItem(...)` with optional `confirmation_id` before activating rare items (`rare_item_locked`).
  - Optionally aims at `look_at` (`{x, y, z}`) or `entity_id` before start and right before release.
  - Instant mode (`hold_ticks == 0`): invokes `companion.gameMode.useItem(companion, level, stack, hand)`, swings hand, and completes with `{ item_id, hand, result, consumes_action, hold_ticks: 0 }`.
  - Hold mode (`hold_ticks > 0`): starts item use via `gameMode.useItem(...)` (falling back to `companion.startUsingItem(hand)` when `getUseDuration(stack, companion) > 0` and not yet using), holds for `hold_ticks` ticks, completes early if `isUsingItem()` ends naturally (`completed_early: true`, e.g., drinking potions), otherwise calls `companion.releaseUsingItem()` (when `release_on_complete = true`) or `companion.stopUsingItem()` (when `false`).
  - `onCancel` and `onCombatPause` unconditionally call `companion.stopUsingItem()`.

### 2.3 Free Hotbar Selection (`POST /action/hotbar` & Enhanced `POST /action/equip`)
- Add `POST /action/hotbar` (synchronous one-shot):
  - Request: `{ "slot": 0..8 }` (required integer in `0..8`).
  - Sets `companion.getInventory().selected = slot` unconditionally, including **empty** slots (allowing bare-handed interactions/punches).
  - Returns `{ ok: true, slot, previous_slot, empty, item }`.
- Enhance `EquipAction` (`POST /action/equip`):
  - Add optional `hotbar_slot` (`0..8`) to `BridgeState.EquipActionRequest` that delegates to free hotbar selection (allowing empty slots) without breaking existing `inventory_slot` empty-slot checks.
- Extend `WorldStateSerializer.CompanionStateData`:
  - Add `selected_hotbar_slot` (`int`, `0..8`), `alive` (`boolean`), `awaiting_respawn` (`boolean`), and `sleeping` (`boolean`) (keeping backward-compatible constructor overloads for existing tests).

### 2.4 `POST /action/sleep` & Explicit Sleep Isolation
- Add pure-Java `SleepOutcomeMapper` in `dev.aurelia.action` mapping vanilla `Player.BedSleepingProblem` names and pre-checks into deterministic `(code, message)` pairs (`not_night_or_storm`, `monsters_nearby`, `bed_obstructed`, `bed_occupied`, `bed_explodes_dimension`, `bed_unreachable`, `no_bed_found`, `not_a_bed`, `sleep_blocked`).
- Add tick-based `SleepAction` (`type = "sleep"`, `statusLabel = "sleeping"`) in `dev.aurelia.action`:
  - Request fields: optional `bed` (`{x, y, z}`), optional `radius` (`2..64`, default `COOP_BED_SEARCH_RADIUS`), optional `wake` (`boolean`, default `false`), optional `wait_until_awake` (`boolean`, default `false`, bounded at `2400` ticks), optional `confirmation_id`.
  - When `wake: true`: wakes companion cleanly (`stopSleepInBed(true, true)`), clears explicit-sleep marker, and completes immediately (`status: "awake"`).
  - Pre-checks `BedBlock.canSetSpawn(level)` BEFORE interacting so beds never explode in the Nether/End (`bed_explodes_dimension`).
  - Normalizes `BedPart.FOOT` to `BedPart.HEAD`, checks `SafetyGuard` `INTERACT`, checks `BedBlock.OCCUPIED`, dismounts if passenger, navigates within `<= 3.0` blocks of the bed head using `LocomotionController`, then calls `companion.startSleepInBed(bedHeadPos)`.
  - Reports `spawn_point_updated`, `bed_pos`, `sleeping`, and clear mapped failure codes on error.
- Update `CompanionCoopHandler`:
  - Track `coopInitiatedSleep` vs `explicitSleepActive` so `tickSmartBedSleep(...)` only auto-wakes Muse when co-op auto-sleep put her in bed — never immediately waking a companion who slept via `POST /action/sleep` while no real player is sleeping.
  - Clear `explicitSleepActive` naturally when Muse stops sleeping (dawn, damage, `/action/stop`, or `{ "wake": true }`).

### 2.5 Configurable `autoRespawn` & `POST /action/respawn`
- Add config key in `AureliaConfig` under `[survival]`:
  - `autoRespawn` (`boolean`, default `false`): when `true`, `CompanionSessionManager.onServerTick()` automatically respawns Muse after the 20-tick death animation (or immediately under `doImmediateRespawn`); when `false`, Muse enters `awaiting_respawn` state until `POST /action/respawn` or `/aurelia respawn` is invoked.
- Update `SyntheticPlayer`:
  - Track `awaitingRespawn` cleanly (`isAwaitingRespawn()`, `markAwaitingRespawn()`), keeping `deathTime` progression while dead and resetting flags in `resetAfterDeath()`.
- Update `CompanionSessionManager`:
  - On `onLivingDeath`: stop any active `ActionRunner` action with reason `"companion_died"`, and include `auto_respawn` and `awaiting_respawn` in the `companion_died` event payload.
  - In `onServerTick`: while `player.isDeadOrDying() || player.isAwaitingRespawn()`, only auto-respawn when `autoRespawn` is `true` and `isAwaitingRespawn()` is `true`; otherwise skip survival/combat/actionRunner/coop ticks cleanly while keeping `companion_online: true`.
  - Add `requireAliveCompanion()` guard for live-only action endpoints (`companion_dead` -> `409 Conflict` when companion is dead/awaiting respawn).
  - Add `respawnAction()` for `POST /action/respawn`:
    - Strictly rejects a living companion (`!player.isDeadOrDying() && !player.isAwaitingRespawn()`) with `{ ok: false, code: "not_dead", message: "Companion is alive; use POST /action/rescue for stuck recovery instead of respawn." }`.
    - When dead or awaiting respawn, executes `respawnCompanion(player, "api_respawn")`, publishes `companion_respawned` (`{ uuid, username, source, dimension, position, last_death }`), and returns `{ ok: true, respawned: true, dimension, position, last_death, event_id }`.
  - Add `/aurelia respawn` command in `AureliaCommands` so the owner can manually respawn Muse in-game when `autoRespawn = false`.

### 2.6 `POST /action/rescue` (Guarded Return-to-Spawn / Unstuck)
- Add config keys in `AureliaConfig` under `[safety]`:
  - `rescueCooldownSeconds` (`int`, default `120`, range `10..3600`).
  - `rescueCombatLockSeconds` (`int`, default `10`, range `0..120`).
- Add pure-Java `RescuePolicy` in `dev.aurelia.safety` evaluating all safeguards deterministically (clock-injectable for offline tests):
  - Rejects if companion is dead/awaiting respawn -> `companion_dead`.
  - Rejects if combat is active, retreating from threat, or damage was taken within `rescueCombatLockSeconds` -> `in_combat` (with `retry_after_seconds`).
  - Rejects if within `rescueCooldownSeconds` of the last successful rescue -> `rescue_cooldown` (with `retry_after_seconds`).
  - Requires explicit `reason` in `{"stuck", "owner_request"}`:
    - `"stuck"`: requires runtime-verified stuck state (recent `action_stuck` / locomotion failure within last 60s, OR physically trapped in wall/cobweb/lava/void/enclosed pit with no horizontal exit); otherwise rejects with `not_stuck`.
    - `"owner_request"`: requires `/aurelia trust` active OR an approved `confirmation_id` from `ConfirmationManager` (scope `"rescue"`); otherwise rejects with `owner_confirmation_required` (`requires_confirmation: true`, `scope: "rescue"`).
- Wire `POST /action/rescue` in `CompanionSessionManager`:
  - Request fields: `reason` (`"stuck"` | `"owner_request"`), optional `mode` (`"spawn"` default = bed/respawn anchor/world spawn, or `"unstuck"` = local safe spot), optional `confirmation_id`, optional `notes`.
  - Tracks `lastDamageAtMs`, `lastStuckEventAtMs` (updated when `ActionRunner` publishes `action_stuck` or locomotion fails), and `lastRescueAtMs`.
  - On approval: stops any active action (`"rescued"`), teleports companion safely via `teleportSafely(...)` (preserving inventory and vitals — never kills or respawns), records cooldown timestamp, emits explicit `companion_rescued` event (`{ uuid, username, reason, mode, from, to, verified_stuck, confirmation_id, cooldown_seconds }`), and returns `{ ok: true, rescued: true, mode, reason, from, to, cooldown_seconds, event_id }`.

### 2.7 `POST /action/input` (Bounded Motor Pulses)
- Add pure-Java `InputPulseSpec` in `dev.aurelia.action`:
  - Validates `jump` (boolean), `sneak` (boolean), `sprint` (boolean), `forward` (`-1.0..1.0`, default `0.0`), `strafe` (`-1.0..1.0`, default `0.0`), `duration_ticks` (`1..100`, default `1` for pure jump else `5`).
  - Rejects empty pulses where no motor input is active; suppresses `sprint` when `sneak` is active (vanilla rule).
- Add tick-based `InputPulseAction` (`type = "input"`, `statusLabel = "controlling"`) in `dev.aurelia.action`:
  - Each tick:
    - If `sneak`: sets `companion.setShiftKeyDown(true)` and `Pose.CROUCHING`.
    - If `sprint` (and not sneaking): sets `companion.setSprinting(true)`.
    - If `jump`: sets `companion.setJumping(true)`; when `onGround()` calls `companion.jumpFromGround()` (firing NeoForge `LivingJumpEvent` for modded blocks like Elevators/Travel Anchors), or applies gentle upward swim velocity in water.
    - If `forward != 0` or `strafe != 0`: applies bounded horizontal velocity along Muse's `yRot` capped to vanilla sneak/walk/sprint speed.
  - Always clears `setJumping(false)`, `setShiftKeyDown(false)`, `setSprinting(false)`, and restores `Pose.STANDING` on completion, `onCancel`, and `onCombatPause`.
  - Completion details include `ticks_executed`, `inputs`, `start_position`, `end_position`, `delta_y`, `moved_distance`, and `teleported` (`moved_distance >= 2.0` or `|delta_y| >= 2.0`, surfacing Elevator / Travel Anchor transitions clearly).

### 2.8 Bridge Routes, OpenAPI, Contract & Version Metadata
- Register all 7 routes in `BrainBridgeServer`, `BridgeState.WorldOperations`, and `AureliaMod.MinecraftWorldOperations`:
  - `POST /action/look`
  - `POST /action/use_item`
  - `POST /action/hotbar`
  - `POST /action/sleep`
  - `POST /action/respawn`
  - `POST /action/rescue`
  - `POST /action/input`
- Update `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, and bump `mod_version` (`gradle.properties`) and OpenAPI `info.version` to `1.3.0`.

## 3. Out of Scope

- Replacing high-level pathfinding (`MoveAction`, `FollowAction`) or combat controllers with low-level `/action/input` loops.
- Modifying `ContainerInspectAction` / `ContainerAccessResolver` / `DropCollectionTracker` (completed in `m21`).
- Adding Lua `host.*` bindings for the new verbs (can follow later if skills need them).
- Bypassing `SafetyGuard`, FTB Chunks claims, or survival reach limits.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[survival].autoRespawn`, `[safety].rescueCooldownSeconds`, `[safety].rescueCombatLockSeconds` + resolvers |
| `src/main/java/dev/aurelia/player/SyntheticPlayer.java` | edit | Track `awaitingRespawn` cleanly separately from auto-respawn consumption |
| `src/main/java/dev/aurelia/player/CompanionCoopHandler.java` | edit | Distinguish explicit `/action/sleep` from co-op auto-sleep so explicit sleepers are not immediately woken |
| `src/main/java/dev/aurelia/player/WorldStateSerializer.java` | edit | Add `selected_hotbar_slot`, `alive`, `awaiting_respawn`, and `sleeping` to `CompanionStateData` |
| `src/main/java/dev/aurelia/action/LookMath.java` | create | Pure-Java yaw/pitch calculation and angle normalization |
| `src/main/java/dev/aurelia/action/LookAction.java` | create | Synchronous `POST /action/look` executor |
| `src/main/java/dev/aurelia/action/UseItemTracker.java` | create | Pure-Java validation and hold/release state machine for `POST /action/use_item` |
| `src/main/java/dev/aurelia/action/UseItemAction.java` | create | 20 TPS `POST /action/use_item` action with instant/hold/release and rare-item guard |
| `src/main/java/dev/aurelia/action/EquipAction.java` | edit | Add free hotbar slot selection helper (`0..8`, empty allowed) for `/action/hotbar` and `equip.hotbar_slot` |
| `src/main/java/dev/aurelia/action/SleepOutcomeMapper.java` | create | Pure-Java `BedSleepingProblem` -> wire error code/message mapper |
| `src/main/java/dev/aurelia/action/SleepAction.java` | create | 20 TPS `POST /action/sleep` navigation + bed sleep/wake action |
| `src/main/java/dev/aurelia/safety/RescuePolicy.java` | create | Pure-Java rescue guard (alive, combat-lock, cooldown, verified stuck vs owner confirmation) |
| `src/main/java/dev/aurelia/action/InputPulseSpec.java` | create | Pure-Java bounded motor pulse validation and directional vector helper |
| `src/main/java/dev/aurelia/action/InputPulseAction.java` | create | 20 TPS `POST /action/input` bounded jump/sneak/sprint/stride pulse action |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Wire `autoRespawn`, `requireAliveCompanion()`, `respawnAction()`, `rescueAction()`, stuck/damage timestamps, and new action starters |
| `src/main/java/dev/aurelia/command/AureliaCommands.java` | edit | Add `/aurelia respawn` owner command |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add request records and `WorldOperations` methods for the 7 new endpoints |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Route and validate the 7 new endpoints and map `companion_dead:` to HTTP 409 |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Pass new config suppliers to `CompanionSessionManager` and implement new `MinecraftWorldOperations` methods |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document the 7 endpoints, `companion_respawned`/`companion_rescued` events, new `world/state` fields, and bump `info.version` to `1.3.0` |
| `_shared/api-contract.md` | edit | Add the 7 new `/action/*` endpoints under Vanilla Actions, Magic & Locomotion |
| `gradle.properties` | edit | Bump `mod_version` to `1.3.0` |
| `src/test/java/dev/aurelia/action/LookMathTest.java` | create | Pure-Java unit tests for yaw/pitch math and angle normalization |
| `src/test/java/dev/aurelia/action/UseItemTrackerTest.java` | create | Pure-Java unit tests for instant/hold/release/early-finish/cancel rules |
| `src/test/java/dev/aurelia/action/SleepOutcomeMapperTest.java` | create | Pure-Java unit tests for bed sleeping problem mappings |
| `src/test/java/dev/aurelia/safety/RescuePolicyTest.java` | create | Pure-Java unit tests for combat-lock, cooldown, stuck vs owner-confirmation, and dead rejection |
| `src/test/java/dev/aurelia/action/InputPulseSpecTest.java` | create | Pure-Java unit tests for motor pulse bounds, sneak/sprint precedence, and movement vectors |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add HTTP route/validation/error tests for all 7 new endpoints |

## 5. Architecture / Contract Impact

- **Locked decisions (`_shared/decisions.md`):** none broken; 100% Survival and 2-layer architecture are preserved (`POST /action/respawn` strictly requires dead/awaiting respawn, `POST /action/rescue` enforces anti-combat-escape + cooldown + stuck/owner-confirmation guards + audit event, `POST /action/input` is bounded to `1..100` ticks, and `use_item`/`sleep` enforce `SafetyGuard`).
- **API contract (`_shared/api-contract.md`, requires approval with this spec):** adds 7 endpoints to the Vanilla Actions, Magic & Locomotion group:
  - `POST /action/look`
  - `POST /action/use_item`
  - `POST /action/hotbar`
  - `POST /action/sleep`
  - `POST /action/respawn`
  - `POST /action/rescue`
  - `POST /action/input`
- **Config additions (`aurelia-common.toml`):** `[survival].autoRespawn` (default `false`), `[safety].rescueCooldownSeconds` (default `120`), `[safety].rescueCombatLockSeconds` (default `10`).

## 6. Verification Plan (for `02_deliver`)

1. Run targeted new unit tests:
   - `./gradlew.bat test --tests "dev.aurelia.action.LookMathTest" --tests "dev.aurelia.action.UseItemTrackerTest" --tests "dev.aurelia.action.SleepOutcomeMapperTest" --tests "dev.aurelia.safety.RescuePolicyTest" --tests "dev.aurelia.action.InputPulseSpecTest" --tests "dev.aurelia.bridge.BrainBridgeServerTest"`
2. Run the full test suite and build:
   - `./gradlew.bat test build`
3. Verify workspace links and generated indexes:
   - `python -I _tools/links.py`
4. Review git diff against acceptance criteria in `check.md`, update affected `map/` cards (`brain-bridge-server.md`, `action-runner-and-actions.md`, `synthetic-player-and-net.md`, `session-manager.md`, `coop-and-inventory-ui.md`, `safety-guard.md`), and write `summary.md`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
