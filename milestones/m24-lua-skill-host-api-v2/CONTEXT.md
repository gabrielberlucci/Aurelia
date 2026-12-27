---
type: milestone
title: "m24: Lua Skill Host API v2 (World Actions, Block Inspection, Recipes & Blueprints)"
phase: "5"
description: Expand the Cobalt Lua skill sandbox from Host API v1 to v2 with inspect_block, place_block, mine_block, interact_block (with hit_offset/sneak), use_item, drop_item, select_slot, click_menu_button, knowledge_recipe, and safety-gated build_blueprint
status: done
---

# m24-lua-skill-host-api-v2 - full modded gameplay autonomy inside reusable Lua skills

## Goal

Bring the sandboxed Cobalt Lua 5.2 skill runtime (`m10`) up to parity with Aurelia's world-action, block-inspection, recipe-lookup, and blueprint subsystems (`m11`, `m17`, `m22`, `m23`) so Muse can author reusable global Lua skills that construct multiblocks, lay and wrench cables, operate modded machines, and craft/automate across modpacks without needing bespoke Java adapters.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-advanced.md`, `../../_shared/api-contract.md`
- Predecessor milestone: `../m23-block-inspection-subhit-menu-builder/CONTEXT.md`

## Planned Scope Highlights (for `01_spec`)

- Expand `LuaStaticValidator.ALLOWED_HOST_METHODS`, `SkillHostBridge`, `LuaSandboxEngine`, and `MinecraftSkillHostBridge` with Host API v2 methods:
  - `host.inspect_block(x, y, z, opts?)` (delegating to `BlockInspector` from `m23`, default `include_nbt = false`)
  - `host.place_block(opts)` (delegating to `PlaceAction` through `SafetyGuard`)
  - `host.mine_block(targets, opts?)` (delegating to `MineAction` through `SafetyGuard`)
  - `host.interact_block(opts)` (supporting `x/y/z`, `face`, `sneak`, `hand`, `hit_offset`, delegating to `InteractAction`)
  - `host.use_item(opts?)`, `host.drop_item(opts)`, `host.select_slot(slot)` (free hotbar `0..8`)
  - `host.click_menu_button(x, y, z, button_id)` (delegating to `ContainerInspector.clickMenuButton`)
  - `host.knowledge_recipe(item_id)` (read-only lookup against `ModpackKnowledgeService` cache)
  - `host.build_blueprint(opts)` with safety threshold: small blueprints (`<= 64` blocks, e.g., multiblocks) execute directly when `SafetyGuard` allows; larger blueprints require `/aurelia trust` or Ghost Preview confirmation (`confirmation_required`).
- Preserve full 100% backwards compatibility with all existing Host API v1 skills and tick-slicing/instruction-budget guarantees.

## Out of Scope

- Dynamic runtime Java reflection / human-approved `BlockEntity` method invocation (deferred to a future opt-in milestone).
- Removing Cobalt sandbox restrictions (`os`, `io`, `luajava`, etc. remain permanently blocked).

## Next Step

Wait until `m23-block-inspection-subhit-menu-builder` is delivered, then run [01_spec](../../stages/01_spec/CONTEXT.md) to draft `spec.md`.
