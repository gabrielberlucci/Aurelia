# Spec - m01-neoforge-scaffold

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Deliver the buildable NeoForge 1.21.1 (Core + Client) project and embedded `BrainBridge` HTTP/OpenAPI server (see [decisions.md](../../_shared/decisions.md) and [api-contract.md](../../_shared/api-contract.md)):

- [ ] `./gradlew build` and `./gradlew test` succeed cleanly on Java 21 with NeoForge 1.21.1 (ModDevGradle), producing a mod JAR that loads on both Integrated Server (Singleplayer) and Dedicated Server without loading client-only classes on the server.
- [ ] On server startup, `BrainBridge` binds to `127.0.0.1:<port>` (default `8765`), auto-generates a secure `X-Muse-Api-Key` if unset in config, and stops cleanly on `ServerStoppingEvent` with no dangling threads or open sockets.
- [ ] All contract endpoints enforce `X-Muse-Api-Key` (`401` on missing/invalid key) and marshal world-touching work onto the Minecraft server thread via `server.execute(...)` + `CompletableFuture`.
- [ ] `GET /events/wait` supports `timeout` (`1–25s`, default `25`) and `since_id`, returning immediately when an event is queued (e.g., player chat) and cleanly on timeout (`timed_out: true`).
- [ ] `GET /openapi.yaml` serves a valid OpenAPI 3.0.3 schema compatible with the Muse Custom Connector and Sentinel, and `/muse status` + `/muse autonomy <off|assist|partner>` work in-game.

## 2. In Scope

- **NeoForge 1.21.1 Gradle Project:**
  - Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/*`), `settings.gradle`, `build.gradle` (NeoForge ModDevGradle `2.0.x`, Minecraft `1.21.1`, Java 21 toolchain, JUnit 5 test suite), and `gradle.properties`.
  - Mod metadata in `src/main/resources/META-INF/neoforge.mods.toml` (`modId = "aurelia"`, open-source MIT/Apache-2.0 metadata placeholder matching repo license).
  - Strict server-safe mod entrypoint (`dev.aurelia.AureliaMod`) and dist-isolated client entrypoint (`dev.aurelia.client.AureliaClientMod` annotated with `@Mod(value = AureliaMod.MOD_ID, dist = Dist.CLIENT)`).
- **Configuration & Commands:**
  - NeoForge `ModConfigSpec` (`aurelia-server.toml` / `aurelia-common.toml`): `bridge.enabled`, `bridge.host` (locked default `127.0.0.1`), `bridge.port` (default `8765`), `bridge.apiKey` (auto-generated random hex token on first boot if blank), `autonomy.defaultMode` (`off | assist | partner`, default `partner`), and `bridge.requestTimeoutMs`.
  - Brigadier `/muse` root command:
    - `/muse status` — prints bridge bind address, active state, autonomy mode, and companion session state (`offline` until `m02`).
    - `/muse autonomy <off|assist|partner>` — updates active autonomy policy and emits an `autonomy_changed` event.
- **Embedded `BrainBridge` HTTP/OpenAPI Server (`dev.aurelia.bridge`):**
  - Zero-extra-dependency HTTP server using JDK 21 `com.sun.net.httpserver.HttpServer` with Java 21 virtual threads (`Executors.newVirtualThreadPerTaskExecutor()`), reusing NeoForge/Minecraft's bundled Gson for JSON serialization.
  - Auth filter enforcing `X-Muse-Api-Key` (constant-time comparison) on all routes except `GET /health`.
  - `ServerExecutor` abstraction (`server.execute(...)` + `CompletableFuture` with timeout) so HTTP handlers are unit-testable offline with a fake executor.
  - Thread-safe `EventQueue` with bounded ring buffer, monotonically increasing `event_id`, and condition-based long-polling wake-up.
  - Server chat hook (`ServerChatEvent`) pushing `player_chat` events into `EventQueue`.
  - Phase 1 scaffold routes:
    - `GET /health` (unauthenticated liveness, mod version, server running status)
    - `GET /openapi.yaml` (serves bundled OpenAPI 3.0.3 contract for Phase 1)
    - `GET /events/wait` (`timeout`, `since_id` -> `{events, last_id, timed_out}`)
    - `POST /chat/send` (broadcasts system/companion chat message on server thread)
    - `PATCH /autonomy` (sets `off | assist | partner`, mirrors `/muse autonomy`)
    - `GET /world/state` (returns server/world metadata: dimension list, time, weather, online players, and `companion_online: false` placeholder ready for `m02`)
  - Structured JSON error responses (`{error, code}`) for `400`, `401`, `404`, `405`, `500`, and `503`.
- **Automated Tests:**
  - Offline JUnit 5 tests covering API key auth, `EventQueue` ordering and concurrent long-poll timeout/wake-up, HTTP route dispatching via fake `ServerExecutor`, autonomy validation, and OpenAPI schema presence.

## 3. Out of Scope

- Synthetic `ServerPlayer`, fake `Connection`, fixed UUID, `.dat` persistence, `POST /session/join`, `POST /session/leave`, `/muse tp`, and `/muse unstuck` (see [m02-synthetic-player](../m02-synthetic-player/spec.md)).
- Custom username/skin (`PATCH /identity`), NeoForge client custom payloads, anti-pause, bed sleeping, HUD status, and `FtbTeamsAdapter` (see [m03-coop-presence-ftb-teams](../m03-coop-presence-ftb-teams/spec.md)).
- `OpportunitySnapshot` generation and `POST /safety/request_confirmation` (Phase 2/3).
- Modifying or removing the Phase 0 PoC files under `poc/`.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `build.gradle`, `settings.gradle`, `gradle.properties`, `gradlew`, `gradlew.bat`, `gradle/wrapper/*` | create | NeoForge 1.21.1 ModDevGradle build and Java 21 toolchain |
| `src/main/resources/META-INF/neoforge.mods.toml` | create | NeoForge mod manifest (`aurelia`) |
| `src/main/resources/openapi/aurelia-phase1.yaml` | create | OpenAPI 3.0.3 schema for Phase 1 bridge routes |
| `src/main/java/dev/aurelia/AureliaMod.java` | create | Core server-safe mod entrypoint and server lifecycle wiring |
| `src/main/java/dev/aurelia/client/AureliaClientMod.java` | create | Dist-isolated optional client entrypoint |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | create | ModConfigSpec + first-boot API key generation |
| `src/main/java/dev/aurelia/command/MuseCommands.java` | create | `/muse status` and `/muse autonomy` Brigadier commands |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | create | Embedded JDK 21 `HttpServer` lifecycle, auth filter, and routing |
| `src/main/java/dev/aurelia/bridge/EventQueue.java` | create | Thread-safe bounded event queue with long-poll condition wake-up |
| `src/main/java/dev/aurelia/bridge/ServerExecutor.java` | create | Thread-safe `MinecraftServer#execute` + `CompletableFuture` adapter |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | create | Shared runtime state (autonomy mode, session/world snapshot hooks) |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | create | Offline JUnit 5 tests for auth, routes, and long-polling |
| `src/test/java/dev/aurelia/bridge/EventQueueTest.java` | create | Offline JUnit 5 tests for queue ordering, `since_id`, and concurrent wake-up |
| `.gitignore` | edit | Ignore Gradle build outputs (`.gradle/`, `build/`, `run/`, `.idea/`) |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**. Uses JDK 21's built-in `HttpServer` + virtual threads to stay lightweight inside the Minecraft JVM and avoid dependency conflicts in ~925-mod modpacks.
- Contract notes: adds operational routes `GET /health` and `GET /openapi.yaml` alongside [api-contract.md](../../_shared/api-contract.md) (consistent with `m00-bridge-poc`). All future Phase 1+ endpoints keep the exact paths in [api-contract.md](../../_shared/api-contract.md).

## 6. Verification Plan (for `02_deliver`)

1. Ensure JDK 21 is installed and available (`java -version`).
2. Run unit tests and full mod build:
   `./gradlew test build`
3. Launch local server/client dev run (`./gradlew runServer` or `./gradlew runClient`), verify mod loads with zero errors, and confirm `/muse status` and `/muse autonomy assist` work in-game.
4. Exercise live endpoints locally against `http://127.0.0.1:8765`: `GET /health` (`200`), unauthenticated `GET /world/state` (`401`), authenticated `GET /world/state` (`200`), `POST /chat/send`, `PATCH /autonomy`, and `GET /events/wait?timeout=5` waking immediately on in-game chat.
5. Validate workspace indexes and links:
   `python -I _tools/index.py _shared milestones && python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
