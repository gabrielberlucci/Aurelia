# Objects - noun clusters

Cards are clustered by how a developer asks about the codebase, not 1:1 per Java file. Open one cluster `_index.md`, then open only the card(s) you need.

| Cluster | What lives here | Index |
|---|---|---|
| `core/` | Mod entrypoint, BrainBridge HTTP/OpenAPI server, BridgeState/EventQueue, config, `/aurelia` commands | [core/_index.md](core/_index.md) |
| `companion/` | Session lifecycle manager, synthetic player & fake network, identity persistence, co-op/inventory UI, optional client module & mixins | [companion/_index.md](companion/_index.md) |
| `engine/` | 20 TPS action runner & actions, 3D locomotion/pathfinding/scanner, combat/gear, survival reflexes/food, safety guard & confirmations | [engine/_index.md](engine/_index.md) |
| `storage-memory/` | Per-world spatial memory store, unified storage service, container/slot introspection, base chest indexer | [storage-memory/_index.md](storage-memory/_index.md) |
| `providers-adapters/` | Adapter registry & `MuseModAdapter`, category provider contracts/registries, Wave 1 mod adapters (FTB, Backpacks, Curios, Graves, Waystones) | [providers-adapters/_index.md](providers-adapters/_index.md) |
