pass

# Verification Check - m07-wave1-infra-adapters

## Commands Run & Key Output

### 1. Offline Unit Tests & Build
Command:
`./gradlew.bat test build --console=plain` (with `JAVA_HOME` pointing to Eclipse Adoptium JDK 21.0.13.10002)

Result:
- `BUILD SUCCESSFUL in 19s` (final rebuild after adding `install_upgrade` to `BackpacksAdapter`)
- `TEST_SUMMARY suites=18 tests=77 failures=0 errors=0 skipped=0` (new suites: `AdapterCallDispatchTest`, `TeleportRegistryTest`, plus `validatesAndRoutesM07AdaptersCallAndTeleportEndpoints` in `BrainBridgeServerTest`; existing `UnifiedStorageServiceTest` already covers 4-tier `inventory -> backpack -> network -> base_chest_map` ordering and provider isolation)
- Compile-only note: `WaystonesAdapter.java` references one deprecated Waystones 21.1.48 API method (`-Xlint:deprecation` informational note only; zero errors).

### 2. Server-Safety Check (No Client Imports)
Command:
Scan `src/main/java/dev/aurelia/adapter`, `provider`, `action/TeleportAction.java`, `player/CompanionInventoryMenu.java`, `player/CompanionCoopHandler.java`, `player/WorldStateSerializer.java` for `net.minecraft.client|dev.aurelia.client`.

Result:
- `CLIENT_IMPORT_HITS=0`

### 3. Live Dedicated Server Verification — Vanilla (Zero Wave 1 Mods)
Command:
`./gradlew.bat runServer --console=plain` with empty `run/mods/` (`RUN_MODS_COUNT=0`).

Key outputs:
- `VANILLA_ERRORS=0` (zero `ERROR`, `NoClassDefFoundError`, `ClassNotFoundException`, or `LinkageError` entries in `run/logs/latest.log`).
- `GET /adapters/list`: `active_count: 0, total_count: 8`; all adapters (`ftbteams`, `ftbchunks`, `curios`, `sophisticatedbackpacks`, `travelersbackpack`, `tombstone`, `corpse`, `waystones`) reported `mod_loaded: false, active: false, error: null`.
- `POST /adapters/call` (`curios.list_slots`): `{"ok":false,"code":"adapter_inactive","adapter_id":"curios","action":"list_slots","message":"Adapter 'curios' is not active (mod_loaded=false).","data":{}}`.
- `POST /action/equip` (`slot: "curio:back"`): `{"ok":false,"status":"adapter_inactive","message":"Curios adapter is not active; cannot equip into curio:back."}`.
- `GET /world/state`: `curios: null, backpack: null`.
- `POST /action/teleport` (`mode: "list"`): listed `native:ender_pearl` and `native:chorus_fruit` via `NativeTeleportProvider`.
- `POST /action/teleport` (`native:ender_pearl` toward `(22.5, 120.0, 7.5)`): `code: "teleported", thrown: true, remaining_pearls: 3, yaw: -90.0, pitch: 3.13`. (The thrown pearl authentically landed and teleported Muse across the subsequent Pass A boot to `(82.28, 66.99, 7.84)`!)
- `POST /action/teleport` (`native:chorus_fruit`): `code: "teleported", distance_blinked: 49.26`, relocated Muse to `(6.14, 71.0, 5.04)`.

### 4. Live Dedicated Server Verification — Modded Pass A (Curios, Sophisticated Backpacks/Core, Traveler's Backpack, Waystones/Balm, Corpse)
Staged jars temporarily in `run/mods/`:
- `curios-neoforge-9.6.1+1.21.1.jar`
- `sophisticatedcore-1.21.1-1.5.53.2551.jar`
- `sophisticatedbackpacks-1.21.1-3.26.27.2292.jar`
- `travelersbackpack-neoforge-1.21.1-10.1.43.jar`
- `balm-neoforge-1.21.1-21.0.68.jar`
- `waystones-neoforge-1.21.1-21.1.48.jar`
- `corpse-neoforge-1.21.1-1.1.22.jar`

Key outputs:
- `PASS_A_ERRORS=0`
- `GET /adapters/list`: `active_count: 5, total_count: 8` (`curios`, `sophisticatedbackpacks`, `travelersbackpack`, `corpse`, `waystones` all `mod_loaded: true, active: true, error: null`; `ftbteams`, `ftbchunks`, `tombstone` cleanly skipped).
- `curios.list_slots`: `ok: true, slot_capacities: {"back": 1}`.
- `POST /action/equip` (`sophisticatedbackpacks:backpack`, `slot: "curio:back"`): equipped into `curio:back:0`.
- `sophisticatedbackpacks.list_backpacks`: discovered `curio:back:0` (27 slots, 1 upgrade slot); `GET /world/state` reported `backpack: {"count":1,"used_slots":0,"total_slots":27,"sources":["sophisticatedbackpacks:curio:back:0"]}`.
- Overflow pickup (`CompanionCoopHandler`): filled all 36 main slots with cobblestone and dropped 8 `minecraft:oak_planks`; `GET /storage/search?query=oak_planks&tiers=backpack` returned `total_count: 8` from `sophisticatedbackpacks:curio:back:0`, slot 0.
- Storage-backed crafting: freed 2 slots and ran `POST /action/craft` (`station: "crafting", item_id: "minecraft:stick", count: 4, pull_from_storage: true`); pulled 2 `oak_planks` out of `sophisticatedbackpacks:curio:back:0` (6 remaining) and crafted 4 `minecraft:stick` into inventory.
- `travelersbackpack.list_backpacks`: discovered `travelersbackpack:standard` in `inventory:2` (27 slots).
- `waystones.activate_nearby` + `POST /action/teleport`: activated two placed Waystones, listed both under `provider: "waystones"`, and warped cleanly via `waystone_block` to `(84.5, 67.5, 6.5)`.
- `corpse.list_graves` + `corpse.recover_grave` (`keepInventory false`): after real death (`diamond` count dropped to `0`), recovered all 8 items (`5 diamonds`, `1 iron_sword`, `1 iron_chestplate`, `1 sophisticatedbackpacks:backpack` from Curios) with `corpse_empty: true, status: "recovered"`.

### 5. Live Dedicated Server Verification — Modded Pass B (Curios, Sophisticated Backpacks/Core, Corail Tombstone)
Staged jars temporarily in `run/mods/`:
- `curios-neoforge-9.6.1+1.21.1.jar`
- `sophisticatedcore-1.21.1-1.5.53.2551.jar`
- `sophisticatedbackpacks-1.21.1-3.26.27.2292.jar`
- `tombstone-neoforge-1.21.1-9.5.6.jar`

Key outputs:
- `PASS_B_ERRORS=0`, `PASS_B_FINAL_ERRORS=0`
- `GET /adapters/list`: `active_count: 3, total_count: 8` (`curios`, `sophisticatedbackpacks`, `tombstone` active with `error: null`).
- `tombstone.list_perks` + `upgrade_perk`: listed 18 perks; after `tbknowledge Muse set 100` (`knowledge: 10001, total_points: 100`), upgraded `tombstone:alchemist` from `0` to `1` (`available_points: 99`).
- `tombstone.list_graves` + `recover_grave` (`keepInventory false`): after real death (`emerald` count `0`), `has_enchanted_key: true` and `tombstone_death_handler` + `world_memory` records returned; `recover_grave` restored all 7 emeralds at `(2, 120, 2)` (`status: "recovered"`).
- `sophisticatedbackpacks` upgrade UI RPC:
  - `install_upgrade` (`sophisticatedbackpacks:filter_upgrade`): installed into `curio:back:0` upgrade slot `0`.
  - `list_upgrades`: reported `enabled: true, can_be_disabled: true, filtered: true`.
  - `toggle_upgrade` (`enabled: false`): `enabled: false`.
  - `set_filter` (`allow_list: true, items: ["minecraft:diamond", "minecraft:iron_ingot"], tags: ["#minecraft:planks"]`): persisted and confirmed by subsequent `list_upgrades`.
- `curios.unequip` (`slot_type: "back", slot_index: 0`): returned `code: "unequipped"`, moved `sophisticatedbackpacks:backpack` cleanly back to inventory.
- Temporary note: `POST /container/inspect` on a freshly `setblock`-ed Sophisticated Backpack block matched `upgrade_ui_providers: ["sophisticatedbackpacks"]` and fell back cleanly to `CachedFailedInsertInventoryHandler` (0 slots) because `BackpackBlockEntity` does not implement `MenuProvider` until opened/initialized via block interaction.

### 6. Cleanup & Workspace Index / Link Validation
- `RUN_MODS_REMAINING=0` (all temporary test jars removed from `run/mods/`).
- `RCON_RESTORED=enable-rcon=false | rcon.password=` (restored `run/server.properties`).
- `python -I _tools/index.py _shared milestones && python -I _tools/links.py`: executed cleanly with exit code 0 (see final run output recorded in delivery step).

## Notes for Owner Review
- `CompanionInventoryMenu` uses vanilla `MenuType.GENERIC_9x6` (Row 5 exposing the first 9 live slots of the primary backpack) when `UnifiedStorageService#openPrimaryBackpackContainer` returns a backpack, and `MenuType.GENERIC_9x5` otherwise. Headless dedicated servers do not render client screens, so manual right-click visual check in Singleplayer/Client with a carried backpack is recommended during owner review.
