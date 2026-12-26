# Delivery Summary - m05-survival-reflexes-combat

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **20 TPS Survival Reflexes (`dev.aurelia.survival`):**
  - Pure-Java `FoodSelector` tracking eaten food IDs with uneaten-food variety prioritization and `SafetyGuard` rare-item filtering.
  - Pure-Java `SurvivalReflexEvaluator` enforcing deterministic priority ordering (`ESCAPE_LAVA` -> `ESCAPE_SUFFOCATION` -> `ESCAPE_DROWNING` -> `EXTINGUISH_FIRE` -> `EQUIP_TOTEM` -> `DRINK_HEAL_POTION` -> `RETREAT` -> `EAT_FOOD`) alongside simultaneous emergency side-actions (totem swap, fire-res/heal/regen potions).
  - `SurvivalReflexController` ticked at 20 TPS ahead of `ActionRunner`, preempting non-critical actions during emergencies, steering safely out of lava/fire/water/suffocation, eating via vanilla `LivingEntity#startUsingItem` completion, checking Spice of Life eaten lists via reflection-guarded optional lookup (`solcarrot`, `solvalheim`, `solapplepie`), updating HUD status, and emitting throttled `survival_alert`, `survival_ate`, and `survival_retreat` events.
- **Attribute-Driven Combat & `SpellProvider` Hook (`dev.aurelia.combat`, `dev.aurelia.provider`):**
  - Pure-Java `GearEvaluator` computing real weapon DPS, ranged score, shield score, and armor score from Minecraft's full modifier pipeline (`ADD_VALUE`, `ADD_MULTIPLIED_BASE`, `ADD_MULTIPLIED_TOTAL`), modded/Apothic attributes (`crit_chance`, `crit_damage`, `armor_pierce`, `armor_shred`, `current_hp_damage`, `life_steal`, `dodge_chance`, etc.), and combat enchantments without hardcoded vanilla tiers.
  - `CombatController` ticked at 20 TPS using `ItemStack#forEachModifier` and registry enchantment lookup for threat prioritization, auto-equipping optimal gear, cooldown-timed melee attacks, shield blocking, bow/crossbow charging and firing, creeper dodging/strafing, real-time `SpellRegistry` calls, and `combat_engaged` / `combat_resolved` / `spell_cast` events.
  - `SpellProvider` interface and exception-isolated `SpellRegistry` returning structured `no_spell_provider` responses when no Wave 2 magic adapter is loaded.
- **Extended Vanilla Actions (`dev.aurelia.action`):**
  - `EquipAction` backing `POST /action/equip` (`best_weapon`, `best_ranged`, `best_armor`, `shield`, `offhand`, explicit `item_id`, or `inventory_slot`).
  - `CraftAction` backing `POST /action/craft` across `crafting` (2x2 hand & 3x3 Crafting Table via `RecipeManager` with exact shaped `CraftingInput` and remainders), `smelting` (Furnace / Blast Furnace / Smoker `smelt`, `collect`, `status`), `enchanting` (`EnchantmentMenu` `list` & `apply` with Lapis & XP), and `anvil` (`AnvilMenu` `preview` & `apply` combining/repairing/renaming).
  - `TradeAction` backing `POST /action/trade` (`MerchantMenu` offer listing and authentic Villager / Wandering Trader purchases with stock/XP progression and `SafetyGuard` rare-item protection).
- **Config, State, Bridge & OpenAPI:**
  - Added `[survival]` section to `AureliaConfig` (`enabled`, `autoCombat`, `eatHungerThreshold`, `retreatHealthRatio`, `combatRadius`, `preferNewFoods`).
  - Recorded `last_death` (`{dimension, x, y, z, cause, timestamp}`) on `LivingDeathEvent` and exposed `survival` status + `last_death` under `companion` in `GET /world/state`.
  - Added `POST /action/equip`, `POST /action/cast_spell`, `POST /action/craft`, and `POST /action/trade` to `BrainBridgeServer`, `BridgeState`, `AureliaMod`, and `src/main/resources/openapi/aurelia-openapi.yaml` (version `0.3.0`).

## Files Created or Changed

- `src/main/java/dev/aurelia/survival/FoodSelector.java` — pure-Java food scoring engine with variety bonus
- `src/main/java/dev/aurelia/survival/SurvivalReflexEvaluator.java` — pure-Java survival reflex priority evaluator
- `src/main/java/dev/aurelia/survival/SurvivalReflexController.java` — 20 TPS reflex executor and optional SoL reflection lookup
- `src/main/java/dev/aurelia/combat/GearEvaluator.java` — pure-Java real-attribute weapon/ranged/shield/armor scorer
- `src/main/java/dev/aurelia/combat/CombatController.java` — 20 TPS combat loop, gear profiler, and `SpellRegistry` integration
- `src/main/java/dev/aurelia/provider/SpellProvider.java` — category interface for real-time magic casting
- `src/main/java/dev/aurelia/provider/SpellRegistry.java` — priority-ordered, exception-isolated spell provider registry (`java.util.logging` for offline testability)
- `src/main/java/dev/aurelia/action/EquipAction.java` — `POST /action/equip` handler
- `src/main/java/dev/aurelia/action/CraftAction.java` — `POST /action/craft` action (`crafting`, `smelting`, `enchanting`, `anvil`)
- `src/main/java/dev/aurelia/action/TradeAction.java` — `POST /action/trade` action (`MerchantMenu` list/buy)
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `[survival]` config section
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — ticked survival & combat controllers ahead of `ActionRunner`, recorded `lastDeath`, wired `m05` actions
- `src/main/java/dev/aurelia/player/WorldStateSerializer.java` — added `SurvivalStatusData` and `LastDeathData` (backward-compatible constructor kept)
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added `m05` request records and `WorldOperations` callbacks
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — added validation and routing for `/action/equip`, `/action/cast_spell`, `/action/craft`, and `/action/trade`
- `src/main/java/dev/aurelia/AureliaMod.java` — wired `[survival]` config suppliers and `m05` `WorldOperations`
- `src/main/resources/openapi/aurelia-openapi.yaml` — documented `m05` endpoints, schemas, and survival/combat events
- `src/test/java/dev/aurelia/survival/FoodSelectorTest.java` — offline JUnit 5 tests for food scoring
- `src/test/java/dev/aurelia/survival/SurvivalReflexEvaluatorTest.java` — offline JUnit 5 tests for reflex priorities
- `src/test/java/dev/aurelia/combat/GearEvaluatorTest.java` — offline JUnit 5 tests for attribute pipeline, Apothic bonuses, and armor scoring
- `src/test/java/dev/aurelia/provider/SpellRegistryTest.java` — offline JUnit 5 tests for `SpellRegistry` priority and isolation
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — added validation/routing tests for all four `m05` routes
- `src/test/java/dev/aurelia/player/WorldStateSerializerTest.java` — added serialization test for `survival` and `last_death`

## Verification Results

- `check.md` verdict: `pass`
- Offline suite: `./gradlew test build` — `BUILD SUCCESSFUL` (`60` tests, `0` failures, `0` errors)
- Server-safety: `0` client imports in new `m05` classes; `0` errors/exceptions/`WARN.*aurelia` in `run/logs/latest.log`
- Live dedicated server smoke suite (`./gradlew runServer`, vanilla 1.21.1): verified `no_spell_provider`, auto-eat variety (`cooked_beef` then `bread`), lava escape + action preemption (`preempted_by_survival:in_lava`), drowning escape (`air_supply` `90 -> 209`), optimal gear equip + 20 TPS zombie combat (`45` ticks), low-HP totem equip + `survival_retreat`, `POST /action/craft` (2x2 planks, 3x3 Crafting Table pickaxe, Furnace smelting `201` ticks, Enchanting Table `list`/`apply`, Anvil `preview`/`apply`), `POST /action/trade` (`list`/`buy` Farmer 2x trades), and `companion.last_death` capture.
- Indexes and links: `python -I _tools/index.py _shared milestones && python -I _tools/links.py` — `46 files, 150 links and inputs checked, 0 broken`.

## Deviations & Follow-Ups

- Deviations from `spec.md`:
  - `FoodSelector.FoodCandidate` stores Minecraft 1.21.1's `FoodProperties#saturation()` effective saturation gain directly (instead of multiplying `saturationModifier` by `2 * nutrition`) to match `FoodData#eat(FoodProperties)` verbatim.
  - `SpellRegistry` uses `java.util.logging.Logger` instead of SLF4J so offline JUnit tests run without adding SLF4J to the test runtime classpath.
- Follow-ups for next milestones:
  - `m06`: persist `last_death` into `WorldMemoryStore` and pull missing `CraftAction` ingredients from Base Chest Map / `StorageProvider`.
  - `m07` / Phase 5: wire `GraveAdapter` death recovery and Wave 2 `SpellProvider` adapters (`IronsSpellsAdapter`, `ArsNouveauAdapter`).
  - Minor cleanup candidate: `CombatController.java` triggers a single javac deprecation notice (likely `Holder#getRegisteredName` or `ItemStack#getEnchantments` fallback) — safe to leave or replace with `-Xlint:deprecation` cleanup in a small follow-up.
