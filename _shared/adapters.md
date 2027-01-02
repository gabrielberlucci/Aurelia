---
type: reference
title: Category Providers & Mod Adapters
description: Pluggable MuseModAdapter registry and Wave 1 / Wave 2 adapters for TNP Limitless 8
status: locked
---

# Category Providers & Mod Adapters - scaling across ~925 mods

To add support for any new mod (e.g., **Powah**, **RFTools**, etc.), add **1 isolated class** (`implements MuseModAdapter`) loaded under `ModList.get().isLoaded("<mod_id>")` — zero core modifications.

Generic containers, upgrades, and usable items are handled by the core 95% path in [subsystems-core.md](subsystems-core.md). Adapters exist only for category capabilities and the ~5% of proprietary UIs/packets.

## Category Interfaces (Providers)

- `FlightProvider` — Creative flight, jetpacks, flight hierarchy
- `StorageProvider` — Modded storage network queries and extraction
- `TeleportProvider` — Teleport items and warp networks
- `SpellProvider` — Real-time spell casting, mana, cooldowns, spellbook management
- `UpgradeUiProvider` — Proprietary upgrade grids/toggles outside `AbstractContainerMenu` slots
- `SkillTreeProvider` — Modded skill/perk trees and active abilities
- `MuseModAdapter.UltimineProvider` — Optional vein/shape mining and area right-click execution

## Initial Pack (24 Built-In Adapters, Targeting TNP Limitless 8)

### Wave 1 — Essential Infrastructure & Co-op (11 Adapters)

* `FtbTeamsAdapter` — creates party for player, invites, and joins automatically on `join_world`.
* `FtbChunksAdapter` — claims and permissions.
* `FtbQuestsAdapter` — reads chapters, text, progress, and claims rewards.
* `FtbUltimineAdapter` — optional `UltimineProvider` for explicit vein/shape mining (`POST /action/mine`), area right-click (`POST /action/interact`), shape listing, and `SafetyGuard`-validated previews (`POST /adapters/call`).
* `CuriosAdapter` — ring/amulet/backpack/spellbook/relic slots.
* `ApotheosisAdapter` — World Tier sync + Affix/Gem reading + Reforging Table.
* `BackpacksAdapter` & `TravelersBackpackAdapter` — Sophisticated Backpacks/Storage (inventory integration + upgrade filter config) and Traveler's Backpack.
* `GraveAdapter` & `CorpseAdapter` — Corail Tombstone (perks/Knowledge of Death + grave recovery) and Corpse. Both defer `recover_grave` with `companion_dead` (`recovery_locked: true`, `await_respawn: true`, `grave_intact: true`) while the companion is dead or awaiting respawn, expose `recovery_locked` from `list_graves`, and unlock only after `companion_respawned`.
* `WaystonesAdapter` — `TeleportProvider` for Waystones.

### Wave 2 — Proprietary UI/System Mega-Mods (10 Adapters)

* `Ae2StorageAdapter`, `RefinedStorageAdapter`, `TomsStorageAdapter`, `IntegratedDynamicsStorageAdapter` — `StorageProvider` adapters for AE2 (typed `IStorageService`/`StorageHelper`/`CableBusBlockEntity`/`WirelessTerminalItem`), Refined Storage, Tom's Simple Storage, and Integrated Dynamics.
* `MekanismAdapter` — real Side Config (`TileComponentConfig`), machine modes & chemical/infusion tank dump (`IRedstoneControl`, `TileEntityFactory`, `IMekanismChemicalHandler`), machine upgrades (`install_upgrade`/`remove_upgrade` via `TileComponentUpgrade`), security checks, and MekaSuit/Jetpack flight.
* `IronsSpellsAdapter` — `SpellProvider` (swap spells in Spellbook, cast, read mana/cooldowns).
* `ArsNouveauAdapter` — `SpellProvider` + glyph creation/selection in Spellbook.
* `RelicsAdapter` — `SkillTreeProvider` (spend XP on abilities + trigger actives).
* `DraconicEvolutionAdapter` — `UpgradeUiProvider` for the modular armor/tool grid + `TeleportProvider` for the Advanced Dislocator.
* `JetpackAdapter` — `FlightProvider` for Iron Jetpacks / similar.

### Wave 3 — Decorative Chiseling Adapters (3 Adapters)

* `ChippedAdapter` (`chipped`) — live `RecipeManager` lookup across all 7 Chipped workbenches (`mason_table`, `botanist_workbench`, `carpenters_table`, `loom_table`, `glassblower`, `alchemy_bench`, `tinkering_table`) with `list_benches`, `list_variants`, and survival-reach `convert`/`craft` (no client-only GUI packets).
* `RechiseledAdapter` (`rechiseled`) — live server-side `ChiselingRecipeManager` integration covering **Rechiseled**, **Rechiseled: Create** (`rechiseledcreate`), and **Rechipped** (`rechipped`/`rechiseled_chipped`), preserving regular vs connecting variants across `status`, `list_variants`, `chisel_inventory`/`convert`, `chisel_block`, and `inspect_mechanical_chisel`.
* `ChiselAdapter` (`chisel`) — multi-fork 1.21.1 NeoForge `chisel` support (Chisel Reborn `ChiselGroupLookup` + recipe/`chisel:*` tag fallback) for `status`, `list_variants`, GUI-equivalent `chisel_inventory`/`convert`, and non-breaking in-world `chisel_block`.
