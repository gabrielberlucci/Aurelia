pass

# Verification Check - m34-contract-instructions-chat-priority

## Commands Run

1. `.\gradlew.bat test build`
   - Exit code: `0`
   - Output: `BUILD SUCCESSFUL in 18s` (8 actionable tasks: 6 executed, 2 up-to-date)
   - Verified `EventQueueTest`, `BrainBridgeServerTest` (including OpenAPI parity and lean `info.description`), `ActionObservabilityTest`, and full suite.
2. `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py`
   - Exit code: `0`
   - Output: `210 files, 980 links and inputs checked, 0 broken`

## Acceptance Criteria Check

- [x] `aurelia-openapi.yaml` `info.description` replaced with lean operational brief; `GET /health` and `POST /session/join` both expose canonical `BridgeInstructions.SERVER_INSTRUCTIONS`.
- [x] `GET /events/wait` accepts `timeout` in `0..90` seconds (default `55`, `0` = instant non-blocking check) and rejects out-of-range values with `400 bad_request` plus `hint`.
- [x] `EventQueue` classifies events into `high`, `normal`, and `telemetry` (unknown defaults to `normal`); default `mode=important` stays asleep on routine telemetry, advances `last_id` past suppressed telemetry, orders `player_chat` first, exposes `chat_events`/`last_chat_id`/`suppressed_telemetry_count`.
- [x] `GET /events/wait?mode=chat` returns only `player_chat` using `last_chat_id` while keeping `last_id == since_id` so unread non-chat important events are never skipped.
- [x] Real-player chat never pauses `ActionRunner` or zeroes movement; `social_paused: false` preserved in `ActionObservabilitySupport`; `CompanionCoopHandler.onRealPlayerChat` gates `faceEntity()` on `actionRunner.activeAction() == null` while keeping HUD/brain-activity pulses intact.
- [x] Pure-Java unit tests, Gradle build, index regeneration, and link validation all passed.
