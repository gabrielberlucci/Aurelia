# Spec - m06-storage-containers-introspection

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Deliver the 95/5 unified storage and generic container introspection layer on top of `m05-survival-reflexes-combat` per [decisions.md](../../_shared/decisions.md), [subsystems-core.md](../../_shared/subsystems-core.md), [adapters.md](../../_shared/adapters.md), and [api-contract.md](../../_shared/api-contract.md):

- [ ] **Per-World Spatial Memory (`GET/POST /memory/world`)** persists per-world data (base center, named waypoints, Base Chest Map entries, death history, custom spatial notes) cleanly across server restarts.
- [ ] **Base Chest Map** automatically indexes containers (vanilla chests, double chests, barrels, shulker boxes, modded `Capabilities.ItemHandler` chests/drawers/machines) whenever Muse scans, inspects, or transfers items, and prunes stale entries when containers are removed.
- [ ] **Generic Container & Slot Introspection (`POST /container/inspect`)** opens authentic `AbstractContainerMenu` instances (with safe `IItemHandler` fallback for menuless containers), returns slot contents, inferred slot roles (`UPGRADE`, `AUGMENT`, `FUEL`, `OUTPUT`, `INPUT`, `ARMOR`, `GENERAL`), and evaluates real `slot.mayPlace(ItemStack)` probes so Muse can identify and install upgrades into backpacks, chests, furnaces, and modded machines without a dedicated adapter.
- [ ] **`POST /container/transfer`** navigates within reach, checks `SafetyGuard`, deposits/withdraws/installs items safely via `AbstractContainerMenu` or `IItemHandler` (verifying `mayPlace`), updates the Base Chest Map immediately, and closes menus cleanly.
- [ ] **`StorageProvider` & `UpgradeUiProvider`** category interfaces and registries are implemented cleanly for `m07` (`BackpacksAdapter`) and Phase 5 (`StorageNetworkAdapter`, `DraconicEvolutionAdapter`, `MekanismAdapter`).
- [ ] **`GET /storage/search`** performs unified search in canonical priority order (**Inventory -> Integrated Backpacks -> Storage Networks -> Base Chest Map**), and `POST /action/craft` can optionally source missing ingredients through `UnifiedStorageService`.

## 2. In Scope

- **Per-World Spatial Memory (`dev.aurelia.memory`):**
  - Pure-Java `WorldMemoryStore` backed by atomic JSON persistence under the world save directory (`world/data/aurelia_world_memory.json` via `LevelResource.ROOT` -> `data/aurelia_world_memory.json`) so offline unit tests run without booting Minecraft.
  - Structured sections: `base_center`, `waypoints` (CRUD by name), `chests` (keyed by `dimension@x,y,z` with block ID, slot count, last updated epoch, aggregated items), `death_history` (capped ring buffer of recent deaths auto-populated from `m05`), and `notes` (bounded key-value map).
  - `GET /memory/world` (optional `?section=` / `?dimension=` filter) and `POST /memory/world` (upsert/delete waypoints, set `base_center`, upsert/delete notes, prune stale chests).
- **Base Chest Map Indexer (`dev.aurelia.storage.BaseChestIndexer`):**
  - Queries `level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null)` for block entities discovered during `POST /world/scan` (when `containers` are scanned), `POST /container/inspect`, and `POST /container/transfer`.
  - Handles vanilla double chests cleanly without double-counting duplicate halves (canonicalizes double-chest pair coordinates).
  - Automatically prunes tracked chest positions when revisited and found empty of an `IItemHandler` capability.
- **Generic Container & Slot Introspection (`dev.aurelia.storage.ContainerInspector` & `SlotClassifier`):**
  - Pure-Java `SlotClassifier` classifying container slots from Java class/superclass simple names and `mayPlace` behavior (`UpgradeSlot` -> `UPGRADE`, `AugmentSlot` -> `AUGMENT`, `FurnaceFuelSlot` -> `FUEL`, `FurnaceResultSlot`/`ResultSlot` -> `OUTPUT`, `ArmorSlot` -> `ARMOR`, etc.).
  - `POST /container/inspect`: accepts `{x, y, z}` (optional `dimension`, `probe_item` item ID or `probe_inventory_slot` index):
    - Verifies block is loaded and within reach (or navigates within reach if `move_if_needed: true`, default `true` up to configurable distance, or inspects read-only via `IItemHandler` when specified).
    - Opens real `MenuProvider` (`AbstractContainerMenu`) on `SyntheticPlayer` when available so modded slots (`mayPlace`, custom slot subclasses) are inspected authentically, then closes the menu safely in a `finally` block.
    - Returns container title, menu class, slot list (index, item, max stack size, `slot_class`, inferred `role`, and `may_place` boolean when a probe item is provided), and updates the Base Chest Map.
  - `POST /container/transfer`: accepts `{x, y, z}`, `direction` (`deposit` | `withdraw` | `install_upgrade`), `item_id` or `source_slot`, optional `target_slot`, `count` (default full stack / all matching), and optional `side`:
    - Navigates within survival reach, checks `SafetyGuard` (foreign FTB claims hard-denied; rare-item lock checked on deposit/upgrade spend), verifies `slot.mayPlace(stack)` (especially for `install_upgrade` which auto-targets matching `UPGRADE`/`AUGMENT` slots where `mayPlace` returns `true`), executes authentic transfer, refreshes Base Chest Map, and returns exact transferred count and remaining inventory summary.
- **Category Providers & Unified Storage (`dev.aurelia.provider` + `dev.aurelia.storage`):**
  - `StorageProvider` interface (`id()`, `tier()` enum `BACKPACK` | `NETWORK`, `priority()`, `search(SyntheticPlayer, StorageQuery)`, `extract(SyntheticPlayer, String itemId, int count)`, `insert(SyntheticPlayer, ItemStack stack)`).
  - `UpgradeUiProvider` interface (`id()`, `modId()`, `supports(ItemStack or BlockEntity)`, `inspectUi(...)`, `applyUiAction(...)`) — thin hook for proprietary non-slot upgrade interfaces in `m07` and Phase 5.
  - `UnifiedStorageService` powering `GET /storage/search`:
    - Searches in locked priority order: (1) `inventory`, (2) `backpack` (`StorageProvider` tier `BACKPACK`), (3) `network` (`StorageProvider` tier `NETWORK`), (4) `base_chest_map` (`WorldMemoryStore`).
    - Supports query params: `query` (item ID, tag `#namespace:path`, or name substring), `dimension`, `max_distance`, `tiers` (comma-separated filter), and `limit`.
  - Crafting integration: adds optional `pull_from_storage` (`boolean`, default `false`) to `POST /action/craft` so Muse can automatically pull missing ingredients from registered `StorageProvider`s or nearby Base Chest Map containers before crafting (respecting `SafetyGuard`).
- **OpenAPI & Automated Tests:**
  - Update `src/main/resources/openapi/aurelia-openapi.yaml` with `GET /memory/world`, `POST /memory/world`, `GET /storage/search`, `POST /container/inspect`, and `POST /container/transfer`.
  - Offline JUnit 5 tests for `WorldMemoryStore`, `SlotClassifier`, `UnifiedStorageService`, and `BrainBridgeServer` validation/routing for all `m06` routes.

## 3. Out of Scope

- `CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, `WaystonesAdapter`, `TeleportProvider`, `POST /action/teleport`, and `POST /adapters/call` (`m07`).
- Wave 2 `StorageNetworkAdapter` (AE2, RS, Tom's Simple Storage, Integrated Dynamics) and `DraconicEvolutionAdapter` / `MekanismAdapter` — Phase 5.
- Blueprint BOM integration — Phase 4.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/memory/WorldMemoryStore.java` | create | Pure-Java atomic JSON spatial memory store (base center, waypoints, Base Chest Map, death history, notes) |
| `src/main/java/dev/aurelia/provider/StorageProvider.java` | create | Category provider interface for integrated backpacks (`BACKPACK`) and storage networks (`NETWORK`) |
| `src/main/java/dev/aurelia/provider/UpgradeUiProvider.java` | create | Category provider interface for proprietary non-slot upgrade UIs |
| `src/main/java/dev/aurelia/storage/SlotClassifier.java` | create | Pure-Java slot role classifier (`UPGRADE`, `AUGMENT`, `FUEL`, `OUTPUT`, `INPUT`, `ARMOR`, `GENERAL`) |
| `src/main/java/dev/aurelia/storage/BaseChestIndexer.java` | create | `Capabilities.ItemHandler` container indexer and double-chest canonicalizer updating `WorldMemoryStore` |
| `src/main/java/dev/aurelia/storage/ContainerInspector.java` | create | Authentic `AbstractContainerMenu` + `IItemHandler` inspector (`mayPlace` probes) and safe item transfer service |
| `src/main/java/dev/aurelia/storage/UnifiedStorageService.java` | create | 4-tier unified search (`inventory` -> `backpack` -> `network` -> `base_chest_map`) and ingredient sourcing |
| `src/main/java/dev/aurelia/action/ContainerTransferAction.java` | create | Action/execution wrapper for `POST /container/transfer` with reach navigation and `SafetyGuard` |
| `src/main/java/dev/aurelia/action/CraftAction.java` | edit | Add optional `pull_from_storage` ingredient sourcing via `UnifiedStorageService` |
| `src/main/java/dev/aurelia/locomotion/WorldScanner.java` | edit | Hook `BaseChestIndexer` to auto-index scanned `IItemHandler` containers |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Initialize per-world `WorldMemoryStore`, wire `UnifiedStorageService`, `ContainerInspector`, and death history persistence |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add `m06` `WorldOperations` request/result records and callbacks |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Add `GET /memory/world`, `POST /memory/world`, `GET /storage/search`, `POST /container/inspect`, `POST /container/transfer` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Wire `m06` `WorldOperations` callbacks |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document `m06` endpoints and schemas |
| `src/test/java/dev/aurelia/memory/WorldMemoryStoreTest.java` | create | JUnit 5 tests for atomic persistence, waypoints, chest map upsert/prune, and death history |
| `src/test/java/dev/aurelia/storage/SlotClassifierTest.java` | create | JUnit 5 tests for slot class role detection and `mayPlace` filtering |
| `src/test/java/dev/aurelia/storage/UnifiedStorageServiceTest.java` | create | JUnit 5 tests for 4-tier priority search ordering and query matching |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add validation and routing tests for `/memory/world`, `/storage/search`, `/container/inspect`, and `/container/transfer` |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**.
- Contract alignment: implements `GET/POST /memory/world`, `GET /storage/search`, `POST /container/inspect`, and `POST /container/transfer` from [api-contract.md](../../_shared/api-contract.md) and `StorageProvider` / `UpgradeUiProvider` from [adapters.md](../../_shared/adapters.md).
- Server safety: all `m06` classes are strictly server-safe with zero client imports and zero required third-party mods.

## 6. Verification Plan (for `02_deliver`)

1. Run offline unit tests and full build:
   `./gradlew test build`
2. Launch `./gradlew runServer` (Dedicated Server, vanilla):
   - Join Muse (`POST /session/join`), save a waypoint and base center via `POST /memory/world`, restart or reload world memory, and verify persistence via `GET /memory/world`.
   - Place a vanilla Chest, Double Chest, Barrel, and Furnace stocked with items; call `POST /world/scan` (`block_filters: ["containers"]`) and verify `GET /storage/search` finds items across inventory + Base Chest Map in priority order without duplicate double-chest counts.
   - Call `POST /container/inspect` on a Furnace with `probe_item: "minecraft:coal"` -> verify slot 1 is classified `FUEL` with `may_place: true`, slot 2 is `OUTPUT` with `may_place: false`.
   - Call `POST /container/transfer` to deposit and withdraw items from a Chest (and verify `SafetyGuard` blocks transfers inside foreign claims or rare-item transfers without trust).
   - Verify `POST /action/craft` with `pull_from_storage: true` automatically withdraws missing wood/iron from an indexed base chest and completes the recipe.
3. Validate workspace indexes and links:
   `python -I _tools/index.py _shared milestones && python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
