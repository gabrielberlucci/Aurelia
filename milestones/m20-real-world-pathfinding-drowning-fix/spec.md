# Spec - m20-real-world-pathfinding-drowning-fix

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `PathGrid` and `MinecraftPathGrid` distinguish real-world block geometry instead of treating every non-empty collision shape as a full 1-block wall:
  - Open doors, open fence gates, carpets, and thin snow (`maxY <= 0.15`) are passable (`OPEN`).
  - Closed hand-openable doors and fence gates (`DOOR_CLOSED`) are traversable via `StepAction.OPEN_DOOR` (gated by `SafetyGuard` `INTERACT` for foreign-claim protection; iron/non-hand-openable doors stay `SOLID`).
  - Bottom slabs, stairs, and walkable half-height blocks (`0.15 < maxY <= 0.60`) are classified as `PARTIAL_STEP` (walkable without jumping, with proper head clearance and smooth step-up to `y + 1`).
  - Fences, walls, and tall barriers (`maxY > 1.05`) are classified as `TALL_SOLID` (blocked at feet and **never** valid `JUMP_UP` step-up targets).
- [ ] Ground locomotion stuck detection measures **net progress toward the goal** (`GroundProgressTracker`), not raw displacement between checks, so jumping in place, bouncing back and forth, or circling triggers stuck reliably.
- [ ] Replanning after a stuck step actively **varies the path**: failed step nodes receive escalating temporary penalties (or temporary avoidance after repeated failure) passed into `AStarPathfinder`, preventing the controller from replanning the identical blocked route 5 times.
- [ ] Partial paths (`node_budget_reached`) enforce a hard segment cap (`MAX_PARTIAL_SEGMENTS = 8`), monotonic goal-distance progress (fail with `partial_path_no_progress` after 2 consecutive partial segments without `>= 1.5` blocks net progress), and visited-endpoint cycle detection so Muse never loops around large walls or rivers.
- [ ] Water exits onto 1-block banks apply a reliable swim-exit upward boost (`vy >= 0.34` on horizontal bank collision) with shoreline ceiling clearance checked in A*; drop transitions validate shaft clearance down to landing and avoid `TALL_SOLID` landings; first-attempt stuck recovery on a ledge or water edge performs a bounded nudge/vault rescue before replanning around.
- [ ] `SurvivalReflexEvaluator` and `SurvivalReflexController` trigger `ESCAPE_DROWNING` and publish `drowning` alerts **only** when `submergedInWater` (`companion.isUnderWater() || companion.isEyeInFluid(FluidTags.WATER)`) is `true` AND `airSupply <= 30%` of `maxAirSupply`; low air while regenerating on dry land never triggers drowning escape or alerts.

## 2. In Scope

### A. Real-World Block Geometry (`PathGrid`, `AStarPathfinder`, `LocomotionController`)
- Extend `PathGrid.CellType` with three new values while keeping all existing enum members intact:
  - `PARTIAL_STEP` — walkable partial-height blocks (`0.15 < maxY <= 0.60`, e.g., bottom slabs, stairs, mid-height snow).
  - `DOOR_CLOSED` — closed hand-openable doors (`DoorBlock` with `type().canOpenByHand()`) and closed `FenceGateBlock`.
  - `TALL_SOLID` — fences, walls, and barriers with collision `maxY > 1.05` (cannot be stepped/jumped onto).
- Add pure-Java `BlockGeometryClassifier.classify(boolean isPortal, boolean isHazard, boolean isClimbable, boolean isFluid, boolean isLava, boolean isDoor, boolean doorOpen, boolean doorHandOpenable, boolean isFenceGate, boolean gateOpen, double collisionMaxY)` (or equivalent static helper in `dev.aurelia.locomotion`) so all threshold/door/gate/slab/carpet/fence rules are unit-tested offline.
- Add `default boolean canInteractDoor(int x, int y, int z)` on `PathGrid` (default `true`); `MinecraftPathGrid` wires this to `safetyGuard.evaluateBlock(SafetyGuard.BlockOperation.INTERACT, ...)` so Muse never opens doors inside foreign FTB Chunks claims.
- Update `AStarPathfinder`:
  - Add `StepAction.OPEN_DOOR` (plus optional `NodePos doorToOpen` or door target on `PathStep`, preserving backwards-compatible `PathStep` overload if needed).
  - Allow flat/step entry into `OPEN` and `PARTIAL_STEP`:
    - Entering `PARTIAL_STEP` requires passable clearance at `(nx, y + 1, nz)` and `(nx, y + 2, nz)` (preventing head bonks at `y + 0.5 + 1.8`).
    - Standing on `PARTIAL_STEP` counts as valid footing to walk onto adjacent `y`, `PARTIAL_STEP`, or step up to `y + 1` with lower cost than a full jump.
  - Allow entering `DOOR_CLOSED` when `grid.canInteractDoor(nx, y, nz)` is `true` (supporting 2-high doors where both `y` and `y + 1` are `DOOR_CLOSED` as well as 1-high fence gates), emitting `StepAction.OPEN_DOOR` with small extra cost (`+0.5`).
  - Explicitly forbid `JUMP_UP` onto `TALL_SOLID` (and forbid using `TALL_SOLID` as a `DROP` landing or `OPEN`/`PARTIAL_STEP` diagonal corner).
  - Update `MinecraftPathGrid.cellAt`: inspect `BlockState` for `DoorBlock`, `FenceGateBlock`, fluid/hazard/climbable, and `state.getCollisionShape(level, cursor)` `max(Direction.Axis.Y)` via `BlockGeometryClassifier`.
- Update `LocomotionController`:
  - When executing `StepAction.OPEN_DOOR` (or when the current step contains a closed door/gate), stop briefly within reach (`<= 3.5` blocks), face the door/gate, verify `SafetyGuard` `INTERACT`, and invoke authentic block interaction (`state.useWithoutItem` / `gameMode.useItemOn`) to open it before walking through. If the door still refuses to open after 2 attempts, penalize the node and replan.

### B. Goal-Progress Stuck Detection, Varied Replanning & Partial-Path Loop Cap
- Add pure-Java `GroundProgressTracker` (modeled on `FlightProgressTracker`) in `dev.aurelia.locomotion`:
  - Tracks `bestDistToGoal`, horizontal anchor `(anchorX, anchorZ)`, and `ticksWithoutGoalProgress`.
  - Declares stuck if `ticksWithoutGoalProgress >= GROUND_STUCK_TICKS` (default `40` ticks = 2s without reducing `bestDistToGoal` by at least `0.30` blocks) OR if raw horizontal displacement over `STUCK_CHECK_INTERVAL_TICKS` (`20`) is `< 0.25` blocks while not breaking/opening a block.
  - Resets cleanly on `setTarget(...)` and whenever `bestDistToGoal` improves by `>= 0.30` blocks (ignoring vertical jump oscillation).
- Add temporary node penalty / avoidance support to `AStarPathfinder.PathOptions`:
  - Add `Map<NodePos, Double> nodePenalties` (default `Map.of()`, preserving the existing 5-arg constructor overload for backwards compatibility).
  - In A* transition evaluation: if `nodePenalties.get(target)` is `Double.POSITIVE_INFINITY` (and target is not start/goal), skip the transition; otherwise add the penalty to `tentativeG`.
- Update `LocomotionController`:
  - Maintain a per-target `failedStepPenalties` map (`Map<NodePos, Double>`) cleared on `setTarget(...)`.
  - On stuck / failed step in `handleReplanOrFail`: record `step.pos()` with escalating penalty (`+25.0` on 1st fail, `Double.POSITIVE_INFINITY` on 2nd fail) so each replan routes around the obstruction instead of repeating the same path.
- Add pure-Java `PartialPathGuard` (or helper on `LocomotionController`, unit-tested offline):
  - Caps total partial-path segments per target (`MAX_PARTIAL_SEGMENTS = 8`).
  - Tracks `bestPartialGoalDist` and `stagnantPartialSegments` (fails with `partial_path_no_progress` after `2` consecutive partial segments that fail to improve goal distance by at least `1.5` blocks).
  - Tracks recent partial endpoints and fails with `partial_path_loop` if a newly planned partial endpoint falls within `1.5` blocks of a previously visited partial endpoint without reducing goal distance.

### C. Safe Water Exit, Drops, Ledges & Short Ledge Rescue
- **Water exit:**
  - In `AStarPathfinder`, when transitioning from `WATER` at `(x, y, z)` to dry ground at `(nx, y + 1, nz)`, require passable headroom at `(x, y + 2, z)` as well as `(nx, y + 1, nz)` and `(nx, y + 2, nz)`.
  - In `LocomotionController.steerDirectly`, when `player.isInWater()` and `dy > 0.15` (climbing out onto a bank), set `player.setJumping(true)` and apply a stronger upward vault impulse (`vy = player.horizontalCollision ? 0.36 : 0.22`) along with gentle forward momentum toward the dry waypoint center so Muse clears the 1-block shoreline cleanly.
- **Drops & ledges:**
  - In `AStarPathfinder.addCardinalTransitions` drop loop: check passable body clearance `(nx, dy, nz)` AND `(nx, dy + 1, nz)` at every intermediate drop level `dy` (preventing mid-drop snags on slabs/overhangs) and forbid landing on `TALL_SOLID` or `HAZARD`.
  - In `LocomotionController`, require tighter waypoint arrival on `DROP`, `JUMP_UP`, and `PARTIAL_STEP` transitions (`horizDist <= 0.45 && Math.abs(dy) <= 0.55`) before advancing `stepIndex` so Muse commits cleanly over the edge.
  - On first stuck trigger while in water near a bank or perched on a ledge/partial block (`replans == 1`), run a bounded 1-step rescue nudge (recenter horizontally toward the active open waypoint + upward hop/water-exit velocity) before marking the node penalized on subsequent replans.

### D. Drowning Reflex & Alert Gated on Real Submersion
- Update `SurvivalReflexEvaluator.SurvivalSnapshot`:
  - Add `boolean submergedInWater` (with backwards-compatible constructor overload defaulting `submergedInWater = airSupply < maxAirSupply` ONLY for legacy test signatures if needed, or update `SurvivalReflexEvaluatorTest` cleanly to pass `submergedInWater` explicitly).
  - Update `lowAir` condition in `SurvivalReflexEvaluator.evaluate`:
    `boolean lowAir = s.submergedInWater() && s.maxAirSupply() > 0 && s.airSupply() <= (int) Math.ceil(s.maxAirSupply() * DROWNING_AIR_RATIO);`
- Update `SurvivalReflexController.tick`:
  - Compute `boolean submergedInWater = companion.isUnderWater() || companion.isEyeInFluid(FluidTags.WATER);` and pass it into `SurvivalSnapshot`.
  - Result: surfacing with low regenerating air bubbles (or modded air-supply effects on dry land) never triggers `ESCAPE_DROWNING`, never preempts active actions, and never emits false `drowning` alerts.

## 3. Out of Scope

- Action observability / `current_action` / container transfer contract (`m19`).
- Dedicated `ContainerInspectAction`, accessible container face targeting, and per-drop skip lists (`m21`).
- Fine-grained control verbs (`/action/look`, `/action/use_item`, hotbar, `/action/sleep`, `/action/respawn`, `/action/rescue`, `/action/input`) (`m22`).
- Changing `FlightHierarchy` provider priorities or adding new flight mod adapters.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/locomotion/PathGrid.java` | edit | Add `PARTIAL_STEP`, `DOOR_CLOSED`, `TALL_SOLID` cell types and `canInteractDoor(x, y, z)` default method |
| `src/main/java/dev/aurelia/locomotion/BlockGeometryClassifier.java` | create | Pure-Java block geometry classification for carpets, slabs/stairs, doors/gates, fences/walls, fluids, and hazards |
| `src/main/java/dev/aurelia/locomotion/AStarPathfinder.java` | edit | Support `PARTIAL_STEP`, `DOOR_CLOSED` (`StepAction.OPEN_DOOR`), `TALL_SOLID` jump blocking, `nodePenalties` in `PathOptions`, water-exit headroom, and full drop-shaft clearance |
| `src/main/java/dev/aurelia/locomotion/LocomotionController.java` | edit | Wire `BlockGeometryClassifier` in `MinecraftPathGrid`, execute `OPEN_DOOR`, add `GroundProgressTracker`, `PartialPathGuard`, `failedStepPenalties` varied replanning, stronger water-exit vault, tighter ledge arrival, and first-attempt ledge/water nudge rescue |
| `src/main/java/dev/aurelia/survival/SurvivalReflexEvaluator.java` | edit | Add `submergedInWater` to `SurvivalSnapshot` and require real submersion for `ESCAPE_DROWNING` |
| `src/main/java/dev/aurelia/survival/SurvivalReflexController.java` | edit | Pass `companion.isUnderWater() || companion.isEyeInFluid(FluidTags.WATER)` into `SurvivalSnapshot` |
| `src/test/java/dev/aurelia/locomotion/AStarPathfinderTest.java` | edit | Add tests for carpets/slabs/stairs, closed hand-openable vs iron doors, foreign-claim door denial, fences blocking `JUMP_UP`, `nodePenalties` alternate routing, water-exit headroom, and drop-shaft clearance |
| `src/test/java/dev/aurelia/locomotion/LocomotionGuardTest.java` | create | Pure-Java unit tests for `BlockGeometryClassifier`, `GroundProgressTracker` (bouncing/circling stuck vs real progress), and `PartialPathGuard` (segment cap, stagnation, endpoint loop detection) |
| `src/test/java/dev/aurelia/survival/SurvivalReflexEvaluatorTest.java` | edit | Add tests proving low air on dry land (`submergedInWater = false`) does NOT trigger `ESCAPE_DROWNING`, while genuine submersion (`submergedInWater = true`) does |
| `gradle.properties` | edit | Bump `mod_version` for release packaging |

## 5. Architecture / Contract Impact

- **Locked decisions affected:** none (`_shared/decisions.md` unchanged).
- **API contract impact:** none — no new HTTP endpoints or breaking schema changes. Failure reason codes on existing `action_failed` / `action_stuck` events may now include more specific locomotion reasons (`partial_path_no_progress`, `partial_path_loop`, `door_open_failed`).

## 6. Verification Plan (for `02_deliver`)

1. `./gradlew test` — all existing and new unit tests pass (`AStarPathfinderTest`, `LocomotionGuardTest`, `LocomotionFlightGuardTest`, `SurvivalReflexEvaluatorTest`, and full suite).
2. `./gradlew build` — full NeoForge 1.21.1 mod JAR compiles cleanly without errors.
3. `python -I _tools/links.py` and `python -I _tools/index.py milestones`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
