# Aurelia model routing for GPT and Gemini

## GPT routing rationale

The GPT table in [SKILL.md](../SKILL.md) uses the Codex session catalog observed on 2026-12-28. The catalog describes Luna as an economical choice for simple work, Sol for everyday coding, Astra for complex problems and Terra for visual tasks. Check current availability in the destination before naming a selectable option.

The score thresholds are project recommendations. No GPT quota ratios or comparative benchmark results were measured. For calibration, record the model, effort, score breakdown, failed checks and retries on comparable tasks.

| Example | Score | GPT starting point |
|---|---|---|
| Isolated documentation correction | 0 | gpt-6-luna (low) |
| Familiar subsystem wiring | 3 | gpt-6.2-sol (low) |
| Adapter with known APIs | 5 | gpt-6.2-sol (medium) |
| Undocumented API with Hazard 2 and Discovery 2 | 5 | gpt-6.3-astra (medium) |
| m07 with live API discovery | 7 | gpt-6.3-astra (medium) |
| m11 with binary parsing and recovery | 9 | gpt-6.3-astra (high) |

## Antigravity Model Routing & Quota Economics Study (Aurelia)

Evidence-based benchmark and token-economics reference backing the Aurelia [handoff skill](../SKILL.md). Designed specifically for a personal **Google AI Pro** subscription (5-hour rolling quota + weekly cap, shared Gemini quota pool) implementing NeoForge 1.21.1 milestones after `01_spec` approval.

> **When to read this file:** Only read this reference when auditing, recalibrating, or explaining the evidence behind a model recommendation. During normal handoffs, use the distilled rubric directly in `SKILL.md` to save tokens.

---

## 1. Google AI Pro Quota Mechanics

Sources: [Antigravity Models Docs](https://antigravity.google/docs/models.md), [Antigravity Plans Docs](https://antigravity.google/docs/plans.md).

- **Shared Gemini Pool:** On paid personal **Google AI Pro**, `Gemini Carbon`, `Gemini Neon`, `Gemini Helium`, `Gemini Hydrogen`, and `Orchestrator` all draw from one shared Gemini quota pool governed by a **5-hour rolling window** plus a **weekly cap**.
- **Quota Weighting Follows Token Cost:** Quota burn is proportional to API token pricing **and** output/thinking token volume — not raw turn count.
- **Thinking Tokens Count as Output Tokens:** Raising the thinking effort (`Low` -> `Medium` -> `High` -> `XHigh`) keeps the per-token rate unchanged, but dramatically expands generated internal reasoning tokens (billed at the **5x more expensive output rate**).
- **Prompt Caching Matters:** Implicit cached input reads receive a **95% discount** (`$0.075/M` on Helium, `$0.15/M` on Neon, `$0.20/M` on Carbon). Keeping one focused chat clean and avoiding unnecessary model switches preserves cache hits; huge uncompacted stacktraces destroy input efficiency.

---

## 2. Gemini Elemental Lineup: Pricing & Published Benchmarks

All four models share a **1,000,000-token context window** and full tool/code capabilities. Data compiled from Google DeepMind releases, Antigravity docs, Artificial Analysis (v5.1/v5.1.1), Terminal-Bench (4.0/4.1), FrontierSWE 2, SWE-sweep, and CWE-bench v2 (late 2026).

| Model | Supported Thinking Levels | Standard Rate (Input / Cached / Output per 1M) | Relative Quota Rate | Key Published Coding & Agentic Benchmarks | Role in Aurelia |
|---|---|---|---|---|---|
| **Gemini Helium** | `minimal`, `low`, `medium`, `high` *(default)*, `xhigh` | `$1.50` / `$0.075` / `$7.50` | **1.0x** | AA Intelligence Index **55** (`xhigh`); Terminal-Bench 4.1 **60.0–62.1%**; CWE-bench v2 **70.5%**; SWE-sweep **18.9%** (`xhigh`, Antigravity harness) / **9.1%** (generic). Uses **40%+ fewer output tokens** than Hydrogen at matching/higher accuracy (30–37% lower live task cost). | **Default `02_deliver` workhorse** for crisp, approved specs (`Low` / `Medium` / `High`). |
| **Gemini 4 Hydrogen** | `minimal`, `low`, `medium`, `high` *(default)*, `xhigh` | `$1.50` / `$0.075` / `$7.50` | **1.0x** | AA Intelligence Index **51** (`high`) / **54** (`xhigh`); CWE-bench v2 **68.1%**; SWE-sweep **13.5%** (Antigravity) / **5.3%** (generic). | **Dominated by Helium.** Same rate, worse accuracy, ~40% more output tokens. Do not route here unless Helium is unavailable. |
| **Gemini 4 Neon** | `low`, `medium`, `high` *(default)*, `xhigh` | `$3.00` / `$0.15` / `$15.00` | **2.0x** | AA Intelligence Index **59–61** (`xhigh`); Terminal-Bench 4.1 **61.2% ± 2.8%** (Antigravity CLI); CWE-bench v2 **70.7%**; SWE-sweep **39.0%** (Google internal harness). | **Spec planner (`01_spec`)** and precision escalation (`Medium`/`High`) for high-hazard architecture or complex multi-mod integration. |
| **Gemini 4 Carbon** | `low`, `medium` *(default)*, `high` | `$4.00` / `$0.20` / `$20.00` | **2.67x** | Terminal-Bench 4.0 **65.2%**; FrontierSWE 2 **61.2%**; SWE-sweep **9.6%** (generic); SEC-bench Pro **88.2%**. Heavy long-horizon reasoning (~`$7–$8+`/task). | **Emergency escalation only** if Neon fails on deeply tangled debugging or security/architecture dead-ends. Never first choice for `02_deliver`. |

### Thinking-Level Cost-Per-Task Scaling

Because reasoning tokens are priced at the output tier, thinking effort creates a **5x to 10x cost swing** inside the same model:

| Model & Effort | Typical Relative / Published Task Cost | Benchmark & Efficiency Notes |
|---|---|---|
| `Gemini Helium (Low)` | **~0.35x–0.5x** Helium High | Fast, low-bloat edits for mechanical or tiny specs (1–4 files). |
| `Gemini Helium (Medium)` | **~0.7x–0.8x** Helium High | Internal live coding benchmarks show **20–30% lower cost** vs `Helium (High)` while remaining reliable on explicit specs. |
| `Gemini Helium (High)` | **~$3.80** equivalent (~50% of Neon heavy run) | Default sweet spot for heavy well-specified milestones; finishes ~2x faster (~11 min vs 21.5 min) than heavy Neon runs while matching CWE-bench v2 (`70.5%` vs `70.7%`). |
| `Gemini Helium (XHigh)` | High thinking budget on `$7.50/M` output | Hits AA Index **55**; useful for terminal/build-heavy tasks where single-model execution needs extra planning without paying `$15/M` Neon output. |
| `Gemini 4 Neon (Low)` | **~$0.75 / task** | Strong architectural judgment with minimal thinking tokens; beats `Helium (High)` on subtle design decisions when file volume is small. |
| `Gemini 4 Neon (Medium)` | **~$1.90 / task** (~2.5x Neon Low) | **Best frontier value tier** when a spec has real domain/API ambiguity and needs Neon intelligence without Neon High/XHigh burn. |
| `Gemini 4 Neon (High)` | **~$3.74 / task** (~5.0x Neon Low) | Default for `01_spec` architecture/planning chats; expensive for full `02_deliver` code-generation loops unless risk is severe. |
| `Gemini 4 Neon (XHigh)` | **~$6.44–$7.54 / task** (~8.5–10x Neon Low) | Diminishing returns for `02_deliver`. Never recommend by default for approved specs. |

---

## 3. Why Aurelia's Two-Stage Pipeline Changes the Math

Aurelia already invests `Gemini Neon (High/Medium)` thinking during `01_spec` to explore the codebase, resolve architecture decisions, and lock `spec.md`.

1. **The "Failed Retry Tax":** On Google AI Pro, the worst quota outcome is picking a model that is *too weak* for a complex milestone, burning 40 turns failing `./gradlew` or miswiring NeoForge 1.21.1 capabilities, and then re-running the whole milestone in a second chat. One failed `Helium (Low)` run + one `Neon (High)` rescue costs **more** than starting directly at `Helium (High)` or `Neon (Medium)`.
2. **Gotcha Distillation Transfers Frontier Intelligence for Free:** When the `01_spec` chat writes exact file paths, `map/` cards, and the 3–6 non-obvious NeoForge/mod API gotchas directly into the English handoff prompt, `Gemini Helium (Medium/High)` achieves near-Neon one-shot accuracy without paying Neon's 2x per-token rate to re-discover those traps.

---

## 4. Antigravity Execution Modes & Slash Commands (Quota Lens)

| Mode / Command | How It Works | Benchmark / Quota Reality | When to Recommend in Aurelia |
|---|---|---|---|
| **Single-model chat** *(Default)* | One model + fixed thinking level across the whole delivery chat. | **Highest cache efficiency** (95% cached input discount) and zero handoff overhead. | **Default for 80%+ of milestones** when `spec.md` is crisp and gotchas are pre-distilled. |
| **`Orchestrator (Neon)`** | Dynamic bidirectional pairing: `Neon` plans and repairs on friction; `Helium`/`Hydrogen` runs edits & tests. | Google Terminal-Bench data: **near-frontier success with ~24% less quota and ~19% faster completion** than standalone frontier models. However, adds an upfront planner pass + cross-model cache overhead compared to standalone `Helium`. | Recommend for **Score 7–8** milestones that have **both** large file footprint (13+ files) **and** genuine runtime/API discovery risk (e.g., probing undocumented NeoForge 1.21.1 mod JARs) where single-model `Helium` risks getting stuck. Do **not** use for crisp small/medium specs (planning is already done in `spec.md`). |
| **`Orchestrator (Carbon)`** | `Carbon` planner + fast executor. | Higher quota weight than `Orchestrator (Neon)`. | Only if escalating after `Orchestrator (Neon)` or `Neon (High)` fails on an extreme cross-cutting bug. |
| **`/goal`** | Keeps the agent working autonomously until verification passes without pausing for minor check-ins. | Low extra overhead *if* `spec.md` has exact verification commands; dangerous on vague prompts. | Optional add-on for **Score 5–8** milestones with multi-step `./gradlew test build` + `./gradlew runServer` verification when the owner wants hands-off delivery. |
| **`/boost`** | Triggers multi-agent delegation (`DeepCoder` / `DeepInvestigator`) with independent verification rounds. | **2x–4x quota multiplier** due to subagent context duplication and extra verification passes. | **Never for routine `02_deliver` runs.** Recommend **only** for brutal root-cause investigations (race conditions, `Dist.CLIENT` rendering crashes, opaque mixin/classloading failures, or stubborn multi-mod bugs). |
| **`/compact`** | Compresses conversation history while retaining code anchors and root causes. | Directly **saves quota** on long chats by pruning stale Gradle logs and dead-end traces. | Recommend as a mid-chat hygiene tip whenever a delivery chat runs long (20+ turns or large server logs). |
| **`/swarm`** / Parallel Chats | Multiple parallel workers with isolated workspaces (or separate user chats). | Multiplies concurrent quota burn; causes merge conflicts if shared Aurelia hubs overlap. | Recommend **only** in batch handoffs when 2+ split milestones touch **strictly disjoint files** (no shared edits to `AdapterRegistry`, `AureliaMod`, `BridgeState`, `BrainBridgeServer`, `build.gradle`, `neoforge.mods.toml`, or `aurelia-openapi.yaml`). Otherwise mark batches **Sequential**. |
| **`/teamwork`** | Multi-day milestone team with scoping interview. | Heavy multi-agent overhead; redundant with Aurelia's lightweight ICM 2-stage pipeline. | **Do not recommend** on Google AI Pro for Aurelia milestones. |

---

## 5. Historical Aurelia Calibration Examples

Reference mapping of past Aurelia milestones (`m00`–`m11`) against the 5-dimension rubric (0–10 scale) used in `SKILL.md`:

| Example Milestone / Task | Footprint | Hazard | Discovery | Verify | Rework | Total | Optimal Recommendation |
|---|---|---|---|---|---|---|---|
| Small bugfix / OpenAPI / doc or pure-Java helper (1–4 files) | 0 | 0 | 0 | 0 | 0 | **0** | `Gemini Helium (Low)` (single chat) |
| Focused single-subsystem feature with offline JUnit + simple wiring | 1 | 1 | 0 | 1 | 0 | **3** | `Gemini Helium (Medium)` (single chat) |
| `m07-wave1-infra-adapters` (4 `ModList`-guarded adapters + `TeleportProvider` + live mod JAR smoke tests) | 2 | 1 | 1 | 2 | 1 | **7** *(or 6 if mod APIs pre-verified)* | `Gemini Helium (High)` (if mod APIs verified) or `Orchestrator (Neon)` (if probing live mod JARs) |
| `m11-blueprint-schematics-builder` (20+ files, binary NBT/Litematica/Sponge parsers, `Dist.CLIENT` 3D Ghost Preview, 20 TPS Survival builder + checkpoints) | 2 | 2 | 1 | 2 | 2 | **9** *(or 8 with hyper-crisp spec)* | `Orchestrator (Neon)` or `Gemini Neon (High)` + `/compact` mid-run |
| Phase 5 Wave 2 single adapter milestone (e.g., 1–2 magic/tech adapters with clear pattern) | 1 | 1–2 | 1 | 1–2 | 1 | **5–6** | `Gemini Helium (High)` (or `Gemini Neon (Medium)` if undocumented mod internals) |
