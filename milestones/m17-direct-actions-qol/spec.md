# Spec - m17-direct-actions-qol

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `POST /action/place` places a block item directly at an explicit `pos` or automatically chooses a valid nearby spot (`near: "self"` or `"player"`), auto-equips from inventory (or storage when `pull_from_storage=true`), steps out of the target hitbox if needed, and verifies the block actually appeared in the world before returning `completed`.
- [ ] `POST /action/attack` engages an explicit `entity_id` or nearest matching `entity_type` (including passive mobs like cows/sheep) in `"kill"` (default) or `"hit"` mode, enforces `SafetyGuard` entity protections (players, foreign claims, tamed pets, villagers, nametagged mobs), and optionally collects drops after a kill.
- [ ] `POST /action/drop` synchronously drops a requested item (`item_id` or `inventory_slot`, with `count` or `drop_all`) gated by `SafetyGuard.evaluateRareItem(...)`, optionally facing a target player before tossing with authentic pickup delay.
- [ ] `POST /action/eat` eats a specified food (`item_id` / `inventory_slot`) or the `FoodSelector`-picked best food on demand, returning `already_full` cleanly when hunger is full and the food is not `alwaysEdible`.
- [ ] `CraftAction` recognizes portable 3x3 crafting items (including `crafting_on_a_stick:crafting_table` in inventory or Curios) and crafts 3x3 recipes without requiring a placed `minecraft:crafting_table`.
- [ ] `MineAction` actively navigates to collect reachable `ItemEntity` drops around mined block positions (bounded by a short timeout and skipping lava/fire hazards), controllable via optional `collect_drops` (default `true`).
- [ ] Pure-Java unit tests cover block-placement candidate scoring, entity-attack safety rules, and portable crafting station matching; `./gradlew test build` passes and `aurelia-openapi.yaml` + `_shared/api-contract.md` are updated in sync.

## 2. In Scope

### 2.1 `POST /action/place` (`PlaceBlockAction` + `BlockPlacementSelector`)
- **Request fields:** `item_id` (required), `pos` (optional `{x, y, z}`), `near` (optional `"self"` | `"player"`, default `"self"` when `pos` omitted), `player_name` (optional), `face` (optional direction hint), `pull_from_storage` (optional boolean, default `true`), `confirmation_id` (optional).
- **Auto-placement (`BlockPlacementSelector`, pure Java):**
  - Searches candidate air/replaceable positions within radius 1–4 around the anchor (`self` or target player), preferring distance 1–2 at eye/foot level.
  - Rejects positions overlapping the companion's or any nearby player's AABB, positions inside fluids/lava/fire, and positions failing `SafetyGuard.evaluateBlock(PLACE, ...)`.
  - Finds a valid adjacent solid support face (preferring `Direction.UP` on solid ground for standard blocks; allowing side faces for wall-attachable items like torches/signs/buttons when no floor support fits).
- **Execution:**
  - Ensures the block item is in `MAIN_HAND` (hotbar -> main inventory swap -> optional `UnifiedStorageService` pull when `pull_from_storage=true`).
  - Navigates within survival reach (`<= 4.5` blocks) and sidesteps if the companion intersects the target block's AABB.
  - Sets `sneak=true` when clicking an interactive support block (`BlockEntity` or functional block) so `useItemOn` places instead of opening a screen.
  - Verifies post-placement that `level.getBlockState(targetPos)` is no longer air/unchanged; otherwise fails with `placement_rejected` instead of a false-positive `completed`.

### 2.2 `POST /action/attack` (`AttackAction` + `SafetyGuard.evaluateEntityAttack`)
- **Request fields:** `entity_id` (optional int), `entity_type` (optional registry ID, e.g. `minecraft:cow`), `radius` (optional double, default `16.0`, clamped `1.0..32.0`), `mode` (optional `"kill"` | `"hit"`, default `"kill"`), `collect_drops` (optional boolean, default `true`), `confirmation_id` (optional). At least one of `entity_id` or `entity_type` is required.
- **Safety rules (pure Java in `SafetyGuard`):**
  - Hard-deny attacking any real `Player` or the companion itself (`protected_player`).
  - Hard-deny entities inside foreign FTB Chunks claims (`foreign_claim`).
  - Require `/aurelia trust` or `confirmation_id` (`protected_entity_requires_confirmation`) for tamed/owned pets, `Villager`/`WanderingTrader`, player-created `IronGolem`, and any entity with a custom nametag.
- **Execution:**
  - Runs as a `CompanionAction` in `ActionRunner` (so `SurvivalReflexController` and hostile `CombatController` still take priority if danger appears).
  - Equips optimal melee weapon via `GearEvaluator`, pursues target via `LocomotionController`, respects `MELEE_REACH` (`3.5`), jump-reach from `CombatTactics`, and attack cooldown (`getAttackStrengthScale(0.5f) >= 0.9f`), calling `companion.attack(target)` + `swing(MAIN_HAND)`.
  - In `"hit"` mode, completes after 1 landed hit; in `"kill"` mode, completes when target dies (and if `collect_drops=true`, briefly collects nearby `ItemEntity` drops at the death position with a bounded timeout).

### 2.3 `POST /action/drop` (`DropAction`, synchronous)
- **Request fields:** `item_id` (optional), `inventory_slot` (optional int), `count` (optional int; omit or `<= 0` drops one full stack), `drop_all` (optional boolean, default `false`, drops all matching stacks of `item_id`), `toward_player` (optional string: player name or `"nearest"`), `confirmation_id` (optional).
- **Execution:**
  - Synchronous one-shot on the server thread (like `EquipAction`), does not occupy `ActionRunner`.
  - Enforces `SafetyGuard.evaluateRareItem(...)` before dropping rare/epic/configured rare items.
  - Optionally faces the requested/nearest player, then calls `companion.drop(splitStack, false, true)` so authentic throw velocity and pickup delay (`40` ticks) prevent immediate re-pickup.

### 2.4 `POST /action/eat` (`EatAction`)
- **Request fields:** `item_id` (optional), `inventory_slot` (optional int). If both omitted, selects best food via `FoodSelector` (respecting `survival.preferNewFoods` / Spice of Life).
- **Execution:**
  - Tick-based `CompanionAction` in `ActionRunner`.
  - Validates item has `DataComponents.FOOD` (`FoodProperties`); if `!companion.canEat(food.canAlwaysEat())`, fails cleanly with `already_full`.
  - Moves food to `MAIN_HAND`, calls `companion.startUsingItem(InteractionHand.MAIN_HAND)`, and tracks consumption until the stack shrinks or hunger rises (with a 60-tick timeout and clean `stopUsingItem()` on cancel).

### 2.5 Portable 3x3 Crafting Station (`CraftAction` + `PortableCraftingMatcher`)
- Pure-Java `PortableCraftingMatcher` checks item IDs for portable 3x3 crafting stations: `crafting_on_a_stick:crafting_table` (and other known portable crafting table IDs such as `craftingpad:craftingpad`, `portablecraftingtable:portable_crafting_table`).
- In `CraftAction.tickCrafting`, when `needsTable` is true, check companion inventory and (if `AdapterRegistry` has Curios access) equipped Curios slots before scanning for a placed `Blocks.CRAFTING_TABLE`.
- If found, skip world station lookup/navigation and craft directly, returning `"station_source": "portable_item"` and `"portable_item_id"`.

### 2.6 Post-Mining Drop Collection (`MineAction`)
- Add optional `collect_drops` boolean to `MineAction` / `POST /action/mine` request (default `true`).
- After breaking the last target block (or when nearby drops fall outside pickup range), scan `ItemEntity` within 6.0 blocks of mined positions, ignoring items inside lava/fire or with infinite pickup delay.
- Navigate toward reachable drops with a bounded timeout (`<= 60` ticks per drop, `<= 120` ticks total) and exit early when all drops are collected or the inventory is full.

## 3. Out of Scope

- FTB Ultimine adapter and vein/shape mining (`m18`).
- Automatic placement of multi-block structures or redstone circuits (handled by `/build/*`).
- Throwing/dropping items directly from remote storage networks (caller can transfer or pull first).

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/action/BlockPlacementSelector.java` | create | Pure-Java candidate spot and support-face scorer for direct block placement |
| `src/main/java/dev/aurelia/action/PlaceBlockAction.java` | create | 20 TPS `CompanionAction` implementing `POST /action/place` |
| `src/main/java/dev/aurelia/action/AttackAction.java` | create | 20 TPS `CompanionAction` implementing `POST /action/attack` (passive/explicit entity combat + drop pickup) |
| `src/main/java/dev/aurelia/action/DropAction.java` | create | Synchronous one-shot executor for `POST /action/drop` |
| `src/main/java/dev/aurelia/action/EatAction.java` | create | 20 TPS `CompanionAction` implementing `POST /action/eat` |
| `src/main/java/dev/aurelia/action/PortableCraftingMatcher.java` | create | Pure-Java matcher for portable 3x3 crafting items (Crafting Table on a Stick, etc.) |
| `src/main/java/dev/aurelia/action/CraftAction.java` | edit | Check portable 3x3 crafting items in inventory and Curios before requiring a placed table |
| `src/main/java/dev/aurelia/action/MineAction.java` | edit | Add bounded post-mining `ItemEntity` drop collection (`collect_drops`, default `true`) |
| `src/main/java/dev/aurelia/safety/SafetyGuard.java` | edit | Add pure-Java `evaluateEntityAttack(...)` for player/claim/pet/villager/nametag protection |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add request records and `WorldOperations` methods for `place`, `attack`, `drop`, `eat` (and `collectDrops` on `MineActionRequest` if applicable) |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Wire `POST /action/place`, `POST /action/attack`, `POST /action/drop`, `POST /action/eat` routes and parse `collect_drops` on `/action/mine` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Implement `startPlaceAction`, `startAttackAction`, `dropItem`, `startEatAction`, pass `AdapterRegistry` to `CraftAction` for Curios portable-table check |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document the 4 new `/action/*` endpoints and `collect_drops` on `/action/mine` |
| `_shared/api-contract.md` | edit | Add `POST /action/place`, `POST /action/attack`, `POST /action/drop`, `POST /action/eat` to the Vanilla Actions group |
| `src/test/java/dev/aurelia/action/BlockPlacementSelectorTest.java` | create | Unit tests for spot scoring, hitbox clearance, support face selection, and hazard rejection |
| `src/test/java/dev/aurelia/action/PortableCraftingMatcherTest.java` | create | Unit tests for Crafting Table on a Stick and non-portable item filtering |
| `src/test/java/dev/aurelia/safety/SafetyGuardTest.java` | edit | Unit tests for `evaluateEntityAttack(...)` rules (players, claims, pets, villagers, nametags, passive mobs) |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Endpoint routing/validation tests for `/action/place`, `/action/attack`, `/action/drop`, `/action/eat` |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none** (`_shared/decisions.md` unchanged; all new endpoints follow the existing `BrainBridgeServer` -> `BridgeState.WorldOperations` -> `server.execute(...)` -> `ActionRunner` / synchronous action pattern).
- `_shared/api-contract.md` & `aurelia-openapi.yaml`: adds 4 new endpoints under Vanilla Actions (`POST /action/place`, `POST /action/attack`, `POST /action/drop`, `POST /action/eat`) and optional `collect_drops` (default `true`) on `POST /action/mine`.

## 6. Verification Plan (for `02_deliver`)

1. `./gradlew test build` (all existing + new unit tests pass and JAR builds cleanly).
2. `python -I _tools/index.py _shared milestones && python -I _tools/links.py` (no broken links, indexes up to date).
3. Optional smoke check on `./gradlew runServer` (if running live): verify `/openapi.yaml` serves the 4 new routes and `/action/place`, `/action/attack`, `/action/drop`, `/action/eat` respond as specified.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.
