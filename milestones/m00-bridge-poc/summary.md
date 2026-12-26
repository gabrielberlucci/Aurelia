# Delivery Summary - m00-bridge-poc

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Zero-dependency Python 3 HTTP mock server (`poc/bridge-mock/`) implementing the minimal Phase 0 subset from `_shared/api-contract.md` with `X-Muse-Api-Key` auth, real `threading.Condition` long-polling (`GET /events/wait`), proxy-blocked local event injection (`POST /_poc/events`), structured JSON latency/disconnect logs, OpenAPI 3.0.3 schema, CLI helper, runbook, and 9 offline unit tests.
- Live Tailscale Funnel + real Muse Custom Connector (`muse.ai`) validation confirming HTTPS reachability, Sentinel approval, `X-Muse-Api-Key` auth, immediate event wake-up, and concurrent `20s`/`25s` long-polling with zero drops.
- Lua vs JavaScript skill sandbox benchmark pack (`poc/sandbox-benchmark/prompts.md`) executed against 6 first-shot Muse scripts across 16 scenarios, locking **Lua on Cobalt** (`47/55` vs JS `42/55`) for Phase 4.

## Files Created or Changed

- `poc/bridge-mock/server.py` — stdlib HTTP mock with auth, long-polling, and JSON request/disconnect logs
- `poc/bridge-mock/openapi.yaml` — OpenAPI 3.0.3 schema for Muse Custom Connector + Sentinel
- `poc/bridge-mock/inject_event.py` — CLI helper to inject local events and wake `/events/wait`
- `poc/bridge-mock/test_mock.py` — offline `unittest` suite (9 tests)
- `poc/bridge-mock/README.md` — setup and live test runbook
- `poc/sandbox-benchmark/prompts.md` — shared Host API spec, 3 benchmark prompts, and scoring rubric
- `poc/results.md` — recorded Tailscale Funnel, Muse Cloud, and Lua vs JS benchmark results
- `_shared/decisions.md` — locked **Lua on Cobalt** under Skills & Memory
- `milestones/m00-bridge-poc/CONTEXT.md` — set `status: review`
- `milestones/m00-bridge-poc/check.md` — verification gate (`pass`)
- `milestones/m00-bridge-poc/summary.md` — this handoff summary

## Verification Results

- `check.md` verdict: `pass`
- Offline unit tests: `9/9` passed (`4.837s`).
- Live Tailscale Funnel HTTPS: `health` `200`, unauth `401`, auth `200` (`13–41ms`), `_poc/events` proxied `403`, idle long-poll `5/15/20/25s` clean, wake-up `2156.5ms` (`woke_by=event`).
- Real Muse Cloud (`muse.ai`): Sentinel approved with zero changes; concurrent `20s` (`20008.99ms` server) and `25s` (`25012.91ms` server) long-polls returned `timed_out=true`, `client_disconnected=false`.
- Sandbox benchmark: **Lua on Cobalt `47/55`** vs **JavaScript `42/55`**.

## Deviations & Follow-Ups

- Deviations from `spec.md`: none. `_shared/api-contract.md` required no changes (`20–25s` long-polling confirmed stable).
- Follow-ups for next milestones:
  - Phase 1 (`m01`): Initialize NeoForge 1.21.1 Gradle project (Core + Client), synthetic `ServerPlayer`, embedded HTTP/OpenAPI server, and `FtbTeamsAdapter`.
  - Phase 4 (before building the Cobalt runtime): resolve the 6 contract ambiguities documented in `poc/results.md` — especially splitting `container_transfer` `slot_index` into `from_slot`/`to_slot`, `max_moves_per_run` semantics, empty `may_place` behavior, empty slot representation, cursor advancement on partial/failed moves, and exact Lua entry-point/return shapes (and re-run the 3 Lua skills directly on Cobalt).
