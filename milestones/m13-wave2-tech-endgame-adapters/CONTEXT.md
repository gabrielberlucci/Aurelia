---
type: milestone
title: "m13: Wave 2 Adapters — SkillTree, Tech, Flight & Endgame"
phase: "5"
description: Add SkillTreeProvider/SkillTreeRegistry, JetpackAdapter, MekanismAdapter, RelicsAdapter, and DraconicEvolutionAdapter
status: done
---

# m13-wave2-tech-endgame-adapters - Wave 2 tech, flight, skill-tree, and endgame adapters

## Goal

Complete the Wave 2 adapter pack and category-provider architecture for **Phase 5** by adding `SkillTreeProvider` + `SkillTreeRegistry` (including unspent perk opportunities in `OpportunitySnapshot`), exposing `FlightHierarchy` and `SkillTreeRegistry` in `MuseModAdapter.ProviderContext`, and implementing `ModList`-guarded `JetpackAdapter` (`FlightProvider` priority `75` with landing energy margin), `MekanismAdapter` (Side Config, machine modes, MekaSuit Modification Table `UpgradeUiProvider`, MekaSuit/Jetpack `FlightProvider`), `RelicsAdapter` (`SkillTreeProvider`), and `DraconicEvolutionAdapter` (`UpgradeUiProvider` + `TeleportProvider`).

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- Wave 2 storage network and magic adapters (`m12-wave2-storage-magic-adapters`)
- `POST /vision/capture_player_view` client framebuffer capture and open-source contributor docs (`m14-player-vision-and-oss-polish`)

## Next Step

Owner reviews [spec.md](spec.md); once approved, proceed to [02_deliver](../../stages/02_deliver/CONTEXT.md).
