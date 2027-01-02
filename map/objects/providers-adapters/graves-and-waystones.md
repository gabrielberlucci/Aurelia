---
type: object
title: Graves and Waystones Adapters
description: Corail Tombstone and Corpse death-recovery adapters plus Waystones TeleportProvider adapter
cluster: providers-adapters
universe: live
status: verified
verified: 2026-12-26 (commit e23f917 on main)
entity: src/main/java/dev/aurelia/adapter/waystones/WaystonesAdapter.java
---

# Graves and Waystones Adapters

Optional Wave 1 death-recovery and teleportation adapters: `GraveAdapter` (Corail Tombstone), `CorpseAdapter` (Corpse), and `WaystonesAdapter` (Waystones).

## Why this shape

Splitting Corail Tombstone (`GraveAdapter`) and Corpse (`CorpseAdapter`) keeps each mod's reflection-free imports strictly isolated under its own `ModList` guard while both read death coordinates from `WorldMemoryStore` and submit navigation actions to `ActionRunner`; implementing `TeleportProvider` on `WaystonesAdapter` plugs Waystones seamlessly into `POST /action/teleport`.

## Shape

- `GraveAdapter` (`modId = "tombstone"`): implements `ProviderAware` (binds `WorldMemoryStore`, `ActionRunner`) and `POST /adapters/call` for Enchanted Grave's Key warp, grave navigation/recovery (`RECOVER_REACH = 6.0`), and Knowledge of Death perks (`GraveAdapter.java:37-75`).
- `CorpseAdapter` (`modId = "corpse"`): implements `ProviderAware` (binds `WorldMemoryStore`, `UnifiedStorageService`, `ActionRunner`) and `POST /adapters/call` to locate `CorpseEntity` (`SEARCH_RADIUS = 16.0`), navigate, and restore items into inventory/backpacks (`CorpseAdapter.java:36-75`).
- `GraveRecoveryGuard` gates both recovery actions: while the companion is dead or awaiting respawn, `recover_grave` returns `companion_dead` with `recovery_locked`/`await_respawn`/`grave_intact` data and a hint to call `POST /action/respawn`; `list_graves` reports `recovery_locked: true` and recovery actions fail fast if death occurs mid-navigation. `companion_died`/`companion_respawned` events and `OpportunitySnapshot` alerts carry the same lock guidance.
- `WaystonesAdapter` (`modId = "waystones"`): implements `ProviderAware` and `TeleportProvider` (`priority = 50`), registering into `TeleportRegistry` to list activated Waystones and warp via nearby Waystones (`NEARBY_SCAN_RADIUS = 8`) or Warp Stone/Scroll items, plus `POST /adapters/call` (`WaystonesAdapter.java:40-85`).

Citations: `src/main/java/dev/aurelia/adapter/grave/GraveAdapter.java:37-75`, `src/main/java/dev/aurelia/adapter/grave/CorpseAdapter.java:36-75`, `src/main/java/dev/aurelia/adapter/waystones/WaystonesAdapter.java:40-85`

## Connected to

- **owns:** Tombstone recovery/perks RPC, Corpse recovery RPC, Waystones `TeleportProvider`
- **owned-by:** [AdapterRegistry](adapter-registry.md)
- **joins:** [Category Providers](category-providers.md) (`TeleportRegistry`), [WorldMemoryStore](../storage-memory/world-memory-store.md), [ActionRunner](../engine/action-runner-and-actions.md), [UnifiedStorageService](../storage-memory/unified-storage-service.md), `GraveRecoveryGuard` (respawn gate)
- **looks-like-but-is-not:** `GraveAdapter` (Corail Tombstone) vs `CorpseAdapter` (Corpse mod); `WaystonesAdapter` vs `NativeTeleportProvider` (vanilla pearls/chorus)

## If you change this

- **Hits:** `POST /action/teleport` (for `WaystonesAdapter`), `POST /adapters/call` (`tombstone`, `corpse`, `waystones`), and `ActionRunner` (when grave/corpse recovery submits movement actions).
- **Does not hit:** `SafetyGuard` claim enforcement or `CombatController`.

## Surfaces

| Surface | Role |
|---|---|
| `POST /action/teleport` | lists and warps to Waystones via `TeleportRegistry` |
| `POST /adapters/call` (`tombstone`, `corpse`, `waystones`) | triggers grave recovery, perks, or Waystone actions |

## See

- Corail Tombstone: [GraveAdapter.java](../../../src/main/java/dev/aurelia/adapter/grave/GraveAdapter.java)
- Corpse: [CorpseAdapter.java](../../../src/main/java/dev/aurelia/adapter/grave/CorpseAdapter.java)
- Waystones: [WaystonesAdapter.java](../../../src/main/java/dev/aurelia/adapter/waystones/WaystonesAdapter.java)
