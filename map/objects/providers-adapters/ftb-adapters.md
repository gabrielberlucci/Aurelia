---
type: object
title: FTB Adapters (Teams, Chunks, and Quests)
description: Automatic FTB Teams party sync, FTB Chunks claim protection, and FTB Quests progression/claim provider
cluster: providers-adapters
universe: live
status: verified
verified: 2026-12-26 (m09-quests-apotheosis-autonomy)
entity: src/main/java/dev/aurelia/adapter/ftb/FtbTeamsAdapter.java
---

# FTB Adapters (Teams and Chunks)

Optional Wave 1 FTB integrations: `FtbTeamsAdapter` (automatic party creation/invite/join with the host player), `FtbChunksAdapter` (`ChunkClaimProvider` feeding `SafetyGuard`), and `FtbQuestsAdapter` (`QuestAccessProvider` powering `/quests/*` and `OpportunitySnapshot`).

## Why this shape

Pairing `FtbTeamsAdapter` with `FtbChunksAdapter` lets Muse automatically share claimed chunks and team quests with the host player while strictly hard-denying edits/interactions inside foreign teams' claims via `FTBChunksAPI`.

## Shape

- `FtbTeamsAdapter` (`modId = "ftbteams"`): reacts to `onCompanionJoin` and `onRealPlayerJoin`, ensuring the host/nearest real player has a `PartyTeam` and joining Muse's fixed UUID into it (`FtbTeamsAdapter.java:26-65`).
- `FtbChunksAdapter` (`modId = "ftbchunks"`): implements `MuseModAdapter.ChunkClaimProvider`, checking `ClaimedChunkManager.shouldPreventInteraction` for `Protection.INTERACT_BLOCK` vs `Protection.EDIT_BLOCK` and returning `SafetyGuard.ClaimDecision` (`FtbChunksAdapter.java:23-79`).
- `FtbQuestsAdapter` (`modId = "ftbquests"`): implements `MuseModAdapter.QuestAccessProvider` and RPC (`list_chapters`, `get_progress`, `claim_reward`) over `ServerQuestFile.INSTANCE` and `TeamData`, using server-safe `Quest.getRawSubtitle()` and `Quest.getRawDescription()` (avoiding client-only `getSubtitle()` / `getDescription()` stripped on dedicated servers).

Citations: `src/main/java/dev/aurelia/adapter/ftb/FtbTeamsAdapter.java:26-65`, `src/main/java/dev/aurelia/adapter/ftb/FtbChunksAdapter.java:23-79`

## Connected to

- **owns:** FTB Teams party sync logic, FTB Chunks permission bridge
- **owned-by:** [AdapterRegistry](adapter-registry.md) (loaded reflectively only when `ftbteams` / `ftbchunks` are present)
- **joins:** [SafetyGuard](../engine/safety-guard.md) (consumes `ChunkClaimProvider`), [CompanionSessionManager](../companion/session-manager.md) (fires join hooks)
- **looks-like-but-is-not:** `ApotheosisAdapter` (`dev.aurelia.adapter.apotheosis.ApotheosisAdapter`, optional `apotheosis` World Tier sync, affix/gem inspection, `GearMetadataProvider`, and `ReforgingTableTile` RPC)

## If you change this

- **Hits:** `SafetyGuard` claim enforcement (via `CompanionSessionManager.checkChunkClaim`) and co-op team sync on join/login.
- **Does not hit:** Vanilla worlds or modpacks without FTB mods (classes are never loaded by the JVM).

## Surfaces

| Surface | Role |
|---|---|
| `CompanionSessionManager` (`join`, `onRealPlayerLoggedIn`) | triggers `FtbTeamsAdapter` |
| `SafetyGuard.evaluateBlock` | queries `FtbChunksAdapter` through `AdapterRegistry` |

## See

- Teams: [FtbTeamsAdapter.java](../../../src/main/java/dev/aurelia/adapter/ftb/FtbTeamsAdapter.java)
- Chunks: [FtbChunksAdapter.java](../../../src/main/java/dev/aurelia/adapter/ftb/FtbChunksAdapter.java)
- Quests: [FtbQuestsAdapter.java](../../../src/main/java/dev/aurelia/adapter/ftb/FtbQuestsAdapter.java)
- Apotheosis: [ApotheosisAdapter.java](../../../src/main/java/dev/aurelia/adapter/apotheosis/ApotheosisAdapter.java)
