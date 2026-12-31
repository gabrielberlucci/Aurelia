---
type: milestone
title: "m30: Smart Survival Builder, Controlled Scaffolding & Anti-Trap Execution"
phase: "5"
description: "Upgrade blueprint and direct block building with non-destructive A* scaffolding/pillaring, 3D cavity anti-entrapment planning, MineColonies-style clear/batch-restock phases, and max-progress execution"
status: done
---

# m30-smart-survival-builder-scaffolding - smart survival builder, controlled scaffolding, and anti-trap execution

## Goal

Overhaul Aurelia's Survival building engine (`BuildBlueprintAction` and shared scaffolding reach in `PlaceBlockAction`) so the companion reliably constructs complex hollow structures and modded multiblocks (such as a 7x7x7 Mekanism SPS) without trapping herself, embedding herself in placed blocks, or stalling on elevation or single-block obstacles — combining Baritone-grade non-destructive pillaring/bridging and automatic hover flight with MineColonies-grade site clearing, batch restocking, 3D cavity awareness, and max-progress execution.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/subsystems-advanced.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`

## Out of Scope

- Creative `/fill` shortcuts, teleport-to-position workarounds, or relaxing `SafetyGuard` foreign-claim / rare-item / player-block protections (remains 100% authentic Survival).
- Mod-specific multiblock assembly recipes or automatic machine configuration (addressed generically via 3D blueprint geometry, exact `BlockState` placement, and clean hollow interiors).
- Expanding `MineAction` with general-purpose scaffolding/pillaring (shared controlled scaffolding applies to `BuildBlueprintAction` and `PlaceBlockAction` in this milestone).
- Changes to the client 3D Ghost Preview renderer or Lua Host API signature catalog beyond preserving existing preview/event compatibility.

## Next Step

Completed - owner signed off on 2026-12-31. Delivery summary: [summary.md](summary.md); verification record: [check.md](check.md).
