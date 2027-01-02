# Delivery Summary - m32-modded-menus-ae2-mekanism-connectors

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Authentic menu-first opening for interaction-opened modded blocks (`ContainerInspector`, `BlockInspector`):**
  - Unified menu acquisition across `inspect`, `transfer`, `clickMenuButton`, and `BlockInspector.populateContainerData` to try (1) `MenuProvider` (preserving `CraftingMenu` reuse), (2) safe block interaction (`tryOpenMenuViaBlockInteraction` invoking `useWithoutItem` then empty-hand `useItemOn`), and (3) `Capabilities.ItemHandler.BLOCK` fallback only when no menu opens (or when read-only/sided/cross-dimension/out-of-reach).
  - Hardened `canTryBlockInteractionMenu` with an expanded blocklist of non-menu side-effect `BlockEntity` blocks (`LecternBlock`, `ChiseledBookShelfBlock`, `BrushableBlock`, `SculkSensorBlock`, `SculkCatalystBlock`, `TrialSpawnerBlock`, `VaultBlock`, `AbstractBannerBlock`, `AbstractSkullBlock`, `EndGatewayBlock`, `CommandBlock`, `StructureBlock`, `JigsawBlock`).
  - Added isolated Mekanism security denial checks (`access_denied_security` + `security_blocked: true` + `security` metadata) so locked machines never fail silently into a misleading menuless fallback.
- **Mod-aware semantic slot classification (`SlotClassifier`, `ContainerInspector`, `MinecraftSkillHostBridge`):**
  - Added `EXTRA` and `ENERGY` to `SlotClassifier.SlotRole` and added a pure-Java overload accepting optional `slotSemanticId` (AE2 `AEBaseMenu#getSlotSemantic`) and `innerSlotClassHierarchy` (Mekanism `InventoryContainerSlot#getInventorySlot`).
  - Emitted additive optional `slot_semantic` and `inner_slot_class` fields in `/container/inspect` and propagated them to Lua `host.container_inspect`.
- **Typed `Ae2StorageAdapter` rewrite (`Ae2StorageAdapter`, `StorageNetworkSupport`):**
  - Replaced all blind reflection with typed AE2 19.x APIs (`compileOnly`, strictly `ModList`-guarded): `IStorageService#getCachedInventory()`, `StorageHelper.poweredExtraction` / `poweredInsert` with `grid.getEnergyService()`, `IGridConnectedBlockEntity` / `IActionHost` / `IInWorldGridNodeHost` (including `CableBusBlockEntity`), and `WirelessTerminalItem#getLinkedGrid`.
  - Replaced the strided `dx += 2; dz += 2` loop with full-coverage loaded-chunk `BlockEntity` scanning, added per-`IGrid` identity deduplication, proper stack splitting for extractions above max stack size, and honest `extract_failed` (`ok: false`) responses.
- **Real `MekanismAdapter` machine controls (`MekanismAdapter`, `TechAdapterSupport`, `build.gradle`):**
  - Added strictly `compileOnly 'maven.modrinth:mekanism:FySlQ9qE'` (Mekanism 10.7.20.86, zero runtime requirement).
  - Replaced stubs with real `inspect_machine` (`side_config`, `redstone_mode`, `auto_sort`, `chemical_tanks`, `energy`, `upgrades`, `security`), `set_side_config` (`TileComponentConfig` / `ConfigInfo`), `set_machine_mode` (`IRedstoneControl`, `TileEntityFactory` sorting, `IMekanismChemicalHandler` chemical/infusion tank dump), new `install_upgrade` / `remove_upgrade` RPC actions (`TileComponentUpgrade` + `UpgradeUtils`), and real `IModuleHelper` toggling on `configure_mekasuit_module` (removing the fake-success stub).
- **Contract, docs, map, and test parity:**
  - Updated `aurelia-openapi.yaml` (keeping `info.version: 1.17.0` aligned with `gradle.properties`), `_shared/api-contract.md`, `_shared/adapters.md`, `README.md`, and the 3 affected `map/` cards.

## Files Created or Changed

- `build.gradle` — added strictly `compileOnly 'maven.modrinth:mekanism:FySlQ9qE'`
- `src/main/java/dev/aurelia/storage/SlotClassifier.java` — added `EXTRA`/`ENERGY` roles and semantic + inner-slot-class overload
- `src/main/java/dev/aurelia/storage/ContainerInspector.java` — menu-first interaction opening, hardened blocklist, AE2/Mekanism slot metadata extraction, Mekanism security denial reporting
- `src/main/java/dev/aurelia/storage/BlockInspector.java` — reused interaction-opened menu helper and security check in `populateContainerData`
- `src/main/java/dev/aurelia/skills/MinecraftSkillHostBridge.java` — propagated `slot_semantic` and `inner_slot_class` to Lua `host.container_inspect`
- `src/main/java/dev/aurelia/adapter/storage/Ae2StorageAdapter.java` — typed AE2 19.x rewrite with chunk-BE scan, `CableBusBlockEntity`/`WirelessTerminalItem`, per-`IGrid` dedup, stack splitting, and honest `extract_failed`
- `src/main/java/dev/aurelia/adapter/storage/StorageNetworkSupport.java` — added `splitStackCounts` and `deduplicateByIdentity`
- `src/main/java/dev/aurelia/adapter/tech/MekanismAdapter.java` — real Mekanism 10.7 `inspect_machine`, `set_side_config`, `set_machine_mode`, `install_upgrade`, `remove_upgrade`, and real `configure_mekasuit_module`
- `src/main/java/dev/aurelia/adapter/tech/TechAdapterSupport.java` — added `normalizeMekanismUpgrade`, `normalizeDumpMode`, `computeInstallCount`, `computeRemoveCount`, and `output_1`/`output_2` side modes
- `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, `_shared/adapters.md`, `README.md` — contract and documentation sync
- `map/objects/storage-memory/container-inspector.md`, `map/objects/providers-adapters/wave2-storage-and-magic.md`, `map/objects/providers-adapters/wave2-tech-and-endgame.md` — refreshed live subsystem cards
- `src/test/java/dev/aurelia/storage/SlotClassifierTest.java`, `src/test/java/dev/aurelia/adapter/storage/StorageNetworkSupportTest.java`, `src/test/java/dev/aurelia/adapter/tech/TechAdapterSupportTest.java`, `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — expanded deterministic JUnit 5 coverage

## Verification Results

- `check.md` verdict: `pass` (Tier 1 automated suite complete; Tier 2 live in-game verification checklist ready for owner testing with `build/libs/aurelia-1.17.0.jar`)
- Key outputs / measurements:
  - `.\gradlew.bat test build` -> `BUILD SUCCESSFUL in 16s` (zero compiler warnings, zero test failures)
  - `python -I _tools/index.py _shared milestones map/objects/storage-memory map/objects/providers-adapters && python -I _tools/links.py` -> clean pass

## Deviations & Follow-Ups

- Deviations from `spec.md`: none (Mekanism 10.7 `Upgrade.CHEMICAL` is mapped cleanly to/from wire name `"gas"` with `"chemical"` accepted as an alias; `ChemicalStack#getChemicalHolder().getRegisteredName()` is used instead of the deprecated-for-removal `getTypeRegistryName()`).
- Follow-ups for next milestones:
  - Owner Tier 2 live in-game verification against Mekanism Metallurgic Infuser, AE2 Inscriber, and AE2 ME Network before marking `m32` `done`.
  - Priority 2 `ModApiBridge` / `ModApiPolicy` expansion (multi-hop traversal, method search filter, `CHEAT_MUTATOR_TOKENS` refinement, interaction-opened menus in `/world/inspect_block_api`).
  - Follow-up Wave 2 adapter hardening (`RefinedStorageAdapter`, `TomsStorageAdapter`, `IntegratedDynamicsStorageAdapter`, `DraconicEvolutionAdapter`, `RelicsAdapter`).
