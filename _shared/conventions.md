---
type: reference
title: Workspace & Git Conventions
description: English-only artifact policy and Conventional Commits standard for Aurelia
status: locked
---

# Workspace & Git Conventions - language and git rules

Stable rules that apply to every milestone, commit, and file written in this repository.

## 1. Language Policy

- **All repository content MUST be written in English**, regardless of the language used in chat with the owner.
- This applies to:
  - Architecture docs (`_shared/`), catalogs (`AGENTS.md`, `CONTEXT.md`), and templates (`_templates/`)
  - Milestone briefs (`CONTEXT.md`), specs (`spec.md`), verification logs (`check.md`), and handoff summaries (`summary.md`)
  - Source code, identifiers, comments, Javadocs, config keys, and tests
  - Git commit messages, branch names, pull requests, and issues

## 2. Git Workflow & Conventional Commits

Follow **Conventional Commits** (`v1.0.0`), strictly in English:

```text
<type>(<optional-scope>): <short imperative description>
```

### Allowed Types

| Type | When to use |
|---|---|
| `feat` | New user-facing or mod capability |
| `fix` | Bug fix |
| `docs` | Documentation, architecture refs, specs, summaries, ICM files |
| `refactor` | Code restructuring with no behavior change |
| `perf` | Performance or TPS/memory optimization |
| `test` | Adding or updating tests / PoC verification scripts |
| `build` | Gradle, NeoForge, dependencies, packaging |
| `ci` | CI/CD workflows and automation |
| `chore` | Maintenance, tooling (`_tools/`), housekeeping |

### Commit Rules

- **Imperative mood, lowercase subject, no trailing period:** `feat(bridge): add /events/wait long-polling endpoint` (not `Added endpoint.`).
- **Scope** (optional, kebab-case): subsystem, adapter, or milestone id — e.g. `bridge`, `player`, `storage`, `adapter-ftb`, `m00`, `icm`.
- **Atomic commits:** one logical change per commit; keep generated index updates (`_index.md`) together with the change that triggered them.
- **Pre-commit workspace check:** whenever a commit touches `.md` files or milestone statuses, run `python -I _tools/index.py _shared milestones` and `python -I _tools/links.py` first and fix any broken links.
- **Version & contract sync:** whenever bumping `mod_version` in `gradle.properties` or changing HTTP routes/payloads (even in small non-spec changes), keep `src/main/resources/openapi/aurelia-openapi.yaml` (`info.version`, `operationId`, component schemas, error responses), `_shared/api-contract.md`, and `README.md` in sync (`BrainBridgeServerTest` enforces OpenAPI version, route parity, and `operationId` coverage).
- **No unrequested pushes:** never push, amend published history, or force-push unless the owner explicitly asks.
