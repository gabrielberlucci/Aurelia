---
type: process
title: Adapter Discovery, Provider Wiring, and RPC
description: Reflectively loads ModList-present Wave 1 adapters at server start, binds category providers, and dispatches isolated RPCs
status: verified
verified: 2026-12-26 (commit e23f917 on main)
consumes: [../objects/core/aurelia-mod.md, ../objects/providers-adapters/adapter-registry.md, ../objects/companion/session-manager.md]
produces: [../objects/providers-adapters/category-providers.md, ../objects/storage-memory/unified-storage-service.md]
---

# adapter-discovery-and-rpc

Discovers installed third-party mods safely at server startup, wires their category providers into core services, and dispatches `POST /adapters/call` RPC invocations with exception isolation.

## Input -> Movement -> Output

`AureliaMod.onServerStarted` runs `adapterRegistry.registerBuiltins()` followed by `adapterRegistry.bindProviders(sessionManager.providerContext())`. For each of the 8 built-in adapters, `AdapterRegistry` checks `ModList.get().isLoaded(modId)` first and only reflectively loads the adapter class when present; loaded `ProviderAware` adapters register themselves into `UnifiedStorageService`, `UpgradeUiProvider.Registry`, or `TeleportRegistry`, and bind `WorldMemoryStore`/`ActionRunner`. At runtime, `GET /adapters/list` reports presence/status and `POST /adapters/call` routes actions to the adapter's `call(...)` method on the server thread inside a catch-all guard.

## Why this shape

Avoids `NoClassDefFoundError` when optional mods are absent from a user's pack and keeps third-party mod API breakage isolated to one adapter status entry instead of crashing the JVM or BrainBridge.

## Steps

1. `AureliaMod.onServerStarted` calls `adapterRegistry.registerBuiltins()`, evaluating `ModList.isLoaded` for `ftbteams`, `ftbchunks`, `curios`, `sophisticatedbackpacks`, `travelersbackpack`, `tombstone`, `corpse`, and `waystones` (`src/main/java/dev/aurelia/AureliaMod.java:107`, `src/main/java/dev/aurelia/adapter/AdapterRegistry.java:56-160`).
2. After `CompanionSessionManager` is created, `adapterRegistry.bindProviders(sessionManager.providerContext())` passes `ProviderContext` to every `ProviderAware` adapter (`src/main/java/dev/aurelia/AureliaMod.java:132`, `src/main/java/dev/aurelia/player/CompanionSessionManager.java:226-236`).
3. `BackpacksAdapter` registers into `storageService` + `upgradeUiRegistry`; `TravelersBackpackAdapter` registers into `storageService`; `WaystonesAdapter` registers into `teleportRegistry`; `GraveAdapter`/`CorpseAdapter` bind `worldMemoryStore` and `actionRunner`.
4. Runtime `POST /adapters/call` flows through `BrainBridgeServer` -> `CompanionSessionManager.callAdapter` -> `AdapterRegistry` exception-isolated `MuseModAdapter.call(...)` (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:706-717`, `src/main/java/dev/aurelia/adapter/MuseModAdapter.java:63-70`).

## If you change this

- **Hits:** `AdapterRegistry`, `MuseModAdapter.ProviderContext`, `CompanionSessionManager.providerContext()`, `AdapterRegistryTest`, and `AdapterCallDispatchTest`.
- **Does not hit:** Vanilla core gameplay when the target mod is not loaded.

## Surfaces

| Surface | Role |
|---|---|
| `GET /adapters/list`, `POST /adapters/call` | discovery and generic RPC endpoints |
| `AureliaMod.onServerStarted` | startup registration and provider binding |

## See

- Objects: [AdapterRegistry and MuseModAdapter](../objects/providers-adapters/adapter-registry.md), [Category Providers](../objects/providers-adapters/category-providers.md), [FTB Adapters](../objects/providers-adapters/ftb-adapters.md), [Backpacks and Curios](../objects/providers-adapters/backpacks-and-curios.md), [Graves and Waystones](../objects/providers-adapters/graves-and-waystones.md)
- Source: [AdapterRegistry.java](../../src/main/java/dev/aurelia/adapter/AdapterRegistry.java), [MuseModAdapter.java](../../src/main/java/dev/aurelia/adapter/MuseModAdapter.java)
