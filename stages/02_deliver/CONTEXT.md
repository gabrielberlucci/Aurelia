# 02_deliver - implement, verify, and summarize milestone

One job: implement the approved `spec.md`, run automated verification to write `check.md`, and produce `summary.md` for the owner's final review.

## Inputs

- Working (this milestone): `../../milestones/{id}/CONTEXT.md`
- Working (this milestone): `../../milestones/{id}/spec.md`
- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (every run): `../../_templates/summary.md`
- Reference (milestone-specific): only the `_shared/*.md` files cited in `milestones/{id}/spec.md`

Do NOT load: unrelated milestones, `_archive/`, or `_shared/` files not cited by `spec.md`.

## Process

1. Verify `milestones/{id}/spec.md` exists and has owner approval; if not, stop and route back to [01_spec](../01_spec/CONTEXT.md). Set `status: in-progress` in `milestones/{id}/CONTEXT.md`.
2. Implement only what is in scope in `spec.md`. If a locked decision in `_shared/` must change and was not pre-approved in `spec.md`, stop and ask the owner.
3. **Contract & docs sync:** If any HTTP endpoint, payload field, adapter, `/aurelia` command, config key, or `mod_version` changed, update `src/main/resources/openapi/aurelia-openapi.yaml` (version matching `gradle.properties`, `operationId`, component schemas, standard error responses), `_shared/api-contract.md` (and any affected `_shared/*.md`), and `README.md`.
4. Run every verification command named in `spec.md` (e.g., PoC checks, Gradle build/tests) plus:
   `python -I _tools/links.py`
5. Write `milestones/{id}/check.md` with its first line literally `pass` or `fail: <why>`, followed by commands run and key output. If `fail`, fix the issue or stop here without moving to review.
6. On `pass`, write `milestones/{id}/summary.md` using `_templates/summary.md` (what changed, files touched, verification results, open follow-ups).
7. If the milestone added or reshaped live subsystems, update the affected card(s) under `map/` (refreshing `verified: YYYY-MM-DD (commit <short-sha> on <branch>)`) and `map/CONTEXT.md` if route/milestone counts changed.
8. Set `status: review` in `milestones/{id}/CONTEXT.md`, refresh indexes (including `map/` if touched), and confirm links still pass:
   `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py`

## Outputs

- Implementation code in the repository paths declared in `spec.md`
- `check.md` -> `milestones/{id}/check.md` (first line `pass` or `fail: <why>`)
- `summary.md` -> `milestones/{id}/summary.md`

## Check

1. **Automated gate:** `milestones/{id}/check.md` exists and its first line is `pass`. Any `fail:` stops delivery here.
2. **Person (final sign-off):** the owner reviews `milestones/{id}/summary.md` and the resulting code/diff. Once satisfied, set `status: done` in `milestones/{id}/CONTEXT.md` and rerun `python -I _tools/index.py milestones`.
