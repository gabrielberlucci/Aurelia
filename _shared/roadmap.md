---
type: reference
title: Implementation Roadmap
description: Phases 0 through 5 from Tailscale/Muse PoC to Wave 2 adapters and open-source polish
status: active
---

# Implementation Roadmap - Phases 0 to 5

High-level delivery sequence for Aurelia. Break each phase into one or more concrete milestones under [milestones/](../milestones/CONTEXT.md).

## Phase 0 — Proof of Concept (1–2 days)

* Spin up a minimal HTTP mock behind Tailscale Funnel and connect it to the real Muse Custom Connector (`muse.ai`) to measure latency, `wait_for_events`, and Sentinel approval.
* Test with Muse generating 2–3 skills in **Lua vs JS** to lock in the sandbox language.

## Phase 1 — Playable Foundation

* NeoForge 1.21.1 Gradle project (Core + Client).
* Synthetic `ServerPlayer` (fixed UUID, custom username/skin, `.dat` persistence, anti-pause, bed sleeping, item exchange, expressions/HUD), HTTP/OpenAPI server, and automatic `FtbTeamsAdapter`.

## Phase 2 — Vanilla Engine, Survival & Base Storage

* Reflexes (including optional Spice of Life), combat by real attributes, destructive pathfinding + `SafetyGuard`, swimming, boats/mounts, Elytra, `FlightProvider` (`CREATIVE_FLIGHT`), **Base Chest Map** + **Slot Introspection (`mayPlace`)** + `CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, `WaystonesAdapter`.

## Phase 3 — Knowledge, Quests & Autonomy (TNP Limitless 8 Ready)

* Asynchronous indexer with disk cache (`RecipeManager`, JEI/EMI, books, RGB/HSL block catalog) + `FtbQuestsAdapter` + `ApotheosisAdapter` + `OpportunitySnapshot` (`partner` mode).

## Phase 4 — Skills, Building & Checkpoints

* Sandboxed runtime with static validation and *step-trace*.
* Blueprint engine (primitives + `.nbt`/`.litematic`/`.schem`), BOM integrated with Unified Storage, palette remapping, anti-crash checkpoints, and client Ghost Preview.

## Phase 5 — Wave 2 Adapters (Magic, Networks & Endgame) & Polish

* `StorageNetworkAdapter` (AE2/RS/Tom's/ID), `IronsSpellsAdapter`, `ArsNouveauAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter` + `capture_player_view()` + open-source contributor docs.
