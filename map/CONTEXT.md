# Aurelia System Map - walking rules and universes

One job: orient cold agents on what exists in code today (`live`), what is historical (`leftover`), and what is only planned in `_shared/` (`ghost`).

## Universes

| Universe | Scope in this repo | Rule |
|---|---|---|
| **live** | `src/main/java/dev/aurelia/**` (76 classes), `src/test/java/dev/aurelia/**` (18 suites), `src/main/resources/openapi/aurelia-openapi.yaml`, `src/main/resources/aurelia.mixins.json`, `src/main/templates/META-INF/neoforge.mods.toml`, `milestones/m00..m07` | In force. Implement and cite against these. |
| **leftover** | `poc/` (`m00-bridge-poc` Python mock server + Lua/JS sandbox benchmark), `_archive/ARCHITECTURE-original.md` | Historical Phase 0 / archived material. Touch only if explicitly in scope. |
| **ghost** | Named in `_shared/` roadmap/decisions, **not wired in `src/` yet**: `SkillTreeProvider`; Phase 3–5 subsystems (Async Knowledge Indexer, JEI/EMI Bridge, FTB Quests adapter, Apotheosis adapter, `OpportunitySnapshot`, Lua Cobalt Skill Sandbox, Blueprint Builder & Ghost Preview, `capture_player_view()`); Wave 2 adapters (`StorageNetworkAdapter`, `IronsSpellsAdapter`, `ArsNouveauAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter`) | Do **not** implement against or cite as existing code. |

## How to walk

1. Start at [AGENTS.md](AGENTS.md) (name collisions + router).
2. For an edit, open [effects/CONTEXT.md](effects/CONTEXT.md) first to see which cards to read.
3. For a subsystem lookup, open [objects/CONTEXT.md](objects/CONTEXT.md) -> one cluster `_index.md` -> one object card -> cited `src/` lines.
4. For runtime execution order, open [processes/_index.md](processes/_index.md) -> one process card.

## Workspace tooling invariant

This map reuses the root workspace scripts (`_tools/index.py` and `_tools/links.py`) instead of duplicating `_tools/` inside `map/`. Rebuild map indexes and validate links from the workspace root:

```bash
python -I _tools/index.py map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes
python -I _tools/links.py
```

## Maintenance rule

When a milestone (`m08+`) adds or reshapes a live subsystem, update the affected card(s), refresh their `verified` commit/date, regenerate cluster `_index.md` files, and re-run `python -I _tools/links.py`.
