pass

# Verification Check - m22-fine-grained-control-verbs-and-rescue

Date: 2026-12-27

## Commands Run

1. Targeted new tests + route suite:
   ```text
   .\gradlew.bat test --tests "dev.aurelia.action.LookMathTest" --tests "dev.aurelia.action.UseItemTrackerTest" --tests "dev.aurelia.action.SleepOutcomeMapperTest" --tests "dev.aurelia.safety.RescuePolicyTest" --tests "dev.aurelia.action.InputPulseSpecTest" --tests "dev.aurelia.bridge.BrainBridgeServerTest"
   ```
   Result: `BUILD SUCCESSFUL in 18s` (exit code 0)

2. Full test suite and build:
   ```text
   .\gradlew.bat test build
   ```
   Result: `BUILD SUCCESSFUL in 15s` (exit code 0)
   - Tests: `250` run across `55` suites, `0` failures, `0` errors
   - Artifact: `build/libs/aurelia-1.3.0.jar` (`2,003,900` bytes)
   - Routes verified in `BrainBridgeServer.java` / `aurelia-openapi.yaml`: `57` routes, `0` missing

3. Earlier failure resolved during delivery:
   - `SleepAction.java` referenced `LocomotionController.TickOutcome.State` instead of `Status` / `status()`; fixed to `Status` / `status()`.
   - `EquipAction.java` unchecked cast warning cleaned up.
   - `BrainBridgeServerTest.java` updated 4 `version: 1.2.2` / `"1.2.2"` assertions to `1.3.0`, and wrapped exceptions in `fakeExecutor.submit(...)` with `CompletableFuture.failedFuture(t)` to match `ServerExecutor.of(...)` so HTTP 409 `companion_dead` mapping is exercised accurately.

4. Workspace index & link checks:
   - Executed immediately after writing `check.md` and `summary.md` via `python -I _tools/index.py _shared milestones && python -I _tools/links.py`.
