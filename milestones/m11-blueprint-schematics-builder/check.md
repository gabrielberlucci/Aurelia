pass

# Verification Check - m11-blueprint-schematics-builder

## Static Isolation Checks

- `Client-only imports in server/common packages`: `CLIENT_ISOLATION=OK (0 forbidden imports)`
- `Pure-Java core split (dev.aurelia.builder excluding BuildBlueprintAction.java and BlueprintManager.java)`: `PURE_JAVA_SPLIT=OK (0 MC/SLF4J imports in pure core)`

## Offline Unit Tests & Build

Command:
```powershell
.\gradlew.bat test build --no-daemon
```
Result: `BUILD SUCCESSFUL in 19s` (`129 tests completed, 0 failed`, covering `BlueprintPrimitiveAndTransformTest`, `SchematicParserTest`, `BomAndCheckpointTest`, `BrainBridgeServerTest`, and all existing suites).

## Live NeoForge 1.21.1 Dedicated Server Verification

Executed via `./gradlew.bat runServer --no-daemon` (0 extra mods, 0 Aurelia errors in `run/logs/latest.log`):

1. **OpenAPI `0.8.0`:** `GET /openapi.yaml` returned `200`, `version: 0.8.0`, and all 7 `/build/*` endpoints (`/build/blueprint/create`, `/build/schematic/upload`, `/build/schematic/list`, `/build/bom`, `/build/preview`, `/build/execute`, `/build/checkpoint`).
2. **Blueprint Creation & Binary Schematic Uploads:**
   - `POST /build/blueprint/create` compiled `live_pavilion` (13 blocks: `floor`, `pillar`, overrides with `minecraft:oak_stairs[facing=north,half=bottom]` and `minecraft:torch`).
   - `POST /build/schematic/upload` parsed real gzipped `.litematic` (`live_pad`, negative region X size, 3 blocks) and `.schem` v3 (`live_trim`, `oak_log[axis=x]` + `oak_stairs[facing=east,half=bottom]`, 2 blocks).
   - `GET /build/schematic/list?include_palette=true` returned `['live_pad', 'live_pavilion', 'live_trim']`.
3. **BOM & Palette Remapping:**
   - `POST /build/bom` on `live_pavilion` reported `remaining=13`, live stock from `base_chest_map` (`minecraft:cobblestone: 32`), and missing items (`oak_stairs: 1`, `torch: 1`, `oak_log: 2`).
   - `POST /build/bom` with `palette_remap: {"minecraft:oak_log": "minecraft:spruce_log"}` resolved `minecraft:spruce_log` cleanly.
4. **Preview Confirmation Gate:**
   - With `/muse trust off`, `POST /build/preview` returned `preview_id=prv-1`, `requires_confirmation=true`, `confirmation_id=c1`.
   - Unconfirmed `POST /build/execute` returned HTTP `409` (`confirmation_required`).
5. **Survival Build Execution & Exact `BlockState` Verification:**
   - Approved via `/muse confirm c1`; executed `live_pavilion` with exact inventory (`9 cobblestone`, `2 oak_log`, `1 oak_stairs`, `1 torch`).
   - `build_completed` emitted with `13/13 placed, 0 skipped`; all survival items genuinely consumed (`0` remaining).
   - Verified in live world via `execute if block`: `minecraft:oak_stairs[facing=north,half=bottom]` (`Test passed`), `minecraft:oak_log[axis=y]` (`Test passed`), `minecraft:torch` (`Test passed`).
6. **Anti-Crash Checkpoints, Pause/Resume & Missing Materials:**
   - Paused `.litematic` `live_pad` mid-build via `/muse build pause`; atomic checkpoint verified on disk at `run/world/data/aurelia_build_checkpoints.json`.
   - Started `mid_resume_pad` (9 blocks) with only 4 cobblestone: cleanly paused (`build_paused`, `missing_materials`) at `4/9` placed. Supplied remaining 5 cobblestone and resumed via `POST /build/execute` (`resume_build_id`); completed at `9/9 placed, 0 skipped`.
   - Executed `.schem` v3 `live_trim` and verified `minecraft:oak_log[axis=x]` (`Test passed`) and `minecraft:oak_stairs[facing=east,half=bottom]` (`Test passed`).
   - Verified `GET /build/checkpoint` (`count: 4`), `/muse build status`, and `/muse build preview clear`.
7. **Cleanup & Logs:**
   - `AURELIA_LOG_ERRORS=0`
   - Restored `run/server.properties`, removed temporary schematics from `run/config/aurelia/schematics/`, removed `run/world/data/aurelia_build_checkpoints.json`, and cleared temporary test blocks.

## Manual Singleplayer Check & Follow-Up Fixes

- Tested live in Singleplayer client (`./gradlew.bat runClient --no-daemon`) with `demo_cottage` (5×7×5, 97 blocks):
  - **3D Ghost Preview** rendered cleanly aligned at `(9, 71, 4)` (`clients_notified: 1`) and updated live as blocks were placed, leaving only the 5 missing ridge `spruce_stairs` highlighted.
  - **Confirmation gate** (`/muse confirm c1`) and **Survival build** placed `92/97` blocks (paused cleanly with `missing_materials` after 20/25 `spruce_stairs` were supplied, then cleaned up temporary scaffolding).
- Follow-up fixes applied after SP check:
  - `BuildBlueprintAction.placeExactState`: use `Block.UPDATE_ALL` + `Block.updateFromNeighbourShapes` for non-multipart blocks when shape/connection properties are not explicitly locked.
  - `BuildBlueprintAction.statesMatch` & `BlueprintManager.buildWorldDiff`: enforce only explicitly specified blueprint properties so auto-connected panes/fences/walls/bars/stairs do not trigger false obstructions.
  - `BuildBlueprintAction.cleanupScaffoldingImmediate`: refund removed scaffolding items to Muse's inventory on pause/cancel/shutdown.
- Re-ran `./gradlew.bat test build --no-daemon`: `BUILD SUCCESSFUL in 27s` (`129 tests completed, 0 failed`).

## Workspace Integrity

Command:
```powershell
python -I _tools/index.py _shared milestones map/objects/engine && python -I _tools/links.py
```
Result: `wrote _shared/_index.md: 7 notes`, `wrote milestones/_index.md: 12 notes`, `wrote map/objects/engine/_index.md: 7 notes`, `111 files, 632 links and inputs checked, 0 broken`.
