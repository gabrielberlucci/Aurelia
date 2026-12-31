pass

# Check - m31-brain-activity-hud-item-perception

## Tier 1 - Automated Deterministic Suite

### Commands run

1. `./gradlew test build --no-daemon --console=plain`
   - Result: `BUILD SUCCESSFUL`
   - Tests: `370` total, `0` failures, `0` errors.
   - New suites:
     - `dev.aurelia.bridge.BrainActivityTrackerTest`: 8 tests, 0 failures
     - `dev.aurelia.player.CompanionStatusResolverTest`: 4 tests, 0 failures
     - `dev.aurelia.player.ItemTransferCoalescerTest`: 6 tests, 0 failures
     - `dev.aurelia.bridge.BrainBridgeServerTest`: 30 tests, 0 failures (includes `m31StatusEndpointAndActivityTransitionsWork` and OpenAPI parity)
   - Artifact: `build/libs/aurelia-1.14.0.jar` (`mod_version` unchanged at `1.14.0`; CI `auto-release` bumps to `1.15.0` on push).

2. `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py`
   - Result: indexes regenerated; `199 files, 944 links and inputs checked, 0 broken`.

### Coverage notes

- `BrainActivityTrackerTest`: parked wait -> `idle`, empty-timeout reconnect grace, wake-with-events -> `thinking...` until wait re-entry, endpoint label hold -> `thinking...` -> `brain paused` after 90s, explicit status TTL/`clear_on_wait`/`idle`, `/session/leave` reset, player-event priming, effective status precedence.
- `CompanionStatusResolverTest`: strict `survival > combat > action > explicit > inferred > social > baseline` precedence, clearing action falls through to `thinking...`, baseline `idle` vs `brain paused`, blank/null handling.
- `ItemTransferCoalescerTest`: 30-tick quiet window, 80-tick max cap, identical-entry merge, per-player isolation, `computeDiff` added/removed/mixed/rearranged-empty, snapshot aggregation.
- `BrainBridgeServerTest`: `POST /status` auth/validation/`409 companion_offline`/TTL clamp/`clear`/`status: "idle"`, `clear_on_wait: false` across an empty wait, tool route label, wait wake -> `thinking...` -> re-entry clears, OpenAPI `operationId: updateCompanionStatus` / `StatusUpdateResponse` / `player_item_transfer` parity.

## Tier 2 - Live In-Game Verification Gate (pending owner verification)

Live-test follow-up applied: `AureliaMod` now marks the real-player thrower on `ItemTossEvent` (NeoForge's `onPlayerTossEvent` passes `dropAround` as `traceItem`, so plain `Q` drops never called `ItemEntity.setThrower`), and the `Q`-drop handoff range was widened to `6` blocks when the giver is looking at Muse.

The following live checks are **pending owner verification** before setting `status: done`:

- [ ] **Thinking & tool activity visibility:** Ask Muse a complex multi-step question or trigger a long reasoning/research sequence (>15-30s) - confirm the HUD pill and overhead tag show animated `researching...` / `scanning...` / `thinking...` (amber pulsing dot + animated dots) instead of dropping to `idle` after 12s, and return to green `idle` once she finishes and re-enters `/events/wait`.
- [ ] **Brain paused visibility:** Stop/pause Muse's bridge loop for >90s - confirm the HUD transitions cleanly to muted gray `brain paused` and recovers immediately when she reconnects.
- [ ] **Automatic `Q`-drop perception & trash safety:** Drop a requested item while looking at Muse (`Q` within the `6`-block handoff range, including outside the `1.6`-block base radius) without typing `"dropei"` - confirm she turns toward you, emits one coalesced `player_item_transfer` event, wakes `/events/wait`, pulses `thinking...`, and reacts automatically. Also drop trash 3-5 blocks away while not looking at Muse - confirm she completely ignores it.
- [ ] **Inventory UI exchange perception:** Right-click Muse, switch across tabs (`Inventory` / `Armor` / `Backpack`), place and/or remove items, and close the UI - confirm zero events fire during tab switches and one accurate net-diff `player_item_transfer` event wakes Muse on close.

## Verdict

Tier 1 automated gate: **pass**. Tier 2 live checks remain pending owner verification before `status: done`.
