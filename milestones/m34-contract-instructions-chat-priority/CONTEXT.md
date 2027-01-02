---
type: milestone
title: "m34: Lean Server Instructions, Chat-Priority Polling & Non-Blocking Chat"
phase: "5"
description: "Add concise server_instructions to OpenAPI and join/health responses, raise /events/wait timeout to 0-90s (default 55s) with chat-priority delivery and default telemetry suppression, and remove social action pauses so Muse chats without interrupting movement or active actions"
status: done
---

# m34-contract-instructions-chat-priority - Lean contract instructions, chat-priority events, and non-blocking chat

## Goal

Reduce Muse context bloat and round-trip latency while making in-game conversation feel natural: deliver a concise operational brief (`server_instructions`) at connector/session entry, raise `/events/wait` long-polling timeouts (`0..90s`, default `55s`), prioritize `player_chat` over routine telemetry with a non-blocking `mode=chat` check, and allow Muse to keep moving, following, or executing actions uninterrupted while chatting.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/conventions.md`

## Out of Scope

- Adding `unread_chat_count` or chat piggybacking onto unrelated endpoints (`GET /world/state`, `/action/*`)
- Changing survival reflex or combat preemption rules in `ActionRunner`
- Redesigning `ErrorHintPolicy` hints outside newly added query-parameter validation codes
- Modifying client-side HUD rendering beyond preserving existing brain-activity/chat status pulses

## Next Step

Completed - owner signed off on 2027-01-02. Delivery summary: [summary.md](summary.md); verification record: [check.md](check.md).
