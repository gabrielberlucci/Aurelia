# Contributing to Aurelia

Thank you for contributing to Aurelia! Please follow the workspace conventions and isolation boundaries below.

## Development Setup

- **JDK:** 21 (required by Minecraft 1.21.1 / NeoForge 21.1.268)
- **Build & Offline Tests:**
  ```bash
  ./gradlew test build --no-daemon
  ```
- **Dev Server / Client:**
  ```bash
  ./gradlew runServer --no-daemon
  ./gradlew runClient --no-daemon
  ```

## Conventions

- **English-only repository:** All source code, identifiers, comments, Javadocs, config keys, docs, specs, and commit messages must be in English.
- **Conventional Commits (`v1.0.0`):** Use `<type>(<optional-scope>): <imperative lowercase subject>` (e.g., `feat(vision): add optional framebuffer capture endpoint`).
- **Keep `map/` accurate:** Update the relevant card(s) under `map/objects/` when adding or reshaping subsystems, then regenerate indexes and validate links.

## Architectural Isolation Boundaries

1. **Pure-Java Core Modules:** Packages such as `dev.aurelia.vision`, `dev.aurelia.bridge`, `dev.aurelia.skills`, `dev.aurelia.memory`, `dev.aurelia.storage`, `dev.aurelia.knowledge`, and `dev.aurelia.autonomy` must avoid unnecessary Minecraft/NeoForge/SLF4J dependencies so they remain fast to test offline via JUnit 5.
2. **Strict `Dist.CLIENT` & Optional Compat Isolation:** Common and server classes must **never** import `dev.aurelia.client.*` or `net.minecraft.client.*`. Wire client behavior through dist-safe hooks in `AureliaPayloads` and register listeners strictly inside `AureliaClientMod`. Optional client mod integrations (such as `dev.aurelia.client.compat.AureliaJadePlugin`) must stay strictly isolated under `dev.aurelia.client.compat.*` and never be referenced from core client renderers/overlays.
3. **Never Block the Minecraft Server Thread:** World-touching HTTP endpoints dispatch via `ServerExecutor`. Asynchronous operations (such as `POST /vision/capture_player_view`) must return a `CompletableFuture` immediately from the server thread and await completion on the `BrainBridgeServer` HTTP virtual thread.
4. **Optional Channels Only:** All custom S2C/C2S payloads must be registered on `event.registrar(PROTOCOL_VERSION).optional()` in `AureliaPayloads` so vanilla clients and headless dedicated servers stay unaffected.

## Authoring a New Mod Adapter or Provider

Aurelia follows the **95/5 rule**: prefer generic capabilities and container introspection first, and only add a thin mod adapter for proprietary GUIs, packets, or APIs.

1. Guard adapter instantiation behind `ModList.get().isLoaded("<mod_id>")` inside `AdapterRegistry` so Aurelia has zero hard runtime dependencies on optional mods.
2. Implement one or more category providers (`StorageProvider`, `FlightProvider`, `TeleportProvider`, `SpellProvider`, `SkillTreeProvider`, `UpgradeUiProvider`, or `MuseModAdapter.UltimineProvider`) when applicable, or expose RPC actions via `MuseModAdapter`.
3. Register the provider through `ProviderContext` and catch/log reflection or cross-mod errors cleanly so missing/changed mod versions degrade gracefully without crashing the server tick.
4. Add offline unit tests covering pure-Java logic (validation, clamping, rate limiting, error degradation) and update `src/main/resources/openapi/aurelia-openapi.yaml` if any HTTP surface changes.

## Verification Checklist

Before opening a pull request:

```bash
./gradlew test build --no-daemon
python -I _tools/index.py _shared milestones map/objects/companion map/objects/core map/objects/engine map/objects/providers-adapters map/objects/storage-memory map/processes
python -I _tools/links.py
```

- All unit tests pass with `0` failures.
- Zero forbidden imports in pure-Java core packages or non-client classes.
- Zero broken markdown links reported by `_tools/links.py`.
- OpenAPI schema version and routes stay aligned with `BrainBridgeServer.java` and `_shared/api-contract.md`.
