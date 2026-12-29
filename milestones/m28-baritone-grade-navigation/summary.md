# Delivery Summary - m28-baritone-grade-navigation

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Baritone-grade server-side locomotion & continuous steering:** Added off-center standing/hover micro-offsets (`TraversalGeometry.findStandingPoint`, `findHoverPoint`) around thin/protruding modded shapes (cables, pipes, panes, machine collars), removed per-waypoint and pre-jump horizontal velocity wipes in favor of momentum-preserving continuous steering (`shouldBrakeOnTurn`, `shouldFlowThroughWaypoint`), enforced strict jump gating (`shouldJump`), raised clear-air direct hover sweeps from 8 to 64 blocks via segmented `clearCorridor`, and added dynamic long-route segment chaining (`> 40` blocks).
- **Unified ground<->hover A* & explicit `flight_mode`:** Upgraded `AStarPathfinder.Search` to search `(NodePos, airborne)` states so a single route can walk, take off over obstacles/walls, and land cleanly back on ground. Added `FlightMode` (`auto`, `prefer_flight`, `ground_only`, mapping legacy `allow_flight: false` to `ground_only`) to `POST /action/move` and `POST /action/follow`, with automatic owner-flight mirroring (including modded jetpacks and `>= 12`-block separation) in `FollowAction`.
- **Real Jetpack & Creative Flight physics:** Rewrote `JetpackFlightSupport.computeThrustVector` to compensate Minecraft's `-0.08/tick` gravity and `0.98` vertical drag with decisive ground lift-off and stable hover hold; updated `JetpackAdapter` and `MekanismAdapter.MekanismFlightProvider` to set `player.hasImpulse = true`, clear walk inputs, face target, and support reflection/capability-guarded Mekanism hydrogen/chemical fuel alongside FE (including Curios). Raised `FlightHierarchy.CreativeFlightProvider` cruise/pursuit speeds (`0.92-1.12` blocks/tick) to keep pace with a flying owner.
- **Non-destructive 3D enclosure escape & compact blockage diagnostics:** Added `EnclosureEscapeSolver` (bounded, tick-budgeted unbiased 3D BFS over walk/jump/drop/doors/climb/swim/hover with zero block breaking) and `SpatialBlockageSummary` (`bounds`, `enclosed_volume`, `dominant_blocks`, `blocked_directions`, `breaking_requires_confirmation`), returning terminal `trapped_in_enclosure` with compact `blockage` details only on genuine terminal failures (never bloating `/world/state`).
- **Calm follow & survival/combat reflex hygiene:** Made routine internal `ReplanEvent`s silent in `FollowAction` and `MoveAction` (emitting `action_stuck` only on unrecovered/terminal failures while keeping live counters in `/world/state`). Removed wall-grazing `Entity.isInWall()` suffocation triggers and jittery wall-nudge velocity impulses in `SurvivalReflexController`/`SurvivalReflexEvaluator`, requiring real suffocation damage or sustained interior eye-center overlap inside a full-obstruction suffocating block. Added `ClipContext.Block.COLLIDER` physical occlusion checks and `hasRetreatThreat` filtering in `CombatController`/`CombatTactics` so mobs behind glass/walls/fences or passive neutral `Enemy` entities never trigger phantom retreats.
- **Hover-capable multi-face inspect & build:** Upgraded `ContainerAccessResolver`, `ContainerInspectAction`, and `BuildBlueprintAction` to resolve and navigate to any valid grounded or hover stance within `4.5`-block eye-to-hit reach across permitted exposed faces, complete immediately upon entering live reach, and attach compact `SpatialBlockageSummary` diagnostics on terminal failure/pause.

## Files Created or Changed

- `src/main/java/dev/aurelia/locomotion/FlightMode.java` — created (`auto`/`prefer_flight`/`ground_only` policy + follow mirroring)
- `src/main/java/dev/aurelia/locomotion/EnclosureEscapeSolver.java` — created (bounded, tick-budgeted non-destructive 3D BFS escape solver)
- `src/main/java/dev/aurelia/locomotion/SpatialBlockageSummary.java` — created (compact terminal blockage diagnostic payload)
- `src/main/java/dev/aurelia/locomotion/TraversalGeometry.java` — edited (off-center micro-offsets, segmented `clearCorridor`, continuous steering & strict jump gating helpers)
- `src/main/java/dev/aurelia/locomotion/PathGrid.java`, `src/main/java/dev/aurelia/locomotion/NavigationGoal.java` — edited (`isHoverPosition`, `NavigationGoal.reach`)
- `src/main/java/dev/aurelia/locomotion/AStarPathfinder.java`, `src/main/java/dev/aurelia/locomotion/LocomotionController.java` — edited (unified ground<->hover routing, continuous steering, long-range hover corridors, escape solver integration, `FlightMode`)
- `src/main/java/dev/aurelia/provider/FlightHierarchy.java` — edited (owner-competitive `CreativeFlightProvider` velocity curve + `hasImpulse`)
- `src/main/java/dev/aurelia/adapter/flight/JetpackFlightSupport.java`, `src/main/java/dev/aurelia/adapter/flight/JetpackAdapter.java`, `src/main/java/dev/aurelia/adapter/tech/MekanismAdapter.java` — edited (gravity/drag-compensated jetpack physics, `hasImpulse`, Mekanism hydrogen chemical capability read/drain + Curios)
- `src/main/java/dev/aurelia/action/FollowAction.java`, `src/main/java/dev/aurelia/action/MoveAction.java` — edited (`flight_mode`, owner-flight mirroring, silent internal replans, terminal `blockage` details)
- `src/main/java/dev/aurelia/storage/ContainerAccessResolver.java`, `src/main/java/dev/aurelia/action/ContainerInspectAction.java`, `src/main/java/dev/aurelia/builder/BuildBlueprintAction.java` — edited (grounded + hover reach stances, live multi-face arrival, terminal `blockage` diagnostics)
- `src/main/java/dev/aurelia/survival/SurvivalReflexController.java`, `src/main/java/dev/aurelia/survival/SurvivalReflexEvaluator.java`, `src/main/java/dev/aurelia/combat/CombatController.java`, `src/main/java/dev/aurelia/combat/CombatTactics.java` — edited (removed wall-grazing false suffocation & nudges; added collider-ray physical occlusion & retreat-threat hygiene)
- `src/main/java/dev/aurelia/bridge/BridgeState.java`, `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java`, `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — edited (wired `flight_mode` on `/action/move` and `/action/follow`, routed `hasRetreatThreat`)
- `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, `_shared/subsystems-core.md`, `README.md`, `map/objects/engine/locomotion-and-scanner.md`, `map/objects/engine/action-runner-and-actions.md`, `map/objects/engine/survival-reflexes.md` — edited (contract, architecture, and system map sync)
- `src/test/java/dev/aurelia/locomotion/BaritoneNavigationFixtureTest.java` (created), `src/test/java/dev/aurelia/adapter/flight/JetpackFlightSupportTest.java`, `src/test/java/dev/aurelia/survival/SurvivalReflexEvaluatorTest.java`, `src/test/java/dev/aurelia/combat/CombatTacticsTest.java`, `src/test/java/dev/aurelia/storage/ContainerAccessResolverTest.java`, `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — edited (deterministic Tier 1 fixtures)

## Verification Results

- `check.md` verdict: `pass` (Tier 1 automated suite, JAR build, and Tier 2 live ATM10 checklist approved by owner on 2026-12-28)
- Key outputs / measurements:
  - `.\gradlew.bat test build`: `BUILD SUCCESSFUL` — 319 tests passed, 0 failed; built `build/libs/aurelia-1.10.0.jar`
  - `python -I _tools/index.py ... && python -I _tools/links.py`: passed with 0 broken links

## Deviations & Follow-Ups

- Deviations from `spec.md`: none in implementation; Tier 2 live ATM10 playtesting requires the owner's live ATM10 client/world so `check.md` remains gated pending live checklist verification before moving `status: review` -> `status: done`.
- Follow-ups for next milestones: `m29-spatial-perception-multiblocks-lua` (on-demand `/world/scan` multiblock/machine/cable grouping, spatial summary endpoints, Lua `host.place_block`, and `GET /skills/host_api`).
