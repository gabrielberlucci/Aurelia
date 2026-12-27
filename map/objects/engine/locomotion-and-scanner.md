---
type: object
title: Locomotion, Pathfinder, and WorldScanner
description: 20 TPS 3D movement controller, pure-Java bounded A* pathfinder, and radius block/chest scanner
cluster: engine
universe: live
status: verified
verified: 2026-12-27 (commit 1dcffde on main)
entity: src/main/java/dev/aurelia/locomotion/LocomotionController.java
---

# Locomotion, Pathfinder, and WorldScanner

20 TPS movement driver (`LocomotionController`), pure-Java bounded 3D A* solver (`AStarPathfinder` + `PathGrid`), and bounded spatial block/container scanner (`WorldScanner`).

## Why this shape

Keeping `AStarPathfinder` and `PathGrid` pure Java allows deterministic unit tests (`AStarPathfinderTest`) without loading Minecraft worlds, while `SafetyPredicate` gates every destructive break/bridge transition before a step is ever chosen; `maxPathNodes` and `MAX_REPLANS = 5` cap tick CPU cost.

## Shape

- `LocomotionController` drives walking, jumping, swimming/water-ledge exits, doors and partial blocks (classified by pure-Java `BlockGeometryClassifier` for slabs, stairs, carpets, fences), ladders, portals, boats/mounts/minecarts, destructive mining/bridging, goal-progress stuck detection (`GroundProgressTracker` + `PartialPathGuard` partial-path caps and varied replanning), and flight delegation via `FlightHierarchy` with `FlightProgressTracker` stuck detection (`FLIGHT_STUCK_CHECK_TICKS = 40`, `flight_stuck`), `setTarget()` cleanup of active flight, and `isFlying()` returning `false` for `scaffolding` (`LocomotionController.java:43-220`).
- `AStarPathfinder.findPath` expands at most `maxNodes` (config default 2,048) over `PathGrid` with `SafetyPredicate` gating destructive transitions (`safety.destructivePathfinding` defaults to `true`) (`AStarPathfinder.java:24-100`).
- `WorldScanner` serves `POST /world/scan` (clamped by `maxScanRadius`, max 48) and batch-indexes discovered `IItemHandler` containers via `BaseChestIndexer.indexPositionNoSave`.

Citations: `src/main/java/dev/aurelia/locomotion/LocomotionController.java:43-120`, `src/main/java/dev/aurelia/locomotion/AStarPathfinder.java:24-100`, `src/main/java/dev/aurelia/locomotion/BlockGeometryClassifier.java:9-40`, `src/main/java/dev/aurelia/locomotion/GroundProgressTracker.java:8-40`, `src/main/java/dev/aurelia/locomotion/PartialPathGuard.java:12-40`, `src/main/java/dev/aurelia/locomotion/WorldScanner.java:1-50`

## Connected to

- **owns:** active path steps, replan/stuck counters, active `FlightProvider` selection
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
- Scanner: [WorldScanner.java](../../../src/main/java/dev/aurelia/locomotion/WorldScanner.java)
- Tests: [AStarPathfinderTest.java](../../../src/test/java/dev/aurelia/locomotion/AStarPathfinderTest.java), [LocomotionFlightGuardTest.java](../../../src/test/java/dev/aurelia/locomotion/LocomotionFlightGuardTest.java)
