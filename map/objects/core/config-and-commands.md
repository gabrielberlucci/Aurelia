---
type: object
title: Config and Commands
description: NeoForge common/client TOML configs and the /aurelia Brigadier command tree
cluster: core
universe: live
status: verified
verified: 2026-12-28 (commit 4d2cd7a on main)
entity: src/main/java/dev/aurelia/config/AureliaConfig.java
---

# Config and Commands

NeoForge configuration specs (`AureliaConfig` for common/server, `AureliaClientConfig` for client) and the `/aurelia` Brigadier command tree (`AureliaCommands`).

## Why this shape

All engine thresholds are read via clamped resolver suppliers (`AureliaConfig::resolved*`) so TOML reloads take effect safely without out-of-range values; `ensureApiKey()` auto-generates and persists a 256-bit hex secret on first boot so users never start an unauthenticated bridge.

## Shape

- `AureliaConfig` defines 13 TOML sections (`bridge`, `autonomy` including `idleSnapshotSeconds`/`snapshotCooldownSeconds`/`maxOpportunities`, `player`, `coop`, `safety`, `locomotion`, `survival`, `knowledge`, `skills` including `directBlueprintMaxBlocks`, `builder`, `adapters`, `vision`, and `mod_api`) in `aurelia-common.toml`.
- `AureliaClientConfig` defines client-only toggles (`antiPause`, HUD/overhead status display, `showGhostPreview`, `ghostPreviewOpacity`, `ghostPreviewMaxRenderBlocks`, `ghostPreviewRenderMode`, `showGhostPreviewInspector`, `ghostPreviewInspectorMode` (`"auto" | "always" | "never"`), `ghostPreviewInspectorMaxDistance`, `allowVisionCapture`, `showVisionIndicator`, `visionHotkeyFormat`, `visionHotkeyMaxWidth`, `visionHotkeyMaxHeight`) registered by `AureliaClientMod`.
- `AureliaCommands` registers `/aurelia status | vision [status|enable|disable] | knowledge [status|rebuild] | skills [list|status|stop] | build <status|preview <clear|layer <all|single|upto|up|down> [y]|mode <models|boxes>>|pause|resume [build_id]|cancel> | autonomy <mode|snapshot> | trust [on|off|status] | confirm [id] | deny [id] | modapi <list|approve <id>|approve-always <id>|deny <id>|revoke <signature>|clear> | join | leave | tp | unstuck | respawn`.

Citations: `src/main/java/dev/aurelia/config/AureliaConfig.java:30-355`, `src/main/java/dev/aurelia/config/AureliaClientConfig.java:10-98`, `src/main/java/dev/aurelia/command/AureliaCommands.java:60-198`

## Connected to

- **owns:** `AureliaConfig.SPEC`, `AureliaClientConfig.SPEC`, `/aurelia` Brigadier tree
- **owned-by:** [AureliaMod](aurelia-mod.md) (common config + commands) and [Client Module and Mixins](../companion/client-module-and-mixins.md) (client config)
- **joins:** [BridgeState and EventQueue](bridge-state-and-events.md), [CompanionSessionManager](../companion/session-manager.md)
- **looks-like-but-is-not:** [IdentityStore](../companion/identity-store.md) (`config/muse_identity.json` is JSON identity data, not a NeoForge `ModConfigSpec`)

## If you change this

- **Hits:** Adding a common config value requires passing its `resolved*` supplier from `AureliaMod.onServerStarted` into `CompanionSessionManager`; changing `/aurelia` subcommands affects operator rescue/confirmation workflows.
- **Does not hit:** `BrainBridgeServer` HTTP routes (except `bridge.*` host/port/apiKey/timeout read at startup).

## Surfaces

| Surface | Role |
|---|---|
| Server / Singleplayer operator | edits `aurelia-common.toml` / `aurelia-client.toml` and runs `/aurelia` |
| `AureliaMod` & `AureliaClientMod` | register specs and read resolved values |

## See

- Common Config: [AureliaConfig.java](../../../src/main/java/dev/aurelia/config/AureliaConfig.java)
- Client Config: [AureliaClientConfig.java](../../../src/main/java/dev/aurelia/config/AureliaClientConfig.java)
- Commands: [AureliaCommands.java](../../../src/main/java/dev/aurelia/command/AureliaCommands.java)
