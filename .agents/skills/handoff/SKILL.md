---
name: handoff
description: >-
  Generate a handoff for GPT (Codex/ChatGPT) or Gemini (Antigravity)
  with a model, reasoning effort and copy-ready English prompt in chat
  after approving a milestone spec, splitting a phase into multiple
  milestones, or handing off a bugfix/refactor in the Aurelia workspace.
  Activate whenever the user asks for a handoff, asks which model/thinking
  level to open in the next chat, or approves spec.md and wants to transition
  to 02_deliver.
---

# Aurelia Handoff Skill

Transfer planning decisions into a focused execution chat. Recommend the lightest available model and effort suited to the task.

**Hard rules:**
- **Chat-only output:** Never create handoff files on disk or modify git state.
- **Zero wasted exploration:** Reuse what is already in the current chat context (do not re-read `_shared/`, `map/`, or `references/model-routing-benchmarks.md` unless a needed file path or benchmark justification is missing).
- **Language split:** Write the short **Recommendation Card** in the user's current chat language (e.g., Portuguese if chatting in PT-BR, English if in EN). Always write the fenced **Copy-Paste Prompt** strictly in **English** (matching Aurelia's English-only repo policy).

---

## Step 1 — Detect Handoff Mode

1. **Single Milestone (`01_spec -> 02_deliver`)** *(default)*: One approved `milestones/<id>/spec.md`.
2. **Multi-Milestone Batch**: The user split a phase (e.g., Phase 5) into multiple milestones in this chat. Score each milestone separately, emit one card + prompt per milestone, and explicitly tag execution order (**Sequential** vs **Parallel-Safe**).
   - **Parallel-Safety Check:** Mark two milestones **Parallel-Safe** *only* if they edit strictly disjoint files. If both touch shared Aurelia hubs (`AdapterRegistry.java`, `AureliaMod.java`, `BridgeState.java`, `BrainBridgeServer.java`, `build.gradle`, `neoforge.mods.toml`, `aurelia-openapi.yaml`, or `milestones/_index.md`), mark them **Sequential** in dependency order.
3. **Ad-Hoc Bugfix / Refactor / Resumption**: No `spec.md`; score from the concrete files, reproduction details, and verification commands already discussed.

---

## Step 2 — Score Task Complexity (0–10, Observable Metrics Only)

Score the task across 5 concrete dimensions (0, 1, or 2 points each) derived from [references/model-routing-benchmarks.md](./references/model-routing-benchmarks.md):

| Dimension | 0 pts | 1 pt | 2 pts |
|---|---|---|---|
| **1. Footprint & Wiring** | 1–4 files, isolated module/docs/tests | 5–12 files, established Aurelia pattern | 13+ files OR 4+ core hubs (`AureliaMod`, `BridgeState`, `CompanionSessionManager`, `ActionRunner`, `SafetyGuard`, `AureliaPayloads`) |
| **2. Domain & API Hazard** | Pure Java, JSON/YAML, standard NeoForge already in repo | Moderate NeoForge 1.21.1 quirks OR 1–2 `compileOnly` mod adapters with known patterns | `Dist.CLIENT` rendering/networking, 20 TPS concurrency/state machines, binary parsers, OR 3+ complex/undocumented mod APIs (e.g., AE2, Mekanism, Ars Nouveau) |
| **3. Spec Crispness & Discovery** | Exact files, types, and edge cases already verified in this chat | Minor NeoForge/mod method verification needed during coding | Heavy runtime discovery (probing mod JARs via `javap`, live behavior tuning, unresolved integration edges) |
| **4. Verification Weight** | Offline `./gradlew test` + `links.py` only | `./gradlew test build` + vanilla `./gradlew runServer` smoke test | Multi-env live checks (`runServer` + `runClient` + external mod JARs in `run/mods/`), high multi-turn debug risk |
| **5. Rework / Failure Penalty** | Local, trivial to fix | Shared `provider`/`storage`/`safety`/OpenAPI contract edits | Locked decisions, `Dist.CLIENT`/server classloading boundaries, crash-recovery persistence, or high retry cost |

---

## Step 3 - Choose the destination, model and reasoning effort

Honor the requested destination, model and effort first. Otherwise use the current environment (Codex/ChatGPT for GPT, Antigravity for Gemini). If unknown or the user wants both, give two labeled recommendations with one shared score and one English prompt per task. Keep the prompt independent of the provider.

### GPT (Codex or ChatGPT)

Use the following starting points for a single coding chat. These are project heuristics. Check the destination selector if available. If only a session catalog is known, label the recommendation as conditional on availability. Use the closest available equivalent and omit effort when the UI does not expose it. Never assume that agent IDs are ChatGPT menu labels.

| Score | Model | Effort | Typical task |
|---|---|---|---|
| 0-2 | `gpt-6-luna` | low | Mechanical changes and isolated tests |
| 3-4 | `gpt-6.2-sol` | low | Familiar wiring with clear checks |
| 5-6 | `gpt-6.2-sol` | medium | Multi-file delivery following known patterns |
| 7-8 | `gpt-6.3-astra` | medium | Cross-module changes with runtime discovery |
| 9-10 | `gpt-6.3-astra` | high | Concurrency, classloading or recovery across multiple systems |

- When Hazard and Discovery both score 2, start at least at Astra medium. For primarily visual UI inspection, consider `gpt-6.1-terra` at the same effort. Keep critical code analysis on Astra.
- If Luna is unavailable, use Sol. If the latest Astra is unavailable, try `gpt-6.2-astra`. Respect explicit model choices and use only supported efforts.
- After two distinct fixes fail the same check, preserve the failing command and shortest useful trace. Move from Luna to Sol medium, Sol to Astra medium, or raise Astra one supported effort level. For missing dependencies or permissions, report the blocker instead.
- Keep Antigravity commands, modes and quota estimates out of GPT recommendations.

### Gemini (Antigravity)

Apply the cost-benefit routing table calibrated for **Google AI Pro** (shared Gemini pool: `Helium` = 1.0x rate, `Neon` = 2.0x, `Carbon` = 2.67x; thinking tokens billed at output rate):

| Total Score | Primary Recommendation | Mode / Command (Conservative on Quota) | When to Override / Escalate |
|---|---|---|---|
| **0–2** | **`Gemini Helium (Low)`** *(use `Medium` if 4+ files)* | Standard single-model chat | If a subtle bug persists after 2 test loops -> switch to `Helium (Medium)`. |
| **3–4** | **`Gemini Helium (Medium)`** | Standard single-model chat | Best quota ROI (20–30% cheaper than `Helium High`, ~60%+ cheaper than `Neon`). Escalate to `Helium (High)` only if stalled. |
| **5–6** | **`Gemini Helium (High)`** | Standard single-model chat *(optional `/goal` only if multi-step Gradle + `runServer` hands-off loop is desired)* | Prefer **`Gemini Neon (Medium)`** instead *only* if **Domain Hazard = 2 AND Discovery = 2** (deep API/architecture judgment beats extra Helium tokens). |
| **7–8** | **`Orchestrator (Neon)`** *(when Footprint = 2 AND Discovery >= 1)* **OR** **`Gemini Neon (Medium)`** *(when Discovery = 0, crisp spec)* | `Orchestrator (Neon)` saves ~24% quota vs standalone frontier when mid-run replanning is likely; otherwise single-model chat preserves 95% prompt caching. Mention `/compact` if logs grow large. | Use **`Gemini Helium (XHigh)`** instead if Footprint = 2 but Hazard <= 1 and task is pure high-volume execution. |
| **9–10** | **`Gemini Neon (High)`** *(or `Orchestrator (Neon)` for 20+ files)* | Standard chat + `/compact` mid-run. Suggest **`/boost`** *only* for gnarly root-cause debugging (race conditions, render/classloading crashes, opaque mod failures) — never routine spec coding. | Escalate to **`Gemini Carbon (Medium/High)`** *only* after `Neon` fails. |

#### Gemini quota guardrails
- **Never recommend `Gemini Hydrogen`**: strictly dominated by `Gemini Helium` at identical rates (`$1.50/$7.50`), where Helium uses ~40% fewer output tokens and scores higher across benchmarks.
- **Never recommend `Gemini Neon (XHigh)` or `Gemini Carbon`** as a first choice for executing an approved `spec.md`.
- **Never recommend `/teamwork`** for Aurelia milestones (excessive quota overhead; redundant with Aurelia's ICM pipeline).
- **Never recommend `/boost`** for routine `02_deliver` execution (2x–4x quota multiplier).
- **Do not recommend `Orchestrator`** for Score 0–6 specs whose plan is already locked in `spec.md` (avoids wasted planner pass + cache miss).

---

## Step 4 — Format the Output

Emit **two parts** per handoff (or repeat for each milestone in a batch, preceded by a 2–3 line **Batch Execution Order** header):

### Part A — Recommendation Card (in user's chat language)

Use up to seven lines per card. For both destinations, share the score and give each its own model, mode and escalation line.
- **Score** — X/10 (Footprint F, Hazard H, Discovery D, Verify V, Rework R) with a short rationale.
- **Model and effort** — Include the destination. For Antigravity Orchestrator, name both the Neon planner and Helium submodel with their thinking levels.
- **Mode** — Use a single chat for GPT. For Gemini, include a command only when the routing table justifies it.
- **Escalation** — Give one concrete trigger and the next supported step for that destination.

### Part B — Ready-to-Copy Prompt (ALWAYS in English, inside a fenced code block)

Write a compact (~120–260 words), "skip the rework" prompt containing ONLY high-signal execution info:
For ad-hoc work, replace milestone paths and closeout steps with the actual files, reproduction steps and checks. Never imply an unapproved spec is approved.

1. **Task & Gate:** State the exact milestone/task (`Execute stages/02_deliver/CONTEXT.md for approved milestones/<id>/spec.md.`).
2. **Exact Context to Load (and Do Not Scan):** List `milestones/<id>/CONTEXT.md`, `milestones/<id>/spec.md`, `_shared/decisions.md`, `_shared/conventions.md`, the exact cited `_shared/*.md` files, and only the 1–3 relevant `map/` cards (plus specific source files if known). Explicitly tell the executor NOT to scan unrelated milestones, full `_shared/`, or all of `map/objects/`.
3. **Distilled Gotchas & Decisions from Planning Chat:** Bullet the 3–6 non-obvious technical details, edge cases, NeoForge 1.21.1 / mod API constraints, or file conventions already solved in this chat so the cheaper executor does not re-explore or hit traps. Omit anything already obvious from reading `spec.md`.
4. **Verification & Closeout Boundary:** List exact verification commands (`./gradlew test build`, live checks if required, `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py`), remind the executor to sync `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, `README.md`, and affected `map/` cards whenever routes, adapters, commands, config keys, or `mod_version` change, require writing `check.md` (first line `pass` only after all required checks pass) and `summary.md`, set `status: review`, and **stop for owner sign-off (do NOT auto-commit or push)**.
