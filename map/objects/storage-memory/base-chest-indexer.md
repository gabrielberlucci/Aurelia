---
type: object
title: BaseChestIndexer
description: Capabilities.ItemHandler chest indexer with double-chest canonicalization and stale-entry pruning
cluster: storage-memory
universe: live
status: verified
verified: 2026-12-27 (commit 1dcffde on main)
entity: src/main/java/dev/aurelia/storage/BaseChestIndexer.java
---

# BaseChestIndexer

Stateless utility that scans NeoForge `Capabilities.ItemHandler.BLOCK` containers into `WorldMemoryStore`, canonicalizes vanilla double chests so halves are never double-counted, and auto-prunes broken/removed chests.

## Why this shape

Canonicalizing double chests to deterministic `(x, y, z)` primary coordinates prevents duplicate item counts in `GET /storage/search`, while providing both `indexPosition` (immediate save) and `indexPositionNoSave` (batched during `WorldScanner` scans) avoids per-block disk flushes.

## Shape

- `resolveCanonical(level, pos)` pairs both halves of a non-`SINGLE` `ChestBlock` in deterministic coordinate order (`BaseChestIndexer.java:39-65`).
- `hasItemHandler(level, pos)` checks `Capabilities.ItemHandler.BLOCK` on loaded chunks (`BaseChestIndexer.java:70-72`).
- `indexPosition` and `indexPositionNoSave` upsert container snapshots into `WorldMemoryStore` or prune stale entries if the `IItemHandler` disappeared (`BaseChestIndexer.java:78-100`), skipping player-context containers classified by `PlayerContextContainerClassifier` (e.g., Lootr chests that open via `useWithoutItem`).

Citations: `src/main/java/dev/aurelia/storage/BaseChestIndexer.java:31-100`

## Connected to

- **owns:** `CanonicalContainer` record and double-chest normalization rules
- **owned-by:** stateless utility shared across storage and scanning subsystems
- **joins:** [WorldMemoryStore](world-memory-store.md), [ContainerInspector](container-inspector.md), [Locomotion and Scanner](../engine/locomotion-and-scanner.md) (`WorldScanner`), [Backpacks and Curios Adapters](../providers-adapters/backpacks-and-curios.md) (reuse item summary helpers)
- **looks-like-but-is-not:** [UnifiedStorageService](unified-storage-service.md) (queries the indexed data across all 4 tiers; `BaseChestIndexer` only writes/prunes `base_chest_map` entries)

## If you change this

- **Hits:** `WorldMemoryStore` chest schema, `WorldScanner`, `ContainerInspector`, `BackpacksAdapter`, `TravelersBackpackAdapter`, and `UnifiedStorageService` search results.
- **Does not hit:** `SafetyGuard` claims or `BrainBridgeServer` HTTP routing.

## Surfaces

| Surface | Role |
|---|---|
| `WorldScanner` | calls `indexPositionNoSave` in batches during `/world/scan` |
| `ContainerInspector` / `ContainerTransferAction` | calls `resolveCanonical` and `indexPosition` after inspections/transfers |

## See

- Source: [BaseChestIndexer.java](../../../src/main/java/dev/aurelia/storage/BaseChestIndexer.java), [PlayerContextContainerClassifier.java](../../../src/main/java/dev/aurelia/storage/PlayerContextContainerClassifier.java)
