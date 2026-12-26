---
type: milestone
title: "m03: Co-op Presence, Singleplayer QoL, Client HUD & FtbTeamsAdapter"
phase: "1"
description: Add dynamic username/skin sync, singleplayer anti-pause, smart bed sleeping, item exchange UI, expressions/HUD status, and automatic FtbTeamsAdapter
status: done
---

# m03-coop-presence-ftb-teams - complete Phase 1 co-op foundation

## Goal

Complete **Phase 1 — Playable Foundation** by layering dynamic identity/skins (`PATCH /identity`), Singleplayer resilience (anti-pause + smart bed sleeping), co-op physical presence (item pickup, right-click inventory exchange, expressions, client overhead/HUD status), and the pluggable `MuseModAdapter` registry with automatic `FtbTeamsAdapter`.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- Survival reflexes, Spice of Life, combat engine, destructive A* pathfinding, swimming/boats/Elytra/flight, Base Chest Map, and remaining Wave 1 adapters (`Curios`, `Backpacks`, `Grave`, `Waystones`, `FtbChunks`, `FtbQuests`, `Apotheosis`) — starts in Phase 2
- `capture_player_view()` framebuffer capture and client 3D Ghost Preview (Phases 3–4)

## Next Step

Phase 1 — Playable Foundation is complete. Start Phase 2 by stamping the next milestone from `_templates/milestone/`.
