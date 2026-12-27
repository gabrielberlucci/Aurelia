# Delivery Summary - m13-wave2-tech-endgame-adapters

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Implemented the 6th and final category provider (`SkillTreeProvider`) and pure-Java testable, priority-sorted, `Throwable`-isolated `SkillTreeRegistry` using `java.util.logging.Logger`, wired into `OpportunitySnapshotBuilder.collectUnspentPerks(...)` to emit `IMPACT_PERSONAL_LOW` (`category = "perk"`, `id = "perks:<providerId>:unspent"`) opportunities.
- Hardened `FlightHierarchy.selectBest(...)` with per-provider `try/catch (Throwable)` isolation via `java.util.logging.Logger` so faulty optional flight providers never disrupt `ElytraFlightProvider` or `ScaffoldingFlightProvider`.
- Extended `MuseModAdapter.ProviderContext`, `CompanionSessionManager`, `AureliaConfig` (`[adapters]`), and `AureliaMod` with `FlightHierarchy`, `SkillTreeRegistry`, `jetpackLandingReserveRatio` (default `0.15`, clamped `0.05..0.50`), and `requireConfirmationForEndgameUpgrades` (default `true`).
- Added pure-Java support modules:
  - `JetpackFlightSupport`: fuel ratio, landing energy reserve cutoff, controlled descent, and 20 TPS thrust vector math.
  - `TechAdapterSupport`: Mekanism enum normalizers, Draconic Evolution 2D modular grid validator, Relics ability ranker, and RPC param helpers.
- Added four `ModList`-guarded Wave 2 adapters using isolated reflective bridges (no unbundled transitive compile dependencies) and registered all `20` built-in adapters in `AdapterRegistry.registerBuiltins()`:
  - `JetpackAdapter` (`ironjetpacks`, `FlightProvider` priority `75`)
  - `MekanismAdapter` (`mekanism`, `UpgradeUiProvider` priority `80` + `FlightProvider` `mekanism_jetpack` priority `78`)
  - `RelicsAdapter` (`relics`, `SkillTreeProvider` priority `80`)
  - `DraconicEvolutionAdapter` (`draconicevolution`, `UpgradeUiProvider` priority `90` + `TeleportProvider` priority `70`)
- Bumped `src/main/resources/openapi/aurelia-openapi.yaml` to `0.9.5` (reserving `1.0.0` for `m14`), documenting all four new adapter RPC contracts.
- Promoted `SkillTreeProvider` to `live` in `map/objects/providers-adapters/category-providers.md`, updated `adapter-registry.md` and `map/effects/CONTEXT.md`, and created `map/objects/providers-adapters/wave2-tech-and-endgame.md`.

## Files Created or Changed

- `build.gradle` — documented reflective-bridge isolation for the 4 Wave 2 tech/flight/endgame adapters
- `src/main/java/dev/aurelia/provider/SkillTreeProvider.java` — created 6th category provider interface and immutable records
- `src/main/java/dev/aurelia/provider/SkillTreeRegistry.java` — created pure-Java testable, exception-isolated skill-tree registry
- `src/main/java/dev/aurelia/provider/FlightHierarchy.java` — added per-provider `Throwable` isolation in `selectBest(...)` and offline throwing test hook
- `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` — extended `ProviderContext` with `FlightHierarchy`, `SkillTreeRegistry`, `jetpackLandingReserveRatio`, and `requireConfirmationForEndgameUpgrades`
- `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` — registered `ironjetpacks`, `mekanism`, `relics`, and `draconicevolution` (`20` built-in adapters total)
- `src/main/java/dev/aurelia/autonomy/OpportunitySnapshotBuilder.java` — added backwards-compatible constructor overload accepting `SkillTreeRegistry` and emitted unspent perk opportunities
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `jetpackLandingReserveRatio` and `requireConfirmationForEndgameUpgrades` under `[adapters]`
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — owned `SkillTreeRegistry`, added backwards-compatible constructor overload, and wired new `ProviderContext` fields
- `src/main/java/dev/aurelia/AureliaMod.java` — passed new `[adapters]` config suppliers into `CompanionSessionManager`
- `src/main/java/dev/aurelia/adapter/flight/JetpackFlightSupport.java` — created pure-Java jetpack fuel/reserve/thrust helper
- `src/main/java/dev/aurelia/adapter/flight/JetpackAdapter.java` — created `ModList`-guarded Iron Jetpacks adapter
- `src/main/java/dev/aurelia/adapter/tech/TechAdapterSupport.java` — created pure-Java Mekanism/Draconic/Relics validation & ranking helper
- `src/main/java/dev/aurelia/adapter/tech/MekanismAdapter.java` — created `ModList`-guarded Mekanism adapter (`UpgradeUiProvider` + `FlightProvider`)
- `src/main/java/dev/aurelia/adapter/tech/RelicsAdapter.java` — created `ModList`-guarded Relics adapter (`SkillTreeProvider`)
- `src/main/java/dev/aurelia/adapter/tech/DraconicEvolutionAdapter.java` — created `ModList`-guarded Draconic Evolution adapter (`UpgradeUiProvider` + `TeleportProvider`)
- `src/main/resources/openapi/aurelia-openapi.yaml` — bumped to `0.9.5` and documented the 4 new adapter RPC contracts
- `src/test/java/dev/aurelia/provider/SkillTreeRegistryTest.java` — offline JUnit 5 tests for `SkillTreeRegistry`
- `src/test/java/dev/aurelia/provider/FlightHierarchyTest.java` — added exception isolation and `78`/`75` priority order tests
- `src/test/java/dev/aurelia/adapter/flight/JetpackFlightSupportTest.java` — offline JUnit 5 tests for `JetpackFlightSupport`
- `src/test/java/dev/aurelia/adapter/tech/TechAdapterSupportTest.java` — offline JUnit 5 tests for `TechAdapterSupport`
- `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` — verified all `20` built-in adapters when mods are absent
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — updated OpenAPI check to `0.9.5`
- `map/objects/providers-adapters/category-providers.md` — promoted `SkillTreeProvider` to `live` and updated provider registry details
- `map/objects/providers-adapters/adapter-registry.md` — updated built-in adapter count (`20`) and `ProviderContext`
- `map/objects/providers-adapters/wave2-tech-and-endgame.md` — created system-map card for Wave 2 tech, flight, skill-tree, and endgame adapters
- `map/effects/CONTEXT.md` — added change-impact entry for `SkillTreeProvider` and Wave 2 tech/flight/endgame adapters

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - Import isolation: `0` pure-Java violations, `0` non-adapter optional-mod import violations.
  - `.\gradlew.bat test build --no-daemon`: `BUILD SUCCESSFUL in 26s`, `0` test failures.
  - Vanilla NeoForge 1.21.1 `runServer --no-daemon` smoke checks: `/openapi.yaml` serves `0.9.5`, `/adapters/list` reports `total_count: 20` with `ironjetpacks`, `mekanism`, `relics`, `draconicevolution` all `mod_loaded: false, active: false, error: null`, `POST /adapters/call` returns `adapter_inactive` for each, and `0` Aurelia/BrainBridge errors in `run/logs/latest.log`.

## Deviations & Follow-Ups

- Deviations from `spec.md`: renamed `TechAdapterSupport.GridValidationResult.valid()` static factory to `ok()` to avoid colliding with the Java record's `boolean valid()` accessor.
- Follow-ups for next milestones: proceed to `m14-player-vision-and-oss-polish` (`POST /vision/capture_player_view`, OSS contributor docs, and OpenAPI `1.0.0`). In-game live testing with the 4 optional mods installed (TNP Limitless 8) remains recommended once deployed alongside those mods.
