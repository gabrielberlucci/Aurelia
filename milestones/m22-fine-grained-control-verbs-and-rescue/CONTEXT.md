---
type: milestone
title: "m22: Fine-Grained Control Verbs, Configurable Respawn & Explicit Rescue"
phase: "5"
description: "Add /action/look, /action/use_item, free hotbar selection, /action/sleep, /action/respawn (with configurable autoRespawn), /action/rescue (with stuck/combat/cooldown safeguards), and /action/input motor pulses"
status: done
---

# m22-fine-grained-control-verbs-and-rescue - fine-grained companion control and safe rescue

## Goal

Give Muse direct, composable low-level verbs for real gameplay and modded interactions:
- `POST /action/look` (face coordinates, block, entity, or explicit yaw/pitch).
- `POST /action/use_item` (instant use or timed hold-and-release for shields, bows, crossbows, potions, tridents, and modded items).
- Free hotbar slot selection (`0..8`, including empty slots) via `/action/hotbar` or enhanced `/action/equip`.
- `POST /action/sleep` (navigate to a bed, sleep, and report clear failure reasons like daytime or nearby monsters).
- `POST /action/respawn` strictly for when Muse is dead/awaiting respawn, paired with a configurable `autoRespawn` setting so the owner/Muse can inspect the death event and coordinates before respawning.
- `POST /action/rescue` as a dedicated return-to-spawn/bed action (never disguised as respawn), guarded by explicit stuck/owner-request checks, combat-escape prevention, a cooldown, and an explicit `companion_rescued` event.
- `POST /action/input` for bounded motor pulses (jump, sneak/crouch, sprint — including modded blocks such as Elevators and Travel Anchors).

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Codebase map: `../../map/objects/companion/synthetic-player-and-net.md`
- Codebase map: `../../map/objects/engine/action-runner-and-actions.md`
- Codebase map: `../../map/objects/core/brain-bridge-server.md`

## Out of Scope

- Action observability & transfer safety (`m19`), real-world pathfinding (`m20`), and container inspect/drop fixes (`m21`).

## Next Step

Run [01_spec](../../stages/01_spec/CONTEXT.md) to draft `spec.md` for owner light check after `m21` is delivered.
