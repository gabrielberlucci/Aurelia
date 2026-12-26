---
type: process
title: Storage Search, Introspection, and Transfer
description: Indexes base chests, searches 4 storage tiers in priority order, and inspects/transfers containers safely via mayPlace
status: verified
verified: 2026-12-26 (commit e23f917 on main)
consumes: [../objects/storage-memory/world-memory-store.md, ../objects/storage-memory/base-chest-indexer.md, ../objects/storage-memory/unified-storage-service.md, ../objects/storage-memory/container-inspector.md, ../objects/engine/safety-guard.md]
produces: [../objects/storage-memory/world-memory-store.md, ../objects/engine/action-runner-and-actions.md]
---

# storage-search-and-transfer

Discovers and indexes world containers into `WorldMemoryStore`, searches items across four locked storage tiers, and inspects or transfers container/upgrade slots using live `mayPlace` probes under `SafetyGuard`.

## Input -> Movement -> Output

Storage queries (`GET /storage/search`), inspections (`POST /container/inspect`), transfers (`POST /container/transfer`), or scans (`POST /world/scan`) enter `CompanionSessionManager`. Searches walk `inventory` -> `backpack` (`StorageProvider`) -> `network` (`StorageProvider`) -> `base_chest_map` (`WorldMemoryStore`); inspections/transfers verify FTB Chunks claims via `SafetyGuard`, canonicalize double chests via `BaseChestIndexer`, open the container's `AbstractContainerMenu` (or `IItemHandler` fallback), classify slots with `SlotClassifier`, and close menus in `finally`. Updated chest contents flush back into `WorldMemoryStore`.

## Why this shape

Separating read-only multi-tier search (`UnifiedStorageService`) from physical container interaction (`ContainerInspector` + `ContainerTransferAction`) lets Muse locate items instantly across the base without walking to every chest, while authentic menu `mayPlace` probing handles modded machines and upgrades without bespoke adapters.

## Steps

1. During `POST /world/scan` (or after any inspect/transfer), `BaseChestIndexer` checks `Capabilities.ItemHandler.BLOCK`, canonicalizes double chests, and updates/prunes `WorldMemoryStore` (`src/main/java/dev/aurelia/storage/BaseChestIndexer.java:39-100`).
2. `GET /storage/search` calls `UnifiedStorageService` across `CANONICAL_TIERS` (`inventory`, `backpack`, `network`, `base_chest_map`), delegating `backpack` to `BackpacksAdapter` and `TravelersBackpackAdapter` (`src/main/java/dev/aurelia/storage/UnifiedStorageService.java:43-110`).
3. `POST /container/inspect` enters `ContainerInspector.inspect`, enforces `SafetyGuard.evaluateBlock(INTERACT, ...)`, resolves canonical chest pos, probes `slot.mayPlace(ItemStack)` (and `UpgradeUiProvider.Registry` when applicable), and classifies slots via `SlotClassifier` (`src/main/java/dev/aurelia/storage/ContainerInspector.java:53-110`).
4. `POST /container/transfer` runs `ContainerTransferAction` (`deposit`, `withdraw`, `install_upgrade`), moving within `SURVIVAL_REACH` (4.5 blocks) if `move_if_needed` is requested, and re-indexes the modified container in `WorldMemoryStore` (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:906-930`).

## If you change this

- **Hits:** `UnifiedStorageService`, `ContainerInspector`, `SlotClassifier`, `BaseChestIndexer`, `WorldMemoryStore`, `ContainerTransferAction`, `BackpacksAdapter`, `TravelersBackpackAdapter`.
- **Does not hit:** `CombatController`, `SurvivalReflexController`, or `TeleportRegistry`.

## Surfaces

| Surface | Role |
|---|---|
| `GET /storage/search`, `POST /container/inspect`, `POST /container/transfer`, `POST /world/scan` | REST entrypoints |
| `CraftAction` / `CompanionCoopHandler` / `CorpseAdapter` | internal callers of `UnifiedStorageService` |

## See

- Objects: [UnifiedStorageService](../objects/storage-memory/unified-storage-service.md), [ContainerInspector and SlotClassifier](../objects/storage-memory/container-inspector.md), [BaseChestIndexer](../objects/storage-memory/base-chest-indexer.md), [WorldMemoryStore](../objects/storage-memory/world-memory-store.md)
- Source: [UnifiedStorageService.java](../../src/main/java/dev/aurelia/storage/UnifiedStorageService.java), [ContainerInspector.java](../../src/main/java/dev/aurelia/storage/ContainerInspector.java)
