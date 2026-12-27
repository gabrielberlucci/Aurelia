# Delivery Summary - m19-action-observability-transfer-safety-openapi

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Explicit stuck & failure events (`FollowAction`, `MoveAction`, `LocomotionController`, `ActionRunner`):**
  - Added `CompanionAction.progress(ActionContext)` default method and `ActionContext.emitStuck(...)` callback (keeping a 5-arg backwards-compatible constructor so `MinecraftSkillHostBridge` stays untouched).
  - Extracted pure-Java `FollowAction.StuckStreakTracker`: emits `action_stuck` (with `consecutive_failures`, `target_distance`, `target_position`, `will_retry`) on locomotion failures, cools down for 40 ticks while `< 3`, resets on arrival or target movement (`>= 1.5` blocks), and escalates to `action_failed` on the 3rd consecutive unrecovered failure.
  - Added read-only diagnostic/progress accessors on `LocomotionController` (`stepIndex()`, `pathLength()`, `replans()`, `maxReplans()`, `lastReplanCode()`, `lastReplanMessage()`, `consumeReplanEvent()`, `distanceToGoal(player)`), tightened `updateGoal` replan reset threshold to `> 2.5` blocks (`REPLAN_RESET_DISTANCE_SQ = 6.25`), and updated `MoveAction` to emit throttled `action_stuck` events on replan and report `distance_remaining`, `replans`, and `flight_provider` on failure.
  - Extracted pure-Java `ActionObservabilitySupport` (`buildActionSummary`, `buildActionStuckPayload`, `StuckEventThrottle`) delegated from `ActionRunner`.
- **Live `companion.current_action` in `GET /world/state`:**
  - Updated `ActionRunner` to track `activeActionElapsedTicks` and `suspendedReason`, preserve `current_action` on combat (`"combat"`) and survival (`"survival:<reason>"`) suspension instead of clearing it to `null`, clear it only on finish/cancel, and made `BridgeState.setActiveActionSummary` null-safe (supporting `"suspended_reason": null`).
  - Implemented live `progress(ActionContext)` snapshots across `MoveAction`, `FollowAction`, `MineAction`, `InteractAction`, and `ContainerTransferAction`.
  - Extended `WorldStateSerializer.CompanionStateData` with nullable `current_action` while preserving all existing constructor overloads, and wired `CompanionSessionManager.captureWorldState()` to pass `bridgeState.activeActionSummary()`.
- **Lossless container transfers & partial/full contract (`ContainerTransferContract`, `ContainerInspector`, `ContainerTransferAction`):**
  - Added pure-Java `ContainerTransferContract` enforcing non-null integer `transferred_count`, `requested_count`, `remaining_count`, boolean `partial`, optional `partial_reason`, explicit full-vs-blocked/incompatible error codes (`inventory_full`, `pickup_blocked`, `container_full`, `slot_incompatible`, `no_compatible_upgrade_slot`), and overflow recovery ordering.
  - Updated `ContainerInspector.transferViaItemHandler` withdraw so unplaced leftover items are re-inserted into `srcIdx` first, then any accepting slot in `bundle`, and finally dropped safely via `companion.drop(leftover, false)` with `dropped_overflow_count` reported.
  - Updated `ContainerInspector` transfer error paths (both menu and `IItemHandler`) and `ContainerTransferAction` failure paths to always return structured zero-transfer counts instead of `null` or bare error maps.
- **OpenAPI `1.1.0` documentation & schema freshness (`aurelia-openapi.yaml`, `BrainBridgeServer`):**
  - Bumped `info.version` to `1.1.0`; documented portable 3x3 crafting (e.g., Crafting Table on a Stick) on `/action/craft` and `CraftActionRequest`, `CurrentActionState` (`companion.current_action`), `ActionStuckEventPayload` (`action_stuck`), `ContainerTransferResponse`, and schema freshness fields on `HealthResponse` / `SessionJoinResponse`.
  - Updated `BrainBridgeServer` to compute SHA-256 `openApiSchemaHash` and extract `openApiSchemaVersion` once at startup, return `schema_version`, `schema_hash`, and `openapi_path: "/openapi.yaml"` on `/health` and `/session/join`, and set `ETag` + `Cache-Control: no-store` on `GET /openapi.yaml`.
  - Bumped `mod_version` in `gradle.properties` from `1.1.0` to `1.2.0`.

## Files Created or Changed

- `src/main/java/dev/aurelia/action/CompanionAction.java` — added `progress(ActionContext)` default, `StuckEventEmitter`, and backwards-compatible `ActionContext` overload
- `src/main/java/dev/aurelia/action/ActionObservabilitySupport.java` — created pure-Java helpers for `current_action` snapshots, `action_stuck` payloads, and throttling
- `src/main/java/dev/aurelia/action/ActionRunner.java` — tracked elapsed ticks & suspension reason, emitted throttled `action_stuck` events, preserved suspended `current_action`
- `src/main/java/dev/aurelia/action/FollowAction.java` — added `StuckStreakTracker`, `action_stuck` emission, 3-strike escalation, and live progress
- `src/main/java/dev/aurelia/action/MoveAction.java` — emitted `action_stuck` on replan, enriched failure details, implemented live progress
- `src/main/java/dev/aurelia/action/MineAction.java` — implemented live progress snapshot
- `src/main/java/dev/aurelia/action/InteractAction.java` — implemented live progress snapshot
- `src/main/java/dev/aurelia/action/ContainerTransferAction.java` — implemented live progress snapshot and preserved structured transfer counts on failure
- `src/main/java/dev/aurelia/locomotion/LocomotionController.java` — exposed progress/replan diagnostics and tightened `updateGoal` replan reset threshold to `> 2.5` blocks
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — made `setActiveActionSummary` null-safe via `Collections.unmodifiableMap(new LinkedHashMap<>(...))`
- `src/main/java/dev/aurelia/player/WorldStateSerializer.java` — added nullable `current_action` with backwards-compatible constructor overloads
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — passed `bridgeState.activeActionSummary()` into `captureWorldState()`
- `src/main/java/dev/aurelia/storage/ContainerTransferContract.java` — created pure-Java transfer count, error code, partial reason, and overflow recovery helpers
- `src/main/java/dev/aurelia/storage/ContainerInspector.java` — applied lossless `IItemHandler` withdraw recovery and explicit partial/full contract across menu and handler paths
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — computed OpenAPI SHA-256 hash & version, returned freshness fields on `/health` and `/session/join`, added `ETag` & `Cache-Control: no-store` on `/openapi.yaml`
- `src/main/resources/openapi/aurelia-openapi.yaml` — bumped to `1.1.0`; documented portable crafting, `CurrentActionState`, `ActionStuckEventPayload`, `ContainerTransferResponse`, and freshness metadata
- `gradle.properties` — bumped `mod_version` to `1.2.0`
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — updated version assertions to `1.1.0`, verified freshness/ETag/no-store headers, added route-coverage parity test
- `src/test/java/dev/aurelia/player/WorldStateSerializerTest.java` — added `current_action` running, suspended, and null tests
- `src/test/java/dev/aurelia/storage/ContainerTransferContractTest.java` — created offline unit tests for transfer contract and overflow recovery
- `src/test/java/dev/aurelia/action/ActionObservabilityTest.java` — created offline unit tests for `FollowAction.StuckStreakTracker` and `ActionObservabilitySupport`

## Verification Results

- `check.md` verdict: `pass`
- `./gradlew test build`: `BUILD SUCCESSFUL in 26s` — 204 tests, 0 failures, 0 errors across 46 suites; produced `build/libs/aurelia-1.2.0.jar` (1,905,693 bytes).
- `python -I _tools/index.py _shared milestones && python -I _tools/links.py`: verified clean with 0 broken links.

## Deviations & Follow-Ups

- **Deviations from `spec.md`:**
  - `mod_version` in `gradle.properties` was already `1.1.0` from prior release `df32fff`, so it was bumped to `1.2.0` (while `aurelia-openapi.yaml` `info.version` was bumped from `1.0.0` to `1.1.0` per spec).
  - Extracted `ActionObservabilitySupport.java` alongside `ActionRunner.java` so offline unit tests can exercise summary/stuck payload builders and throttling without SLF4J on the test classpath.
  - Updated `BridgeState.java` line 176 (`setActiveActionSummary`) from `Map.copyOf` to `Collections.unmodifiableMap(new LinkedHashMap<>(...))` to prevent `NullPointerException` when `suspended_reason` is `null`.
- **Follow-ups for next milestones:**
  - Real-world pathfinding geometry, partial-path loop caps, water-exit physics, and drowning submersion gating remain scoped for `m20-real-world-pathfinding-drowning-fix`.
  - Dedicated `ContainerInspectAction` navigation/auto-inspect, accessible container face targeting, and `BoundedDropCollector` per-drop skip lists remain scoped for `m21-container-inspect-navigation-resilient-drops`.
  - Fine-grained control verbs and rescue endpoints remain scoped for `m22-fine-grained-control-verbs-and-rescue`.
  - Note: OpenAPI YAML was checked via string/contract parity tests in `BrainBridgeServerTest` (PyYAML was not installed in the local Python environment).
