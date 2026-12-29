pass: owner-approved baseline closeout (automated suite and isolated NeoForge scenarios passed; real ATM10 modded-cable, jetpack, SPS escape, and steering gaps formally carried forward to m28-baritone-grade-navigation)

## Automated checks

- `.\gradlew.bat test build` passed on Java 21. The suite ran 299 tests with zero failures or skips.
- Geometry fixtures covered suspended pipes versus bottom slabs, carpet, ceiling clearance, diagonal pinches, protruding shapes, boundary contact, and support across a smoothed run. The pathfinder suite also covered doors, climbs, water exits, landings, and protected break and bridge transitions.
- Incremental search fixtures covered a fake monotonic clock, resumed neighbor work, a 128-node cap, advancing partial segments, a U-shaped detour, and an open and sealed hover passage. Partial results did not report arrival.
- Additional fixtures checked follow hysteresis and the five-tick refresh limit, eye overlap and suffocation debounce, dry low air, actual submersion, low health without threats, imminent creepers, and placement outcome handling.
- `python -I _tools/index.py milestones` and the full index refresh completed. `python -I _tools/links.py` found zero broken links. `git diff --check` passed.

## Live NeoForge results

Dedicated NeoForge 21.1.268 on Minecraft 1.21.1. Test commands ran in a loopback-only fixture under `build/m27-live`. The isolated server loaded Artifacts, Curios, Extreme Reactors, Sophisticated Backpacks, Sophisticated Core, and ZeroCore.

| Scenario | Observed result |
|---|---|
| Ground travel | Walked around a glass barrier. A constrained corridor verified carpet, a bottom slab, and a hand-opened oak door. A separate run climbed a bottom stair. A water-to-shore move arrived at approximately (53.09, 81.14, 6.5). |
| Creative hover | Crossed the offset elevated 1×2 opening and reached approximately (26.08, 84.02, 2.52). With the opening sealed, returned `path_unreachable` and both sealing blocks remained glass. Both runs used destruction disabled and reported zero recovery replans. Revoking creative flight in midair landed the companion on the test floor before the action returned a bounded `path_unreachable`. |
| Follow and reflexes | Pursued a moving armor-stand target around the barrier. Settled 3.04 blocks from the target within the 2.5–5.0 block band. During the following 40 ticks of target oscillation, the companion stayed at (10.09, 80, 2.16) and emitted no survival or stuck alerts. Separate server fixtures emitted submersion, suffocation, and imminent-creeper alerts. |
| Inspect | The double chest was 64 blocks away. A repeated request reused the action ID. With a glass block added at the first stance, the action used another stance and emitted one `container_inspected` event. Sealing the chest produced one `container_unreachable` terminal failure. |
| Build and cancellation | A sealed placement at (26, 81, 2) paused with `path_unreachable`, zero placements, and its material count intact. Reopening the route resumed the same checkpoint, placed the block once, and consumed one cobblestone. Stopping during a 96-block approach left the observed position unchanged. Invalid arrival was injected in the placement decision fixture. |
| Protection | A destructive route through a protected functional chest failed with trust off. The chest remained present. Foreign-claim behavior was covered by the automated safety tests. |

The initial launch used the standard development run directory because the first Gradle override did not change the game directory. That process was stopped before any fixture commands ran. The isolated launch used NeoForge's run-directory setting. The standard configuration's parsed values matched its existing backup.

## Work limits and server ticks

- The isolated server used the 4,096-node default. The 128-node override was exercised in the deterministic fixture.
- In the instrumented run immediately before the creative provider-loss retest, from 2,106 traced navigation ticks, 1,105 had nonzero planning time. Peak expansion count was 85 per tick, peak observed recovery count was two, planning p95 was 2.041 ms, and the maximum was 11.880 ms. The deadline is checked between work items. Individual server-thread work items ran beyond it.
- The earlier 60-second comparison on the isolated server recorded 1,202 world ticks idle and 1,200 with navigation scenarios running. The mean of 60 rolling-average MSPT samples was 1.58 ms idle and 0.90 ms active. The largest sampled rolling means were 7.8 ms idle and 1.3 ms active. The idle window included startup activity, so the comparison establishes sustained tick rate and carries that warm-up difference.
- Raw action output, per-tick planning traces, and the 60-second tick samples are under `build/m27-live`.

## Follow regression retest

On the isolated server, start Muse at (1.5, 80, 21.5) and follow a stationary armor stand on a block at (9.5, 81, 21.5) with the default request settings. After three seconds move the stand down to Y 80 and forward 1.25 blocks every five ticks for 32 increments. Sample again four seconds after the movement window. The same follow action remained active through both phases.

| Observation | Released behavior | Local fix |
|---|---:|---:|
| Final X (target X 49.5) | 35.03 | 47.03 |
| Search expansions after target moved | 283 | 37 |
| Consecutive navigation tick pairs with less than 0.01 block X movement | 49 of 225 | 10 of 166 |

Both runs resumed pursuit. The original run reproduced slow, intermittent progress, but did not reproduce a permanent stop. The fixture uses a stand-in target and local HTTP calls without Muse model inference. The results do not establish model latency. Local traces are in build/m27-live/follow-before.log and follow-after.log.

## Local pursuit after arrival

Two read-only ATM10 snapshots 90 ticks apart showed the same active follow action 37.59 blocks from the target. Position, empty path and zero replans were unchanged. Neither suspension nor social pause was active. These snapshots do not identify the exact search state.

With the local pursuit fix, 303 automated tests passed. The dedicated fixture used maxPathNodes 2048, Y -60 and a single follow request against a nearby armor stand. Move the target 37.59 blocks away, wait for arrival, reverse behind a glass wall, then remove the wall and reverse again. The same action moved within 2, 2 and 3 ticks respectively, settling at distances 2.29, 2.24 and 2.43 with zero recovery replans. No model or additional follow requests were used. The moving-target retest also finished within 2.5 blocks. Local evidence is in build/m27-live/resume-results.txt and follow-resume.log.

The fixed build has not been verified against the original ATM10 player session.

## Unverified (Deferred to m28)

- The isolated installation had no real modded cable fixture or compatible hover jetpack. Real ATM10 playtesting subsequently confirmed remaining gaps in jetpack hover gravity physics, per-step braking/jumping, false `action_stuck` alerts on normal replans, wall-grazing suffocation triggers, non-destructive enclosure escape (e.g., Mekanism SPS), and elevated/distant inspection. All of these are scoped with a mandatory live ATM10 verification gate in [m28-baritone-grade-navigation](../m28-baritone-grade-navigation/CONTEXT.md).
- Live pursuit used a stand-in entity. Player-specific boat and portal paths and foreign FTB Chunks claims remain unverified live.
