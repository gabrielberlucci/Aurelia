---
type: object
title: Category Providers and Registries
description: Five live category interfaces/registries (Flight, Spell, Storage, Teleport, UpgradeUi) decoupling engine from mod adapters
cluster: providers-adapters
universe: live
status: verified
verified: 2026-12-26 (m12-wave2-storage-magic-adapters)
entity: src/main/java/dev/aurelia/provider/FlightHierarchy.java
---

# Category Providers and Registries

Five live category provider contracts and priority-sorted registries in `dev.aurelia.provider` that let core engine controllers consume modded capabilities without depending on any mod API (`SkillTreeProvider` is `ghost` — not yet implemented).

## Why this shape

Coding `LocomotionController`, `CombatController`, `UnifiedStorageService`, `TeleportAction`, and `ContainerInspector` against small priority-ordered interfaces lets vanilla fallbacks work out of the box while Wave 1 and Wave 2 adapters plug in cleanly at server start.

## Shape

- **Flight (`FlightProvider` + `FlightHierarchy`):** priority order `CreativeFlightProvider (100)` -> future jetpack slot (`75`, `ghost`) -> `ElytraFlightProvider (50)` -> `ScaffoldingFlightProvider (10)` (`FlightHierarchy.java:36-62`).
- **Spells (`SpellProvider` + `SpellRegistry`):** exception-isolated registry for `CombatController` and `POST /action/cast_spell` (with `mana_by_provider` in `mode: "list"`), joined by `IronsSpellsAdapter` (`priority = 80`) and `ArsNouveauAdapter` (`priority = 70`); returns structured `no_spell_provider` when no magic adapter is loaded (`SpellRegistry.java`).
- **Teleport (`TeleportProvider` + `TeleportRegistry` + `NativeTeleportProvider`):** priority-sorted, exception-isolated registry pre-loaded with `NativeTeleportProvider` (Ender Pearl, Chorus Fruit, warp items) and joined by `WaystonesAdapter` (`priority = 50`) (`TeleportRegistry.java:21-110`, `CompanionSessionManager.java:181-182`).
- **Storage (`StorageProvider`):** registered inside `UnifiedStorageService` with tiers `BACKPACK` (Wave 1 backpacks) and `NETWORK` (`ae2`, `refinedstorage`, `toms_storage`, `integrateddynamics`).
- **Upgrade UI (`UpgradeUiProvider` + `UpgradeUiProvider.Registry`):** registered on `CompanionSessionManager` for proprietary upgrade screens (`BackpacksAdapter`).

Citations: `src/main/java/dev/aurelia/provider/FlightHierarchy.java:36-85`, `src/main/java/dev/aurelia/provider/SpellRegistry.java:21-100`, `src/main/java/dev/aurelia/provider/TeleportRegistry.java:21-110`

## Connected to

- **owns:** `FlightHierarchy` default providers, `NativeTeleportProvider`, `SpellRegistry`, `TeleportRegistry`, `UpgradeUiProvider.Registry`
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md) (and [UnifiedStorageService](../storage-memory/unified-storage-service.md) for `StorageProvider`)
- **joins:** [Locomotion](../engine/locomotion-and-scanner.md), [Combat](../engine/combat-and-gear.md), [ContainerInspector](../storage-memory/container-inspector.md), [ActionRunner](../engine/action-runner-and-actions.md) (`TeleportAction`), [Backpacks and Curios](backpacks-and-curios.md), [Graves and Waystones](graves-and-waystones.md)
- **looks-like-but-is-not:** [AdapterRegistry](adapter-registry.md) (mod discovery & RPC) or `SkillTreeProvider` (`ghost`, planned in `_shared/adapters.md` but absent from `src/`)

## If you change this

- **Hits:** `CompanionSessionManager` wiring, `ProviderContext`, every implementing adapter, and offline tests (`FlightHierarchyTest`, `SpellRegistryTest`, `TeleportRegistryTest`).
- **Does not hit:** `BrainBridgeServer` auth/long-polling or `IdentityStore`.

## Surfaces

| Surface | Role |
|---|---|
| Engine controllers (`LocomotionController`, `CombatController`, `TeleportAction`, `UnifiedStorageService`, `ContainerInspector`) | query/dispatch highest-priority available provider |
| `ProviderAware` mod adapters | register implementations in `registerProviders(ProviderContext)` |

## See

- Flight: [FlightHierarchy.java](../../../src/main/java/dev/aurelia/provider/FlightHierarchy.java), [FlightProvider.java](../../../src/main/java/dev/aurelia/provider/FlightProvider.java), [FlightHierarchyTest.java](../../../src/test/java/dev/aurelia/provider/FlightHierarchyTest.java)
- Spells: [SpellRegistry.java](../../../src/main/java/dev/aurelia/provider/SpellRegistry.java), [SpellProvider.java](../../../src/main/java/dev/aurelia/provider/SpellProvider.java), [SpellRegistryTest.java](../../../src/test/java/dev/aurelia/provider/SpellRegistryTest.java)
- Teleport: [TeleportRegistry.java](../../../src/main/java/dev/aurelia/provider/TeleportRegistry.java), [TeleportProvider.java](../../../src/main/java/dev/aurelia/provider/TeleportProvider.java), [NativeTeleportProvider.java](../../../src/main/java/dev/aurelia/provider/NativeTeleportProvider.java), [TeleportRegistryTest.java](../../../src/test/java/dev/aurelia/provider/TeleportRegistryTest.java)
- Storage & Upgrades: [StorageProvider.java](../../../src/main/java/dev/aurelia/provider/StorageProvider.java), [UpgradeUiProvider.java](../../../src/main/java/dev/aurelia/provider/UpgradeUiProvider.java)
