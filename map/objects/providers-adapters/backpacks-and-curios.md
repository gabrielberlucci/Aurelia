---
type: object
title: Backpacks and Curios Adapters
description: Curios accessory-slot access plus Sophisticated Backpacks and Traveler's Backpack storage/upgrade providers
cluster: providers-adapters
universe: live
status: verified
verified: 2026-12-27 (commit 1dcffde on main)
entity: src/main/java/dev/aurelia/adapter/backpack/BackpacksAdapter.java
---

# Backpacks and Curios Adapters

Optional Wave 1 accessory and portable-storage adapters: `CuriosAdapter` (`curios`), `BackpacksAdapter` (`sophisticatedbackpacks`), and `TravelersBackpackAdapter` (`travelersbackpack`).

## Why this shape

Exposing Curios slots via `MuseModAdapter.CuriosAccessProvider` lets both backpack adapters discover worn backpacks in Curios slots without duplicating Curios API imports; registering both backpack adapters as `StorageProvider.Tier.BACKPACK` integrates them automatically into `UnifiedStorageService`, overflow pickup, and right-click handoff.

## Shape

- `CuriosAdapter` (`modId = "curios"`): implements `MuseModAdapter.CuriosAccessProvider` (`listCurioSlots`, `equipCurio`, `unequipCurio`) plus `POST /adapters/call` RPC (`CuriosAdapter.java:32-70`).
- `BackpacksAdapter` (`modId = "sophisticatedbackpacks"`): implements `ProviderAware`, `StorageProvider` (`Tier.BACKPACK`, including upgrade-slot exposure for `CompanionInventoryMenu`), and `UpgradeUiProvider` (filter/toggle control on `UpgradeHandler`); registers into `storageService` and `upgradeUiRegistry` (`BackpacksAdapter.java:44-80`).
- `TravelersBackpackAdapter` (`modId = "travelersbackpack"`): implements `ProviderAware` and `StorageProvider` (`Tier.BACKPACK`, `priority = 40`); registers into `storageService` (`TravelersBackpackAdapter.java:30-70`).

Citations: `src/main/java/dev/aurelia/adapter/curios/CuriosAdapter.java:32-70`, `src/main/java/dev/aurelia/adapter/backpack/BackpacksAdapter.java:44-80`, `src/main/java/dev/aurelia/adapter/backpack/TravelersBackpackAdapter.java:30-70`

## Connected to

- **owns:** Curios slot bridge, Sophisticated Backpacks storage/upgrade bridge, Traveler's Backpack storage bridge
- **owned-by:** [AdapterRegistry](adapter-registry.md)
- **joins:** [UnifiedStorageService](../storage-memory/unified-storage-service.md), [ContainerInspector](../storage-memory/container-inspector.md) (via `UpgradeUiProvider`), [BaseChestIndexer](../storage-memory/base-chest-indexer.md), [WorldStateSerializer](../companion/session-manager.md), [EquipAction](../engine/action-runner-and-actions.md)
- **looks-like-but-is-not:** `BackpacksAdapter` vs `TravelersBackpackAdapter` are two distinct mods/classes (do not conflate `sophisticatedbackpacks` with `travelersbackpack`)

## If you change this

- **Hits:** `UnifiedStorageService` (`backpack` tier), `CompanionCoopHandler` (overflow pickup + handoff), `ContainerInspector` (`UpgradeUiProvider`), `EquipAction`, `WorldStateSerializer`, and `POST /adapters/call`.
- **Does not hit:** `SafetyGuard` claims or `TeleportRegistry`.

## Surfaces

| Surface | Role |
|---|---|
| `GET /storage/search` / `POST /action/equip` / `POST /action/unequip` / `GET /world/state` | consume Curios and Backpack providers |
| `POST /adapters/call` (`curios`, `sophisticatedbackpacks`, `travelersbackpack`) | direct adapter RPC |

## See

- Curios: [CuriosAdapter.java](../../../src/main/java/dev/aurelia/adapter/curios/CuriosAdapter.java)
- Sophisticated Backpacks: [BackpacksAdapter.java](../../../src/main/java/dev/aurelia/adapter/backpack/BackpacksAdapter.java)
- Traveler's Backpack: [TravelersBackpackAdapter.java](../../../src/main/java/dev/aurelia/adapter/backpack/TravelersBackpackAdapter.java)
