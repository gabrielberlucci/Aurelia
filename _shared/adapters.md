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

## Initial Pack (Targeting TNP Limitless 8)

### Wave 1 — Essential Infrastructure & Co-op

* `FtbTeamsAdapter` — creates party for player, invites, and joins automatically on `join_world`.
* `FtbChunksAdapter` — claims and permissions.
* `FtbQuestsAdapter` — reads chapters, text, progress, and claims rewards.
* `FtbUltimineAdapter` — optional `UltimineProvider` for explicit vein/shape mining (`POST /action/mine`), area right-click (`POST /action/interact`), shape listing, and `SafetyGuard`-validated previews (`POST /adapters/call`).
* `CuriosAdapter` — ring/amulet/backpack/spellbook/relic slots.
* `ApotheosisAdapter` — World Tier sync + Affix/Gem reading + Reforging Table.
* `BackpacksAdapter` — Sophisticated Backpacks/Storage (inventory integration + upgrade filter config).
* `GraveAdapter` — Corail Tombstone (perks/Knowledge of Death + grave recovery) and Corpse.
* `WaystonesAdapter` — `TeleportProvider` for Waystones.

### Wave 2 — Proprietary UI/System Mega-Mods

* `StorageNetworkAdapter` — `StorageProvider` for AE2, Refined Storage, Tom's Simple Storage, and Integrated Dynamics.
* `MekanismAdapter` — Side Config, machine modes, MekaSuit/Jetpack.
* `IronsSpellsAdapter` — `SpellProvider` (swap spells in Spellbook, cast, read mana/cooldowns).
* `ArsNouveauAdapter` — `SpellProvider` + glyph creation/selection in Spellbook.
* `RelicsAdapter` — `SkillTreeProvider` (spend XP on abilities + trigger actives).
* `DraconicEvolutionAdapter` — `UpgradeUiProvider` for the modular armor/tool grid + `TeleportProvider` for the Advanced Dislocator.
* `JetpackAdapter` — `FlightProvider` for Iron Jetpacks / similar.
