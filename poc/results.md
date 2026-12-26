# Phase 0 PoC Results — m00-bridge-poc

Status: **complete** (owner review pending)

All live Tailscale Funnel + Muse Custom Connector (`muse.ai`) checks and the Lua vs JavaScript skill sandbox benchmark ran on **2026-12-26**.

## 1. Environment

| Item | Value |
|---|---|
| OS | Windows |
| Python | 3.14.2 |
| Tailscale | 1.106.6 |
| Date | 2026-12-26 |
| Funnel URL | `https://desktop-7cli6vn.tail300884.ts.net` (ephemeral PoC tunnel, disabled after tests) |

## 2. Offline Unit Tests

Command: `python -I -m unittest discover -s poc/bridge-mock -p "test_*.py" -v`

- Result: **PASS** — `Ran 9 tests in 4.837s` (`OK`). Full output recorded in [check.md](../milestones/m00-bridge-poc/check.md).

## 3. Tailscale Funnel & Muse Custom Connector

| Check | Result | Notes |
|---|---|---|
| External `GET /health` (no key) | **PASS** (`200 OK`, `78.9ms`) | Verified directly over Tailscale Funnel HTTPS |
| External `GET /world/state` (no key) | **PASS** (`401 Unauthorized`, `14.5ms`) | Unauthenticated call rejected |
| External `GET /world/state` (valid key) | **PASS** (`200 OK`, `28.7ms`) | `X-Muse-Api-Key` accepted |
| External `POST /_poc/events` (via Funnel) | **PASS** (`403 Forbidden`, `13.4ms`) | Proxied injection blocked |
| OpenAPI 3.0.3 import in Muse (`muse.ai`) | **PASS** | `poc/bridge-mock/openapi.yaml` (real Funnel URL substituted) |
| Sentinel approval | **PASS** | No schema or auth changes required |
| `X-Muse-Api-Key` header auth (from Muse) | **PASS** | All calls from Muse (`xff:100.89.108.58`) authenticated cleanly |

## 4. Latency & Long-Polling Measurements

### A. Direct Tailscale Funnel Verification (from local client via public HTTPS)

| Endpoint / Test | Target Timeout | Observed Elapsed (ms) | Outcome | Notes |
|---|---:|---:|---|---|
| `POST /session/join` | N/A | 40.8 | `ok` | `200 OK`, `event_id=1`, server `0.16ms` |
| `GET /world/state` | N/A | 28.7 | `ok` | `200 OK`, `connected=true`, server `0.13ms` |
| `POST /chat/send` | N/A | 13.0 | `ok` | `200 OK`, `delivered=true`, server `0.17ms` |
| `GET /events/wait` (idle) | 5s | 5015.3 | `timeout` | `timed_out=true`, clean, server `5002.03ms` |
| `GET /events/wait` (idle) | 15s | 15036.0 | `timeout` | `timed_out=true`, clean, server `15009.53ms` |
| `GET /events/wait` (idle) | 20s | 20028.8 | `timeout` | `timed_out=true`, clean, server `20006.98ms` |
| `GET /events/wait` (idle) | 25s | 25033.6 | `timeout` | `timed_out=true`, clean, server `25015.36ms` |
| `GET /events/wait` (wake-up via `inject_event.py`) | 25s | 2156.5 (2s delay) | `event` | Immediate delivery (`events=1`), server `2137.03ms` |

### B. Live Muse Cloud (`muse.ai`, `xff:100.89.108.58`) Calls

| Operation | Server Elapsed (ms) | End-to-End Observation | Outcome |
|---|---:|---|---|
| `joinSession` (`POST /session/join`) | 0.13 | `200 OK`, `event_id=3` | `ok` |
| `getWorldState` (`GET /world/state`) | 0.16 | `200 OK`, ~1.28s step gap from Muse Cloud | `ok` |
| `sendChatMessage` (`POST /chat/send`) | 0.14 | `200 OK`, ~1.27s step gap from Muse Cloud | `ok` |
| `waitForEvents` (`since_id=0, timeout=20`) | 0.78 | Returned immediately (`events_returned=3`, `already_available`) | `already_available` |
| `waitForEvents` (`since_id=0, timeout=25`) | 0.19 | Returned immediately (`events_returned=3`, `already_available`) | `already_available` |
| `waitForEvents` (`since_id=3, timeout=20`) | 20008.99 | ~22s round-trip reported by Muse, `timed_out=true`, `client_disconnected=false` | `timeout` |
| `waitForEvents` (`since_id=3, timeout=25`) | 25012.91 | ~27s round-trip reported by Muse (ran concurrently with 20s), `timed_out=true`, `client_disconnected=false` | `timeout` |

### API Contract Impact

- Recommended `GET /events/wait` timeout: **Keep `20–25s`** as documented in `_shared/api-contract.md` (zero drops or premature timeouts even when run concurrently from Muse Cloud).
- Required OpenAPI / auth adjustments: **None.**

## 5. Lua vs JavaScript Skill Sandbox Benchmark

Method: six first-shot, unedited scripts (3 skills x Lua/JS) generated from the shared Host API in [prompts.md](sandbox-benchmark/prompts.md). Lua totaled 1,237 lines / 40,099 bytes; JS totaled 1,024 lines / 30,729 bytes. All 16 test scenarios executed without throwing; zero invented `host.*` methods were used in either language.

Caveat: Lua executed on Lua 5.5 (`lupa`), not 5.2/5.3 or Cobalt; JS executed on Node v24.22.1 (`node --check` passed on all 3). Re-verify on Cobalt once the Phase 4 engine exists.

### Per-Skill Observations

| Skill | Lua Outcome | JS Outcome | Key Bugs / Edge Cases |
|---|---|---|---|
| Skill 1: Smelt/Gather Loop | Pass (success + no ore); `moved_out=8`, 1 sleep | Pass (success + no ore); `moved_out=8`, 1 sleep | Both omitted `slot_index` on furnace insert (relied on `may_place` inference); Lua pre-collected existing output and treated empty `may_place` as allow-all; JS treated missing `max_stack` as infinite; Lua 604 lines vs JS 400. |
| Skill 2: Container Upgrade via Introspection | Pass (all 3 scenarios); `slot_index=1` (0-based handled cleanly) | Pass (all 3 scenarios); `slot_index=1` | Lua verified count increased (stronger); JS verified presence only. |
| Skill 3: Stateful Spatial Task (Chest Sorter) | Pass; cursor resume/wrap ok; failed transfer consumes attempt budget & leaves cursor at `-1` | Pass; cursor resume/wrap ok; skips failed slot in same run & advances cursor to `1` | Partial move (2 of 5) advanced cursor to `0` in both; return-shape drift (`errors = {}` ambiguous table in Lua vs `errors: []` + extra fields in JS). |

### Weighted Scorecard

| Criterion | Weight | Lua (0–5) | JS (0–5) | Notes |
|---|---:|---:|---:|---|
| First-shot syntax & API accuracy | 3x | 4 | 4 | Zero invented APIs, no Lua indexing bug; both missed `slot_index` on furnace insert |
| Error handling & loop bounds | 2x | 5 | 4 | Both bounded loops; Lua counts attempts and never advances cursor on failure |
| Static validation & `step-trace` friendliness | 2x | 3 | 4 | JS explicit `host.*` + module export; Lua `host[name]` dynamic dispatch and empty table ambiguity |
| JVM 21 sandbox isolation & cycle-budget feasibility | 3x | 5 | 3 | Cobalt (maintained Lua 5.2 fork with coroutine/yield tick-slicing) vs GraalJS (heavy in 925-mod pack) / Rhino (ES6 subset risk) |
| Modder/Muse ecosystem familiarity | 1x | 4 | 5 | JS universally readable; Lua familiar to Minecraft modders via CC:Tweaked |
| **Weighted Total** | **/55** | **47** | **42** | Lua: 12+10+6+15+4 · JS: 12+8+8+9+5 |

### Six Contract Ambiguities to Lock Before Phase 4

1. Split `container_transfer` filter `slot_index` into explicit `from_slot` and `to_slot`.
2. Define whether `max_moves_per_run` counts **attempts** (safer for tick budgets) or **successful moves**.
3. Define empty/missing `may_place` semantics (allow-all vs allow-none).
4. Standardize empty slot representation (`item_id = nil`, `"minecraft:air"`, or `count == 0`).
5. Specify cursor advancement rules on partial move and on skipped/failed slot.
6. Lock a single entry-point/export convention and exact JSON return shapes (no ambiguous empty Lua table vs array).

## 6. Final Phase 0 Decisions

- **Bridge architecture (Tailscale Funnel + OpenAPI + long-polling):** **Approved as designed.** No changes required to `_shared/api-contract.md` (`20–25s` timeout confirmed stable on Muse Cloud).
- **Phase 4 skill sandbox runtime language:** **Lua on Cobalt** (`47/55` vs JS `42/55`).
- **Rationale:** First-shot authoring quality was tied (`4/5` each), so the decision is driven by JVM 21 runtime fit: Cobalt's maintained Lua 5.2 fork offers coroutine/yield tick-slicing and instruction budgets at a fraction of GraalJS's memory/artifact footprint inside a ~925-mod pack, and avoids Rhino's ES6 subset mismatch against modern JS idioms generated by Muse.
