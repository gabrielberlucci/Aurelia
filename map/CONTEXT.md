# Aurelia System Map - walking rules and universes

One job: orient cold agents on what exists in code today (`live`), what is historical (`leftover`), and what is only planned in `_shared/` (`ghost`).

## Universes

| Universe | Scope in this repo | Rule |
|---|---|---|
| **live** | `src/main/java/dev/aurelia/**`, `src/test/java/dev/aurelia/**`, `src/main/resources/openapi/aurelia-openapi.yaml` (`1.7.0`, 64 paths / 65 routes), `src/main/resources/aurelia.mixins.json`, `src/main/resources/aurelia.jade.mixins.json`, `src/main/resources/assets/aurelia/lang/en_us.json`, `src/main/templates/META-INF/neoforge.mods.toml`, `README.md`, `CONTRIBUTING.md`, `LICENSE`, `milestones/m00..m26` | In force. All Phase 0–5 subsystems, 21 Wave 1–2 adapters, post-v1.0 milestones (`m15`–`m26`), tabbed companion inventory UI, powder snow escape (`v1.5.1`), player command execution (`v1.5.2`), optional Jade ghost preview integration (`v1.6.1`), and Dynamic Mod API Bridge (`v1.7.0`) are implemented and verified. |
| **leftover** | `poc/` (`m00-bridge-poc` Python mock server + Lua/JS sandbox benchmark), `_archive/ARCHITECTURE-original.md` | Historical Phase 0 / archived material. Touch only if explicitly in scope. |
| **ghost** | *(none)* — All roadmap items in `_shared/` and milestones `m00`–`m26` are live in `src/`. | Add new future items here only before implementation begins. |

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
