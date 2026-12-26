# Change-Impact Index - which cards to open before editing

Catalog of first-order impact groups. Open only the listed cards before touching the target area; do not copy waterfalls here (if this index and a card disagree, fix the card).

## If you are changing...

| Target area | Open these cards first | Usually does NOT hit |
|---|---|---|
| **Adding or editing an HTTP endpoint / OpenAPI schema** | [BrainBridgeServer](../objects/core/brain-bridge-server.md), [BridgeState and EventQueue](../objects/core/bridge-state-and-events.md), [AureliaMod](../objects/core/aurelia-mod.md), [http-bridge-dispatch](../processes/http-bridge-dispatch.md) | `AureliaClientMod`, mixins, `IdentityStore` |
| **Adding a common config key or `/muse` command** | [Config and Commands](../objects/core/config-and-commands.md), [AureliaMod](../objects/core/aurelia-mod.md), [CompanionSessionManager](../objects/companion/session-manager.md) | `BrainBridgeServer` routes (unless `bridge.*`), client mixins |
| **Synthetic player physics, knockback, join/leave, or respawn** | [SyntheticPlayer and Net](../objects/companion/synthetic-player-and-net.md), [CompanionSessionManager](../objects/companion/session-manager.md), [companion-session-lifecycle](../processes/companion-session-lifecycle.md) | `IdentityStore` JSON format, `WorldMemoryStore` |
| **Identity, username, skin, HUD, anti-pause, or S2C payloads** | [IdentityStore](../objects/companion/identity-store.md), [Client Module and Mixins](../objects/companion/client-module-and-mixins.md), [Co-op Presence](../objects/companion/coop-and-inventory-ui.md) | Dedicated-server headless paths (optional channels), `SafetyGuard` |
| **20 TPS tick priority, survival reflexes, or combat** | [Survival Reflexes](../objects/engine/survival-reflexes.md), [Combat and Gear](../objects/engine/combat-and-gear.md), [tick-loop-reflexes-actions](../processes/tick-loop-reflexes-actions.md) | `AdapterRegistry` discovery, `UnifiedStorageService` |
| **Actions, 3D pathfinding, vehicles, or flight** | [ActionRunner and Actions](../objects/engine/action-runner-and-actions.md), [Locomotion and Scanner](../objects/engine/locomotion-and-scanner.md), [Category Providers](../objects/providers-adapters/category-providers.md), [SafetyGuard](../objects/engine/safety-guard.md) | `TeleportRegistry` (instant warps), `IdentityStore` |
| **Safety rules, claims, player-block tracking, or confirmations** | [SafetyGuard](../objects/engine/safety-guard.md), [FTB Adapters](../objects/providers-adapters/ftb-adapters.md), [Config and Commands](../objects/core/config-and-commands.md) | Read-only `WorldStateSerializer`, client HUD |
| **World memory, Base Chest Map, storage tiers, or `mayPlace` inspection** | [WorldMemoryStore](../objects/storage-memory/world-memory-store.md), [UnifiedStorageService](../objects/storage-memory/unified-storage-service.md), [ContainerInspector](../objects/storage-memory/container-inspector.md), [BaseChestIndexer](../objects/storage-memory/base-chest-indexer.md), [storage-search-and-transfer](../processes/storage-search-and-transfer.md) | `IdentityStore`, `CombatController`, `TeleportRegistry` |
| **Adding a new Mod Adapter (Wave 2+) or Category Provider** | [AdapterRegistry](../objects/providers-adapters/adapter-registry.md), [Category Providers](../objects/providers-adapters/category-providers.md), [CompanionSessionManager](../objects/companion/session-manager.md), [adapter-discovery-and-rpc](../processes/adapter-discovery-and-rpc.md) | Vanilla core when the target mod is absent |
| **Teleport providers or `/action/teleport`** | [Category Providers](../objects/providers-adapters/category-providers.md), [Graves and Waystones](../objects/providers-adapters/graves-and-waystones.md), [teleport-resolution](../processes/teleport-resolution.md) | `ActionRunner` active slot, `AStarPathfinder` |
| **Modpack knowledge indexer, guidebooks, block palette, or `/knowledge/*`** | [ModpackKnowledgeService](../objects/core/modpack-knowledge.md), [BrainBridgeServer](../objects/core/brain-bridge-server.md), [Client Module and Mixins](../objects/companion/client-module-and-mixins.md), [Config and Commands](../objects/core/config-and-commands.md) | `SyntheticPlayer` physics, `SafetyGuard`, `WorldMemoryStore` |

## External consumers (walked backwards)

Checked with the owner on `2026-12-26`:
- **None active in development.** No external repos, cron jobs, or automation scripts currently hardcode absolute paths into this tree.
- **Planned future consumer:** Muse Cloud App Custom Connector (`muse.ai`) via Tailscale Funnel will consume `GET /openapi.yaml` (`src/main/resources/openapi/aurelia-openapi.yaml`) and `GET /events/wait` once deployed. Record concrete connector dependencies here when production deployment begins.
