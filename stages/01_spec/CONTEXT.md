# 01_spec - draft a short checkable milestone spec

One job: turn a milestone brief and its listed architecture references into a concise, editable `spec.md` before any implementation code is written.

## Inputs

- Working (this milestone): `../../milestones/{id}/CONTEXT.md`
- Reference (every run): `../../_shared/CONTEXT.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (every run): `../../_templates/spec.md`
- Reference (milestone-specific): only the `_shared/*.md` files listed in `milestones/{id}/CONTEXT.md`
- Working (optional): existing source files directly touched by this milestone

Do NOT load: the entire `_shared/` folder, unrelated milestones, `_archive/`, or code outside this milestone's scope.

## Process

1. If `milestones/{id}/CONTEXT.md` is missing or empty, stop and say which milestone brief is missing.
2. Read only the `_shared/` references named in `milestones/{id}/CONTEXT.md` (plus `_shared/decisions.md` if architecture constraints apply). Keep total loaded context under ~8,000 tokens.
3. Copy the structure of `_templates/spec.md` into `milestones/{id}/spec.md`. Keep it concrete and short: goal, in-scope deliverables, explicit out-of-scope, files/modules to create or change, any impact on `_shared/` locked decisions or API contract, and concrete verification steps for `02_deliver`.
4. Update `status:` in `milestones/{id}/CONTEXT.md` to `spec-review` and refresh the index:
   `python -I _tools/index.py milestones`
5. Verify links resolve:
   `python -I _tools/links.py`

## Outputs

- `spec.md` -> `milestones/{id}/spec.md`

## Check

**Person (light check before coding):** the owner reads `milestones/{id}/spec.md`, edits in place if needed, and approves it. Do not start `02_deliver` or write implementation code until the owner approves `spec.md`.
