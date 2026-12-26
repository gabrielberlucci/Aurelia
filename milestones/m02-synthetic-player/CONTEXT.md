---
type: milestone
title: "m02: Synthetic ServerPlayer, Persistence & Session Lifecycle"
phase: "1"
description: Implement Carpet-style synthetic ServerPlayer with fake Connection, fixed UUID, .dat persistence, join/leave, chat, and /world/state
status: done
---

# m02-synthetic-player - synthetic ServerPlayer body and session lifecycle

## Goal

Implement Aurelia's core **Synthetic `ServerPlayer`** (Carpet Mod pattern) backed by a fake in-memory `Connection` with a persisted fixed UUID, full vanilla `.dat` save/load persistence, on-demand `join_world`/`leave_world`, rescue commands (`/muse tp`, `/muse unstuck`), live companion chat, chunk-loading radius cap, and rich `GET /world/state` snapshots.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- Custom runtime skin rendering, dynamic username/skin sync payloads, singleplayer anti-pause, smart bed sleeping, right-click inventory UI, physical expressions/HUD status, and `FtbTeamsAdapter` (deferred to [m03-coop-presence-ftb-teams](../m03-coop-presence-ftb-teams/CONTEXT.md))
- Autonomous survival reflexes, combat, pathfinding, container/backpack scanning, and death recovery (Phase 2)

## Next Step

Owner reviews [spec.md](spec.md) and approves before starting [02_deliver](../../stages/02_deliver/CONTEXT.md) (after `m01-neoforge-scaffold` is complete).
