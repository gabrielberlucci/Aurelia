# Spec - m27-companion-navigation

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

The companion must find a physically usable route to the action's actual destination, including when the first move takes it farther away.

- [ ] Walk around suspended pipes and machine protrusions without jumping against them. Traverse carpet, bottom slabs, stairs, doors and water exits as before.
- [ ] Fly through an offset elevated opening in a glass enclosure. With the opening sealed and destruction disabled, stop with a bounded failure and no block changes.
- [ ] Follow a moving owner around corners, settle inside the configured band and stay still through small target oscillations. Harmless contact never triggers escape.
- [ ] Inspect a distant chest once despite competing faces and a blocked first approach. Pause an unreachable blueprint placement with its checkpoint intact.
- [ ] Meet the work limits in section 2 under all five scenarios, including retries. Cancellation releases movement and pending work by the next action tick.

## 2. In Scope

### A. One collision model for planning and movement

Use the live player bounding box (normally 0.6 x 1.8), pose and entity collision context. Adapt loaded world collision shapes to pure-Java boxes. Include neighboring shapes extending into the swept volume. Treat boundary contact as legal and positive overlap as blocked. Keep hazard and interaction rules separate from clearance.

Validate the whole transition, including diagonal corners, headroom and landing. For steps, test lift, horizontal travel and descent to supported fractional feet height. Require a floor-connected supporting surface under the footprint for an automatic step. A floating thin shape cannot qualify by max Y alone. Allow passage underneath only with full clearance. Keep explicit jump, door, swim, break and bridge transitions. Recheck clearance after any required world change.

### B. Goals, search and execution

- Keep point callers compatible. A near goal accepts any valid position within caller tolerance. A reach goal accepts a stance satisfying the caller's eye-to-hit reach and access rules. Score distance to the acceptable region. Recheck the live predicate before reporting arrival, including after partial routes.
- For creative and hover-capable jetpacks, use a clear direct segment or bounded 3D A* with vertical and horizontal neighbors, no floor requirement and full body clearance. Check takeoff and landing. Reject blocked direct hover even when altitude or distance favors flight. Prefer a viable walk over repeated failed takeoffs. Preserve provider priority, energy reserve and safe landing on provider loss. Never model Elytra or scaffolding as hover.
- Raise the proposed default search limit from 2,048 to 4,096 expansions per search. Honor explicit maxPathNodes settings. Resume the frontier across ticks. Share **256 expansions per companion per tick** across modes and retries. Yield after 2 ms of planning at work boundaries, including neighbor queries and smoothing. Use a monotonic clock and resume unfinished work. Keep world reads on the server thread, reject unloaded space and discard stale work on stop, world change or superseding action.
- Budget yield means pending. On search cap, follow a safe partial route only if it advances the best goal distance. Allow up to eight partial segments and three recovery replans per stationary goal, respecting stricter existing limits. Never reset these counters for a face swap or mode switch. An exhausted frontier with no alternative fails promptly. Preserve existing failure codes and progress reporting. Count actual route advancement during detours and exclude pending search from physical stuck timers.
- Smooth only uninterrupted walk or hover runs with swept clearance and valid support throughout grounded travel. Preserve mandatory transitions and hazard costs. Revalidate the next segment from the real pose before steering. Brake before turns and arrival, disable sprint inside stopping distance and jump only for a validated transition. A blocked edge triggers replanning with a penalty.

### C. Action behavior

- **Follow** keeps the existing start above maxDistance and stop at or below minDistance. Update the live goal without discarding a safe prefix on each one-block shift. Coalesce ordinary route refreshes to one per five ticks. Stop immediately within range and invalidate unsafe or obsolete routes immediately. Preserve failure cooldown, portal and boat handling.
- **Reflexes** trace the triggering inputs before changing thresholds. Add negative and positive fixtures for eye suffocation, submersion and hostile retreat. Fix reproduced false signals at their source. Retain debounce, imminent danger priority and emergency interruption. Resume only after validating the route again.
- **Inspect** check direct access first. Pin the canonical container, face, hit and stance across ticks. Revalidate on obstruction, target change or failed approach. Try up to three distinct legal stances total, honoring requested side and double chests. Keep the final direct check on failure. If still blocked, return one terminal error. Preserve idempotence, menu cleanup and safety denials.
- **Build** consume placement navigation outcomes as restock already does. Continue while moving, recheck reach on arrival and try another stance on invalid arrival within the same retry budget. On terminal failure stop motion and use pauseWithReason with the navigation cause and target coordinates. Preserve the pending block, inventory and checkpoint. Resume must plan afresh.

## 3. Out of Scope

Spatial scan, multiblock recognition and Lua API polish belong to m28. No Baritone dependency, mod ID exceptions, new movement providers, Elytra rewrite, forced chunk loading, automatic rescue or expanded destructive permissions.

## 4. Planned Files & Modules

Paths relative to src/main/java/dev/aurelia unless indicated.

| Path | Action | Purpose |
|---|---|---|
| locomotion/BlockGeometryClassifier.java, PathGrid.java, LocomotionController.java | edit | Live shape adapter, steering and mode lifecycle |
| locomotion/TraversalGeometry.java, NavigationGoal.java | create | Testable clearance and goal predicates |
| locomotion/AStarPathfinder.java, config/AureliaConfig.java | edit | Incremental search, hover edges and limits |
| action/FollowAction.java, action/ContainerInspectAction.java, storage/ContainerAccessResolver.java | edit | Stable pursuit and alternative stances |
| survival/SurvivalReflexController.java, SurvivalReflexEvaluator.java | edit if reproduced | Correct hazard inputs or decisions |
| builder/BuildBlueprintAction.java | edit | Handle placement failure and resume |
| src/test/java/dev/aurelia/ (repo root) | create / edit | Geometry, search, action and reflex regression fixtures |

## 5. Architecture / Contract Impact

No changes to [locked decisions](../../_shared/decisions.md) or the [HTTP contract](../../_shared/api-contract.md). Preserve the [20 TPS engine](../../_shared/subsystems-core.md), SafetyGuard checks at planning and execution, confirmations and action cancellation. Existing configured budgets remain valid. Record measured cost before accepting the higher default.

## 6. Verification Plan (for 02_deliver)

1. Run `.\gradlew.bat test build`. Add deterministic tests for a pipe spanning Y 0.25-0.50 versus a slab ending at 0.50, a low ceiling, a diagonal pinch, an overhanging neighbor and the vanilla transitions in section 1. Assert every smoothed edge remains traversable.
2. With a fake clock test yield/resume, explicit 128-node cap, a multi-segment corridor, a U-shaped detour, a sealed goal, cancellation and a changed obstacle. Assert expansion counts, bounded retries, no stale steering and no success on partial arrival.
3. Replay moving targets for 100 ticks, then oscillate within the band for 40 ticks. Assert at most 20 ordinary refreshes during pursuit and zero restarts or jumps while settled. Verify harmless contact and low health alone do not interrupt follow. Verify sustained suffocation, actual drowning and imminent creepers still preempt it.
4. Test a distant double chest with equal alternatives, obstruct the pinned stance mid-route, then seal all approaches. Assert one inspection on success and bounded failure otherwise. Force placement failure and invalid arrival, verify pause without item use, reopen access and resume exactly once.
5. On a NeoForge server repeat with real cables, a chest 64 blocks away and a glass room with a 1 x 2 opening above floor level around a corner. Run open and sealed variants with creative flight and an available hover jetpack. Test low energy and protected blocks. Record routes, outcomes, replans, peak expansions, planning p95/max and server tick times over 60 seconds against idle. Investigate sustained drops below 20 TPS. Mark unavailable modpack cases unverified in check.md.
6. Run `python -I _tools/index.py milestones` and `python -I _tools/links.py`.

## Owner Check

Review the proposed limits, default budget and pause behavior. Reply to approve before 02_deliver starts.
