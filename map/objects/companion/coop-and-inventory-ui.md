---
type: object
title: Co-op Presence and Inventory UI
description: Smart bed sleeping, real-player item-handoff perception, tabbed companion inventory/armor/backpack/curios menu, expressions, and layered status sync
cluster: companion
universe: live
status: verified
verified: 2026-12-31 (commit 4a01473 on main)
entity: src/main/java/dev/aurelia/player/CompanionCoopHandler.java
---

# Co-op Presence and Inventory UI

Server-side co-op presence coordinator (`CompanionCoopHandler`) and live chest-style inventory exchange screen (`CompanionInventoryMenu`).

## Why this shape

Handling social/QoL behaviors locally at 20 TPS (greeting double-crouch, turning toward speakers, picking up dropped items, joining a nearby free bed, broadcasting subtle HUD activity states, and opening Muse's live inventory + integrated backpack on right-click) keeps co-op play responsive without cloud round-trips.

## Shape

- `CompanionCoopHandler` manages greeting animation (`GREETING_TOTAL_TICKS = 22`), layered status resolution through `CompanionStatusResolver` (`survival > combat > action > explicit > inferred > social > baseline`) synced via `StatusSyncPayload`, dropped item pickup, smart bed sleeping, and real-player item-handoff perception (`CompanionCoopHandler.java:1-900`).
- `BrainActivityTracker` snapshots drive the explicit/inferred/baseline layers every tick; `setSurvivalStatus`/`setCombatStatus`/`setActionStatus`/`setSocialStatus` and their clearers replace flat overwrites, while legacy `setStatus(...)` delegates to the action layer.
- Real-player `Q` drops within the `1.6`-block base pickup box, or within a `6`-block deliberate handoff range when the giver is looking at Muse (reserved via `item.setTarget`), are measured across inventory and backpack overflow, coalesced by `ItemTransferCoalescer` (30-tick quiet window / 80-tick cap), and published as `player_item_transfer` (`source: "drop"`). `AureliaMod`'s `ItemTossEvent` listener marks the real-player thrower because NeoForge's `onPlayerTossEvent` passes `dropAround` as `traceItem`, so plain `Q` drops never call `ItemEntity.setThrower`; `CompanionInventoryMenu` exchanges are tracked per viewer UUID and flushed as a net diff (`source: "inventory_ui"`) when the viewer closes the menu, logs out, or the companion leaves.
- Integrates optionally with `UnifiedStorageService` (`setUnifiedStorageService`) so right-click handoff can expose equipped backpack slots alongside Muse's vanilla inventory.
- `CompanionInventoryMenu` (registered via `AureliaMenus.COMPANION_INVENTORY`) extends `AbstractContainerMenu` with tabbed views (`INVENTORY`, `ARMOR`, `BACKPACK`, `CURIOS`), exposing Muse's live inventory, armor/offhand, equipped backpack + upgrade slots, and dynamic Curios slots; rendered on Aurelia clients by `CompanionInventoryScreen`.

Citations: `src/main/java/dev/aurelia/player/CompanionCoopHandler.java:1-900`, `src/main/java/dev/aurelia/player/CompanionStatusResolver.java:1-80`, `src/main/java/dev/aurelia/player/ItemTransferCoalescer.java:1-260`, `src/main/java/dev/aurelia/player/CompanionInventoryMenu.java:1-50`, `src/main/java/dev/aurelia/player/AureliaMenus.java:13-22`, `src/main/java/dev/aurelia/client/CompanionInventoryScreen.java:29-60`

## Connected to

- **owns:** transient activity status state, greeting/sleep timers, `CompanionInventoryMenu`
- **owned-by:** [CompanionSessionManager](session-manager.md)
- **joins:** [Client Module and Mixins](client-module-and-mixins.md) (`StatusSyncPayload` -> `CompanionHudOverlay` + `AntiPauseHandler`, plus `SleepStatusMixin`), [BridgeState and EventQueue](../core/bridge-state-and-events.md) (`BrainActivityTracker`, `EventQueue`), [UnifiedStorageService](../storage-memory/unified-storage-service.md)
- **looks-like-but-is-not:** [ContainerInspector](../storage-memory/container-inspector.md) (inspects world/mod containers for Muse; `CompanionInventoryMenu` is for a real player exchanging items with Muse)

## If you change this

- **Hits:** `CompanionSessionManager` (`onServerTick`, `onEntityInteract`, `onRealPlayerChat`, `onRealPlayerLoggedOut`, `broadcastChat`), `BrainActivityTracker`, `CompanionStatusResolver`, `ItemTransferCoalescer`, `StatusSyncPayload`, `CompanionHudOverlay`, and the `player_item_transfer` event contract.
- **Does not hit:** `SafetyGuard` or `BrainBridgeServer` HTTP routes (except the `POST /status` explicit-status slot consumed through `BrainActivityTracker`).

## Surfaces

| Surface | Role |
|---|---|
| Real player (right-click, chat, sleeping, dropping items) | triggers co-op behaviors and opens `CompanionInventoryMenu` |
| Engine controllers (`ActionRunner`, `SurvivalReflexController`, `CombatController`) | update companion HUD status strings |

## See

- Co-op Handler: [CompanionCoopHandler.java](../../../src/main/java/dev/aurelia/player/CompanionCoopHandler.java)
- Inventory Menu & Registration: [CompanionInventoryMenu.java](../../../src/main/java/dev/aurelia/player/CompanionInventoryMenu.java), [AureliaMenus.java](../../../src/main/java/dev/aurelia/player/AureliaMenus.java)
- Client Screen: [CompanionInventoryScreen.java](../../../src/main/java/dev/aurelia/client/CompanionInventoryScreen.java)
