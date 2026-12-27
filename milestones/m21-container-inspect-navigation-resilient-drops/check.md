pass

## Verification Commands & Key Output

### 1. Targeted `m21` unit tests
```text
./gradlew.bat test --tests "dev.aurelia.storage.ContainerAccessResolverTest" --tests "dev.aurelia.action.ContainerInspectIdempotencyTest" --tests "dev.aurelia.action.DropCollectionTrackerTest"
```
Result: `BUILD SUCCESSFUL` (all 3 new pure-Java offline test suites passed: `ContainerAccessResolverTest`, `ContainerInspectIdempotencyTest`, `DropCollectionTrackerTest`).

### 2. Full offline test suite and build
```text
./gradlew.bat test build
```
Result: `BUILD SUCCESSFUL in 18s` (all 227 tests passed, including updated `BrainBridgeServerTest` assertions for OpenAPI `info.version: 1.2.2`; `:compileJava`, `:compileTestJava`, `:jar`, `:assemble`, `:test`, `:check`, `:build` all green).

### 3. Notes on fixes during delivery
- Extracted pure-Java `ContainerInspectState` from `ContainerInspectAction` so `ContainerInspectIdempotencyTest` compiles and runs in the offline test sourceSet without `net.minecraft.core.BlockPos` on the classpath.
- Qualified `this.state` inside `ContainerInspectAction.tick(...)` where local `BlockState state` shadowed the field.
- Updated 5 hardcoded `1.1.0` schema version assertions in `BrainBridgeServerTest.java` to match the bumped OpenAPI `info.version: 1.2.2`.
