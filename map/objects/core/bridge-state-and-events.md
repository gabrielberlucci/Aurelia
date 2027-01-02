---
type: object
title: BridgeState and EventQueue
description: Pure-Java shared runtime state, BrainActivityTracker, WorldOperations contract, and long-poll event ring buffer
cluster: core
universe: live
status: verified
verified: 2027-01-02 (commit 8d66e03 on main)
entity: src/main/java/dev/aurelia/bridge/BridgeState.java
---

# BridgeState and EventQueue

Pure-Java runtime state container (`BridgeState`) and thread-safe bounded ring buffer (`EventQueue`) shared between `BrainBridgeServer`, `/aurelia` commands, and the simulation engine.

## Why this shape

Keeping `BridgeState` and `EventQueue` free of Minecraft classes allows `BrainBridgeServerTest` and `EventQueueTest` to run cleanly in pure JUnit without booting a Minecraft server, while holding thread-safe atomics across virtual HTTP threads and the server tick thread.

## Shape

- `BridgeState` holds atomic flags/refs: `autonomyMode` (`off`/`assist`/`partner`), `serverRunning`, `companionOnline`, `worldPaused`, `trustedMode`, `bindAddress`, `activeActionSummary`, `latestOpportunitySnapshot` (containing `OpportunityItem` entries), `snapshotUnread`, and the pure-Java `BrainActivityTracker` (`brainActivityTracker()`) used for inferred/explicit HUD status (`BridgeState.java:20-190`). Switching away from `partner` clears cached snapshots; toggling `trustedMode` re-applies `OpportunityPolicy` live.
- Declares all request/result DTO records (including `CommandActionRequest`, `BlockInspectRequest`, `BlockApiInspectRequest`, `BlockApiInvokeRequest`, `ContainerClickButtonRequest`, `hitOffset` on `InteractActionRequest`, `/knowledge/*`, `QuestClaimRequest`, `SkillSaveRequest`, `SkillListRequest`, `SkillRunRequest`, `BuildBlueprintCreateRequest`, `BuildSchematicUploadRequest`, `BuildBomRequest`, `BuildPreviewRequest`, `BuildExecuteRequest`, `VisionCaptureRequest`, and `skill_state` mutations) and the `WorldOperations` interface (including `commandAction`, `listCommands`, `inspectBlock`, `inspectBlockApi`, `invokeBlockApi`, `listModApiApprovals`, `clickContainerButton`, `/quests/*`, `/skills/*`, `/build/*`, async `CompletableFuture` `requestPlayerViewCapture`, and `buildOpportunitySnapshot`).
- `EventQueue` maintains a bounded FIFO ring buffer (`DEFAULT_CAPACITY = 500`) with monotonic `nextEventId`, `EventPriority` classification (`high`, `normal`, `telemetry`; unknown future events default to `normal`), and `ReentrantLock`/`Condition` wake-up for priority-aware `waitForEvents(sinceId, timeout, mode, includeTelemetry)` (`important` default suppresses telemetry while advancing `last_id`; `chat` returns only `player_chat` with `last_chat_id` while leaving `last_id == sinceId`; `all` or `include_telemetry=true` includes telemetry with `player_chat` ordered first). Carries compact metadata events such as `player_view_shared` (no raw base64 payloads) and `player_item_transfer` (real-player `drop` and `inventory_ui` item handoffs).

Citations: `src/main/java/dev/aurelia/bridge/BridgeState.java:18-175`, `src/main/java/dev/aurelia/bridge/EventQueue.java:18-126`

## Connected to

- **owns:** `EventQueue` (injected into `BridgeState`), `BrainActivityTracker`, `WorldOperations` contract and bridge DTOs
- **owned-by:** [AureliaMod](aurelia-mod.md)
- **joins:** [BrainBridgeServer](brain-bridge-server.md), [Config and Commands](config-and-commands.md), [CompanionSessionManager](../companion/session-manager.md), [SafetyGuard](../engine/safety-guard.md)
- **looks-like-but-is-not:** [WorldMemoryStore](../storage-memory/world-memory-store.md) (disk-persisted world memory; `BridgeState` is ephemeral runtime state)

## If you change this

- **Hits:** `AureliaMod.MinecraftWorldOperations`, `BrainBridgeServer`, `BrainActivityTracker`, `AureliaCommands`, `CompanionSessionManager`, `CompanionCoopHandler`, and `BrainBridgeServerTest` / `EventQueueTest`.
- **Does not hit:** On-disk persistence (`muse_identity.json`, `aurelia_world_memory.json`, or player `.dat` files).

## Surfaces

| Surface | Role |
|---|---|
| `BrainBridgeServer` | reads state, calls `WorldOperations`, awaits `EventQueue` |
| `AureliaCommands` | reads status; mutates `autonomyMode` and `trustedMode` |
| Engine controllers (`ActionRunner`, `SurvivalReflexController`, `CombatController`, `ConfirmationManager`) | publish events to `EventQueue` and update `activeActionSummary` |

## See

- Source: [BridgeState.java](../../../src/main/java/dev/aurelia/bridge/BridgeState.java)
- Queue & Autonomy DTO: [EventQueue.java](../../../src/main/java/dev/aurelia/bridge/EventQueue.java), [OpportunityItem.java](../../../src/main/java/dev/aurelia/autonomy/OpportunityItem.java)
- Tests: [EventQueueTest.java](../../../src/test/java/dev/aurelia/bridge/EventQueueTest.java)
