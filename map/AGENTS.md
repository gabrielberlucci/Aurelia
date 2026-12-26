# Aurelia Codebase Map - L0 catalog

Walkable system map of the live Aurelia NeoForge 1.21.1 codebase (`src/main/java/dev/aurelia/`). The source tree is the source of truth; cards cite it and never duplicate specs.

## Route by what you need

| If you are asking | Go to | Then stop at |
|---|---|---|
| how to walk this map, or what is `live` vs `ghost` | [CONTEXT.md](CONTEXT.md) | universe + collision rules |
| what a subsystem/type owns and what changing it hits | [objects/CONTEXT.md](objects/CONTEXT.md) | one cluster `_index.md` + target card |
| how an end-to-end runtime flow executes | [processes/_index.md](processes/_index.md) | one process card |
| what cards to open before editing X | [effects/CONTEXT.md](effects/CONTEXT.md) | listed cards only |
| card schema or verification rules | [_meta/schema.md](_meta/schema.md) | closed types + citation format |
| architecture decisions or REST contract (design) | [_shared/CONTEXT.md](../_shared/CONTEXT.md) | factory docs, not code map |

## Name collisions (product language vs code)

| Product term | Actual code symbol(s) | Watch out |
|---|---|---|
| Muse / Companion | `SyntheticPlayer` + `CompanionSessionManager` | Extends vanilla `ServerPlayer`; not a custom `Mob` |
| BrainBridge | `BrainBridgeServer` + `BridgeState` + `EventQueue` | Pure-Java `BridgeState` decouples HTTP from Minecraft via `BridgeState.WorldOperations` |
| Backpacks adapter | `BackpacksAdapter` vs `TravelersBackpackAdapter` | Two separate classes: `BackpacksAdapter` = Sophisticated Backpacks; `TravelersBackpackAdapter` = Traveler's Backpack |
| Grave adapter | `GraveAdapter` vs `CorpseAdapter` | Two separate classes: `GraveAdapter` = Corail Tombstone; `CorpseAdapter` = Corpse mod |
| Base Chest Map | `BaseChestIndexer` + `WorldMemoryStore` + `UnifiedStorageService` | Persisted inside `data/aurelia_world_memory.json`, queried as storage tier `base_chest_map` |
| Slot Introspection | `ContainerInspector` + `SlotClassifier` | Pure-Java `SlotClassifier` handles heuristics; `ContainerInspector` touches live menus/items |
| Providers vs Adapters | `dev.aurelia.provider.*` vs `dev.aurelia.adapter.*` | Providers are category contracts/registries; Adapters are `ModList`-guarded mod bridges wired via `AdapterRegistry` |

## The one rule

Never slurp all of `objects/`. Walk `AGENTS.md` -> cluster `_index.md` (or `effects/CONTEXT.md`) -> the 1–3 cards you need, then read the cited source lines.
