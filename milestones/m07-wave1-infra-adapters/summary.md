# Delivery Summary - m07-wave1-infra-adapters

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Generic adapter RPC (`POST /adapters/call`):** Added `MuseModAdapter#call(...)`, `MuseModAdapter.CuriosAccessProvider`, `MuseModAdapter.ProviderAware` (`ProviderContext`), and `AdapterRegistry#callAdapter(...)` / `callOffline(...)` with `ModList` gating, `adapter_not_found`, `adapter_inactive`, `unsupported_action`, and per-adapter `Throwable` isolation (`adapter_error`).
- **Unified teleportation (`TeleportProvider` + `POST /action/teleport`):** Implemented `TeleportProvider`, priority-ordered/exception-isolated `TeleportRegistry`, `NativeTeleportProvider` (Ender Pearl ballistic throw, Chorus Fruit blink, and generic usable bound warp/recall items), and `TeleportAction` (`mode: "list"` / `"teleport"`).
- **Curios adapter (`CuriosAdapter`, mod ID `curios`):** Implemented `list_slots`, `equip`, `unequip`, `WorldStateSerializer` `curios` summary, `EquipAction` support for `slot: "curio:<slot_id>"`, and cross-adapter backpack discovery.
- **Backpack adapters (`BackpacksAdapter` for `sophisticatedbackpacks` + `TravelersBackpackAdapter` for `travelersbackpack`):** Registered `BACKPACK`-tier `StorageProvider`s into `UnifiedStorageService` scanning Curios, armor chest, offhand, and main inventory; wired overflow pickup in `CompanionCoopHandler`, `GET /world/state` `backpack` summary, vanilla-client-safe `MenuType.GENERIC_9x6` live backpack row in `CompanionInventoryMenu`, and Sophisticated `UpgradeUiProvider` + RPC (`list_backpacks`, `inspect_contents`, `install_upgrade`, `list_upgrades`, `toggle_upgrade`, `set_filter`).
- **Grave & corpse recovery (`GraveAdapter` for `tombstone` + `CorpseAdapter` for `corpse`):** Added Corail Tombstone `list_graves`, `recover_grave` (Enchanted Grave's Key warp or navigation + `BlockEntityPlayerGrave#giveInventory`), Knowledge of Death `list_perks` / `upgrade_perk`, and Corpse `list_graves` / `recover_grave` (navigating to `CorpseEntity` via `DeathManager` / `WorldMemoryStore` and transferring items with backpack overflow).
- **Waystones adapter (`WaystonesAdapter`, mod ID `waystones`):** Implemented `TeleportProvider` (priority `50`) and RPC actions (`list_waystones`, `nearby_waystones`, `activate_nearby`, `teleport`) using `WaystonesAPI` / `PlayerWaystoneManager`, respecting XP requirements and cooldowns.
- **Optional build wiring, OpenAPI & tests:** Added `compileOnly` dependencies in `build.gradle` (Curios Maven, Twelve Iterations Maven, Modrinth Maven), declared all 6 mods `optional` in `neoforge.mods.toml`, documented `POST /adapters/call`, `POST /action/teleport`, `curios`, `backpack`, and `curio:<slot_id>` in `aurelia-openapi.yaml`, and added offline JUnit 5 tests.

## Files Created or Changed

- `src/main/java/dev/aurelia/provider/TeleportProvider.java` — Unified teleport provider interface and records.
- `src/main/java/dev/aurelia/provider/TeleportRegistry.java` — Priority-ordered, exception-isolated pure-Java teleport registry.
- `src/main/java/dev/aurelia/provider/NativeTeleportProvider.java` — Built-in Ender Pearl, Chorus Fruit, and usable warp item provider.
- `src/main/java/dev/aurelia/action/TeleportAction.java` — `POST /action/teleport` executor (`list` and `teleport` modes).
- `src/main/java/dev/aurelia/adapter/curios/CuriosAdapter.java` — `ModList`-guarded Curios adapter and `CuriosAccessProvider`.
- `src/main/java/dev/aurelia/adapter/backpack/BackpacksAdapter.java` — `ModList`-guarded Sophisticated Backpacks `StorageProvider`, `UpgradeUiProvider`, and live `HandlerContainerView`.
- `src/main/java/dev/aurelia/adapter/backpack/TravelersBackpackAdapter.java` — `ModList`-guarded Traveler's Backpack `StorageProvider`.
- `src/main/java/dev/aurelia/adapter/grave/GraveAdapter.java` — `ModList`-guarded Corail Tombstone grave recovery and Knowledge of Death perks adapter.
- `src/main/java/dev/aurelia/adapter/grave/CorpseAdapter.java` — `ModList`-guarded Corpse entity recovery adapter with backpack overflow.
- `src/main/java/dev/aurelia/adapter/waystones/WaystonesAdapter.java` — `ModList`-guarded Waystones `TeleportProvider` adapter.
- `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` — Added `call(...)`, `CuriosAccessProvider`, and `ProviderAware`.
- `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` — Registered all 6 Wave 1 adapters reflectively; added `bindProviders`, `callAdapter`, `callOffline`, and Curios access helpers.
- `src/main/java/dev/aurelia/provider/StorageProvider.java` — Added optional `primaryBackpackView` and `summarizeBackpacks` hooks.
- `src/main/java/dev/aurelia/storage/UnifiedStorageService.java` — Added `hasBackpackProvider`, `insertIntoBackpacks`, `openPrimaryBackpackContainer`, and `summarizeBackpacks`.
- `src/main/java/dev/aurelia/player/CompanionCoopHandler.java` — Added backpack overflow pickup and live backpack menu wiring.
- `src/main/java/dev/aurelia/player/CompanionInventoryMenu.java` — Added vanilla-safe `MenuType.GENERIC_9x6` live backpack row when accessible.
- `src/main/java/dev/aurelia/player/WorldStateSerializer.java` — Added optional `curios` and `backpack` fields with backwards-compatible constructors.
- `src/main/java/dev/aurelia/action/EquipAction.java` — Added `slot: "curio:<slot_id>"` routing via `AdapterRegistry`.
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — Wired `TeleportRegistry`, `ProviderContext`, `callAdapter`, `teleportAction`, and `curios`/`backpack` state snapshots.
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — Added `AdapterCallRequest`, `TeleportActionRequest`, and `WorldOperations` callbacks.
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — Added `POST /adapters/call` and `POST /action/teleport` validation and routing.
- `src/main/java/dev/aurelia/AureliaMod.java` — Bound active adapter providers on server start and wired new `WorldOperations` callbacks.
- `src/main/resources/openapi/aurelia-openapi.yaml` — Documented `POST /adapters/call`, `POST /action/teleport`, `CurioSlotSummary`, `BackpackSummary`, and `curio:<slot_id>`.
- `build.gradle` & `src/main/templates/META-INF/neoforge.mods.toml` — Added optional `compileOnly` dependencies and optional mod metadata entries.
- `src/test/java/dev/aurelia/adapter/AdapterCallDispatchTest.java` — Unit tests for RPC dispatch, mod-gating, and exception isolation.
- `src/test/java/dev/aurelia/provider/TeleportRegistryTest.java` — Unit tests for priority ordering, aggregation, and error isolation.
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — Added validation and routing tests for `/adapters/call` and `/action/teleport`.

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `./gradlew.bat test build`: 18 suites, 77 tests, 0 failures, 0 errors; 0 client imports across server-safe `m07` code.
  - Vanilla dedicated server (0 Wave 1 mods): 0 errors; all 8 adapters reported `mod_loaded: false, active: false, error: null`; `POST /adapters/call` returned `adapter_inactive`; `NativeTeleportProvider` threw an Ender Pearl (consumed and landed across restart) and blinked 49.26 blocks with Chorus Fruit.
  - Modded Pass A (`curios`, `sophisticatedcore`, `sophisticatedbackpacks`, `travelersbackpack`, `balm`, `waystones`, `corpse`): 0 errors, 5/8 active; verified Curios `back` equip, overflow pickup of 8 oak planks into `sophisticatedbackpacks:curio:back:0`, `pull_from_storage` stick crafting (2 planks consumed, 4 sticks crafted), Traveler's Backpack discovery, two-Waystone activation + `waystone_block` warp, and real Corpse death + recovery of all 8 items (`corpse_empty: true`).
  - Modded Pass B (`curios`, `sophisticatedcore`, `sophisticatedbackpacks`, `tombstone`): 0 errors, 3/8 active; verified Corail Tombstone `list_perks` (18 perks), `upgrade_perk` (`tombstone:alchemist` 0 -> 1), real grave death + recovery of 7 emeralds (`has_enchanted_key: true`), Sophisticated `install_upgrade` + `list_upgrades` + `toggle_upgrade` (`enabled: false`) + `set_filter` (`allow_list: true`, items & tags persisted), and `curios.unequip`.
  - Temporary jars removed from `run/mods/` and `run/server.properties` RCON flags restored.

## Deviations & Follow-Ups

- Deviations from `spec.md`: Added `install_upgrade` RPC action on `BackpacksAdapter` so carried/Curios Sophisticated Backpack upgrades can be installed without placing the block (also enabled live verification of `toggle_upgrade` and `set_filter`).
- Split `TravelersBackpackAdapter` and `CorpseAdapter` into sibling classes under `dev.aurelia.adapter.backpack` and `dev.aurelia.adapter.grave` for clean per-mod `ModList` isolation matching the 6 adapter IDs listed in the spec's verification plan.
- Follow-ups for next milestones:
  - Right-click `CompanionInventoryMenu` (`MenuType.GENERIC_9x6`) visual client verification in Singleplayer/Client with a carried backpack.
  - Consider adding a `MenuProvider` / `BackpackBlock` interaction hook in `ContainerInspector` if direct world-placed Sophisticated Backpack inspection/upgrades are needed in addition to carried backpack RPC.
  - Note one deprecated Waystones 21.1.48 API call in `WaystonesAdapter.java` to clean up during maintenance.
  - Proceed to Phase 3 (`m08+`): async modpack indexer, `FtbQuestsAdapter`, `ApotheosisAdapter`, and `OpportunitySnapshot`.
