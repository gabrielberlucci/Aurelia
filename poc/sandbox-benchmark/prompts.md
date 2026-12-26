# Lua vs JavaScript Skill Sandbox Benchmark

Purpose: decide the Phase 4 skill sandbox runtime language (**Lua** vs **JavaScript**) before building the JVM 21 engine in Aurelia.

Run all 3 skill prompts with **Muse** (`muse.ai`) in **both** Lua and JavaScript against the shared Host API below. Score each result objectively and record findings in [../results.md](../results.md).

## 1. Shared Host API Contract

Assume a global `host` object (JS) or `host` table (Lua) is injected into the sandbox with the following synchronous/yielding calls. Do not invent undocumented methods.

| Call | Parameters | Returns |
|---|---|---|
| `host.log(level, msg)` | `level`: `"info" \| "warn" \| "error"`, `msg`: string | `nil` / `undefined` |
| `host.chat(msg)` | `msg`: string | `nil` / `undefined` |
| `host.inventory_count(item_id)` | `item_id`: string (e.g. `"minecraft:iron_ore"`) | `integer` |
| `host.find_blocks(block_id, radius)` | `block_id`: string, `radius`: integer | list of `{ x, y, z, id }` |
| `host.move_to(x, y, z)` | coordinates | `{ ok: bool, error?: string }` |
| `host.container_inspect(x, y, z)` | block coordinates | `{ ok: bool, slots: [{ index, item_id, count, max_stack, may_place: [tag_or_id...] }], error?: string }` |
| `host.container_transfer(from_pos, to_pos, slot_filter, max_count)` | positions (`"inventory"` or `{ x, y, z }`), filter `{ item_id?: string, slot_index?: integer }`, max integer | `{ ok: bool, moved: integer, error?: string }` |
| `host.craft(item_id, count)` | item ID, integer count | `{ ok: bool, crafted: integer, missing?: [{ item_id, need, have }], error?: string }` |
| `host.sleep_ticks(ticks)` | integer (`>= 1`) | `nil` / `undefined` |
| `host.state_get(key)` | string key (persistent per world) | value or `nil` / `null` |
| `host.state_set(key, value)` | string key, JSON-serializable value | `nil` / `undefined` |
| `host.abort(reason)` | string | terminates skill immediately with structured error |

### Runtime Rules for All Skills

- Export a single entry point: `run(params)` (return `{ ok = true/false, summary = ..., error = ... }` in Lua or `{ ok: true/false, summary, error }` in JS).
- Validate inputs and handle `ok == false` results from every `host.*` call without crashing.
- Never loop forever: bound every retry/poll loop with an explicit maximum iteration count.
- Keep scripts self-contained with zero external imports/requires.

---

## 2. Benchmark Skill Prompts

Run each prompt twice with Muse: once replacing `<LANGUAGE>` with `Lua` (Lua 5.2/5.3 compatible, no external libraries) and once replacing `<LANGUAGE>` with `JavaScript` (ES6/ES2020 compatible, no Node/browser APIs).

### Skill 1 — Smelt / Gather Loop

```text
Write a self-contained <LANGUAGE> skill for Aurelia (Minecraft 1.21.1 companion mod) using ONLY the provided `host` API.

Entry point: `run(params)` where `params` contains `{ ore_id, fuel_id, target_count, chest_pos, furnace_pos }`.

Behavior:
1. Check how many smelted items or raw ores are in inventory (`host.inventory_count`).
2. Move to `chest_pos`, pull up to `target_count` of `ore_id` and enough `fuel_id` (assume 1 fuel per 8 ores, rounded up) if missing from inventory.
3. Move to `furnace_pos`, inspect the furnace slots (`host.container_inspect`), insert ore into input slot (0) and fuel into fuel slot (1).
4. Poll in a bounded loop (max 30 iterations, sleeping 20 ticks per iteration) and collect finished output from slot (2) back into inventory.
5. Return `{ ok, summary, moved_out }` and report progress or errors via `host.chat` / `host.log`.
```

### Skill 2 — Container Upgrade via Introspection

```text
Write a self-contained <LANGUAGE> skill for Aurelia (Minecraft 1.21.1 companion mod) using ONLY the provided `host` API.

Entry point: `run(params)` where `params` contains `{ target_pos, upgrade_item_id }`.

Behavior:
1. Move to `target_pos` and inspect the container with `host.container_inspect`.
2. Discover the first empty or compatible slot whose `may_place` allows `upgrade_item_id` (exact match or `"*"`).
3. If no compatible slot exists, log a clear error and return `{ ok: false, error: "no_compatible_slot" }`.
4. Check if `upgrade_item_id` is in inventory; if missing, try crafting 1 via `host.craft`. If still missing items, notify via `host.chat` listing what is missing and return `{ ok: false, error: "missing_ingredients", missing }`.
5. Transfer 1 `upgrade_item_id` from `"inventory"` into the discovered `slot_index` at `target_pos`.
6. Re-inspect to verify the upgrade landed and return `{ ok: true, slot_index, summary }`.
```

### Skill 3 — Stateful Spatial Task (Bounded Chest Sorter)

```text
Write a self-contained <LANGUAGE> skill for Aurelia (Minecraft 1.21.1 companion mod) using ONLY the provided `host` API.

Entry point: `run(params)` where `params` contains `{ source_pos, category_chests, max_moves_per_run }` (where `category_chests` is a map of `item_id -> { x, y, z }`).

Behavior:
1. Load resume cursor `{ last_slot_index }` from `host.state_get("sorter_cursor")`.
2. Move to `source_pos` and inspect slots starting after `last_slot_index` (wrapping safely if needed).
3. For each occupied slot whose `item_id` exists in `category_chests`, move items to the matching destination chest, respecting `max_moves_per_run`.
4. Persist the updated cursor with `host.state_set("sorter_cursor", ...)` after each move so a crash/restart resumes cleanly.
5. Handle partial moves or failed transfers without corrupting cursor state, and return `{ ok, moved_total, cursor, errors }`.
```

---

## 3. Scoring Rubric

Score each criterion from **0 to 5** (higher is better) for both **Lua** and **JavaScript**.

| Criterion | Weight | Lua (0–5) | JS (0–5) | Notes |
|---|---:|---:|---:|---|
| **First-shot syntax & API accuracy** (runs with zero/minimal edits, no invented APIs) | 3x | | | Watch 1-based vs 0-based indexing bugs in Lua! |
| **Error handling & loop bounds** (checks `ok`, bounded retries, clean return shape) | 2x | | | |
| **Static validation & `step-trace` friendliness** (easy AST/line-number mapping on errors) | 2x | | | |
| **JVM 21 sandbox isolation & cycle-budget feasibility** (CPU instruction limit, memory cap, no escape to Java reflection) | 3x | | | Compare LuaJ/Cobalt vs GraalJS/Rhino |
| **Modder/Muse ecosystem familiarity** (community readability for open-source contributors) | 1x | | | |
| **Weighted Total** | /55 | | | |

### JVM 21 Runtime Notes to Verify When Scoring

- **Lua options on Java 21:** `LuaJ` (unmaintained upstream, needs careful `debug.sethook` instruction-count limiting and stripping `os`/`io`/`luajava`) or `Cobalt` (CC:Tweaked's maintained Lua 5.2 fork with strong coroutine/yield support for tick-sliced execution).
- **JS options on Java 21:** `GraalJS` (modern ES2022+, strong sandbox options via `HostAccess`/`SandboxPolicy`, heavier artifact size/memory footprint inside a 925-mod pack) or `Rhino` (lightweight, ES6 subset, mature instruction-count callback `observeInstructionCount`).
