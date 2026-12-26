# Spec - m05-survival-reflexes-combat

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Deliver the 20 TPS survival reflexes, real-attribute combat engine, `SpellProvider` hook, and extended vanilla actions on top of `m04-safety-locomotion-actions` per [decisions.md](../../_shared/decisions.md), [subsystems-core.md](../../_shared/subsystems-core.md), [adapters.md](../../_shared/adapters.md), and [api-contract.md](../../_shared/api-contract.md):

- [ ] **20 TPS Survival Reflexes** run automatically on `SyntheticPlayer` before normal actions: escape lava/fire/drowning/suffocation, auto-eat when hungry or recovering HP (prioritizing uneaten foods when `survival.preferNewFoods` / Spice of Life is active), equip Totem of Undying or drink healing/fire-resistance potions in emergencies, retreat from lethal threats when HP falls below `survival.retreatHealthRatio`, and record exact death coordinates/dimension on death.
- [ ] **Attribute-Driven Combat Engine** evaluates nearby hostiles and attackers at 20 TPS, selects weapons/armor/shields via real `ItemAttributeModifiers` + modded/Apothic attributes + enchantments (never hardcoded to vanilla tiers), fights using authentic attack-cooldown timing, shield blocking, bow charging/aiming, and tactical strafing/dodging, and queries registered `SpellProvider` implementations in real time.
- [ ] `POST /action/equip` equips specific items or auto-equips optimal gear (`best_weapon`, `best_ranged`, `best_armor`, `shield`, `offhand`) using `GearEvaluator`.
- [ ] `SpellProvider` category interface + `SpellRegistry` + `POST /action/cast_spell` are wired and cleanly return a structured `no_spell_provider` response when no Wave 2 magic adapter is loaded.
- [ ] `POST /action/craft` executes authentic 2x2 hand crafting, 3x3 Crafting Table recipes via `RecipeManager`, furnace smelting, Enchanting Table (`EnchantmentMenu`) enchanting, and Anvil (`AnvilMenu`) combining/repairing/renaming while honoring `SafetyGuard` rare-item locks.
- [ ] `POST /action/trade` lists and executes authentic Villager / Wandering Trader trades via `MerchantMenu` (`MerchantOffers`), respecting inventory availability, stock, and `SafetyGuard`.
- [ ] Dedicated server and vanilla Singleplayer runs remain 100% error-free with zero hard dependencies on Spice of Life, Apotheosis, Iron's Spells, or Ars Nouveau.

## 2. In Scope

- **20 TPS Survival Reflex Engine (`dev.aurelia.survival`):**
  - `SurvivalReflexController` ticked inside `CompanionSessionManager#onServerTick` ahead of `ActionRunner`:
    - **Hazard Escape:** detects `isInLava()`, `isOnFire()`, low air (`airSupply <= 30%` max), and suffocation (`isInWall()`); interrupts non-critical actions, steers/swims upward or toward the nearest safe dry block via `LocomotionController`, drinks Fire Resistance potion if carried, and emits `survival_alert` events (throttled).
    - **Food & Spice of Life Variety (`FoodSelector`):** pure-Java food scoring engine selecting edible stacks by nutrition, saturation, and uneaten-food bonus. Tracks Muse's eaten food item IDs in memory (and optionally inspects Spice of Life food-list data via reflection if `solcarrot`/`solvalheim`/`solapplepie` is loaded, degrading cleanly when absent). Performs authentic eat duration ticks before consuming food.
    - **Emergency Heal, Totem & Retreat:** swaps a Totem of Undying to offhand when HP drops below `survival.retreatHealthRatio` (default `0.30`), drinks Healing/Regeneration potions when carried, and executes emergency retreat movement away from nearby attackers while emitting `survival_retreat`.
    - **Death Coordinate Capture:** records last death `{dimension, x, y, z, cause, timestamp}` on `LivingDeathEvent` in `CompanionSessionManager` (exposed in `GET /world/state` under companion metadata and ready for `m06` `WorldMemoryStore` / `m07` `GraveAdapter`).
- **Real-Attribute Combat Engine & `SpellProvider` (`dev.aurelia.combat` + `dev.aurelia.provider`):**
  - Pure-Java `GearEvaluator`: computes real combat scores from `ItemAttributeModifiers` (attack damage, attack speed / DPS, armor, armor toughness, knockback resistance, max health, plus generic bonus scoring for modded/Apothic attributes such as crit chance/damage, armor pierce, current-HP damage, life steal) and combat enchantments (Sharpness/Smite/Bane, Protection, Power, Unbreaking).
  - `CombatController`: ticked at 20 TPS when `survival.autoCombat` is enabled (and always allows self-defense against direct attackers unless `survival.enabled == false`):
    - Scans nearby hostile mobs and recent attackers within `survival.combatRadius` (default `16`).
    - Prioritizes threats (imminent creeper explosion, attackers targeting Muse or nearby real players, closest high-DPS threat).
    - Auto-equips best melee/ranged weapon, shield, and armor from inventory via `GearEvaluator`.
    - Executes authentic melee swings respecting attack cooldown (`getAttackStrengthScale(0.5f) >= 0.9f`), raises shield against projectiles/heavy hits, charges and shoots bows/crossbows when target is out of melee reach and arrows are available, strafes/backs away from fusing creepers, and invokes `SpellRegistry` for combat heal/buff/damage casts when a `SpellProvider` is registered.
    - Emits `combat_engaged` and `combat_resolved` events and updates HUD status (`fighting`, `retreating`, `eating`).
  - `SpellProvider` interface (`dev.aurelia.provider.SpellProvider`) + `SpellRegistry`: defines `id()`, `priority()`, `listSpells(SyntheticPlayer)`, `manaRatio(SyntheticPlayer)`, `selectCombatSpell(SyntheticPlayer, CombatSpellContext)`, and `castSpell(SyntheticPlayer, String spellId, @Nullable Entity target)`.
- **Extended Vanilla Actions (`dev.aurelia.action`):**
  - `POST /action/equip` (`EquipAction`): equips by `item_id`, `inventory_slot`, or preset (`best_weapon`, `best_ranged`, `best_armor`, `shield`, `offhand`), returning equipped slot summary.
  - `POST /action/cast_spell`: dispatches a spell cast through `SpellRegistry` (by `spell_id`, optional `target_entity_id` or `provider`); returns clean structured error (`no_spell_provider` or `spell_unavailable`) when no magic adapter is loaded.
  - `POST /action/craft` (`CraftAction`): supports `station` modes (`crafting` default, `smelting`, `enchanting`, `anvil`):
    - `crafting`: resolves real `RecipeType.CRAFTING` recipes via `RecipeManager` (by `recipe_id` or output `item_id` + `count`); crafts 2x2 recipes in hand or navigates within reach of a nearby Crafting Table for 3x3 recipes; verifies ingredients and `SafetyGuard` rare-item protection.
    - `smelting`: navigates to a nearby Furnace / Blast Furnace / Smoker, validates fuel and input, inserts stacks, and optionally collects completed output.
    - `enchanting`: navigates to a nearby Enchanting Table (`EnchantmentMenu`), supports `mode: "list"` (inspect the 3 enchantment slots/levels/clues) or `mode: "apply"` (`option_index` `0..2`, target item + Lapis Lazuli + XP check).
    - `anvil`: navigates to a nearby Anvil (`AnvilMenu`), supports `mode: "preview"` or `mode: "apply"` (`left_slot`, `right_slot`, optional `rename_text`, XP cost verification, and `SafetyGuard` rare-item check).
  - `POST /action/trade` (`TradeAction`): navigates to a target Villager or Wandering Trader (`entity_id` or nearest villager with matching offers), opens `MerchantMenu`, supports `mode: "list"` (returns indexed `MerchantOffers` with inputs, output, uses/max_uses, out_of_stock) and `mode: "buy"` (`offer_index`, `count`), executing authentic trades with stock/XP updates and `SafetyGuard` rare-item protection.
- **Config, OpenAPI & Automated Tests:**
  - Add `[survival]` section to `AureliaConfig` (`enabled`, `autoCombat`, `eatHungerThreshold`, `retreatHealthRatio`, `combatRadius`, `preferNewFoods`).
  - Update `src/main/resources/openapi/aurelia-openapi.yaml` with `POST /action/equip`, `POST /action/cast_spell`, `POST /action/craft`, `POST /action/trade`, and survival/combat events.
  - Offline JUnit 5 tests for `FoodSelector`, `GearEvaluator`, `SurvivalReflexEvaluator`, `SpellRegistry`, and `BrainBridgeServer` validation/routing for all `m05` routes.

## 3. Out of Scope

- Per-world spatial memory (`GET/POST /memory/world`), Base Chest Map, generic container/slot introspection (`mayPlace`), `StorageProvider`, `GET /storage/search`, and pulling missing craft ingredients from chests/networks (`m06`).
- `CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, `WaystonesAdapter`, `TeleportProvider`, `POST /action/teleport`, and `POST /adapters/call` (`m07`).
- Wave 2 magic adapters (`IronsSpellsAdapter`, `ArsNouveauAdapter`) — Phase 5.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/survival/FoodSelector.java` | create | Pure-Java food scoring engine with Spice of Life uneaten-food priority |
| `src/main/java/dev/aurelia/survival/SurvivalReflexEvaluator.java` | create | Pure-Java priority decision model (lava/drowning/suffocation -> totem/heal -> retreat -> eat) |
| `src/main/java/dev/aurelia/survival/SurvivalReflexController.java` | create | 20 TPS server-side reflex executor, optional SoL reflection reader, and alert emitter |
| `src/main/java/dev/aurelia/combat/GearEvaluator.java` | create | Pure-Java weapon/ranged/armor scorer using real `ItemAttributeModifiers` + modded/Apothic attributes |
| `src/main/java/dev/aurelia/combat/CombatController.java` | create | 20 TPS threat evaluator, melee/bow/shield/dodge combat loop, and real-time `SpellProvider` hook |
| `src/main/java/dev/aurelia/provider/SpellProvider.java` | create | Category provider interface for real-time magic casting, mana, and spell lists |
| `src/main/java/dev/aurelia/provider/SpellRegistry.java` | create | Registry and exception-isolated dispatcher for `SpellProvider` implementations |
| `src/main/java/dev/aurelia/action/EquipAction.java` | create | Executes `POST /action/equip` (explicit item/slot or `GearEvaluator` presets) |
| `src/main/java/dev/aurelia/action/CraftAction.java` | create | Executes `POST /action/craft` across 2x2/3x3 crafting, smelting, Enchanting Table, and Anvil |
| `src/main/java/dev/aurelia/action/TradeAction.java` | create | Executes `POST /action/trade` (`MerchantMenu` offer listing and authentic villager purchases) |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[survival]` configuration section |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Tick `SurvivalReflexController` and `CombatController`, record last death position, and wire new actions |
| `src/main/java/dev/aurelia/player/WorldStateSerializer.java` | edit | Include `last_death` and active survival/combat status fields in `GET /world/state` |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add `m05` `WorldOperations` request/result records and callbacks |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Add `POST /action/equip`, `POST /action/cast_spell`, `POST /action/craft`, and `POST /action/trade` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Wire `m05` `WorldOperations` callbacks |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document `m05` endpoints and survival/combat events |
| `src/test/java/dev/aurelia/survival/FoodSelectorTest.java` | create | JUnit 5 tests for food scoring and Spice of Life uneaten-food prioritization |
| `src/test/java/dev/aurelia/survival/SurvivalReflexEvaluatorTest.java` | create | JUnit 5 tests for reflex priority ordering (hazard, totem/heal, retreat, eat) |
| `src/test/java/dev/aurelia/combat/GearEvaluatorTest.java` | create | JUnit 5 tests for real-attribute weapon DPS, armor scoring, and modded/Apothic bonus attributes |
| `src/test/java/dev/aurelia/provider/SpellRegistryTest.java` | create | JUnit 5 tests for `SpellProvider` priority, isolation, and missing-provider fallback |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add validation and routing tests for `/action/equip`, `/action/cast_spell`, `/action/craft`, and `/action/trade` |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**.
- Contract alignment: implements `POST /action/equip`, `POST /action/cast_spell`, `POST /action/craft`, and `POST /action/trade` from [api-contract.md](../../_shared/api-contract.md) and `SpellProvider` from [adapters.md](../../_shared/adapters.md).
- Station convention: Enchanting Table (`EnchantmentMenu`) and Anvil (`AnvilMenu`) are exposed as `station: "enchanting"` and `station: "anvil"` modes on `POST /action/craft` (alongside `crafting` and `smelting`) so no extra uncontracted REST paths are introduced.
- Server safety: all `m05` classes are strictly server-safe with zero client imports and zero required third-party mods.

## 6. Verification Plan (for `02_deliver`)

1. Run offline unit tests and full build:
   `./gradlew test build`
2. Launch `./gradlew runServer` (Dedicated Server, vanilla):
   - Join Muse (`POST /session/join`) and verify `POST /action/cast_spell` returns clean `no_spell_provider` with zero exceptions.
   - Give Muse multiple foods (e.g., cooked beef + bread + carrot) and reduce hunger -> verify automatic eating consumes a previously uneaten food first and restores hunger.
   - Place Muse in lava / deep water -> verify survival reflex preempts idle/move actions, escapes hazard, and emits `survival_alert`.
   - Give Muse wooden sword vs diamond sword (and modded-attribute / enchanted sword) + armor -> verify `POST /action/equip` (`best_weapon` / `best_armor`) equips optimal gear, and spawning a hostile zombie triggers real-time 20 TPS combat until defeated (plus retreat + totem check at low HP).
   - Test `POST /action/craft` for 2x2 planks, 3x3 Crafting Table pickaxe, Furnace smelting, Enchanting Table (`list` + `apply` with Lapis & XP), and Anvil (`preview` + `apply` repair/rename).
   - Spawn a Villager -> verify `POST /action/trade` (`mode: "list"` and `mode: "buy"`) completes an authentic trade and updates inventory/stock.
3. Validate workspace indexes and links:
   `python -I _tools/index.py _shared milestones && python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
