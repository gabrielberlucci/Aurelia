---
type: milestone
title: "m05: Survival Reflexes, Attribute Combat & Extended Vanilla"
phase: "2"
description: Add 20 TPS survival reflexes (lava/drowning escape, auto-eat with Spice of Life variety, heal/totem/retreat, death coordinates), real-attribute combat + SpellProvider hook, and extended vanilla crafting, villager trading, enchanting, and anvil actions
status: done
---

# m05-survival-reflexes-combat - survival reflexes, attribute combat, and extended vanilla

## Goal

Build the second milestone of **Phase 2 — Vanilla Engine, Survival & Base Storage**: deliver a 20 TPS survival reflex layer (hazard escape, auto-eating with optional Spice of Life food-variety prioritization, healing/totem/retreat, death coordinate tracking), a real-attribute combat engine (`ItemAttributeModifiers` + Apothic Attributes awareness, melee/bow/shield/dodging, `POST /action/equip`, and `SpellProvider` + `POST /action/cast_spell`), and extended vanilla station/economy actions (`POST /action/craft` covering 2x2/3x3 crafting, smelting, Enchanting Table, and Anvil; plus `POST /action/trade` for Villager `MerchantMenu`).

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- Per-world spatial memory (`GET/POST /memory/world`), Base Chest Map, generic `mayPlace` container/slot introspection, `StorageProvider`, `GET /storage/search`, and `UpgradeUiProvider` (`m06`)
- Pulling missing crafting ingredients from Base Chest Map / storage networks (integrated in `m06` once `UnifiedStorageService` exists)
- Wave 1 mod adapters (`CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, `WaystonesAdapter`), `TeleportProvider`, `POST /action/teleport`, and `POST /adapters/call` (`m07`)
- Wave 2 magic adapters (`IronsSpellsAdapter`, `ArsNouveauAdapter`) — Phase 5 (only the `SpellProvider` interface and registry land here)

## Next Step

Owner reviews `spec.md`; once approved, proceed to [02_deliver](../../stages/02_deliver/CONTEXT.md).
