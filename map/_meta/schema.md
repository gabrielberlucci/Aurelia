---
type: schema
title: System Map Schema
description: Closed node types, frontmatter fields, and citation rules for map/
status: active
---

# System Map Schema - closed node types and verification rules

Only two card types exist in `map/`:

| Type | Folder | Template | Purpose |
|---|---|---|---|
| `object` | `map/objects/<cluster>/` | [_templates/object.md](../_templates/object.md) | Durable code subsystem, hub class, or contract |
| `process` | `map/processes/` | [_templates/process.md](../_templates/process.md) | Real runtime movement crossing multiple objects |

## Required frontmatter

### `object`
- `type: object`
- `title:` concise card name (used by `_tools/index.py`)
- `description:` one-line summary for `_index.md`
- `cluster:` `core` | `companion` | `engine` | `storage-memory` | `providers-adapters`
- `universe:` `live` | `leftover` | `ghost`
- `status:` `stub` | `verified` | `stale`
- `verified:` `YYYY-MM-DD (commit <short-sha> on <branch>)` — required when `status: verified`
- `entity:` repo-relative path to primary owning source file

### `process`
- `type: process`
- `title:` concise flow name
- `description:` one-line movement summary for `_index.md`
- `status:` `stub` | `verified` | `stale`
- `verified:` `YYYY-MM-DD (commit <short-sha> on <branch>)` — required when `status: verified`
- `consumes:` list of relative `.md` links to consumed object cards
- `produces:` list of relative `.md` links to produced/mutated object cards

## Citation and accuracy rules

- **Code wins:** if a comment or doc in `_shared/` disagrees with `src/`, the card records what `src/` actually does and notes the gap.
- **Line citations:** cite `path:line` (and link the source file under `## See`).
- **First-order waterfalls only:** `Hits` lists direct dependents; `Does not hit` names the obvious adjacent subsystem that is *not* touched.
- **No unverified claims:** never mark a card `status: verified` without reading its owning source files and citing exact lines.
