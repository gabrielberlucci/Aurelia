# Delivery Summary - m34-contract-instructions-chat-priority

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Added `BridgeInstructions.SERVER_INSTRUCTIONS` as the single source of truth (6 concise operational bullets) and exposed it on `GET /health`, `POST /session/join`, and the lean `info.description` of `aurelia-openapi.yaml` (replacing the legacy multi-milestone changelog).
- Expanded `EventQueue` with `EventPriority` (`high`, `normal`, `telemetry`; unknown event types default to `normal`), `WaitMode` (`important`, `chat`, `all`), additive `priority` on `BridgeEvent`, and `chat_events`, `last_chat_id`, and `suppressed_telemetry_count` on `WaitResult`.
  - Default `mode=important` stays asleep when only routine telemetry arrives, advances `last_id` past suppressed telemetry, orders `player_chat` first (then other `high`, then `normal`), and supports `include_telemetry=true` or `mode=all`.
  - `mode=chat` wakes only on `player_chat`, returns `last_chat_id`, and keeps `last_id == since_id` so unread non-chat important events are never skipped.
- Raised `BrainBridgeServer` `/events/wait` timeout range from `1..25s` (default `25s`) to `0..90s` (default `55s`, `0` = instant non-blocking check), returning `400 bad_request` with `hint` on invalid `timeout` or `mode`. Skipped `opportunity_snapshot` consumption during `mode=chat` checks.
- Removed the 3-second `SOCIAL_PAUSE_TICKS` pause from `ActionRunner` so real-player chat never interrupts active actions or zeroes movement (`social_paused: false` retained in `ActionObservabilitySupport` for schema compatibility).
- Gated `faceEntity()` in `CompanionCoopHandler.onRealPlayerChat` on `actionRunner.activeAction() == null` (via `CompanionSessionManager`) while preserving HUD/brain-activity pulses (`onPlayerEventQueued`, status sync).

## Files Created or Changed

- `src/main/java/dev/aurelia/bridge/BridgeInstructions.java` — created canonical `SERVER_INSTRUCTIONS` constant
- `src/main/java/dev/aurelia/bridge/EventQueue.java` — added `EventPriority`, `WaitMode`, priority-aware wait/cursor semantics, and additive response fields
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — raised `/events/wait` timeout to `0..90s` (default `55s`), wired `mode`/`include_telemetry`/`chat_events`/`last_chat_id`/`suppressed_telemetry_count`, exposed `server_instructions` on `/health` and `/session/join`
- `src/main/java/dev/aurelia/action/ActionRunner.java` — removed 3-second social pause fields and logic on real-player chat
- `src/main/java/dev/aurelia/player/CompanionCoopHandler.java` — added `allowFaceSpeaker` overload gating `faceEntity()` on idle state while preserving status pulses
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — passed `actionRunner.activeAction() == null` to `coopHandler.onRealPlayerChat`
- `src/main/resources/openapi/aurelia-openapi.yaml` — replaced changelog `info.description` with lean operational brief; updated `/events/wait`, `/chat/send`, `HealthResponse`, `SessionJoinResponse`, `BridgeEvent`, and `EventsWaitResponse`
- `_shared/api-contract.md`, `_shared/decisions.md`, `_shared/subsystems-core.md` — synced contract, Risk #1 timeout range, and non-blocking chat behavior
- `map/objects/core/brain-bridge-server.md`, `map/objects/core/bridge-state-and-events.md`, `map/objects/engine/action-runner-and-actions.md` — updated live subsystem cards
- `src/test/java/dev/aurelia/bridge/EventQueueTest.java` — added priority classification, telemetry suppression/sleep, `player_chat` ordering, and `mode=chat` cursor-safety tests
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — asserted `server_instructions`, `0..90s` bounds & default `55s`, `mode`/`include_telemetry` HTTP behavior, and lean OpenAPI description
- `src/test/java/dev/aurelia/action/ActionObservabilityTest.java` — added regression check for `social_paused: false` compatibility
- `milestones/m34-contract-instructions-chat-priority/{CONTEXT.md,check.md,summary.md}` — recorded delivery verification and moved status to `review`

## Verification Results

- `check.md` verdict: `pass`
- `.\gradlew.bat test build` — `BUILD SUCCESSFUL in 18s` (8 actionable tasks: 6 executed, 2 up-to-date)
- `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py` — `210 files, 980 links and inputs checked, 0 broken`

## Deviations & Follow-Ups

- Deviations from `spec.md`: none. `ErrorHintPolicy.java` already covered `bad_request` / `invalid_mode` with an actionable OpenAPI hint, so no edit to it was needed.
- Follow-ups for next milestones: none (ready for owner sign-off and commit/push).
