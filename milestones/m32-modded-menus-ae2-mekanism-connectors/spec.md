# Spec - m32-modded-menus-ae2-mekanism-connectors

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Resolve the three Priority 1 modded tech connector breakdowns uncovered in live play against Mekanism 10.7 and Applied Energistics 2 (19.x) on Minecraft 1.21.1 NeoForge:

- [ ] **Authentic menu-first opening for interaction-opened modded blocks (`ContainerInspector`, `BlockInspector`):**
  - When inspecting, transferring, clicking menu buttons, or reading `DataSlot`s on an in-reach block (`!read_only`, same dimension, `side == null`), Aurelia attempts authentic menu opening in strict order:
    1. Standard `MenuProvider` (`BlockState#getMenuProvider` / `BlockEntity instanceof MenuProvider`, preserving existing `CraftingMenu` reuse).
    2. Safe block interaction (`tryOpenMenuViaBlockInteraction`, trying `BlockState#useWithoutItem` and, if no menu opened, `BlockState#useItemOn(ItemStack.EMPTY, ...)`) **before** falling back to `Capabilities.ItemHandler.BLOCK`.
    3. `Capabilities.ItemHandler.BLOCK` fallback only when neither `MenuProvider` nor block interaction opens an `AbstractContainerMenu` (or when `read_only=true`, `side != null`, cross-dimension, or out-of-reach).
  - Non-container interactive blocks with unwanted side effects (beds, signs, comparators, daylight detectors, jukeboxes, bells, pots, campfires, levers, buttons, doors, trapdoors, fence gates, note blocks, TNT, respawn anchors, lecterns, cauldrons, composters, flower pots, cake, redstone ore/lamps) remain strictly excluded from interaction probing.
  - Mekanism's `Metallurgic Infuser` and AE2's `Inscriber` open their authentic server-side `AbstractContainerMenu` (`MekanismTileContainer` / `InscriberMenu`) with `inspected_via: "menu"` and `transferred_via: "menu"`, exposing all machine slots (including Metallurgic Infuser's Extra/Infusion slot and AE2 Inscriber's 4 upgrade card slots).
  - If a Mekanism machine blocks access due to security settings (`PRIVATE` owned by another player), Aurelia reports a clear diagnostic (`access_denied_security` / security metadata) rather than silently pretending the machine is menuless.
- [ ] **Mod-aware semantic slot classification (`SlotClassifier`, `ContainerInspector`, `MinecraftSkillHostBridge`):**
  - Pure-Java `SlotClassifier` supports optional `slotSemanticId` (e.g., AE2 `AEBaseMenu#getSlotSemantic(slot).id()`) and `innerSlotClassHierarchy` (e.g., Mekanism `InventoryContainerSlot#getInventorySlot()`), plus explicit `EXTRA` and `ENERGY` values in `SlotClassifier.SlotRole`.
  - AE2 `RestrictedInputSlot` instances with `SlotSemantics.UPGRADE` classify as `SlotRole.UPGRADE` (fixing `upgrade_slots` in `/container/inspect` and `direction: "install_upgrade"` on AE2 Inscriber and other `UpgradeableMenu` machines) rather than being misclassified as `INPUT`.
  - Mekanism `InventoryContainerSlot` instances classify from their wrapped `IInventorySlot` hierarchy (`InfusionInventorySlot` / `ChemicalConversionSlot` / `ExtraInventorySlot` -> `EXTRA`, `EnergyInventorySlot` -> `ENERGY`, `InputInventorySlot` -> `INPUT`, `OutputInventorySlot` -> `OUTPUT`, `UpgradeInventorySlot` -> `UPGRADE`).
  - `/container/inspect` (and Lua `host.container_inspect`) attach additive optional `slot_semantic` and `inner_slot_class` metadata per slot so Muse can unambiguously target the Extra/Infusion slot vs Input slot on a Metallurgic Infuser.
- [ ] **Typed `Ae2StorageAdapter` rewrite (zero blind reflection):**
  - Uses the existing `compileOnly 'maven.modrinth:ae2:7Ac6mXbf'` dependency (strictly isolated behind `ModList.get().isLoaded("ae2")` in `AdapterRegistry` so zero AE2 classes load when AE2 is absent).
  - `search` and `stats` read `IStorageService#getCachedInventory()` directly via typed `Object2LongMap.Entry<AEKey>` iteration (eliminating the swallowed fastutil `IllegalAccessException` that zeroed all results).
  - `extract` and `insert` pass `grid.getEnergyService()` (typed `IEnergySource`) and `storageService.getInventory()` (typed `MEStorage`) to `StorageHelper.poweredExtraction(...)` and `StorageHelper.poweredInsert(...)` with `IActionSource.ofPlayer(player)` (eliminating the uncaught `IllegalArgumentException: argument type mismatch` crash on `extract`).
  - Anchor discovery supports `IGridConnectedBlockEntity`, `CableBusBlockEntity` / `IInWorldGridNodeHost` (all 6 faces + `null`, discovering cable-mounted ME Terminals), and carried/Curios `WirelessTerminalItem` (`getLinkedGrid(...)`), scans loaded chunk `BlockEntity`s within radius (eliminating the `dx += 2; dz += 2` 75%-skip bug), and deduplicates results per unique `IGrid` instance so items are never double-counted across multiple terminals on the same network.
  - `POST /adapters/call` (`ae2` `extract`) returns honest failure details when extraction fails (e.g., item absent or insufficient AE power) instead of crashing or silently returning `ok: true` with `extracted_count: 0` on error.
- [ ] **Real `MekanismAdapter` machine controls (zero fake-success stubs):**
  - Adds strictly `compileOnly` Mekanism 10.7 dependency (zero runtime requirement; isolated behind `ModList.get().isLoaded("mekanism")`).
  - `inspect_machine` returns real machine state: `side_config` per `TransmissionType` (`auto_eject` + per-`RelativeSide` `DataType` + `supported_modes`), `redstone_mode`, `chemical_tanks` (covering gases/infuse types/pigments/slurries with `chemical_id`, `amount_mb`, `capacity_mb`), `energy` (`stored`, `capacity`), `upgrades` (supported upgrade types, installed count, max count from `TileComponentUpgrade`), and `security` (`mode`, `accessible`).
  - `set_side_config` mutates real `TileComponentConfig` (`ConfigInfo#setDataType` + optional `setEjecting`), validates against supported data types for that transmission, marks dirty, and syncs block updates.
  - `set_machine_mode` mutates real `IRedstoneControl` (`setControlType`), `auto_sort` (when supported), and `dump_chemical` / `dump_mode` (emptying a target chemical/infusion tank or all chemical tanks so Muse can clear leftover redstone/carbon/diamond infusion in a Metallurgic Infuser). Never returns `ok: true` unless at least one requested mutation actually applied.
  - Adds `install_upgrade` and `remove_upgrade` RPC actions on `MekanismAdapter` to transfer Mekanism machine upgrades (`speed`, `energy`, `muffling`, `filter`, `gas`, `anchor`, `stone_generator`) between Muse's inventory and `TileComponentUpgrade`, enforcing survival reach (`<= 4.5`), `SafetyGuard`, upgrade compatibility, max stack caps, and lossless overflow handling.
  - Removes fake-success stub on `configure_mekasuit_module` (applies real `IModuleHelper` / `IModuleContainer` config when supported, or returns explicit `module_api_unavailable`).
- [ ] **OpenAPI, docs, and verification parity:**
  - Keeps `aurelia-openapi.yaml` (matching current `gradle.properties` `mod_version` `1.17.0` so CI `auto-release` handles the SemVer bump cleanly), `_shared/api-contract.md`, `_shared/adapters.md`, `map/` cards, and `README.md` in sync.
  - Deterministic JUnit 5 suite (`.\gradlew.bat test build`) and live in-game verification against real Mekanism Metallurgic Infuser, AE2 Inscriber, and AE2 ME Network pass before closing `m32`.

## 2. In Scope

### A. Core Modded Menu Opening & Slot Semantics (`ContainerInspector`, `SlotClassifier`, `BlockInspector`)

- **Shared safe menu-opening helper (`ContainerInspector`):**
  - Refactor menu acquisition for `inspect(...)`, `transfer(...)`, `clickMenuButton(...)`, and `BlockInspector.populateContainerData(...)` so all four paths share the same safe resolution flow:
    1. If `PlayerContextContainerClassifier` matches (Lootr / Ender Chest): go straight to `tryOpenMenuViaBlockInteraction` (existing behavior preserved).
    2. Otherwise, when in survival reach (`<= 4.5`), same dimension, `!readOnly`, and `side == null`:
       - Try `resolveMenuProvider(level, primaryPos)` first (retaining `CraftingMenu` reuse at the same block).
       - If `provider == null` (or `openMenu` did not open a menu), attempt `tryOpenMenuViaBlockInteraction(...)` **before** falling back to `Capabilities.ItemHandler.BLOCK`.
  - Harden `canTryBlockInteractionMenu(BlockState, BlockEntity)`:
    - Require `be != null` (pure stateless blocks without a `BlockEntity` such as levers, buttons, doors, trapdoors, fence gates, note blocks, TNT, cauldrons, composters, cakes, etc. are already excluded because they have no `BlockEntity`).
    - Keep and expand the `BlockEntity` blocklist to exclude known non-menu interactive `BlockEntity` blocks with unwanted world side effects: `BedBlock`, `SignBlock`, `ComparatorBlock`, `DaylightDetectorBlock`, `JukeboxBlock`, `BellBlock`, `DecoratedPotBlock`, `CampfireBlock`, `LecternBlock`, `ChiseledBookShelfBlock`, `BrushableBlock`, `SculkSensorBlock`, `SculkCatalystBlock`, `TrialSpawnerBlock`, `VaultBlock`, `BannerBlock`, `SkullBlock`, `EndGatewayBlock`, `CommandBlock`, `StructureBlock`, `JigsawBlock`.
    - Inside `tryOpenMenuViaBlockInteraction`:
      - Temporarily clear sneaking (`companion.setShiftKeyDown(false)`), invoke `state.useWithoutItem(level, companion, hit)`.
      - If `companion.containerMenu == companion.inventoryMenu`, also invoke `state.useItemOn(ItemStack.EMPTY, level, companion, InteractionHand.MAIN_HAND, hit)` (with empty-hand guard so Muse's held item is never consumed or used as a wrench/bucket).
      - Return `companion.containerMenu != companion.inventoryMenu`.
  - Keep `IItemHandler` fallback intact for truly menuless containers (e.g., drawers, storage controllers, trash cans), `read_only=true`, `side != null`, cross-dimension, or out-of-reach inspection.
  - When a `Mekanism` block entity denies interaction due to security (`PRIVATE` owned by another player), surface a clear `access_denied_security` error (or `security_blocked: true` detail) instead of misleading `menuless_container_fallback`.

- **Mod-aware `SlotClassifier` & slot metadata:**
  - Extend `SlotClassifier.SlotRole` with `EXTRA` and `ENERGY` (retaining `UPGRADE`, `AUGMENT`, `FUEL`, `OUTPUT`, `INPUT`, `ARMOR`, `GENERAL`).
  - Add pure-Java overload:
    ```java
    public static SlotRole classify(
            List<String> slotClassHierarchy,
            @Nullable String slotSemanticId,
            @Nullable List<String> innerSlotClassHierarchy,
            int slotIndex,
            String menuClassName,
            boolean isPlayerInventory
    )
    ```
  - Classification precedence (skipping player inventory slots except `ArmorSlot`):
    1. `slotSemanticId` (case-insensitive normalized):
       - Contains `"upgrade"` -> `UPGRADE`
       - Contains `"augment"` -> `AUGMENT`
       - Contains `"output"` or `"result"` -> `OUTPUT`
       - Contains `"fuel"` -> `FUEL`
       - Contains `"extra"` or `"infus"` or `"chemical"` -> `EXTRA`
       - Contains `"energy"` or `"battery"` -> `ENERGY`
       - Contains `"input"` or `"plate"` or `"ingredient"` or `"catalyst"` -> `INPUT`
    2. `innerSlotClassHierarchy` (e.g., Mekanism wrapped `IInventorySlot` classes — checked BEFORE outer `Slot` class names so generic wrappers like `InventoryContainerSlot` or `InsertableSlot` defer to the wrapped slot's true role):
       - `"upgrade"` -> `UPGRADE`
       - `"augment"` -> `AUGMENT`
       - `"output"` / `"result"` -> `OUTPUT`
       - `"energy"` / `"battery"` -> `ENERGY`
       - `"infusion"` / `"chemicalconversion"` / `"extra"` -> `EXTRA`
       - `"fuel"` -> `FUEL`
       - `"input"` / `"ingredient"` / `"catalyst"` -> `INPUT`
    3. Existing `slotClassHierarchy` & vanilla `menuClassName` fallback rules (unchanged for backward compatibility).
  - In `ContainerInspector.inspectOpenedMenu(...)` and `transferOpenedMenu(...)`:
    - Resolve optional `slotSemanticId` safely (calling `AEBaseMenu#getSlotSemantic(Slot)` -> `SlotSemantic#id()` when menu class is in `appeng.`, isolated via safe helper/try-catch).
    - Resolve optional `innerSlotClassHierarchy` safely (calling `getInventorySlot()` on Mekanism `InventoryContainerSlot` when slot class is in `mekanism.`, walking its class hierarchy).
    - Emit optional `slot_semantic` and `inner_slot_class` fields in `/container/inspect` slot objects (when non-null), and propagate them into `MinecraftSkillHostBridge.containerInspect(...)` for Lua skills.
  - Ensure `executeMenuDeposit` (`direction: "deposit"`) still permits depositing into `INPUT`, `FUEL`, `EXTRA`, `ENERGY`, and `GENERAL` slots when `mayPlace` accepts the item (while continuing to skip `OUTPUT` slots unless an explicit `target_slot` is requested), and `direction: "install_upgrade"` targets `UPGRADE` / `AUGMENT` slots (now accurately finding AE2 Inscriber's 4 `SlotSemantics.UPGRADE` slots).

### B. Typed `Ae2StorageAdapter` Rewrite

- Replace all reflective `Class.forName` / `getMethod` calls in `Ae2StorageAdapter` with typed AE2 API calls compiled against the existing `compileOnly 'maven.modrinth:ae2:7Ac6mXbf'` dependency (keeping `AdapterRegistry`'s `ModList.get().isLoaded("ae2")` + `Class.forName(AE2_STORAGE_ADAPTER_CLASS)` isolation intact so AE2 is never touched when absent).
- **Grid resolution helper (`resolveGrid(SyntheticPlayer, NetworkAnchor)`):**
  - **Wireless anchor:** Look up the matching `ItemStack` in companion inventory or Curios; if `stack.getItem() instanceof WirelessTerminalItem wt`, call `wt.getLinkedGrid(stack, level, null)` (validating `wt.hasPower(player, ...)` / non-null grid).
  - **In-world block anchor:** Inspect loaded `BlockEntity` at `(x, y, z)`:
    - If `be instanceof IGridConnectedBlockEntity connected`: resolve `connected.getMainNode().getGrid()`.
    - Else if `be instanceof IActionHost host`: resolve `host.getActionableNode()` -> `node.getGrid()`.
    - Else if `be instanceof IInWorldGridNodeHost nodeHost` (covers `CableBusBlockEntity` with ME Terminals/Crafting Terminals/Pattern Access Terminals): check `nodeHost.getGridNode(null)` and then all `Direction.values()`, returning the first non-null active `IGrid`.
- **Full-coverage anchor discovery (no `dx += 2` gaps):**
  - Keep wireless terminal checks (inventory + Curios) and `WorldMemoryStore` remembered terminals.
  - Replace the strided triple-loop with chunk-backed `BlockEntity` iteration across all loaded chunks overlapping `[center - radius, center + radius]` (filtering exact Euclidean/Chebyshev bounds `|dx| <= radius`, `|dz| <= radius`, `|dy| <= 6`), checking `isAe2GridHost(be)` for `IGridConnectedBlockEntity`, `IActionHost`, or `IInWorldGridNodeHost` (including `CableBusBlockEntity`).
- **Grid-level deduplication (`IdentityHashMap` / `Collections.newSetFromMap`):**
  - In `search(...)` and `call("stats")`, track visited `IGrid` instances so multiple nearby terminals/cables/drives belonging to the same ME network are read **once** (picking the highest-ranked anchor for that grid).
- **Accurate `search`, `stats`, `extract`, `insert`:**
  - `readItemsFromGrid(IGrid)`: iterate `grid.getStorageService().getCachedInventory()` (`KeyCounter` -> `Object2LongMap.Entry<AEKey>`), filter `entry.getKey() instanceof AEItemKey itemKey` with `entry.getLongValue() > 0`, convert display name and tags cleanly (zero fastutil reflection!).
  - `extractFromGrid(SyntheticPlayer, IGrid, String itemId, int count)`:
    - Build `AEItemKey.of(item)`.
    - Call `StorageHelper.poweredExtraction(grid.getEnergyService(), grid.getStorageService().getInventory(), key, count, IActionSource.ofPlayer(player))`.
    - Convert extracted count into properly sized `ItemStack` list (splitting stacks > `item.getDefaultMaxStackSize()` cleanly so large extractions >64 never create oversized stacks!).
    - In `call("extract")`: if `extractedCount == 0`, return `CallResult.failure("extract_failed", res.message(), ADAPTER_ID, norm)` (with `StorageNetworkSupport.buildExtractResponse(...)` in `data` or clear failure payload — wait: keep response structure clean and consistent with `StorageNetworkSupport` while clearly setting `ok: false` when 0 items were extracted so Muse never mistakes a failed extract for success!).
  - `insertIntoGrid(SyntheticPlayer, IGrid, ItemStack)`:
    - Build `AEItemKey.of(stack)`.
    - Call `StorageHelper.poweredInsert(grid.getEnergyService(), grid.getStorageService().getInventory(), key, stack.getCount(), IActionSource.ofPlayer(player))`.
- Keep pure-Java anchor ranking, grid-deduplication support helpers, and query filtering in `StorageNetworkSupport` with offline JUnit coverage.

### C. Real `MekanismAdapter` Implementation

- Add strictly `compileOnly` Mekanism 10.7 artifact in `build.gradle` (Modrinth Maven — already declared in `build.gradle` — or ModMaven `https://modmaven.dev/` for `mekanism:Mekanism:1.21.1-10.7.*` `:api`/main jar, pinned to exact 1.21.1-10.7 version, strictly `compileOnly` with zero runtime dependency).
- Keep `MekanismFlightProvider` working seamlessly (and upgrade its chemical/strict-energy reads where appropriate without breaking `JetpackFlightSupport` offline tests).
- Replace all machine stubs in `MekanismAdapter` with real Mekanism 10.7 calls:
  - **`inspect_machine`:**
    - Validates coordinates, dimension, loaded chunk, and `SafetyGuard` (`BlockOperation.INTERACT`).
    - Reads real `ISideConfiguration#getConfig()` (`TileComponentConfig`): for every supported `TransmissionType` (`ITEM`, `FLUID`, `CHEMICAL`, `ENERGY`, `HEAT`), returns `auto_eject` (`ConfigInfo#isEjecting()`), `sides` map (`RelativeSide` -> `DataType` wire name), and `supported_modes` (`ConfigInfo#getSupportedDataTypes()`).
    - Reads real `IRedstoneControl#getControlType()` (`redstone_mode`).
    - Reads real chemical/infusion tanks via Mekanism's `IChemicalHandler` / `IMekanismChemicalHandler` (`getChemicalTanks(null)`): returns `chemical_tanks` list (`tank`, `chemical_id`, `amount_mb`, `capacity_mb`).
    - Reads real energy via `Capabilities.EnergyStorage.BLOCK` and/or Mekanism `IStrictEnergyHandler` (`energy`: `stored`, `capacity`, `unit`).
    - Reads real `IUpgradeTile#getComponent()` (`TileComponentUpgrade`): returns `upgrades` (`supported`: list of upgrade names, `installed`: map of upgrade name -> count, `max`: map of upgrade name -> max count).
    - Reads real `ISecurityTile` / `ISecurityUtils` when present (`security`: `mode`, `owner_uuid`, `accessible`).
  - **`set_side_config`:**
    - Enforces survival reach (`<= 4.5`) and `SafetyGuard` (`BlockOperation.INTERACT`), plus security access check.
    - Resolves `TransmissionType`, `RelativeSide`, and `DataType` via `TechAdapterSupport` normalizers.
    - Validates `ConfigInfo` exists and `configInfo.getSupportedDataTypes().contains(dataType)` (returning explicit `unsupported_side_mode` with the list of valid modes if invalid).
    - Calls `configInfo.setDataType(dataType, relativeSide)` and (if `auto_eject` provided and `configInfo.canEject()`) `configInfo.setEjecting(autoEject)`.
    - Marks dirty and syncs (`be.setChanged()`, `level.sendBlockUpdated(...)`, and Mekanism config change notification `config.sideChanged(transmission, relativeSide)`).
    - Returns `ok: true` with the verified post-mutation side config state.
  - **`set_machine_mode`:**
    - Enforces survival reach (`<= 4.5`), `SafetyGuard`, and security access check.
    - Applies each requested supported mode genuinely:
      - `redstone_mode` -> `IRedstoneControl#setControlType(RedstoneControl)`
      - `auto_sort` -> `TileEntityFactory#setSorting(boolean)` (or matching sorting interface) when supported
      - `dump_chemical` / `dump_mode` -> empties the specified chemical/infusion tank index (`tank` param, default `0` or `"all"`) via `IChemicalTank#setEmpty()` / `extract(..., Action.EXECUTE, AutomationType.MANUAL)` (explicitly solving Metallurgic Infuser infusion-type switching!).
    - Tracks `applied_changes`; if zero requested mutations were supported/applied, returns `CallResult.failure("mode_unavailable", ...)` instead of a fake `ok: true`.
  - **`install_upgrade` & `remove_upgrade` (new machine upgrade RPC actions):**
    - Parameters: `x`, `y`, `z`, optional `dimension`, `upgrade` (normalized via `TechAdapterSupport.normalizeMekanismUpgrade`: `speed`, `energy`, `muffling`, `filter`, `gas`, `anchor`, `stone_generator`), optional `count` (default `1`), optional `confirmation_id`.
    - Enforces survival reach (`<= 4.5`), `SafetyGuard` (block interact + rare-item check on install), security access check, and `IUpgradeTile#supportsUpgrades()` + `component.supports(upgrade)`.
    - `install_upgrade`: finds matching `mekanism:upgrade_<type>` item(s) in companion inventory, respects `max - installed` headroom, calls `component.addUpgrades(upgrade, toInstall)` (or `addUpgrade`), shrinks companion inventory stack atomically, marks dirty & syncs.
    - `remove_upgrade`: checks `installed > 0`, removes `toRemove = Math.min(count, installed)` from `TileComponentUpgrade`, inserts matching upgrade item(s) into companion inventory (or drops overflow losslessly at companion's feet), marks dirty & syncs.
  - **`configure_mekasuit_module`:**
    - Remove fake `CallResult.success` stub: invoke real `IModuleHelper#getModuleContainer(stack)` / module config mutation if supported by Mekanism 10.7 API, or return honest `CallResult.failure("module_api_unavailable", ...)`.
- Extend `TechAdapterSupport` (pure Java) with Mekanism upgrade normalization (`normalizeMekanismUpgrade`), `dump_mode` normalization, and side-config validation helpers for offline JUnit testing.

## 3. Out of Scope

- `ModApiBridge` / `ModApiPolicy` improvements (multi-hop traversal, discovery filters, `CHEAT_MUTATOR_TOKENS` tuning, interaction-opened menus in `/world/inspect_block_api` — tracked for Priority 2).
- `RefinedStorageAdapter` (`dx += 2`, `Actor.EMPTY`, wireless grid) and other Wave 2 adapter cleanups (`DraconicEvolutionAdapter`, `RelicsAdapter`).
- AE2 autocrafting (`ICraftingService`) or Mekanism multiblock/reactor management.
- Breaking changes to existing HTTP route paths or `mod_version` pre-bumping (CI `auto-release` handles SemVer bump).

## 4. Planned Files & Modules

Paths relative to `src/main/java/dev/aurelia/` unless indicated.

| Path | Action | Purpose |
|---|---|---|
| `build.gradle` (repo root) | edit | Add strictly `compileOnly` Mekanism 10.7 (1.21.1 NeoForge) dependency (Modrinth/ModMaven) alongside existing `compileOnly` AE2 dependency |
| `storage/SlotClassifier.java` | edit | Add `EXTRA` and `ENERGY` `SlotRole`s and pure-Java semantic + inner-slot-class classification overload |
| `storage/ContainerInspector.java` | edit | Try `tryOpenMenuViaBlockInteraction` (`useWithoutItem` + empty-hand `useItemOn` fallback) before `IItemHandler` fallback across `inspect`, `transfer`, and `clickMenuButton`; harden non-menu blocklist; extract AE2 `SlotSemantic` and Mekanism inner `IInventorySlot` metadata; surface Mekanism security denial clearly |
| `storage/BlockInspector.java` | edit | Reuse `ContainerInspector`'s interaction-opened menu helper in `populateContainerData` so `POST /world/inspect_block` reads `DataSlot`s from Mekanism/AE2 machines too |
| `skills/MinecraftSkillHostBridge.java` | edit | Propagate `slot_semantic` and `inner_slot_class` (and new `extra`/`energy` roles) into Lua `host.container_inspect` |
| `adapter/storage/Ae2StorageAdapter.java` | edit | Rewrite on typed AE2 APIs (`IStorageService#getCachedInventory`, `StorageHelper.poweredExtraction/Insert` with `grid.getEnergyService()`, `CableBusBlockEntity`/`IInWorldGridNodeHost`, `WirelessTerminalItem#getLinkedGrid`, chunk-BE scan without `dx+=2`, per-`IGrid` deduplication, proper stack splitting & error reporting) |
| `adapter/storage/StorageNetworkSupport.java` | edit | Add any pure-Java helpers needed for stack-splitting / grid-deduplicated aggregation and honest extract failure payloads |
| `adapter/tech/TechAdapterSupport.java` | edit | Add pure-Java `normalizeMekanismUpgrade`, `normalizeDumpMode`, and side-config / upgrade transfer math helpers |
| `adapter/tech/MekanismAdapter.java` | edit | Implement real `inspect_machine`, `set_side_config`, `set_machine_mode` (including chemical/infusion dump), `install_upgrade`, `remove_upgrade`, and remove fake-success MekaSuit stub |
| `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, `_shared/adapters.md`, `README.md` | edit | Document `EXTRA`/`ENERGY` slot roles, additive `slot_semantic`/`inner_slot_class` fields, and `mekanism` `install_upgrade`/`remove_upgrade`/real actions (keeping OpenAPI `info.version` equal to `gradle.properties` `1.17.0`) |
| `map/objects/storage-memory/container-inspector.md`, `map/objects/providers-adapters/wave2-storage-and-magic.md`, `map/objects/providers-adapters/wave2-tech-and-endgame.md` | edit | Update codebase map cards to reflect live behavior after delivery |
| `src/test/java/dev/aurelia/` (repo root) | edit / create | Expand `SlotClassifierTest`, `StorageNetworkSupportTest`, `TechAdapterSupportTest`, and `BrainBridgeServerTest` (OpenAPI parity) with full coverage of new slot semantics, AE2 stack-splitting/dedup, Mekanism upgrade/dump normalizers, and container menu-opening guard rules |

## 5. Architecture / Contract Impact

- **Locked decisions (`_shared/decisions.md`):** Fully preserved. Both AE2 and Mekanism remain strictly optional (`compileOnly` at build time, `ModList.get().isLoaded(...)` guarded at runtime with zero mandatory dependencies).
- **REST / OpenAPI contract (`_shared/api-contract.md`, `aurelia-openapi.yaml`):**
  - **No new HTTP routes** (zero breaking changes).
  - **Additive `POST /container/inspect` slot schema:** `role` enum adds `EXTRA` and `ENERGY`; slot objects add optional nullable `slot_semantic` and `inner_slot_class` fields.
  - **Additive `POST /adapters/call` (`mekanism`) actions:** adds `install_upgrade` and `remove_upgrade` alongside real implementations of `inspect_machine`, `set_side_config`, and `set_machine_mode`.
  - **Version sync:** Keep `aurelia-openapi.yaml` `info.version` aligned with `gradle.properties` (`1.17.0`) during `02_deliver` so CI `auto-release` handles the SemVer bump cleanly on push to `main`.

## 6. Verification Plan (for `02_deliver`)

### Tier 1 — Automated Deterministic Suite
1. Run `.\gradlew.bat test build` and confirm clean compilation (including `compileOnly` AE2 + Mekanism 10.7 typed bridges) and zero test failures.
2. **`SlotClassifierTest`:**
   - Assert AE2 `RestrictedInputSlot` with `slotSemanticId = "UPGRADE"` classifies as `UPGRADE` (not `INPUT`), `"INSCRIBER_PLATE_TOP"` / `"MACHINE_INPUT"` -> `INPUT`, `"MACHINE_OUTPUT"` -> `OUTPUT`.
   - Assert Mekanism `InventoryContainerSlot` wrapping `InfusionInventorySlot` / `ChemicalConversionSlot` -> `EXTRA`, `EnergyInventorySlot` -> `ENERGY`, `InputInventorySlot` -> `INPUT`, `OutputInventorySlot` -> `OUTPUT`, `UpgradeInventorySlot` -> `UPGRADE`.
   - Assert existing vanilla and modded heuristics remain 100% backward compatible.
3. **`StorageNetworkSupportTest`:**
   - Assert anchor deduplication, stack-splitting for extractions > max stack size, and honest failure response structure on 0-extracted failure.
4. **`TechAdapterSupportTest`:**
   - Assert Mekanism upgrade name normalization (`speed`, `energy`, `muffling`, `filter`, `gas`, `anchor`, `stone_generator` + aliases), dump mode normalization, and upgrade install/remove clamp calculations.
5. **`BrainBridgeServerTest`:**
   - Assert OpenAPI schema version, route parity, `operationId` coverage, and updated `SlotRole` enum / Mekanism adapter action documentation.

### Tier 2 — Live In-Game Verification Gate (Required Before `done`)
6. Build the mod JAR and verify live in a NeoForge 1.21.1 world with Mekanism 10.7 and AE2 19.x loaded (recording results in `check.md`):
   - **Mekanism Metallurgic Infuser:**
     - `POST /container/inspect` returns `inspected_via: "menu"` (`MekanismTileContainer`), accurately classifying the Input slot (`INPUT`), Extra/Infusion slot (`EXTRA`, `inner_slot_class` visible), Output slot (`OUTPUT`), and Energy slot (`ENERGY`), with `may_place` probes distinguishing iron ingot vs redstone/enriched carbon.
     - `POST /container/transfer` deposits redstone/enriched carbon directly into the Extra/Infusion slot and iron into the Input slot, then withdraws the resulting Infused Alloy from Output.
     - `POST /adapters/call` (`mekanism`): `inspect_machine` returns real side config, infusion tank mB, energy, and upgrades; `set_side_config` visibly updates a face in-world; `set_machine_mode` (`dump_chemical`) clears leftover infusion buffer; `install_upgrade` / `remove_upgrade` installs and removes Speed/Energy upgrades cleanly.
   - **AE2 Inscriber:**
     - `POST /container/inspect` returns `inspected_via: "menu"` (`InscriberMenu`), lists the 4 upgrade slots in `upgrade_slots` (`role: "UPGRADE"`, `slot_semantic: "UPGRADE"`), and `POST /container/transfer` with `direction: "install_upgrade"` installs an `ae2:speed_card` cleanly.
   - **AE2 ME Network:**
     - `POST /adapters/call` (`ae2`): `list_terminals` finds cable-mounted terminals (`CableBusBlockEntity`), Drives, Controllers (regardless of odd/even coordinates), and carried wireless terminals; `search` and `stats` return accurate non-zero item counts without double-counting; `extract` and `insert` move items cleanly into/out of Muse's inventory without crashing; `GET /storage/search` surfaces AE2 items under the `network` tier.
7. Run `python -I _tools/index.py _shared milestones map/objects/storage-memory map/objects/providers-adapters && python -I _tools/links.py`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
