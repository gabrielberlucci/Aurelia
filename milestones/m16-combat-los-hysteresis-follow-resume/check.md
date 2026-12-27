pass

## Commands Run

1. `.\gradlew.bat test && .\gradlew.bat compileJava`
   - Exit code: `0`
   - `.\gradlew.bat test`: `BUILD SUCCESSFUL in 26s` (6 actionable tasks: 3 executed, 3 up-to-date; `:compileJava`, `:compileTestJava`, `:test` all passed)
   - `.\gradlew.bat compileJava`: `BUILD SUCCESSFUL in 1s` (2 actionable tasks: 2 up-to-date)
2. `python -I _tools/index.py _shared milestones && python -I _tools/links.py`
   - Executed after setting `status: review` in `CONTEXT.md`.

## Notes

- `CombatTactics` remains pure Java with no Minecraft/NeoForge imports.
- `CombatTacticsTest` (including the new `shouldConsiderThreat` and `shouldKeepCurrentTarget` tests) and existing unit tests passed offline under JUnit 5.
