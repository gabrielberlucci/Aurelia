---
type: milestone
title: "m11: Blueprint & Schematics Engine, BOM/Remap, Checkpoints & 3D Ghost Preview"
phase: "4"
description: "Add unified Blueprint engine (primitives + palette + overrides), .nbt/.litematic/.schem parsers, BOM & palette remapping via Unified Storage, survival builder with anti-crash checkpoints, optional client 3D Ghost Preview, and /build/* endpoints"
status: done
---

# m11-blueprint-schematics-builder - Blueprint engine, schematics, BOM, checkpoints, and 3D ghost preview

## Goal

Deliver Aurelia's Phase 4 **Building & Schematics Engine**: a unified declarative Blueprint format (geometric primitives + palette integrated with `BlockPaletteIndex` + block-by-block overrides), binary parsers for `.nbt`, `.litematic`, and `.schem` schematics (local folder + REST upload), Bill of Materials (BOM) & palette remapping integrated with `UnifiedStorageService`, an optional dist-isolated client **3D Ghost Preview** with explicit player confirmation, a Survival block-by-block placement engine (`BuildBlueprintAction`) with exact `BlockState` placement, `FlightHierarchy`/scaffolding support, and **anti-crash checkpoints** on disk, plus all 7 `/build/*` endpoints.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-advanced.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/conventions.md`

## Out of Scope

- Wave 2 mod adapters (`StorageNetworkAdapter`, `IronsSpellsAdapter`, `ArsNouveauAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter`) and `capture_player_view()` (Phase 5).
- Creative-mode instant `/fill` or `setBlock` cheats that bypass survival item consumption, reach, or `SafetyGuard` claims.
- Restoring arbitrary block-entity NBT payloads (chests filled with loot, command blocks, spawners) from schematics — survival placement places authentic block states and consumes real survival items only.

## Next Step

Owner light check on [spec.md](spec.md) before entering [02_deliver](../../stages/02_deliver/CONTEXT.md).
