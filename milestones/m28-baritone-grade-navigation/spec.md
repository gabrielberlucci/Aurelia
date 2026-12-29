# Spec - m28-baritone-grade-navigation

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Deliver a calm, physically accurate, 100% server-side navigation and flight engine that handles real ATM10 bases (cables, pipes, ledges, Mekanism SPS enclosures, jetpacks, and flying owners) without external pathfinding dependencies or unauthorized block breaking.

- [ ] **Smooth Baritone-grade ground motion & micro-offsets:** Companion navigates around thin/protruding modded cables, pipes, panes, machine corners, and ledges without center-of-block stalls, per-waypoint braking stops, or random hops.
- [ ] **Non-destructive 3D enclosure escape:** Companion inside an enclosed structure (e.g., Mekanism SPS or glass machine room) with any physical exit (door, wall gap, or elevated ceiling opening, even opposite the goal direction) finds and exits it without breaking blocks. When hermetically sealed with destruction denied, it stops cleanly and returns `trapped_in_enclosure` with a compact spatial blockage summary.
- [ ] **Real Jetpack & Creative Flight physics + `flight_mode`:** Iron Jetpacks and Mekanism Jetpacks (FE and hydrogen gas) overcome `-0.08/tick` gravity cleanly without hopping or `flight_stuck`; Creative Flight cruises fast enough to keep up with a flying owner; `flight_mode` (`auto` | `prefer_flight` | `ground_only`) works on `/action/move` and `/action/follow`; under `auto`, follow mirrors owner flight and single routes transition seamlessly between ground and hover.
- [ ] **Calm follow & reflex hygiene:** Normal internal replans emit zero `action_stuck` events (only genuine post-recovery or terminal failures alert). Grazing walls, cables, glass, or stairs never triggers `ESCAPE_SUFFOCATION`, and occluded/non-threatening `Enemy` entities behind glass or walls never trigger survival retreat.
- [ ] **Hover-capable, multi-face inspect & build + long routes:** Distant and elevated container inspections and blueprint placements succeed from any valid grounded or hover stance within `4.5`-block eye-to-hit reach and clear line of sight across permitted faces, chaining long-distance routes (`> 40` blocks) cleanly.
- [ ] **Two-tier verification gate passes:** Automated deterministic fixtures covering every ATM10 failure mode pass AND the live ATM10 world checklist passes before closing the milestone.

## 2. In Scope

### A. Baritone-Inspired Server-Side Movement & Continuous Steering

- **Off-center micro-offsets:** Allow ground traversal to evaluate valid off-center standing points inside cells partially occupied by thin/protruding shapes (cables, pipes, panes, machine collars) instead of failing whenever `(x + 0.5, z + 0.5)` intersects a shape.
- **Physical movement primitives:** Model walk, diagonal, step-up (`<= 0.6`), jump-up, safe drop, door/gate interaction, swim/water-exit, climb, 3D hover, and explicit ground↔hover takeoff/landing transitions with swept-box clearance and fractional floor support.
- **Continuous steering (no per-step braking):** Remove horizontal velocity resets (`setDeltaMovement(0, vy, 0)`) on every waypoint boundary, gentle turn, and pre-jump tick. Anticipate the next waypoint smoothly, preserve jump forward arc, and only brake on sharp reversals, imminent hazards, pending planning stalls, or final arrival.
- **Strict jump gating:** Call `setJumping(true)` only for a validated jump, climb, or water-exit transition — never on flat travel, cable grazing, or settled follow.
- **Long-route chaining:** Support multi-segment advancing sub-goals and long-range clear-air hover corridors (removing the 8-block direct-hover cap) so routes beyond 40–100+ blocks do not exhaust the per-search node budget prematurely.

### B. Non-Destructive 3D Enclosure Escape & Compact Blockage Summary

- **Strict `SafetyGuard` invariant:** Never break player blocks, functional machines, or multiblocks without explicit permission/confirmation.
- **Unbiased 3D flood-fill escape solver (`EnclosureEscapeSolver`):** When goal-directed routing stalls inside a confined area (e.g., an SPS interior where the exit is behind or above the companion), run a bounded, tick-budgeted 3D flood-fill without heuristic bias toward the goal, traversing grounded steps, jumps, doors/gates, ladders, and hover flight (when available) to reach any exterior opening or open-sky clearance, then resume normal routing.
- **Sealed enclosure detection & compact blockage payload (`SpatialBlockageSummary`):** If the flood-fill exhausts a bounded enclosed volume with zero physical exits, halt immediately (no repeated hopping or replan spam) and return terminal code `trapped_in_enclosure` containing a compact summary: enclosed bounds (`min`/`max`), dominant enclosing block IDs, nearest blocked directions, and whether breaking requires owner confirmation. Attach compact blockage summaries **only** on real terminal navigation/inspect/build blocks — never bloat `/world/state`.

### C. Real Flight Physics, Unified Ground↔Hover & `flight_mode`

- **Fix jetpack gravity cancellation:** Update `JetpackFlightSupport` and both `JetpackAdapter` and `MekanismAdapter.MekanismFlightProvider` to compensate Minecraft's `-0.08/tick` gravity and vertical drag, set `player.hasImpulse = true`, and maintain stable hover equilibrium, smooth vertical climb/descent, and horizontal cruise without bouncing on the ground or triggering `flight_stuck`. Retain landing fuel/energy reserve policy.
- **Mekanism hydrogen jetpack fuel support:** In `MekanismAdapter.MekanismFlightProvider`, support reading/draining Mekanism chemical/hydrogen storage on jetpack stacks (reflection/capability-guarded) alongside FE for MekaSuit Bodyarmor.
- **Owner-competitive flight speed & long-range hover:** Raise `CreativeFlightProvider` cruise speed and deceleration curve (and smooth waypoint arrival tolerance) so the companion keeps pace with a flying player; allow long-range swept direct hover segments before falling back to 3D hover A*.
- **Unified ground↔hover transitions:** Allow a single planned route (when hover flight is permitted and available) to take off from ground, clear obstacles/cables/walls/SPS ceilings in 3D hover, and land cleanly back on ground rather than trapping the controller in separate walk-only vs hover-only retry loops.
- **Explicit `flight_mode` contract:** Add optional `flight_mode`: `"auto" | "prefer_flight" | "ground_only"` to `POST /action/move` and `POST /action/follow` (default `"auto"`, keeping `allow_flight: false` mapped to `"ground_only"` for full backwards compatibility):
  - `auto`: mirrors the followed player's flight state in `FollowAction` (if the owner is flying or separates beyond ~12 blocks with flight available, take off immediately and pursue in flight); when grounded nearby, prefer walking and only use hover to overcome obstacles, height gaps, or elevated exits.
  - `prefer_flight`: take off and fly whenever a hover provider is available and headroom allows.
  - `ground_only`: never activate airborne flight providers.

### D. Calm Follow & Survival Reflex Hygiene

- **Silent internal replans:** Keep routine route refreshes, obstacle detours, and mode transitions internal in `FollowAction` and `MoveAction`. Emit `action_stuck` **only** when recovery fails or a terminal blockage occurs, while keeping live replan/progress counters inspectable in `GET /world/state`.
- **Eliminate wall-grazing suffocation:** In `SurvivalReflexController` / `SurvivalReflexEvaluator`, trigger `ESCAPE_SUFFOCATION` only on real suffocation damage or sustained interior eye-center overlap inside a genuinely suffocating full-obstruction shape — never on brief `Entity.isInWall()` grazing against cables, glass panes, stairs, or corners. Remove jittery wall-nudge velocity impulses during normal walking.
- **Eliminate phantom retreat/fear:** In `CombatController` threat scanning, require threats contributing to survival retreat to be genuinely active/reachable (never trigger retreat from an `Enemy` sealed behind glass/walls/fences or a neutral/passive modded entity not targeting the companion or owner).

### E. Hover-Capable, Multi-Face Inspect & Build

- **Expanded stance solver:** Upgrade `ContainerAccessResolver`, `ContainerInspectAction`, and `BuildBlueprintAction` to accept any valid **grounded or hover** position (when hover flight is available) within `4.5`-block eye-to-hit reach and unobstructed interaction ray across any permitted exposed face (honoring explicit `side` when requested and handling double chests).
- **Direct arrival check:** Complete navigation as soon as the companion reaches any valid live eye-to-hit reach stance for the target rather than oscillating toward a single pinned `0.7`-block ground coordinate.
- **Clean pause/error diagnostics:** On terminal `container_unreachable` or paused blueprint placement, stop motion cleanly, preserve checkpoint/inventory, and attach the compact `SpatialBlockageSummary` describing what blocked access.

## 3. Out of Scope

- On-demand `/world/scan` multiblock/machine/cable grouping, standalone spatial summary endpoints, Lua `host.place_block` out-of-reach fixes, and `GET /skills/host_api` signature docs (tracked in [m29-spatial-perception-multiblocks-lua](../m29-spatial-perception-multiblocks-lua/CONTEXT.md)).
- External pathfinding libraries (Baritone, AltoClef) or mandatory client-side navigation hooks.
- New mod adapters beyond fixing existing `JetpackAdapter` and `MekanismAdapter` flight physics/fuel.
- Elytra flight rewrite or automatic breaking of protected blocks.

## 4. Planned Files & Modules

Paths relative to `src/main/java/dev/aurelia/` unless indicated.

| Path | Action | Purpose |
|---|---|---|
| `locomotion/FlightMode.java` | create | `AUTO`, `PREFER_FLIGHT`, `GROUND_ONLY` resolution with `allow_flight` compatibility |
| `locomotion/EnclosureEscapeSolver.java` | create | Bounded, tick-budgeted unbiased 3D non-destructive exit flood-fill (walk + doors + climb + hover) |
| `locomotion/SpatialBlockageSummary.java` | create | Compact blockage diagnostic payload emitted only on terminal blocks (`trapped_in_enclosure`, unreachable targets) |
| `locomotion/TraversalGeometry.java`, `locomotion/PathGrid.java`, `locomotion/NavigationGoal.java` | edit | Off-center micro-offsets around thin modded shapes, unified ground↔hover queries, multi-face reach goals |
| `locomotion/AStarPathfinder.java`, `locomotion/LocomotionController.java` | edit | Unified ground↔hover transitions, continuous steering (no per-step brake), long-route chaining, escape integration |
| `provider/FlightHierarchy.java` | edit | Owner-competitive `CreativeFlightProvider` cruise/arrival physics and smooth stop/hover hold |
| `adapter/flight/JetpackFlightSupport.java`, `adapter/flight/JetpackAdapter.java`, `adapter/tech/MekanismAdapter.java` | edit | Gravity-compensated `-0.08/tick` thrust + `hasImpulse`, smooth hover/cruise, Mekanism hydrogen fuel support |
| `action/FollowAction.java`, `action/MoveAction.java` | edit | `flight_mode`, owner-flight mirroring, silent internal replans (`action_stuck` only on genuine failures) |
| `action/ContainerInspectAction.java`, `storage/ContainerAccessResolver.java`, `builder/BuildBlueprintAction.java` | edit | Ground + hover reach stances, multi-face live arrival, compact blockage summary on terminal failure/pause |
| `survival/SurvivalReflexController.java`, `survival/SurvivalReflexEvaluator.java`, `combat/CombatController.java` | edit | Eliminate wall-grazing false suffocation and occluded/non-threatening phantom retreats |
| `bridge/BrainBridgeServer.java`, `bridge/BridgeState.java` | edit | Wire optional `flight_mode` on `/action/move` and `/action/follow` |
| `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, `_shared/subsystems-core.md`, `README.md` | edit | Document `flight_mode`, `trapped_in_enclosure`, and compact blockage details in sync |
| `src/test/java/dev/aurelia/` (repo root) | create / edit | Deterministic ATM10-modeled regression fixtures for geometry, steering, escape, jetpack gravity, follow, reflexes, inspect, and build |

## 5. Architecture / Contract Impact

- **Locked decisions (`_shared/decisions.md`):** Preserved (100% server-side core, zero external pathfinding deps, strict `SafetyGuard`, 20 TPS tick budget).
- **REST / OpenAPI contract (`_shared/api-contract.md`, `aurelia-openapi.yaml`):** Backwards-compatible addition of optional `flight_mode` (`"auto" | "prefer_flight" | "ground_only"`) on `POST /action/move` and `POST /action/follow`, new terminal error code `trapped_in_enclosure`, and optional compact `blockage` details object on terminal navigation/inspect/build failures.
- **Core subsystems (`_shared/subsystems-core.md`):** Update section 3 (locomotion, unified ground↔hover, non-destructive escape, and flight physics).

## 6. Verification Plan (for `02_deliver`)

### Tier 1 — Automated Deterministic Suite
1. Run `.\gradlew.bat test build` and verify zero failures, including `BrainBridgeServerTest` OpenAPI parity.
2. **Thin geometry & continuous steering fixtures:** Suspended/side-protruding cables (`0.25–0.50` Y and side offsets), ledges, and multi-block straight/corner runs; assert off-center clearance, zero horizontal velocity wipe on straight waypoints, and zero spurious jumps.
3. **Non-destructive enclosure escape fixtures:** Mekanism-style SPS enclosure with (a) an elevated 1×2 ceiling/wall opening opposite the goal direction (assert clean exit without breaking blocks) and (b) a hermetically sealed enclosure with destruction disabled (assert zero block changes, immediate stop, `trapped_in_enclosure`, and populated `SpatialBlockageSummary`).
4. **Jetpack & Creative Flight physics fixtures:** Simulate Minecraft `-0.08/tick` gravity and drag over 40+ ticks for Iron Jetpack and Mekanism Hydrogen/FE jetpack; assert clean lift-off, stable hover hold (no ground bounce), horizontal cruise, landing-reserve descent, and Creative Flight matching high-speed moving targets; test `auto`, `prefer_flight`, and `ground_only`.
5. **Follow & reflex hygiene fixtures:** Moving owner on foot and flying; assert owner-flight mirroring, zero `action_stuck` events during normal replans/corners, zero false `ESCAPE_SUFFOCATION` on wall/cable grazing, and zero phantom retreat from mobs behind glass/walls (while real suffocation damage, drowning, lava, and imminent reachable creepers still trigger).
6. **Distant & elevated inspect/build fixtures:** Inspect and place against elevated (`Y + 3`) and distant (`> 60` blocks) targets with competing faces and cables; assert grounded and hover arrival within `4.5` reach, single inspection/placement, and clean pause with blockage summary when sealed.

### Tier 2 — Mandatory Live ATM10 Verification Gate (Required Before `done`)
7. Build the mod JAR and run live in the owner's real **ATM10** world with a recorded pass/fail checklist in `check.md`:
   - Walk cleanly through real modded cables/pipes and around machine corners with zero random hops.
   - Enter a real Mekanism SPS and verify non-destructive exit through its real opening (and clean `trapped_in_enclosure` if sealed).
   - Fly with a real Jetpack and with Creative Flight following the flying owner — verify actual sustained flight (no single-hop bounce or `flight_stuck`) and responsive speed.
   - Follow the owner around the base — verify zero false `action_stuck` alarms, zero random jumps, and zero phantom fear/retreat.
   - Inspect a distant and/or elevated container/machine and verify smooth one-shot arrival and inspection.
   - Verify `flight_mode: "prefer_flight"` and `"ground_only"` explicitly from Muse/API calls.
8. Run `python -I _tools/index.py _shared milestones` and `python -I _tools/links.py`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
