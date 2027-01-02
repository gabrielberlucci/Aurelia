---
type: object
title: Wave 2 Tech, Flight, SkillTree, and Endgame Adapters
description: ModList-guarded Iron Jetpacks, Mekanism, Relics, and Draconic Evolution adapters with pure-Java support modules
cluster: providers-adapters
universe: live
status: verified
verified: 2027-01-02 (commit 4ff39a1 on main)
entity: src/main/java/dev/aurelia/adapter/tech/TechAdapterSupport.java
---

# Wave 2 Tech, Flight, SkillTree, and Endgame Adapters

Four `ModList`-guarded, exception-isolated Wave 2 adapters sharing two pure-Java support modules (`JetpackFlightSupport` and `TechAdapterSupport`) to integrate jetpack flight, Mekanism machines/MekaSuit, Relics skill trees, and Draconic Evolution modular grids/dislocators.

## Why this shape

All optional mod API calls stay inside isolated reflective bridges within each adapter class so compilation never breaks on unbundled transitive dependencies (`Cucumber`, `OctoLib`, `BrandonsCore`, `CodeChickenLib`), while pure-Java flight math, side-config normalizers, and 2D grid validators remain unit-tested offline.

## Shape

- **`JetpackAdapter` (`id = "ironjetpacks"`):** registers `FlightProvider` (`priority = 75`, `canHover() = true`), reads/drains FE via `Capabilities.EnergyStorage.ITEM`, enforces `jetpackLandingReserveRatio`. RPC actions: `status`, `set_engine`, `set_hover`.
- **`MekanismAdapter` (`id = "mekanism"`):** compiled against Mekanism 10.7 (`compileOnly`, strictly `ModList`-guarded with zero runtime requirement); registers both `UpgradeUiProvider` (`priority = 80`) and `FlightProvider` (`id = "mekanism_jetpack"`, `priority = 78`, `canHover() = true`). Provides real machine telemetry and controls (`TileComponentConfig`/`ConfigInfo`, `IRedstoneControl`, `TileEntityFactory` auto-sort, `IMekanismChemicalHandler` tank reading & dump, `TileComponentUpgrade` install/remove, `IBlockSecurityUtils` checks, and real `IModuleHelper` MekaSuit toggle). RPC actions: `inspect_machine`, `set_side_config`, `set_machine_mode`, `install_upgrade`, `remove_upgrade`, `inspect_mekasuit`, `configure_mekasuit_module`, `install_module`, `remove_module`.
- **`RelicsAdapter` (`id = "relics"`):** registers `SkillTreeProvider` (`priority = 80`) feeding `OpportunitySnapshotBuilder.collectUnspentPerks(...)`. RPC actions: `status`, `list_relics`, `list_abilities`, `upgrade_ability`, `trigger_active`.
- **`DraconicEvolutionAdapter` (`id = "draconicevolution"`):** registers both `UpgradeUiProvider` (`priority = 90`, validated by `TechAdapterSupport.validateGridPlacement`) and `TeleportProvider` (`priority = 70`, Advanced Dislocator). Gates module mutations via `SafetyGuard` when `requireConfirmationForEndgameUpgrades` is true. RPC actions: `inspect_grid`, `install_module`, `remove_module`, `configure_module`, `list_dislocator_targets`, `teleport_dislocator`.
- **Pure-Java helpers (zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports):**
  - `JetpackFlightSupport`: fuel ratio, landing reserve cutoff, controlled descent, and 20 TPS thrust vector math.
  - `TechAdapterSupport`: Mekanism enum normalizers, Draconic 2D grid placement validator, Relics ability ranker, and RPC param helpers.

## Connected to

- **owned-by:** [AdapterRegistry](adapter-registry.md)
- **joins:** [Category Providers](category-providers.md) (`FlightHierarchy`, `SkillTreeRegistry`, `UpgradeUiProvider.Registry`, `TeleportRegistry`), [SafetyGuard](../engine/safety-guard.md), [CompanionSessionManager](../companion/session-manager.md)
- **looks-like-but-is-not:** [Wave 2 Storage and Magic](wave2-storage-and-magic.md) (`StorageProvider` / `SpellProvider`)

## If you change this

- **Hits:** Changing RPC actions or config thresholds hits `aurelia-openapi.yaml` (`0.9.5`), `AureliaConfig`, and `JetpackFlightSupportTest` / `TechAdapterSupportTest`.
- **Does not hit:** Vanilla core mechanics when none of the 4 optional mods are installed.

## Surfaces

| Surface | Role |
|---|---|
| `GET /adapters/list` & `POST /adapters/call` | inspect status and call Wave 2 tech/flight/endgame RPC actions |
| `FlightHierarchy` | selects `mekanism_jetpack (78)` or `ironjetpacks (75)` above `elytra (50)` |
| `OpportunitySnapshot` | emits `perks:<providerId>:unspent` items from `SkillTreeRegistry` |

## See

- Support: [JetpackFlightSupport.java](../../../src/main/java/dev/aurelia/adapter/flight/JetpackFlightSupport.java), [TechAdapterSupport.java](../../../src/main/java/dev/aurelia/adapter/tech/TechAdapterSupport.java)
- Adapters: [JetpackAdapter.java](../../../src/main/java/dev/aurelia/adapter/flight/JetpackAdapter.java), [MekanismAdapter.java](../../../src/main/java/dev/aurelia/adapter/tech/MekanismAdapter.java), [RelicsAdapter.java](../../../src/main/java/dev/aurelia/adapter/tech/RelicsAdapter.java), [DraconicEvolutionAdapter.java](../../../src/main/java/dev/aurelia/adapter/tech/DraconicEvolutionAdapter.java)
- Tests: [JetpackFlightSupportTest.java](../../../src/test/java/dev/aurelia/adapter/flight/JetpackFlightSupportTest.java), [TechAdapterSupportTest.java](../../../src/test/java/dev/aurelia/adapter/tech/TechAdapterSupportTest.java)
