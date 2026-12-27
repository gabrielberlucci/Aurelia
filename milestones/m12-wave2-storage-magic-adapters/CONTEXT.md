---
type: milestone
title: "m12: Wave 2 Adapters — Storage Networks & Magic"
phase: "5"
description: Add StorageNetworkAdapter family (AE2, Refined Storage, Tom's Simple Storage, Integrated Dynamics) and SpellProvider adapters (IronsSpellsAdapter, ArsNouveauAdapter)
status: done
---

# m12-wave2-storage-magic-adapters - Wave 2 storage network and magic adapters

## Goal

Deliver the first half of **Phase 5 — Wave 2 Adapters & Polish** by implementing `ModList`-guarded, exception-isolated storage-network adapters (`Ae2StorageAdapter`, `RefinedStorageAdapter`, `TomsStorageAdapter`, `IntegratedDynamicsStorageAdapter` implementing `StorageProvider` at `Tier.NETWORK`) and real-time magic adapters (`IronsSpellsAdapter`, `ArsNouveauAdapter` implementing `SpellProvider`), wiring `SpellRegistry` into `MuseModAdapter.ProviderContext`, and persisting discovered storage network anchors in `WorldMemoryStore`.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- `SkillTreeProvider` and Wave 2 tech/flight/endgame adapters (`JetpackAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`) — deferred to `m13-wave2-tech-endgame-adapters`
- `POST /vision/capture_player_view` client framebuffer capture, open-source contributor documentation (`README.md`, `CONTRIBUTING.md`, `LICENSE`), and OpenAPI `1.0.0` release polish — deferred to `m14-player-vision-and-oss-polish`
- Autocrafting job dispatch inside AE2/RS networks (only network search, extraction, insertion, and stats are in scope)

## Next Step

Owner reviews [spec.md](spec.md); once approved, proceed to [02_deliver](../../stages/02_deliver/CONTEXT.md).
