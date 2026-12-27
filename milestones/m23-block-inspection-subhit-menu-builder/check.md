pass

# Verification - m23-block-inspection-subhit-menu-builder

## 1. Pure-Java Isolation Check

Command:
```powershell
Select-String -Path src\main\java\dev\aurelia\storage\BlockInspectionSupport.java,src\main\java\dev\aurelia\action\InteractHitMath.java -Pattern "^import\s+(net\.minecraft\.|net\.neoforged\.|org\.slf4j\.)"
```

Result: `0` matches (`Pure-Java isolation check PASSED`).

## 2. Unit Tests & Full Gradle Build

Command:
```powershell
.\gradlew.bat test build --no-daemon
```

Result:
- `BUILD SUCCESSFUL in 32s`
- `TOTAL: tests=260 failures=0 errors=0 skipped=0` (across 57 test XML suites, including new `BlockInspectionSupportTest`, `InteractHitMathTest`, and `BrainBridgeServerTest#m23InspectBlockClickButtonAndInteractHitOffsetRoutesWork`).

## 3. Live NeoForge 1.21.1 Server Smoke Checks (`.\gradlew.bat runServer --no-daemon`)

Temporary local RCON was enabled solely for placing vanilla test blocks and restoring/stopping cleanly (`run/server.properties` restored byte-for-byte afterward, temporary blueprints deleted, `aurelia trust off` restored).

| # | Spec §6 Check | Result | Key Evidence |
|---|---|---|---|
| 1 | `GET /openapi.yaml` reports `1.4.0` | PASS | `GET /health` returned `schema_version: "1.4.0"`; `/openapi.yaml` contained `version: 1.4.0`, `/world/inspect_block:`, `/container/click_button:`, and `hit_offset:` |
| 2 | `POST /world/inspect_block` (default) on furnace | PASS | Returned `block_id: "minecraft:furnace"`, `block_state: {"facing":"north","lit":"false"}`, `has_block_entity: true`, `block_entity_type: "minecraft:furnace"`, `capabilities_by_face` across `center` + all 6 faces (`items`), `container_data: [574, 1600, 1027, 0]`, `menu_class: "FurnaceMenu"`, and omitted `nbt` |
| 3 | `POST /world/inspect_block` (`include_nbt: true`) on furnace | PASS | Returned bounded `nbt: {"CookTime":1027,"BurnTime":574,"Items":[...],"CookTimeTotal":0,"RecipesUsed":{}}` and `nbt_truncated: false` |
| 4 | `POST /action/interact` with valid `hit_offset` | PASS | `hit_offset: {"x":0.5,"y":0.5,"z":0.1}` accepted (`HTTP 200`); `action_completed` (`act-4`) reported `details.hit_offset: {"x":0.5,"y":0.5,"z":0.1}` and `result: "consume"` |
| 5 | `POST /action/interact` with invalid `hit_offset` | PASS | `hit_offset: {"x":1.5,"y":0.5,"z":0.5}` rejected with `HTTP 400` (`hit_offset.x must be between 0.0 and 1.0`) |
| 6 | `POST /container/click_button` on stonecutter (`button_id: 0`) | PASS | Returned `ok: true, handled: true, block_id: "minecraft:stonecutter", button_id: 0, container_data_before: [0], container_data_after: [0], slots_changed: 0` and closed menu cleanly |
| 7 | `POST /container/click_button` with invalid `button_id` (`1025`) | PASS | Rejected with `HTTP 400` (`button_id must be between 0 and 1024`) |
| 8 | Blueprint placement of a `BlockEntity` block (`minecraft:furnace[facing=east,lit=false]`) with `DataComponents.BLOCK_ENTITY_DATA` | PASS | Placed furnace at `(21, 120, 16)` with `has_block_entity: true`, `block_state.facing: "east"`, and transferred `Lock: "AureliaBE"` via `BlockItem.updateCustomBlockEntityTag` + `setPlacedBy` + `blockUpdated` |
| 9 | Server log error audit (`run/logs/latest.log`) | PASS | `AURELIA_ERRORS: 0`; clean shutdown (`BUILD SUCCESSFUL in 2m 2s`) |

## 4. Workspace Index & Link Check

Command:
```powershell
python -I _tools/index.py _shared milestones && python -I _tools/links.py
```

Result: verified in final delivery run (see turn output).
