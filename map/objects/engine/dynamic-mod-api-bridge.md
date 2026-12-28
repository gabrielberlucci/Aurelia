---
type: object
title: Dynamic Mod API Bridge
description: Governed anti-RCE mod BlockEntity/controller reflection discovery, clickable chat approvals, auto block-sync, and Lua bindings
cluster: engine
universe: live
status: verified
verified: 2026-12-28 (m26-dynamic-mod-api-bridge on main)
entity: src/main/java/dev/aurelia/modapi/ModApiBridge.java
---

# Dynamic Mod API Bridge

Governed runtime reflection bridge (`dev.aurelia.modapi`) allowing Muse (via REST and Lua skills) to inspect and invoke proprietary modded `BlockEntity`/controller methods without per-mod Java adapters.

## Why this shape

Many modded machines expose controls (e.g., Extreme Reactors on/off, control rod insertion, side configs) only via custom client GUI packets instead of vanilla `ContainerData` or NeoForge capabilities. Splitting the pure-Java policy and approval store (`ModApiPolicy`, `ModApiApprovalStore`) from the server bridge (`ModApiBridge`) enables exhaustive offline anti-RCE and 1-hop `Optional` unwrapping unit tests while gating live mutators behind human approval and automatic block/client sync.

## Shape

- **Anti-RCE policy (`ModApiPolicy`, pure Java):** enforces hardcoded non-configurable package blocklists (`java.*`, `javax.*`, `sun.*`, `jdk.*`, `net.minecraft.*`, `net.neoforged.*`, `com.mojang.*`, `cpw.mods.*`, `org.lwjgl.*`, `io.netty.*`, `org.apache.*`, `org.slf4j.*`, `com.google.*`, `org.squiddev.*`, `dev.aurelia.*`) and dangerous type blocklists (`Class`, `ClassLoader`, `Method`, `Field`, `Constructor`, `Runtime`, `Process`, `Unsafe`, `File`, `Path`, `Socket`, `URL`, `URI`, raw `Object`). Checks both runtime target class and declaring class. Permits value parameters only (primitives/wrappers, `String`, non-blocked `Enum`, and string-matched `Direction`, `ResourceLocation`, `BlockPos`). Supports 1-hop 0-arg safe getters unwrapping `java.util.Optional`, deduplicates across public mod interfaces/superclasses, classifies safe read-only getters (`get*`/`is*`/`has*`/`can*`), and flags suspected resource/cheat mutators (`cheat_warning: true`).
- **Approval persistence (`ModApiApprovalStore`, pure Java):** persists permanent approvals atomically to `config/aurelia/approved_mod_methods.json` keyed by `mod_id|class|hop_path|method|param_types`; manages deduplicated pending requests (`ma1`, `ma2`, ..., `120s` TTL) and single-use one-shot grants (`300s` TTL); backs up corrupt JSON files to `.corrupt-<ts>.bak`.
- **Server bridge (`ModApiBridge`):** enforces `[mod_api]` config flags, alive companion, loaded chunk, reach (`<= 4.5` mutators, `<= 64.0` safe read-only getters), `SafetyGuard` (`BlockOperation.INTERACT`), and clickable chat buttons (`[Approve Once]`, `[Approve Always]`, `[Deny]`, plus red `[CHEAT WARNING]` banner). `/aurelia trust` does NOT bypass unapproved mutators. Mutators post-sync via `setChanged()`, `level.sendBlockUpdated(..., Block.UPDATE_ALL)`, and `level.blockUpdated(...)`. Emits `mod_api_approval_requested`, `mod_api_approval_resolved`, and `mod_api_invoked` on `EventQueue`.

## Connected to

- **owns:** `config/aurelia/approved_mod_methods.json`, pending `maN` queue, one-shot grants
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [BrainBridgeServer](../core/brain-bridge-server.md), [BridgeState and EventQueue](../core/bridge-state-and-events.md), [Config and Commands](../core/config-and-commands.md), [Lua Skill Runtime](lua-skill-runtime.md), [SafetyGuard](safety-guard.md)

## If you change this

- **Hits:** `ModApiPolicy`, `ModApiApprovalStore`, `ModApiBridge`, `BrainBridgeServer` (`/world/inspect_block_api`, `/world/invoke_block_api`, `/mod_api/approvals`), `AureliaConfig` (`[mod_api]`), `AureliaCommands` (`/aurelia modapi`), `LuaStaticValidator`, `SkillHostBridge`, `LuaSandboxEngine`, `MinecraftSkillHostBridge`, `aurelia-openapi.yaml`, and `modapi/*Test`.
- **Does not hit:** `AureliaClientMod`, mixins, or `IdentityStore`.

## Surfaces

| Surface | Role |
|---|---|
| `POST /world/inspect_block_api`, `POST /world/invoke_block_api`, `GET /mod_api/approvals` | discovery, governed execution, and approval inspection |
| `host.inspect_block_api`, `host.invoke_block_api` | synchronous Lua skill bindings (27 total `host.*` methods) |
| `/aurelia modapi <list\|approve\|approve-always\|deny\|revoke\|clear>` | operator chat management and clickable prompt targets |

## See

- Policy: [ModApiPolicy.java](../../../src/main/java/dev/aurelia/modapi/ModApiPolicy.java)
- Store: [ModApiApprovalStore.java](../../../src/main/java/dev/aurelia/modapi/ModApiApprovalStore.java)
- Bridge: [ModApiBridge.java](../../../src/main/java/dev/aurelia/modapi/ModApiBridge.java)
- Tests: [ModApiPolicyTest.java](../../../src/test/java/dev/aurelia/modapi/ModApiPolicyTest.java), [ModApiApprovalStoreTest.java](../../../src/test/java/dev/aurelia/modapi/ModApiApprovalStoreTest.java)
