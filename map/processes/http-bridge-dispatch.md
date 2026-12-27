---
type: process
title: HTTP Bridge Dispatch
description: Authenticates REST requests on virtual threads, marshals world work to the server thread, and streams events
status: verified
verified: 2026-12-26 (commit e23f917 on main)
consumes: [../objects/core/brain-bridge-server.md, ../objects/core/bridge-state-and-events.md]
produces: [../objects/companion/session-manager.md, ../objects/core/bridge-state-and-events.md]
---

# http-bridge-dispatch

Authenticates an inbound HTTP request from Muse, validates JSON parameters on a JDK 21 virtual thread, marshals world mutations onto the Minecraft server thread, and returns JSON or wakes `/events/wait` long-pollers.

## Input -> Movement -> Output

An HTTPS request (forwarded from Tailscale Serve/Funnel to `localhost:8765`) enters `BrainBridgeServer` with `X-Muse-Api-Key`. The virtual-thread handler authenticates, parses/validates the body, submits world-touching work through `ServerExecutor` to `BridgeState.WorldOperations`, and awaits completion up to `requestTimeoutMs`. The server responds with structured JSON (or `400`/`401`/`405`/`409`/`503`) while any side effects append monotonic events to `EventQueue`.

## Why this shape

Touching `ServerLevel` or `SyntheticPlayer` directly from HTTP worker threads would corrupt Minecraft world state; marshaling through `ServerExecutor` keeps world access single-threaded while letting `/events/wait` block off-thread on virtual threads without stalling ticks.

## Steps

1. `BrainBridgeServer.handleRequest` serves unauthenticated `GET /health`, checks `X-Muse-Api-Key` via constant-time `isAuthorized`, and dispatches across 26 routes (`src/main/java/dev/aurelia/bridge/BrainBridgeServer.java:144-355`).
2. Read-only long-poll requests (`GET /events/wait`) block directly on `EventQueue.waitForEvents(sinceId, timeout)` (1–25s cap) without touching the server thread (`src/main/java/dev/aurelia/bridge/EventQueue.java:65-86`).
3. World-touching routes call `ServerExecutor.submit(...)`, which runs on `MinecraftServer::execute` (or synchronously via `ServerExecutor.direct` in unit tests) (`src/main/java/dev/aurelia/bridge/ServerExecutor.java:15-45`).
4. `AureliaMod.MinecraftWorldOperations` delegates each `BridgeState.WorldOperations` method to `CompanionSessionManager` or `AdapterRegistry` (`src/main/java/dev/aurelia/AureliaMod.java:216-366`).
5. Responses serialize to JSON; errors map to structured codes (`bad_request`, `companion_offline`, `service_unavailable`, `internal_error`) (`src/main/java/dev/aurelia/bridge/BrainBridgeServer.java:356-367`).

## If you change this

- **Hits:** `aurelia-openapi.yaml`, `BrainBridgeServer`, `BridgeState.WorldOperations`, `AureliaMod.MinecraftWorldOperations`, `BrainBridgeServerTest`.
- **Does not hit:** 20 TPS simulation controllers (`SurvivalReflexController`, `CombatController`, `LocomotionController`) unless a new action payload is added.

## Surfaces

| Surface | Role |
|---|---|
| Muse Cloud App (`muse.ai`) | HTTP client |
| `BrainBridgeServerTest` | offline verification harness |

## See

- Objects: [BrainBridgeServer](../objects/core/brain-bridge-server.md), [BridgeState and EventQueue](../objects/core/bridge-state-and-events.md), [AureliaMod](../objects/core/aurelia-mod.md)
- Source: [BrainBridgeServer.java](../../src/main/java/dev/aurelia/bridge/BrainBridgeServer.java), [ServerExecutor.java](../../src/main/java/dev/aurelia/bridge/ServerExecutor.java)
