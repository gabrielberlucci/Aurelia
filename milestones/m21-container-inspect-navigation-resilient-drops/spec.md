# Spec - m21-container-inspect-navigation-resilient-drops

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] Out-of-reach `POST /container/inspect` (`move_if_needed=true`, `read_only=false`, within 64 blocks in the same dimension) launches an interruptible, idempotent `ContainerInspectAction` (`type = "container_inspect"`, `statusLabel = "inspecting"`) that navigates to an accessible standing position and automatically executes container inspection upon arrival — emitting both `container_inspected` (with the full inspection payload and `action_id`) and `action_completed` (with `details` carrying the inspection payload) without requiring a second `/container/inspect` call.
- [ ] Repeating `POST /container/inspect` for the same canonical container (including either half of a double chest) while a matching `ContainerInspectAction` is already active does **not** cancel or restart navigation; it refreshes any updated probe fields on the active action and returns the existing `action_id` with `code: "moving_into_reach"`, `navigation_started: false`, `already_navigating: true`, and live navigation progress.
- [ ] Both container inspect (`ContainerInspector`, `ContainerInspectAction`) and container transfer (`ContainerTransferAction`, `ContainerInspector.tryOpenMenuViaBlockInteraction`) resolve an **accessible exposed face and standable adjacent spot** via a shared pure-Java `ContainerAccessResolver` backed by `m20`'s `PathGrid` (handling double-chest halves, walls/recessed chests, slabs/stairs/doors, and eye-to-face occlusion) instead of targeting solid block centers or hardcoding `Direction.UP`.
- [ ] `MineAction.BoundedDropCollector` (shared by `MineAction`, `InteractAction`, and `AttackAction`) tracks unreachable/timed-out drops per entity ID in a skip set so one unreachable drop (timeout, locomotion `FAILED`, or repeated `ARRIVED` without pickup) is skipped individually and collection continues to remaining reachable drops within the total tick budget.
- [ ] Pure-Java offline unit tests cover `ContainerAccessResolver`, `ContainerInspectAction` idempotency/target-matching helpers, and per-drop skip/continuation logic in `DropCollectionTracker` / `BoundedDropCollector`, and `./gradlew.bat test` + `./gradlew.bat build` pass cleanly.
- [ ] `aurelia-openapi.yaml` documents `container_inspected`, `already_navigating`, `target_face`, `stand_pos`, and auto-inspect-on-arrival semantics on `POST /container/inspect`, and `mod_version` / OpenAPI `info.version` are bumped to `1.2.2`.

## 2. In Scope

### 2.1 Shared Accessible Face & Standing-Spot Resolver (`ContainerAccessResolver`)
- Expose a clean static factory on `LocomotionController`:
  - `public static PathGrid createPathGrid(ServerLevel level, SafetyGuard safetyGuard, @Nullable String confirmationId)` wrapping `MinecraftPathGrid` so container access logic reuses `m20`'s exact block-geometry classification (`OPEN`, `PARTIAL_STEP`, `WATER`, `CLIMBABLE`, `DOOR_CLOSED`, `SOLID`, `TALL_SOLID`, `HAZARD`, `PORTAL`).
- Add pure-Java `ContainerAccessResolver` in `dev.aurelia.storage`:
  - Inputs: `PathGrid`, `primaryPos` (`PathGrid.NodePos`), optional `secondaryPos` (for double chests), companion eye/feet coordinates, optional preferred face (`side` request parameter or block `FACING` property), and reach limit (`SURVIVAL_REACH = 4.5`).
  - Evaluates all 6 faces (`NORTH`, `SOUTH`, `EAST`, `WEST`, `UP`, `DOWN`) across `primaryPos` and `secondaryPos`, skipping the internal shared face between double-chest halves.
  - Classifies a face as **exposed** when its adjacent neighbor cell is not a full blocker (`SOLID`, `TALL_SOLID`, `HAZARD`, `PORTAL`).
  - Computes face hit point at the center of the face surface (`bx + 0.5 + 0.5 * dx`, `by + 0.5 + 0.5 * dy`, `bz + 0.5 + 0.5 * dz`, clamped slightly onto the block face for `BlockHitResult`).
  - Searches candidate standable cells near each exposed face (horizontal radius 1..2 around the face neighbor, vertical offset `-1..+1` to support floor-level, wall-mounted, and sunken containers):
    - Feet cell passable (`OPEN`, `PARTIAL_STEP`, `WATER`, `CLIMBABLE`, `DOOR_CLOSED`), head cell (`y + 1`) passable (`OPEN`, `WATER`, `CLIMBABLE`, `DOOR_CLOSED`), and supporting floor (`y - 1`) solid/partial/climbable/water (not air/hazard).
    - Standing eye (`standX + 0.5, standY + 1.62, standZ + 0.5`) is within `SURVIVAL_REACH` (`<= 4.5`) of the face hit point.
    - Pure-Java line-of-sight voxel march on `PathGrid` between standing eye and face hit point encounters no `SOLID` or `TALL_SOLID` occluder (preventing Muse from trying to reach through walls).
  - Deterministically ranks candidates: exposed + standable + unobstructed LoS first; small preference bonus for caller-requested `side` or container front `FACING`, and for horizontal faces over `UP`/`DOWN`; then shortest distance from companion to `standPos`, tie-broken by eye-to-face distance and deterministic direction order.
  - Graceful fallback: if all faces are enclosed (e.g. completely boxed-in modded block), returns `exposed = false` with the face nearest to the companion's eye (never hardcoded `Direction.UP`) and nearest standable cell or container center fallback.
- Wire `ContainerAccessResolver` into:
  - `ContainerInspector.inspect(...)`: compute reach using the resolved accessible face (and verify unobstructed eye-to-face access when an exposed face exists so Muse walks around walls when `move_if_needed=true`); pass resolved `AccessTarget` (`targetPos`, `face`, `hitPoint`, `standPos`) into `tryOpenMenuViaBlockInteraction(...)` and `ContainerInspectAction`.
  - `ContainerInspector.tryOpenMenuViaBlockInteraction(...)`: accept resolved `(BlockPos interactPos, Direction face, Vec3 hitPos)` instead of hardcoding `Direction.UP` and `Vec3.atCenterOf(pos)`.
  - `ContainerInspector.transfer(...)` and `ContainerTransferAction`: evaluate reach and navigate to `standPos` (with tight arrival tolerance `1.2`, stopping early as soon as in reach of the exposed face), and call `LocomotionController.facePoint(companion, target.hitPoint())` before transferring.

### 2.2 Idempotent Auto-Inspecting `ContainerInspectAction`
- Add `src/main/java/dev/aurelia/action/ContainerInspectAction.java` implementing `CompanionAction`:
  - `type() = "container_inspect"`, `statusLabel() = "inspecting"`.
  - Stores canonical container identity (`dimension`, `primaryPos`, optional `secondaryPos`), resolved `ContainerAccessResolver.AccessTarget`, mutable latest `ContainerInspectRequest` (so repeated calls for the same container can update `probe_item` / `probe_inventory_slot` / `confirmation_id` without resetting movement), `WorldMemoryStore`, `UpgradeUiProvider.Registry`, and `@Nullable EventQueue`.
  - Exposes `matchesCanonicalTarget(String dimension, BlockPos canonicalPrimaryPos)` and `refreshRequest(BridgeState.ContainerInspectRequest updated)` (pure-Java target-matching helper testable offline).
  - **Idempotent check in `ContainerInspector.inspect(...)`:**
    - Keep the 6-arg `inspect(...)` overload (delegating with `eventQueue = null`) so `MinecraftSkillHostBridge` remains source-compatible, and add a 7-arg overload taking `@Nullable EventQueue eventQueue` used by `CompanionSessionManager.inspectContainer(...)`.
    - Before starting a new `ContainerInspectAction`, check `actionRunner.activeAction()`: if it is already a `ContainerInspectAction` matching `(targetDim, canonical.primaryPos())`, call `existing.refreshRequest(request)` and return immediately **without** calling `actionRunner.start(...)`:
      - `ok: false`, `code: "moving_into_reach"`, `navigation_started: false`, `already_navigating: true`, `action_id: existing.id()`, `distance`, `position`, `target_face`, `stand_pos`, `message: "Already navigating to container; inspection will complete automatically upon arrival."`
    - Otherwise allocate a new action ID, start `ContainerInspectAction`, and return:
      - `ok: false`, `code: "moving_into_reach"`, `navigation_started: true`, `already_navigating: false`, `action_id`, `distance`, `position`, `target_face`, `stand_pos`, `message: "Moving within reach of container; inspection will run automatically upon arrival (listen for container_inspected or action_completed)."`
  - **Tick execution (`ContainerInspectAction.tick`):**
    - Re-validates dimension, loaded chunk, and `SafetyGuard` `INTERACT` permission each tick.
    - Re-resolves canonical container and `AccessTarget` if needed; while out of reach (or wall-occluded when an exposed face exists), drives `ctx.locomotion()` toward `standPos` center with tolerance `1.2` (`allowFlight=true`, `sprint=true`, `destructive=false`).
    - If `locomotion` reports `FAILED` while still out of reach, emits `ctx.emitStuck(...)` (if not already covered) and returns `ActionTickResult.failed(errCode, errMsg, details)`.
    - Once in reach, stops locomotion, faces `accessTarget.hitPoint()`, runs `ContainerInspector.inspectInReach(...)` (same inspection pipeline with `moveIfNeeded = false`).
    - If inspection returns `ok: true`: attaches `action_id` to the result map, publishes a `container_inspected` event on `eventQueue` (when non-null), and returns `ActionTickResult.completed(result)`.
    - If inspection returns `ok: false`: returns `ActionTickResult.failed(code, message, result)`.
  - **`summary()` & `progress(ActionContext ctx)`:**
    - `summary()` exposes `dimension`, `x`, `y`, `z`, `block_id`, `target_face`, `probe_item`.
    - `progress(ctx)` exposes `phase` (`"navigating"` | `"inspecting"`), `target_face`, `stand_pos`, and live locomotion fields (`distance_remaining`, `step_index`, `path_length`, `replans`) so `GET /world/state` (`companion.current_action`) surfaces real-time progress.

### 2.3 Resilient Per-Drop Skip Logic in `BoundedDropCollector`
- Add pure-Java `DropCollectionTracker` (in `dev.aurelia.action`) encapsulating per-drop timer, arrival-without-pickup retry cap, and `skippedDropIds` set, and wire it into `MineAction.BoundedDropCollector`:
  - When a target drop hits `MAX_TICKS_PER_DROP` (`60` ticks), OR `locomotion` returns `FAILED`, OR `locomotion` returns `ARRIVED` twice without the drop coming within pickup range (`<= 1.2` blocks):
    - Mark `currentDropEntityId` in `skippedDropIds` (incrementing `skippedDropsCount`).
    - Stop current navigation and reset per-drop counters (`currentDropEntityId = null`, `ticksOnCurrentDrop = 0`, `arrivedWithoutPickupCount = 0`).
    - Return `false` (keep collecting on the next tick) instead of returning `true`!
  - `findNearestCollectibleDrop(...)` ignores any `ItemEntity` whose `getId()` is in `skippedDropIds`.
  - Collection finishes (`return true`) only when:
    - `anchors.isEmpty()`, OR
    - `totalTicks >= maxTotalTicks`, OR
    - `findNearestCollectibleDrop(...)` returns `null` (no remaining non-skipped, non-hazardous, pickup-eligible drops that fit in inventory).
  - Expose `skippedDropsCount()` on `BoundedDropCollector`:
    - Surface `skipped_unreachable_drops` (when `> 0`) in completion `details` of `MineAction`, `InteractAction`, and `AttackAction`, and `skipped_drops` in `MineAction.progress(...)` while `collectingDrops` is true.

### 2.4 OpenAPI & Version Metadata
- Update `src/main/resources/openapi/aurelia-openapi.yaml`:
  - Bump `info.version` to `1.2.2` and add `m21` summary to `info.description`.
  - Document `container_inspected` in `GET /events/wait` description.
  - Update `POST /container/inspect` description and `ContainerInspectResponse` schema with `navigation_started`, `already_navigating`, `action_id`, `distance`, `target_face`, `stand_pos`, and `message`.
- Bump `mod_version=1.2.2` in `gradle.properties`.

## 3. Out of Scope

- `PathGrid` / `AStarPathfinder` geometry and stuck-replanning changes (completed in `m20`).
- Fine-grained control verbs (`/action/look`, `/action/use_item`, empty hotbar selection, `/action/sleep`, `/action/respawn`, `/action/rescue`, `/action/input`) (deferred to `m22`).
- Deduplicating `POST /container/transfer` requests (transfers mutate inventory/container state, so repeated calls remain explicit).
- Changing `SURVIVAL_REACH` (`4.5`) or `MAX_MOVE_IF_NEEDED_DISTANCE` (`64.0`) limits.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/locomotion/LocomotionController.java` | edit | Expose `public static PathGrid createPathGrid(...)` factory over `MinecraftPathGrid` |
| `src/main/java/dev/aurelia/storage/ContainerAccessResolver.java` | create | Pure-Java accessible face, hit-point, line-of-sight, and standing-spot resolver (plus MC block/facing adapter helper) |
| `src/main/java/dev/aurelia/action/ContainerInspectAction.java` | create | Idempotent 20 TPS navigating container-inspect action that auto-inspects on arrival and emits `container_inspected` + `action_completed` |
| `src/main/java/dev/aurelia/storage/ContainerInspector.java` | edit | Wire `ContainerAccessResolver`, idempotent `ContainerInspectAction` reuse/start, `inspectInReach(...)`, and face-aware `tryOpenMenuViaBlockInteraction(...)` |
| `src/main/java/dev/aurelia/action/ContainerTransferAction.java` | edit | Use `ContainerAccessResolver` for reach check, standing-spot navigation target, and face-point aiming |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Pass `bridgeState.eventQueue()` into `ContainerInspector.inspect(...)` |
| `src/main/java/dev/aurelia/action/DropCollectionTracker.java` | create | Pure-Java per-drop skip-list, per-drop timeout, and arrived-without-pickup retry state machine |
| `src/main/java/dev/aurelia/action/MineAction.java` | edit | Wire `DropCollectionTracker` into `BoundedDropCollector` so unreachable drops skip individually; report `skipped_unreachable_drops` / progress |
| `src/main/java/dev/aurelia/action/InteractAction.java` | edit | Include `skipped_unreachable_drops` (when `> 0`) from `BoundedDropCollector` in ultimine completion details |
| `src/main/java/dev/aurelia/action/AttackAction.java` | edit | Include `skipped_unreachable_drops` (when `> 0`) from `BoundedDropCollector` in kill completion details |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document `container_inspected`, `already_navigating`, `target_face`, `stand_pos`, auto-inspect semantics, and bump `info.version` to `1.2.2` |
| `gradle.properties` | edit | Bump `mod_version` to `1.2.2` |
| `src/test/java/dev/aurelia/storage/ContainerAccessResolverTest.java` | create | Pure-Java unit tests for exposed face selection, recessed/wall-occluded chests, double-chest halves, ceiling/floor chests, and enclosed fallback |
| `src/test/java/dev/aurelia/action/ContainerInspectIdempotencyTest.java` | create | Pure-Java unit tests for canonical target matching (single & double chest) and request-refresh idempotency |
| `src/test/java/dev/aurelia/action/DropCollectionTrackerTest.java` | create | Pure-Java unit tests verifying failed/timed-out/stuck drops are skipped individually while remaining reachable drops are still collected |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none** (`_shared/decisions.md` unchanged; preserves 100% Survival reach `4.5`, SafetyGuard `INTERACT` enforcement, and 2-layer engine contract).
- API contract (`_shared/api-contract.md`): endpoint paths unchanged; `POST /container/inspect` behavior upgrades from plain `MoveAction` to idempotent auto-inspecting `ContainerInspectAction` emitting `container_inspected` + `action_completed` on arrival (documented in `aurelia-openapi.yaml`, which also updates `schema_hash` / `ETag` automatically).

## 6. Verification Plan (for `02_deliver`)

1. Run targeted new unit tests:
   - `./gradlew.bat test --tests "dev.aurelia.storage.ContainerAccessResolverTest" --tests "dev.aurelia.action.ContainerInspectIdempotencyTest" --tests "dev.aurelia.action.DropCollectionTrackerTest"`
2. Run the full offline test suite and build:
   - `./gradlew.bat test build`
3. Verify OpenAPI YAML validity and workspace links:
   - `python -I _tools/links.py`
4. Review git diff against acceptance criteria in `check.md`, then update `map/` cards (`container-inspector.md`, `action-runner-and-actions.md`) if needed and write `summary.md`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
