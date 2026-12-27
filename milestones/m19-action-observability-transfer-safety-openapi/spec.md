# Spec - m19-action-observability-transfer-safety-openapi

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `FollowAction` never silently swallows locomotion failures: it publishes an explicit `action_stuck` event (with `action_id`, `type`, `code`, `reason`, `consecutive_failures`, `target_distance`, `position`, `target_position`, `will_retry`) when movement stalls, reflects stuck state in its progress payload, and escalates to `action_failed` after 3 consecutive unrecovered failures while the target has not moved.
- [ ] `MoveAction` publishes an explicit `action_stuck` event when `LocomotionController` enters replan/stuck recovery and includes structured failure metadata (`code`, `reason`, `distance_remaining`, `replans`, `target`) when failing. `LocomotionController.updateGoal(...)` no longer unconditionally resets `replans` to `0` on minor target jitter.
- [ ] `GET /world/state` exposes `companion.current_action` (nullable object) containing `id`, `type`, `status`, `elapsed_ticks`, `social_paused`, `suspended` (with `suspended_reason` when paused for combat/survival), `details`, and live `progress` (e.g., `distance_remaining`, `step_index`, `path_length`, `replans`, `stuck`, `mined_count`/`target_count`).
- [ ] `POST /container/transfer` (both immediate and async, menu and `IItemHandler`) never destroys extracted items on full/mismatched player inventory (re-inserts unplaced remainder into the container or drops it safely at the companion's feet if re-insertion is rejected), NEVER returns `transferred_count: null`, always returns integer `transferred_count`, `requested_count`, `remaining_count`, boolean `partial`, optional `partial_reason`, and explicit error codes (`inventory_full`, `container_full`, `pickup_blocked`, `slot_incompatible`, etc.) when zero items move.
- [ ] `src/main/resources/openapi/aurelia-openapi.yaml` documents portable 3x3 crafting (e.g., Crafting Table on a Stick) on `/action/craft`, documents `companion.current_action`, `action_stuck`, updated `ContainerTransferResponse` fields, and schema freshness fields; `GET /health` and `POST /session/join` return `schema_version`, `schema_hash` (SHA-256 of `aurelia-openapi.yaml`), and `openapi_path: "/openapi.yaml"`; `GET /openapi.yaml` sets `ETag` and `Cache-Control: no-store`.
- [ ] An offline JUnit contract test verifies that every HTTP route handled by `BrainBridgeServer` is present in `aurelia-openapi.yaml`.

## 2. In Scope

### A. Explicit Stuck & Failure Events (`FollowAction`, `MoveAction`, `ActionRunner`)
- Add a throttled stuck-event callback or helper on `ActionContext` / `ActionRunner` so active actions can emit `action_stuck` events onto `BridgeState.eventQueue()` with uniform envelope fields: `action_id`, `type`, `code`, `reason`, `position`, `details`.
- Update `FollowAction`:
  - Track `consecutiveFailures`, `lastErrorCode`, `lastErrorReason`, and `stuck` state.
  - On `LocomotionController.TickOutcome.FAILED`, emit `action_stuck` (`will_retry: consecutiveFailures < MAX_CONSECUTIVE_FAILURES`), increment `consecutiveFailures`, and enter cooldown (`REPLAN_COOLDOWN_TICKS = 40`) only while `consecutiveFailures < 3`.
  - When `consecutiveFailures >= 3` without the target moving (`>= REPLAN_RESET_MOVE_SQ`), terminate with `ActionTickResult.failed(code, reason, details)` so `ActionRunner` emits `action_failed`.
  - Reset `consecutiveFailures`, `stuck`, and last error fields whenever the companion arrives within range, makes locomotion arrival, or the target moves beyond `REPLAN_RESET_MOVE_SQ`.
- Update `MoveAction` + `LocomotionController`:
  - Expose read-only progress/diagnostic accessors on `LocomotionController` (`stepIndex()`, `pathLength()`, `replans()`, `lastReplanCode()`, `lastReplanMessage()`, `consumeReplanEvent()`, `distanceToGoal(player)`).
  - When `LocomotionController` triggers a replan due to stuck/placement/break failure, record the event so `MoveAction` publishes a throttled `action_stuck` event (`will_retry: true`, `replans`, `max_replans`, `distance_remaining`).
  - Only reset `replans` in `LocomotionController.updateGoal(newGoal)` when the new goal moves materially (`> 2.5` blocks from the previous goal) rather than resetting on every `> 1.0` block jitter.
  - Enrich `MoveAction` failure details with `distance_remaining`, `replans`, and `flight_provider`.

### B. `current_action` & Live Progress in `GET /world/state`
- Extend `CompanionAction` with `default Map<String, Object> progress(ActionContext ctx)` (defaulting to `Map.of()`) and implement live progress snapshots on `MoveAction`, `FollowAction`, `MineAction`, `InteractAction`, `ContainerTransferAction`, and `CraftAction` (where available).
- Update `ActionRunner`:
  - Track `activeActionElapsedTicks` and `suspendedReason` (`combat` / `survival:<reason>`).
  - Mirror a structured snapshot (`id`, `type`, `status`, `elapsed_ticks`, `social_paused`, `suspended`, `suspended_reason`, `details`, `progress`) into `BridgeState.setActiveActionSummary(...)` on start, tick, suspend, resume, and clear to `null` on finish/cancel.
  - When an action is suspended by combat or survival reflexes, preserve `current_action` with `suspended: true` and `suspended_reason` instead of clearing it to `null` so Muse knows `follow` is paused rather than cancelled.
- Extend `WorldStateSerializer.CompanionStateData` (with backwards-compatible constructor overload) and `CompanionSessionManager.captureWorldState()` to include nullable `current_action` inside `companion`.

### C. Lossless Container Transfers & Explicit Partial/Full Contract
- Add pure-Java transfer outcome helpers (e.g., `ContainerTransferContract` or static helpers in `ContainerInspector` tested offline) enforcing:
  - `transferred_count`: always integer `>= 0` (never `null`).
  - `requested_count`: always integer `>= 0` (exact caller `count` when provided; otherwise total matched/attempted count, or `0` on pre-transfer validation failure).
  - `remaining_count`: `Math.max(0, requested_count - transferred_count)`.
  - `partial`: `transferred_count > 0 && remaining_count > 0`.
  - `partial_reason`: non-null string when `partial == true` (`inventory_full`, `container_full`, `rare_item_locked`, `insufficient_items`, `slot_limit`).
  - Explicit zero-transfer error codes distinguishing `inventory_full` vs `pickup_blocked` (withdraw) and `container_full` vs `slot_incompatible` (deposit), always including `ok: false`, `transferred_count: 0`, `requested_count`, `remaining_count`, `partial: false`.
- Fix `ContainerInspector.transferViaItemHandler` withdraw safety:
  - After `extracted = bundle.extractItem(srcIdx, toTake, false)` and `moved = insertIntoPlayerInventory(inv, extracted, targetSlot)`, if `moved < extracted.getCount()`, compute `leftover = extracted.copyWithCount(extracted.getCount() - moved)`.
  - Attempt to re-insert `leftover` into `srcIdx` first, then any accepting slot in `bundle`.
  - If any remainder still cannot be re-inserted, drop it cleanly into the world at the companion's position (`companion.drop(leftover, false)`) so items can never vanish, and include `dropped_overflow_count` in the response.
- Ensure `ContainerTransferAction` preserves all structured transfer fields (`transferred_count`, `requested_count`, `remaining_count`, `partial`, `partial_reason`) in both `action_completed` and `action_failed` event `details`.

### D. OpenAPI Documentation & Schema Freshness
- Update `src/main/resources/openapi/aurelia-openapi.yaml` (bump `info.version` to `1.1.0`):
  - Document automatic portable 3x3 crafting support (Crafting Table on a Stick / `PortableCraftingMatcher`) in `POST /action/craft` description and `CraftActionRequest`.
  - Document `companion.current_action` (`CurrentActionState` schema) in `CompanionState`.
  - Document `action_stuck` in event descriptions/schemas.
  - Update `ContainerTransferResponse` with required integer `transferred_count`, `requested_count`, `remaining_count`, boolean `partial`, optional `partial_reason`, optional `dropped_overflow_count`.
  - Add `schema_version`, `schema_hash`, and `openapi_path` to `HealthResponse` and `SessionJoinResponse`.
- Update `BrainBridgeServer`:
  - Compute SHA-256 hex digest (`openApiSchemaHash`) and extract `info.version` (`openApiSchemaVersion`) from `openApiSchemaBytes` at startup.
  - Include `schema_version`, `schema_hash`, and `openapi_path: "/openapi.yaml"` in `GET /health` and `POST /session/join`.
  - Set `ETag: "<schema_hash>"` and `Cache-Control: no-store` headers on `GET /openapi.yaml`.
- Update `mod_version` in `gradle.properties` when packaging.

## 3. Out of Scope

- Changing `PathGrid` cell classification for doors, slabs, stairs, carpets, or fences (`m20`).
- Changing ground stuck detection to goal-progress tracking, temporary node penalties, partial-path limits, water-exit physics, or drowning submersion checks (`m20`).
- Refactoring `/container/inspect` into an async `ContainerInspectAction`, container face targeting, or `BoundedDropCollector` skip lists (`m21`).
- Adding new action endpoints (`/action/look`, `/action/use_item`, hotbar, `/action/sleep`, `/action/respawn`, `/action/rescue`, `/action/input`) (`m22`).
- Client-side changes inside the external `muse.ai` connector (only server-side `schema_version`/`schema_hash`/`ETag` freshness signals are in scope here).

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/action/CompanionAction.java` | edit | Add `progress(ActionContext)` default method and stuck-event helper on `ActionContext` |
| `src/main/java/dev/aurelia/action/ActionRunner.java` | edit | Emit `action_stuck`, track elapsed ticks & suspended state, publish rich `current_action` summary |
| `src/main/java/dev/aurelia/action/FollowAction.java` | edit | Emit `action_stuck` on locomotion failure, escalate to `action_failed` after 3 unrecovered stalls, expose live progress |
| `src/main/java/dev/aurelia/action/MoveAction.java` | edit | Emit `action_stuck` on replan, enrich failure details and live progress |
| `src/main/java/dev/aurelia/action/MineAction.java` | edit | Implement live `progress(ActionContext)` (`phase`, `mined_count`, `target_count`) |
| `src/main/java/dev/aurelia/action/InteractAction.java` | edit | Implement live `progress(ActionContext)` |
| `src/main/java/dev/aurelia/action/ContainerTransferAction.java` | edit | Implement live `progress(ActionContext)` and propagate structured transfer counts on failure |
| `src/main/java/dev/aurelia/locomotion/LocomotionController.java` | edit | Expose progress/replan diagnostics and tighten `updateGoal` replan reset threshold |
| `src/main/java/dev/aurelia/player/WorldStateSerializer.java` | edit | Add nullable `current_action` field to `CompanionStateData` and JSON serialization |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Pass `bridgeState.activeActionSummary()` into `captureWorldState()` |
| `src/main/java/dev/aurelia/storage/ContainerInspector.java` | edit | Make `IItemHandler` withdraw lossless (re-insert/drop overflow), add `partial`/`requested_count`/`remaining_count`/`partial_reason`, guarantee integer `transferred_count` on all paths, refine full vs blocked error codes |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Compute OpenAPI SHA-256 hash/version, return freshness fields on `/health` & `/session/join`, add `ETag` + `Cache-Control: no-store` on `/openapi.yaml` |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Bump to `1.1.0`; document portable crafting, `current_action`, `action_stuck`, transfer contract fields, and schema freshness fields |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Test `schema_version`/`schema_hash`/`ETag` headers and OpenAPI route-coverage parity |
| `src/test/java/dev/aurelia/player/WorldStateSerializerTest.java` | edit | Test `companion.current_action` serialization (running, suspended, and `null` when idle) |
| `src/test/java/dev/aurelia/storage/ContainerTransferContractTest.java` | create | Pure-Java unit tests for partial/full transfer contract, non-null `transferred_count`, and overflow re-insertion/drop safety |
| `src/test/java/dev/aurelia/action/ActionObservabilityTest.java` | create | Pure-Java unit tests for `FollowAction` stuck-streak escalation and `ActionRunner` `current_action` / `action_stuck` lifecycle |
| `gradle.properties` | edit | Bump `mod_version` for release packaging |

## 5. Architecture / Contract Impact

- **Locked decisions affected:** none (`_shared/decisions.md` unchanged).
- **API contract impact:** additive, backwards-compatible response fields (`companion.current_action`, `partial`/`requested_count`/`remaining_count`/`partial_reason`, `schema_version`/`schema_hash`/`openapi_path`), new event type `action_stuck`, and guaranteed non-null integer `transferred_count` on `POST /container/transfer`. No existing endpoints removed or renamed. `_shared/api-contract.md` does not require new endpoint entries for `m19`.

## 6. Verification Plan (for `02_deliver`)

1. `./gradlew test` — all existing and new unit tests pass (`BrainBridgeServerTest`, `WorldStateSerializerTest`, `ContainerTransferContractTest`, `ActionObservabilityTest`, and full suite).
2. `./gradlew build` — full NeoForge 1.21.1 mod JAR compiles cleanly without errors.
3. Verify OpenAPI YAML validity and 100% route-coverage test against `BrainBridgeServer`.
4. `python -I _tools/links.py` and `python -I _tools/index.py milestones`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
