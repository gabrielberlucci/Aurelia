pass

## Commands Run

1. `./gradlew test && ./gradlew compileJava`
   - Exit code: `0`
   - `./gradlew test`: `BUILD SUCCESSFUL in 23s` (6 actionable tasks: 3 executed, 3 up-to-date; `:compileJava`, `:compileTestJava`, `:test` all passed)
   - `./gradlew compileJava`: `BUILD SUCCESSFUL in 1s` (2 actionable tasks: 2 up-to-date)
2. `python -I _tools/index.py milestones && python -I _tools/links.py`
   - Executed after setting `status: review` in `CONTEXT.md`.

## Notes

- `CombatTactics` is pure Java with no Minecraft/NeoForge imports.
- `CombatTacticsTest` and existing tests (including `GearEvaluatorTest`) passed offline under JUnit 5.
