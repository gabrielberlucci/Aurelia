pass

# Verification Check - m32-modded-menus-ae2-mekanism-connectors

## Tier 1 — Automated Deterministic Verification

### 1. Gradle Test & Build (`.\gradlew.bat test build`)

- Result: **PASS** (`BUILD SUCCESSFUL in 16s`, 0 warnings, 0 failures)
- Verified compilation of strictly `compileOnly` typed bridges against:
  - `maven.modrinth:ae2:7Ac6mXbf` (AE2 19.x for 1.21.1 NeoForge)
  - `maven.modrinth:mekanism:FySlQ9qE` (Mekanism 10.7.20.86 for 1.21.1 NeoForge)
- Verified unit test suites including new coverage:
  - `SlotClassifierTest`: AE2 `RestrictedInputSlot` with `slotSemanticId = "UPGRADE"` -> `UPGRADE`, `"INSCRIBER_PLATE_TOP"` / `"MACHINE_INPUT"` -> `INPUT`, `"MACHINE_OUTPUT"` -> `OUTPUT`; Mekanism `InventoryContainerSlot` wrapping `InfusionInventorySlot` / `ChemicalConversionSlot` -> `EXTRA`, `EnergyInventorySlot` -> `ENERGY`, `InputInventorySlot` -> `INPUT`, `OutputInventorySlot` -> `OUTPUT`, `UpgradeInventorySlot` -> `UPGRADE`; player inventory slots remain `GENERAL`; full backward compatibility.
  - `StorageNetworkSupportTest`: stack splitting (`splitStackCounts`), per-`IGrid` identity deduplication (`deduplicateByIdentity`), honest extract failure payload (`buildExtractResponse` with `extracted_count: 0`).
  - `TechAdapterSupportTest`: Mekanism upgrade normalization (`speed`, `energy`, `muffling`, `filter`, `gas`/`chemical`, `anchor`, `stone_generator` + item ID prefixes), dump mode normalization, and upgrade install/remove clamp calculations (`computeInstallCount`, `computeRemoveCount`).
  - `BrainBridgeServerTest`: OpenAPI `info.version` (`1.17.0` matching `gradle.properties`), full route parity, `operationId` coverage, updated `SlotRole` enum (`EXTRA`, `ENERGY`), `slot_semantic` / `inner_slot_class`, and Mekanism `install_upgrade` / `remove_upgrade` actions.

### 2. Workspace Indexes & Link Integrity

- Command: `python -I _tools/index.py _shared milestones map/objects/storage-memory map/objects/providers-adapters && python -I _tools/links.py`
- Result: **PASS** (verified after writing closeout docs and setting `status: review`).

## Tier 2 — Live In-Game Verification (Pending Owner Test Before `done`)

Built JAR ready at `build/libs/aurelia-1.17.0.jar`. Pending owner live check in a NeoForge 1.21.1 world with Mekanism 10.7 and AE2 19.x loaded:

- [ ] **Mekanism Metallurgic Infuser:**
  - `POST /container/inspect` returns `inspected_via: "menu"` (`MekanismTileContainer`), exposing Input (`INPUT`), Extra/Infusion (`EXTRA`, `inner_slot_class`), Output (`OUTPUT`), and Energy (`ENERGY`) slots with accurate `may_place` probes.
  - `POST /container/transfer` deposits infusion material into `EXTRA` and iron into `INPUT`, then withdraws Infused Alloy from `OUTPUT`.
  - `POST /adapters/call` (`mekanism`): `inspect_machine` returns real `side_config`, `chemical_tanks`, `energy`, `upgrades`, and `security`; `set_side_config` updates a face in-world; `set_machine_mode` (`dump_chemical`) clears leftover infusion; `install_upgrade` / `remove_upgrade` transfers Speed/Energy upgrades cleanly.
- [ ] **AE2 Inscriber:**
  - `POST /container/inspect` returns `inspected_via: "menu"` (`InscriberMenu`) with the 4 upgrade slots listed in `upgrade_slots` (`role: "UPGRADE"`, `slot_semantic: "UPGRADE"`).
  - `POST /container/transfer` (`direction: "install_upgrade"`) installs `ae2:speed_card` cleanly.
- [ ] **AE2 ME Network:**
  - `POST /adapters/call` (`ae2`): `list_terminals` discovers cable-mounted terminals (`CableBusBlockEntity`), Drives, Controllers (regardless of odd/even coords), and carried wireless terminals; `search` and `stats` return accurate non-zero counts without double-counting; `extract` and `insert` move items cleanly without crashing; `GET /storage/search` surfaces AE2 items under the `network` tier.
