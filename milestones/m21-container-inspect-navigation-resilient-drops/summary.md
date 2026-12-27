# Delivery Summary - m21-container-inspect-navigation-resilient-drops

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Exposed `LocomotionController.createPathGrid(ServerLevel, SafetyGuard, @Nullable String)` wrapping `MinecraftPathGrid` so container access checks reuse `m20`'s exact block-geometry classification.
- Added pure-Java `ContainerAccessResolver` evaluating all faces on single and double chests (skipping internal shared faces), verifying unobstructed `PathGrid` eye-to-face line-of-sight, ranking exposed horizontal/front faces and standable adjacent spots within `SURVIVAL_REACH` (`4.5`), and falling back gracefully to the nearest face when completely enclosed.
- Wired `ContainerAccessResolver` into `ContainerInspector.inspect(...)`, `ContainerInspector.tryOpenMenuViaBlockInteraction(...)`, `ContainerInspector.transfer(...)`, and `ContainerTransferAction` (replacing hardcoded `Direction.UP` and solid block-center targeting).
- Added idempotent auto-inspecting `ContainerInspectAction` (`type = "container_inspect"`, `statusLabel = "inspecting"`) backed by pure-Java `ContainerInspectState`. Out-of-reach or wall-occluded `POST /container/inspect` (`move_if_needed=true`, `read_only=false`) reuses an existing matching action (`already_navigating: true`, refreshing mutable probe fields) or starts a new one that navigates to `stand_pos`, auto-inspects via `inspectInReach(...)` on arrival, emits `container_inspected`, and returns the payload in `action_completed.details`.
- Retained the 6-arg `ContainerInspector.inspect(...)` overload (delegating with `eventQueue = null`) and added a 7-arg overload taking `@Nullable EventQueue`, wired in `CompanionSessionManager.inspectContainer(...)`.
- Added pure-Java `DropCollectionTracker` and wired it into `MineAction.BoundedDropCollector` (shared by `MineAction`, `InteractAction`, and `AttackAction`) so per-drop timeout (`MAX_TICKS_PER_DROP`), locomotion `FAILED`, or 2x `ARRIVED` outside pickup range (`> 1.2`) skips only that entity ID and continues collecting remaining drops until none remain or `maxTotalTicks` expires. Surfaced `skipped_unreachable_drops` (when `> 0`) in completion details and `skipped_drops` in `MineAction.progress(...)`.
- Bumped `mod_version=1.2.2` in `gradle.properties` and `info.version: 1.2.2` in `src/main/resources/openapi/aurelia-openapi.yaml`, documenting `container_inspected`, `already_navigating`, `target_face`, `stand_pos`, and auto-inspect-on-arrival semantics.
- Updated `map/objects/storage-memory/container-inspector.md` and `map/objects/engine/action-runner-and-actions.md`.

## Files Created or Changed

- `src/main/java/dev/aurelia/locomotion/LocomotionController.java` — added `public static PathGrid createPathGrid(...)` factory
- `src/main/java/dev/aurelia/storage/ContainerAccessResolver.java` — new pure-Java exposed face, LoS, and standing-spot resolver
- `src/main/java/dev/aurelia/action/ContainerInspectState.java` — new pure-Java canonical target matching and mutable request state helper
- `src/main/java/dev/aurelia/action/ContainerInspectAction.java` — new idempotent auto-inspecting 20 TPS action
- `src/main/java/dev/aurelia/storage/ContainerInspector.java` — 6-arg + 7-arg `inspect(...)`, `inspectInReach(...)`, idempotent action reuse/start, face-aware `tryOpenMenuViaBlockInteraction(...)` and `transfer(...)`
- `src/main/java/dev/aurelia/action/ContainerTransferAction.java` — `ContainerAccessResolver` reach check, `stand_pos` navigation, and `hitPoint` aiming
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — passed `bridgeState.eventQueue()` to `ContainerInspector.inspect(...)`
- `src/main/java/dev/aurelia/action/DropCollectionTracker.java` — new pure-Java per-drop skip-list, timeout, and arrived-outside-pickup state machine
- `src/main/java/dev/aurelia/action/MineAction.java` — wired `DropCollectionTracker` into `BoundedDropCollector`; added `skipped_unreachable_drops` and `skipped_drops` progress
- `src/main/java/dev/aurelia/action/InteractAction.java` — added `skipped_unreachable_drops` to ultimine completion details
- `src/main/java/dev/aurelia/action/AttackAction.java` — added `skipped_unreachable_drops` to kill completion details
- `src/main/resources/openapi/aurelia-openapi.yaml` — bumped `info.version: 1.2.2`, documented `container_inspected`, `already_navigating`, `target_face`, `stand_pos`, and auto-inspect semantics
- `gradle.properties` — bumped `mod_version=1.2.2`
- `src/test/java/dev/aurelia/storage/ContainerAccessResolverTest.java` — new pure-Java unit tests
- `src/test/java/dev/aurelia/action/ContainerInspectIdempotencyTest.java` — new pure-Java unit tests
- `src/test/java/dev/aurelia/action/DropCollectionTrackerTest.java` — new pure-Java unit tests
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — updated 5 hardcoded `1.1.0` schema version assertions to `1.2.2`
- `map/objects/storage-memory/container-inspector.md` — updated map card
- `map/objects/engine/action-runner-and-actions.md` — updated map card

## Verification Results

- `check.md` verdict: `pass`
- Targeted tests (`ContainerAccessResolverTest`, `ContainerInspectIdempotencyTest`, `DropCollectionTrackerTest`): `BUILD SUCCESSFUL`
- Full `./gradlew.bat test build`: `BUILD SUCCESSFUL in 18s` (all 227 tests passing)
- `python -I _tools/index.py milestones && python -I _tools/links.py`: verified clean after updating `CONTEXT.md`

## Deviations & Follow-Ups

- Deviations from `spec.md`: extracted pure-Java `ContainerInspectState` out of `ContainerInspectAction` because the offline `test` sourceSet excludes `net.minecraft.*` classes; `ContainerInspectAction` delegates directly to `ContainerInspectState` while preserving its `matchesCanonicalTarget(String, BlockPos)` and `refreshRequest(...)` API.
- Also updated 5 hardcoded `1.1.0` schema version assertions in `BrainBridgeServerTest.java` to `1.2.2` to match the bumped OpenAPI `info.version`.
- Follow-ups for next milestones: proceed to `m22` fine-grained control verbs once `m21` is reviewed and marked `done`.
