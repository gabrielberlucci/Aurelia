---
type: process
title: Teleport Resolution
description: Lists and executes instant warps across TeleportRegistry providers (Draconic Dislocator, Waystones, and native Ender Pearl / Chorus Fruit)
status: verified
verified: 2026-12-28 (commit 4d2cd7a on main)
consumes: [../objects/engine/action-runner-and-actions.md, ../objects/providers-adapters/category-providers.md, ../objects/providers-adapters/graves-and-waystones.md, ../objects/engine/safety-guard.md]
produces: [../objects/companion/synthetic-player-and-net.md, ../objects/core/bridge-state-and-events.md]
---

# teleport-resolution

Resolves `POST /action/teleport` synchronously on the server thread across priority-ordered `TeleportProvider` implementations without occupying the `ActionRunner` slot.

## Input -> Movement -> Output

A `POST /action/teleport` request (`mode: "list"` or `"teleport"`) enters `CompanionSessionManager.teleportAction`, which invokes `TeleportAction.execute(...)`. `TeleportRegistry` either aggregates destinations across providers (or a single `provider` filter) or dispatches the warp to the explicit or highest-priority accepting provider (`DraconicEvolutionAdapter` priority `70`, `WaystonesAdapter` priority `50`, `NativeTeleportProvider` for Ender Pearls/Chorus Fruit/warp items gated by `SafetyGuard`). Successful warps move `SyntheticPlayer` immediately and publish a `teleport_executed` event to `EventQueue`.

## Why this shape

Handling teleports synchronously via `TeleportRegistry` avoids conflating instant warps with multi-tick pathfinding in `ActionRunner`, isolates third-party Waystones/Draconic errors per provider, and guarantees `NativeTeleportProvider` works out of the box even without optional mods installed.

## Steps

1. `CompanionSessionManager` registers `NativeTeleportProvider(safetyGuard)` in `TeleportRegistry` at construction; `DraconicEvolutionAdapter` (`priority = 70`) and `WaystonesAdapter` (`priority = 50`) register themselves during `bindProviders` when their mods are loaded (`src/main/java/dev/aurelia/adapter/waystones/WaystonesAdapter.java:60-68`).
2. `POST /action/teleport` routes to `TeleportAction.execute(companion, request, teleportRegistry, eventQueue)` (`src/main/java/dev/aurelia/action/TeleportAction.java:24-119`).
3. For `mode = "list"`, `TeleportRegistry.listDestinations` collects available destinations across providers with per-provider `try/catch` isolation (`src/main/java/dev/aurelia/provider/TeleportRegistry.java:70-99`).
4. For `mode = "teleport"`, `TeleportRegistry.teleport` selects the requested or highest-priority provider passing `canTeleport`, executes the warp, and `TeleportAction` publishes `teleport_executed` on success (`src/main/java/dev/aurelia/action/TeleportAction.java:81-101`).

## If you change this

- **Hits:** `TeleportAction`, `TeleportRegistry`, `TeleportProvider`, `NativeTeleportProvider`, `DraconicEvolutionAdapter`, `WaystonesAdapter`, `TeleportRegistryTest`, and `aurelia-openapi.yaml`.
- **Does not hit:** `ActionRunner` active slot, `AStarPathfinder`, or `FlightHierarchy`.

## Surfaces

| Surface | Role |
|---|---|
| `POST /action/teleport` | lists destinations or triggers a warp |
| `EventQueue` | receives `teleport_executed` on successful warps |

## See

- Objects: [ActionRunner and CompanionActions](../objects/engine/action-runner-and-actions.md), [Category Providers](../objects/providers-adapters/category-providers.md), [Graves and Waystones](../objects/providers-adapters/graves-and-waystones.md)
- Source: [TeleportAction.java](../../src/main/java/dev/aurelia/action/TeleportAction.java), [TeleportRegistry.java](../../src/main/java/dev/aurelia/provider/TeleportRegistry.java)
