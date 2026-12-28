# Delivery Summary - m26-dynamic-mod-api-bridge

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Added the pure-Java `dev.aurelia.modapi` security and reflection core (`ModApiPolicy` and `ModApiApprovalStore`) enforcing hardcoded non-configurable package/type anti-RCE blocklists, value-only parameters (including string-matched `Direction`, `ResourceLocation`, `BlockPos`, and non-blocked enums), 1-hop `Optional`-unwrapping discovery, deduplication across public mod interfaces/superclasses, safe 0-arg read-only getter classification, suspected cheat-mutator detection (`cheat_warning: true`), and atomic JSON persistence (`config/aurelia/approved_mod_methods.json`) with corrupt-file `.corrupt-<ts>.bak` recovery.
- Added server-side `ModApiBridge` enforcing `[mod_api]` config flags, alive companion, loaded chunk, survival reach (`<= 4.5` mutators, `<= 64.0` safe read-only getters), `SafetyGuard` (`BlockOperation.INTERACT`), clickable chat approval buttons (`ClickEvent.Action.RUN_COMMAND` for `[Approve Once]`, `[Approve Always]`, and `[Deny]` with bold red `[CHEAT WARNING]` banner), non-bypass by `/aurelia trust`, automatic post-sync (`setChanged()`, `sendBlockUpdated(..., Block.UPDATE_ALL)`, `blockUpdated(...)`), and `mod_api_approval_requested` / `mod_api_approval_resolved` / `mod_api_invoked` events on `EventQueue`.
- Extended `AureliaConfig` (`[mod_api]`), `AureliaCommands` (`/aurelia modapi <list|approve|approve-always|deny|revoke|clear>`), `BridgeState`, `BrainBridgeServer` (`POST /world/inspect_block_api`, `POST /world/invoke_block_api`, `GET /mod_api/approvals`), `CompanionSessionManager` (including periodic `tickExpiry()`), and `AureliaMod`.
- Expanded the Lua skill sandbox from `25` to `27` `host.*` bindings with synchronous `host.inspect_block_api(x, y, z, opts?)` and `host.invoke_block_api(x, y, z, method, args?, opts?)` including `SkillStepTrace` recording and `default` methods on `SkillHostBridge`.
- Bumped `mod_version` (`gradle.properties`) and OpenAPI `info.version` (`aurelia-openapi.yaml`) to `1.7.0`, added OpenAPI schemas/`operationId`s for all 3 new routes, updated `_shared/api-contract.md` and `_shared/subsystems-advanced.md`, created `map/objects/engine/dynamic-mod-api-bridge.md`, and updated impacted `map/` cards.

## Files Created or Changed

- `src/main/java/dev/aurelia/modapi/ModApiPolicy.java` — pure-Java anti-RCE blocklists, value-type policy, cheat heuristics, 1-hop `Optional` discovery, and safe invocation
- `src/main/java/dev/aurelia/modapi/ModApiApprovalStore.java` — pure-Java atomic JSON persistence, pending `maN` queue, one-shot grants, revoke/clear, and corrupt backup recovery
- `src/main/java/dev/aurelia/modapi/ModApiBridge.java` — server-side `inspectBlockApi`/`invokeBlockApi`, clickable chat prompts, `SafetyGuard`, and auto block-sync
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `[mod_api]` section and clamped resolvers
- `src/main/java/dev/aurelia/command/AureliaCommands.java` — added `/aurelia modapi` command subtree
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added `BlockApiInspectRequest`, `BlockApiInvokeRequest`, and `WorldOperations` methods
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — routed `/world/inspect_block_api`, `/world/invoke_block_api`, and `/mod_api/approvals` (64 paths / 65 routes)
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — wired `ModApiApprovalStore`, `ModApiBridge`, expiry tick, command helpers, and skill host bridge
- `src/main/java/dev/aurelia/AureliaMod.java` — wired `approved_mod_methods.json`, `[mod_api]` suppliers, and `MinecraftWorldOperations`
- `src/main/java/dev/aurelia/skills/LuaStaticValidator.java` — expanded `ALLOWED_HOST_METHODS` to 27
- `src/main/java/dev/aurelia/skills/SkillHostBridge.java` — added default `inspectBlockApi` and `invokeBlockApi`
- `src/main/java/dev/aurelia/skills/LuaSandboxEngine.java` — bound `host.inspect_block_api` and `host.invoke_block_api` with `SkillStepTrace`
- `src/main/java/dev/aurelia/skills/MinecraftSkillHostBridge.java` — delegated Lua bindings to `ModApiBridge`
- `gradle.properties`, `src/main/resources/openapi/aurelia-openapi.yaml` — bumped to `1.7.0` with schemas and `operationId`s
- `_shared/api-contract.md`, `_shared/subsystems-advanced.md` — documented new routes, events, and 27 Lua bindings
- `map/objects/engine/dynamic-mod-api-bridge.md`, `map/objects/core/brain-bridge-server.md`, `map/objects/core/bridge-state-and-events.md`, `map/objects/core/config-and-commands.md`, `map/objects/engine/lua-skill-runtime.md`, `map/effects/CONTEXT.md`, `map/CONTEXT.md` — updated system map and change-impact index
- `src/test/java/fake/bigreactors/{IReactorControl,FakeReactorController,FakeReactorBlockEntity}.java` — fake modded reactor fixtures outside `dev.aurelia.*`
- `src/test/java/dev/aurelia/modapi/ModApiPolicyTest.java`, `src/test/java/dev/aurelia/modapi/ModApiApprovalStoreTest.java` — new offline JUnit 5 suites
- `src/test/java/dev/aurelia/skills/LuaHostApiV2Test.java`, `src/test/java/dev/aurelia/skills/LuaStaticValidatorTest.java`, `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — updated Lua (27 methods) and HTTP/OpenAPI `1.7.0` tests

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - Pure-Java isolation: `PURE_JAVA_ISOLATION_OK` (zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports in all 5 pure-Java files).
  - `.\gradlew.bat test build --no-daemon`: `BUILD SUCCESSFUL in 21s` (all 286 tests passing, 0 failures).
  - Live vanilla `runServer` smoke test (port `18765`, leaving running `1.6.1` instance on `8765` untouched): `GET /health` & `GET /openapi.yaml` report `1.7.0`; `GET /mod_api/approvals` returned empty lists; `/aurelia modapi list` succeeded via both RCON and level-0 `/action/command`; `POST /world/inspect_block_api` on `minecraft:furnace` (`include_menu: true`) returned `ok: true`, `method_count: 0`, `methods: []`, `menu_inspected: true`; Lua skill `host.inspect_block_api` completed in `1` tick (`31` instructions); `AURELIA_LOG_ERRORS: 0`; clean shutdown.

## Deviations & Follow-Ups

- Deviations from `spec.md`: Live smoke test ran on temporary port `18765` (with temporary RCON for vanilla furnace placement and clean `stop`) because another Aurelia `1.6.1` instance was already bound to `127.0.0.1:8765`. Config files were restored to `port = 8765` and `enable-rcon=false` afterward.
- Follow-ups for next milestones:
  - Owner in-game testing with a live modded machine (e.g., Extreme Reactors controller in `run/` — `bigreactors` `1.21.1-2.4.28` is already present in the dev server) to exercise clickable `[Approve Once]` / `[Approve Always]` / `[Deny]` buttons end to end.
