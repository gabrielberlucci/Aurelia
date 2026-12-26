---
type: milestone
title: "m06: Unified Storage, Base Chest Map & Slot Introspection"
phase: "2"
description: Add per-world spatial memory (/memory/world), Base Chest Map via Capabilities.ItemHandler, generic container/slot introspection (mayPlace + upgrade slots), StorageProvider/UpgradeUiProvider interfaces, and unified storage search (/storage/search)
status: done
---

# m06-storage-containers-introspection - unified storage, chest map, and 95/5 slot introspection

## Goal

Build the third milestone of **Phase 2 — Vanilla Engine, Survival & Base Storage**: deliver per-world spatial memory (`GET/POST /memory/world`), automatic **Base Chest Map** indexing via `Capabilities.ItemHandler`, generic container and **Slot Introspection** (`POST /container/inspect` returning `mayPlace` and upgrade/augment/fuel/output slot metadata + `POST /container/transfer`), `StorageProvider` and `UpgradeUiProvider` category interfaces, and **Unified Storage Search** (`GET /storage/search`) integrated with crafting.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- Wave 1 mod adapters (`CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, `WaystonesAdapter`), `TeleportProvider`, `POST /action/teleport`, and `POST /adapters/call` (`m07`)
- Wave 2 storage network adapters (`StorageNetworkAdapter` for AE2, Refined Storage, Tom's Simple Storage, Integrated Dynamics) and proprietary upgrade UI adapters (`DraconicEvolutionAdapter`, `MekanismAdapter`) — Phase 5 (only `StorageProvider` and `UpgradeUiProvider` interfaces land here)
- Bill of Materials (BOM) blueprint integration — Phase 4

## Next Step

Owner reviews `spec.md`; once approved, proceed to [02_deliver](../../stages/02_deliver/CONTEXT.md).
