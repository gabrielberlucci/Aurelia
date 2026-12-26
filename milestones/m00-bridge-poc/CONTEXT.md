---
type: milestone
title: "m00: Muse Bridge & Skill Sandbox PoC"
phase: "0"
description: Validate Tailscale Funnel + Muse Custom Connector latency/long-polling and Lua vs JS skill sandbox
status: done
---

# m00-bridge-poc - validate Muse bridge and sandbox language

## Goal

Run Phase 0 Proof of Concept before writing NeoForge mod code:

1. Spin up a minimal HTTP mock behind Tailscale Funnel connected to the real Muse Custom Connector (`muse.ai`) to validate latency, `GET /events/wait` long-polling, API key auth, and Sentinel approval.
2. Benchmark Muse authoring 2–3 representative skills in **Lua vs JS** to lock in the sandbox runtime language for Phase 4.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- NeoForge 1.21.1 Gradle project setup and Minecraft JVM code (starts in Phase 1 / `m01`)
- Implementing real in-game subsystems or Mod Adapters

## Next Step

Run [01_spec](../../stages/01_spec/CONTEXT.md) to draft `spec.md` for owner light check.
