---
type: object
title: UnifiedStorageService
description: Four-tier priority storage search and ingredient sourcing (inventory -> backpack -> network -> base_chest_map)
cluster: storage-memory
universe: live
status: verified
verified: 2026-12-27 (commit 1dcffde on main)
entity: src/main/java/dev/aurelia/storage/UnifiedStorageService.java
---

# UnifiedStorageService

Four-tier unified storage search and sourcing engine powering `GET /storage/search`, backpack overflow pickup, and ingredient resolution across Muse's inventory, backpacks, future storage networks, and the Base Chest Map.

## Why this shape

Locking one canonical priority order (`inventory` -> `backpack` -> `network` -> `base_chest_map`) lets every caller search and pull items identically whether the player is in early-game chests or endgame storage networks, while keeping core search/priority logic pure-Java testable offline (`UnifiedStorageServiceTest`).

## Shape

- Maintains `CANONICAL_TIERS = ["inventory", "backpack", "network", "base_chest_map"]` (`UnifiedStorageService.java:43-55`).
- Stores registered `StorageProvider` instances sorted by descending priority then ascending ID (`registerProvider`, `UnifiedStorageService.java:74-86`), exposing backpack storage and upgrade containers to `CompanionInventoryMenu`. Populated by `BackpacksAdapter` (`BACKPACK`), `TravelersBackpackAdapter` (`BACKPACK`), and Wave 2 `NETWORK` adapters (`AE2`, `Refined Storage`, `Tom's Simple Storage`, `Integrated Dynamics`).
- Queries `WorldMemoryStore` chests for the `base_chest_map` tier (`DEFAULT_LIMIT = 50`, `MAX_LIMIT = 200`, `DEFAULT_PULL_MAX_DISTANCE = 32.0`).

Citations: `src/main/java/dev/aurelia/storage/UnifiedStorageService.java:42-110`

## Connected to

- **owns:** sorted `StorageProvider` registry
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [WorldMemoryStore](world-memory-store.md), [Backpacks and Curios Adapters](../providers-adapters/backpacks-and-curios.md), [Co-op Presence and Inventory UI](../companion/coop-and-inventory-ui.md) (right-click inventory + overflow pickup), [Grave Adapters](../providers-adapters/graves-and-waystones.md) (`CorpseAdapter` overflow)
- **looks-like-but-is-not:** [ContainerInspector](container-inspector.md) (inspects/transfers a specific targeted block container; `UnifiedStorageService` searches across all tiers)

## If you change this

- **Hits:** `CompanionSessionManager.searchStorage`, `BackpacksAdapter`, `TravelersBackpackAdapter`, `CompanionCoopHandler`, `CorpseAdapter`, `CraftAction`, and `UnifiedStorageServiceTest`.
- **Does not hit:** `TeleportRegistry`, `FlightHierarchy`, or `SafetyGuard` block claims directly (physical chest pulls still validate via `SafetyGuard`).

## Surfaces

| Surface | Role |
|---|---|
| `GET /storage/search` | queries matching items across tiers |
| `BackpacksAdapter` / `TravelersBackpackAdapter` | register `StorageProvider` via `ProviderContext` |
| `CompanionCoopHandler` / `CorpseAdapter` | route overflow pickup and handoff through backpack providers |

## See

- Source: [UnifiedStorageService.java](../../../src/main/java/dev/aurelia/storage/UnifiedStorageService.java)
- Provider Contract: [StorageProvider.java](../../../src/main/java/dev/aurelia/provider/StorageProvider.java)
- Tests: [UnifiedStorageServiceTest.java](../../../src/test/java/dev/aurelia/storage/UnifiedStorageServiceTest.java)
