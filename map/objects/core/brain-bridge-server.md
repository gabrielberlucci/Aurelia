---
type: object
title: BrainBridgeServer
description: Embedded JDK 21 virtual-thread HTTP/OpenAPI server exposing 46 routes (OpenAPI 1.0.0) to Muse
cluster: core
universe: live
status: verified
verified: 2026-12-27 (m14-player-vision-and-oss-polish)
entity: src/main/java/dev/aurelia/bridge/BrainBridgeServer.java
---

# BrainBridgeServer

Embedded HTTP/OpenAPI server ("BrainBridge") built on JDK 21 `HttpServer` and virtual threads that authenticates requests, parses JSON payloads, and marshals world-touching work onto the Minecraft server thread.

## Why this shape

Zero external HTTP dependencies avoid shadowing conflicts in ~925-mod packs; virtual threads let `/events/wait` long-poll concurrently without starving threads; injecting `ServerExecutor` and `BridgeState.WorldOperations` allows full offline HTTP unit testing (`BrainBridgeServerTest`).

## Shape

- Enforces `X-Muse-Api-Key` on every route except `GET /health` (`BrainBridgeServer.java:144-160`), with 1 MiB default max body size (`MAX_BODY_BYTES`), 4 MiB body cap on `POST /build/schematic/upload` (`MAX_SCHEMATIC_UPLOAD_BODY_BYTES`), and 1–25s long-poll cap (`BrainBridgeServer.java:42-46`).
- Serves `GET /openapi.yaml` directly from classpath resource `/openapi/aurelia-openapi.yaml` (`BrainBridgeServer.java:47,162-168`).
- Routes 46 HTTP paths (100% of `_shared/api-contract.md` + `/health` + `/openapi.yaml`) in `handleRequest`: health, openapi (`1.0.0`), session join/leave, events/wait (with `include_snapshot`, partner-mode `opportunity_snapshot`, and `player_view_shared`), chat/send, identity, adapters list/call, autonomy, world state/scan, `POST /vision/capture_player_view` (dispatched non-blockingly on server thread and awaited via `CompletableFuture` on the HTTP virtual thread), safety confirmation, 11 `/action/*` routes (including `/action/teleport`), memory/world GET+POST (including `skill_state` and `storage_terminals`), storage/search, container inspect/transfer, 4 `/knowledge/*` routes, 3 `/quests/*` routes (chapters, progress, claim), 3 `/skills/*` routes (`POST /skills/save`, `GET /skills/list`, `POST /skills/run`), and 7 `/build/*` routes (`POST /build/blueprint/create`, `POST /build/schematic/upload`, `GET /build/schematic/list`, `POST /build/bom`, `POST /build/preview`, `POST /build/execute`, `GET /build/checkpoint`). The 3 read-only knowledge endpoints and `include_storage: false` tree calls execute lock-free off the server tick thread.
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
