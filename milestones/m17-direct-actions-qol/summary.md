# Delivery Summary - m17-direct-actions-qol

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Added `POST /action/place` (`PlaceBlockAction` + pure-Java `BlockPlacementSelector`) supporting explicit `pos` or auto-selected nearby spots (`near: "self" | "player"`), inventory/storage auto-equip (`pull_from_storage`, default `true`), entity AABB overlap / fluid / lava / fire / `SafetyGuard` `PLACE` rejection, sidestepping when the companion overlaps `targetPos`, `sneak=true` on interactive support blocks (`BlockEntity` or functional blocks), and post-`useItemOn` block-state change verification (failing with `placement_rejected` instead of false positives).
- Added `POST /action/attack` (`AttackAction` + pure-Java `SafetyGuard.evaluateEntityAttack`) running inside `ActionRunner` (yielding to `SurvivalReflexController` and hostile `CombatController`), supporting explicit `entity_id` or nearest `entity_type` in `"kill"` (default) or `"hit"` mode, hard-denying real players, self, and foreign claims, gating tamed pets, villagers/wandering traders, player-created iron golems, and nametagged mobs behind trust or confirmation, reusing `CombatController.equipBestMelee` (`GearEvaluator`) + `CombatTactics` jump-reach and `>= 0.9f` attack cooldown, and optionally collecting drops post-kill.
- Added synchronous `POST /action/drop` (`DropAction`) enforcing `SafetyGuard.evaluateRareItem`, optionally facing `toward_player` (player name or `"nearest"`), and calling `companion.drop(stack, false, true)` for authentic throw velocity and pickup delay.
- Added tick-based `POST /action/eat` (`EatAction`) reusing `SurvivalReflexController`'s live `FoodSelector` when `item_id` and `inventory_slot` are omitted, failing with `already_full` when `!companion.canEat(food.canAlwaysEat())`, and cleaning up `stopUsingItem()` on cancel, combat pause, or timeout.
- Added portable 3x3 crafting detection to `CraftAction` via pure-Java `PortableCraftingMatcher` (`crafting_on_a_stick:crafting_table`, `craftingpad:craftingpad`, `portablecraftingtable:portable_crafting_table`, etc.), scanning companion inventory and active Curios slots (via `AdapterRegistry`) before searching for placed `Blocks.CRAFTING_TABLE` blocks, and returning `station_source: "portable_item"` + `portable_item_id`.
- Added bounded post-mining `ItemEntity` drop collection (`MineAction.BoundedDropCollector`, shared with `AttackAction`) controlled by optional `collect_drops` (default `true`), scanning within 6.0 blocks of mined/death positions, skipping lava/fire/infinite-pickup-delay items, exiting early when full, and enforcing `<= 60` ticks per drop and `<= 120` ticks total.
- Wired all 4 new endpoints and `collect_drops` across `BridgeState`, `BrainBridgeServer`, `CompanionSessionManager`, `AureliaMod`, `aurelia-openapi.yaml` (now 50 routes), and `_shared/api-contract.md`.

## Files Created or Changed

- `src/main/java/dev/aurelia/action/BlockPlacementSelector.java` — pure-Java placement spot scorer, hitbox/hazard filter, and support-face selector
- `src/main/java/dev/aurelia/action/PortableCraftingMatcher.java` — pure-Java matcher for portable 3x3 crafting items
- `src/main/java/dev/aurelia/action/PlaceBlockAction.java` — 20 TPS `CompanionAction` for `POST /action/place`
- `src/main/java/dev/aurelia/action/AttackAction.java` — 20 TPS `CompanionAction` for `POST /action/attack`
- `src/main/java/dev/aurelia/action/DropAction.java` — synchronous server-thread executor for `POST /action/drop`
- `src/main/java/dev/aurelia/action/EatAction.java` — 20 TPS `CompanionAction` for `POST /action/eat`
- `src/main/java/dev/aurelia/action/CraftAction.java` — portable 3x3 crafting check in inventory and Curios before placed table search
- `src/main/java/dev/aurelia/action/MineAction.java` — added `collect_drops` (default `true`) and package-private `BoundedDropCollector`
- `src/main/java/dev/aurelia/safety/SafetyGuard.java` — added pure-Java `evaluateEntityAttack(...)` and `entityScopeKey(...)`
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added request records, `collectDrops` on `MineActionRequest` (with backwards-compatible 3-arg overload), and `WorldOperations` methods
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — wired `/action/place`, `/action/attack`, `/action/drop`, `/action/eat`, and parsed `collect_drops` on `/action/mine`
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — added `startPlaceAction`, `startAttackAction`, `dropItem`, `startEatAction`, stored `preferNewFoodsSupplier`, and passed `adapterRegistry` to `CraftAction`
- `src/main/java/dev/aurelia/AureliaMod.java` — implemented the 4 new `WorldOperations` delegations to `CompanionSessionManager`
- `src/main/resources/openapi/aurelia-openapi.yaml` — documented the 4 new endpoints/schemas and `collect_drops` on `MineActionRequest`
- `_shared/api-contract.md` — added `POST /action/place`, `POST /action/attack`, `POST /action/drop`, and `POST /action/eat`
- `src/test/java/dev/aurelia/action/BlockPlacementSelectorTest.java` — unit tests for candidate scoring, AABB/hazard/safety rejection, wall support, and explicit faces
- `src/test/java/dev/aurelia/action/PortableCraftingMatcherTest.java` — unit tests for portable crafting item matching and filtering
- `src/test/java/dev/aurelia/safety/SafetyGuardTest.java` — unit tests for `evaluateEntityAttack(...)` rules
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — routing/validation tests for the new endpoints and updated 50-route OpenAPI parity check

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `./gradlew test build` passed (`BUILD SUCCESSFUL in 18s`; `183` tests, `0` failures, `0` errors, `43` suites)
  - `python -I _tools/index.py _shared milestones && python -I _tools/links.py` passed with `0` broken links (see `check.md`)

## Deviations & Follow-Ups

- Deviations from `spec.md`:
  - `src/main/java/dev/aurelia/AureliaMod.java` was also updated because its inner `WorldOperations` implementation delegates to `CompanionSessionManager`.
  - Live `./gradlew runServer` smoke check was not executed in this offline delivery run; unit and HTTP bridge routing tests cover all new logic and OpenAPI parity.
  - Note on `ConfirmationManager.isApproved`: existing behavior matches an explicit approved `confirmation_id` regardless of `scopeKey`, while `scopeKey` filtering applies when `confirmation_id` is omitted. `ConfirmationManager` was kept unchanged as out of scope; `SafetyGuardTest` tests scoped grant isolation with `confirmationId = null`.
- Follow-ups for next milestones:
  - FTB Ultimine adapter and vein/shape mining (`m18`).
  - Optional in-game smoke test covering live placement against chests/furnaces, Crafting Table on a Stick in Curios, and drop collection near lava.
