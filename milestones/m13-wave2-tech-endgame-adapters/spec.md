# Spec - m13-wave2-tech-endgame-adapters

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `SkillTreeProvider` and exception-isolated `SkillTreeRegistry` are implemented in `dev.aurelia.provider`, completing all six Category Providers defined in `_shared/adapters.md`, and `OpportunitySnapshotBuilder` surfaces unspent skill-tree/relic perk opportunities in `partner` mode.
- [ ] `MuseModAdapter.ProviderContext` carries `FlightHierarchy`, `SkillTreeRegistry`, and `jetpackLandingReserveRatio` / `requireConfirmationForEndgameUpgrades`, wired from `CompanionSessionManager.providerContext()` and `AureliaMod.onServerStarted()`.
- [ ] `FlightHierarchy.selectBest(...)` isolates per-provider `Throwable` failures so a faulty optional flight adapter never disrupts locomotion or blocks Elytra/Scaffolding fallbacks.
- [ ] Four `ModList`-guarded Wave 2 adapters are registered in `AdapterRegistry.registerBuiltins()`:
  - `ironjetpacks` (`JetpackAdapter`, `FlightProvider` priority `75`) — Iron Jetpacks flight with hover, FE tracking, and landing energy reserve
  - `mekanism` (`MekanismAdapter`, `UpgradeUiProvider` priority `80` + `FlightProvider` priority `78`) — Side Config, machine modes, MekaSuit Modification Table/modules, and MekaSuit/Jetpack flight
  - `relics` (`RelicsAdapter`, `SkillTreeProvider` priority `80`) — Relic ability inspection, XP upgrades, active ability triggering, and unspent-perk opportunity summary
  - `draconicevolution` (`DraconicEvolutionAdapter`, `UpgradeUiProvider` priority `90` + `TeleportProvider` priority `70`) — Modular armor/tool grid inspection & module management + Advanced Dislocator teleportation
- [ ] Pure-Java logic (`SkillTreeRegistry` offline hooks, `JetpackFlightSupport`, `TechAdapterSupport`) has zero Minecraft/NeoForge/SLF4J imports and is verified by offline JUnit 5 tests.
- [ ] Vanilla NeoForge 1.21.1 servers (with none of the 4 optional mods installed) boot cleanly, list all 20 built-in adapters (`16` prior + `4` new) in `GET /adapters/list` with `mod_loaded: false, active: false, error: null`, return `adapter_inactive` on `POST /adapters/call`, and produce `0` Aurelia errors in `run/logs/latest.log`.

## 2. In Scope

### 2.1 Sixth Category Provider (`SkillTreeProvider` & `SkillTreeRegistry`) & Core Wiring

- **`SkillTreeProvider` (`dev.aurelia.provider.SkillTreeProvider`):**
  - Contract methods: `String id()`, `int priority()`, `List<SkillNode> listNodes(SyntheticPlayer player)`, `UnspentPerkSummary summarizeUnspent(SyntheticPlayer player)`, `SkillActionResult upgradeNode(SyntheticPlayer player, String treeId, String nodeId, int levels)`, `SkillActionResult triggerActive(SyntheticPlayer player, String treeId, String nodeId, Map<String, Object> params)`.
  - Records: `SkillNode`, `UnspentPerkSummary`, `SkillActionResult` (pure-Java data types, immutable lists/maps).
- **`SkillTreeRegistry` (`dev.aurelia.provider.SkillTreeRegistry`):**
  - Priority-sorted (`priority` desc, `id` asc), `Throwable`-isolated registry using `java.util.logging.Logger` (pure-Java testable with `registerOfflineForTest(...)` matching `SpellRegistry` and `TeleportRegistry`).
  - Methods: `register`, `isEmpty`, `providers`, `providerIds`, `listAllNodes`, `summarizeAllUnspent`, `upgradeNode`, `triggerActive`.
- **`OpportunitySnapshotBuilder` integration:**
  - Accept `SkillTreeRegistry` (retain backwards-compatible constructor overload).
  - In `collectUnspentPerks(...)`, after checking Corail Tombstone, query `skillTreeRegistry.summarizeAllUnspent(companion)` and emit `IMPACT_PERSONAL_LOW` (`category = "perk"`, `id = "perks:<providerId>:unspent"`) items whenever `upgradeableCount > 0` or `availablePoints > 0`.
- **`FlightHierarchy` hardening:**
  - Wrap `canHover()`, `isAvailable(player)`, and `fuelRatio(player)` inside `FlightHierarchy.selectBest(...)` with per-provider `try/catch (Throwable)` logging via `java.util.logging.Logger`.
- **`MuseModAdapter.ProviderContext` & `AureliaConfig`:**
  - Add `FlightHierarchy flightHierarchy`, `SkillTreeRegistry skillTreeRegistry`, `DoubleSupplier jetpackLandingReserveRatio`, and `BooleanSupplier requireConfirmationForEndgameUpgrades` to `MuseModAdapter.ProviderContext`.
  - Add `[adapters]` config keys in `AureliaConfig`:
    - `jetpackLandingReserveRatio` (default `0.15`, clamped `0.05..0.50`) — minimum energy/fuel ratio reserved for safe jetpack landing.
    - `requireConfirmationForEndgameUpgrades` (default `true`) — routes expensive MekaSuit/Draconic module installs/removals through `SafetyGuard` confirmation unless `/muse trust` is active.

### 2.2 Pure-Java Support Modules (`JetpackFlightSupport` & `TechAdapterSupport`)

- **`JetpackFlightSupport` (`dev.aurelia.adapter.flight.JetpackFlightSupport`, pure Java):**
  - `computeFuelRatio(long stored, long capacity)` clamped `[0.0, 1.0]`.
  - Landing reserve policy: `canTakeOffOrAscend(double fuelRatio, double reserveRatio)`, `requiresControlledDescent(double fuelRatio, double reserveRatio)`.
  - `computeThrustVector(double dx, double dy, double dz, boolean onGround, boolean hoverEnabled, double fuelRatio, double reserveRatio, double verticalSpeed, double horizontalSpeed)` returning deterministic `(vx, vy, vz, consumingFuel, landingDescent)` record for 20 TPS jetpack flight and safe landing.
- **`TechAdapterSupport` (`dev.aurelia.adapter.tech.TechAdapterSupport`, pure Java):**
  - Mekanism enums/validators: canonical normalization for `transmission` (`item`, `fluid`, `chemical`/`gas`, `energy`, `heat`, `pigment`, `slurry`), `side` (`front`, `back`, `left`, `right`, `top`, `bottom`), `mode` (`none`, `input`, `output`, `input_output`, `input_1`, `input_2`, `extra`, `energy`), and `redstone_mode` (`disabled`, `high`, `low`, `pulse`).
  - Draconic Evolution 2D modular grid validator: `validateGridPlacement(int gridW, int gridH, int hostTier, List<PlacedModule> existing, int x, int y, int modW, int modH, int modTier)` validating non-negative bounds, grid dimensions, AABB non-overlap, and `modTier <= hostTier`.
  - Relics ability ranker: `rankUpgradeableAbilities(List<SkillTreeProvider.SkillNode> nodes, int availableXpPoints)` sorting upgradeable abilities by lowest level / cost.
  - Standardized RPC parameter parsing and error/success map helpers.

### 2.3 Wave 2 Tech, Flight & Endgame Adapters

All four adapters use strictly `compileOnly` NeoForge 1.21.1 artifacts where resolvable from Modrinth/Maven plus isolated reflective bridges strictly inside each adapter class (following `m12`'s proven pattern so compilation never fails on missing transitive libraries such as `Cucumber`, `OctoLib`, `BrandonsCore`, or `CodeChickenLib`). Every block interaction enforces `SafetyGuard.evaluateBlock(INTERACT, ...)`, every rare-item spend checks `SafetyGuard.evaluateRareItem(...)`, and expensive endgame module mutations honor `requireConfirmationForEndgameUpgrades` / `/muse trust`.

1. **`JetpackAdapter` (`dev.aurelia.adapter.flight.JetpackAdapter`):**
   - `id = "ironjetpacks"`, `modId = "ironjetpacks"`, `FlightProvider` (`priority = 75`, `FlightHierarchy.PRIORITY_JETPACK_SLOT`), `canHover() = true`.
   - Discovers equipped jetpack in `EquipmentSlot.CHEST` or Curios slots (`AdapterRegistry.listCurioSlots`).
   - Reads stored/capacity FE via `Capabilities.EnergyStorage.ITEM` (or reflective fallback), enforces `jetpackLandingReserveRatio` (controlled slow descent when below reserve, no takeoff below reserve), drains real FE per tick, and resets fall distance during controlled flight/descent.
   - `POST /adapters/call` actions: `status`, `set_engine` (`enabled`), `set_hover` (`enabled`).

2. **`MekanismAdapter` (`dev.aurelia.adapter.tech.MekanismAdapter`):**
   - `id = "mekanism"`, `modId = "mekanism"`.
   - Registers **two** providers in `registerProviders`:
     - `UpgradeUiProvider` (`id = "mekanism"`, `priority = 80`) for MekaSuit armor/Meka-Tool items and Mekanism Modification Station / configurable machine `BlockEntity` targets.
     - `FlightProvider` (`id = "mekanism_jetpack"`, `priority = 78`, `canHover() = true`) supporting Mekanism Hydrogen Jetpack / Armored Jetpack and MekaSuit Bodyarmor (Jetpack Unit / Gravitational Modulating Unit), reading hydrogen/FE fill ratio and enforcing `jetpackLandingReserveRatio`.
   - `POST /adapters/call` actions:
     - `inspect_machine` (`x`, `y`, `z`, optional `dimension`) — side config matrix, auto-eject, redstone control, energy/chemical levels
     - `set_side_config` (`x`, `y`, `z`, `transmission`, `side`, `mode`, optional `auto_eject`, optional `dimension`, optional `confirmation_id`)
     - `set_machine_mode` (`x`, `y`, `z`, optional `redstone_mode`, optional `auto_sort`, optional `dump_mode`, optional `dimension`, optional `confirmation_id`)
     - `inspect_mekasuit` (optional `slot`)
     - `configure_mekasuit_module` (`slot`, `module_id`, optional `enabled`, optional `mode`, optional `confirmation_id`)
     - `install_module` / `remove_module` (`slot`, `module_id` / `inventory_slot`, optional `x`/`y`/`z` Modification Station, optional `confirmation_id`)

3. **`RelicsAdapter` (`dev.aurelia.adapter.tech.RelicsAdapter`):**
   - `id = "relics"`, `modId = "relics"`, `SkillTreeProvider` (`priority = 80`).
   - Registers itself in `context.skillTreeRegistry()`.
   - Inspects equipped Relics across Curios slots (`AdapterRegistry.listCurioSlots`) and inventory/hands, reading relic level/XP/ability points, ability levels/max levels, XP upgrade cost, cooldowns, and active flags.
   - Implements `listNodes`, `summarizeUnspent` (feeding `OpportunitySnapshotBuilder`), `upgradeNode` (spends real XP/points via Relics API), and `triggerActive` (invokes active Relic ability server-side respecting cooldowns).
   - `POST /adapters/call` actions: `status`, `list_relics`, `list_abilities`, `upgrade_ability` (`tree_id`/`relic_id`, `ability_id`, optional `levels`), `trigger_active` (`tree_id`/`relic_id`, `ability_id`).

4. **`DraconicEvolutionAdapter` (`dev.aurelia.adapter.tech.DraconicEvolutionAdapter`):**
   - `id = "draconicevolution"`, `modId = "draconicevolution"`.
   - Registers **two** providers in `registerProviders`:
     - `UpgradeUiProvider` (`id = "draconicevolution"`, `priority = 90`) for modular Wyvern/Draconic/Chaotic gear/tools/capacitors, validating 2D grid bounds/overlap/tier via `TechAdapterSupport.validateGridPlacement(...)` and gating module mutations via `SafetyGuard` when `requireConfirmationForEndgameUpgrades` is true.
     - `TeleportProvider` (`id = "draconicevolution"`, `priority = 70`) for bound Advanced Dislocator carried in inventory or Curios, listing saved targets, checking fuel/charges, and executing authentic server-side teleportation respecting `SafetyGuard`.
   - `POST /adapters/call` actions:
     - `inspect_grid` (optional `slot` / `curio_slot`)
     - `install_module` (`target_slot`, `module_inventory_slot`, `grid_x`, `grid_y`, optional `confirmation_id`)
     - `remove_module` (`target_slot`, `grid_x`, `grid_y`, optional `confirmation_id`)
     - `configure_module` (`target_slot`, `grid_x`, `grid_y`, `property`, `value`)
     - `list_dislocator_targets`
     - `teleport_dislocator` (`destination` / `index`, optional `confirmation_id`)

### 2.4 OpenAPI & System Map

- **OpenAPI (`aurelia-openapi.yaml`):** bump version to `0.9.5` (reserving `1.0.0` for `m14`), documenting `ironjetpacks`, `mekanism`, `relics`, and `draconicevolution` RPC actions on `POST /adapters/call` and `SkillTreeProvider` perk opportunities.
- **Codebase map:** promote `SkillTreeProvider` from `ghost` to `live` in `map/objects/providers-adapters/category-providers.md`, update `adapter-registry.md`, add `map/objects/providers-adapters/wave2-tech-and-endgame.md`, and update `map/effects/CONTEXT.md`.

## 3. Out of Scope

- `POST /vision/capture_player_view` client framebuffer capture, `README.md`, `CONTRIBUTING.md`, `LICENSE`, and OpenAPI `1.0.0` (`m14-player-vision-and-oss-polish`)
- Mekanism multiblock construction blueprints (Fission Reactor / Turbine / SPS building is handled via Lua skills or Blueprint engine, not this adapter)
- Client-side custom overlays for jetpack HUD or Draconic shield bars

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `build.gradle` | edit | Add strictly `compileOnly` Modrinth/Maven NeoForge 1.21.1 coordinates (where resolvable without transitive breakages) for Iron Jetpacks, Mekanism, Relics, Draconic Evolution |
| `src/main/java/dev/aurelia/provider/SkillTreeProvider.java` | create | 6th category provider interface for modded skill/perk trees & active abilities |
| `src/main/java/dev/aurelia/provider/SkillTreeRegistry.java` | create | Pure-Java testable, priority-sorted, exception-isolated `SkillTreeProvider` registry |
| `src/main/java/dev/aurelia/provider/FlightHierarchy.java` | edit | Add per-provider `Throwable` isolation to `selectBest(...)` |
| `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` | edit | Add `FlightHierarchy`, `SkillTreeRegistry`, `jetpackLandingReserveRatio`, and `requireConfirmationForEndgameUpgrades` to `ProviderContext` |
| `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` | edit | Register `ironjetpacks`, `mekanism`, `relics`, `draconicevolution` in `registerBuiltins()` |
| `src/main/java/dev/aurelia/autonomy/OpportunitySnapshotBuilder.java` | edit | Emit `SkillTreeRegistry` unspent perk/ability upgrade opportunities alongside Corail Tombstone |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[adapters]` keys `jetpackLandingReserveRatio` and `requireConfirmationForEndgameUpgrades` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Own `SkillTreeRegistry`, wire into `OpportunitySnapshotBuilder` and `providerContext()` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Pass new `[adapters]` config suppliers into `CompanionSessionManager` |
| `src/main/java/dev/aurelia/adapter/flight/JetpackFlightSupport.java` | create | Pure-Java jetpack fuel ratio, landing reserve policy, and 20 TPS thrust vector math |
| `src/main/java/dev/aurelia/adapter/flight/JetpackAdapter.java` | create | `ModList`-guarded Iron Jetpacks `FlightProvider` (`priority = 75`) + RPC adapter |
| `src/main/java/dev/aurelia/adapter/tech/TechAdapterSupport.java` | create | Pure-Java Mekanism side-config normalizers, Draconic 2D grid validator, and Relics ability ranker |
| `src/main/java/dev/aurelia/adapter/tech/MekanismAdapter.java` | create | `ModList`-guarded Mekanism Side Config, machine modes, MekaSuit `UpgradeUiProvider`, and Jetpack/MekaSuit `FlightProvider` (`priority = 78`) |
| `src/main/java/dev/aurelia/adapter/tech/RelicsAdapter.java` | create | `ModList`-guarded Relics `SkillTreeProvider` (`priority = 80`) + RPC adapter |
| `src/main/java/dev/aurelia/adapter/tech/DraconicEvolutionAdapter.java` | create | `ModList`-guarded Draconic Evolution modular grid `UpgradeUiProvider` (`priority = 90`) + Advanced Dislocator `TeleportProvider` (`priority = 70`) |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Bump to `0.9.5`; document Wave 2 tech/flight/endgame RPC actions |
| `src/test/java/dev/aurelia/provider/SkillTreeRegistryTest.java` | create | Offline JUnit 5 tests for priority order, exception isolation, upgrade, active trigger, and unspent summaries |
| `src/test/java/dev/aurelia/provider/FlightHierarchyTest.java` | edit | Verify exception isolation and priority order with jetpack slot (`75`/`78`) between Creative (`100`) and Elytra (`50`) |
| `src/test/java/dev/aurelia/adapter/flight/JetpackFlightSupportTest.java` | create | Offline JUnit 5 tests for fuel ratio, landing reserve cutoff, controlled descent, and hover thrust |
| `src/test/java/dev/aurelia/adapter/tech/TechAdapterSupportTest.java` | create | Offline JUnit 5 tests for Mekanism side-config validation, Draconic 2D grid bounds/overlap/tier checks, and Relics ability ranking |
| `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` | edit | Verify all 20 built-in adapters (`ironjetpacks`, `mekanism`, `relics`, `draconicevolution` mod-gating & inactive RPCs) |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Update OpenAPI check to `0.9.5` |
| `map/objects/providers-adapters/wave2-tech-and-endgame.md` | create | System-map card for Wave 2 tech, flight, skill-tree, and endgame adapters |
| `map/objects/providers-adapters/adapter-registry.md` | edit | Update built-in adapter inventory (`20` adapters) |
| `map/objects/providers-adapters/category-providers.md` | edit | Promote `SkillTreeProvider` to `live`; document jetpack `FlightProvider` (`75`/`78`), Mekanism/Draconic `UpgradeUiProvider`, and Draconic `TeleportProvider` |
| `map/effects/CONTEXT.md` | edit | Add change-impact entries for `SkillTreeProvider` and Wave 2 tech/endgame adapters |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**. Completes the 6th Category Provider (`SkillTreeProvider`) and the remaining four Wave 2 adapters (`JetpackAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`) exactly as defined in `_shared/adapters.md`, `_shared/subsystems-core.md`, and `_shared/roadmap.md`.
- Additive-only OpenAPI refinement (`0.9.0 -> 0.9.5`): documents the 4 new adapter RPC contracts on `POST /adapters/call` while reserving `1.0.0` for `m14`.

## 6. Verification Plan (for `02_deliver`)

1. Pure-Java & optional-mod isolation checks: confirm `SkillTreeProvider.java`, `SkillTreeRegistry.java`, `JetpackFlightSupport.java`, and `TechAdapterSupport.java` contain zero `net.minecraft.`, `net.neoforged.`, or `org.slf4j.` imports (except `SyntheticPlayer` parameter type in `SkillTreeProvider` matching `SpellProvider`/`TeleportProvider`), and zero non-adapter files import optional mod packages.
2. Offline build & full JUnit 5 suite: `./gradlew.bat test build --no-daemon` (`0` failures).
3. Live vanilla NeoForge 1.21.1 dedicated server verification (`./gradlew.bat runServer --no-daemon`):
   - Verify `GET /health` and `GET /openapi.yaml` report `0.9.5`.
   - Verify `GET /adapters/list` lists all `20` built-in adapters with `ironjetpacks`, `mekanism`, `relics`, and `draconicevolution` cleanly reporting `mod_loaded: false, active: false, error: null`.
   - Verify `POST /adapters/call` for each of the 4 new adapters returns structured `adapter_inactive` with zero exceptions.
   - Verify `0` Aurelia errors in `run/logs/latest.log`.
4. Workspace index & link integrity:
   - `python -I _tools/index.py _shared milestones map/objects/providers-adapters`
   - `python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
