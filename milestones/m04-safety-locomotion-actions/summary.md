# Delivery Summary - m04-safety-locomotion-actions

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **SafetyGuard, FTB Chunks Protection & Interactive Confirmations:**
  - Added optional `FtbChunksAdapter` (`compileOnly` `ftb-chunks-neoforge:2101.1.25`, optional in `neoforge.mods.toml`, reflectively loaded in `AdapterRegistry` behind `ModList.get().isLoaded("ftbchunks")`) checking chunk claim ownership and FTB Teams ally permissions.
  - Added per-dimension `PlayerBlockTracker` (`SavedData` wired to `BlockEvent.EntityPlaceEvent` and `BlockEvent.BreakEvent`), built-in functional block checks, rare-item lock (`safety.rareItems` + `RARE`/`EPIC` rarity), and pure-Java `SafetyGuard` evaluation engine (hard-denying foreign FTB Chunks claims even when `/muse trust` is enabled).
  - Added pure-Java `ConfirmationManager` + `POST /safety/request_confirmation` with short IDs (`c1`, `c2`, ...), configurable TTL expiry, chat prompt broadcasting, `/muse confirm [id]`, `/muse deny [id]`, single-prompt direct `yes`/`no` chat reply handling, and `safety_confirmation_resolved` events.
  - Added `/muse trust [on|off|status]`, `/muse confirm [id]`, `/muse deny [id]`, and expanded `/muse status` to display trust state and active action.
- **20 TPS Action Engine & Bounded 3D World Scanner:**
  - Implemented `CompanionAction` and single-slot 20 TPS `ActionRunner` ticked inside `CompanionSessionManager#onServerTick`, publishing `action_started`, `action_completed`, `action_failed`, and `action_cancelled`, syncing HUD/overhead status labels, pausing non-critical actions on real-player chat (social interruption, cleared early on `POST /chat/send`), and halting immediately on `POST /action/stop`.
  - Implemented `WorldScanner` powering `POST /world/scan` with clamped radius (`1..locomotion.maxScanRadius`), exact block ID & category filters (`ores`, `containers`, `hazards`, `stations`, `portals`, `beds`, `logs`), nearby entity/vehicle/item reporting, distance sorting, and payload caps (`256` blocks, `64` entities) without force-loading chunks.
- **3D A* Pathfinder, Real-Time Locomotion, Flight Hierarchy & Core Actions:**
  - Built pure-Java `PathGrid` + bounded `AStarPathfinder` supporting flat walking, step-ups, safe drops, diagonal clearance, swimming/water exit, climbables, portal entry, and `SafetyGuard`-gated destructive mining/bridging/pillaring.
  - Built `FlightProvider` + `FlightHierarchy` (`CreativeFlightProvider` via `NeoForgeMod.CREATIVE_FLIGHT` at priority 100, plugin Jetpack slot at 75, `ElytraFlightProvider` at 50, `ScaffoldingFlightProvider` at 10).
  - Built `LocomotionController` (path following, stuck detection & replanning, boat/mount/minecart steering, portal entry, flight execution) and all core actions: `MoveAction` (`POST /action/move`), `FollowAction` (`POST /action/follow` with shared-boat boarding and portal following), `BoardVehicleAction` (`POST /action/board_vehicle`), `MineAction` (`POST /action/mine` with tool selection, survival break-time progression, and drop pickup), and `InteractAction` (`POST /action/interact`).
- **OpenAPI 3.1.0 & Offline Unit Tests:**
  - Replaced `aurelia-phase1.yaml` with `src/main/resources/openapi/aurelia-openapi.yaml` served at `GET /openapi.yaml` documenting all Phase 1 + `m04` endpoints and event types.
  - Added offline JUnit 5 suites (`AStarPathfinderTest`, `SafetyGuardTest`, `FlightHierarchyTest`) and extended `BrainBridgeServerTest` for all new routes.

## Files Created or Changed

- `src/main/java/dev/aurelia/safety/SafetyGuard.java` — pure-Java claim, player-block, functional-block, trust, confirmation, and rare-item decision engine
- `src/main/java/dev/aurelia/safety/PlayerBlockTracker.java` — per-dimension `SavedData` tracking real-player placed blocks
- `src/main/java/dev/aurelia/safety/ConfirmationManager.java` — interactive confirmation lifecycle, chat replies, TTL expiry, and event publishing
- `src/main/java/dev/aurelia/adapter/ftb/FtbChunksAdapter.java` — optional `ModList`-guarded FTB Chunks claim/ally permission adapter
- `src/main/java/dev/aurelia/provider/FlightProvider.java` — flight capability provider interface
- `src/main/java/dev/aurelia/provider/FlightHierarchy.java` — priority registry plus Creative Flight, Elytra, and Scaffolding providers
- `src/main/java/dev/aurelia/locomotion/PathGrid.java` — pure-Java 3D grid and `SafetyPredicate` abstraction
- `src/main/java/dev/aurelia/locomotion/AStarPathfinder.java` — bounded 3D A* pathfinder with optional destructive transitions
- `src/main/java/dev/aurelia/locomotion/LocomotionController.java` — 20 TPS path follower, boat/mount steering, portal traversal, stuck recovery, and flight execution
- `src/main/java/dev/aurelia/locomotion/WorldScanner.java` — bounded 3D block/POI/entity scanner for `POST /world/scan`
- `src/main/java/dev/aurelia/action/CompanionAction.java` — interruptible server-tick action contract
- `src/main/java/dev/aurelia/action/ActionRunner.java` — single-slot 20 TPS action runner with lifecycle events, HUD sync, and social interruption
- `src/main/java/dev/aurelia/action/MoveAction.java` — executes `POST /action/move`
- `src/main/java/dev/aurelia/action/FollowAction.java` — executes `POST /action/follow` (dynamic replanning, shared boats, portal follow)
- `src/main/java/dev/aurelia/action/BoardVehicleAction.java` — executes `POST /action/board_vehicle` (mount/dismount)
- `src/main/java/dev/aurelia/action/MineAction.java` — executes `POST /action/mine` (survival break progression, tool selection, `SafetyGuard`)
- `src/main/java/dev/aurelia/action/InteractAction.java` — executes `POST /action/interact` on blocks and entities
- `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` — added optional `ChunkClaimProvider` capability interface
- `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` — registered `FtbChunksAdapter` reflectively and added isolated `checkChunkClaim(...)`
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `[safety]` and `[locomotion]` configuration sections
- `src/main/java/dev/aurelia/command/MuseCommands.java` — added `/muse trust`, `/muse confirm`, `/muse deny`, and updated `/muse status`
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — wired `SafetyGuard`, `ConfirmationManager`, `FlightHierarchy`, `LocomotionController`, `ActionRunner`, `WorldScanner`, and chat confirmation/interruption hooks
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added `trustedMode`, active action summary, and `m04` `WorldOperations` request records/callbacks
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — added `/world/scan`, `/safety/request_confirmation`, `/action/move`, `/action/follow`, `/action/board_vehicle`, `/action/mine`, `/action/interact`, `/action/stop`, and updated OpenAPI resource path
- `src/main/java/dev/aurelia/AureliaMod.java` — registered block place/break listeners for `PlayerBlockTracker` and wired new `WorldOperations`
- `src/main/resources/openapi/aurelia-openapi.yaml` — OpenAPI 3.1.0 schema superseding `aurelia-phase1.yaml` (removed)
- `build.gradle` & `src/main/templates/META-INF/neoforge.mods.toml` — added optional `compileOnly` `ftb-chunks-neoforge:2101.1.25` and optional mod metadata
- `src/test/java/dev/aurelia/locomotion/AStarPathfinderTest.java`, `src/test/java/dev/aurelia/safety/SafetyGuardTest.java`, `src/test/java/dev/aurelia/provider/FlightHierarchyTest.java`, `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — offline JUnit 5 test coverage

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `./gradlew test build --rerun-tasks`: `BUILD SUCCESSFUL`, 44/44 JUnit 5 unit tests passing.
  - Vanilla Dedicated Server (`./gradlew runServer`, no FTB Chunks): zero errors, `ftbteams` and `ftbchunks` cleanly unloaded, all `m04` endpoints verified live (scan, water move, 1.48s survival mine + drop pickup, lever interact, mid-action stop, `SafetyGuard` deny + `request_confirmation` + `/muse confirm` + `/muse trust`, boat board/row/dismount, and `CreativeFlightProvider` via `neoforge:creative_flight`).
  - Live FTB Chunks 2101.1.25 + FTB Teams 2101.1.12 verification: both adapters active, foreign claim hard-denied even with `/muse trust on`, own claim mine/interact succeeded with `/muse trust off`.
  - Live Singleplayer (`./gradlew runClient` into `AureliaTest` with FTB Chunks/Teams/Library/Architectury): both adapters active, `world_paused=false`, `POST /action/follow` tracked real player `Dev` from `6.81` blocks down to `1.72` blocks.
  - `python -I _tools/index.py _shared milestones && python -I _tools/links.py`: `0 broken` links.

## Deviations & Follow-Ups

- Deviations from `spec.md`: none.
- Follow-ups for next milestones:
  - `m05`: 20 TPS survival reflexes (lava/fire/drowning escape, eating, Spice of Life), attribute-driven combat, `SpellProvider`, `POST /action/equip`, `POST /action/craft`, `POST /action/trade`, Enchanting Table, and Anvil.
  - `m06`: Per-world spatial memory, Base Chest Map, generic `mayPlace` container introspection, `StorageProvider`, and `UpgradeUiProvider`.
  - `m07`: Remaining Wave 1 adapters (`CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, `WaystonesAdapter`), `TeleportProvider`, and `POST /adapters/call`.
