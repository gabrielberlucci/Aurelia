---
type: reference
title: REST & OpenAPI Contract
description: Endpoint surface for the Muse <-> Minecraft BrainBridge over Tailscale Serve (or Funnel)
status: active
---

# REST & OpenAPI Contract - Muse ↔ Minecraft bridge surface

HTTP server embedded in the mod listening on `127.0.0.1:<port>`, exposed at a fixed HTTPS URL via **Tailscale Serve** (tailnet-only, or **Tailscale Funnel** if reaching from outside the tailnet) and authenticated with `X-Muse-Api-Key`. All world mutations dispatch onto `server.execute(...)` via `CompletableFuture`.

See [decisions.md](decisions.md) for bridge constraints and [subsystems-core.md](subsystems-core.md) for event loop and autonomy rules.

## Endpoint Groups

* **Session & Identity:**
  * `POST /session/join`
  * `POST /session/leave`
  * `PATCH /identity` (username, PNG/URL/Mojang skin, `slim`/`classic`)
  * `PATCH /autonomy`
* **Events & Chat:**
  * `GET /events/wait` (long-polling, 20–25s timeout; includes `opportunity_snapshot` when idle in `partner` mode)
  * `POST /chat/send`
  * `POST /safety/request_confirmation`
* **Perception & Vision:**
  * `GET /world/state`
  * `POST /world/scan`
  * `POST /vision/capture_player_view`
* **Storage & Containers:**
  * `GET /storage/search` (unified search: inventory + backpack + network + base chest map)
  * `POST /container/inspect` (returns slots + `mayPlace`/UpgradeSlots)
  * `POST /container/transfer`
* **Vanilla Actions, Magic & Locomotion:**
  * `POST /action/move`
  * `POST /action/follow`
  * `POST /action/board_vehicle`
  * `POST /action/teleport` (via `TeleportProvider`)
  * `POST /action/mine`
  * `POST /action/place`
  * `POST /action/attack`
  * `POST /action/drop`
  * `POST /action/eat`
  * `POST /action/craft`
  * `POST /action/equip`
  * `POST /action/interact`
  * `POST /action/trade`
  * `POST /action/cast_spell`
  * `POST /action/stop`
* **Knowledge & Quests:**
  * `GET /knowledge/recipes/search`
  * `POST /knowledge/recipes/tree`
  * `GET /knowledge/books/search`
  * `GET /knowledge/blocks/palette`
  * `GET /quests/chapters`
  * `GET /quests/progress`
  * `POST /quests/claim`
* **Building & Schematics:**
  * `POST /build/blueprint/create`
  * `POST /build/schematic/upload`
  * `GET /build/schematic/list`
  * `POST /build/bom`
  * `POST /build/preview`
  * `POST /build/execute`
  * `GET /build/checkpoint`
* **Skills & Memory:**
  * `POST /skills/save`
  * `POST /skills/run`
  * `GET /skills/list`
  * `GET/POST /memory/world`
* **Mod Adapters & Providers:**
  * `GET /adapters/list`
  * `POST /adapters/call`
