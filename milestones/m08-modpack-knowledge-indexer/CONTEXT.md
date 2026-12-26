---
type: milestone
title: "m08: Async Modpack Knowledge Indexer, Books & Visual Block Palette"
phase: "3"
description: Add async background modpack indexer with modpack-signature disk cache (RecipeManager, optional JEI/EMI client bridge, Patchouli/GuideME/Modonomicon books, decorative block RGB/HSL palette) and /knowledge/* endpoints
status: done
---

# m08-modpack-knowledge-indexer - async modpack knowledge database and query API

## Goal

Deliver the first half of **Phase 3 — Knowledge, Quests & Autonomy (TNP Limitless 8 Ready)** by building a 100% asynchronous background knowledge indexer with an on-disk cache keyed by modpack signature, covering `RecipeManager` (+ crafting trees and optional client JEI/EMI bridge), guidebooks (Patchouli, GuideME, Modonomicon), and a decorative block visual catalog (`VoxelShape`, tags, `BlockState`, dominant RGB/HSL color), exposed via the four `/knowledge/*` REST endpoints.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-advanced.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- `FtbQuestsAdapter` (`/quests/*`), `ApotheosisAdapter`, and `OpportunitySnapshot` / `partner` idle autonomy loop (deferred to `m09-quests-apotheosis-autonomy`)
- Lua/Cobalt sandboxed skill runtime, Blueprint/Schematics engine, and 3D Ghost Preview (Phase 4)
- `capture_player_view()` framebuffer capture and Wave 2 adapters (Phase 5)

## Next Step

Owner reviews `spec.md`; once approved, proceed to [02_deliver](../../stages/02_deliver/CONTEXT.md).
