# Spec - m07-wave1-infra-adapters

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Complete **Phase 2 — Vanilla Engine, Survival & Base Storage** on top of `m06-storage-containers-introspection` per [decisions.md](../../_shared/decisions.md), [subsystems-core.md](../../_shared/subsystems-core.md), [adapters.md](../../_shared/adapters.md), and [api-contract.md](../../_shared/api-contract.md):

- [ ] `POST /adapters/call` dispatches structured adapter actions through `AdapterRegistry` with per-adapter exception isolation and clean errors (`adapter_not_found`, `adapter_inactive`, `unsupported_action`).
- [ ] `TeleportProvider` category interface + `TeleportRegistry` + `POST /action/teleport` support listing destinations and executing warps via native teleport items (Ender Pearl, Chorus Fruit, usable bound warp scrolls / grave keys) and adapter providers (`WaystonesAdapter`).
- [ ] `CuriosAdapter` (`modId = "curios"`) reads/equips/unequips Curios accessory slots (rings, amulets, backpacks, spellbooks, relics), exposes equipped Curios in `GET /world/state` when active, and lets `BackpacksAdapter` detect backpacks worn in Curios slots.
- [ ] `BackpacksAdapter` (`modId = "sophisticatedbackpacks"` and optional `"travelersbackpack"`) integrates carried/Curios backpacks seamlessly as an inventory extension (`StorageProvider` tier `BACKPACK`), supports overflow item pickup and crafting sourcing via `UnifiedStorageService`, exposes carried backpack access in `CompanionInventoryMenu` (safe for unmodded clients), and implements `UpgradeUiProvider` for Sophisticated upgrade filter/toggle configuration via `POST /adapters/call`.
- [ ] `GraveAdapter` (`modId = "tombstone"` for Corail Tombstone and/or `"corpse"` for Corpse) supports recovering Muse's items after death (via Corail Enchanted Grave's Key or walking/flying back to her grave/corpse entity using `WorldMemoryStore` death coordinates) plus Corail Knowledge of Death perk inspection/spending via `POST /adapters/call`.
- [ ] `WaystonesAdapter` (`modId = "waystones"`) implements `TeleportProvider` to discover nearby Waystones, list Muse's known Waystones, and warp via nearby Waystone blocks or Warp Stone/Scroll items respecting XP cost and cooldowns.
- [ ] Dedicated server and vanilla Singleplayer runs remain 100% error-free when none (or only a subset) of Curios, Sophisticated Backpacks, Traveler's Backpack, Corail Tombstone, Corpse, and Waystones are installed.

## 2. In Scope

- **Generic Adapter RPC (`POST /adapters/call`):**
  - Add optional `call(String action, Map<String, Object> params, SyntheticPlayer companion, MinecraftServer server)` method to `MuseModAdapter` (default returning unsupported).
  - Add `AdapterRegistry#callAdapter(...)` with `ModList` gating, active-state checks, and `Throwable` isolation.
  - Expose `POST /adapters/call` (`{adapter_id, action, params}`) in `BrainBridgeServer`.
- **`TeleportProvider` & `POST /action/teleport` (`dev.aurelia.provider` + `dev.aurelia.action`):**
  - `TeleportProvider` interface (`id()`, `priority()`, `listDestinations(SyntheticPlayer)`, `canTeleport(SyntheticPlayer, TeleportRequest)`, `executeTeleport(SyntheticPlayer, TeleportRequest)`).
  - `TeleportRegistry` aggregating providers and destinations.
  - `NativeTeleportProvider`: supports Ender Pearl targeted throw, Chorus Fruit emergency blink, and native `Item.use` on usable teleport items (e.g., bound warp scrolls / grave keys).
  - `POST /action/teleport` (`TeleportAction`): supports `mode: "list"` (returns all destinations across registered providers) and `mode: "teleport"` (`destination_id` or `name`, optional `provider`, optional `target: {x, y, z}` for Ender Pearl).
- **`CuriosAdapter` (`dev.aurelia.adapter.curios.CuriosAdapter`):**
  - Isolated under `ModList.get().isLoaded("curios")`; optional `compileOnly` Curios NeoForge 1.21.1 dependency + optional entry in `neoforge.mods.toml`.
  - Implements a `CuriosInventoryAccess` capability hook on `MuseModAdapter` (queried by `WorldStateSerializer`, `EquipAction`, and `BackpacksAdapter`).
  - Actions via `POST /adapters/call` (`list_slots`, `equip`, `unequip`) and `POST /action/equip` (`slot_type: "curio:<slot_id>"`).
- **`BackpacksAdapter` (`dev.aurelia.adapter.backpack.BackpacksAdapter`):**
  - Isolated under `ModList.get().isLoaded("sophisticatedbackpacks")` (and optional `TravelersBackpackAdapter` under `ModList.get().isLoaded("travelersbackpack")`); optional `compileOnly` / capability-based `Capabilities.ItemHandler.ITEM` integration so item transfers work cleanly without brittle internal class coupling.
  - Registers a `BACKPACK`-tier `StorageProvider` into `UnifiedStorageService` scanning backpacks in Muse's main inventory and Curios slots (via `CuriosAdapter` when active).
  - Integrates overflow pickup in `CompanionCoopHandler` (when Muse's 36 slots are full, picked-up `ItemEntity` stacks route into her carried backpack).
  - Upgrades `CompanionInventoryMenu`: uses vanilla `MenuType.GENERIC_9x6` when a backpack is accessible (or exposes a live backpack access button/row while keeping full compatibility with unmodded clients) so players can exchange items directly with Muse's integrated backpack.
  - Implements `UpgradeUiProvider` for Sophisticated Backpacks/Storage upgrade filter/toggle actions (`list_upgrades`, `toggle_upgrade`, `set_filter`) exposed via `POST /adapters/call`.
- **`GraveAdapter` (`dev.aurelia.adapter.grave.GraveAdapter`):**
  - Isolated under `ModList.get().isLoaded("tombstone")` (Corail Tombstone) and/or `ModList.get().isLoaded("corpse")` (Corpse).
  - Uses `WorldMemoryStore` death coordinates and entity/block scanning to implement `recover_grave`:
    - **Corail Tombstone:** detects Muse's Enchanted Grave's Key in inventory and triggers authentic `Item.use` warp if available, or navigates to her grave block and interacts to reclaim items; supports `list_perks` and `upgrade_perk` for Knowledge of Death via `POST /adapters/call`.
    - **Corpse:** navigates to Muse's Corpse entity and transfers all stored items back into Muse's inventory (+ integrated backpack overflow).
- **`WaystonesAdapter` (`dev.aurelia.adapter.waystones.WaystonesAdapter`):**
  - Isolated under `ModList.get().isLoaded("waystones")`; registers as a `TeleportProvider` inside `TeleportRegistry`.
  - Supports discovering/activating nearby Waystone blocks via `InteractAction`, listing Muse's known Waystones (`listDestinations`), and warping via a nearby Waystone block or carried Warp Stone / Warp Scroll item through `POST /action/teleport` (validating XP level and cooldowns).
- **OpenAPI & Automated Tests:**
  - Update `src/main/resources/openapi/aurelia-openapi.yaml` with `POST /adapters/call` and `POST /action/teleport`.
  - Offline JUnit 5 tests for `AdapterRegistry` RPC dispatch/isolation, `TeleportRegistry` destination aggregation & priority, `UnifiedStorageService` backpack-tier integration, and `BrainBridgeServer` validation/routing for `/adapters/call` and `/action/teleport`.

## 3. Out of Scope

- `FtbQuestsAdapter`, `ApotheosisAdapter`, async modpack indexer, and `OpportunitySnapshot` (Phase 3).
- Wave 2 mega-mod adapters (`StorageNetworkAdapter`, `MekanismAdapter`, `IronsSpellsAdapter`, `ArsNouveauAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter`) (Phase 5).

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/provider/TeleportProvider.java` | create | Category provider interface for unified teleport items and warp networks |
| `src/main/java/dev/aurelia/provider/TeleportRegistry.java` | create | Priority registry and destination aggregator for `TeleportProvider`s |
| `src/main/java/dev/aurelia/provider/NativeTeleportProvider.java` | create | Built-in `TeleportProvider` for Ender Pearls, Chorus Fruit, and usable warp items |
| `src/main/java/dev/aurelia/action/TeleportAction.java` | create | Executes `POST /action/teleport` (`list` and `teleport` modes) |
| `src/main/java/dev/aurelia/adapter/curios/CuriosAdapter.java` | create | `ModList`-guarded Curios slot reader/equipper adapter |
| `src/main/java/dev/aurelia/adapter/backpack/BackpacksAdapter.java` | create | `ModList`-guarded Sophisticated Backpacks / Traveler's Backpack `StorageProvider` + `UpgradeUiProvider` |
| `src/main/java/dev/aurelia/adapter/grave/GraveAdapter.java` | create | `ModList`-guarded Corail Tombstone & Corpse grave recovery + Corail perks adapter |
| `src/main/java/dev/aurelia/adapter/waystones/WaystonesAdapter.java` | create | `ModList`-guarded Waystones `TeleportProvider` adapter |
| `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` | edit | Add optional `call(...)` RPC hook and `CuriosAccessProvider` capability interface |
| `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` | edit | Register Wave 1 adapters reflectively, wire provider registrations on load, and add isolated `callAdapter(...)` |
| `src/main/java/dev/aurelia/player/CompanionInventoryMenu.java` | edit | Expose integrated backpack row/access cleanly when `BackpacksAdapter` detects a carried backpack |
| `src/main/java/dev/aurelia/player/CompanionCoopHandler.java` | edit | Route overflow dropped-item pickups into integrated backpack via `UnifiedStorageService` |
| `src/main/java/dev/aurelia/player/WorldStateSerializer.java` | edit | Include optional `curios` and `backpack` summary fields when corresponding adapters are active |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Wire `TeleportRegistry`, adapter provider hooks, and `POST /adapters/call` / `POST /action/teleport` |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add `m07` `WorldOperations` request/result records and callbacks |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Add `POST /adapters/call` and `POST /action/teleport` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Wire `m07` `WorldOperations` callbacks |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document `POST /adapters/call` and `POST /action/teleport` |
| `build.gradle` & `src/main/templates/META-INF/neoforge.mods.toml` | edit | Add optional `compileOnly` Maven dependencies (Curios, Sophisticated Backpacks/Core, Waystones/Balm, etc.) and optional mod metadata |
| `src/test/java/dev/aurelia/adapter/AdapterCallDispatchTest.java` | create | JUnit 5 tests for `POST /adapters/call` dispatch, mod-gating, and exception isolation |
| `src/test/java/dev/aurelia/provider/TeleportRegistryTest.java` | create | JUnit 5 tests for `TeleportProvider` priority and destination lookup |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add validation and routing tests for `/adapters/call` and `/action/teleport` |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**.
- Contract alignment: implements `POST /adapters/call` and `POST /action/teleport` from [api-contract.md](../../_shared/api-contract.md), plus `TeleportProvider`, `CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, and `WaystonesAdapter` from [adapters.md](../../_shared/adapters.md).
- Mod-absence & dedicated server safety: every Wave 1 adapter is strictly `compileOnly`, optional in `neoforge.mods.toml`, reflectively instantiated behind `ModList.get().isLoaded(...)`, and server-safe (zero client imports).

## 6. Verification Plan (for `02_deliver`)

1. Run offline unit tests and full build:
   `./gradlew test build`
2. Launch `./gradlew runServer` (Dedicated Server, vanilla without Wave 1 mods):
   - Confirm zero missing-class/linkage errors; `GET /adapters/list` cleanly reports `curios`, `sophisticatedbackpacks`, `travelersbackpack`, `tombstone`, `corpse`, and `waystones` as `mod_loaded: false, active: false, error: null`.
   - Call `POST /adapters/call` for an unloaded adapter -> verify clean `adapter_inactive` response.
   - Give Muse an Ender Pearl -> verify `POST /action/teleport` (`mode: "list"` and `mode: "teleport"`) throws/teleports cleanly via `NativeTeleportProvider`.
3. Launch `./gradlew runServer` / `./gradlew runClient` with available Wave 1 1.21.1 NeoForge mods in `run/mods/` (Curios + Sophisticated Backpacks + Waystones + Corpse / Corail Tombstone):
   - Confirm `GET /adapters/list` reports installed adapters active with zero errors.
   - Equip a Sophisticated Backpack in Muse's Curios `back` slot via `CuriosAdapter`, store items inside it, verify `GET /storage/search` returns them under tier `backpack`, verify `POST /action/craft` (`pull_from_storage: true`) can use them, and verify `CompanionInventoryMenu` exposes the backpack cleanly.
   - Discover two Waystones and verify `POST /action/teleport` lists and warps Muse between them via `WaystonesAdapter`.
   - Trigger a death with Corpse or Corail Tombstone installed and verify `GraveAdapter` (`recover_grave`) recovers Muse's items cleanly.
4. Validate workspace indexes and links:
   `python -I _tools/index.py _shared milestones && python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
