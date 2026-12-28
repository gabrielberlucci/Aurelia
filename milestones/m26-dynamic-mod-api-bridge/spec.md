# Spec - m26-dynamic-mod-api-bridge

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] Pure-Java `ModApiPolicy` enforces hardcoded, non-bypassable anti-RCE rules: rejects all JDK/JVM/Minecraft/NeoForge/Mojang/Netty/LWJGL/Guava/Cobalt/Aurelia package prefixes (`java.*`, `javax.*`, `sun.*`, `jdk.*`, `net.minecraft.*`, `net.neoforged.*`, `com.mojang.*`, `cpw.mods.*`, `org.lwjgl.*`, `io.netty.*`, `org.apache.*`, `org.slf4j.*`, `com.google.*`, `org.squiddev.*`, `dev.aurelia.*`), rejects dangerous types (`Class`, `ClassLoader`, `Method`, `Field`, `Constructor`, `Runtime`, `Process`, `Unsafe`, `File`, `Path`, `Socket`, `URL`, exact `Object`), permits only value parameter types (primitives/boxed, `String`, `Enum`, `Direction`, `BlockPos`, `ResourceLocation`), classifies safe 0-arg read-only getters (`get*`/`is*`/`has*`/`can*`), and flags suspected resource/cheat mutators (`cheat_warning: true`).
- [ ] Pure-Java `ModApiApprovalStore` persists permanently approved method signatures atomically to `config/aurelia/approved_mod_methods.json` (keyed by exact `mod_id|class|hop_path|method|param_types`), manages short-lived pending approval requests (`ma1`, `ma2`, ...), supports one-shot (`5 min` grant) vs permanent approval, denial, revoke, clear, and corrupt-file backup recovery.
- [ ] `POST /world/inspect_block_api` discovers eligible public methods on a loaded mod `BlockEntity` (hop 0) plus up to **1 hop** of mod sub-objects returned by safe 0-arg getters (automatically unwrapping `java.util.Optional`, e.g., `getMultiblockController()` -> `MultiblockReactor`), optionally including an in-reach `AbstractContainerMenu` (`include_menu: true`, always closed in `finally`), returning parameter types, `enum_values`, `read_only`, `approved`, and `cheat_warning` capped at `[mod_api].maxDiscoverMethods` (`64`).
- [ ] `POST /world/invoke_block_api` enforces `[mod_api].enabled`, alive companion, loaded chunk, survival reach (`<= 4.5` for mutators; `<= 64.0` for safe read-only getters), `SafetyGuard` (`BlockOperation.INTERACT` for mutators), and `ModApiPolicy`:
  - Safe 0-arg read-only getters execute directly when `[mod_api].allowReadOnlyGetters = true` (default `true`).
  - Mutators require an approved permanent signature in `approved_mod_methods.json` or an approved one-shot `approval_id` (when `[mod_api].requireApproval = true`, default `true`). On first call, creates pending request `maN`, sends clickable in-game chat controls (`[Approve Once]`, `[Approve Always]`, `[Deny]`, plus a red `[CHEAT WARNING]` banner when `cheat_warning == true`), publishes `mod_api_approval_requested`, and returns `{ ok: false, error: "approval_required", requires_approval: true, approval_id, signature, cheat_warning }`.
  - After invoking a mutator inside `try/catch (Throwable)`, automatically calls `blockEntity.setChanged()`, `level.sendBlockUpdated(pos, state, state, Block.UPDATE_ALL)`, and `level.blockUpdated(pos, state.getBlock())`, returning the sanitized return value and `synced: true`.
- [ ] `GET /mod_api/approvals` lists currently approved permanent signatures and pending requests; `/aurelia modapi <list|approve|approve-always|deny|revoke|clear>` provides full in-game chat management and clickable command targets.
- [ ] Lua skills gain `host.inspect_block_api(x, y, z, opts?)` and `host.invoke_block_api(x, y, z, method, args?, opts?)` (`LuaStaticValidator.ALLOWED_HOST_METHODS` expands from `25` to `27` methods; `SkillHostBridge` adds `default` methods; `LuaSandboxEngine` binds both synchronously with `SkillStepTrace` logging; `MinecraftSkillHostBridge` delegates to `ModApiBridge`).
- [ ] Offline JUnit 5 tests cover anti-RCE blocklists (negative tests for `Runtime`, `ClassLoader`, `getClass`, `net.minecraft.*`), 1-hop `Optional` unwrapping (`FakeReactorBlockEntity` -> `Optional<FakeReactorController>` with `setActive(boolean)`, `setAllControlRodInsertion(int)`, `setSideMode(Enum, Enum)`, `getEnergyStored()`, and cheat-flagged `setEnergyStored(int)`), approval persistence/expiry/revoke, Lua static validation & bindings, and HTTP routes in `BrainBridgeServerTest`.
- [ ] `./gradlew.bat test build --no-daemon` and live vanilla `./gradlew.bat runServer --no-daemon` smoke checks pass with `0` Aurelia errors; `gradle.properties` (`mod_version`) and `aurelia-openapi.yaml` (`info.version`) are bumped to `1.7.0`, and `_shared/api-contract.md`, `_shared/subsystems-advanced.md`, and impacted `map/` cards are updated.

## 2. In Scope

### 2.1 Pure-Java Policy & Approval Store (`dev.aurelia.modapi`)
- Create `ModApiPolicy` (zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports):
  - Hardcoded `BLOCKED_PACKAGE_PREFIXES` and `BLOCKED_TYPE_NAMES` (non-configurable, always enforced on target class, hop class, declaring class, parameter types, and return type).
  - Value parameter type registry accepting Java primitives/wrappers, `String`, `Enum<?>`, plus logical value type names `"direction"`, `"resource_location"`, `"block_pos"` (validated by exact class name `"net.minecraft.core.Direction"`, `"net.minecraft.resources.ResourceLocation"`, `"net.minecraft.core.BlockPos"` — string-matched so `ModApiPolicy` stays pure Java!).
  - `isAllowedModClass(Class<?> cls)` — rejects interfaces/classes in blocked packages, arrays, lambdas/proxies, `ClassLoader`/`Throwable` subclasses.
  - `isReadOnlyGetter(Method m)` — `0` args, non-void, `public`, non-static, name starts with `get`/`is`/`has`/`can`, excludes destructive prefixes (`getAndSet`, `getAndRemove`, `getAndClear`, `extract`, `drain`, `consume`, `take`, `pop`).
  - `isSuspectedCheatMutator(String methodName)` — flags names containing energy/fuel/fluid/gas/chemical/item/stack/inventory/slot/progress/burn/cook/amount/stored/capacity/cheat/debug/creative/kill/destroy/remove/clear/fill/drain/give/spawn/teleport/nbt/deserialize tokens.
  - `canonicalSignature(String modId, String targetClass, String hopPath, String methodName, List<String> paramTypeNames)` producing deterministic signature keys.
  - Pure-Java method discovery & reflection invocation engine `discoverOnObject(String modId, Object root, int maxMethods)` and `invokeOnObject(Object root, String hopPath, String methodName, List<String> optionalParamTypes, List<Object> rawArgs, ValueConverter converter)` so the full 1-hop `Optional` unwrapping, overload resolution, enum conversion, and security filtering can be exhaustively unit-tested offline!
- Create `ModApiApprovalStore` (pure Java, atomic JSON file `config/aurelia/approved_mod_methods.json`):
  - Permanent approvals map keyed by canonical signature; short-lived pending map (`ma1`, `ma2`, ..., TTL `120s`); one-shot grants (`300s` TTL, consumed on use).
  - Atomic save (`*.tmp` + `Files.move(..., REPLACE_EXISTING)`) and corrupt-file `.corrupt-<ts>.bak` recovery.
  - Methods: `isPermanentlyApproved`, `consumeOneShotGrant`, `createPendingRequest` (deduplicating identical active pending requests for the same signature), `approveOnce`, `approveAlways`, `deny`, `revoke`, `clearAll`, `snapshotPublicMap`.

### 2.2 Server-Side Bridge & Chat Prompts (`ModApiBridge`)
- Create `ModApiBridge` in `dev.aurelia.modapi`:
  - `inspectBlockApi(SyntheticPlayer companion, BridgeState.BlockApiInspectRequest request)`:
    - Checks `[mod_api].enabled`, loaded chunk, distance `<= 64.0`, and `BlockEntity != null`.
    - Derives `modId` from `BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace()`.
    - Runs `ModApiPolicy.discoverOnObject(modId, blockEntity, maxDiscoverMethods)` (hop 0 + 1-hop `Optional`-unwrapping getters), plus optional `AbstractContainerMenu` inspection when `include_menu: true` and within `<= 4.5` blocks (always closed in `finally`).
    - Annotates each method with `approved: approvalStore.isPermanentlyApproved(sig)`.
  - `invokeBlockApi(SyntheticPlayer companion, BridgeState.BlockApiInvokeRequest request)`:
    - Request fields: `pos` (`{x, y, z}`), optional `dimension`, `method` (either `"methodName"` for hop 0 or `"hopGetter.methodName"` for hop 1, or separate `hop_path` + `method`), optional `args` (`List<Object>`), optional `param_types` (`List<String>` for overload disambiguation), optional `target` (`"block_entity"` default | `"menu"`), optional `approval_id`, optional `confirmation_id`.
    - Validates `[mod_api].enabled`, alive companion, loaded chunk, reach (`<= 4.5` for mutators, `<= 64.0` for safe read-only getters), and `SafetyGuard.evaluateBlock(BlockOperation.INTERACT, ...)` for mutators.
    - Resolves method & checks `ModApiPolicy` security rules.
    - Enforces approval gate:
      - Safe 0-arg read-only getter + `allowReadOnlyGetters == true` -> allowed immediately.
      - Suspected cheat mutator + `blockSuspectedCheatMethods == true` -> hard-denied (`cheat_method_blocked`).
      - Mutator + `requireApproval == true` (or `cheat_warning == true` even when `requireApproval == false`) -> checks `approvalStore.isPermanentlyApproved(sig)` or `approvalStore.consumeOneShotGrant(approvalId, sig)`. If unapproved, creates/reuses pending request `maN`, broadcasts clickable chat message to online real players using `ClickEvent.Action.RUN_COMMAND` (`/aurelia modapi approve maN`, `/aurelia modapi approve-always maN`, `/aurelia modapi deny maN`) with red `[CHEAT WARNING]` when flagged, publishes `mod_api_approval_requested`, and returns `{ ok: false, error: "approval_required", requires_approval: true, approval_id, signature, cheat_warning }`.
    - Converts value arguments (`Direction.byName(...)`, `ResourceLocation.tryParse(...)`, `BlockPos` from `{x,y,z}`, case-insensitive `Enum`, primitives, `String`), invokes inside `try/catch (Throwable)`, runs post-sync (`blockEntity.setChanged()`, `level.sendBlockUpdated(...)`, `level.blockUpdated(...)`) for mutators, sanitizes the return value via bounded JSON conversion, publishes `mod_api_invoked`, and returns `{ ok: true, signature, read_only, return_value, synced }`.

### 2.3 Config, Commands, HTTP Routes & Lua Host API (`27` methods)
- Extend `AureliaConfig` with `[mod_api]` section:
  - `enabled` (`boolean`, default `true`)
  - `requireApproval` (`boolean`, default `true`)
  - `allowReadOnlyGetters` (`boolean`, default `true`)
  - `blockSuspectedCheatMethods` (`boolean`, default `false`)
  - `maxDiscoverMethods` (`int`, default `64`, range `16..256`)
- Extend `AureliaCommands` with `/aurelia modapi <list|approve <id>|approve-always <id>|deny <id>|revoke <id_or_sig>|clear>`:
  - Emits `mod_api_approval_resolved` on `EventQueue` when pending requests are approved or denied so Muse waiting on `/events/wait` wakes up immediately!
- Add HTTP routes in `BrainBridgeServer`, `BridgeState`, `CompanionSessionManager`, and `AureliaMod`:
  - `POST /world/inspect_block_api`
  - `POST /world/invoke_block_api`
  - `GET /mod_api/approvals`
- Extend Lua Skill Sandbox (`LuaStaticValidator`, `SkillHostBridge`, `LuaSandboxEngine`, `MinecraftSkillHostBridge`):
  - Add `inspect_block_api` and `invoke_block_api` to `LuaStaticValidator.ALLOWED_HOST_METHODS` (27 total methods).
  - Add `default` methods `inspectBlockApi(...)` and `invokeBlockApi(...)` to `SkillHostBridge`.
  - Bind synchronous `host.inspect_block_api(x, y, z, opts?)` and `host.invoke_block_api(x, y, z, method, args?, opts?)` in `LuaSandboxEngine` with `SkillStepTrace` recording.
  - Wire both in `MinecraftSkillHostBridge` to `ModApiBridge`.

### 2.4 OpenAPI `1.7.0`, Docs & System Map Sync
- Bump `mod_version` (`gradle.properties`) and `info.version` (`src/main/resources/openapi/aurelia-openapi.yaml`) to `1.7.0`.
- Document `/world/inspect_block_api`, `/world/invoke_block_api`, `/mod_api/approvals`, `mod_api_*` events, `[mod_api]` config, and the 2 new Lua `host.*` methods in `aurelia-openapi.yaml`, `_shared/api-contract.md`, and `_shared/subsystems-advanced.md`.
- Update impacted `map/` cards (`brain-bridge-server.md`, `bridge-state-and-events.md`, `lua-skill-runtime.md`, `config-and-commands.md`, `effects/CONTEXT.md`) and add `map/objects/engine/dynamic-mod-api-bridge.md`.

## 3. Out of Scope

- Arbitrary Java/Groovy script compilation or static/constructor reflection.
- Passing non-value mod objects (e.g., custom `SpellData` or `RecipeHolder` structs) as method arguments.
- Allowing `/aurelia trust` to silently bypass `requireApproval` on unapproved mutators (owner must approve each new method signature once via `[Approve Always]`, or explicitly set `[mod_api].requireApproval = false` in config).
- Modifying `Dist.CLIENT` rendering or Ghost Preview (`m25`).

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/modapi/ModApiPolicy.java` | create | Pure-Java anti-RCE blocklists, value-type checks, cheat heuristics, 1-hop `Optional`-unwrapping discovery, and safe reflective invocation |
| `src/main/java/dev/aurelia/modapi/ModApiApprovalStore.java` | create | Pure-Java atomic `approved_mod_methods.json` persistence, pending `maN` queue, one-shot grants, and revoke/clear lifecycle |
| `src/main/java/dev/aurelia/modapi/ModApiBridge.java` | create | Server-side `inspectBlockApi` / `invokeBlockApi`, `SafetyGuard` + reach checks, clickable chat approval prompts, and automatic block/client sync |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[mod_api]` config section and clamped resolvers |
| `src/main/java/dev/aurelia/command/AureliaCommands.java` | edit | Add `/aurelia modapi <list\|approve\|approve-always\|deny\|revoke\|clear>` commands |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add `BlockApiInspectRequest`, `BlockApiInvokeRequest`, and `WorldOperations` methods |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Route `POST /world/inspect_block_api`, `POST /world/invoke_block_api`, and `GET /mod_api/approvals` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Own `ModApiApprovalStore` + `ModApiBridge`, wire routes, commands, and `MinecraftSkillHostBridge` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Wire `config/aurelia/approved_mod_methods.json`, `[mod_api]` suppliers, and `MinecraftWorldOperations` |
| `src/main/java/dev/aurelia/skills/LuaStaticValidator.java` | edit | Add `inspect_block_api` and `invoke_block_api` to `ALLOWED_HOST_METHODS` (27 total) |
| `src/main/java/dev/aurelia/skills/SkillHostBridge.java` | edit | Add default `inspectBlockApi` and `invokeBlockApi` methods |
| `src/main/java/dev/aurelia/skills/LuaSandboxEngine.java` | edit | Bind `host.inspect_block_api` and `host.invoke_block_api` with `SkillStepTrace` recording |
| `src/main/java/dev/aurelia/skills/MinecraftSkillHostBridge.java` | edit | Delegate Lua `inspect_block_api` and `invoke_block_api` to `ModApiBridge` |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Bump to `1.7.0` and document `/world/inspect_block_api`, `/world/invoke_block_api`, `/mod_api/approvals`, `mod_api_*` events, and Lua bindings |
| `gradle.properties` | edit | Bump `mod_version` to `1.7.0` |
| `_shared/api-contract.md` & `_shared/subsystems-advanced.md` | edit | Document Dynamic Mod API Bridge endpoints and Lua bindings |
| `src/test/java/dev/aurelia/modapi/ModApiPolicyTest.java` | create | Offline JUnit 5 tests for RCE blocklists, 1-hop `Optional` unwrapping (`FakeReactorController`), enum/value coercion, read-only getter vs mutator classification, and cheat warnings |
| `src/test/java/dev/aurelia/modapi/ModApiApprovalStoreTest.java` | create | Offline JUnit 5 tests for atomic JSON persistence, pending dedupe/expiry, one-shot grants, permanent approval, revoke, clear, and corrupt backup recovery |
| `src/test/java/dev/aurelia/skills/LuaHostApiV2Test.java` | edit | Add tests for `host.inspect_block_api` and `host.invoke_block_api` static validation, approval-required response, and execution |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add HTTP tests for `/world/inspect_block_api`, `/world/invoke_block_api`, `/mod_api/approvals`, and OpenAPI `1.7.0` |
| `map/objects/engine/dynamic-mod-api-bridge.md` & impacted `map/` cards | create/edit | Document Dynamic Mod API Bridge and update change-impact index |

## 5. Architecture / Contract Impact

- Locked decisions affected: none — preserves the 2-layer architecture, Cobalt sandbox isolation, and `SafetyGuard` guarantees in `_shared/decisions.md` while closing the proprietary-GUI-packet gap safely via human-approved signatures.
- Contract additions (`1.7.0`):
  - `POST /world/inspect_block_api`
  - `POST /world/invoke_block_api`
  - `GET /mod_api/approvals`
  - Events: `mod_api_approval_requested`, `mod_api_approval_resolved`, `mod_api_invoked`
  - Lua Host API methods: `host.inspect_block_api`, `host.invoke_block_api`

## 6. Verification Plan (for `02_deliver`)

1. Pure-Java isolation check on `ModApiPolicy.java`, `ModApiApprovalStore.java`, `LuaStaticValidator.java`, `SkillHostBridge.java`, and `LuaSandboxEngine.java` (zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports).
2. `./gradlew.bat test build --no-daemon` (all existing + new `ModApiPolicyTest`, `ModApiApprovalStoreTest`, Lua, and HTTP tests pass with 0 failures).
3. Live NeoForge 1.21.1 server smoke test (`./gradlew.bat runServer --no-daemon`):
   - Verify `GET /openapi.yaml` reports `1.7.0`.
   - Verify `POST /world/inspect_block_api` on a vanilla `BlockEntity` (e.g., furnace/chest) succeeds cleanly and returns `methods: []` (confirming `net.minecraft.*` classes are strictly filtered out!).
   - Verify `GET /mod_api/approvals` returns `{ ok: true, approved: [], pending: [] }` and `/aurelia modapi list` succeeds cleanly.
   - Verify a Lua skill calling `host.inspect_block_api(...)` validates and runs cleanly via `POST /skills/save` + `POST /skills/run` with `0` Aurelia errors in `run/logs/latest.log`.
4. `python -I _tools/index.py _shared milestones && python -I _tools/links.py`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
