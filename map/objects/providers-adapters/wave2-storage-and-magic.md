---
type: object
title: Wave 2 Storage Network and Magic Adapters
description: ModList-guarded AE2, Refined Storage, Tom's Simple Storage, Integrated Dynamics, Iron's Spells, and Ars Nouveau adapters
cluster: providers-adapters
universe: live
status: verified
verified: 2027-01-02 (commit 4ff39a1 on main)
entity: src/main/java/dev/aurelia/adapter/storage/StorageNetworkSupport.java
---

# Wave 2 Storage Network and Magic Adapters

Six `ModList`-guarded, exception-isolated Wave 2 adapters sharing two pure-Java support modules (`StorageNetworkSupport` and `MagicAdapterSupport`) to integrate modded storage networks (`Tier.NETWORK`) and real-time magic casting (`SpellProvider`).

## Why this shape

Splitting the 4 storage network mods into separate `ModList.isLoaded("<mod_id>")`-guarded adapter classes follows the Wave 1 precedent (`BackpacksAdapter`/`TravelersBackpackAdapter`; `GraveAdapter`/`CorpseAdapter`), ensuring partial modpacks never leak missing classes while sharing deterministic anchor ranking, query filtering, and RPC response formatting in pure Java. Isolated reflective bridges inside each mod adapter keep compilation reproducible without requiring unbundled transitive libraries.

## Shape

- **Storage network adapters (`dev.aurelia.adapter.storage.*`, `StorageProvider` at `Tier.NETWORK`):**
  - `Ae2StorageAdapter` (`id = "ae2"`, priority `90`) — typed AE2 19.x (`compileOnly`, `ModList`-guarded) adapter supporting `IGridConnectedBlockEntity`, `IActionHost`, `CableBusBlockEntity`/`IInWorldGridNodeHost`, and carried/Curios `WirelessTerminalItem#getLinkedGrid`; full-coverage chunk-BE scan (no strided skips), per-`IGrid` identity deduplication, `IStorageService#getCachedInventory()`, `StorageHelper.poweredExtraction/Insert` with `grid.getEnergyService()`, stack splitting, and honest `extract_failed` reporting
  - `RefinedStorageAdapter` (`id = "refinedstorage"`, priority `80`) — Refined Storage 2 network nodes and wireless grids
  - `TomsStorageAdapter` (`id = "toms_storage"`, priority `70`) — Tom's Simple Storage terminals/connectors via `Capabilities.ItemHandler`
  - `IntegratedDynamicsStorageAdapter` (`id = "integrateddynamics"`, priority `60`) — Integrated Dynamics / Integrated Terminals network blocks
  - Common RPC actions (`POST /adapters/call`): `list_terminals`, `search`, `extract`, `insert`, `stats`, `register_terminal`
- **Magic adapters (`dev.aurelia.adapter.magic.*`, `SpellProvider`):**
  - `IronsSpellsAdapter` (`id = "irons_spellbooks"`, priority `80`) — Spellbooks (Curios/hands/inventory), scrolls, mana, cooldowns, combat selection, casting (`status`, `list_spells`, `select_slot`, `inscribe_scroll`, `cast`)
  - `ArsNouveauAdapter` (`id = "ars_nouveau"`, priority `70`) — 10-slot `SpellBook`, mana, unlocked glyphs, validated glyph recipes (`status`, `list_glyphs`, `list_spells`, `select_slot`, `set_spell`, `cast`)
- **Pure-Java helpers (zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports):**
  - `StorageNetworkSupport`: `NetworkAnchor` deduplication/ranking, `filterAndSortItems`, `StorageMatch` conversion, RPC param parsing and response builders.
  - `MagicAdapterSupport`: spell category classifier (`heal`, `buff`, `aoe`, `ranged`, `melee`, `utility`), 20 TPS `selectCombatSpell(...)` scoring policy, and `validateGlyphRecipe(...)`.

## Connected to

- **owned-by:** [AdapterRegistry](adapter-registry.md)
- **joins:** [Category Providers](category-providers.md) (`SpellRegistry`, `StorageProvider`), [UnifiedStorageService](../storage-memory/unified-storage-service.md), [WorldMemoryStore](../storage-memory/world-memory-store.md) (`storage_terminals`), [Combat and Gear](../engine/combat-and-gear.md)
- **looks-like-but-is-not:** Wave 1 backpacks/graves (`Tier.BACKPACK`) or `BaseChestIndexer` (`base_chest_map`)

## If you change this

- **Hits:** Changing RPC action names or response fields hits `aurelia-openapi.yaml` (`0.9.0`) and `StorageNetworkSupportTest` / `MagicAdapterSupportTest`.
- **Does not hit:** Vanilla core mechanics when none of the 6 optional mods are installed.

## Surfaces

| Surface | Role |
|---|---|
| `GET /adapters/list` & `POST /adapters/call` | inspect status and call Wave 2 storage/magic RPC actions |
| `GET /storage/search` | queries active `Tier.NETWORK` adapters after `inventory` and `backpack` |
| `POST /action/cast_spell` | lists spells with `mana_by_provider` and casts via active `SpellProvider`s |
| `GET /memory/world?section=storage_terminals` | reads persisted terminal anchors (max `64`) |

## See

- Support: [StorageNetworkSupport.java](../../../src/main/java/dev/aurelia/adapter/storage/StorageNetworkSupport.java), [MagicAdapterSupport.java](../../../src/main/java/dev/aurelia/adapter/magic/MagicAdapterSupport.java)
- Storage adapters: [Ae2StorageAdapter.java](../../../src/main/java/dev/aurelia/adapter/storage/Ae2StorageAdapter.java), [RefinedStorageAdapter.java](../../../src/main/java/dev/aurelia/adapter/storage/RefinedStorageAdapter.java), [TomsStorageAdapter.java](../../../src/main/java/dev/aurelia/adapter/storage/TomsStorageAdapter.java), [IntegratedDynamicsStorageAdapter.java](../../../src/main/java/dev/aurelia/adapter/storage/IntegratedDynamicsStorageAdapter.java)
- Magic adapters: [IronsSpellsAdapter.java](../../../src/main/java/dev/aurelia/adapter/magic/IronsSpellsAdapter.java), [ArsNouveauAdapter.java](../../../src/main/java/dev/aurelia/adapter/magic/ArsNouveauAdapter.java)
- Tests: [StorageNetworkSupportTest.java](../../../src/test/java/dev/aurelia/adapter/storage/StorageNetworkSupportTest.java), [MagicAdapterSupportTest.java](../../../src/test/java/dev/aurelia/adapter/magic/MagicAdapterSupportTest.java)
