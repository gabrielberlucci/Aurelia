---
type: object
title: Category Providers and Registries
description: Six live category interfaces/registries (Flight, SkillTree, Spell, Storage, Teleport, UpgradeUi) decoupling engine from mod adapters
cluster: providers-adapters
universe: live
status: verified
verified: 2026-12-28 (commit 4d2cd7a on main)
entity: src/main/java/dev/aurelia/provider/FlightHierarchy.java
---

# Category Providers and Registries

All six category provider contracts and priority-sorted registries in `dev.aurelia.provider` that let core engine controllers consume modded capabilities without depending on any mod API.

## Why this shape

Coding `LocomotionController`, `CombatController`, `UnifiedStorageService`, `TeleportAction`, `ContainerInspector`, and `OpportunitySnapshotBuilder` against small priority-ordered interfaces lets vanilla fallbacks work out of the box while Wave 1 and Wave 2 adapters plug in cleanly at server start.

## Shape

- **Flight (`FlightProvider` + `FlightHierarchy`):** priority order `CreativeFlightProvider (100)` -> `MekanismAdapter` (`mekanism_jetpack`, `78`) -> `JetpackAdapter` (`ironjetpacks`, `75`) -> `ElytraFlightProvider (50)` -> `ScaffoldingFlightProvider (10)`, with per-provider `Throwable` isolation in `selectBest(...)` (`FlightHierarchy.java`).
- **Skill Trees (`SkillTreeProvider` + `SkillTreeRegistry`):** pure-Java testable, priority-sorted, exception-isolated registry feeding `OpportunitySnapshotBuilder.collectUnspentPerks(...)`, joined by `RelicsAdapter` (`priority = 80`) (`SkillTreeRegistry.java`).
- **Spells (`SpellProvider` + `SpellRegistry`):** exception-isolated registry for `CombatController` and `POST /action/cast_spell` (with `mana_by_provider` in `mode: "list"`), joined by `IronsSpellsAdapter` (`priority = 80`) and `ArsNouveauAdapter` (`priority = 70`); returns structured `no_spell_provider` when no magic adapter is loaded (`SpellRegistry.java`).
- **Teleport (`TeleportProvider` + `TeleportRegistry` + `NativeTeleportProvider`):** priority-sorted, exception-isolated registry pre-loaded with `NativeTeleportProvider` (Ender Pearl, Chorus Fruit, warp items) and joined by `DraconicEvolutionAdapter` (`priority = 70`) and `WaystonesAdapter` (`priority = 50`) (`TeleportRegistry.java:21-110`, `CompanionSessionManager.java`).
- **Storage (`StorageProvider`):** registered inside `UnifiedStorageService` with tiers `BACKPACK` (Wave 1 backpacks) and `NETWORK` (`ae2`, `refinedstorage`, `toms_storage`, `integrateddynamics`).
- **Upgrade UI (`UpgradeUiProvider` + `UpgradeUiProvider.Registry`):** registered on `CompanionSessionManager` for proprietary upgrade screens (`DraconicEvolutionAdapter` `priority = 90`, `MekanismAdapter` `priority = 80`, `BackpacksAdapter`).
- **Note:** Vein/area-mining (`MuseModAdapter.UltimineProvider`) lives as an optional adapter capability on `MuseModAdapter` (implemented by `FtbUltimineAdapter` and queried via `AdapterRegistry`) rather than a separate `dev.aurelia.provider` registry.

Citations: `src/main/java/dev/aurelia/provider/FlightHierarchy.java`, `src/main/java/dev/aurelia/provider/SkillTreeRegistry.java`, `src/main/java/dev/aurelia/provider/SpellRegistry.java:21-100`, `src/main/java/dev/aurelia/provider/TeleportRegistry.java:21-110`

## Connected to

- **owns:** `FlightHierarchy` default providers, `NativeTeleportProvider`, `SkillTreeRegistry`, `SpellRegistry`, `TeleportRegistry`, `UpgradeUiProvider.Registry`
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md) (and [UnifiedStorageService](../storage-memory/unified-storage-service.md) for `StorageProvider`)
- **joins:** [Locomotion](../engine/locomotion-and-scanner.md), [Combat](../engine/combat-and-gear.md), [ContainerInspector](../storage-memory/container-inspector.md), [ActionRunner](../engine/action-runner-and-actions.md) (`TeleportAction`), [Backpacks and Curios](backpacks-and-curios.md), [Graves and Waystones](graves-and-waystones.md), [Wave 2 Storage and Magic](wave2-storage-and-magic.md), [Wave 2 Tech and Endgame](wave2-tech-and-endgame.md)
- **looks-like-but-is-not:** [AdapterRegistry](adapter-registry.md) (mod discovery & RPC)

## If you change this

- **Hits:** `CompanionSessionManager` wiring, `ProviderContext`, every implementing adapter, and offline tests (`FlightHierarchyTest`, `SkillTreeRegistryTest`, `SpellRegistryTest`, `TeleportRegistryTest`).
- **Does not hit:** `BrainBridgeServer` auth/long-polling or `IdentityStore`.

## Surfaces

| Surface | Role |
|---|---|
| Engine controllers (`LocomotionController`, `CombatController`, `TeleportAction`, `UnifiedStorageService`, `ContainerInspector`, `OpportunitySnapshotBuilder`) | query/dispatch highest-priority available provider |
| `ProviderAware` mod adapters | register implementations in `registerProviders(ProviderContext)` |

## See

- Flight: [FlightHierarchy.java](../../../src/main/java/dev/aurelia/provider/FlightHierarchy.java), [FlightProvider.java](../../../src/main/java/dev/aurelia/provider/FlightProvider.java), [FlightHierarchyTest.java](../../../src/test/java/dev/aurelia/provider/FlightHierarchyTest.java)
- Skill Trees: [SkillTreeRegistry.java](../../../src/main/java/dev/aurelia/provider/SkillTreeRegistry.java), [SkillTreeProvider.java](../../../src/main/java/dev/aurelia/provider/SkillTreeProvider.java), [SkillTreeRegistryTest.java](../../../src/test/java/dev/aurelia/provider/SkillTreeRegistryTest.java)
- Spells: [SpellRegistry.java](../../../src/main/java/dev/aurelia/provider/SpellRegistry.java), [SpellProvider.java](../../../src/main/java/dev/aurelia/provider/SpellProvider.java), [SpellRegistryTest.java](../../../src/test/java/dev/aurelia/provider/SpellRegistryTest.java)
- Teleport: [TeleportRegistry.java](../../../src/main/java/dev/aurelia/provider/TeleportRegistry.java), [TeleportProvider.java](../../../src/main/java/dev/aurelia/provider/TeleportProvider.java), [NativeTeleportProvider.java](../../../src/main/java/dev/aurelia/provider/NativeTeleportProvider.java), [TeleportRegistryTest.java](../../../src/test/java/dev/aurelia/provider/TeleportRegistryTest.java)
- Storage & Upgrades: [StorageProvider.java](../../../src/main/java/dev/aurelia/provider/StorageProvider.java), [UpgradeUiProvider.java](../../../src/main/java/dev/aurelia/provider/UpgradeUiProvider.java)
