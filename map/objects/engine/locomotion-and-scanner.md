---
type: object
title: Locomotion, Pathfinder, and WorldScanner
description: 20 TPS 3D movement controller, pure-Java bounded A* pathfinder, and radius block/chest scanner
cluster: engine
universe: live
status: verified
verified: 2026-12-28 (commit 2ec5d0f on main)
entity: src/main/java/dev/aurelia/locomotion/LocomotionController.java
---

# Locomotion, Pathfinder, and WorldScanner

20 TPS movement driver (`LocomotionController`), pure-Java bounded 3D A* solver (`AStarPathfinder` + `PathGrid`), and bounded spatial block/container scanner (`WorldScanner`).

## Why this shape

The server thread adapts loaded collision shapes with player context. Pure Java swept-box queries and A* keep collision, support, and goal predicates testable. `SafetyPredicate` gates destructive transitions before selection, and `SafetyGuard` checks them again at execution.

## Shape

- `FollowAction` calls `tickPursuit` locally each server tick. A clear, fully supported walk can start with four blocks of lookahead. For obstructed routes, an unfinished search can yield an advancing prefix after six planning ticks. An 80-tick wait with no route enters the existing failure and retry flow. These pursuit limits do not apply to independent move, inspect or build requests.
- `LocomotionController` advances ground, vehicle, and flight routes. It sweeps the live player box against neighboring block shapes, checks fractional support and headroom, revalidates segments after world changes, and discards pending work on stop or superseding goals.
- `AStarPathfinder.Search` resumes its frontier on subsequent ticks. Ground and hover share 256 expansions per tick and a 2 ms planning slice at work boundaries. `maxPathNodes` defaults to 4,096 per search, with at most eight advancing partial segments and three recovery replans for a stationary goal.
- `NavigationGoal` scores distance to a near or reach region. Creative flight and hover jetpacks use clear swept segments or a three-dimensional route. Elytra, vehicles, and scaffolding retain their movement logic.
- `WorldScanner` serves `POST /world/scan` (clamped by `maxScanRadius`, max 48) and batch-indexes discovered `IItemHandler` containers via `BaseChestIndexer.indexPositionNoSave`.

## Connected to

- **owns:** pending frontier, active path steps, replan/stuck counters, active `FlightProvider` selection
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [SafetyGuard](safety-guard.md), [Category Providers](../providers-adapters/category-providers.md) (`FlightHierarchy`), [BaseChestIndexer](../storage-memory/base-chest-indexer.md) (via `WorldScanner`), [ActionRunner](action-runner-and-actions.md), [Survival Reflexes](survival-reflexes.md), [Combat Controller](combat-and-gear.md)
- **looks-like-but-is-not:** `SafeSpotFinder` inside `CompanionSessionManager` (one-shot teleport/unstuck landing check, not pathfinding)

## If you change this

- **Hits:** `MoveAction`, `FollowAction`, `MineAction`, `InteractAction`, `BoardVehicleAction`, `SurvivalReflexController` (retreat/escape), `CombatController` (positioning), `AStarPathfinderTest`, and `WorldScanner` chest indexing.
- **Does not hit:** `TeleportRegistry` (instant warps bypass pathfinding) or `BrainBridgeServer` auth/long-polling.

## Surfaces

| Surface | Role |
|---|---|
| `ActionRunner` / `SurvivalReflexController` / `CombatController` | call `setTarget`, `tick`, `stop` |
| `POST /world/scan` | invokes `WorldScanner` and feeds `BaseChestIndexer` |

## See

- Controller: [LocomotionController.java](../../../src/main/java/dev/aurelia/locomotion/LocomotionController.java)
- Pathfinder & Guards: [AStarPathfinder.java](../../../src/main/java/dev/aurelia/locomotion/AStarPathfinder.java), [PathGrid.java](../../../src/main/java/dev/aurelia/locomotion/PathGrid.java), [BlockGeometryClassifier.java](../../../src/main/java/dev/aurelia/locomotion/BlockGeometryClassifier.java), [GroundProgressTracker.java](../../../src/main/java/dev/aurelia/locomotion/GroundProgressTracker.java), [PartialPathGuard.java](../../../src/main/java/dev/aurelia/locomotion/PartialPathGuard.java)
- Geometry and goals: [TraversalGeometry.java](../../../src/main/java/dev/aurelia/locomotion/TraversalGeometry.java), [NavigationGoal.java](../../../src/main/java/dev/aurelia/locomotion/NavigationGoal.java)
- Scanner: [WorldScanner.java](../../../src/main/java/dev/aurelia/locomotion/WorldScanner.java)
- Tests: [AStarPathfinderTest.java](../../../src/test/java/dev/aurelia/locomotion/AStarPathfinderTest.java), [LocomotionFlightGuardTest.java](../../../src/test/java/dev/aurelia/locomotion/LocomotionFlightGuardTest.java)
