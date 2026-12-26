# Delivery Summary - m06-storage-containers-introspection

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Per-world spatial memory (`GET/POST /memory/world`):** added pure-Java `WorldMemoryStore` with atomic JSON persistence under `<world>/data/aurelia_world_memory.json`, bounded `base_center`, `waypoints`, `chests` (with overlap deduplication for double chests), capped `death_history` (20 entries, newest first, wired to `CompanionSessionManager.onLivingDeath`), `notes`, corrupt-file backup/recovery, and `reload`/`prune_chests` actions.
- **Base Chest Map indexer (`BaseChestIndexer` + `WorldScanner` hook):** indexes NeoForge `Capabilities.ItemHandler.BLOCK` containers (including vanilla chests, double chests, barrels, shulker boxes, furnaces, and modded containers), canonicalizes vanilla double chests into a single 54-slot entry with `secondary_pos`, batches disk flushes per scan, and auto-prunes stale tracked entries when a container is removed.
- **Generic container & slot introspection (`POST /container/inspect`, `POST /container/transfer`):** added pure-Java `SlotClassifier` (`UPGRADE`, `AUGMENT`, `FUEL`, `OUTPUT`, `INPUT`, `ARMOR`, `GENERAL`), `ContainerInspector` (opens authentic `AbstractContainerMenu` instances on `SyntheticPlayer` with `IItemHandler` fallback, closes menus in `finally`, evaluates real `slot.mayPlace(ItemStack)` probes, enforces `SafetyGuard` foreign-claim hard-deny and rare-item locks, and refreshes the Base Chest Map immediately), and `ContainerTransferAction` (executes immediately when within reach or navigates via `ActionRunner`/`LocomotionController`).
- **Provider contracts & 4-tier unified storage (`StorageProvider`, `UpgradeUiProvider`, `UnifiedStorageService`):** added `StorageProvider` (`BACKPACK` / `NETWORK` tiers) and `UpgradeUiProvider` (with exception-isolated `Registry`), wired `GET /storage/search` in locked priority order (`inventory -> backpack -> network -> base_chest_map`) with `#tag`/substring/distance/tier/limit filtering, and extended `CraftAction` (`POST /action/craft`) with `pull_from_storage: true` and storage-aware recipe selection.
- **OpenAPI & tests:** updated `src/main/resources/openapi/aurelia-openapi.yaml` (`0.4.0`) with all `m06` endpoints, schemas, `pull_from_storage`, and `container_transferred`/`container_transfer`, and added offline JUnit 5 suites (`WorldMemoryStoreTest`, `SlotClassifierTest`, `UnifiedStorageServiceTest`, and expanded `BrainBridgeServerTest`).

## Files Created or Changed

- `src/main/java/dev/aurelia/memory/WorldMemoryStore.java` — pure-Java atomic JSON spatial memory store
- `src/main/java/dev/aurelia/provider/StorageProvider.java` — `BACKPACK` / `NETWORK` storage provider interface
- `src/main/java/dev/aurelia/provider/UpgradeUiProvider.java` — proprietary non-slot upgrade UI provider interface and `Registry`
- `src/main/java/dev/aurelia/storage/SlotClassifier.java` — pure-Java slot role classifier
- `src/main/java/dev/aurelia/storage/BaseChestIndexer.java` — `Capabilities.ItemHandler.BLOCK` indexer, double-chest canonicalizer, and stale-entry pruner
- `src/main/java/dev/aurelia/storage/ContainerInspector.java` — `AbstractContainerMenu` + `IItemHandler` inspector (`mayPlace` probes) and safe transfer service
- `src/main/java/dev/aurelia/storage/UnifiedStorageService.java` — 4-tier unified search and ingredient sourcing service
- `src/main/java/dev/aurelia/action/ContainerTransferAction.java` — immediate/navigating wrapper for `POST /container/transfer`
- `src/main/java/dev/aurelia/action/CraftAction.java` — added `pull_from_storage` sourcing and storage-aware recipe selection
- `src/main/java/dev/aurelia/locomotion/WorldScanner.java` — hooked `BaseChestIndexer` for container scanning and stale-chest pruning
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — initialized per-world `WorldMemoryStore`, `UnifiedStorageService`, `UpgradeUiProvider.Registry`, death history persistence, and `m06` operations
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added `m06` request records and `WorldOperations` callbacks (plus `pullFromStorage` on `CraftActionRequest`)
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — added `GET/POST /memory/world`, `GET /storage/search`, `POST /container/inspect`, `POST /container/transfer`, and `pull_from_storage` parsing
- `src/main/java/dev/aurelia/AureliaMod.java` — wired `m06` `WorldOperations` callbacks
- `src/main/resources/openapi/aurelia-openapi.yaml` — documented `m06` endpoints, schemas, and `pull_from_storage` (`0.4.0`)
- `src/test/java/dev/aurelia/memory/WorldMemoryStoreTest.java` — unit tests for persistence, double-chest dedup/prune, death cap, and corrupt-file recovery
- `src/test/java/dev/aurelia/storage/SlotClassifierTest.java` — unit tests for slot role classification
- `src/test/java/dev/aurelia/storage/UnifiedStorageServiceTest.java` — unit tests for 4-tier search ordering, provider isolation, and filters
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — added routing and validation tests for all `m06` routes and `pull_from_storage`

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `.\gradlew.bat test build --no-daemon`: `BUILD SUCCESSFUL in 14s` (`69` tests, `0` failures, `0` errors, `0` skipped)
  - Vanilla Dedicated Server (`runServer`): verified `/memory/world` persistence across reload and full JVM restart, `POST /world/scan` indexing (4 containers, canonical 54-slot double chest), priority search (`inventory -> base_chest_map`), `#minecraft:planks` tag search, Furnace `may_place` introspection (slot 1 `FUEL` `true`, slot 2 `OUTPUT` `false`), deposit/withdraw/output-rejection/upgrade-rejection/`rare_item_protected` gating, stale barrel auto-pruning, `POST /action/craft` with `pull_from_storage: true` crafting `4x minecraft:stick` from chest `oak_planks`, and `death_history` recording.
  - `python -I _tools/index.py _shared milestones && python -I _tools/links.py`: `0` broken links.

## Deviations & Follow-Ups

- Deviations from `spec.md`:
  - `ContainerInspector` keeps `WorldScanner` returning `"stations"` as the category for vanilla furnaces while matching any loaded `Capabilities.ItemHandler.BLOCK` block entity during `block_filters: ["containers"]` scans so furnaces are indexed into the Base Chest Map without breaking `m04` `stations` classification.
  - Added `reload` and `delete_chest` actions to `POST /memory/world` alongside the specified actions to support deterministic disk-reload verification and manual chest cleanup.
  - Fixed `CraftAction.resolveCraftingRecipe` to check unified storage availability when `pull_from_storage: true` so multi-recipe items (like `minecraft:stick`) pick the recipe craftable from stored materials.
- Follow-ups for next milestones:
  - `m07`: implement Wave 1 adapters (`CuriosAdapter`, `BackpacksAdapter` registering `StorageProvider` tier `BACKPACK` and `UpgradeUiProvider`, `GraveAdapter`, `WaystonesAdapter`).
  - Phase 5: implement Wave 2 `StorageNetworkAdapter` (`NETWORK` tier) and proprietary `UpgradeUiProvider` adapters (`DraconicEvolutionAdapter`, `MekanismAdapter`).
