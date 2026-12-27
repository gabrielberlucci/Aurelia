---
type: milestone
title: "m09: FTB Quests, Apotheosis & Partner Autonomy Loop"
phase: "3"
description: Add FtbQuestsAdapter (/quests/*), ApotheosisAdapter (World Tier sync, affixes/gems, Reforging Table), and partner-mode OpportunitySnapshot autonomy loop on /events/wait
status: done
---

# m09-quests-apotheosis-autonomy - quests, Apotheosis progression, and partner autonomy

## Goal

Complete **Phase 3 — Knowledge, Quests & Autonomy (TNP Limitless 8 Ready)** by adding optional `ModList`-guarded `FtbQuestsAdapter` (`/quests/chapters`, `/quests/progress`, `/quests/claim`), `ApotheosisAdapter` (World Tier sync, affix/gem reading, Reforging Table), and the `partner`-mode idle **Opportunity Snapshot** integrated into `GET /events/wait` (open quests, backpack/gear bottlenecks, unspent perks, and base alerts respecting the low-impact vs confirmation autonomy policy).

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/subsystems-advanced.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- Async modpack knowledge indexer, recipe trees, guidebooks, and visual block palette (delivered in `m08-modpack-knowledge-indexer`)
- Sandboxed Lua/Cobalt skill runtime, Blueprint/Schematics engine, and 3D Ghost Preview (Phase 4)
- Wave 2 mega-mod adapters and `capture_player_view()` (Phase 5)

## Next Step

Run [01_spec](../../stages/01_spec/CONTEXT.md) after `m08-modpack-knowledge-indexer` is approved or completed.
