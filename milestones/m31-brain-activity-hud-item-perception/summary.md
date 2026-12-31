# Delivery Summary - m31-brain-activity-hud-item-perception

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Hybrid brain activity tracking (`BrainActivityTracker`):** observes `GET /events/wait` and authenticated HTTP tool calls to infer `idle`, endpoint-aware labels (`scanning...`, `inspecting...`, `researching...`, `checking storage...`, `checking quests...`, `planning build...`, `looking at screen...`, `writing skill...`), `thinking...`, and `brain paused` after 90s of link silence, with a 4s reconnect grace window and a 90s thinking safety cap.
- **Explicit `POST /status`:** sets or clears Muse's explicit HUD/overhead status label (max 64 chars, `ttl_seconds` clamped 1..120 default 60, `clear_on_wait` default true, `clear: true` / `status: "idle"`), returns `409 companion_offline` when offline, and aligns `POST /chat/send`'s optional `status` with the same explicit slot.
- **Layered status priority (`CompanionStatusResolver`):** strict `survival > combat > action > explicit > inferred > social > baseline` resolution; `SurvivalReflexController`, `CombatController`, `ActionRunner`, and `SleepAction` now use per-layer setters/clearers so finishing an action/reflex/combat never clobbers active thinking or explicit status.
- **Animated category-colored HUD/overhead (`CompanionHudOverlay`):** pulsing status dot, animated ellipsis (`.`, `..`, `...`), and category accent colors (amber brain work, cyan actions/chatting, emerald idle, coral combat/survival, lavender sleeping, muted gray `brain paused`), all client-side with `StatusSyncPayload` kept wire-compatible.
- **Automatic real-player item-handoff perception (`ItemTransferCoalescer` + `CompanionCoopHandler`):** keeps the `1.6`-block base pickup radius and adds a `6`-block deliberate handoff range for real `ServerPlayer` throwers who are looking at Muse (reserving the item with `item.setTarget` so the giver cannot re-pick it during the pickup delay), excludes `SyntheticPlayer` and null throwers, measures actual picked counts across inventory and backpack overflow, coalesces drops over a 30-tick quiet window (80-tick cap), briefly turns Muse's head toward the giver, and publishes `player_item_transfer` (`source: "drop"`). `AureliaMod`'s `ItemTossEvent` listener marks the real-player thrower because NeoForge's `onPlayerTossEvent` passes `dropAround` as `traceItem`, so plain `Q` drops never call `ItemEntity.setThrower`.
- **Session-scoped inventory UI diffing:** tracks real-player `CompanionInventoryMenu` sessions by UUID, keeps the baseline across tab/page switches, and publishes one net-diff `player_item_transfer` (`source: "inventory_ui"`) when the viewer closes the menu, logs out, or the companion leaves.
- **Contract and docs sync:** `aurelia-openapi.yaml` (`1.14.0`, 67 paths / 68 routes, `operationId: updateCompanionStatus`, `StatusUpdateResponse`), `_shared/api-contract.md`, `_shared/subsystems-core.md`, `README.md`, and the 4 affected `map/` cards.

## Files Created or Changed

- `src/main/java/dev/aurelia/bridge/BrainActivityTracker.java` — pure-Java activity tracker, endpoint label mapper, explicit status TTL store, and snapshot.
- `src/main/java/dev/aurelia/player/CompanionStatusResolver.java` — pure-Java layered status resolver.
- `src/main/java/dev/aurelia/player/ItemTransferCoalescer.java` — pure-Java drop coalescer and inventory diff helper.
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — owns `BrainActivityTracker`.
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — `POST /status`, tracker hooks on requests/waits/session join-leave, and `POST /chat/send` explicit status.
- `src/main/java/dev/aurelia/player/CompanionCoopHandler.java` — layered status setters, tracker polling, real-player thrower detection, coalescer publishing, session-scoped inventory diffing, and giver head-turn.
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — wires tracker/event queue/autonomy hooks and logout cleanup.
- `src/main/java/dev/aurelia/action/ActionRunner.java`, `src/main/java/dev/aurelia/action/SleepAction.java`, `src/main/java/dev/aurelia/combat/CombatController.java`, `src/main/java/dev/aurelia/survival/SurvivalReflexController.java` — per-layer status updates.
- `src/main/java/dev/aurelia/client/CompanionHudOverlay.java` — animated ellipsis, pulsing dot, and category colors.
- `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, `_shared/subsystems-core.md`, `README.md` — contract and docs sync.
- `map/objects/core/brain-bridge-server.md`, `map/objects/core/bridge-state-and-events.md`, `map/objects/companion/coop-and-inventory-ui.md`, `map/objects/companion/client-module-and-mixins.md` — map cards refreshed.
- `src/test/java/dev/aurelia/bridge/BrainActivityTrackerTest.java`, `src/test/java/dev/aurelia/player/CompanionStatusResolverTest.java`, `src/test/java/dev/aurelia/player/ItemTransferCoalescerTest.java` — new pure JUnit 5 suites.
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — `POST /status`, activity transitions, and OpenAPI parity coverage.

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements: `./gradlew test build --no-daemon --console=plain` -> `BUILD SUCCESSFUL`, `370` tests, `0` failures, `0` errors; `build/libs/aurelia-1.14.0.jar` produced; `python -I _tools/index.py ... && python -I _tools/links.py` -> `199 files, 944 links and inputs checked, 0 broken`.
- Tier 2 live in-game checks are pending owner verification (listed in `check.md`).

## Deviations & Follow-Ups

- Deviations from `spec.md`: none.
- Follow-ups for next milestones: complete the Tier 2 live in-game checks in `check.md` before setting `status: done`; CI `auto-release` is expected to bump `mod_version` to `1.15.0` on push. Live-test follow-up: the `Q`-drop handoff range was widened to `6` blocks when the giver is looking at Muse, and `AureliaMod` now marks the real-player thrower on `ItemTossEvent` (NeoForge's `onPlayerTossEvent` passes `dropAround` as `traceItem`, so plain `Q` drops never called `ItemEntity.setThrower`).
