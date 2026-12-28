---
type: process
title: Storage Search, Introspection, and Transfer
description: Indexes base chests, searches 4 storage tiers, inspects blocks/containers via capabilities & mayPlace, and executes lossless transfers
status: verified
verified: 2026-12-28 (commit 4d2cd7a on main)
consumes: [../objects/storage-memory/world-memory-store.md, ../objects/storage-memory/base-chest-indexer.md, ../objects/storage-memory/unified-storage-service.md, ../objects/storage-memory/container-inspector.md, ../objects/engine/safety-guard.md]
produces: [../objects/storage-memory/world-memory-store.md, ../objects/engine/action-runner-and-actions.md]
---

# storage-search-and-transfer

Discovers and indexes world containers into `WorldMemoryStore`, searches items across four locked storage tiers, and inspects or transfers container/upgrade slots using live `mayPlace` probes under `SafetyGuard`.

## Input -> Movement -> Output

Storage queries (`GET /storage/search`), block/machine inspections (`POST /world/inspect_block`), container inspections (`POST /container/inspect`), menu button clicks (`POST /container/click_button`), lossless transfers (`POST /container/transfer`), or scans (`POST /world/scan`) enter `CompanionSessionManager`. Searches walk `inventory` -> `backpack` (`StorageProvider`) -> `network` (`StorageProvider`) -> `base_chest_map` (`WorldMemoryStore`); inspections/transfers verify FTB Chunks claims via `SafetyGuard`, canonicalize double chests via `BaseChestIndexer`, target exposed accessible faces (`ContainerAccessResolver`), open the container's `AbstractContainerMenu` (or `IItemHandler` fallback), classify slots with `SlotClassifier`, and close menus in `finally`. Updated chest contents flush back into `WorldMemoryStore`.

## Why this shape

Separating read-only multi-tier search (`UnifiedStorageService`) and adapter-free block capability inspection (`BlockInspector`) from physical container interaction (`ContainerInspector` + `ContainerInspectAction` + `ContainerTransferAction`) lets Muse locate items instantly across the base without walking to every chest, while authentic menu `mayPlace` probing and `clickMenuButton` handle modded machines and upgrades without bespoke adapters.

## Steps

1. During `POST /world/scan` (or after any inspect/transfer), `BaseChestIndexer` checks `Capabilities.ItemHandler.BLOCK`, canonicalizes double chests, and updates/prunes `WorldMemoryStore` (`src/main/java/dev/aurelia/storage/BaseChestIndexer.java:39-100`).
2. `GET /storage/search` calls `UnifiedStorageService` across `CANONICAL_TIERS` (`inventory`, `backpack`, `network`, `base_chest_map`), delegating `backpack` to `BackpacksAdapter`/`TravelersBackpackAdapter` and `network` to Wave 2 storage adapters (`ae2`, `refinedstorage`, `toms_storage`, `integrateddynamics`) (`src/main/java/dev/aurelia/storage/UnifiedStorageService.java:43-110`).
3. `POST /world/inspect_block` runs `BlockInspector` (bounded <= 64 blocks, never force-loading chunks) to return `BlockState` properties, per-face Energy/Fluid/Item capabilities, `ContainerData` within reach, and opt-in bounded NBT (`src/main/java/dev/aurelia/storage/BlockInspector.java`).
4. `POST /container/inspect` enforces `SafetyGuard.evaluateBlock(INTERACT, ...)`; when out of reach with `move_if_needed`, launches an idempotent auto-inspecting `ContainerInspectAction` (`container_inspected` on arrival), otherwise probes `slot.mayPlace(ItemStack)` (and `UpgradeUiProvider.Registry` when applicable) and classifies slots via `SlotClassifier` (`src/main/java/dev/aurelia/storage/ContainerInspector.java:53-110`).
5. `POST /container/click_button` invokes guarded `AbstractContainerMenu.clickMenuButton(player, button_id)` (`0..1024`); `POST /container/transfer` runs lossless `ContainerTransferAction` (`deposit`, `withdraw`, `install_upgrade`) with explicit partial/full transfer semantics (`ContainerTransferContract`), re-indexing the modified container in `WorldMemoryStore`.

## If you change this

- **Hits:** `UnifiedStorageService`, `ContainerInspector`, `SlotClassifier`, `BaseChestIndexer`, `WorldMemoryStore`, `ContainerTransferAction`, `BackpacksAdapter`, `TravelersBackpackAdapter`.
- **Does not hit:** `CombatController`, `SurvivalReflexController`, or `TeleportRegistry`.

## Surfaces

| Surface | Role |
|---|---|
| `GET /storage/search`, `POST /world/inspect_block`, `POST /container/inspect`, `POST /container/click_button`, `POST /container/transfer`, `POST /world/scan` | REST entrypoints |
| `CraftAction` / `BuildBlueprintAction` / `CompanionCoopHandler` / `CorpseAdapter` | internal callers of `UnifiedStorageService` |

## See

- Objects: [UnifiedStorageService](../objects/storage-memory/unified-storage-service.md), [ContainerInspector and SlotClassifier](../objects/storage-memory/container-inspector.md), [BaseChestIndexer](../objects/storage-memory/base-chest-indexer.md), [WorldMemoryStore](../objects/storage-memory/world-memory-store.md)
- Source: [UnifiedStorageService.java](../../src/main/java/dev/aurelia/storage/UnifiedStorageService.java), [ContainerInspector.java](../../src/main/java/dev/aurelia/storage/ContainerInspector.java)
