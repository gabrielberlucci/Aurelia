---
type: object
title: BrainBridgeServer
description: Embedded JDK 21 virtual-thread HTTP/OpenAPI server exposing 26 routes to Muse
cluster: core
universe: live
status: verified
verified: 2026-12-26 (commit e23f917 on main)
entity: src/main/java/dev/aurelia/bridge/BrainBridgeServer.java
---

# BrainBridgeServer

Embedded HTTP/OpenAPI server ("BrainBridge") built on JDK 21 `HttpServer` and virtual threads that authenticates requests, parses JSON payloads, and marshals world-touching work onto the Minecraft server thread.

## Why this shape

Zero external HTTP dependencies avoid shadowing conflicts in ~925-mod packs; virtual threads let `/events/wait` long-poll concurrently without starving threads; injecting `ServerExecutor` and `BridgeState.WorldOperations` allows full offline HTTP unit testing (`BrainBridgeServerTest`).

## Shape

- Enforces `X-Muse-Api-Key` on every route except `GET /health` (`BrainBridgeServer.java:144-160`), with 1 MiB max body size (`MAX_BODY_BYTES`) and 1–25s long-poll cap (`BrainBridgeServer.java:42-46`).
- Serves `GET /openapi.yaml` directly from classpath resource `/openapi/aurelia-openapi.yaml` (`BrainBridgeServer.java:47,162-168`).
- Routes 26 HTTP paths in `handleRequest` (`BrainBridgeServer.java:161-355`): health, openapi, session join/leave, events/wait, chat/send, identity, adapters list/call, autonomy, world state/scan, safety confirmation, 10 `/action/*` routes, memory/world GET+POST, storage/search, container inspect/transfer.
- `ServerExecutor` (`ServerExecutor.java:10-46`) abstracts `MinecraftServer::execute` vs `ServerExecutor.direct` in tests.

Citations: `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java:40-367`, `src/main/java/dev/aurelia/bridge/ServerExecutor.java:10-46`, `src/main/resources/openapi/aurelia-openapi.yaml:1`

## Connected to

- **owns:** `HttpServer`, virtual-thread `ExecutorService`, loaded `aurelia-openapi.yaml` bytes
- **owned-by:** [AureliaMod](aurelia-mod.md)
- **joins:** [BridgeState and EventQueue](bridge-state-and-events.md), `ServerExecutor`, `aurelia-openapi.yaml`
- **looks-like-but-is-not:** `poc/bridge-mock/server.py` (historical Phase 0 Python mock in `leftover` universe)

## If you change this

- **Hits:** `src/main/resources/openapi/aurelia-openapi.yaml`, [BridgeState.WorldOperations](bridge-state-and-events.md), `AureliaMod.MinecraftWorldOperations`, `BrainBridgeServerTest`, and `_shared/api-contract.md`.
- **Does not hit:** Minecraft world ticking or `SyntheticPlayer` internals directly (all world work crosses `ServerExecutor` + `WorldOperations`).

## Surfaces

| Surface | Role |
|---|---|
| Muse Cloud App (`muse.ai` via Tailscale Funnel) | reads/writes REST endpoints |
| `BrainBridgeServerTest` | exercises routes offline with `ServerExecutor.direct` |

## See

- Source: [BrainBridgeServer.java](../../../src/main/java/dev/aurelia/bridge/BrainBridgeServer.java)
- Executor: [ServerExecutor.java](../../../src/main/java/dev/aurelia/bridge/ServerExecutor.java)
- OpenAPI: [aurelia-openapi.yaml](../../../src/main/resources/openapi/aurelia-openapi.yaml)
- Tests: [BrainBridgeServerTest.java](../../../src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java)
