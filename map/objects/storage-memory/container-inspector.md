---
type: object
title: ContainerInspector and SlotClassifier
description: Generic AbstractContainerMenu + IItemHandler slot introspection (mayPlace probes), role classification, and transfers
cluster: storage-memory
universe: live
status: verified
verified: 2026-12-26 (commit e23f917 on main)
entity: src/main/java/dev/aurelia/storage/ContainerInspector.java
---

# ContainerInspector and SlotClassifier

Generic mod-agnostic container inspection and transfer engine ("Slot Introspection / `mayPlace`") combining live menu probing (`ContainerInspector`) with pure-Java slot-role heuristics (`SlotClassifier`).

## Why this shape

Opening a block's authentic `AbstractContainerMenu` (falling back to NeoForge `IItemHandler` when menuless) and probing real `slot.mayPlace(ItemStack)` rules handles ~95% of modded machines, furnaces, chests, and upgrade slots without bespoke adapters, while always closing menus in `finally` blocks and refreshing `WorldMemoryStore`.

## Shape

- `ContainerInspector.inspect` validates dimension/loaded chunk/FTB Chunks claim (`SafetyGuard`), resolves canonical double-chest position (`BaseChestIndexer.resolveCanonical`), opens menu or `IItemHandler`, runs `mayPlace` probes, and checks `UpgradeUiProvider.Registry` for proprietary upgrade UIs (`ContainerInspector.java:42-110`).
- Enforces `SURVIVAL_REACH = 4.5`, `MAX_MOVE_IF_NEEDED_DISTANCE = 64.0`, and `MAX_TRANSFER_COUNT = 2304` (`ContainerInspector.java:44-47`); pairs with `ContainerTransferAction` for `POST /container/transfer` (`deposit`, `withdraw`, `install_upgrade`).
- `SlotClassifier` is pure Java (tested offline by `SlotClassifierTest`) and classifies slot roles (`input`, `fuel`, `output`, `upgrade`, `storage`, etc.) from slot class names, stack limits, and probe results.

Citations: `src/main/java/dev/aurelia/storage/ContainerInspector.java:42-110`, `src/main/java/dev/aurelia/storage/SlotClassifier.java:1-50`

## Connected to

- **owns:** `mayPlace` probe and slot-role classification logic
- **owned-by:** stateless utility invoked by [CompanionSessionManager](../companion/session-manager.md) and `ContainerTransferAction`
- **joins:** [SafetyGuard](../engine/safety-guard.md), [BaseChestIndexer](base-chest-indexer.md), [WorldMemoryStore](world-memory-store.md), [Category Providers](../providers-adapters/category-providers.md) (`UpgradeUiProvider.Registry`), [ActionRunner](../engine/action-runner-and-actions.md)
- **looks-like-but-is-not:** [CompanionInventoryMenu](../companion/coop-and-inventory-ui.md) (UI for real players exchanging items with Muse)

## If you change this

- **Hits:** `CompanionSessionManager.inspectContainer` / `transferContainer`, `ContainerTransferAction`, `BrainBridgeServer` (`/container/inspect`, `/container/transfer`), `UpgradeUiProvider` adapters (`BackpacksAdapter`), and `SlotClassifierTest`.
- **Does not hit:** `IdentityStore`, `CombatController`, or `SurvivalReflexController`.

## Surfaces

| Surface | Role |
|---|---|
| `POST /container/inspect` | probes slots and returns classified roles + optional `mayPlace` result |
| `POST /container/transfer` | deposits, withdraws, or installs upgrades via `ContainerTransferAction` |

## See

- Inspector: [ContainerInspector.java](../../../src/main/java/dev/aurelia/storage/ContainerInspector.java)
- Classifier: [SlotClassifier.java](../../../src/main/java/dev/aurelia/storage/SlotClassifier.java)
- Transfer Action: [ContainerTransferAction.java](../../../src/main/java/dev/aurelia/action/ContainerTransferAction.java)
- Tests: [SlotClassifierTest.java](../../../src/test/java/dev/aurelia/storage/SlotClassifierTest.java)
