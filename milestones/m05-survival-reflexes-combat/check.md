pass

# Verification Check - m05-survival-reflexes-combat

## Automated Offline Tests & Build

Command:

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot"
.\gradlew.bat test build --console=plain
```

Result: `BUILD SUCCESSFUL in 13s`

JUnit 5 summary (`build/test-results/test/TEST-*.xml`):

- `dev.aurelia.adapter.AdapterRegistryTest`: 3 passed, 0 failed, 0 errors
- `dev.aurelia.bridge.BrainBridgeServerTest`: 13 passed, 0 failed, 0 errors
- `dev.aurelia.bridge.EventQueueTest`: 4 passed, 0 failed, 0 errors
- `dev.aurelia.combat.GearEvaluatorTest`: 4 passed, 0 failed, 0 errors
- `dev.aurelia.locomotion.AStarPathfinderTest`: 6 passed, 0 failed, 0 errors
- `dev.aurelia.player.IdentityStoreTest`: 4 passed, 0 failed, 0 errors
- `dev.aurelia.player.IdentityValidationTest`: 5 passed, 0 failed, 0 errors
- `dev.aurelia.player.WorldStateSerializerTest`: 5 passed, 0 failed, 0 errors
- `dev.aurelia.provider.FlightHierarchyTest`: 2 passed, 0 failed, 0 errors
- `dev.aurelia.provider.SpellRegistryTest`: 2 passed, 0 failed, 0 errors
- `dev.aurelia.safety.SafetyGuardTest`: 4 passed, 0 failed, 0 errors
- `dev.aurelia.survival.FoodSelectorTest`: 4 passed, 0 failed, 0 errors
- `dev.aurelia.survival.SurvivalReflexEvaluatorTest`: 4 passed, 0 failed, 0 errors
- **Total:** `60` tests, `0` failures, `0` errors

## Server-Safety & Zero Hard-Dependency Check

- Scanned all new `m05` classes (`survival/*`, `combat/*`, `provider/Spell*`, `action/EquipAction.java`, `action/CraftAction.java`, `action/TradeAction.java`) for `net.minecraft.client` / `dev.aurelia.client` imports: **0 matches**.
- Zero third-party runtime dependencies added; Spice of Life lookup in `SurvivalReflexController` is `ModList`- and reflection-guarded and falls back cleanly to `FoodSelector`'s internal tracker.
- `run/logs/latest.log` scan for `ERROR|Exception|FATAL|WARN.*aurelia`: **0 matches**.

## Live Dedicated Server Smoke Tests (`./gradlew runServer`, vanilla 1.21.1 / NeoForge 21.1.268)

Server booted cleanly in `1.831s` with `BrainBridge` on `http://127.0.0.1:8765`. Local RCON (`127.0.0.1:25575`) was enabled temporarily for deterministic arena setup and restored to `enable-rcon=false` afterward.

- **`POST /session/join` & `POST /action/cast_spell`:**
  - `POST /action/cast_spell` (`{"spell_id":"firebolt"}`) -> HTTP `200` `{"ok":false,"code":"no_spell_provider","provider_id":null,"spell_id":"firebolt"}`.
  - `POST /action/cast_spell` (`{"mode":"list"}`) -> HTTP `200` `{"ok":false,"mode":"list","code":"no_spell_provider","providers":[],"spells":[]}`.
  - `[survival]` config section auto-written to `run/config/aurelia-common.toml`.
- **Auto-eat with Spice of Life variety (`FoodSelector`):**
  - Inventory: `cooked_beef` (4), `bread` (4), `carrot` (4).
  - First eat: `survival_ate` consumed `minecraft:cooked_beef` (`was_new_food: true`, `nutrition: 8`, `food_level: 19`, `saturation: 11.8`, `eaten_unique_count: 1`).
  - Second eat: `survival_ate` consumed `minecraft:bread` (`was_new_food: true`, `nutrition: 5`, `food_level: 16`, `saturation: 6.0`, `eaten_unique_count: 2`), confirming uneaten-food prioritization.
- **Hazard Escape & Preemption (lava + deep water):**
  - Lava: started `POST /action/move` to `(18, 120, 0)`, placed Muse in lava at `(5.5, 119.2, 0.5)`. Emitted `action_cancelled` (`reason: "preempted_by_survival:in_lava"`) and `survival_alert` (`hazard: "lava"`, `reason: "in_lava"`). Muse escaped onto dry stone (`in_lava: false`, `position: {x: 2.43, y: 120.0, z: 0.5}`).
  - Deep water: emitted `survival_alert` (`hazard: "drowning"`, `air_supply: 90`, `max_air_supply: 300`). After uncapping the surface, Muse swam up to `y: 123.84` and recovered `air_supply: 209`.
- **Attribute Equip, 20 TPS Combat & Low-HP Totem/Retreat:**
  - `POST /action/equip` `best_weapon` selected `minecraft:diamond_sword` (`score: 11.45`) over `wooden_sword`; `best_armor` selected `minecraft:diamond_chestplate` (`score: 38.0`) over `iron_chestplate`.
  - Summoned `minecraft:zombie` at `(4, 120, 0)` -> `combat_engaged` -> defeated in `45` ticks (`combat_resolved`, `reason: "threats_cleared"`), unlocking `[Monster Hunter]`.
  - Low-HP test (`5.0 / 20.0` HP with `totem_of_undying` + zombie at `(5, 120, 0)`): equipped `minecraft:totem_of_undying` into `off_hand` and emitted `survival_retreat` (`reason: "low_hp_retreat"`).
- **`POST /action/craft` across all 4 stations:**
  - `crafting` (2x2): `minecraft:oak_planks` -> `output_count: 4`, `used_crafting_table: false`.
  - `crafting` (3x3): `minecraft:stone_pickaxe` at Crafting Table `(2, 120, 0)` -> `output_count: 1`, `used_crafting_table: true`.
  - `smelting`: Furnace at `(2, 120, 0)` loaded `raw_iron` + `coal`, waited `201` ticks, `collected_count: 1`, `timed_out: false`.
  - `enchanting`: `list` returned 3 authentic `EnchantmentMenu` slots (slot 0 `minecraft:unbreaking` lvl 1, cost 1 lvl / 1 lapis; slot 1 empty; slot 2 `minecraft:sharpness` lvl 1, cost 8 lvl / 3 lapis); `apply` slot 0 enchanted `diamond_sword` with `minecraft:unbreaking: 1`, XP `30 -> 29`, lapis `8 -> 7`.
  - `anvil`: `preview` returned `valid: true`, `xp_cost: 3`, `repair_item_count_cost: 2`, `damage: 100 -> 0`, `display_name: "MuseBlade"`; `apply` completed authentically with XP `10 -> 7`.
- **`POST /action/trade` (`MerchantMenu`):**
  - `list` returned Farmer offer (`1 emerald -> 6 bread`, `uses: 0/12`, `affordable: true`).
  - `buy` (`offer_index: 0, count: 2`) executed 2 trades (`total_received: 12`, `offer_uses: 2/12`, `out_of_stock: false`), unlocking `[What a Deal!]`.
- **Death Coordinate Capture (`LivingDeathEvent`):**
  - Killed Muse at `(3.5, 120.0, -3.5)` -> emitted `companion_died`, respawned cleanly at `(9.5, 120.0, 10.5)`, and exposed `companion.last_death`:
    `{"dimension":"minecraft:overworld","x":3.5,"y":120.0,"z":-3.5,"cause":"genericKill","timestamp":"2026-12-26T19:41:25.295219100Z"}`.

## Workspace Index & Link Validation

Command:

```powershell
python -I _tools/index.py _shared milestones && python -I _tools/links.py
```

Result:

```text
wrote _shared/_index.md: 7 notes
wrote milestones/_index.md: 8 notes
46 files, 150 links and inputs checked, 0 broken
```
