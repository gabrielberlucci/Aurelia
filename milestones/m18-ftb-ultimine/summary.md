# Delivery Summary - m18-ftb-ultimine

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Added optional `compileOnly 'dev.ftb.mods:ftb-ultimine-neoforge:2101.1.17'` dependency and `MuseModAdapter.UltimineProvider` capability contract (`previewUltimineBreak`, `executeUltimineBreak`, `executeUltimineRightClick`, `clearUltimineState`) with `UltimineBlockEntry` and `UltimineExecutionResult`.
- Registered `ftbultimine` (`dev.aurelia.adapter.ftb.FtbUltimineAdapter`) reflectively in `AdapterRegistry` behind `ModList.get().isLoaded("ftbultimine")` with `Throwable`-isolated dispatchers and `hasUltimineAccess()`.
- Added `AureliaConfig` guard settings under `adapters`: `ultimineEnabled` (default `true`), `ultimineMinToolDurability` (default `5`, `0..100`), and `ultimineMinFoodLevel` (default `4`, `1..20`).
- Implemented pure-Java `FtbUltimineSupport` (zero MC/FTB imports) for shape matching (`shapeless` default, full ID or short name), `CanUltimineResult` code mapping, pre-check/resource/durability/XP guards, strict all-or-nothing batch `SafetyGuard` evaluation (`STRICT_MUTATION` vs `CROP_HARVEST`), and modest multi-anchor drop-collection tick scaling (`120..240` ticks).
- Implemented `FtbUltimineAdapter` with `status`, `list_shapes`, and `preview` RPC actions on `POST /adapters/call`, strict `try { setShapeIndex; setPressed(true); ... } finally { setPressed(false); clearCache(); }` scoping, face-aiming raytrace alignment, pre-call state snapshotting + post-call diffing for `blockBroken` (`EventResult.interruptFalse()`), direct `FTBUltimine.blockRightClick(...)` invocation for area right-click, and defensive `onCompanionLeave` cleanup.
- Integrated explicit `ultimine` opt-in across `BridgeState`, `BrainBridgeServer`, `CompanionSessionManager`, `MineAction`, and `InteractAction`, reusing `MineAction.BoundedDropCollector` across all actually broken/affected positions without silently falling back to single-block execution.
- Updated `src/main/resources/openapi/aurelia-openapi.yaml` and `_shared/adapters.md` to document the new fields and `ftbultimine` RPC actions.

## Files Created or Changed

- `build.gradle` — added `compileOnly 'dev.ftb.mods:ftb-ultimine-neoforge:2101.1.17'`
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `adapters.ultimineEnabled`, `adapters.ultimineMinToolDurability`, `adapters.ultimineMinFoodLevel` and resolved helpers
- `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` — added `UltimineProvider`, `UltimineBlockEntry`, and `UltimineExecutionResult`
- `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` — registered `ftbultimine` builtin adapter and added error-isolated `UltimineProvider` dispatchers
- `src/main/java/dev/aurelia/adapter/ftb/FtbUltimineSupport.java` — pure-Java shape, error-code, guard, batch `SafetyGuard`, and drop-cap scaling helpers
- `src/main/java/dev/aurelia/adapter/ftb/FtbUltimineAdapter.java` — `ModList`-guarded FTB Ultimine adapter implementing `MuseModAdapter`, `ProviderAware`, and `UltimineProvider`
- `src/main/java/dev/aurelia/action/MineAction.java` — added explicit `ultimine`, `ultimineShape`, `direction`, pre-validation via `previewUltimineBreak`, multi-block recording, and configurable `BoundedDropCollector` tick cap
- `src/main/java/dev/aurelia/action/InteractAction.java` — added explicit `ultimine`, `ultimineShape`, `collectDrops`, entity-target rejection (`ultimine_requires_block_target`), area right-click execution, and multi-anchor drop collection
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — extended `MineActionRequest` and `InteractActionRequest` with backward-compatible overloads
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — parsed/validated Ultimine fields on `/action/mine` and `/action/interact`
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — passed `AdapterRegistry` and Ultimine request fields to `MineAction` and `InteractAction`
- `src/main/resources/openapi/aurelia-openapi.yaml` — documented `ftbultimine` RPC actions and new optional fields on `MineActionRequest` / `InteractActionRequest`
- `_shared/adapters.md` — listed `FtbUltimineAdapter`
- `src/test/java/dev/aurelia/adapter/ftb/FtbUltimineSupportTest.java` — offline unit tests for shape matching, code mapping, resource guards, batch `SafetyGuard` rules, and drop-cap scaling
- `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` — verified `ftbultimine` mod-gating and isolation when absent (21 builtins)
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — added request parsing/validation tests for Ultimine fields on `/action/mine` and `/action/interact`

## Verification Results

- `check.md` verdict: `pass`
- `./gradlew test build`: `BUILD SUCCESSFUL in 33s` (`suites=44 tests=189 failures=0 errors=0 skipped=0`, including `FtbUltimineSupportTest`: 6, `AdapterRegistryTest`: 4, `BrainBridgeServerTest`: 22)
- `python -I _tools/index.py _shared milestones && python -I _tools/links.py`: `0 broken`

## Deviations & Follow-Ups

- Deviations from `spec.md`: none (XP guard converts fractional `FTBUltimineServerConfig.getExperiencePerBlock` using `Math.ceil` before delegating to the integer `xpPerBlock` parameter in `FtbUltimineSupport.evaluateResourceGuards`, slightly conservative for fractional XP configs).
- Follow-ups for next milestones: optional live in-game smoke test in a NeoForge 1.21.1 instance with `ftbultimine:2101.1.17` installed (vein mining ore, directional tunnel, crop harvest vs axe strip / hoe till / shovel flatten, and foreign FTB Chunks claim denial).
