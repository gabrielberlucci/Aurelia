# Delivery Summary - m20-real-world-pathfinding-drowning-fix

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Real-world block geometry classification:** Extended `PathGrid.CellType` with `PARTIAL_STEP`, `DOOR_CLOSED`, and `TALL_SOLID`, added `PathGrid.canInteractDoor(x, y, z)` (wired to `SafetyGuard.BlockOperation.INTERACT` in `MinecraftPathGrid`), and extracted pure-Java `BlockGeometryClassifier` to classify carpets/thin snow (`OPEN`), bottom slabs and bottom stairs (`PARTIAL_STEP`), closed hand-openable doors and fence gates (`DOOR_CLOSED`), iron doors (`SOLID`), and fences/walls (`TALL_SOLID`).
- **A* navigation upgrades:** Added `StepAction.OPEN_DOOR` (targeting lower half of 2-high doors), `PARTIAL_STEP` head clearance at both `y+1` and `y+2` with lower step-up cost (`1.15`), `TALL_SOLID` jump/drop/corner blocking, `PathOptions.nodePenalties` (keeping the 5-arg overload), water-exit headroom validation at `(x, y+1, z)` and `(x, y+2, z)`, and full intermediate drop-shaft body clearance rejecting `HAZARD`/`TALL_SOLID` landings.
- **Goal-progress stuck detection, varied replanning, and partial-path caps:** Extracted pure-Java `GroundProgressTracker` (net goal progress + horizontal anchor displacement, paused while breaking/opening blocks) and `PartialPathGuard` (8-segment cap, 2-segment stagnation limit with `1.5` block gain, `1.5` block endpoint loop detection). Wired both into `LocomotionController` along with escalating `failedStepPenalties` (`+25.0`, then `Double.POSITIVE_INFINITY`) while preserving all `m19` diagnostics and `updateGoal` replan reset behavior.
- **Door execution, water/ledge physics, and rescue nudge:** Added `tickOpenDoor` in `LocomotionController` (within 3.5-block reach, `SafetyGuard` `INTERACT` check, `state.useWithoutItem`, 2-attempt limit -> `door_open_failed`), boosted water-exit upward velocity (`0.36` on horizontal bank collision, `0.22` otherwise), tightened waypoint arrival (`0.45` horiz / `0.55` dy) on `DROP`/`JUMP_UP`/`PARTIAL_STEP`, and added a bounded first-replan ledge/water rescue nudge before penalizing the failed step node.
- **True submersion drowning guard:** Added `boolean submergedInWater` to `SurvivalReflexEvaluator.SurvivalSnapshot` (with backwards-compatible 23-arg overload), gated `ESCAPE_DROWNING` strictly on `submergedInWater && lowAir`, and wired `companion.isUnderWater() || companion.isEyeInFluid(FluidTags.WATER)` in `SurvivalReflexController`.
- **Tests & version bump:** Added offline unit tests in `LocomotionGuardTest`, expanded `AStarPathfinderTest` and `SurvivalReflexEvaluatorTest`, and bumped `mod_version` to `1.2.1` in `gradle.properties`.

## Files Created or Changed

- `src/main/java/dev/aurelia/locomotion/PathGrid.java` — added `PARTIAL_STEP`, `DOOR_CLOSED`, `TALL_SOLID`, `canInteractDoor`, and `InMemoryGrid.denyDoorInteract`.
- `src/main/java/dev/aurelia/locomotion/BlockGeometryClassifier.java` — new pure-Java block geometry classifier.
- `src/main/java/dev/aurelia/locomotion/GroundProgressTracker.java` — new pure-Java goal-progress ground stuck tracker.
- `src/main/java/dev/aurelia/locomotion/PartialPathGuard.java` — new pure-Java partial-path segment/stagnation/loop guard.
- `src/main/java/dev/aurelia/locomotion/AStarPathfinder.java` — added `OPEN_DOOR`, `nodePenalties`, partial-step/door/tall-solid rules, water-exit headroom, and full drop-shaft clearance.
- `src/main/java/dev/aurelia/locomotion/LocomotionController.java` — wired `BlockGeometryClassifier`, `canInteractDoor`, `tickOpenDoor`, `GroundProgressTracker`, `PartialPathGuard`, `failedStepPenalties`, water-exit vault boost, tight ledge arrival, and first-replan rescue nudge.
- `src/main/java/dev/aurelia/survival/SurvivalReflexEvaluator.java` — added `submergedInWater` to `SurvivalSnapshot` and gated `ESCAPE_DROWNING` on real submersion.
- `src/main/java/dev/aurelia/survival/SurvivalReflexController.java` — passed `companion.isUnderWater() || companion.isEyeInFluid(FluidTags.WATER)` into `SurvivalSnapshot`.
- `src/test/java/dev/aurelia/locomotion/AStarPathfinderTest.java` — added tests for partial steps, doors/gates/iron doors/foreign-claim denials, `TALL_SOLID`, `nodePenalties`, water-exit headroom, and drop-shaft safety.
- `src/test/java/dev/aurelia/locomotion/LocomotionGuardTest.java` — new unit tests for `BlockGeometryClassifier`, `GroundProgressTracker`, and `PartialPathGuard`.
- `src/test/java/dev/aurelia/survival/SurvivalReflexEvaluatorTest.java` — updated drowning assertions to pass `submergedInWater` explicitly and added dry-land low-air regression tests.
- `gradle.properties` — bumped `mod_version` from `1.2.0` to `1.2.1`.

## Verification Results

- `check.md` verdict: `pass`
- `./gradlew test && ./gradlew build`: `BUILD SUCCESSFUL` (`suites=47 tests=215 failures=0 errors=0 skipped=0`, `build/libs/aurelia-1.2.1.jar`)
- `python -I _tools/index.py _shared milestones && python -I _tools/links.py`: `154 files, 767 links and inputs checked, 0 broken`

## Deviations & Follow-Ups

- Deviations from `spec.md`:
  - `MinecraftPathGrid.classifyState` sets `collisionMaxY = 0.5` for `StairBlock` with `Half.BOTTOM` so real Minecraft bottom stairs classify as `PARTIAL_STEP` through the exact 11-arg `BlockGeometryClassifier.classify` signature (vanilla stairs report `maxY = 1.0` due to their back step).
  - `tickOpenDoor` uses `state.useWithoutItem(...)` after verifying `SafetyGuard.BlockOperation.INTERACT` to avoid accidentally placing a held block if the player carries one.
- Follow-ups for next milestones:
  - Dedicated `ContainerInspectAction`, accessible container face targeting, and per-drop skip lists (`m21`).
  - Fine-grained control verbs and rescue commands (`m22`).
