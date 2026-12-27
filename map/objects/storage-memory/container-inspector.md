---
type: object
title: ContainerInspector and SlotClassifier
description: Generic AbstractContainerMenu + IItemHandler slot introspection (mayPlace probes), role classification, and transfers
cluster: storage-memory
universe: live
status: verified
verified: 2026-12-27 (m21-container-inspect-navigation-resilient-drops)
entity: src/main/java/dev/aurelia/storage/ContainerInspector.java
---

# ContainerInspector and SlotClassifier

Generic mod-agnostic container inspection and transfer engine ("Slot Introspection / `mayPlace`") combining live menu probing (`ContainerInspector`) with pure-Java slot-role heuristics (`SlotClassifier`).

## Why this shape

Opening a block's authentic `AbstractContainerMenu` (falling back to NeoForge `IItemHandler` when menuless) and probing real `slot.mayPlace(ItemStack)` rules handles ~95% of modded machines, furnaces, chests, and upgrade slots without bespoke adapters, while always closing menus in `finally` blocks and refreshing `WorldMemoryStore`.

## Shape

- `ContainerInspector.inspect` (6-arg overload delegating with `eventQueue = null`, plus 7-arg overload taking `@Nullable EventQueue`) validates dimension/loaded chunk/FTB Chunks claim (`SafetyGuard`), resolves canonical double-chest position (`BaseChestIndexer.resolveCanonical`), computes an accessible exposed face and standing spot via pure-Java `ContainerAccessResolver` backed by `LocomotionController.createPathGrid(...)`, and opens menu or `IItemHandler` with `mayPlace` probes and `UpgradeUiProvider.Registry` checks.
- When out of reach or wall-occluded (`move_if_needed=true`, `read_only=false`), `ContainerInspector.inspect` reuses an existing matching `ContainerInspectAction` (`already_navigating: true`, refreshing mutable probe fields) or starts a new idempotent `ContainerInspectAction` that navigates to `stand_pos` and auto-inspects via `inspectInReach(...)` on arrival (emitting `container_inspected` + `action_completed`).
- `ContainerAccessResolver` evaluates all faces of single and double chests (skipping internal shared faces), checks unobstructed `PathGrid` eye-to-face line-of-sight, prefers exposed horizontal/front faces, and feeds both `tryOpenMenuViaBlockInteraction` and `ContainerTransferAction` instead of hardcoded `Direction.UP` / solid centers.
- Enforces `SURVIVAL_REACH = 4.5`, `MAX_MOVE_IF_NEEDED_DISTANCE = 64.0`, and `MAX_TRANSFER_COUNT = 2304`; pairs with `ContainerTransferAction` for `POST /container/transfer` (`deposit`, `withdraw`, `install_upgrade`).
- `SlotClassifier` is pure Java (tested offline by `SlotClassifierTest`) and classifies slot roles (`input`, `fuel`, `output`, `upgrade`, `storage`, etc.) from slot class names, stack limits, and probe results.

Citations: `src/main/java/dev/aurelia/storage/ContainerInspector.java`, `src/main/java/dev/aurelia/storage/ContainerAccessResolver.java`, `src/main/java/dev/aurelia/storage/SlotClassifier.java`, `src/main/java/dev/aurelia/action/ContainerInspectAction.java`

## Connected to

- **owns:** `mayPlace` probe and slot-role classification logic
- **owned-by:** stateless utility invoked by [CompanionSessionManager](../companion/session-manager.md) and `ContainerTransferAction`
- **joins:** [SafetyGuard](../engine/safety-guard.md), [BaseChestIndexer](base-chest-indexer.md), [WorldMemoryStore](world-memory-store.md), [Category Providers](../providers-adapters/category-providers.md) (`UpgradeUiProvider.Registry`), [ActionRunner](../engine/action-runner-and-actions.md)
- **looks-like-but-is-not:** [CompanionInventoryMenu](../companion/coop-and-inventory-ui.md) (UI for real players exchanging items with Muse)

## If you change this

- **Hits:** `CompanionSessionManager.inspectContainer` / `transferContainer`, `ContainerInspectAction`, `ContainerTransferAction`, `ContainerAccessResolver`, `BrainBridgeServer` (`/container/inspect`, `/container/transfer`), `UpgradeUiProvider` adapters (`BackpacksAdapter`), `SlotClassifierTest`, and `ContainerAccessResolverTest`.
- **Does not hit:** `IdentityStore`, `CombatController`, or `SurvivalReflexController`.

## Surfaces

| Surface | Role |
|---|---|
| `POST /container/inspect` | probes slots and returns classified roles + optional `mayPlace` result |
| `POST /container/transfer` | deposits, withdraws, or installs upgrades via `ContainerTransferAction` |

## See

- Inspector: [ContainerInspector.java](../../../src/main/java/dev/aurelia/storage/ContainerInspector.java)
- Classifier: [SlotClassifier.java](../../../src/main/java/dev/aurelia/storage/SlotClassifier.java)
- Access Resolver: [ContainerAccessResolver.java](../../../src/main/java/dev/aurelia/storage/ContainerAccessResolver.java)
- Inspect Action: [ContainerInspectAction.java](../../../src/main/java/dev/aurelia/action/ContainerInspectAction.java)
- Transfer Action: [ContainerTransferAction.java](../../../src/main/java/dev/aurelia/action/ContainerTransferAction.java)
- Tests: [SlotClassifierTest.java](../../../src/test/java/dev/aurelia/storage/SlotClassifierTest.java), [ContainerAccessResolverTest.java](../../../src/test/java/dev/aurelia/storage/ContainerAccessResolverTest.java)
