---
type: object
title: SafetyGuard, ConfirmationManager, and PlayerBlockTracker
description: Three-tier safety policy (foreign FTB claims hard-deny, player/functional blocks, rare items) and confirmation lifecycle
cluster: engine
universe: live
status: verified
verified: 2026-12-27 (commit 1dcffde on main)
entity: src/main/java/dev/aurelia/safety/SafetyGuard.java
---

# SafetyGuard, ConfirmationManager, and PlayerBlockTracker

Pure-Java safety policy engine (`SafetyGuard`), interactive confirmation lifecycle manager (`ConfirmationManager`), and per-dimension `SavedData` block tracker (`PlayerBlockTracker`).

## Why this shape

Enforcing foreign-claim hard denials inside `SafetyGuard` ensures `/aurelia trust` can never bypass another team's FTB Chunks claim; keeping `SafetyGuard` and `ConfirmationManager` pure Java lets `SafetyGuardTest` verify every allow/deny/confirm/expiry rule offline while `PlayerBlockTracker` persists real-player builds across restarts.

## Shape

- `SafetyGuard.evaluateBlock` checks in order: (1) foreign FTB Chunks claim via `ClaimChecker` -> **hard deny** (never bypassed by trust or confirmation), (2) `INTERACT` on unclaimed/allied -> allow, (3) `PlayerBlockTracker` or functional/`BlockEntity` block -> requires `/aurelia trust` or approved `confirmationId` (`SafetyGuard.java:63-130`). Rare-item checks mirror the trust-or-confirmation gate (`RARE_RARITY_NAMES`, `SAFETY_RARE_ITEMS`).
- `ConfirmationManager` issues short IDs (`c1`, `c2`, ...), publishes `safety_confirmation_requested`, resolves via `/aurelia confirm`/`deny` or direct chat replies (`yes`/`no`), expires pending prompts on tick, and grants 300s (`APPROVAL_GRANT_TTL_SECONDS`) scoped approvals (`ConfirmationManager.java:24-100`).
- `PlayerBlockTracker` persists up to `200_000` packed `BlockPos` longs per dimension in `SavedData` (`aurelia_player_blocks`), updated by `AureliaMod.onBlockPlaced` / `onBlockBroken` (`PlayerBlockTracker.java:16-79`), while `AureliaWorldState` persists operator runtime flags (`/aurelia trust`) on the Overworld in `aurelia_world_state` (`AureliaWorldState.java:12-50`).
- `RescuePolicy` is a pure-Java safeguard evaluator for `POST /action/rescue`, enforcing alive-only, combat-lock, cooldown, and verified stuck-freshness (`STUCK_EVENT_FRESHNESS_MS = 60_000`) or owner confirmation/trust (`RescuePolicy.java:11-45`).

Citations: `src/main/java/dev/aurelia/safety/SafetyGuard.java:19-130`, `src/main/java/dev/aurelia/safety/ConfirmationManager.java:22-100`, `src/main/java/dev/aurelia/safety/PlayerBlockTracker.java:16-79`, `src/main/java/dev/aurelia/safety/AureliaWorldState.java:12-50`, `src/main/java/dev/aurelia/safety/RescuePolicy.java:11-45`

## Connected to

- **owns:** `FUNCTIONAL_EXACT_IDS`, pending confirmations, scoped approval grants, `aurelia_player_blocks` SavedData
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md) (`SafetyGuard`, `ConfirmationManager`) and per-dimension `ServerLevel` data storage (`PlayerBlockTracker`)
- **joins:** [FTB Adapters](../providers-adapters/ftb-adapters.md) (`FtbChunksAdapter`), [Locomotion](locomotion-and-scanner.md), [ActionRunner](action-runner-and-actions.md), [ContainerInspector](../storage-memory/container-inspector.md), [Category Providers](../providers-adapters/category-providers.md) (`FlightHierarchy`, `NativeTeleportProvider`), [Config and Commands](../core/config-and-commands.md)
- **looks-like-but-is-not:** [WorldMemoryStore](../storage-memory/world-memory-store.md) (JSON world memory for Muse; `PlayerBlockTracker` is Minecraft NBT `SavedData`)

## If you change this

- **Hits:** `LocomotionController`, `MineAction`, `InteractAction`, `ContainerInspector`, `FlightHierarchy` (scaffolding), `NativeTeleportProvider`, `SurvivalReflexController` (suffocation mining), `AureliaCommands` (`/aurelia trust`, `/aurelia confirm`, `/aurelia deny`), and `SafetyGuardTest`.
- **Does not hit:** Read-only `WorldStateSerializer` snapshots or client HUD overlays.

## Surfaces

| Surface | Role |
|---|---|
| Real player (`/aurelia trust`, `/aurelia confirm`/`deny`, chat `yes`/`no`, placing/breaking blocks) | mutates trust, resolves confirmations, populates `PlayerBlockTracker` |
| `POST /safety/request_confirmation` | creates pending confirmations |
| All mutating world/item operations | query `SafetyGuard` before acting |

## See

- Guard: [SafetyGuard.java](../../../src/main/java/dev/aurelia/safety/SafetyGuard.java)
- Confirmations: [ConfirmationManager.java](../../../src/main/java/dev/aurelia/safety/ConfirmationManager.java)
- Block Tracker & World State: [PlayerBlockTracker.java](../../../src/main/java/dev/aurelia/safety/PlayerBlockTracker.java), [AureliaWorldState.java](../../../src/main/java/dev/aurelia/safety/AureliaWorldState.java)
- Rescue Policy: [RescuePolicy.java](../../../src/main/java/dev/aurelia/safety/RescuePolicy.java)
- Tests: [SafetyGuardTest.java](../../../src/test/java/dev/aurelia/safety/SafetyGuardTest.java)
