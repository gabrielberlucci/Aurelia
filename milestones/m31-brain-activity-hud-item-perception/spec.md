# Spec - m31-brain-activity-hud-item-perception

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Eliminate two co-op friction points in Aurelia: (1) Muse appearing `idle` in Minecraft while the LLM is actually reasoning, inspecting, or chaining non-action tool calls beyond the legacy 12-second chat pulse, and (2) players having to type `"dropei"` in chat after dropping items for Muse or placing/removing items through her inventory UI.

- [ ] **Hybrid automatic BrainBridge activity tracking (`BrainActivityTracker`):** Tracks the full `GET /events/wait` and HTTP tool-call lifecycle automatically:
  - Parked on an open `GET /events/wait` (plus a short ~4s reconnect grace window after an empty timeout) resolves to `idle` (brain linked and ready).
  - Waking from `GET /events/wait` with events or an `opportunity_snapshot`, or invoking any non-wait tool endpoint, transitions immediately to an endpoint-aware label (e.g., `scanning...`, `inspecting...`, `researching...`, `checking storage...`, `checking quests...`, `planning build...`, `looking at screen...`, `writing skill...`) for ~5s and then holds `thinking...` until Muse re-enters `GET /events/wait`, starts a physical action, or hits the 90s safety cap.
  - No open `GET /events/wait` and no authenticated HTTP call for >90s transitions baseline status to `brain paused` so the player can clearly distinguish a paused/disconnected brain link from an actively thinking companion.
- [ ] **Explicit `POST /status` endpoint & OpenAPI parity:** Adds `POST /status` allowing Muse to publish a custom status label (up to 64 chars) with optional `ttl_seconds` (default 60s, clamped 1..120s) and `clear_on_wait` (default `true`), or clear back to automatic status (`status: "idle"` or `clear: true`). Aligns `POST /chat/send`'s optional `status` field with the same explicit-status layer and keeps `aurelia-openapi.yaml` (matching current `gradle.properties` `mod_version`, without manually pre-bumping so CI `auto-release` bumps cleanly to `1.15.0` on push), `_shared/api-contract.md`, and `README.md` in sync.
- [ ] **Layered status priority (`CompanionStatusResolver`):** Replaces flat status overwrites in `CompanionCoopHandler` with strict priority layering so finishing an action, reflex, or chat pulse never clobbers an active `thinking...` or explicit status:
  1. Survival emergency (`SurvivalReflexController`)
  2. Active combat (`CombatController`)
  3. Active physical action / explicit sleep (`ActionRunner`, `SleepAction`)
  4. Explicit brain status (`POST /status` / `POST /chat/send` `status`)
  5. Inferred brain activity (`BrainActivityTracker`: endpoint label -> `thinking...`)
  6. Social pulses (`chatting` 3s pulse, co-op `sleeping`)
  7. Baseline (`idle` when brain link is active; `brain paused` when link is inactive >90s)
- [ ] **Polished animated 2-line HUD & overhead indicator (`CompanionHudOverlay`):** Keeps the compact 2-line HUD pill and overhead `[status]` tag while adding a subtle pulsing indicator dot and animated ellipsis (`.`, `..`, `...`) during thinking/researching/scanning/inspecting/planning states, plus distinct accent colors by category (amber = thinking/researching/scanning/planning, cyan = acting/chatting, emerald = idle/ready, red/orange = combat/survival alert, lavender = sleeping, muted gray = `brain paused`).
- [ ] **Automatic debounced `Q`-drop perception without trash vacuuming:** Keeps Muse's `1.6`-block pickup range (no auto-walking toward distant floor items), detects items picked up into either her main inventory or backpack overflow strictly when the `ItemEntity` thrower/owner is a **real `ServerPlayer`** (ignoring mined blocks, mob loot, and Muse's own drops), coalesces rapid consecutive drops from the same player over a ~1.5s (30 ticks) quiet window (with a 4s / 80-tick max flush cap), briefly turns Muse's head toward the giver when idle/non-critical, and publishes one aggregated `player_item_transfer` event (`source: "drop"`) to `EventQueue`.
- [ ] **Session-scoped `CompanionInventoryMenu` transfer perception:** Tracks real-player inventory exchange sessions across `INVENTORY`, `ARMOR`, and `BACKPACK` tabs without firing spurious events on tab switches; when the player closes the menu, computes the net diff (`items_added` and `items_removed`) and publishes a single `player_item_transfer` event (`source: "inventory_ui"`) if any net change occurred.
- [ ] **End-to-end wake-up chain & verification gate:** Publishing `player_item_transfer` immediately wakes `GET /events/wait`, which automatically triggers `thinking...` on the HUD/overhead tag. Automated deterministic JUnit tests (`.\gradlew.bat test build`) and live in-game verification pass before closing `m31`.

## 2. In Scope

### A. Pure-Java Brain Activity Tracking & Layered Status Resolution

- **`BrainActivityTracker` (new pure-Java class in `dev.aurelia.bridge`):**
  - Thread-safe tracker owned by `BridgeState` (injectable `Clock` / `LongSupplier` nanos for deterministic unit testing).
  - Tracks:
    - `activeWaiters` count (`AtomicInteger` incremented on entering `GET /events/wait`, decremented in `finally`).
    - `lastWaitCompletedWithWorkNanos` (set when `GET /events/wait` returns non-empty events or a non-null `opportunity_snapshot`).
    - `lastWaitTimedOutEmptyNanos` (set when `GET /events/wait` times out with zero events and no snapshot; grants a `WAIT_RECONNECT_GRACE_MS = 4_000` window where baseline remains `idle`).
    - `lastHttpActivityNanos` (updated on every authenticated non-`/health` request, excluding empty-timeout wait polls when computing thinking expiry, while still counting as link liveness).
    - `lastToolLabel` + `lastToolNanos` (endpoint-specific label active for `TOOL_LABEL_HOLD_MS = 5_000`).
    - `explicitStatus` + `explicitExpiresNanos` + `explicitClearOnWait` (set by `POST /status` or `POST /chat/send` `status`; automatically cleared when a new `GET /events/wait` enters and `explicitClearOnWait == true`).
    - `THINKING_CAP_MS = 90_000` and `LINK_INACTIVE_MS = 90_000`.
  - Endpoint-to-label mapping (only for non-wait, non-health, non-action-starting read/planning/meta routes — actions started via `/action/*` or `/build/execute` are already surfaced by `ActionRunner`):
    - `/world/scan`, `/world/spatial_summary` -> `"scanning..."`
    - `/world/inspect_block`, `/world/inspect_block_api`, `/world/invoke_block_api`, `/container/inspect` -> `"inspecting..."`
    - `/knowledge/*` -> `"researching..."`
    - `/storage/search` -> `"checking storage..."`
    - `/quests/*` -> `"checking quests..."`
    - `/build/blueprint/*`, `/build/schematic/*`, `/build/bom`, `/build/preview` -> `"planning build..."`
    - `/vision/*` -> `"looking at screen..."`
    - `/skills/save`, `/skills/list`, `/skills/host_api` -> `"writing skill..."`
    - `/world/state`, `/memory/world`, `/adapters/*`, `/mod_api/approvals`, `/action/commands` -> `"thinking..."`
    - Note: `/session/join` marks link live (baseline `idle` until work/tools occur); `/session/leave` resets tracker state cleanly.
  - Exposes a lightweight snapshot `BrainActivitySnapshot(String explicitStatus, String inferredStatus, boolean brainLinkActive)` consumed by `CompanionStatusResolver` every server tick (zero allocation in steady state or lightweight record, broadcast only on actual string/vital change).

- **`CompanionStatusResolver` (new pure-Java class in `dev.aurelia.player`):**
  - Resolves the single authoritative HUD/overhead status string from explicit layered inputs:
    1. `survivalStatus` (non-blank -> wins)
    2. `combatStatus` (non-blank -> wins)
    3. `actionStatus` (non-blank -> wins)
    4. `explicitBrainStatus` (non-blank -> wins)
    5. `inferredBrainStatus` (non-blank -> wins)
    6. `socialStatus` (`chatting` / co-op `sleeping`)
    7. Baseline: `"idle"` if `brainLinkActive`, else `"brain paused"`
  - `CompanionCoopHandler` exposes clear layer setters (`setSurvivalStatus`, `setCombatStatus`, `setActionStatus`, `clearSurvivalStatus`, `clearCombatStatus`, `clearActionStatus`) while keeping existing `setStatus(...)` delegating cleanly so no caller breaks.
  - `SurvivalReflexController`, `CombatController`, `ActionRunner`, and `SleepAction` update their respective layer instead of writing `"idle"` over unrelated layers.
  - On `onRealPlayerChat`, `CompanionCoopHandler` keeps turning Muse's head toward the speaker and primes `BrainActivityTracker.onPlayerEventQueued()` (so `thinking...` shows immediately without waiting for network round-trip latency and does not prematurely expire at 12 seconds).

- **New `POST /status` endpoint (`BrainBridgeServer` + `BridgeState` + `aurelia-openapi.yaml`):**
  - Request JSON:
    - `status` (optional string, trimmed, max 64 chars; required unless `clear: true`)
    - `ttl_seconds` (optional integer, default `60`, clamped `1..120`)
    - `clear_on_wait` (optional boolean, default `true`)
    - `clear` (optional boolean, default `false`; if `true` or `status` equals `"idle"`, clears explicit status)
  - Response JSON (`200 OK`): `{ "ok": true, "status": "<effective or cleared>", "explicit_status": "<string|null>", "ttl_seconds": <int>, "clear_on_wait": <bool> }`
  - Updates `BridgeState.brainActivityTracker()` directly (and returns `409 companion_offline` if companion is offline, matching other companion-state routes).
  - `POST /chat/send` with optional `status` routes into the same explicit-status slot (with default TTL 60s and `clear_on_wait: true`), while chat without explicit status still sets the 3s `chatting` social pulse.

### B. Polished Client HUD & Overhead Indicator (`CompanionHudOverlay`)

- Keep `StatusSyncPayload` wire-compatible (no protocol breaking change; reuses `statusText` string up to 64 chars).
- Enhance `CompanionHudOverlay` rendering while preserving the compact 2-line pill and overhead `[status]` tag:
  - **Animated ellipsis:** When `statusText` ends with `"..."` (e.g., `thinking...`, `scanning...`, `researching...`, `inspecting...`, `planning build...`), animate the trailing dots cycling `.` -> `..` -> `...` on a smooth ~450ms cadence (both in the HUD pill and overhead tag).
  - **Pulsing status dot:** Gently modulate the dot alpha/brightness (sinusoidal ~1.2s period) during active brain/thinking states (`thinking`, `scanning`, `inspecting`, `researching`, `checking`, `planning`, `looking`, `writing`).
  - **Category-aware accent colors:**
    - Combat / survival danger (`fight`, `retreat`, `lava`, `drown`, `suffocat`, `snow`, `heal`, `eat`, `totem`, `flee`) -> coral red/orange (`0xFFFF5C5C`)
    - Active brain / thinking / inspecting / researching / planning -> warm amber (`0xFFF5B942`)
    - Physical actions (`min`, `build`, `mov`, `follow`, `craft`, `trad`, `enchant`, `anvil`, `clear`, `restock`, `skill`, `teleport`, `collect`) & `chatting` -> sky cyan (`0xFF56CCF2`)
    - Sleeping -> calm lavender (`0xFFB39DDB`)
    - `brain paused` -> muted slate gray (`0xFF8B949E`), with dimmed status text (`0xFFA0AABB`)
    - `idle` (linked & ready) -> soft emerald (`0xFF4CD964`)

### C. Automatic Real-Player Item-Handoff Perception (`ItemTransferCoalescer` + `CompanionCoopHandler`)

- **`ItemTransferCoalescer` (new pure-Java class in `dev.aurelia.player`):**
  - Pure-Java accumulator and inventory-diff helper with deterministic tick-based debounce:
    - **Drop coalescing:** Records `(playerUuid, playerName, itemId, displayName, count, destination)` tuples (`destination`: `"inventory"` or `"backpack"`). Flushes a player's pending batch once `QUIET_WINDOW_TICKS = 30` (~1.5s) pass without a new drop from that player, OR `MAX_BATCH_TICKS = 80` (~4s) elapse since the first un-flushed drop in that batch. Aggregates stacks of the same `(itemId, displayName, destination)` cleanly.
    - **UI session diffing:** Given a before-snapshot and after-snapshot of Muse's accessible inventory (main 36 + armor 4 + offhand 1 + primary backpack slots), computes compact `items_added` and `items_removed` lists (`{ item, name, count }`). Returns empty if net diff is zero (e.g., player only looked or rearranged slots).
- **Real-player `Q`-drop detection (`CompanionCoopHandler.tickItemPickup`):**
  - Keep existing `ITEM_PICKUP_INFLATE_XZ = 1.6` / `ITEM_PICKUP_INFLATE_Y = 0.75` pickup box (zero auto-walking to distant drops).
  - Additionally, items thrown by a real `ServerPlayer` who is looking at Muse within a `6`-block handoff range are reserved for Muse (`item.setTarget`) and picked up even outside the `1.6`-block box, so deliberate handoffs trigger reliably without vacuuming unrelated trash.
  - Before calling `item.playerTouch(companion)` / backpack overflow insert, inspect the `ItemEntity`'s thrower/owner (`item.getOwner()` resolved against live `ServerPlayer`s or `ItemEntity` thrower UUID, strictly excluding `SyntheticPlayer` and null throwers so mob drops, mined blocks, and Muse's own drops never match).
  - Measure exact delta actually picked up into inventory + backpack overflow (`beforeCount - afterCount`). If `pickedCount > 0` and thrower is a real player:
    - Record into `ItemTransferCoalescer` (`source = "drop"`).
    - If Muse is awake, not in combat/survival emergency, and the giver is within `16` blocks, briefly turn her head toward the giver for natural physical acknowledgment.
  - Tick `ItemTransferCoalescer` inside `CompanionCoopHandler.tick(companion)` and publish each flushed batch to `EventQueue` as `player_item_transfer`.
- **Session-scoped `CompanionInventoryMenu` transfer detection (`CompanionCoopHandler`):**
  - Track active viewer sessions by real-player UUID (`Map<UUID, InventoryExchangeSession>`).
  - When `openCompanionMenu(...)` opens for a real player who does **not** already have an active session, capture the baseline item-count snapshot (main inventory + armor + offhand + primary backpack).
  - When the player switches tabs (`INVENTORY` / `ARMOR` / `BACKPACK` / `CURIOS`) or pages via `openCompanionMenu(...)`, keep the existing session active (do not flush).
  - On each server tick in `CompanionCoopHandler.tick(companion)` (and on player logout/companion leave), check tracked viewers: if the viewer is offline or their `viewer.containerMenu` is no longer a `CompanionInventoryMenu`, capture the post-session snapshot, compute net `items_added` and `items_removed` via `ItemTransferCoalescer.computeDiff(...)`, remove the session, and if either list is non-empty, publish `player_item_transfer` (`source: "inventory_ui"`) immediately to `EventQueue`.
- **Event payload contract (`player_item_transfer` in `EventQueue`):**
  ```json
  {
    "player": "PlayerName",
    "uuid": "00000000-0000-0000-0000-000000000000",
    "source": "drop",
    "items_added": [
      { "item": "minecraft:redstone", "name": "Redstone Dust", "count": 16, "destination": "inventory" }
    ],
    "items_removed": []
  }
  ```
  (For `source: "inventory_ui"`, `items_added` and `items_removed` contain `{ item, name, count }` entries.)
  - Publishing `player_item_transfer` also resets `autonomyIdleTracker` (a real player just interacted with Muse) and wakes `GET /events/wait` immediately.

## 3. Out of Scope

- Automatically walking to or magnetizing floor items outside `1.6` blocks (explicitly avoided to prevent vacuuming discarded player trash). Deliberate handoffs from a real player looking at Muse within the `6`-block handoff range are picked up without walking; unrelated distant drops are ignored.
- Tracking item pickups from mobs, broken blocks, chests, or Muse's own `/action/drop`.
- Tracking Curios slot modifications (the Curios tab in `CompanionInventoryMenu` is already read-only).
- Expanding `CompanionHudOverlay` beyond its compact 2-line badge or breaking `StatusSyncPayload` wire compatibility.
- Adding unrelated world-event listeners (block placement, player movement, container opens).

## 4. Planned Files & Modules

Paths relative to `src/main/java/dev/aurelia/` unless indicated.

| Path | Action | Purpose |
|---|---|---|
| `bridge/BrainActivityTracker.java` | create | Pure-Java thread-safe HTTP & `/events/wait` activity tracker, endpoint label mapper, explicit status TTL/clear-on-wait store, and 90s brain-paused detection |
| `player/CompanionStatusResolver.java` | create | Pure-Java layered priority resolver (`survival > combat > action > explicit > inferred > social > baseline`) |
| `player/ItemTransferCoalescer.java` | create | Pure-Java tick-based `Q`-drop coalescer (30-tick quiet / 80-tick cap) and inventory UI net-diff calculator |
| `bridge/BridgeState.java` | edit | Own `BrainActivityTracker` instance; add `StatusUpdateRequest` DTO if needed |
| `bridge/BrainBridgeServer.java` | edit | Wire `BrainActivityTracker` hooks into `handleRequest`, `handleEventsWait`, `handleChatSend`, `handleSessionJoin`/`Leave`; add `POST /status` handler |
| `player/CompanionCoopHandler.java` | edit | Integrate `CompanionStatusResolver` + `BrainActivityTracker` polling, real-player thrower detection in `tickItemPickup`, `ItemTransferCoalescer`, session-scoped `CompanionInventoryMenu` diffing, and `player_item_transfer` publishing |
| `player/CompanionSessionManager.java` | edit | Pass `BridgeState` / `EventQueue` / `autonomyIdleTracker` hooks into `CompanionCoopHandler`, clean up sessions on leave/logout |
| `action/ActionRunner.java`, `action/SleepAction.java`, `combat/CombatController.java`, `survival/SurvivalReflexController.java` | edit | Use layered status setters/clearers on `CompanionCoopHandler` so ending an action/combat/reflex never overwrites active brain `thinking...` status |
| `client/CompanionHudOverlay.java` | edit | Add pulsing indicator dot, animated ellipsis (`.`, `..`, `...`) for thinking/researching/scanning states, and category-aware accent colors including `brain paused` |
| `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, `_shared/subsystems-core.md`, `README.md` | edit | Document `POST /status` and `player_item_transfer` event, update route counts, and keep OpenAPI `info.version` matching `gradle.properties` (do not manually bump `mod_version`; CI `auto-release` handles SemVer bump) |
| `map/objects/core/brain-bridge-server.md`, `map/objects/core/bridge-state-and-events.md`, `map/objects/companion/coop-and-inventory-ui.md`, `map/objects/companion/client-module-and-mixins.md` | edit | Update codebase map cards after delivery |
| `src/test/java/dev/aurelia/` (repo root) | create / edit | Pure JUnit 5 suites: `BrainActivityTrackerTest`, `CompanionStatusResolverTest`, `ItemTransferCoalescerTest`, plus `BrainBridgeServerTest` coverage for `POST /status`, automatic tracking transitions, and OpenAPI route/`operationId`/version parity |

## 5. Architecture / Contract Impact

- **Locked decisions (`_shared/decisions.md`):** Fully preserved (pure-Java bridge testability, 20 TPS tick safety, optional client payloads, zero external dependencies).
- **REST / OpenAPI contract (`_shared/api-contract.md`, `aurelia-openapi.yaml`):**
  - **Additive route:** `POST /status` (`operationId: updateCompanionStatus`, authenticated, sets or clears Muse's explicit HUD/overhead status label with optional TTL and `clear_on_wait`).
  - **Additive event:** `player_item_transfer` published to `EventQueue` (returned via `GET /events/wait`) for real-player `drop` and `inventory_ui` item exchanges.
  - **Version sync:** Keep `aurelia-openapi.yaml` `info.version` equal to current `gradle.properties` `mod_version` (`1.14.0`) during `02_deliver` so CI `auto-release` (`_tools/bump_version.py`) bumps cleanly to `1.15.0` without double-bumping on push to `main`.
- **Client network protocol (`StatusSyncPayload`):** Zero wire-format breaking changes.

## 6. Verification Plan (for `02_deliver`)

### Tier 1 — Automated Deterministic Suite
1. Run `.\gradlew.bat test build` and verify zero failures across all existing and new tests.
2. **`BrainActivityTrackerTest`:**
   - Assert `/events/wait` active park -> `idle`; empty timeout reconnect within 4s grace -> stays `idle`; wake with events -> `thinking...` until re-entering `/events/wait`.
   - Assert read/planning endpoints (`/world/scan`, `/knowledge/recipes/search`, `/storage/search`, `/build/bom`, etc.) surface endpoint-specific labels for ~5s, then fall back to `thinking...` while still outside `/events/wait`.
   - Assert 90s safety cap transitions stale thinking / silent link to `brain paused`, and any subsequent authenticated call immediately restores live status.
   - Assert explicit `POST /status` respects TTL, `clear_on_wait: true` vs `false`, `"idle"`/`clear: true`, and resets on `/session/leave`.
3. **`CompanionStatusResolverTest`:**
   - Assert strict layer precedence (`survival > combat > action > explicit > inferred > social > baseline`).
   - Assert clearing `actionStatus` while `inferredBrainStatus` is `thinking...` transitions directly to `thinking...` (never flickering to `idle`).
4. **`ItemTransferCoalescerTest`:**
   - Assert rapid multi-item drops from the same player coalesce across the 30-tick quiet window and flush at the 80-tick max cap, merging identical `(itemId, displayName, destination)` entries and keeping separate players isolated.
   - Assert `computeDiff` accurately reports `items_added`, `items_removed`, mixed exchanges, and returns empty when only slots were rearranged with zero net change.
5. **`BrainBridgeServerTest`:**
   - Assert `POST /status` validation (auth, max 64 chars, `ttl_seconds` bounds, `clear: true`, `409 companion_offline`), automatic activity transitions across `/events/wait` and tool routes, and OpenAPI route/`operationId`/version parity.

### Tier 2 — Live In-Game Verification Gate (Required Before `done`)
6. Build the mod JAR and verify live in the owner's Minecraft world (recording results in `check.md`):
   - **Thinking & tool activity visibility:** Ask Muse a complex multi-step question or trigger a long reasoning/research sequence (>15–30s) — confirm the HUD pill and overhead tag show animated `researching...` / `scanning...` / `thinking...` (amber pulsing dot + animated dots) instead of dropping to `idle` after 12s, and return to green `idle` once she finishes and re-enters `/events/wait`.
   - **Brain paused visibility:** Stop/pause Muse's bridge loop for >90s — confirm the HUD transitions cleanly to muted gray `brain paused` and recovers immediately when she reconnects.
   - **Automatic `Q`-drop perception & trash safety:** Drop a requested item right at Muse (`Q` within `1.6` blocks) without typing `"dropei"` — confirm she turns toward you, emits one coalesced `player_item_transfer` event, wakes `/events/wait`, pulses `thinking...`, and reacts automatically. Also drop trash 3–5 blocks away — confirm she completely ignores it.
   - **Inventory UI exchange perception:** Right-click Muse, switch across tabs (`Inventory` / `Armor` / `Backpack`), place and/or remove items, and close the UI — confirm zero events fire during tab switches and one accurate net-diff `player_item_transfer` event wakes Muse on close.
7. Run `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
