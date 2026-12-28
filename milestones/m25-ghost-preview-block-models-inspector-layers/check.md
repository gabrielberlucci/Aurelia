pass

## Automated Verification — m25-ghost-preview-block-models-inspector-layers

### 1. Import Isolation Checks
- `src/main/java/dev/aurelia/builder/GhostPreviewSupport.java` (`net.minecraft.*`, `net.neoforged.*`, `org.slf4j.*`): `0` forbidden imports.
- `src/main/java/dev/aurelia/builder/BlockStateResolver.java` (`net.minecraft.server.*`, `net.minecraft.client.*`, `dev.aurelia.client.*`): `0` forbidden imports.
- Non-client packages under `src/main/java/dev/aurelia/**` (excluding `client/`): `0` `net.minecraft.client.*` or `dev.aurelia.client.*` imports.

### 2. Gradle Build & Test
Command: `.\gradlew.bat test build --no-daemon`
- Result: `BUILD SUCCESSFUL in 30s` (`8 actionable tasks: 6 executed, 2 up-to-date`).
- Test suite (`build/test-results/test/TEST-*.xml`): `275` tests run, `0` failures, `0` errors, `0` skipped.
- New test class `dev.aurelia.builder.GhostPreviewSupportTest`: `6` tests run, `0` failures, `0` errors, `0` skipped.

### 3. Live NeoForge 1.21.1 Dedicated Server Smoke Test
Command: `.\gradlew.bat runServer --no-daemon` (loaded `Aurelia 1.6.0 (aurelia)`, BrainBridge on `http://127.0.0.1:8765`, port verified clean after shutdown).
- `GET /health`: `schema_version=1.6.0`, `server_running=True` (pre-existing note: `mod_version` reports `1.0.0` from hardcoded `AureliaMod.MOD_VERSION`).
- `GET /openapi.yaml`: HTTP `200`, `version: 1.6.0`.
- `POST /build/blueprint/create` (`m25_smoke_test` with `minecraft:oak_stairs[facing=east,half=bottom]`, `minecraft:glass`, `minecraft:iron_block`, `minecraft:chest[facing=north]`): `{"ok":true,"blueprint_id":"m25_smoke_test","dimensions":{"z":1,"y":3,"x":2},"block_count":5,"palette_size":4}`.
- `POST /build/preview` (`action: "show"`): `{"ok":true,"action":"show","preview_id":"prv-1","chunks_sent":1,"requires_confirmation":true,"confirmation_id":"c1","clients_notified":0}`.
- `POST /build/preview` (`action: "clear"`): `{"ok":true,"action":"clear","clients_notified":0}`.
- Temporary `run/config/aurelia/schematics/m25_smoke_test.blueprint.json` deleted after smoke test.
- Server log scan (`run/logs/latest.log`): `0` Aurelia `ERROR`, `Exception`, or mod `WARN` lines; only the expected `VanillaPackResourcesBuilder` lines containing the workspace path `Aurelia`.
- Note on headless `/aurelia build preview layer|mode`: Brigadier command tree registered cleanly with `0` ambiguities/errors; `manage_task` `send_input` did not reach the forked child JVM's stdin under `gradlew.bat runServer --no-daemon` (RCON is disabled in `run/server.properties`), so interactive execution of those subcommands remains part of the owner's in-game Singleplayer check alongside visual rendering.

### 4. Indexes & Link Integrity
Command: `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py`
- Result: `170 files, 836 links and inputs checked, 0 broken`.
