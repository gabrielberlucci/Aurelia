---
type: object
title: ContainerInspector and SlotClassifier
description: Generic AbstractContainerMenu + IItemHandler slot introspection (mayPlace probes), role classification, and transfers
cluster: storage-memory
universe: live
status: verified
verified: 2027-01-02 (commit 4ff39a1 on main)
entity: src/main/java/dev/aurelia/storage/ContainerInspector.java
---

# ContainerInspector and SlotClassifier

Generic mod-agnostic container inspection and transfer engine ("Slot Introspection / `mayPlace`") combining live menu probing (`ContainerInspector`) with pure-Java slot-role heuristics (`SlotClassifier`).

## Why this shape

Opening a block's authentic `AbstractContainerMenu` (falling back to NeoForge `IItemHandler` when menuless) and probing real `slot.mayPlace(ItemStack)` rules handles ~95% of modded machines, furnaces, chests, and upgrade slots without bespoke adapters, while closing menus in `finally` blocks (except `CraftingMenu`, which stays open and is reused at the same block so manual 3x3 crafting keeps its grid) and refreshing `WorldMemoryStore`.

## Shape

- `ContainerInspector.inspect` (6-arg overload delegating with `eventQueue = null`, plus 7-arg overload taking `@Nullable EventQueue`) validates dimension/loaded chunk/FTB Chunks claim (`SafetyGuard`), resolves canonical double-chest position (`BaseChestIndexer.resolveCanonical`), computes an accessible exposed face and standing spot via pure-Java `ContainerAccessResolver` backed by `LocomotionController.createPathGrid(...)`, and opens menu or `IItemHandler` with `mayPlace` probes and `UpgradeUiProvider.Registry` checks.
- `openCraftingMenuAt(...)` reuses the companion's open `CraftingMenu` when its `ContainerLevelAccess` position matches the target block and `stillValid` holds; both `inspectViaMenu` and `transferViaMenu` skip `openMenu` in that case and keep `CraftingMenu` open after the call (responses add `manual_crafting: true` and `menu_kept_open: true`). Manual 3x3 crafting therefore deposits ingredients into grid slots `1..9` and withdraws the result from `source_slot: 0` across multiple calls; another menu or leaving reach returns leftovers to inventory.
- When out of reach or wall-occluded (`move_if_needed=true`, `read_only=false`), `ContainerInspector.inspect` reuses an existing matching `ContainerInspectAction` (`already_navigating: true`, refreshing mutable probe fields) or starts a new idempotent `ContainerInspectAction` that navigates to `stand_pos` and auto-inspects via `inspectInReach(...)` on arrival (emitting `container_inspected` + `action_completed`).
- `ContainerAccessResolver` evaluates all faces of single and double chests (skipping internal shared faces), checks unobstructed `PathGrid` eye-to-face line-of-sight, prefers exposed horizontal/front faces, and feeds both `tryOpenMenuViaBlockInteraction` and `ContainerTransferAction` instead of hardcoded `Direction.UP` / solid centers.
- Enforces `SURVIVAL_REACH = 4.5`, `MAX_MOVE_IF_NEEDED_DISTANCE = 64.0`, and `MAX_TRANSFER_COUNT = 2304`; pairs with `ContainerTransferAction` and pure-Java `ContainerTransferContract` for lossless `POST /container/transfer` (`deposit`, `withdraw`, `install_upgrade`) with explicit partial/full semantics, and uses `PlayerContextContainerClassifier` to fall back to `useWithoutItem` for player-context containers like Lootr.
- `ContainerInspector` opens authentic menus in strict order when in reach (`!read_only`, same dimension, `side == null`): (1) `MenuProvider` (preserving `CraftingMenu` reuse), (2) safe block interaction (`tryOpenMenuViaBlockInteraction` calling `useWithoutItem` then empty-hand `useItemOn`, with a hardened blocklist of non-menu side-effect `BlockEntity` blocks and explicit Mekanism security denial reporting `access_denied_security`), and (3) `Capabilities.ItemHandler.BLOCK` fallback only for truly menuless/sided/read-only/out-of-reach containers. `BlockInspector.populateContainerData` and `clickMenuButton` share the same interaction-opened menu path.
- `SlotClassifier` is pure Java (tested offline by `SlotClassifierTest`) and classifies slot roles (`UPGRADE`, `AUGMENT`, `FUEL`, `EXTRA`, `ENERGY`, `OUTPUT`, `INPUT`, `ARMOR`, `GENERAL`) using optional mod semantic IDs (AE2 `AEBaseMenu#getSlotSemantic`), wrapped inner slot hierarchies (Mekanism `InventoryContainerSlot#getInventorySlot`), outer slot class names, and vanilla menu fallbacks. `/container/inspect` and Lua `host.container_inspect` emit additive `slot_semantic` and `inner_slot_class` metadata per slot.
- `ContainerInspector.clickMenuButton` serves `POST /container/click_button` (alive companion, reach `<= 4.5`, `SafetyGuard` `BlockOperation.INTERACT`, `button_id` in `0..1024`), snapshots `AbstractContainerMenu` `DataSlot` integers (`readContainerDataSnapshot`) and slot fingerprints before/after `clickMenuButton`, and always closes the menu in `finally`.
- `BlockInspector` + pure-Java `BlockInspectionSupport` serve `POST /world/inspect_block` (loaded blocks within `<= 64` blocks, `BlockState` properties, per-face Energy/Fluid/Item capabilities across `center` + 6 faces, in-reach `DataSlot` snapshot, and opt-in bounded read-only NBT capped at depth 4 / list 16 / keys 32 / string 160 / 8192 bytes).
- `NbtTagSupport` centralizes bounded `Tag` -> plain-Java conversion (shared by block-entity NBT and item components), and `ItemComponentSupport.nonDefaultComponents(stack, registryAccess)` encodes an item's non-default 1.21 data components (`custom_data`, `potion_contents`, `damage`, enchantments, modded charge/storage components) under the same caps. `/container/inspect` slot `item.components`, `/world/state` item `components`, and Lua `host.container_inspect` slot `components` expose them when present.

Citations: `src/main/java/dev/aurelia/storage/ContainerInspector.java`, `src/main/java/dev/aurelia/storage/ContainerAccessResolver.java`, `src/main/java/dev/aurelia/storage/SlotClassifier.java`, `src/main/java/dev/aurelia/storage/NbtTagSupport.java`, `src/main/java/dev/aurelia/storage/ItemComponentSupport.java`, `src/main/java/dev/aurelia/action/ContainerInspectAction.java`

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
| `POST /container/click_button` | clicks standard `AbstractContainerMenu` buttons (`0..1024`) with `DataSlot` snapshots |
| `POST /container/transfer` | deposits, withdraws, or installs upgrades via `ContainerTransferAction` |
| `POST /world/inspect_block` | adapter-free `BlockState`, per-face Energy/Fluid/Item caps, `DataSlot`s, and opt-in bounded NBT |

## See

- Inspector: [ContainerInspector.java](../../../src/main/java/dev/aurelia/storage/ContainerInspector.java)
- Block Inspector: [BlockInspector.java](../../../src/main/java/dev/aurelia/storage/BlockInspector.java)
- Pure-Java Support: [BlockInspectionSupport.java](../../../src/main/java/dev/aurelia/storage/BlockInspectionSupport.java)
- Classifier: [SlotClassifier.java](../../../src/main/java/dev/aurelia/storage/SlotClassifier.java)
- Access Resolver: [ContainerAccessResolver.java](../../../src/main/java/dev/aurelia/storage/ContainerAccessResolver.java)
- Inspect Action: [ContainerInspectAction.java](../../../src/main/java/dev/aurelia/action/ContainerInspectAction.java)
- Transfer Action & Contract: [ContainerTransferAction.java](../../../src/main/java/dev/aurelia/action/ContainerTransferAction.java), [ContainerTransferContract.java](../../../src/main/java/dev/aurelia/storage/ContainerTransferContract.java), [PlayerContextContainerClassifier.java](../../../src/main/java/dev/aurelia/storage/PlayerContextContainerClassifier.java)
- Tests: [SlotClassifierTest.java](../../../src/test/java/dev/aurelia/storage/SlotClassifierTest.java), [ContainerAccessResolverTest.java](../../../src/test/java/dev/aurelia/storage/ContainerAccessResolverTest.java)
