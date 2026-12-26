# _shared - factory reference router

One job: route agents to the exact architecture reference files needed for a milestone without loading the entire spec.

See generated index: [_index.md](_index.md).

## Load by task

| If the milestone touches | Load |
|---|---|
| Git commits, English-only docs/specs, repo conventions | [conventions.md](conventions.md) |
| Core architecture, 2-layer split, locked constraints, risks | [decisions.md](decisions.md) |
| SyntheticPlayer, BrainBridge, autonomy, reflexes, combat, locomotion, storage | [subsystems-core.md](subsystems-core.md) |
| Modpack knowledge indexer, FTB Quests, skill sandbox, blueprint builder | [subsystems-advanced.md](subsystems-advanced.md) |
| Category Providers (`FlightProvider`, `StorageProvider`, etc.) or Wave 1/2 Mod Adapters | [adapters.md](adapters.md) |
| HTTP endpoints, OpenAPI schema, long-polling events, Tailscale Funnel | [api-contract.md](api-contract.md) |
| Phase sequencing, milestone scoping, what comes next | [roadmap.md](roadmap.md) |

## Rules

- **One home per fact.** Never duplicate decisions or contracts into milestone files; link here instead.
- **Change control.** Locked-in decisions in [decisions.md](decisions.md) and endpoints in [api-contract.md](api-contract.md) only change when explicitly approved in a milestone `spec.md`.
- **Rebuild index after adding or renaming files:** run `python -I _tools/index.py _shared` from the workspace root.
