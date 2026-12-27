pass

# Verification Check - m18-ftb-ultimine

## Commands Run

1. `./gradlew test build`
   - Result: `BUILD SUCCESSFUL in 33s` (`8 actionable tasks: 5 executed, 3 up-to-date`)
   - Dependency resolution: `dev.ftb.mods:ftb-ultimine-neoforge:2101.1.17` (`compileOnly`) resolved and compiled cleanly.
   - Total JUnit results: `suites=44 tests=189 failures=0 errors=0 skipped=0`
     - `AdapterRegistryTest`: `tests=4 failures=0 errors=0`
     - `FtbUltimineSupportTest`: `tests=6 failures=0 errors=0`
     - `BrainBridgeServerTest`: `tests=22 failures=0 errors=0`

2. `python -I _tools/index.py _shared milestones && python -I _tools/links.py`
   - Result:
     - `wrote _shared/_index.md: 7 notes`
     - `wrote milestones/_index.md: 19 notes`
     - `142 files, 747 links and inputs checked, 0 broken`

## Key Acceptance Checks Verified

- `FtbUltimineAdapter` registered in `AdapterRegistry.registerBuiltins()` strictly behind `ModList.get().isLoaded("ftbultimine")` reflective loading; offline absence test confirms `mod_loaded=false`, `active=false`, `hasUltimineAccess()=false`, and `adapter_inactive` on RPC calls.
- Pure-Java `FtbUltimineSupport` (zero Minecraft/FTB imports) verified offline for shape matching, `CanUltimineResult` mapping, disabled/hunger/XP/tool-durability guards, scaled drop-collection tick caps, and strict all-or-nothing `SafetyGuard` evaluation (`STRICT_MUTATION` vs `CROP_HARVEST`).
- `BrainBridgeServerTest` verifies parsing/defaults/validation for `ultimine`, `ultimine_shape`, and `direction`/`face` on `POST /action/mine`, and `ultimine`, `ultimine_shape`, and `collect_drops` on `POST /action/interact`.
- OpenAPI (`src/main/resources/openapi/aurelia-openapi.yaml`) and `_shared/adapters.md` updated in sync.
