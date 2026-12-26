pass

# Verification Log - m03-coop-presence-ftb-teams

Executed on 2026-12-26 against NeoForge `21.1.268` / Minecraft `1.21.1` / OpenJDK `21.0.13`.

## 1. Unit Tests & Full Mod Build

Command:
```powershell
.\gradlew.bat test build --console=plain
```

Result: `BUILD SUCCESSFUL` — **31/31** JUnit 5 tests passed (0 failures, 0 errors, 0 skipped):
- `dev.aurelia.adapter.AdapterRegistryTest`: 3/3 passed (`ModList` gating, factory & lifecycle exception isolation, `GET /adapters/list` serialization)
- `dev.aurelia.bridge.BrainBridgeServerTest`: 11/11 passed (including `PATCH /identity`, `GET /adapters/list`, and `world_paused` reporting on `/world/state` and `/events/wait`)
- `dev.aurelia.bridge.EventQueueTest`: 4/4 passed
- `dev.aurelia.player.IdentityStoreTest`: 4/4 passed
- `dev.aurelia.player.IdentityValidationTest`: 5/5 passed (username 3-16 `[A-Za-z0-9_]`, `slim`/`classic` model enum, `64x64` PNG header/IHDR/size cap, URL scheme/host, Mojang username, mutual exclusion)
- `dev.aurelia.player.WorldStateSerializerTest`: 4/4 passed

## 2. Dedicated Server Zero-Error Check (Vanilla, No FTB Teams)

Command:
```powershell
.\gradlew.bat runServer --console=plain
```

Observed results:
- Clean startup under `Env=SERVER` with `aurelia.mixins.json` (only common `SleepStatusMixin` loaded; all `client.*` mixins skipped with zero client-class or mixin errors).
- `GET /adapters/list` returned `ftbteams` as `mod_loaded: false, active: false, error: null` (`active_count: 0, total_count: 1`).
- `POST /session/join` spawned Muse with fixed UUID `e29c0085-328d-4ded-8410-d4ab7669df3e` (`restored_from_save: true`).
- `PATCH /identity` with `username: "MuseV3"`, `model: "slim"`, and a valid `64x64` PNG base64 returned `200 OK`, preserved the fixed UUID, persisted to `run/config/muse_identity.json`, and updated `GET /world/state` (`companion.username: "MuseV3"`, `online_players: ["MuseV3"]`, `world_paused: false`).
- `PATCH /identity` with invalid username `"x"` returned `400 Bad Request`.
- `POST /chat/send` with `status: "thinking..."` returned `200 OK` (`sender: "MuseV3"`).
- `GET /events/wait?since_id=0&timeout=1` returned `world_paused: false` and recorded `companion_joined`, `identity_updated`, and `companion_chat`.
- `POST /session/leave` saved and disconnected cleanly; zero `ERROR` or `Exception` entries in `run/logs/latest.log`.

## 3. Singleplayer Client + FTB Teams Live Verification

Environment: `run/mods/` containing `ftb-teams-neoforge-2101.1.12.jar`, `ftb-library-neoforge-2101.1.41.jar`, and `architectury-neoforge-13.0.12.jar`; Singleplayer world `AureliaTest` (`client.antiPause = true`).

Observed results:
- `Aurelia 0.1.0 initialized (server-safe core)` and `Aurelia 0.1.0 client module initialized (anti-pause, skin cache, status HUD)` with all 4 mixins (`SleepStatusMixin`, `MinecraftAntiPauseMixin`, `AbstractClientPlayerSkinMixin`, `PlayerInfoSkinMixin`) loaded and zero errors.
- `AdapterRegistry` logged: `Loaded adapter ftbteams (mod=ftbteams, capabilities=[party_auto_create, party_auto_invite, party_auto_join])`.
- `GET /adapters/list` reported `ftbteams` as `mod_loaded: true, active: true, error: null` (`active_count: 1, total_count: 1`).
- On `POST /session/join`, `FtbTeamsAdapter` automatically created party `Dev_s_Party#15817082` for host `Dev`, invited Muse, and joined her:
  - `FtbTeamsAdapter: created FTB Teams party 'Dev_s_Party#15817082' for Dev`
  - `FtbTeamsAdapter: Muse automatically joined FTB Teams party 'Dev_s_Party#15817082' with Dev`
- Anti-pause verified live while client window was unfocused: `world_paused` transitioned to `false` on join and `game_time` advanced by **+33 ticks** over `1.2s`.
- `PATCH /identity` with `64x64` PNG base64 (`slim`) delivered `IdentitySyncPayload` to the live client, which logged:
  - `Applied custom companion skin aurelia:dynamic/companion_skin_1 (model=SLIM) for e29c0085-328d-4ded-8410-d4ab7669df3e`
- `POST /session/leave` saved and disconnected cleanly with zero errors.

## 4. Singleplayer Client Vanilla Check (No FTB Teams + `client.antiPause = false`)

Environment: `run/mods/` empty; `run/config/aurelia-client.toml` temporarily set to `antiPause = false` (restored to `true` afterward).

Observed results:
- `GET /adapters/list` reported `ftbteams` as `mod_loaded: false, active: false, error: null`.
- With `antiPause = false` and unfocused Singleplayer client window, both `GET /world/state` and `GET /events/wait` cleanly reported `world_paused: true` without blocking or timing out.
- `POST /session/join` and `POST /session/leave` completed cleanly with zero errors.

## 5. Workspace Indexes & Link Validation

Command:
```powershell
python -I _tools/index.py _shared milestones && python -I _tools/links.py
```

Result: Passed with zero broken links.
