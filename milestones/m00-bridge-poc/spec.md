# Spec - m00-bridge-poc

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Validate the two highest-risk Phase 0 assumptions before writing NeoForge mod code (see [decisions.md](../../_shared/decisions.md) and [roadmap.md](../../_shared/roadmap.md)):

- [ ] A zero-dependency Python 3 HTTP mock implementing the minimal [api-contract.md](../../_shared/api-contract.md) surface runs locally behind Tailscale Funnel (`https://<tailnet-host>`) and passes automated local unit tests (auth, state, chat, long-poll timeout, and immediate long-poll wake-up).
- [ ] The OpenAPI 3.0.3 schema connects cleanly to the real Muse Custom Connector (`muse.ai`), passes Sentinel approval, and enforces `X-Muse-Api-Key` authentication.
- [ ] Live Tailscale Funnel + Muse measurements are recorded: round-trip latency (`GET /world/state`, `POST /chat/send`), `GET /events/wait` long-polling stability across target timeouts (5s, 15s, 20s, 25s), and immediate event delivery on injected mock events.
- [ ] Muse authors the same 3 representative Minecraft skills in both **Lua** and **JavaScript** against a shared Host API spec; results are scored and a concrete recommendation locks the Phase 4 skill sandbox runtime language (Lua vs JS).

## 2. In Scope

- **Bridge Mock Server (`poc/bridge-mock/`):**
  - Minimal `ThreadingHTTPServer` in Python 3 stdlib listening on `127.0.0.1:<port>` (default `8765`), requiring `X-Muse-Api-Key` on contract endpoints (`401` if missing/invalid).
  - Minimal subset of [api-contract.md](../../_shared/api-contract.md): `POST /session/join`, `POST /session/leave`, `GET /world/state`, `POST /chat/send`, `GET /events/wait` (real `threading.Condition` long-polling with configurable `timeout` and `since_id`), plus `GET /health`.
  - Local event injection helper (`POST /_poc/events` + CLI script) to wake up active `/events/wait` connections during live Muse tests.
  - Structured request/latency/disconnect logging to detect proxy or connector timeouts before 20–25s.
  - OpenAPI 3.0.3 specification (`openapi.yaml`) ready to import into Muse Custom Connector (with `X-Muse-Api-Key` header auth).
  - Automated offline test suite (`test_mock.py`) using Python `unittest`.
  - Concise setup & test runbook (`README.md`) covering Tailscale Funnel commands and live test steps.
- **Lua vs JS Skill Sandbox Benchmark (`poc/sandbox-benchmark/`):**
  - Standardized Host API definition and prompt pack for 3 representative modpack skills:
    1. *Smelt/Gather Loop* (inventory check, chest transfer, furnace fueling/collection).
    2. *Container Upgrade via Introspection* (`mayPlace` slot discovery + missing-item recovery).
    3. *Stateful Spatial Task* (bounded sorting or mini-farm routine with error handling).
  - Objective evaluation rubric comparing **Lua** (e.g., LuaJ/Cobalt on Java 21) vs **JS** (e.g., GraalJS/Rhino on Java 21) across: Muse first-shot authoring accuracy, static validation & `step-trace` friendliness, and JVM 21 sandbox isolation / cycle-budget feasibility.
- **Empirical Findings (`poc/results.md`):**
  - Recorded latency/long-poll/Sentinel observations from the live Muse test + Lua vs JS scorecard and final language decision.

## 3. Out of Scope

- NeoForge 1.21.1 Gradle project setup, Java/JVM code, or Minecraft runtime dependencies (starts in Phase 1 / `m01`).
- Implementing full endpoints from [api-contract.md](../../_shared/api-contract.md) beyond the 5 minimal PoC routes.
- Building an actual JVM Lua/JS sandbox engine (evaluated analytically + via prompt outputs in `m00`; built in Phase 4).
- Persisting mock state to disk or connecting to a real Minecraft world.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `poc/bridge-mock/server.py` | create | Python 3 stdlib HTTP mock with `X-Muse-Api-Key` auth, long-polling `/events/wait`, and latency/disconnect logging |
| `poc/bridge-mock/openapi.yaml` | create | OpenAPI 3.0.3 schema for Muse Custom Connector + Sentinel import |
| `poc/bridge-mock/inject_event.py` | create | CLI helper to push mock game events and trigger `/events/wait` wake-up |
| `poc/bridge-mock/test_mock.py` | create | Automated `unittest` suite verifying auth, routes, long-poll timeout, and concurrent wake-up |
| `poc/bridge-mock/README.md` | create | Runbook for starting the mock, exposing via Tailscale Funnel, and testing with Muse |
| `poc/sandbox-benchmark/prompts.md` | create | Shared Host API spec, 3 benchmark skill prompts, and Lua vs JS scoring rubric |
| `poc/results.md` | create | Template filled during `02_deliver` with live Muse/Tailscale metrics and Lua vs JS benchmark decision |

## 5. Architecture / Contract Impact

- **Potential updates gated on PoC findings (to be applied at the end of `02_deliver` once measured):**
  - [decisions.md](../../_shared/decisions.md): Replace the open *"Lua vs JS — to be validated in Phase 0"* note under **Skills & Memory** with the selected sandbox language and rationale.
  - [api-contract.md](../../_shared/api-contract.md): Adjust the `GET /events/wait` recommended timeout (currently `20–25s`) or auth/OpenAPI details *only if* live Muse Custom Connector / Sentinel testing reveals a lower hard limit or incompatibility.
- No other locked decisions or endpoints are changed by this milestone.

## 6. Verification Plan (for `02_deliver`)

1. Run offline mock tests:
   `python -I -m unittest discover -s poc/bridge-mock -p "test_*.py" -v`
2. Start `poc/bridge-mock/server.py` and expose via `tailscale funnel <port>`; verify external HTTPS reachability and `401` on unauthenticated calls.
3. Import `poc/bridge-mock/openapi.yaml` into Muse Custom Connector (`muse.ai`), confirm Sentinel approval, execute live round-trip calls (`join`, `world/state`, `chat/send`, `events/wait` timeout + `inject_event.py` wake-up), and record measurements in `poc/results.md`.
4. Run the 3 skill authoring prompts in `poc/sandbox-benchmark/prompts.md` with Muse for both Lua and JS, score the outputs, and record the final runtime decision in `poc/results.md`.
5. Validate workspace links and indexes:
   `python -I _tools/index.py _shared milestones && python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
