pass

# Verification Check - m06-storage-containers-introspection

## 1. Gradle Test & Build

Command (with `JAVA_HOME=C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot`):

```text
.\gradlew.bat test build --no-daemon
```

Result: `BUILD SUCCESSFUL in 14s` (final rebuild after `CraftAction` storage-aware recipe selection fix; initial build `BUILD SUCCESSFUL in 18s`).

Offline JUnit 5 summary (`build/test-results/test/*.xml`):

- `TOTAL: tests=69 failures=0 errors=0 skipped=0`
- New/expanded suites:
  - `dev.aurelia.memory.WorldMemoryStoreTest`: 3/3 passed (atomic JSON persistence, double-chest overlap dedup/prune, death history ring-buffer cap, corrupt file backup/recovery)
  - `dev.aurelia.storage.SlotClassifierTest`: 3/3 passed (class hierarchy detection for `UPGRADE`, `AUGMENT`, `FUEL`, `OUTPUT`, `ARMOR`, `INPUT`; furnace menu fallback; player inventory remains `GENERAL`)
  - `dev.aurelia.storage.UnifiedStorageServiceTest`: 2/2 passed (4-tier priority order `inventory -> backpack -> network -> base_chest_map`, broken provider isolation, `#tag`/substring/distance/tier/limit filters)
  - `dev.aurelia.bridge.BrainBridgeServerTest`: 14/14 passed (added validation and routing for `/memory/world`, `/storage/search`, `/container/inspect`, `/container/transfer`, `pull_from_storage` on `/action/craft`, and OpenAPI coverage checks)

Pure-Java testability check: `WorldMemoryStore` uses `System.Logger`, `UnifiedStorageService` and `UpgradeUiProvider.Registry` use `java.util.logging.Logger`, and `SlotClassifier` has no logging/Minecraft imports — zero SLF4J added to the test runtime classpath.

## 2. Live Dedicated Server Smoke Test (`./gradlew runServer`, vanilla)

Environment: vanilla NeoForge 21.1.268 (`run/mods/` empty; `ftbteams` and `ftbchunks` adapters cleanly skipped). Temporary localhost RCON was enabled solely for placing/stocking test blocks and triggering `kill Muse`, then `run/server.properties` was restored verbatim from backup.

Checks verified:

- **Per-world spatial memory + reload (`POST/GET /memory/world`):**
  - `set_base_center`, `upsert_waypoint` (`BaseStorage`), and `upsert_note` (`smoke_key`) persisted to `run/world/data/aurelia_world_memory.json`.
  - `POST /memory/world` `{"action":"reload"}` followed by `GET /memory/world` returned exact saved values (`base_center.x=100.5`, `waypoints=1`, `notes={"smoke_key":"persisted_value"}`).
- **Container indexing, double-chest canonicalization, priority search, and tag matching:**
  - Placed vanilla Chest `(102,80,100)` (`oak_planks:16`, `iron_ingot:8`), Double Chest `(98,80,100)+(99,80,100)` (`cobblestone:20+12`, `gold_ingot:5`), Barrel `(100,80,98)` (`spruce_planks:10`), and Furnace `(100,80,102)` (`raw_iron:4`, `coal:3`, `iron_ingot:2`), plus `iron_ingot:3` and `nether_star:1` in Muse's inventory.
  - `POST /world/scan` (`block_filters: ["containers"]`, `radius: 8`): `total_blocks_matched=5`, `indexed_containers=4`, `pruned_containers=0`.
  - Double chest stored as a single canonical entry (`minecraft:overworld@98,80,100`, `slot_count=54`, `secondary_pos={x:99,y:80,z:100}`).
  - `GET /storage/search?query=cobblestone`: `total_count=32`, `match_count=1` (no double-counting).
  - `GET /storage/search?query=iron_ingot`: ordered `["inventory", "base_chest_map", "base_chest_map"]` (`totals_by_tier={inventory:3, backpack:0, network:0, base_chest_map:10}`).
  - `GET /storage/search?query=%23minecraft:planks`: matched `["minecraft:oak_planks", "minecraft:spruce_planks"]`, `total_count=26`.
- **Generic container & slot introspection (`POST /container/inspect`):**
  - Furnace `(100,80,102)` with `probe_item: "minecraft:coal"`: `inspected_via="menu"`, `menu_class="FurnaceMenu"`, slot 0 `INPUT` (`Slot`, `may_place=true`), slot 1 `FUEL` (`FurnaceFuelSlot`, `may_place=true`), slot 2 `OUTPUT` (`FurnaceResultSlot`, `may_place=false`), slot 3 `is_player_inventory=true` / `GENERAL`.
  - Double chest `(98,80,100)`: `container_slot_count=54`, `position={98,80,100}`, `secondary_pos={99,80,100}`.
- **Container transfer & `SafetyGuard` gating (`POST /container/transfer`):**
  - Deposited `2x minecraft:iron_ingot` (`transferred_via="menu"`, `transferred_count=2`) and withdrew `4x minecraft:iron_ingot` (`transferred_count=4`) on single chest; Base Chest Map immediately updated to `6`.
  - Deposit into Furnace slot 2 (`OUTPUT`) rejected cleanly: `code="slot_rejects_item"`.
  - `install_upgrade` on vanilla Furnace rejected cleanly: `code="no_compatible_upgrade_slot"`.
  - Deposit of `minecraft:nether_star` with `/muse trust off` blocked cleanly: `code="rare_item_protected"`, `requires_confirmation=true`, `scope="item:minecraft:nether_star"`.
  - Note: FTB Chunks foreign-claim hard-deny is enforced through `SafetyGuard.evaluateBlock(INTERACT, ...)` in both `ContainerInspector.inspect` and `ContainerInspector.transfer`, and verified offline in `SafetyGuardTest` (FTB Chunks is intentionally absent in vanilla `runServer`).
- **Auto-pruning & crafting with `pull_from_storage: true`:**
  - After removing the Barrel (`setblock 100 80 98 air`), `POST /world/scan` (`block_filters: ["containers"]`) returned `pruned_containers=1` and `GET /storage/search?query=spruce_planks` returned `total_count=0`.
  - With empty inventory, `POST /action/craft` `{"station":"crafting","item_id":"minecraft:stick","count":4,"pull_from_storage":true}` pulled `2x minecraft:oak_planks` from `minecraft:overworld@102,80,100`, crafted `4x minecraft:stick` via `minecraft:stick` (2x2), and decremented the indexed chest to `14x minecraft:oak_planks`.
- **Death history & full JVM restart persistence:**
  - `kill Muse` recorded `{"dimension":"minecraft:overworld","x":100.5,"y":80.0,"z":100.5,"cause":"genericKill"}` in `GET /memory/world?section=death_history`.
  - After graceful `stop` and full `runServer` restart, `GET /memory/world` returned intact `base_center`, `waypoints=1`, `chests=3` (canonical 54-slot double chest, pruned barrel absent), `deaths=1`, and `notes={"smoke_key":"persisted_value"}`.

## 3. Issue Found & Fixed During Verification

- During the first live run, `POST /action/craft` with empty inventory and `pull_from_storage: true` for `minecraft:stick` selected `minecraft:stick_from_bamboo_item` instead of `minecraft:stick` because `CraftAction.resolveCraftingRecipe` only checked inventory availability. Fixed `CraftAction.resolveCraftingRecipe` with `canCraftWithStorage(...)` so recipes whose ingredients exist in `backpack`, `network`, or nearby `base_chest_map` entries are preferred, rebuilt cleanly, and re-verified end-to-end.

## 4. Workspace Index & Link Check

```text
python -I _tools/index.py _shared milestones && python -I _tools/links.py
```

Result: `wrote _shared/_index.md: 7 notes`, `wrote milestones/_index.md: 8 notes`, `48 files, 153 links and inputs checked, 0 broken`.
