---
type: milestone
title: "m14: Player Framebuffer Vision & Open-Source v1.0 Polish"
phase: "5"
description: Add POST /vision/capture_player_view with optional client framebuffer capture, HUD indicator/hotkey, open-source contributor docs, and OpenAPI 1.0.0
status: planned
---

# m14-player-vision-and-oss-polish - client framebuffer vision and open-source v1.0 polish

## Goal

Finish **Phase 5** and prepare Aurelia for open-source v1.0 release by implementing `POST /vision/capture_player_view` (optional client framebuffer capture over NeoForge custom payload with subtle HUD indicator, optional manual hotkey, downscaling/JPEG or PNG encoding, privacy config toggle, and clean dedicated-server degradation), publishing contributor and user documentation (`README.md`, `CONTRIBUTING.md`, `LICENSE`), finalizing OpenAPI `1.0.0`, and verifying full codebase map and link integrity.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- Wave 2 mod adapters (`m12`, `m13`)
- Continuous video streaming or server-side off-screen rendering (captures are strictly on-demand single frames from the client framebuffer)

## Next Step

Run [01_spec](../../stages/01_spec/CONTEXT.md) to draft `spec.md` for owner light check after `m13` is complete.
