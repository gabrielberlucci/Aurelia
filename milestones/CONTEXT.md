# milestones - milestone record library

One job: hold one standardized folder per delivery milestone, with status tracked directly on disk.

See generated index: [_index.md](_index.md).

## Creating a New Milestone

1. Pick the next sequential slug: `mNN-kebab-slug` (e.g., `m01-neoforge-scaffold`).
2. Copy `../_templates/milestone/CONTEXT.md` into `milestones/mNN-kebab-slug/CONTEXT.md` and fill in Goal, References to Load, and Out of Scope.
3. Rebuild the index from the workspace root:
   `python -I _tools/index.py milestones`
4. Hand off to [01_spec](../stages/01_spec/CONTEXT.md).

## Record Shape & Status on Disk

Every milestone folder progresses through files created by each stage:

- `CONTEXT.md` (`status: planned`) — brief stamped from template
- `spec.md` (`status: spec-review`) — drafted in `01_spec`, waiting for owner light check
- `status: in-progress` — owner approved `spec.md`, `02_deliver` coding
- `check.md` + `summary.md` (`status: review`) — automated check passed (`pass`), waiting for owner review
- `status: done` — owner signed off

Do NOT pre-create empty `spec.md`, `check.md`, or `summary.md` files: presence on disk encodes progress.
