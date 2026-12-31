---
name: handoff
description: >-
  Generate an execution handoff for DeepSeek-V4.1-Flash-1214 (external coding CLI/IDE)
  or Gemini single-model chats (Antigravity: Helium, Neon) with a model, reasoning
  effort, and copy-ready English prompt in chat after approving a milestone spec,
  splitting a phase into multiple milestones, or handing off a bugfix/refactor in the
  Aurelia workspace. Activate whenever the user asks for a handoff, asks which
  model/thinking level to open in the next chat, or approves spec.md and wants to
  transition to 02_deliver.
---

# Aurelia Handoff Skill

Transfer planning decisions into a focused, single-model execution chat. Recommend the lightest, highest-ROI model and effort across **DeepSeek-V4.1-Flash-1214** (external tool, pay-per-token, independent of Google quota) and **Gemini** single-model chats in **Antigravity** (**Google AI Pro** shared quota pool: `Helium`, `Neon`).

**Hard rules:**
- **Chat-only output:** Never create handoff files on disk or modify git state.
- **Zero wasted exploration:** Reuse what is already in the current chat context. Do not re-read `_shared/`, `map/`, or `references/model-routing-benchmarks.md` unless a needed file path or benchmark justification is missing.
- **Language split:** Write the short **Recommendation Card** in the user's current chat language (e.g., Brazilian Portuguese if chatting in PT-BR, English if in EN). Always write the fenced **Copy-Paste Prompt** strictly in **English**, and when chatting in PT-BR instruct the executor to reply to the user in Brazilian Portuguese (PT-BR) while keeping all repo content (code, comments, Javadocs, commits, specs, `check.md`, `summary.md`, and docs) strictly in English per `_shared/conventions.md`.

---

## Step 1 — Detect Handoff Mode

1. **Single Milestone (`01_spec -> 02_deliver`)** *(default)*: One approved `milestones/<id>/spec.md`.
2. **Multi-Milestone Batch**: The user split a phase or epic into multiple milestones in this chat. Score each milestone separately, emit one card + prompt per milestone, and explicitly tag execution order (**Sequential** vs **Parallel-Safe**).
   - **Parallel-Safety Check:** Mark two milestones **Parallel-Safe** *only* if they edit strictly disjoint files. Mark them **Sequential** in dependency order if both touch shared Aurelia hubs: `AdapterRegistry.java`, `AureliaMod.java`, `BridgeState.java`, `BrainBridgeServer.java`, `CompanionSessionManager.java`, `ActionRunner.java`, `LocomotionController.java`, `AStarPathfinder.java`, `AureliaPayloads.java`, `build.gradle`, `gradle.properties`, `neoforge.mods.toml`, `src/main/resources/openapi/aurelia-openapi.yaml`, or `milestones/_index.md`.
3. **Ad-Hoc Bugfix / Refactor / Resumption**: No `spec.md`; score from the concrete files, reproduction details, and verification commands already discussed.

---

## Step 2 — Score Task Complexity (0–10, Observable Metrics Only)

Score the task across 5 concrete dimensions (0, 1, or 2 points each) backed by [references/model-routing-benchmarks.md](./references/model-routing-benchmarks.md):

| Dimension | 0 pts | 1 pt | 2 pts |
|---|---|---|---|
| **1. Footprint & Wiring** | 1–4 files, isolated module/pure-Java helper/docs/tests | 5–12 files following established Aurelia patterns | 13+ files OR 3+ core hubs (`AureliaMod`, `BridgeState`, `BrainBridgeServer`, `CompanionSessionManager`, `ActionRunner`, `LocomotionController`, `SafetyGuard`, `AureliaPayloads`) |
| **2. Domain & API Hazard** | Pure Java, JSON/YAML, docs, or standard NeoForge already in repo | Moderate NeoForge 1.21.1 quirks, standard action/storage wiring, OR 1–2 `compileOnly` mod adapters with known patterns | `Dist.CLIENT` rendering/networking, 20 TPS concurrency/physics/pathfinding state machines, binary NBT/schematic parsers, `SafetyGuard`/anti-RCE reflection boundaries, OR 3+ complex/undocumented mod APIs (e.g., AE2, Mekanism, Ars Nouveau) |
| **3. Spec Crispness & Discovery** | Exact files, types, invariants, and edge cases already verified in this chat or `spec.md` | Minor NeoForge 1.21.1 / mod method verification needed during coding | Heavy runtime discovery (probing mod JARs via `javap`, open-ended root-cause debugging, live physics tuning, unresolved integration edges) |
| **4. Verification Weight** | Offline `.\gradlew.bat test` + `links.py` only | `.\gradlew.bat test build` + OpenAPI parity or vanilla `runServer` smoke test | Multi-env live checks (`runServer` + `runClient` + live ATM10 / external modpack verification gate), high multi-turn debug risk |
| **5. Rework / Failure Penalty** | Local, trivial to revert or fix | Shared `locomotion`/`provider`/`storage`/`safety`/OpenAPI contract edits | Locked decisions (`_shared/decisions.md`), `Dist.CLIENT`/server classloading boundaries, checkpoint/persistence compatibility, or high retry cost |

---

## Step 3 — Choose Model, Destination, Effort & Mode

Honor an explicit model/tool request from the user first. Otherwise route using the **3-model economy**:
- **`DeepSeek-V4.1-Flash-1214`** (external CLI/IDE such as OpenCode, Claude Code, Cline, or Roo via API/OpenRouter): **independent of Google quota**, ~8–10x cheaper than Helium (~\$0.43/task), 1M context, strong **parallel tool calling**, AA Coding Agent Index **49** (nearly tied with Helium's **50.1**), but lower general Intelligence Index (**37–40** vs Helium **50–55** / Neon **59–61**). **Default quota-offload engine for crisp, well-tested execution.**
- **`Gemini Helium`** (Antigravity, **Google AI Pro** 1.0x pool rate): AA Intelligence **50–55**, Coding Agent Index **50.1**, CWE-bench v2 **70.5%**, 95% prompt caching, native Antigravity IDE/tooling. **Default Antigravity workhorse when NeoForge nuance, `Dist.CLIENT` UI/rendering craft, or multi-subsystem precision matters.**
- **`Gemini 4 Neon`** (Antigravity, **Google AI Pro** 2.0x pool rate): AA Intelligence **59–61**, Coding Agent Index **58.6**, FrontierCode 2.0 **46.2%** (vs DeepSeek ~30%). **Spec architect (`01_spec`) and high-hazard/discovery precision tier (single-model preserves 95% prompt caching).**

### Routing Table (Single-Model Only for Post-Spec Handoffs)

| Total Score | Primary Recommendation | Alternative / Tradeoff | Mode & Quota Hygiene | When to Override / Escalate |
|---|---|---|---|---|
| **0–2** | **`DeepSeek-V4.1-Flash-1214`** *(external CLI/IDE, effort `low–medium` / ~25–50)* | **`Gemini Helium (Low)`** *(or `Medium` if 4+ files)* in Antigravity if staying in IDE | Single session; offload to DeepSeek to spend **0% Google quota** | If 2 test/build loops fail on the same check -> move to `DeepSeek (high)` or `Gemini Helium (Medium)` with the failing command and shortest trace. |
| **3–4** | **`DeepSeek-V4.1-Flash-1214`** *(external CLI/IDE, effort `medium–high` / ~50–75; use `high–max` if `Hazard = 2`)* **IF Discovery <= 1** *(and not `Dist.CLIENT` rendering/UI craft)* | **`Gemini Helium (Medium)`** in Antigravity *(prefer Helium directly for `Dist.CLIENT` rendering/HUD craft or unspec'd `Hazard = 2` work)* | Single session; best ROI when `spec.md` + JUnit fixtures are crisp (add a separate diff review pass on `Hazard = 2`) | If stalled after 2 fix attempts -> escalate to `Gemini Helium (High)` (or `Gemini Neon (Medium)` if `Hazard = 2`). |
| **5–6** | **`DeepSeek-V4.1-Flash-1214`** *(effort `high–max` / ~75–100)* **when Discovery <= 1 and invariants have objective JUnit checks in `spec.md`** **OR** **`Gemini Helium (High)`** *(Antigravity)* | Prefer **`DeepSeek-1214`** to spend **0% Google quota** on crisp pure-Java/server specs (including spec-locked `Hazard = 2` backed by deterministic JUnit fixtures + post-run diff review); prefer **`Helium (High)`** on `Dist.CLIENT` rendering/HUD or complex NeoForge capability wiring | Single session (DeepSeek) or single-model chat + `/compact` if logs grow (Antigravity) | Override to **`Gemini Neon (Medium)`** if **Hazard = 2 AND Discovery = 2** (opaque mod JAR probing, `Dist.CLIENT` classloading/render bugs, 20 TPS physics races), or if DeepSeek stalls after 2 loops. |
| **7–8** | **`DeepSeek-V4.1-Flash-1214`** *(effort `max` / ~90–100)* **IF Discovery <= 1 and invariants are locked with explicit JUnit fixtures** — otherwise **`Gemini Neon (Medium)`** *(Antigravity single-model)* | **`Gemini Neon (Medium)`** when high-discovery, delicate 20 TPS physics/state-machine interaction, or wanting Antigravity-native execution; **`Gemini Helium (XHigh)`** only if high-volume mechanical work with `Discovery = 0` and `Hazard <= 1` | Single session + separate diff review pass on `Hazard = 2` (DeepSeek); or single-model chat + `/compact` past ~15–20 turns (Antigravity) | Escalate to **`Gemini Neon (Medium)`** (from DeepSeek) or **`Gemini Neon (High)`** (from Neon Medium) after 2 failed build/test loops. |
| **9–10** | **`Gemini Neon (High)`** *(Antigravity single-model)* | **Split into smaller milestones first** whenever possible so low/medium-hazard slices offload to `DeepSeek-1214` / `Helium` | Standard single-model chat + `/compact` mid-run. Reserve **`/boost`** *strictly* for opaque root-cause debugging after single-model `Neon (High)` stalls. | Escalate to **`Gemini Carbon (Medium/High)`** *only* after `Neon (High)` fails. |

### Hard Routing & Slash-Command Guardrails
- **Never recommend `Orchestrator (Neon)` for post-spec handoffs:** once `spec.md` is locked and gotchas are distilled into the handoff prompt, `Orchestrator` adds a redundant Neon planning pass and causes cross-model prompt-cache misses (spiking uncached input tokens). Single-model chats keep 95% prompt caching warm. *(Only consider `Orchestrator` for cold, unspec'd 15–20+ file epics where you intentionally skip `01_spec`.)*
- **Guardrail for `Hazard = 2` on `DeepSeek-V4.1-Flash-1214`:** DeepSeek (`high–max`) is a valid first-choice quota-offload pick on `Hazard = 2` **only when the spec is locked (`Discovery <= 1`) AND explicitly specifies automated JUnit fixtures verifying every critical invariant** (pair with a separate clean diff-review pass after delivery). Do **not** route **unspec'd or high-discovery `Hazard = 2`** work (`Discovery = 2`: probing undocumented mod JARs via `javap`, `Dist.CLIENT` render/mixin crashes, or open-ended 20 TPS physics races) to DeepSeek as first choice — use `Gemini Neon`.
- **Never recommend `Gemini Hydrogen`:** strictly dominated by `Gemini Helium` at identical 1.0x Google quota rate (`$1.50/$7.50`), with ~40% more output tokens and lower accuracy.
- **Never recommend `Gemini Neon (XHigh)` or `Gemini Carbon`** as a first choice for executing an approved `spec.md`.
- **Slash-command token discipline (Antigravity only — never cite these for DeepSeek):**
  - **`/compact`** *(saves quota)*: Actively recommend whenever an Antigravity chat runs past ~15–20 turns or accumulates verbose Gradle / `runServer` logs.
  - **`/goal`** *(high burn risk — no iteration cap)*: **Do not recommend by default.** Only suggest if the user explicitly asks for hands-off/overnight execution AND the prompt includes an explicit stop rule (e.g., stop after 2 failed build/test attempts).
  - **`/boost`** *(very high burn — 2x–4x multiplier)*: **Never for `02_deliver` spec execution.** Recommend only as an escalation when single-model `Neon (High)` stalls on an opaque root-cause bug (20 TPS races, `Dist.CLIENT` classloading/render crashes, opaque mod internals).
  - **`/teamwork`, `/swarm`, `/plan`, `/grill-me`**: **Never for post-spec execution** (`/grill-me` belongs *before* handoff to lock decisions; `/teamwork` and `/swarm` multiply quota burn and conflict with Aurelia's ICM pipeline).

---

## Step 4 — Format the Output

Emit **two parts** per handoff (for a multi-milestone batch, prepend a 2–4 line **Batch Execution Order** header stating Sequential vs Parallel-Safe):

### Part A — Recommendation Card (in user's chat language)

Keep to 5–7 concise lines per card:
- **Score** — `X/10` (`Footprint F, Hazard H, Discovery D, Verify V, Rework R`) + 1-line rationale.
- **Primary Pick** — Model, effort, and destination (External CLI/IDE vs Antigravity single-model).
- **Alternative (Quota / Convenience)** — One short line (e.g., Antigravity equivalent when offloading to DeepSeek, or why DeepSeek is/isn't recommended for this task).
- **Mode & Hygiene** — Only valid controls for the chosen destination (e.g., single-model chat + `/compact` if logs grow for Antigravity; single session + parallel tool calling for DeepSeek). Never cite Antigravity slash commands on DeepSeek picks.
- **Escalation** — One concrete failure trigger and the exact next model/effort step.

### Part B — Ready-to-Copy Prompt (ALWAYS in English, inside a fenced code block)

Write a compact (~130–260 words), provider-independent, "skip the rework" prompt containing ONLY high-signal execution info. For ad-hoc work, replace milestone paths and closeout steps with the concrete files, reproduction steps, and checks. Never imply an unapproved spec is approved.

1. **Task, Gate & Language:** State the exact milestone/task (`Execute stages/02_deliver/CONTEXT.md for approved milestones/<id>/spec.md.`). When the user is chatting in PT-BR, include: *"Reply to the user in Brazilian Portuguese (PT-BR); keep all repository content (code, comments, Javadocs, commits, docs, `check.md`, `summary.md`) strictly in English per `_shared/conventions.md`."*
2. **Exact Context to Load (and Do Not Scan):** List `milestones/<id>/CONTEXT.md`, `milestones/<id>/spec.md`, `_shared/decisions.md`, `_shared/conventions.md`, the exact cited `_shared/*.md` files, and only the 1–3 relevant `map/` cards (plus specific source files already identified). Explicitly tell the executor NOT to scan unrelated milestones, full `_shared/`, or all of `map/objects/`.
3. **Distilled Gotchas & Decisions from Planning Chat:** Bullet the 3–6 non-obvious technical details, edge cases, NeoForge 1.21.1 / mod API constraints, or purity/compatibility invariants already solved in this chat so the executor does not re-explore or hit traps. Omit anything already obvious from reading `spec.md`.
4. **Verification, Docs & Closeout Boundary:** List exact verification commands (`.\gradlew.bat test build`, Tier 2 live checks if required, `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py`), remind the executor to sync `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, `README.md`, and affected `map/` cards whenever routes, adapters, commands, config keys, or `mod_version` change, require writing `check.md` (first line `pass` only after all required checks pass) and `summary.md`, update `CONTEXT.md` status (`status: review`), and **stop for owner sign-off (do NOT auto-commit or push)**.
