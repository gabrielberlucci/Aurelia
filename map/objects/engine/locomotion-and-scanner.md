---
type: object
title: Locomotion, Pathfinder, and WorldScanner
description: 20 TPS 3D movement controller, pure-Java bounded A* pathfinder, radius block/chest/multiblock scanner, and on-demand spatial surroundings summary
cluster: engine
universe: live
status: verified
verified: 2026-12-31 (commit f5ca053 on main)
entity: src/main/java/dev/aurelia/locomotion/LocomotionController.java
---

# Locomotion, Pathfinder, and WorldScanner

20 TPS movement driver (`LocomotionController`), pure-Java bounded 3D A* solver (`AStarPathfinder` + `PathGrid`), bounded spatial block/container scanner (`WorldScanner`), connected-component multiblock grouper (`MultiblockGrouper`), and bounded on-demand surroundings scanner (`SpatialSurroundingsScanner`).

## Why this shape

The server thread adapts loaded collision shapes with player context. Pure Java swept-box queries and A* keep collision, support, and goal predicates testable. `SafetyPredicate` gates destructive transitions before selection, and `SafetyGuard` checks them again at execution.

## Shape

- `FollowAction` calls `tickPursuit` locally each server tick. A clear, fully supported walk can start with four blocks of lookahead. For obstructed routes, an unfinished search can yield an advancing prefix after six planning ticks. An 80-tick wait with no route enters the existing failure and retry flow. These pursuit limits do not apply to independent move, inspect or build requests.
- `LocomotionController` advances unified ground↔hover, vehicle, and flight routes under explicit `FlightMode` (`auto`, `prefer_flight`, `ground_only`). It evaluates off-center micro-offsets around thin modded shapes (cables, pipes, panes, machine collars), preserves momentum through continuous steering (only braking on sharp reversals or final stops) with strict jump gating, chains long-range swept direct hover corridors up to 64 blocks, and discards pending work on stop or superseding goals.
- `AStarPathfinder.Search` resumes its frontier on subsequent ticks using `(NodePos, airborne)` states so a single route can walk, take off over obstacles/walls, and land cleanly back on ground. Ground and hover share 256 expansions per tick and a 2 ms planning slice at work boundaries. `maxPathNodes` defaults to 4,096 per search, with dynamic partial-segment chaining for long routes (`> 40` blocks). `PathOptions` decouples `allowPlace` (`PILLAR_UP` / `BRIDGE_AND_WALK`) from `destructive` (`BREAK_AND_WALK` / dig-down) with virtual support chaining across placed pillars/bridges and an optional pure-Java `placementCost` penalty hook (exterior-preferred scaffolding).
- `EnclosureEscapeSolver` runs a bounded, tick-budgeted, strictly non-destructive unbiased 3D BFS (walk, jump, drop, doors/gates, climb, swim, and hover) when routing stalls inside a confined structure (e.g., Mekanism SPS), exiting through any physical opening or halting immediately with `trapped_in_enclosure` and a compact `SpatialBlockageSummary` when hermetically sealed.
- `NavigationGoal` scores distance to a near or multi-face reach region. `FlightHierarchy.CreativeFlightProvider` runs at owner-competitive pursuit speeds (`0.92–1.12` blocks/tick), while `JetpackFlightSupport` / `JetpackAdapter` / `MekanismAdapter.MekanismFlightProvider` apply gravity/drag-compensated thrust (`-0.08/tick` + `hasImpulse`) with FE and Mekanism hydrogen chemical fuel support.
- `WorldScanner` serves `POST /world/scan` (clamped by `maxScanRadius`, max 48) and batch-indexes discovered `IItemHandler` containers via `BaseChestIndexer.indexPositionNoSave`. It classifies `machines` (energy/fluid capabilities or machine/controller ID tokens), `pipes_cables` (ID/tag tokens + thin non-full-cube collision), and opt-in `multiblocks` (`include_multiblocks` or `multiblocks` filter); `GET /world/state` stays unchanged and lean.
- `MultiblockGrouper` (pure Java) clusters 6-way connected structural blocks sharing namespace + compatible family (specific SPS/reactor/turbine/boiler/etc. families plus generic casing/frame/glass/port/valve/controller/hatch/vent/coil/cell tokens) with a bounded visited-node budget, emits family/mod/formed(nullable)/bounds/block_count/companion_inside/top block_types/ports_and_controllers with exposed faces, and deduplicates raw casing entries from `blocks`. Optional read-only reflection enrichment probes common Mekanism/ZeroCore multiblock BlockEntities only when loaded.
- `SpatialSurroundingsScanner` (pure Java) powers `POST /world/spatial_summary` and Lua `host.spatial_summary` by reusing `EnclosureEscapeSolver` and `TraversalGeometry` primitives: enclosure/`enclosure_bounds`, bounded nearest `exits` (`door|gap|ceiling_opening|open_sky`, `walk|hover`), 6-direction `clear_distance`/`block_id`/`obstruction`, immediate clearance flags, compact obstacle counts + nearest coordinates for cables/machines/hazards, and overlapping grouped multiblocks. Radius defaults to 8 (clamped 3..16), never force-loads chunks, and never runs automatically per tick.
- `LocomotionController.setBuildReachTarget(...)` enables non-destructive `allowPlace`, waits until a `PILLAR_UP` jump clears the target cell before placing beneath the feet, forwards `onScaffoldPlaced` tracking and `reservedBomCounts` to `FlightHierarchy.ScaffoldingFlightProvider` (disposable set expanded with `tuff` and all vanilla planks, skipping BOM-reserved units), and applies placement-cost preference from `BuildBlueprintAction`. `PlaceBlockAction` reuses it for single-block builds and cleans up any temporary scaffolding top-down on completion/failure/cancel.
- `PlaceBlockAction`, `MineAction`, and `InteractAction` navigate with grounded+hover `setReachTarget` checking live 4.5 eye reach and unobstructed interaction rays with capped retries, emitting structured `error`, `reason`, `distance`, `max_reach`, `target_pos`, and compact `blockage` (`ReachDiagnostics` is pure Java).

## Connected to

- **owns:** pending frontier, active path steps, replan/stuck counters, active `FlightProvider` selection
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [SafetyGuard](safety-guard.md), [Category Providers](../providers-adapters/category-providers.md) (`FlightHierarchy`), [BaseChestIndexer](../storage-memory/base-chest-indexer.md) (via `WorldScanner`), [ActionRunner](action-runner-and-actions.md), [Survival Reflexes](survival-reflexes.md), [Combat Controller](combat-and-gear.md)
- **looks-like-but-is-not:** `SafeSpotFinder` inside `CompanionSessionManager` (one-shot teleport/unstuck landing check, not pathfinding)

## If you change this

- **Hits:** `MoveAction`, `FollowAction`, `MineAction`, `InteractAction`, `PlaceBlockAction`, `BoardVehicleAction`, `SurvivalReflexController` (retreat/escape), `CombatController` (positioning), `AStarPathfinderTest`, `MultiblockGrouperTest`, `SpatialSurroundingsScannerTest`, `WorldScanner` chest indexing, and bridge scan/spatial endpoints (`POST /world/scan`, `POST /world/spatial_summary`, Lua `host.spatial_summary`).
- **Does not hit:** `TeleportRegistry` (instant warps bypass pathfinding) or `BrainBridgeServer` auth/long-polling.

## Surfaces

| Surface | Role |
|---|---|
| `ActionRunner` / `SurvivalReflexController` / `CombatController` | call `setTarget`, `tick`, `stop` |
| `POST /world/scan` | invokes `WorldScanner` (optional multiblock grouping) and feeds `BaseChestIndexer` |
| `POST /world/spatial_summary`, Lua `host.spatial_summary` | invoke `WorldScanner.spatialSummary` -> `SpatialSurroundingsScanner` on demand |

## See

- Controller: [LocomotionController.java](../../../src/main/java/dev/aurelia/locomotion/LocomotionController.java), [FlightMode.java](../../../src/main/java/dev/aurelia/locomotion/FlightMode.java)
- Pathfinder, Escape & Guards: [AStarPathfinder.java](../../../src/main/java/dev/aurelia/locomotion/AStarPathfinder.java), [PathGrid.java](../../../src/main/java/dev/aurelia/locomotion/PathGrid.java), [EnclosureEscapeSolver.java](../../../src/main/java/dev/aurelia/locomotion/EnclosureEscapeSolver.java), [SpatialBlockageSummary.java](../../../src/main/java/dev/aurelia/locomotion/SpatialBlockageSummary.java), [BlockGeometryClassifier.java](../../../src/main/java/dev/aurelia/locomotion/BlockGeometryClassifier.java), [GroundProgressTracker.java](../../../src/main/java/dev/aurelia/locomotion/GroundProgressTracker.java), [PartialPathGuard.java](../../../src/main/java/dev/aurelia/locomotion/PartialPathGuard.java)
- Geometry and goals: [TraversalGeometry.java](../../../src/main/java/dev/aurelia/locomotion/TraversalGeometry.java), [NavigationGoal.java](../../../src/main/java/dev/aurelia/locomotion/NavigationGoal.java)
- Scanner: [WorldScanner.java](../../../src/main/java/dev/aurelia/locomotion/WorldScanner.java), [MultiblockGrouper.java](../../../src/main/java/dev/aurelia/locomotion/MultiblockGrouper.java), [SpatialSurroundingsScanner.java](../../../src/main/java/dev/aurelia/locomotion/SpatialSurroundingsScanner.java)
- Tests: [AStarPathfinderTest.java](../../../src/test/java/dev/aurelia/locomotion/AStarPathfinderTest.java), [BaritoneNavigationFixtureTest.java](../../../src/test/java/dev/aurelia/locomotion/BaritoneNavigationFixtureTest.java), [LocomotionFlightGuardTest.java](../../../src/test/java/dev/aurelia/locomotion/LocomotionFlightGuardTest.java), [LocomotionGuardTest.java](../../../src/test/java/dev/aurelia/locomotion/LocomotionGuardTest.java), [MultiblockGrouperTest.java](../../../src/test/java/dev/aurelia/locomotion/MultiblockGrouperTest.java), [SpatialSurroundingsScannerTest.java](../../../src/test/java/dev/aurelia/locomotion/SpatialSurroundingsScannerTest.java)
