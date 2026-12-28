---
type: milestone
title: "m26: Dynamic Mod API Bridge (Governed Reflection, First-Time Approval & Lua Bindings)"
phase: "5"
description: Add governed mod-only BlockEntity/controller method discovery and invocation (POST /world/inspect_block_api, POST /world/invoke_block_api, GET /mod_api/approvals), clickable first-time chat approval persisted in approved_mod_methods.json, safe read-only getters, auto block-sync, /aurelia modapi commands, and Lua host.inspect_block_api / host.invoke_block_api bindings
status: done
---

# m26-dynamic-mod-api-bridge - governed runtime mod API discovery and execution without per-mod Java adapters

## Goal

Enable Muse (via HTTP and Lua skills) to operate proprietary modded machine controls that live behind client-only GUI packets (such as Extreme Reactors Controller On/Off and Control Rod %, Access Port Inlet/Outlet, Thermal/Industrial Foregoing Side Config, and similar modded `BlockEntity`/controller methods) without writing bespoke Java adapters — protected by hardcoded RCE package/type blocklists, value-only parameters, `SafetyGuard`, cheat-setter warnings, and persistent first-time human approval.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`, `../../_shared/subsystems-advanced.md`, `../../_shared/api-contract.md`
- Predecessor milestones: `../m23-block-inspection-subhit-menu-builder/CONTEXT.md`, `../m24-lua-skill-host-api-v2/CONTEXT.md`

## Out of Scope

- Arbitrary Java/Groovy code compilation, `Class.forName`, static method invocation, or constructors.
- Invoking methods on JDK (`java.*`/`sun.*`), vanilla (`net.minecraft.*`), NeoForge (`net.neoforged.*`), or Aurelia (`dev.aurelia.*`) classes.
- Passing complex non-value mod structs as method arguments (only primitives, `String`, `Enum`, `Direction`, `BlockPos`, `ResourceLocation`).
- Client-side OpenGL `Screen` clicking or raw `BlockEntity` NBT mutation.

## Next Step

Owner light check on [spec.md](spec.md) before starting [02_deliver](../../stages/02_deliver/CONTEXT.md).
