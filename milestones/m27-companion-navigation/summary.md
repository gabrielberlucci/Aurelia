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

- The milestone remains `in-progress`. Real modded cable and hover jetpack cases, including low-energy behavior and provider loss, require a matching live fixture before the verification gate can pass.
- The live owner fixture used a moving entity. Player-specific boat and portal paths and foreign claims remain unverified live.
