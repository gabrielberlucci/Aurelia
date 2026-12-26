# Spec - m04-safety-locomotion-actions

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Deliver the Phase 2 safety, world-scanning, action-execution, and 3D locomotion backbone on top of Phase 1 (`m03-coop-presence-ftb-teams`) per [decisions.md](../../_shared/decisions.md), [subsystems-core.md](../../_shared/subsystems-core.md), [adapters.md](../../_shared/adapters.md), and [api-contract.md](../../_shared/api-contract.md):

- [ ] `SafetyGuard` actively protects foreign **FTB Chunks** claims (via optional `FtbChunksAdapter` guarded by `ModList.get().isLoaded("ftbchunks")`), player-placed/base blocks, and configured rare items; `/muse trust <on|off|status>` toggles trusted mode, and `POST /safety/request_confirmation` supports interactive player approval/denial (`/muse confirm` / `/muse deny` or chat reply) with event publication and expiry.
- [ ] `ActionRunner` ticks one active interruptible action at 20 TPS, emits structured lifecycle events (`action_started`, `action_completed`, `action_failed`, `action_cancelled`), updates Muse's HUD/overhead status label, pauses non-critical actions on real-player chat (social interruption), and stops immediately on `POST /action/stop`.
- [ ] `POST /world/scan` returns bounded, tick-safe 3D perception around Muse (or a requested center): notable blocks/POIs (ores, containers, stations, portals, hazards, optional block filters) and nearby entities (players, mobs, vehicles/mounts, items).
- [ ] Pure-Java 3D A* pathfinder + real-time locomotion controller move Muse across terrain (walking, jumping, safe drops, swimming, ladders/vines, dimensional portals) and support configurable **destructive pathfinding** (mining obstructing blocks and bridging/pillaring with cheap blocks) strictly gated by `SafetyGuard`.
- [ ] `POST /action/move`, `POST /action/follow`, `POST /action/board_vehicle`, `POST /action/mine`, and `POST /action/interact` execute authentic Survival actions (including boarding/rowing boats alongside players, riding mounts/minecarts, survival break-time block mining with tool selection, and authentic block/entity right-click interaction).
- [ ] `FlightProvider` hierarchy (`CREATIVE_FLIGHT` via `NeoForgeMod.CREATIVE_FLIGHT` -> plugin Jetpack slot -> Elytra glide/boost -> Scaffolding/pillaring fallback) integrates cleanly into locomotion when `allow_flight` is enabled.
- [ ] Dedicated server and vanilla Singleplayer runs remain 100% error-free when FTB Chunks is absent.

## 2. In Scope

- **`SafetyGuard`, Player Block Protection, Rare-Item Lock & `FtbChunksAdapter`:**
  - Optional `FtbChunksAdapter` (`modId = "ftbchunks"`, `compileOnly` in `build.gradle`, optional in `neoforge.mods.toml`, registered reflectively in `AdapterRegistry`): checks chunk claim ownership and FTB Team ally permissions; safely reports unloaded when FTB Chunks is absent.
  - `PlayerBlockTracker`: listens to `BlockEvent.EntityPlaceEvent` / `BlockEvent.BreakEvent` for real players and persists protected player-placed block coordinates per world (using NeoForge `SavedData`) plus built-in functional block checks (chests, barrels, furnaces, beds, beacons, shulker boxes, crafting/enchanting tables, etc.).
  - `RareItemGuard`: flags protected items (configured `safety.rareItems` list + high-rarity `Rarity.RARE`/`EPIC` items) against unapproved spending/dropping.
  - `SafetyGuard` decision engine: hard-denies edits inside foreign FTB Chunks claims; gates player-placed/functional block modification and rare-item consumption behind `/muse trust` or an approved confirmation token.
  - Confirmation manager + `POST /safety/request_confirmation`: creates a pending confirmation with short ID and TTL (`safety.confirmationTimeoutSeconds`, default `60`), broadcasts a clear chat prompt, resolves via `/muse confirm [id]`, `/muse deny [id]`, or direct chat reply (`yes`/`no`) when a single prompt is active, and publishes `safety_confirmation_resolved` to `EventQueue`.
  - `/muse trust [on|off|status]`, `/muse confirm [id]`, and `/muse deny [id]` added to `MuseCommands`; `/muse status` displays current trust state and active action.
- **20 TPS Action Engine (`dev.aurelia.action`):**
  - `CompanionAction` contract and `ActionRunner` ticked inside `CompanionSessionManager#onServerTick`.
  - Single active action slot with clean cancellation when replaced or when `POST /action/stop` is called.
  - Social interruption: when a real player sends chat, non-critical actions enter a short pause window (e.g., `60` ticks / 3s, cleared early on `POST /chat/send`) while Muse faces the speaker.
  - Syncs descriptive status text (`moving`, `following`, `mining`, `interacting`, `flying`, `idle`) through `CompanionCoopHandler` / `StatusSyncPayload`.
- **Bounded 3D World Scanner (`POST /world/scan`):**
  - Accepts optional `center` (`{x, y, z}`), `radius` (clamped to `1..locomotion.maxScanRadius`, default `16`, max `48`), `block_filters` (exact block IDs or categories like `ores`, `containers`, `hazards`, `stations`, `portals`, `beds`), and `include_entities` (default `true`).
  - Caps returned block/entity entries (e.g., `256` blocks, `64` entities) sorted by distance to protect TPS and payload size.
- **3D A* Pathfinder, Locomotion & `FlightProvider` (`dev.aurelia.locomotion` + `dev.aurelia.provider`):**
  - `PathGrid` + `AStarPathfinder` in pure Java (testable offline): bounded by `locomotion.maxPathNodes` (default `2048`), supports walk, step-up, safe drop (`<= 3` blocks without water/flight), diagonal clearance, swimming/water exit, climbables, and optional destructive transitions (`BREAK` obstructing non-protected blocks, `PLACE` cheap disposable bridge/pillar blocks such as dirt/cobblestone/netherrack) gated by a `SafetyPredicate`.
  - `LocomotionController`: steers `SyntheticPlayer` along path nodes with authentic velocity, jumping, sprinting (when food > 6), swimming, stuck detection + automatic replanning, and Nether/End portal entry traversal.
  - `FlightProvider` interface (`id()`, `priority()`, `isAvailable(SyntheticPlayer)`, `canHover()`, `fuelRatio(SyntheticPlayer)`, `tickToward(SyntheticPlayer, Vec3 target)`) + `FlightHierarchy` registry:
    - `CreativeFlightProvider` (priority `100`): activates when `NeoForgeMod.CREATIVE_FLIGHT` (`player.mayFly()`) is granted by Creative mode or modded flight items/effects.
    - `ElytraFlightProvider` (priority `50`): activates when wearing non-broken Elytra with clear vertical takeoff/glide path and optional Firework Rocket boost + landing flare.
    - `ScaffoldingFlightProvider` (priority `10`): controlled vertical/gap traversal using scaffolding or cheap disposable blocks (`SafetyGuard`-checked).
- **Core World Action Endpoints:**
  - `POST /action/move` — target `{x, y, z}`, optional `tolerance` (default `1.5`), `destructive` (defaults to `safety.destructivePathfinding`), `allow_flight` (default `true`), `sprint` (default `true`).
  - `POST /action/follow` — target by `player` (username/UUID) or `entity_id`, `min_distance` (default `2.5`), `max_distance` (default `6.0`), `destructive`, `allow_flight`; auto-boards the target's boat if they ride one with an open seat and follows into nearby portals.
  - `POST /action/board_vehicle` — board by `entity_id` or `type` (`boat` | `minecart` | `mount` | `any`) within search radius, or `dismount: true`; when steering a boat/mount, `POST /action/move` drives the vehicle toward target coordinates.
  - `POST /action/mine` — target `{x, y, z}` (or list of up to `16` block positions), optional `require_tool` (default `false`); navigates within survival reach (`<= 4.5` blocks), validates `SafetyGuard`, selects best matching tool from hotbar/inventory, mines using authentic survival break-time progression + `ServerPlayerGameMode#destroyBlock`, and collects drops.
  - `POST /action/interact` — target `{x, y, z}` (with optional `face`, `hand`, `sneak`) or `entity_id`; navigates within reach, checks `SafetyGuard` when modifying protected blocks, and invokes authentic `ServerPlayerGameMode#useItemOn` / `Player#interactOn`.
  - `POST /action/stop` — cancels the active action immediately and reports the stopped action ID/type.
- **OpenAPI Schema & Automated Tests:**
  - Rename/update bundled OpenAPI schema to `src/main/resources/openapi/aurelia-openapi.yaml` (still served at `GET /openapi.yaml`) documenting all Phase 1 + `m04` endpoints and event types.
  - Offline JUnit 5 tests covering A* pathfinding (flat, vertical, swim, destructive vs protected blocks, node-budget cap), `SafetyGuard` (claims, player blocks, trust bypass, rare items, confirmation lifecycle), `FlightHierarchy` priority selection, and `BrainBridgeServer` validation/routing for all new endpoints.

## 3. Out of Scope

- Survival reflexes (lava/fire/drowning escape, auto-eat, Spice of Life variety, potion/totem, emergency retreat) — `m05`.
- Real-time attribute-based combat (`ItemAttributeModifiers` + Apothic Attributes), `SpellProvider`, `POST /action/equip`, `POST /action/cast_spell`, `POST /action/craft`, `POST /action/trade`, Enchanting Table, and Anvil — `m05`.
- World spatial memory (`GET/POST /memory/world`), Base Chest Map, `POST /container/inspect`, `POST /container/transfer`, `StorageProvider`, `GET /storage/search`, and `UpgradeUiProvider` — `m06`.
- `CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, `WaystonesAdapter`, `TeleportProvider`, `POST /action/teleport`, and `POST /adapters/call` — `m07`.
- Wave 2 `JetpackAdapter` (`Iron Jetpacks` / Mekanism) — Phase 5.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/safety/SafetyGuard.java` | create | Evaluates FTB Chunks claims, player-placed/functional blocks, rare items, trust mode, and confirmation tokens |
| `src/main/java/dev/aurelia/safety/PlayerBlockTracker.java` | create | Tracks real-player placed blocks per world via `SavedData` |
| `src/main/java/dev/aurelia/safety/ConfirmationManager.java` | create | Manages pending chat confirmations (`/muse confirm` / `deny`, chat replies, TTL expiry) |
| `src/main/java/dev/aurelia/adapter/ftb/FtbChunksAdapter.java` | create | Optional `ModList`-guarded FTB Chunks claim/ally permission adapter |
| `src/main/java/dev/aurelia/provider/FlightProvider.java` | create | Category provider interface for locomotion flight hierarchy |
| `src/main/java/dev/aurelia/provider/FlightHierarchy.java` | create | Resolves highest-priority available `FlightProvider` (`CREATIVE_FLIGHT` -> Jetpack -> Elytra -> Scaffolding) |
| `src/main/java/dev/aurelia/locomotion/PathGrid.java` | create | Pure-Java world grid abstraction + block passability/hazard/protection queries |
| `src/main/java/dev/aurelia/locomotion/AStarPathfinder.java` | create | Bounded 3D A* pathfinder (walk, jump, drop, swim, climb, destructive break/bridge) |
| `src/main/java/dev/aurelia/locomotion/LocomotionController.java` | create | 20 TPS path follower, boat/mount steering, portal traversal, stuck recovery, and flight execution |
| `src/main/java/dev/aurelia/locomotion/WorldScanner.java` | create | Bounded 3D block/POI/entity perception service for `POST /world/scan` |
| `src/main/java/dev/aurelia/action/CompanionAction.java` | create | Interruptible server-tick action interface and result model |
| `src/main/java/dev/aurelia/action/ActionRunner.java` | create | Single-slot 20 TPS action scheduler, event emitter, HUD status sync, and social interruption |
| `src/main/java/dev/aurelia/action/MoveAction.java` | create | Executes `POST /action/move` using `LocomotionController` and `FlightHierarchy` |
| `src/main/java/dev/aurelia/action/FollowAction.java` | create | Executes `POST /action/follow` with dynamic replanning, boat sharing, and portal follow |
| `src/main/java/dev/aurelia/action/MineAction.java` | create | Executes `POST /action/mine` with `SafetyGuard`, best-tool selection, and survival break progression |
| `src/main/java/dev/aurelia/action/InteractAction.java` | create | Executes `POST /action/interact` on blocks and entities within survival reach |
| `src/main/java/dev/aurelia/action/BoardVehicleAction.java` | create | Executes `POST /action/board_vehicle` (mount/dismount boats, minecarts, horses, modded mounts) |
| `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` | edit | Register `FtbChunksAdapter` reflectively and expose optional claim-permission lookup |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[safety]` (`destructivePathfinding`, `confirmationTimeoutSeconds`, `rareItems`) and `[locomotion]` (`maxPathNodes`, `maxScanRadius`) sections |
| `src/main/java/dev/aurelia/command/MuseCommands.java` | edit | Add `/muse trust`, `/muse confirm`, `/muse deny`, and include trust/action info in `/muse status` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Wire `SafetyGuard`, `ActionRunner`, `WorldScanner`, `FlightHierarchy`, block tracking, and chat confirmation handling |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Track `trustedMode`, active action summary, and add new `WorldOperations` callbacks |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Add `/world/scan`, `/safety/request_confirmation`, `/action/move`, `/action/follow`, `/action/board_vehicle`, `/action/mine`, `/action/interact`, `/action/stop` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Register block place/break listeners for `PlayerBlockTracker` and wire new `WorldOperations` |
| `src/main/resources/openapi/aurelia-openapi.yaml` | create | Updated OpenAPI 3.1 schema superseding `aurelia-phase1.yaml` (remove old file) |
| `build.gradle` & `src/main/templates/META-INF/neoforge.mods.toml` | edit | Add optional `compileOnly` `ftb-chunks-neoforge` dependency and optional mod metadata |
| `src/test/java/dev/aurelia/locomotion/AStarPathfinderTest.java` | create | JUnit 5 tests for 3D A* (walk, jump, drop, swim, destructive break/place, safety-blocked cells, node budget) |
| `src/test/java/dev/aurelia/safety/SafetyGuardTest.java` | create | JUnit 5 tests for claim protection, player-block gating, `/muse trust`, rare items, and confirmations |
| `src/test/java/dev/aurelia/provider/FlightHierarchyTest.java` | create | JUnit 5 tests for `FlightProvider` priority ordering and fallback |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add endpoint validation and routing tests for `/world/scan`, `/safety/request_confirmation`, and `/action/*` |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**.
- Contract alignment: implements `POST /world/scan`, `POST /safety/request_confirmation`, `POST /action/move`, `POST /action/follow`, `POST /action/board_vehicle`, `POST /action/mine`, `POST /action/interact`, and `POST /action/stop` from [api-contract.md](../../_shared/api-contract.md), plus `FlightProvider` and `FtbChunksAdapter` from [adapters.md](../../_shared/adapters.md).
- Dedicated server & mod-absence safety: all new `m04` classes are strictly server-safe (no client class imports); FTB Chunks is strictly `compileOnly` and reflection-loaded behind `ModList.get().isLoaded("ftbchunks")`.

## 6. Verification Plan (for `02_deliver`)

1. Run offline unit tests and full build:
   `./gradlew test build`
2. Launch `./gradlew runServer` (Dedicated Server, vanilla without FTB Chunks):
   - Confirm zero client-class/mixin or missing-mod errors; `GET /adapters/list` reports `ftbchunks` unloaded cleanly.
   - Join Muse (`POST /session/join`), call `POST /world/scan`, and verify structured blocks/entities/hazards return within bounds.
   - Test `POST /action/move` across terrain and water, `POST /action/mine` on natural stone/logs (authentic break time + drop pickup), `POST /action/interact` on a lever/door, and `POST /action/stop` mid-action.
   - Test `SafetyGuard`: place a player block -> verify destructive `mine`/`move` refuses without trust, succeeds after `/muse trust on` or `POST /safety/request_confirmation` + `/muse confirm`.
   - Test `POST /action/board_vehicle` with a nearby boat + `POST /action/move` rowing, and verify `CreativeFlightProvider` when `CREATIVE_FLIGHT` is granted.
3. Launch `./gradlew runClient` (Singleplayer with **FTB Chunks** + FTB Teams/Library/Architectury in `run/mods/`):
   - Confirm `GET /adapters/list` reports both `ftbteams` and `ftbchunks` active.
   - Verify Muse can mine/interact inside her shared FTB Team claim and is hard-blocked from breaking blocks in a foreign claim.
   - Verify `POST /action/follow` tracks the real player across terrain, pauses briefly on chat (social interruption), and boards a shared boat when available.
4. Validate workspace indexes and links:
   `python -I _tools/index.py _shared milestones && python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
