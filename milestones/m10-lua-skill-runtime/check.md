pass

## Verification Commands & Key Output

### 1. Offline Unit Tests, Build & Packaging
Command: `.\gradlew.bat test build --console=plain`
- Result: `BUILD SUCCESSFUL` (118 tests across 27 JUnit 5 suites, 0 failures, 0 errors, 0 skipped).
- New/updated suites:
  - `dev.aurelia.skills.SkillStoreTest`: `tests=2 failures=0`
  - `dev.aurelia.skills.LuaStaticValidatorTest`: `tests=5 failures=0`
  - `dev.aurelia.skills.LuaSandboxEngineTest`: `tests=5 failures=0`
  - `dev.aurelia.skills.CobaltBenchmarkSkillsTest`: `tests=3 failures=0` (all 3 Phase 0 benchmark skills executed directly on Cobalt 0.9.3)
  - `dev.aurelia.memory.WorldMemoryStoreTest`: `tests=4 failures=0`
  - `dev.aurelia.bridge.BrainBridgeServerTest`: `tests=19 failures=0`
- Server-safe import scan: `0 client-only imports in server-safe packages`.
- `jarJar` verification (`build/libs/aurelia-*.jar`): bundled `META-INF/jarjar/cobalt-0.9.3.jar` + `META-INF/jarjar/metadata.json`.

### 2. Live NeoForge 1.21.1 Dedicated Server Verification
Command: `.\gradlew.bat runServer --console=plain` (0 extra mods: `aurelia 0.1.0`, `minecraft 1.21.1`, `neoforge 21.1.268`) + end-to-end HTTP/RCON verification script.
- `GET /health`: `200 OK`, `server_running=true`, `0 Aurelia errors` in `run/logs/latest.log`.
- `GET /openapi.yaml`: served `version: 0.7.0` with `/skills/save`, `/skills/list`, `/skills/run`, and `skill_state`.
- `POST /skills/save` static validation rejection:
  - Syntax error rejected with HTTP `400` (`code=validation_failed`, `line=3`).
  - Forbidden globals (`os.execute`, `io.open`, `require`) rejected with HTTP `400` at exact lines `[2, 3, 4]`.
- Global skill persistence: saved `m10_chest_counter` (`mod_id=vanilla`, `mod_version=*`) atomically to `run/config/aurelia/skills/skills_index.json` + `m10_chest_counter.lua`; verified via `GET /skills/list?compatible_only=true`.
- Live execution + real chest transfer + `skill_state` persistence:
  - Placed chest at `(13, 120, 10)` with 16x `minecraft:iron_ingot`, executed `POST /skills/run` for `m10_chest_counter`.
  - Received `skill_started` -> `skill_completed` via `GET /events/wait` with `{ "ok": true, "moved": 4, "inv_after": 4, "run_count": 1, "errors": [] }`.
  - Verified `skill_state` persisted in `GET /memory/world?section=skill_state` and `run/world/data/aurelia_world_memory.json`.
- Structured `skill_failed` diagnostics:
  - Executed intentional nil-index Lua error on line 5; received `skill_failed` with `error_code=lua_runtime_error`, `lua_line=5`, `source_snippet` (±3 lines), `step_trace` (2 steps), and live `environment_diagnostics` (`companion` vitals, `surrounding_3x3x3`, `nearby_item_handlers`, `inventory_summary`, `last_inspected_container`).
- Tick-slicing & infinite-loop safety:
  - Executed `while true do local x = 1 + 1 end` (`max_ticks=30`); `GET /world/state` responded in `77.5ms` while running (no tick freeze) and skill terminated cleanly with `skill_failed` (`timeout`).
- `SafetyGuard` enforcement:
  - Skill attempting `host.container_transfer` deposit of `minecraft:nether_star` without `/muse trust` was blocked (`ok=false`, `moved=0`, `error=rare_item_protected`).
- Operator commands:
  - `/muse skills list` -> `[Aurelia] Global skills (1): m10_chest_counter(vanilla@*)`
  - `/muse skills status` -> `[Aurelia] Active skill: inline (run=skill-5, status=yielded_waiting_action, ticks=7, instructions=17, steps=0)`
  - `/muse skills stop` -> `[Aurelia] Stopped active skill inline (action=act-5).` + emitted `skill_cancelled`.
- Cleanup: restored `run/server.properties`, removed temporary `run/config/aurelia/skills/`, cleared test chest/items/state, and shut down server cleanly.

### 3. Workspace Indexes & Link Integrity
Command: `python -I _tools/index.py _shared milestones map/objects/engine && python -I _tools/links.py`
- Result: all indexes refreshed cleanly and `0` broken links across the workspace.
