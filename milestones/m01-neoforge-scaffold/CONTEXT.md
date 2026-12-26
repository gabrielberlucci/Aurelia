---
type: milestone
title: "m01: NeoForge 1.21.1 Scaffold & BrainBridge HTTP Server"
phase: "1"
description: Initialize NeoForge 1.21.1 Gradle project (Core + Client), config, /muse commands, and embedded BrainBridge HTTP/OpenAPI server
status: done
---

# m01-neoforge-scaffold - initialize NeoForge 1.21.1 mod and embedded BrainBridge

## Goal

Establish the buildable NeoForge 1.21.1 (Java 21) Core + Client mod skeleton and the embedded `BrainBridge` HTTP/OpenAPI server (`127.0.0.1:<port>`, `X-Muse-Api-Key`, `server.execute(...)` dispatch, and `GET /events/wait` long-polling) so the real Minecraft JVM can talk to the Muse Custom Connector over Tailscale Funnel before adding synthetic player internals.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- Synthetic `ServerPlayer` entity, fake `Connection`, `.dat` persistence, and `join_world`/`leave_world` lifecycle (deferred to [m02-synthetic-player](../m02-synthetic-player/CONTEXT.md))
- Dynamic skins/usernames, singleplayer anti-pause, bed sleeping, HUD status, and `FtbTeamsAdapter` (deferred to [m03-coop-presence-ftb-teams](../m03-coop-presence-ftb-teams/CONTEXT.md))
- Reflex/combat/locomotion engine, storage graph, knowledge indexer, Lua Cobalt sandbox, and building (Phases 2–5)

## Next Step

Owner reviews [spec.md](spec.md) and approves before starting [02_deliver](../../stages/02_deliver/CONTEXT.md).
