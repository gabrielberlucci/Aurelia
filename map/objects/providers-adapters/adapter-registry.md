---
type: object
title: AdapterRegistry and MuseModAdapter
description: ModList-guarded reflective adapter loader, lifecycle broadcaster, and exception-isolated RPC dispatcher
cluster: providers-adapters
universe: live
status: verified
verified: 2027-01-02 (commit 11abb42 on main)
entity: src/main/java/dev/aurelia/adapter/AdapterRegistry.java
---

# AdapterRegistry and MuseModAdapter

Optional third-party mod adapter loader (`AdapterRegistry`) and plugin contract (`MuseModAdapter`) isolating all optional mod dependencies behind `ModList.get().isLoaded(modId)` and reflective instantiation.

## Why this shape

Loading adapter classes reflectively by FQCN only when `ModList.isLoaded(modId)` returns true guarantees the JVM never tries to resolve missing mod API classes on vanilla or partial modpacks, while wrapping every lifecycle hook, provider registration, and `POST /adapters/call` RPC prevents third-party mod updates from crashing Aurelia.

## Shape

- `AdapterRegistry.registerBuiltins()` registers 11 Wave 1 adapters (`ftbteams`, `ftbchunks`, `curios`, `sophisticatedbackpacks`, `travelersbackpack`, `tombstone`, `corpse`, `waystones`, `ftbquests`, `ftbultimine`, `apotheosis`), 10 Wave 2 adapters (`ae2`, `refinedstorage`, `toms_storage`, `integrateddynamics`, `irons_spellbooks`, `ars_nouveau`, `ironjetpacks`, `mekanism`, `relics`, `draconicevolution`), and 3 Wave 3 decorative chiseling adapters (`chipped`, `rechiseled`, `chisel`) by class-name constants (`24` built-in adapters total).
- `MuseModAdapter` defines lifecycle hooks (`onCompanionJoin`, `onCompanionLeave`, `onRealPlayerJoin`), generic RPC (`call`), and optional capability sub-interfaces: `ChunkClaimProvider`, `CuriosAccessProvider`, `QuestAccessProvider`, `GearMetadataProvider`, `UltimineProvider`, and `ProviderAware` (receiving `ProviderContext`, including `FlightHierarchy`, `SkillTreeRegistry`, `SpellRegistry`, `storageNetworkScanRadius`, `combatSpellMinManaRatio`, `jetpackLandingReserveRatio`, and `requireConfirmationForEndgameUpgrades`).
- `CallResult` wraps RPC `data` in `Collections.unmodifiableMap(new LinkedHashMap<>(data))` so explicit `null` values in wire-contract payloads never throw `NullPointerException`.
- Uses `System.Logger` and a testable `Predicate<String>` constructor so `AdapterRegistryTest` and `AdapterCallDispatchTest` run offline without FML `ModList`.

Citations: `src/main/java/dev/aurelia/adapter/AdapterRegistry.java:30-215`, `src/main/java/dev/aurelia/adapter/MuseModAdapter.java:35-298`

## Connected to

- **owns:** `RegisteredAdapter` map, reflective factories, RPC dispatch & capability lookup (`ChunkClaimProvider`, `CuriosAccessProvider`)
- **owned-by:** [AureliaMod](../core/aurelia-mod.md)
- **joins:** [CompanionSessionManager](../companion/session-manager.md) (`providerContext()` -> `bindProviders`), [FTB Adapters](ftb-adapters.md), [Backpacks and Curios](backpacks-and-curios.md), [Graves and Waystones](graves-and-waystones.md), [Wave 2 Storage and Magic](wave2-storage-and-magic.md), [Wave 2 Tech and Endgame](wave2-tech-and-endgame.md), [Decorative Chiseling Adapters](decorative-chiseling-adapters.md), [BrainBridgeServer](../core/brain-bridge-server.md) (`GET /adapters/list`, `POST /adapters/call`)
- **looks-like-but-is-not:** [Category Providers](category-providers.md) (category registries hold gameplay capabilities; `AdapterRegistry` owns mod presence, lifecycle, and raw RPC)

## If you change this

- **Hits:** Adding any new Wave 2 adapter requires a class-name constant and `register(...)` call in `AdapterRegistry.registerBuiltins()`; changing `ProviderContext` hits `CompanionSessionManager.providerContext()` and every `ProviderAware` adapter.
- **Does not hit:** Vanilla core mechanics when no optional mods are loaded.

## Surfaces

| Surface | Role |
|---|---|
| `GET /adapters/list` & `POST /adapters/call` | inspect loaded adapters and invoke RPC actions |
| `AureliaMod.onServerStarted` | calls `registerBuiltins()` then `bindProviders(sessionManager.providerContext())` |
| `SafetyGuard` / `WorldStateSerializer` / `EquipAction` / `OpportunitySnapshotBuilder` | query `ChunkClaimProvider`, `CuriosAccessProvider`, `QuestAccessProvider`, and `GearMetadataProvider` through `AdapterRegistry` |

## See

- Registry: [AdapterRegistry.java](../../../src/main/java/dev/aurelia/adapter/AdapterRegistry.java)
- Contract: [MuseModAdapter.java](../../../src/main/java/dev/aurelia/adapter/MuseModAdapter.java)
- Tests: [AdapterRegistryTest.java](../../../src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java), [AdapterCallDispatchTest.java](../../../src/test/java/dev/aurelia/adapter/AdapterCallDispatchTest.java)
