# Spec - m34-contract-instructions-chat-priority

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `aurelia-openapi.yaml` `info.description` is replaced with a concise, high-signal operational brief (removing the multi-milestone changelog wall) and both `POST /session/join` and `GET /health` return the same canonical `server_instructions` string covering continuous listening with higher timeout, ack before acting, between-cycle chat checks, lean replies/briefs, OpenAPI as source of truth, and following `hint` on errors.
- [ ] `GET /events/wait` accepts `timeout` in `0..90` seconds (default `55`; `0` performs an instant non-blocking check) and rejects out-of-range values with `400 bad_request` plus an actionable `hint`.
- [ ] `EventQueue` classifies every event into `high`, `normal`, or `telemetry` priority; `GET /events/wait` defaults to `mode=important` (waking only on `high`/`normal` events, surfacing `chat_events` at top level, ordering `player_chat` first, suppressing routine telemetry unless `include_telemetry=true` or `mode=all`, and reporting `suppressed_telemetry_count`).
- [ ] `GET /events/wait?mode=chat` (including `timeout=0` between-cycle checks) returns only `player_chat` events using `last_chat_id` without advancing past unread non-chat important events on the main `last_id` cursor.
- [ ] Real-player chat never pauses `ActionRunner` or zeroes companion movement (`zza`/`xxa`/jump/sprint) during any active action (`move`, `follow`, `mine`, `place`, `build`, `skill_run`, etc.), and `CompanionCoopHandler.onRealPlayerChat` only turns the companion to face the speaker when no active action is running.
- [ ] Pure-Java unit tests verify `EventQueue` priority/filtering/cursor semantics, `BrainBridgeServer` `/events/wait` + `/session/join` + `/health` + OpenAPI parity, and non-blocking chat during active actions; `./gradlew test` and `python -I _tools/links.py` pass.

## 2. In Scope

### 2.1 Lean Server Instructions & OpenAPI Entry Brief
- Create a pure-Java single source of truth `BridgeInstructions.SERVER_INSTRUCTIONS` (short, crisp English bullet instructions, ~6 lines) covering:
  1. **Continuous listening:** keep polling `GET /events/wait` (default `55s`, up to `90s`).
  2. **Ack before acting:** send a brief chat ack (`POST /chat/send`) or status (`POST /status`) before long or multi-step tool chains.
  3. **Check chat between cycles:** run a non-blocking `GET /events/wait?mode=chat&timeout=0&since_id=<last_chat_id>` between long work cycles so player messages are never missed.
  4. **Lean brief:** keep responses and context concise; avoid re-dumping full world state or history unnecessarily.
  5. **OpenAPI is truth:** rely on `GET /openapi.yaml` for exact routes/schemas and refresh if `schema_hash` changes.
  6. **Follow `hint` on errors:** read and follow the `hint` field on every HTTP error, `ok: false` response, Lua `host.*` error, and failure event before improvising.
- Replace the 55-line milestone history in `src/main/resources/openapi/aurelia-openapi.yaml` `info.description` with a lean summary + these operational instructions.
- Include `server_instructions` in `GET /health` and `POST /session/join` JSON responses (and document it in `HealthResponse` and `SessionJoinResponse` schemas).

### 2.2 Higher Long-Polling Timeout & Non-Blocking Poll (`GET /events/wait`)
- Update `BrainBridgeServer` constants:
  - `MIN_WAIT_TIMEOUT_SECONDS = 0` (was `1`; `0` = immediate non-blocking check)
  - `DEFAULT_WAIT_TIMEOUT_SECONDS = 55` (was `25`)
  - `MAX_WAIT_TIMEOUT_SECONDS = 90` (was `25`)
- Update `ErrorHintPolicy` if needed for any new `bad_request` / `invalid_mode` messages on `/events/wait`.

### 2.3 Chat-Priority Event Queue & Telemetry Filtering
- Add explicit event priority classification (`EventPriority`: `HIGH`, `NORMAL`, `TELEMETRY`) in `EventQueue`:
  - **`high`**: `player_chat`, `companion_died`, `survival_alert`, `safety_confirmation_requested`, `mod_api_approval_requested`
  - **`normal`**: `action_completed`, `action_failed`, `action_stuck`, `action_cancelled`, `build_completed`, `build_failed`, `build_paused`, `build_cancelled`, `skill_completed`, `skill_failed`, `skill_cancelled`, `container_inspected`, `player_item_transfer`, `player_view_shared`, `safety_confirmation_resolved`, `mod_api_approval_resolved`, `companion_joined`, `companion_left`, `companion_respawned`, `companion_rescued`, `autonomy_changed`, `trust_mode_changed`, `world_pause_changed`, `opportunity_snapshot`
  - **`telemetry`**: `companion_chat`, `action_started`, `action_resumed`, `survival_ate`, `survival_retreat`, `combat_engaged`, `combat_resolved`, `companion_damaged`, `spell_cast`, `teleport_executed`, `container_transferred`, `quest_reward_claimed`, `identity_updated`, `build_started`, `build_checkpoint_saved`, `skill_started`, `mod_api_invoked` (and any unknown future event defaults to `normal` so nothing unexpected is silently dropped).
- Add additive `priority` (`"high"` | `"normal"` | `"telemetry"`) field to `EventQueue.BridgeEvent`.
- Add query parameters to `GET /events/wait`:
  - `mode`: `"important"` (default) | `"chat"` | `"all"`
  - `include_telemetry`: boolean (default `false`; when `true` with `mode=important`, includes telemetry in the returned batch and wakes on telemetry, equivalent to `mode=all`).
- Priority ordering & wake-up semantics:
  - **`mode=important` (default, `include_telemetry=false`)**: `EventQueue.waitForEvents(...)` stays asleep when only `telemetry` events arrive and wakes immediately on any `high` or `normal` event with `id > since_id`. Returned `events` are ordered `player_chat` first, then other `high`, then `normal` (chronological within each group). `last_id` advances to the latest event ID scanned so suppressed telemetry is not re-read; `suppressed_telemetry_count` reports how many telemetry events were omitted.
  - **`mode=chat`**: wakes only on `player_chat` events with `id > since_id` (or returns immediately on `timeout=0`). Returns only matching `player_chat` events in both `chat_events` and `events`. Returns `last_chat_id` (highest matching `player_chat` ID, or `since_id` if none) while keeping `last_id` equal to `since_id` so the caller's main event cursor never skips unread non-chat terminal events.
  - **`mode=all` (or `include_telemetry=true`)**: wakes on any event with `id > since_id`, surfaces `chat_events` at top level, and orders `player_chat` first in `events`.
- Always include top-level `chat_events` (list of `player_chat` events in this response, `[]` if none), `last_chat_id` (long), and `suppressed_telemetry_count` (int) on `EventsWaitResponse`.

### 2.4 Non-Blocking Chat During Active Actions
- Remove the 3-second social pause (`SOCIAL_PAUSE_TICKS`, `socialPauseTicksRemaining`, `socialSpeaker`) from `ActionRunner.onRealPlayerChat` and `ActionRunner.tick` so player chat never pauses active actions or zeroes movement (`zza`, `xxa`, jumping, sprinting).
- Keep `social_paused: false` in `ActionObservabilitySupport.buildActionSummary` for backward-compatible `/world/state` payloads.
- Update `CompanionSessionManager.onRealPlayerChat` / `CompanionCoopHandler.onRealPlayerChat` so `faceEntity(companion, speaker)` only runs when `actionRunner.activeAction() == null` (companion is idle), preventing yaw/pitch snaps during active movement, following, mining, building, or Lua skills.
- Preserve existing brain-activity / HUD chat status pulses (`onPlayerEventQueued`, `STATUS_CHATTING`) on chat events and `POST /chat/send`.

## 3. Out of Scope

- Piggybacking `unread_chat_count` onto `GET /world/state` or `/action/*` responses.
- Altering survival reflex or combat preemption/suspension semantics in `ActionRunner`.
- Client-side HUD rendering changes.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/bridge/BridgeInstructions.java` | create | Canonical lean `SERVER_INSTRUCTIONS` constant shared by OpenAPI parity tests, `/health`, and `/session/join` |
| `src/main/java/dev/aurelia/bridge/EventQueue.java` | edit | Add `EventPriority` classification, `WaitMode` (`IMPORTANT`, `CHAT`, `ALL`), priority-aware `waitForEvents`, `chat_events` extraction, `last_chat_id`, and `suppressed_telemetry_count` |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Raise `/events/wait` timeout to `0..90s` (default `55s`), wire `mode` + `include_telemetry` + `chat_events`/`last_chat_id`/`suppressed_telemetry_count`, expose `server_instructions` on `/health` and `/session/join` |
| `src/main/java/dev/aurelia/action/ActionRunner.java` | edit | Remove 3-second social pause on `onRealPlayerChat` so active actions never stop or zero movement on chat |
| `src/main/java/dev/aurelia/player/CompanionCoopHandler.java` | edit | Gate `faceEntity` in `onRealPlayerChat` on `allowFaceSpeaker` (idle only) |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Pass `actionRunner.activeAction() == null` to `coopHandler.onRealPlayerChat` |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Replace changelog `info.description` with lean operational brief; update `/events/wait` parameters/response schema, `/health`, `/session/join`, `/chat/send` description |
| `_shared/api-contract.md` | edit | Update `/events/wait` timeout (`0..90s`, default `55s`), `mode`/`include_telemetry`/`chat_events`, and `server_instructions` contract |
| `_shared/decisions.md` | edit | Update Risk #1 long-polling timeout note (`20-25s` -> `0-90s`, default `55s`) |
| `_shared/subsystems-core.md` | edit | Update social interruption note to reflect non-blocking chat during active actions |
| `map/objects/core/brain-bridge-server.md` | edit | Reflect updated timeout cap, `mode`/`include_telemetry`, and `server_instructions` |
| `map/objects/core/bridge-state-and-events.md` | edit | Reflect `EventPriority` and priority-aware `EventQueue` |
| `map/objects/engine/action-runner-and-actions.md` | edit | Reflect removal of 3-second social pause during active actions |
| `src/test/java/dev/aurelia/bridge/EventQueueTest.java` | edit | Test priority classification, telemetry suppression, `player_chat` ordering, `mode=chat` cursor safety, and `timeout=0` instant poll |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Test `timeout` `0..90` bounds & default `55`, `mode` & `include_telemetry`, `server_instructions` on `/health` & `/session/join`, and lean OpenAPI description |
| `src/test/java/dev/aurelia/action/ActionObservabilityTest.java` | edit | Add regression coverage verifying chat does not social-pause active actions |

## 5. Architecture / Contract Impact

- **Locked decision update (`_shared/decisions.md`):** Risk #1 currently notes `GET /events/wait` uses `20-25s` timeouts; this milestone raises the supported range to `0..90s` (default `55s`).
- **API contract update (`_shared/api-contract.md` + `aurelia-openapi.yaml`):**
  - Additive fields on `GET /health` and `POST /session/join`: `server_instructions`.
  - Additive query params on `GET /events/wait`: `mode` (`important`|`chat`|`all`, default `important`) and `include_telemetry` (boolean, default `false`); `timeout` range changes from `1..25` (default `25`) to `0..90` (default `55`).
  - Additive fields on `EventsWaitResponse`: `chat_events`, `last_chat_id`, `suppressed_telemetry_count`; additive `priority` field on `BridgeEvent`.
  - Behavioral change: default `GET /events/wait` (`mode=important`) no longer wakes on routine telemetry events; callers needing every telemetry event pass `mode=all` or `include_telemetry=true`.
- **Behavioral change (`ActionRunner`):** removes the 3-second social pause on real-player chat; `social_paused` remains `false` in `/world/state` `current_action` for schema compatibility.

## 6. Verification Plan (for `02_deliver`)

1. `./gradlew test` (specifically verifying `EventQueueTest`, `BrainBridgeServerTest`, `ErrorHintPolicyTest`, `ActionObservabilityTest`, and full suite)
2. `./gradlew compileJava`
3. `python -I _tools/index.py _shared milestones`
4. `python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
