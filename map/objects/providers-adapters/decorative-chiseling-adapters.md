---
type: object
title: Decorative Chiseling Adapters
description: ModList-guarded Chipped, Rechiseled (+ Create & Rechipped), and Chisel adapters with pure-Java DecorativeChiselSupport
cluster: providers-adapters
universe: live
status: verified
verified: 2027-01-02 (commit 11abb42 on main)
entity: src/main/java/dev/aurelia/adapter/decorative/DecorativeChiselSupport.java
---

# Decorative Chiseling Adapters

Three isolated `ModList`-guarded adapters (`ChippedAdapter`, `RechiseledAdapter`, `ChiselAdapter`) plus a pure-Java support helper (`DecorativeChiselSupport`) enabling 100% Survival decorative block discovery and conversion across **Chipped**, **Rechiseled**, **Rechiseled: Create**, **Rechipped**, and **Chisel** via `POST /adapters/call` and Lua `host.adapter_call`.

## Why this shape

Chipped workbenches are stateless blocks with no `BlockEntity` and custom client-only GUI packets, while Rechiseled and Chisel open item-held GUIs or chisel blocks in-world. Querying each mod's live server-side recipe/carving registry inside isolated reflective adapters preserves 100% Survival rules (reach `<= 4.5`, bench/chisel tool presence, `SafetyGuard` claim/player-block/rare-item checks, durability consumption, and zero arbitrary transmutation) without pulling fragile transitive Gradle dependencies.

## Shape

- `DecorativeChiselSupport` (pure Java, zero Minecraft imports): canonical 7-bench Chipped registry & alias normalization, variant filtering/pagination (`query`, `connecting`, `limit`), worth-ratio conversion math (`computeWorthConversion`), lossless stack splitting (`splitIntoStacks`), durability budgeting (`planDurability`), and structured RPC error builders.
- `ChippedAdapter` (`adapter_id: "chipped"`, `mod_id: "chipped"`): reads live `ServerLevel#getRecipeManager()` recipes across all 7 `chipped:*` workbench `RecipeType`s (`ChippedRecipe#getResults(ItemStack)` / `ingredients()` / `tags()` fallback), serving `list_benches` (`status`), `list_variants`, and survival-reach `convert` (`craft`).
- `RechiseledAdapter` (`adapter_id: "rechiseled"`, `mod_id: "rechiseled"`): reflectively queries `com.supermartijn642.rechiseled.api.chiseling.ChiselingRecipeManager` (`getAllRecipes`, `getRecipeForItem`, `ChiselingEntry` regular & connecting variants across `ChiselingBlockShape`), automatically covering `rechiseled`, `rechiseledcreate`, and `rechipped`/`rechiseled_chipped` via `status`, `list_variants`, `chisel_inventory` (`convert`), `chisel_block`, and `inspect_mechanical_chisel`.
- `ChiselAdapter` (`adapter_id: "chisel"`, `mod_id: "chisel"`): resolves carving groups across 1.21.1 NeoForge forks (`com.periut.chisel.block.ChiselGroupLookup` primary, `chisel:*` recipes secondary, `chisel:*` item/block tags fallback) and serves `status`, `list_variants`, GUI-equivalent `chisel_inventory` (`convert`), and non-breaking in-world `chisel_block`.

Citations: `src/main/java/dev/aurelia/adapter/decorative/DecorativeChiselSupport.java:1-340`, `src/main/java/dev/aurelia/adapter/decorative/ChippedAdapter.java:1-470`, `src/main/java/dev/aurelia/adapter/decorative/RechiseledAdapter.java:1-665`, `src/main/java/dev/aurelia/adapter/decorative/ChiselAdapter.java:1-615`

## Connected to

- **owned-by:** [AdapterRegistry and MuseModAdapter](adapter-registry.md)
- **joins:** [BrainBridgeServer](../core/brain-bridge-server.md) (`POST /adapters/call`), [Adapter Discovery, Provider Wiring, and RPC](../../processes/adapter-discovery-and-rpc.md)
- **looks-like-but-is-not:** [ContainerInspector](../storage-memory/container-inspector.md) (generic `AbstractContainerMenu` / `IItemHandler` access; decorative workbenches/chisels do not use persistent server menus)

## If you change this

- **Hits:** `AdapterRegistry.registerBuiltins()`, `AdapterRegistryTest`, `DecorativeChiselSupportTest`, `aurelia-openapi.yaml` (`/adapters/call` description), `_shared/adapters.md`, and `_shared/api-contract.md`.
- **Does not hit:** Vanilla crafting (`POST /action/craft`), `ContainerInspector`, or offline builds when the optional mods are absent.

## Surfaces

| Surface | Role |
|---|---|
| `POST /adapters/call` (`chipped`, `rechiseled`, `chisel`) | variant discovery, inventory conversion, in-world chiseling, and Mechanical Chisel inspection |
| Lua `host.adapter_call(...)` | scripted decorative palette/building workflows |

## See

- Support: [DecorativeChiselSupport.java](../../../src/main/java/dev/aurelia/adapter/decorative/DecorativeChiselSupport.java)
- Adapters: [ChippedAdapter.java](../../../src/main/java/dev/aurelia/adapter/decorative/ChippedAdapter.java), [RechiseledAdapter.java](../../../src/main/java/dev/aurelia/adapter/decorative/RechiseledAdapter.java), [ChiselAdapter.java](../../../src/main/java/dev/aurelia/adapter/decorative/ChiselAdapter.java)
- Tests: [DecorativeChiselSupportTest.java](../../../src/test/java/dev/aurelia/adapter/decorative/DecorativeChiselSupportTest.java), [AdapterRegistryTest.java](../../../src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java)
