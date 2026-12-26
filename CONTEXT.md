# Aurelia - delivery workflow and milestone lifecycle

Recipe: **Milestone Record Library** + **2-Stage Delivery Pipeline** + **Architecture Factory** (`_shared/`).

The flow in one line: stamp a milestone brief -> write a short spec and get a light human check -> code, verify automatically, and hand off for final review.

## Stages

| Stage | Job | Gate |
|---|---|---|
| [01_spec](stages/01_spec/CONTEXT.md) | turn a milestone brief into a short, checkable `spec.md` | Person (light check before coding) |
| [02_deliver](stages/02_deliver/CONTEXT.md) | implement approved `spec.md`, run checks, write `summary.md` | Automated `check.md` (`pass`), then Person sign-off |

## Factory vs. product

- **Factory (stable, every milestone):** [_shared/CONTEXT.md](_shared/CONTEXT.md) — architecture decisions, subsystem designs, adapter catalog, REST contract, and roadmap. Load only the files listed in the milestone's `CONTEXT.md`.
- **Product (new per milestone):** `milestones/mNN-kebab-slug/` plus repository source code produced during `02_deliver`.

## Milestone status lifecycle

Status lives in one line (`status:`) inside `milestones/<id>/CONTEXT.md` and on disk by which files exist:

`planned` (only `CONTEXT.md`) -> `spec-review` (`spec.md` written) -> `in-progress` (spec approved, coding) -> `review` (`check.md` passes + `summary.md` written) -> `done` (owner signed off).

Rebuild indexes whenever notes or milestone statuses change:

`python -I _tools/index.py _shared milestones`

## Naming & evolution

- Milestone folders use kebab-case with a two-digit counter: `m00-bridge-poc`, `m01-neoforge-scaffold`.
- Once the Java/mod codebase grows past easy scanning, add a `map/` System map shelf at the root rather than expanding `_shared/` into code documentation.
