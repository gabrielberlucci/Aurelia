pass

# Verification Check - m20-real-world-pathfinding-drowning-fix

## Commands Run

1. `./gradlew test && ./gradlew build`
   - Result: `BUILD SUCCESSFUL` (exit code 0)
   - Tests: `suites=47 tests=215 failures=0 errors=0 skipped=0`
   - Artifact built: `build/libs/aurelia-1.2.1.jar` (`1,919,691` bytes)
   - Note: First test attempt caught 3 extra `y` args in `LocomotionController.java` calls to `GroundProgressTracker` (fixed) and missing end-wall containment in two new `AStarPathfinderTest` fixtures (fixed); full suite passed cleanly on re-run.

2. `python -I _tools/index.py _shared milestones && python -I _tools/links.py`
   - Result: exit code 0
   - Output: `wrote _shared/_index.md: 7 notes`, `wrote milestones/_index.md: 23 notes`, `154 files, 767 links and inputs checked, 0 broken`

## Acceptance Criteria Checklist

- [x] `PathGrid` and `MinecraftPathGrid` distinguish carpets/thin snow (`OPEN`), bottom slabs/bottom stairs (`PARTIAL_STEP`), closed hand-openable doors/fence gates (`DOOR_CLOSED`, gated by `SafetyGuard` `INTERACT`), iron doors (`SOLID`), and fences/walls (`TALL_SOLID`, blocked for `JUMP_UP` and `DROP` landings).
- [x] Ground stuck detection measures net goal progress and horizontal displacement via pure-Java `GroundProgressTracker`.
- [x] Replanning escalates failed step node penalties (`+25.0` then `Double.POSITIVE_INFINITY`) via `PathOptions.nodePenalties` so replans vary the route.
- [x] Partial paths enforce `MAX_PARTIAL_SEGMENTS = 8`, stagnation (`partial_path_no_progress` after 2 stagnant segments without `>= 1.5` gain), and endpoint loop detection (`partial_path_loop`) via pure-Java `PartialPathGuard`.
- [x] Water exits require `(x, y+2, z)` headroom and boost upward velocity (`0.36` on horizontal bank collision); drop shafts validate intermediate body clearance and reject `TALL_SOLID`/`HAZARD` landings; tighter arrival on `DROP`/`JUMP_UP`/`PARTIAL_STEP` and bounded first-replan ledge/water rescue nudge.
- [x] `SurvivalReflexEvaluator` and `SurvivalReflexController` gate `ESCAPE_DROWNING` and drowning alerts strictly on `submergedInWater && lowAir`.
- [x] `mod_version` bumped to `1.2.1` in `gradle.properties`.
