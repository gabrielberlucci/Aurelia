pass

# Verification Check - m00-bridge-poc

Date: 2026-12-26

## 1. Automated Offline Mock Tests

Command:
```text
python -I -m unittest discover -s poc/bridge-mock -p "test_*.py" -v
```

Result: exit code `0` — `Ran 9 tests in 4.837s` (`OK`)

- `test_auth_required_on_contract_endpoints`: ok
- `test_chat_send_validation_and_delivery`: ok
- `test_events_wait_since_id_returns_already_available`: ok
- `test_events_wait_timeout_returns_opportunity_snapshot`: ok
- `test_events_wait_wakes_immediately_on_injected_event`: ok
- `test_health_is_unauthenticated`: ok
- `test_poc_events_blocks_proxied_requests`: ok
- `test_session_lifecycle_and_world_state`: ok
- `test_unknown_route_returns_404`: ok

## 2. Live Tailscale Funnel & Muse Cloud Verification

- Tailscale Funnel HTTPS (`https://desktop-7cli6vn.tail300884.ts.net`):
  - `GET /health` (no key): `200 OK` (`78.9ms`)
  - `GET /world/state` (no key): `401 Unauthorized` (`14.5ms`)
  - `POST /session/join`: `200 OK` (`40.8ms`)
  - `GET /world/state` (valid key): `200 OK` (`28.7ms`)
  - `POST /chat/send`: `200 OK` (`13.0ms`)
  - `POST /_poc/events` (via Funnel): `403 Forbidden` (`13.4ms`)
  - `GET /events/wait` idle sweep (`5s`, `15s`, `20s`, `25s`): all `200 OK`, `timed_out=true`, `woke_by=timeout`
  - `GET /events/wait` wake-up (2s delay via `inject_event.py`): `200 OK`, `2156.5ms`, `woke_by=event`, `events=1`
- Real Muse Cloud (`muse.ai`, `xff:100.89.108.58`):
  - OpenAPI 3.0.3 import + Sentinel approval + `X-Muse-Api-Key`: **pass**
  - `joinSession`, `getWorldState`, `sendChatMessage`: all `200 OK` (`< 1ms` server time, `~1.27s` between Muse tool calls)
  - `waitForEvents(since_id=3, timeout=20)` and `waitForEvents(since_id=3, timeout=25)` (concurrent): `200 OK`, `20008.99ms` / `25012.91ms`, `client_disconnected=false`, `woke_by=timeout`

## 3. Lua vs JavaScript Skill Sandbox Benchmark

- 6 first-shot scripts (3 skills x Lua/JS) evaluated across 16 scenarios with zero invented `host.*` methods.
- Weighted score: **Lua (Cobalt) `47/55`** vs **JavaScript `42/55`**.
- Decision recorded in `poc/results.md` and `_shared/decisions.md`.

## 4. Workspace Index & Link Validation

Command:
```text
python -I _tools/index.py _shared milestones && python -I _tools/links.py
```

Result: verified passing in final delivery step (zero broken links).
