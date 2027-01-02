# Delivery Summary - m33-decorative-chiseling-adapters

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Added pure-Java `DecorativeChiselSupport` (zero Minecraft imports) providing canonical 7-bench Chipped alias normalization, case-insensitive multi-token variant search/pagination, `connecting` mode filtering (`any | true | false`), dupe-proof worth-ratio conversion math, lossless stack splitting, durability budgeting (`allow_break` safety buffer), and structured RPC failure helpers.
- Added `ModList`-guarded `ChippedAdapter` (`chipped`) reading live `ServerLevel#getRecipeManager()` recipes across all 7 Chipped workbenches (`mason_table`, `botanist_workbench`, `carpenters_table`, `loom_table`, `glassblower`, `alchemy_bench`, `tinkering_table`) via `ChippedRecipe#getResults(ItemStack)` / `ingredients()` / `tags()` fallback, exposing `list_benches` (`status`), `list_variants`, and survival-reach `convert` (`craft`) with `SafetyGuard` checks and `out_of_reach` `nearest_bench` hints.
- Added `ModList`-guarded `RechiseledAdapter` (`rechiseled`) querying Rechiseled's live server-side `ChiselingRecipeManager` reflectively across `ChiselingBlockShape` regular and connecting variants (automatically covering **Rechiseled**, **Rechiseled: Create**, and **Rechipped** / `rechiseled_chipped`), exposing `status`, `list_variants`, `chisel_inventory` (`convert`), `chisel_block`, and `inspect_mechanical_chisel`.
- Added `ModList`-guarded `ChiselAdapter` (`chisel`) supporting 1.21.1 NeoForge `chisel` distributions via `com.periut.chisel.block.ChiselGroupLookup` primary registry lookup, `chisel:*` recipe fallback, and `chisel:*` item/block tag fallback, exposing `status`, `list_variants`, GUI-equivalent `chisel_inventory` (`convert`), and non-breaking in-world `chisel_block`.
- Registered all 3 adapters in `AdapterRegistry.registerBuiltins()` (21 -> 24 built-in adapters) and synchronized OpenAPI (`1.19.0`, additive `/adapters/call` documentation only), `_shared/adapters.md`, `_shared/api-contract.md`, `README.md`, and `map/` cards.

## Files Created or Changed

- `src/main/java/dev/aurelia/adapter/decorative/DecorativeChiselSupport.java` — pure-Java shared bench registry, filtering/pagination, worth-ratio math, stack splitting, durability planner, and RPC helpers
- `src/main/java/dev/aurelia/adapter/decorative/ChippedAdapter.java` — `ModList`-guarded Chipped adapter (`list_benches`, `list_variants`, `convert`/`craft`)
- `src/main/java/dev/aurelia/adapter/decorative/RechiseledAdapter.java` — `ModList`-guarded Rechiseled adapter covering `rechiseled`, `rechiseledcreate`, and `rechipped`/`rechiseled_chipped`
- `src/main/java/dev/aurelia/adapter/decorative/ChiselAdapter.java` — `ModList`-guarded Chisel adapter for Chisel Reborn / Chisel Modern
- `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` — registered `chipped`, `rechiseled`, and `chisel` in `registerBuiltins()` (24 built-in adapters)
- `src/test/java/dev/aurelia/adapter/decorative/DecorativeChiselSupportTest.java` — offline JUnit 5 unit tests for `DecorativeChiselSupport`
- `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` — updated built-in adapter count (`21` -> `24`) and asserted inactive registration for `chipped`, `rechiseled`, and `chisel`
- `src/main/resources/openapi/aurelia-openapi.yaml` — documented `chipped`, `rechiseled`, and `chisel` RPC actions under `/adapters/call`
- `_shared/adapters.md` — updated built-in count to 24 and added Wave 3 decorative chiseling adapters section
- `_shared/api-contract.md` — added decorative chiseling adapters note under `POST /adapters/call`
- `README.md` — updated built-in adapter count to 24 and listed Chipped, Rechiseled (+ Create & Rechipped), and Chisel
- `map/objects/providers-adapters/decorative-chiseling-adapters.md` — new codebase map card for the 3 decorative adapters and support class
- `map/objects/providers-adapters/adapter-registry.md` — updated built-in adapter count to 24 and linked the decorative adapters card
- `map/processes/adapter-discovery-and-rpc.md` — updated built-in adapter count to 24 and documented Wave 3 decorative adapters

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `.\gradlew.bat test build` -> `BUILD SUCCESSFUL in 13s` (all JUnit 5 tests including `DecorativeChiselSupportTest`, `AdapterRegistryTest`, and `BrainBridgeServerTest` passed).
  - `python -I _tools/links.py` -> `206 files, 971 links and inputs checked, 0 broken`.
  - Live in-game modpack verification items are documented in [check.md](check.md) for the owner's ATM10 / 1.21.1 NeoForge session.

## Deviations & Follow-Ups

- Deviations from `spec.md`: none. Probing local 1.21.1 NeoForge mod JARs with `javap` revealed two useful details incorporated cleanly: (1) Rechipped's 1.21.1 NeoForge mod ID in ATM10 is `rechiseled_chipped` (adapter checks both `rechipped` and `rechiseled_chipped`), and (2) Rechiseled 1.3.0 entries carry `ItemWithWorth` (`BLOCK`/`STAIRS`/`SLAB` worth ratios), so `DecorativeChiselSupport.computeWorthConversion` was added to keep cross-shape conversions dupe-proof and lossless.
- Follow-ups for next milestones: owner live modpack verification in Minecraft 1.21.1 NeoForge (`check.md` checklist), then sign-off (`status: done`).
