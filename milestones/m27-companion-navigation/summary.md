# Delivery Summary - m27-companion-navigation

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Ground and hover navigation use swept player bounds, neighboring block shapes, fractional support, and live segment validation. The controller resumes searches across ticks, limits partial progress and recovery attempts, and reports arrival against the live goal.
- Follow keeps its distance band and failure cooldown while coalescing ordinary route refreshes. Inspection pins an approach and tries up to three distinct legal stances.
- Blueprint placement checks navigation outcomes before pulling or consuming materials. An unreachable placement pauses with its coordinates and cause. Resume plans a fresh approach.
- Immediate suffocation now requires the eye center to intersect a suffocating collision shape. Existing debounce and emergency priorities still apply.

## Files Created or Changed

- `locomotion/`, `config/AureliaConfig.java`, and `provider/FlightHierarchy.java` implement incremental ground and hover routing, collision and goal checks, and the proposed 4,096-node default.
- `action/FollowAction.java`, `action/ContainerInspectAction.java`, `storage/ContainerAccessResolver.java`, `storage/ContainerInspector.java`, and `builder/` consume live routing outcomes.
- `survival/SurvivalReflexController.java` corrects the immediate eye-suffocation input.
- The test suite, engine map cards, configuration and API documentation, and milestone index record the new behavior.

## Verification Results

- `test build` passed with 299 tests. The link checker found zero broken links.
- Live NeoForge runs verified vanilla ground transitions, creative hover through the opening and bounded failure when sealed, follow settling, distant double-chest inspection, build pause and resume, functional block protection, and movement cancellation.
- The measured 60-second navigation window sustained 20 TPS. Planning p95 was approximately 2.04 ms across live navigation work, with an 11.88 ms maximum on the traced revision.

## Deviations & Follow-Ups

- Closed by owner decision after shipping the v1.10.0 baseline and local pursuit fix (`779eae4`).
- Real ATM10 playtesting exposed structural limitations that unit tests and the isolated near-vanilla server fixture did not catch:
  - Center-of-block-only planning with per-step `brake()` calls and momentum resets before jumps causes robotic stop-start motion, random hops, and `path_unreachable` failures near thin cables/pipes and ledges.
  - `JetpackFlightSupport` hover vertical thrust (`<= 0.08`) is cancelled by Minecraft gravity (`-0.08/tick`), causing jetpacks to hop and trigger `flight_stuck`; Mekanism hydrogen jetpacks also lacked gas-fuel reading, and follow never mirrored owner flight speed.
  - `FollowAction` and `MoveAction` emitted `action_stuck` on every normal internal replan, while `SurvivalReflexController` triggered `ESCAPE_SUFFOCATION` on brief `isInWall()` grazing and `CombatController` treated non-threatening/occluded `Enemy` entities as retreat triggers.
  - Enclosures such as a Mekanism SPS had no non-destructive 3D exit solver, and `ContainerInspectAction` pinned a single grounded stance (`±1` Y, `0.7` tolerance) rather than accepting any valid grounded or hover reach stance.
- All navigation, flight, escape, follow, inspect, build, and reflex fixes are consolidated into [m28-baritone-grade-navigation](../m28-baritone-grade-navigation/CONTEXT.md). On-demand spatial/multiblock perception and Lua Host API fixes/docs are deferred to [m29-spatial-perception-multiblocks-lua](../m29-spatial-perception-multiblocks-lua/CONTEXT.md).
