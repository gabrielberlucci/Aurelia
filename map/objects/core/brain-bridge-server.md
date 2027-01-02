---
type: object
title: BrainBridgeServer
description: Embedded JDK 21 virtual-thread HTTP/OpenAPI server exposing 67 paths / 68 routes (OpenAPI 1.14.0) to Muse
cluster: core
universe: live
status: verified
verified: 2027-01-02 (commit 8d66e03 on main)
entity: src/main/java/dev/aurelia/bridge/BrainBridgeServer.java
---

# BrainBridgeServer

Embedded HTTP/OpenAPI server ("BrainBridge") built on JDK 21 `HttpServer` and virtual threads that authenticates requests, parses JSON payloads, and marshals world-touching work onto the Minecraft server thread.

## Why this shape

Zero external HTTP dependencies avoid shadowing conflicts in ~925-mod packs; virtual threads let `/events/wait` long-poll concurrently without starving threads; injecting `ServerExecutor` and `BridgeState.WorldOperations` allows full offline HTTP unit testing (`BrainBridgeServerTest`).

## Shape

- Enforces `X-Muse-Api-Key` on every route except `GET /health` (`BrainBridgeServer.java:162-177`), with 1 MiB default max body size (`MAX_BODY_BYTES`), 4 MiB body cap on `POST /build/schematic/upload` (`MAX_SCHEMATIC_UPLOAD_BODY_BYTES`), and `0–90s` long-poll range (default `55s`; `0` = non-blocking check) (`BrainBridgeServer.java:63-65`).
- Serves `GET /openapi.yaml` directly from classpath resource `/openapi/aurelia-openapi.yaml` with `ETag` (quoted SHA-256 `schema_hash`) and `Cache-Control: no-store` (`BrainBridgeServer.java:68,208-216`), and surfaces `schema_version`, `schema_hash`, `openapi_path`, and canonical `BridgeInstructions.SERVER_INSTRUCTIONS` (`server_instructions`) on `GET /health` and `POST /session/join`.
- Routes 67 HTTP paths / 68 method+path routes (100% of `_shared/api-contract.md`) in `handleRequest`: health, openapi (`1.21.0`), session join/leave, events/wait (`mode=important|chat|all`, `include_telemetry`, `chat_events`, `last_chat_id`, `suppressed_telemetry_count`, `include_snapshot`, partner-mode `opportunity_snapshot`, `player_view_shared`, `player_item_transfer`, `companion_respawned`, `companion_rescued`, and `mod_api_*` events), chat/send, status, identity, adapters list/call, `GET /mod_api/approvals`, autonomy, world state/scan/inspect_block/inspect_block_api/invoke_block_api, `POST /vision/capture_player_view`, safety confirmation, 24 `/action/*` routes (including `/action/teleport`, `/action/command`, `/action/commands`, `/action/look`, `/action/use_item`, `/action/hotbar`, `/action/sleep`, `/action/respawn`, `/action/rescue`, `/action/input`, and `hit_offset` on `/action/interact`), memory/world GET+POST, storage/search, container inspect/click_button/transfer, 4 `/knowledge/*` routes, 3 `/quests/*` routes, 3 `/skills/*` routes, and 7 `/build/*` routes. Maps both `companion_offline:` and `companion_dead:` errors from `executeOnServer` to HTTP 409 with their respective error codes.
- Feeds `BridgeState.brainActivityTracker()` on every authenticated request (`onHttpActivity`), wraps `GET /events/wait` with `onWaitEntered`/`onWaitExited`, hooks `POST /session/join`/`leave`, and implements `POST /status` (`operationId: updateCompanionStatus`) for explicit status labels with TTL and `clear_on_wait`.
- `ServerExecutor` (`ServerExecutor.java:10-46`) abstracts `MinecraftServer::execute` vs `ServerExecutor.direct` in tests.

Citations: `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java:1-3009`, `src/main/java/dev/aurelia/bridge/BrainActivityTracker.java:1-360`, `src/main/java/dev/aurelia/bridge/ServerExecutor.java:10-46`, `src/main/resources/openapi/aurelia-openapi.yaml:1-60`

## Connected to

- **owns:** `HttpServer`, virtual-thread `ExecutorService`, loaded `aurelia-openapi.yaml` bytes
- **owned-by:** [AureliaMod](aurelia-mod.md)
- **joins:** [BridgeState and EventQueue](bridge-state-and-events.md), `ServerExecutor`, `aurelia-openapi.yaml`
- **looks-like-but-is-not:** `poc/bridge-mock/server.py` (historical Phase 0 Python mock in `leftover` universe)

## If you change this

- **Hits:** `src/main/resources/openapi/aurelia-openapi.yaml`, [BridgeState.WorldOperations](bridge-state-and-events.md), `BrainActivityTracker`, `AureliaMod.MinecraftWorldOperations`, `BrainBridgeServerTest`, and `_shared/api-contract.md`.
- **Does not hit:** Minecraft world ticking or `SyntheticPlayer` internals directly (all world work crosses `ServerExecutor` + `WorldOperations`).

## Surfaces

| Surface | Role |
|---|---|
| Muse Cloud App (`muse.ai` via Tailscale Serve / Funnel) | reads/writes REST endpoints |
| `BrainBridgeServerTest` | exercises routes offline with `ServerExecutor.direct` |

## See

- Source: [BrainBridgeServer.java](../../../src/main/java/dev/aurelia/bridge/BrainBridgeServer.java)
- Executor: [ServerExecutor.java](../../../src/main/java/dev/aurelia/bridge/ServerExecutor.java)
- OpenAPI: [aurelia-openapi.yaml](../../../src/main/resources/openapi/aurelia-openapi.yaml)
- Tests: [BrainBridgeServerTest.java](../../../src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java)
