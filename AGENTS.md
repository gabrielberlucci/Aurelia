# Aurelia - Muse Companion Mod workspace

Open-source Minecraft 1.21.1 (NeoForge) companion mod connecting the JVM engine to the Muse app (`muse.ai`), organized as an ICM workspace (milestone record library + 2-stage delivery pipeline + shared architecture factory).

## Where things live

| Folder | What it holds |
|---|---|
| `CONTEXT.md` | pipeline flow, milestone lifecycle, and naming rules |
| `map/` | codebase system map: live objects, runtime processes, and change-impact index |
| `_shared/` | factory: canonical architecture, API contract, adapters, and roadmap |
| `stages/` | repeatable delivery contracts (`01_spec`, `02_deliver`) |
| `milestones/` | milestone records (`mNN-slug/`): brief, `spec.md`, `check.md`, `summary.md` |
| `_templates/` | blank starters copied for every new milestone, spec, or summary |
| `_tools/` | standard-library scripts (`links.py`, `index.py`) |

## Route by what just happened

| If | Go to | Then stop at |
|---|---|---|
| orienting on the workflow | [CONTEXT.md](CONTEXT.md) | choose the active milestone |
| checking project status | [milestones/_index.md](milestones/_index.md) | report status from disk |
| looking up architecture or rules | [_shared/CONTEXT.md](_shared/CONTEXT.md) | load only relevant files |
| mapping code or checking change impact | [map/AGENTS.md](map/AGENTS.md) | effects index or 1–3 cards |
| committing or writing any repo doc/spec | [_shared/conventions.md](_shared/conventions.md) | English-only + Conventional Commits |
| starting a new milestone | [milestones/CONTEXT.md](milestones/CONTEXT.md) | stamp from `_templates/milestone/` |
| writing a milestone spec | [01_spec](stages/01_spec/CONTEXT.md) | human light check on `spec.md` |
| spec is approved by the owner | [02_deliver](stages/02_deliver/CONTEXT.md) | `check.md` pass + owner review |

## The one rule

For milestone work, never write implementation code before the owner approves its `spec.md`, and never close a milestone while `check.md` fails. Small, self-contained changes (bugfixes, tweaks, simple flows) don't need a spec.
