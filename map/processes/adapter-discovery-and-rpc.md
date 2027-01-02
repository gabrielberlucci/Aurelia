---
type: process
title: Adapter Discovery, Provider Wiring, and RPC
description: Reflectively loads all 24 ModList-present Wave 1, Wave 2 & decorative chiseling adapters at server start, binds category providers, and dispatches isolated RPCs
status: verified
verified: 2027-01-02 (commit 11abb42 on main)
consumes: [../objects/core/aurelia-mod.md, ../objects/providers-adapters/adapter-registry.md, ../objects/companion/session-manager.md]
produces: [../objects/providers-adapters/category-providers.md, ../objects/storage-memory/unified-storage-service.md]
---

# adapter-discovery-and-rpc

Discovers installed third-party mods safely at server startup, wires their category providers into core services, and dispatches `POST /adapters/call` RPC invocations with exception isolation.

## Input -> Movement -> Output

`AureliaMod.onServerStarted` runs `adapterRegistry.registerBuiltins()` followed by `adapterRegistry.bindProviders(sessionManager.providerContext())`. For each of the 24 built-in adapters (11 Wave 1 + 10 Wave 2 + 3 Wave 3 decorative), `AdapterRegistry` checks `ModList.get().isLoaded(modId)` first and only reflectively loads the adapter class when present; loaded `ProviderAware` adapters register themselves into `UnifiedStorageService`, `UpgradeUiProvider.Registry`, `TeleportRegistry`, `SpellRegistry`, `FlightHierarchy`, or `SkillTreeRegistry`, and bind `WorldMemoryStore`/`ActionRunner`/`SafetyGuard`. At runtime, `GET /adapters/list` reports presence/status and `POST /adapters/call` routes actions to the adapter's `call(...)` method on the server thread inside a catch-all guard.

## Why this shape

Avoids `NoClassDefFoundError` when optional mods are absent from a user's pack and keeps third-party mod API breakage isolated to one adapter status entry instead of crashing the JVM or BrainBridge.

## Steps

1. `AureliaMod.onServerStarted` calls `adapterRegistry.registerBuiltins()`, evaluating `ModList.isLoaded` for 11 Wave 1 adapters (`ftbteams`, `ftbchunks`, `curios`, `sophisticatedbackpacks`, `travelersbackpack`, `tombstone`, `corpse`, `waystones`, `ftbquests`, `ftbultimine`, `apotheosis`), 10 Wave 2 adapters (`ae2`, `refinedstorage`, `toms_storage`, `integrateddynamics`, `irons_spellbooks`, `ars_nouveau`, `ironjetpacks`, `mekanism`, `relics`, `draconicevolution`), and 3 Wave 3 decorative chiseling adapters (`chipped`, `rechiseled`, `chisel`) (`src/main/java/dev/aurelia/AureliaMod.java:121`, `src/main/java/dev/aurelia/adapter/AdapterRegistry.java:70-235`).
2. After `CompanionSessionManager` is created, `adapterRegistry.bindProviders(sessionManager.providerContext())` passes `ProviderContext` to every `ProviderAware` adapter (`src/main/java/dev/aurelia/AureliaMod.java:181`, `src/main/java/dev/aurelia/player/CompanionSessionManager.java:696-713`).
3. Wave 1 adapters wire `storageService`, `upgradeUiRegistry`, `teleportRegistry`, `worldMemoryStore`, `actionRunner`, `safetyGuard`, and `UltimineProvider`; Wave 2 adapters wire `NETWORK` storage providers (`ae2`, `refinedstorage`, `toms_storage`, `integrateddynamics`), `SpellRegistry` (`irons_spellbooks`, `ars_nouveau`), `FlightHierarchy` (`mekanism`, `ironjetpacks`), `SkillTreeRegistry` (`relics`), and `UpgradeUiProvider`/`TeleportRegistry` (`mekanism`, `draconicevolution`).
4. Runtime `POST /adapters/call` flows through `BrainBridgeServer` -> `CompanionSessionManager.callAdapter` -> `AdapterRegistry` exception-isolated `MuseModAdapter.call(...)` (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:1888-1900`, `src/main/java/dev/aurelia/adapter/MuseModAdapter.java:70-80`).

## If you change this

- **Hits:** `AdapterRegistry`, `MuseModAdapter.ProviderContext`, `CompanionSessionManager.providerContext()`, `AdapterRegistryTest`, and `AdapterCallDispatchTest`.
- **Does not hit:** Vanilla core gameplay when the target mod is not loaded.

## Surfaces

| Surface | Role |
|---|---|
| `GET /adapters/list`, `POST /adapters/call` | discovery and generic RPC endpoints |
| `AureliaMod.onServerStarted` | startup registration and provider binding |

## See

- Objects: [AdapterRegistry and MuseModAdapter](../objects/providers-adapters/adapter-registry.md), [Category Providers](../objects/providers-adapters/category-providers.md), [FTB Adapters](../objects/providers-adapters/ftb-adapters.md), [Backpacks and Curios](../objects/providers-adapters/backpacks-and-curios.md), [Graves and Waystones](../objects/providers-adapters/graves-and-waystones.md), [Wave 2 Storage and Magic](../objects/providers-adapters/wave2-storage-and-magic.md), [Wave 2 Tech and Endgame](../objects/providers-adapters/wave2-tech-and-endgame.md), [Decorative Chiseling Adapters](../objects/providers-adapters/decorative-chiseling-adapters.md)
- Source: [AdapterRegistry.java](../../src/main/java/dev/aurelia/adapter/AdapterRegistry.java), [MuseModAdapter.java](../../src/main/java/dev/aurelia/adapter/MuseModAdapter.java)
