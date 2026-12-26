---
type: milestone
title: "m07: Wave 1 Mod Adapters (Curios, Backpacks, Graves & Waystones)"
phase: "2"
description: Add POST /adapters/call, TeleportProvider + POST /action/teleport, and optional ModList-guarded CuriosAdapter, BackpacksAdapter, GraveAdapter (Corail Tombstone/Corpse), and WaystonesAdapter
status: done
---

# m07-wave1-infra-adapters - Wave 1 infrastructure adapters and unified teleportation

## Goal

Complete **Phase 2 — Vanilla Engine, Survival & Base Storage** by adding generic adapter RPC (`POST /adapters/call`), unified teleportation (`TeleportProvider` + `POST /action/teleport`), and the four Phase 2 Wave 1 mod adapters (`CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, and `WaystonesAdapter`) — all strictly `compileOnly` and `ModList.get().isLoaded(...)`-guarded with exception isolation so vanilla and partial-modpack servers remain 100% error-free.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- Phase 3 Wave 1 knowledge/progression adapters (`FtbQuestsAdapter`, `ApotheosisAdapter`) and async knowledge indexer (`m08+`, Phase 3)
- Phase 5 Wave 2 adapters (`StorageNetworkAdapter`, `MekanismAdapter`, `IronsSpellsAdapter`, `ArsNouveauAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter`)

## Next Step

Owner reviews `spec.md`; once approved, proceed to [02_deliver](../../stages/02_deliver/CONTEXT.md).
