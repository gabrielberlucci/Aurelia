---
type: object
title: Co-op Presence and Inventory UI
description: Smart bed sleeping, item pickup, tabbed companion inventory/armor/backpack/curios menu, expressions, and status sync
cluster: companion
universe: live
status: verified
verified: 2026-12-27 (commit 1dcffde on main)
entity: src/main/java/dev/aurelia/player/CompanionCoopHandler.java
---

# Co-op Presence and Inventory UI

Server-side co-op presence coordinator (`CompanionCoopHandler`) and live chest-style inventory exchange screen (`CompanionInventoryMenu`).

## Why this shape

Handling social/QoL behaviors locally at 20 TPS (greeting double-crouch, turning toward speakers, picking up dropped items, joining a nearby free bed, broadcasting subtle HUD activity states, and opening Muse's live inventory + integrated backpack on right-click) keeps co-op play responsive without cloud round-trips.

## Shape

- `CompanionCoopHandler` manages greeting animation (`GREETING_TOTAL_TICKS = 22`), transient status pulses (`idle`, `thinking...`, `chatting`, `sleeping`, plus action/combat/survival statuses) synced via `StatusSyncPayload`, dropped item pickup, and smart bed sleeping (`CompanionCoopHandler.java:46-130`).
- Integrates optionally with `UnifiedStorageService` (`setUnifiedStorageService`) so right-click handoff can expose equipped backpack slots alongside Muse's vanilla inventory.
- `CompanionInventoryMenu` (registered via `AureliaMenus.COMPANION_INVENTORY`) extends `AbstractContainerMenu` with tabbed views (`INVENTORY`, `ARMOR`, `BACKPACK`, `CURIOS`), exposing Muse's live inventory, armor/offhand, equipped backpack + upgrade slots, and dynamic Curios slots; rendered on Aurelia clients by `CompanionInventoryScreen`.

Citations: `src/main/java/dev/aurelia/player/CompanionCoopHandler.java:46-130`, `src/main/java/dev/aurelia/player/CompanionInventoryMenu.java:1-50`, `src/main/java/dev/aurelia/player/AureliaMenus.java:13-22`, `src/main/java/dev/aurelia/client/CompanionInventoryScreen.java:29-60`

## Connected to

- **owns:** transient activity status state, greeting/sleep timers, `CompanionInventoryMenu`
- **owned-by:** [CompanionSessionManager](session-manager.md)
- **joins:** [Client Module and Mixins](client-module-and-mixins.md) (`StatusSyncPayload` -> `CompanionHudOverlay` + `AntiPauseHandler`, plus `SleepStatusMixin`), [UnifiedStorageService](../storage-memory/unified-storage-service.md)
- **looks-like-but-is-not:** [ContainerInspector](../storage-memory/container-inspector.md) (inspects world/mod containers for Muse; `CompanionInventoryMenu` is for a real player exchanging items with Muse)

## If you change this

- **Hits:** `CompanionSessionManager` (`onServerTick`, `onEntityInteract`, `onRealPlayerChat`, `broadcastChat`), `StatusSyncPayload`, and `CompanionHudOverlay`.
- **Does not hit:** `SafetyGuard` or `BrainBridgeServer` HTTP contract.

## Surfaces

| Surface | Role |
|---|---|
| Real player (right-click, chat, sleeping, dropping items) | triggers co-op behaviors and opens `CompanionInventoryMenu` |
| Engine controllers (`ActionRunner`, `SurvivalReflexController`, `CombatController`) | update companion HUD status strings |

## See

- Co-op Handler: [CompanionCoopHandler.java](../../../src/main/java/dev/aurelia/player/CompanionCoopHandler.java)
- Inventory Menu & Registration: [CompanionInventoryMenu.java](../../../src/main/java/dev/aurelia/player/CompanionInventoryMenu.java), [AureliaMenus.java](../../../src/main/java/dev/aurelia/player/AureliaMenus.java)
- Client Screen: [CompanionInventoryScreen.java](../../../src/main/java/dev/aurelia/client/CompanionInventoryScreen.java)
