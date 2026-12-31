# Aurelia Model Routing & Quota Economics Reference

Evidence-based benchmark and token-economics reference backing the Aurelia [handoff skill](../SKILL.md). Calibrated for a hybrid developer setup combining:
1. **DeepSeek-V4.1-Flash-1214** via an external coding CLI/IDE (e.g., OpenCode, Claude Code, Cline, Roo) billed pay-per-token via API/OpenRouter (**independent of Google quota**).
2. **Gemini Helium** and **Gemini 4 Neon** (single-model chats) inside **Antigravity** on a personal **Google AI Pro** subscription (shared Gemini quota pool: 5-hour rolling window + weekly cap).

> **When to read this file:** Only read this reference when auditing, recalibrating, or explaining the evidence behind a routing recommendation. During normal handoffs, use the distilled rubric directly in `SKILL.md` to save tokens.

---

## 1. Quota & Cost Mechanics

Sources: [Antigravity Models Docs](https://antigravity.google/docs/models.md), [Antigravity Plans Docs](https://antigravity.google/docs/plans.md), DeepSeek `V4.1-Flash-1214` release card (Dec 14, 2026), Artificial Analysis (v5.1 / Coding Agent Index v2.1), Terminal-Bench 4.1.

- **Two Separate Cost Buckets:**
  - **Bucket A — External Pay-Per-Token (`DeepSeek-V4.1-Flash-1214`):** Costs pennies per task (~`$0.43` avg on Artificial Analysis coding-agent tasks) and consumes **0% of Google AI Pro quota**. Ideal for offloading mechanical, well-specified, and high-volume `02_deliver` execution so Google quota stays fresh for `01_spec` architecture, `Dist.CLIENT` rendering, and tricky 20 TPS debugging.
  - **Bucket B — Google AI Pro Shared Gemini Pool (`Helium`, `Neon`, `Carbon`, `Orchestrator`):** All Gemini models draw from one shared **5-hour rolling window + weekly cap** weighted by API token cost and generated output/thinking volume (not raw turn count).
- **Thinking Tokens Count as Output Tokens:** Raising thinking effort (`Low` -> `Medium` -> `High` -> `XHigh` on Gemini, or `1` -> `100` on DeepSeek) keeps per-token rates fixed but dramatically expands generated reasoning tokens billed at the higher output rate (`5x` input on Gemini; `~4x` input on DeepSeek).
- **Prompt Caching Matters:**
  - Antigravity/Gemini implicit cached input reads receive a **95% discount** (`$0.075/M` on Helium, `$0.15/M` on Neon). Staying in one clean single-model chat preserves cache hits; bloated uncompacted Gradle/stacktrace logs destroy input efficiency.
  - DeepSeek-V4.1-Flash-1214 uses an ultra-compact global KV cache (~890 bytes/token) with deeply discounted cached inputs (`~$0.006–$0.015/M`), making multi-turn `./gradlew test` loops extremely cheap.

---

## 2. Three-Model Lineup: Specs, Pricing & Published Benchmarks (Late 2026)

All three primary models share a **1,000,000-token context window** and full agentic tool-calling support.

| Model | Hosting / Quota Bucket | Reasoning Controls | API Rate (Input / Cached / Output per 1M) | Key Published Benchmarks | Role in Aurelia |
|---|---|---|---|---|---|
| **DeepSeek-V4.1-Flash-1214** *(MoE 552B total, 8B in / 16B out active, MIT)* | External CLI/IDE (OpenCode / Claude Code / Cline / Roo) — **0% Google quota** | Continuous `1–100` (or harness presets `low`/`med`/`high`/`max`) | `~$0.15–$0.30` / `~$0.015` / `~$0.60–$1.20` *(~`$0.43`/task)* | **AA Coding Agent Index v2.1: 49**; **Terminal-Bench 4.1: 55.6%–61.1%** (54–57% indep., 61.1% Claude Code); **FrontierCode-AA 2.0: 28.4%–30.0%**; **SWE-sweep: 13.1%** (up from 4.9% on `1017`); **LiveCodeBench: 49.2**; **OSWorld V2.1 (offline): 83.3%**; **AA Intelligence Index: 37–40**. Native **parallel tool calling**. | **Quota-offload workhorse** for Score 0–6 `02_deliver` execution and spec-locked Score 7–8 pure-Java/server milestones (`Discovery <= 1`) where invariants are verified by explicit JUnit fixtures (+ post-delivery diff review). |
| **Gemini Helium** | Antigravity — **Google AI Pro (1.0x pool)** | `minimal`, `low`, `medium`, `high` *(default)*, `xhigh` | `$1.50` / `$0.075` / `$7.50` | **AA Coding Agent Index v2.1: 50.1** (`xhigh`); **AA Intelligence Index: 50** (`high`) / **55** (`xhigh`); **Terminal-Bench 4.1: 60.0%–62.1%** (`xhigh`); **CWE-bench v2: 70.5%**; **SWE-sweep: 18.9%** (`xhigh`, Antigravity) / **9.1%** (generic). Uses **40%+ fewer output tokens** than Hydrogen at higher accuracy. | **Antigravity balanced workhorse** for Score 5–6 delivery, `Dist.CLIENT` rendering/HUD work, and NeoForge capability/adapter wiring when staying inside Antigravity. |
| **Gemini 4 Neon** | Antigravity — **Google AI Pro (2.0x pool)** | `low`, `medium`, `high` *(default)*, `xhigh` | `$3.00` / `$0.15` / `$15.00` | **AA Coding Agent Index v2.1: 58.6** (`xhigh`); **AA Intelligence Index: 59–61** (`xhigh`); **Terminal-Bench 4.1: 61.2%–65.2%** (`xhigh`); **FrontierCode 2.0: 46.2%** (`high`); **CWE-bench v2: 70.7%**; **SWE-sweep: 39.0%** (Google harness) / **12.8%** (mini-SWE). | **Spec architect (`01_spec`)**, high-hazard/high-discovery NeoForge invariants (`Hazard = 2`), delicate 20 TPS physics/state machines, and stubborn debugging (`Medium`/`High`). |
| *(Reference)* **Gemini 4 Hydrogen** | Antigravity (1.0x pool) | `minimal`..`xhigh` | `$1.50` / `$0.075` / `$7.50` | AA Intelligence **51** (`high`) / **54** (`xhigh`); CWE-bench v2 **68.1%**; SWE-sweep **13.5%** (Antigravity). | **Do not route.** Strictly dominated by Helium at identical rate. |
| *(Reference)* **Gemini 4 Carbon** | Antigravity (2.67x pool) | `low`, `medium`, `high` | `$4.00` / `$0.20` / `$20.00` | Terminal-Bench 4.0 **65.2%**; FrontierSWE 2 **61.2%**; SEC-bench Pro **88.2%**. | **Emergency escalation only** if Neon fails on a dead-end bug. |

### Key Analytical Takeaways Behind the Split

1. **DeepSeek-V4.1-Flash-1214 vs. Gemini Helium — Nearly Tied on Coding Execution, Big Gap on General Intelligence:**
   - On pure coding-agent execution (**AA Coding Agent Index 49 vs 50.1** and **Terminal-Bench 4.1 ~56–61% vs ~60–62%**), `DeepSeek-1214` tracks right alongside `Helium` while costing **8–10x less per token** and burning **zero Google quota**. Its `1214` parallel tool-calling upgrade makes multi-file Java edits and Gradle test loops fast.
   - However, **AA Intelligence Index (`37–40` vs `50–55`)** shows why `Helium` (and especially `Neon` at `59–61` / **FrontierCode 46.2%**) still wins whenever the task involves subtle NeoForge 1.21.1 internals, `Dist.CLIENT` rendering boundaries, or open-ended discovery.
2. **The "Failed Retry Tax" Rule (Distinguishing Spec-Locked vs. Open-Ended `Hazard = 2`):**
   - When a `Hazard = 2` milestone is **spec-locked (`Discovery <= 1`)** with exact file paths, pure-Java separation, and explicit JUnit 5 test fixtures verifying every invariant, `DeepSeek-1214` (`high–max`) executes it reliably at ~\$0.30–\$0.80 and **0% Google quota** — pair delivery with a clean diff-review pass before owner sign-off.
   - Reserve `Gemini Neon` as first choice when `Hazard = 2` combines with **high discovery (`Discovery = 2`)** — e.g., probing undocumented mod JARs via `javap`, `Dist.CLIENT` mixin/classloading crashes, or subtle 20 TPS physics races without deterministic test oracles — where blind retries trigger expensive rescue spirals.
3. **Gotcha Distillation Transfers Frontier Intelligence for Free:**
   - Because Aurelia runs `01_spec` with `Gemini Neon` to lock `milestones/<id>/spec.md` and distills exact file paths, `map/` cards, and 3–6 non-obvious traps into the English handoff prompt, both `DeepSeek-1214` and `Helium` achieve near-frontier one-shot accuracy without paying `Neon`'s 2x rate to re-discover them.

### Gemini Thinking-Level Cost Scaling

| Model & Effort | Relative / Published Task Cost | Efficiency Notes |
|---|---|---|
| `Gemini Helium (Low)` | ~0.35x–0.5x Helium High | Fast, low-bloat edits for tiny Antigravity-native tasks (1–4 files). |
| `Gemini Helium (Medium)` | ~0.7x–0.8x Helium High | 20–30% cheaper than `Helium (High)`; strong default when staying inside Antigravity. |
| `Gemini Helium (High)` | ~`$3.80` equiv. (~50% of heavy Neon) | Default Antigravity sweet spot for Score 5–6 specs and `Dist.CLIENT` / NeoForge wiring; matches Neon on CWE-bench v2 (`70.5%` vs `70.7%`). |
| `Gemini Helium (XHigh)` | High thinking on `$7.50/M` output | Hits AA Index **55** / Coding Agent **50.1**; good for high-volume mechanical Score 7–8 tasks (`Discovery = 0`, `Hazard <= 1`). |
| `Gemini 4 Neon (Medium)` | ~`$1.90` / task (~2.5x Neon Low) | **Best frontier value tier** for `Hazard = 2` specs with delicate 20 TPS physics/state machines or moderate discovery. |
| `Gemini 4 Neon (High)` | ~`$3.74` / task (~5.0x Neon Low) | Default for `01_spec` planning chats and Score 9–10 high-risk execution. |
| `Gemini 4 Neon (XHigh)` | ~`$6.44–$7.54` / task | Diminishing returns for `02_deliver`; never first choice. |

---

## 3. Execution Modes & Antigravity Slash Commands (Quota Lens)

| Mode / Command | Applies To | Quota / Cost Reality | When to Recommend |
|---|---|---|---|
| **External CLI/IDE single session** | `DeepSeek-V4.1-Flash-1214` | **0% Google quota**, ~`$0.15–$0.80`/task; benefits strongly from parallel tool calling. | Default for Score 0–6 and spec-locked Score 7–8 pure-Java/server milestones (`Discovery <= 1` with objective JUnit fixtures + post-run diff review on `Hazard = 2`). |
| **Antigravity single-model chat** | `Helium` / `Neon` | **Highest cache efficiency** (95% cached input discount), zero planner/switching overhead. | **Default for 100% of Antigravity post-spec handoffs.** |
| **`/compact`** | Antigravity | **Net quota savings** — trims stale Gradle / `runServer` logs while keeping code anchors. | Actively recommend whenever a delivery chat runs past ~15–20 turns or accumulates large logs. |
| **`Orchestrator (Neon)`** | Antigravity (`Neon` planner + fast executor) | Saves ~24% *only* vs standalone frontier on cold unspec'd tasks. In a **post-spec handoff**, it **wastes quota**: Neon re-plans an already-locked `spec.md`, and back-and-forth model switches break prompt caching (spiking uncached input tokens up to ~3–4x). | **Do not recommend for post-spec handoffs.** Only useful if intentionally starting a large 15–20+ file task *cold without running `01_spec` first*. |
| **`/goal`** | Antigravity | **High burn risk** — autonomous loop with **no built-in iteration cap**; a broken Gradle/mod-env check can drain a 5-hour Pro window unattended. | **Do not recommend by default.** Only if the user explicitly wants hands-off/overnight execution *and* the prompt specifies an explicit retry cap. |
| **`/boost`** | Antigravity | **Very high burn (2x–4x multiplier)** due to multi-agent implementation + verification/challenger loops. | **Never for routine `02_deliver` runs.** Escalation only after single-model `Neon (High)` stalls on an opaque root-cause bug (20 TPS races, `Dist.CLIENT` crashes, opaque mod internals). |
| **`/teamwork` & `/swarm`** | Antigravity | **Extreme quota burn** — multi-agent context duplication across concurrent workers/critics; conflicts with Aurelia's lightweight ICM pipeline. | **Do not recommend** on Google AI Pro; split into small handoff milestones instead. |
| **`/plan` & `/grill-me`** | Antigravity | Useful *before* handoff to eliminate ambiguity and avoid the Failed Retry Tax. | **Never in execution handoffs** — `spec.md` is already locked. |

---

## 4. Aurelia Calibration Examples

Reference mapping of concrete Aurelia milestones (`m00`–`m30`) against the 5-dimension rubric (0–10 scale) in `SKILL.md`:

| Example Aurelia Milestone / Task | F | H | D | V | R | Total | Optimal Recommendation |
|---|---|---|---|---|---|---|---|
| Isolated doc/OpenAPI fix or pure-Java helper + JUnit test (1–4 files) | 0 | 0 | 0 | 0 | 0 | **0** | **`DeepSeek-V4.1-Flash-1214`** (`low–medium`) *(alt: `Helium Low`)* |
| Focused single-subsystem action or QoL feature with offline JUnit + simple wiring | 1 | 1 | 0 | 1 | 0 | **3** | **`DeepSeek-V4.1-Flash-1214`** (`medium–high`) *(alt: `Helium Medium`)* |
| Wave 2 single adapter milestone (1–2 tech/magic adapters with established pattern) | 1 | 1 | 1 | 1 | 1 | **5** | **`DeepSeek-V4.1-Flash-1214`** (`high`) **or** **`Gemini Helium (High)`** |
| `m25` 3D Block-Model Ghost Preview + HUD Inspector + Jade compat (`Dist.CLIENT` rendering) | 1 | 2 | 1 | 2 | 2 | **8** | **`Gemini Neon (Medium)`** *(Antigravity single-model; `Dist.CLIENT` rendering craft)* |
| `m29` On-demand multiblock/spatial scanner + Lua `host.*` catalog & explicit place errors (spec locked with JUnit fixtures) | 1 | 1 | 1 | 2 | 1 | **6** | **`DeepSeek-V4.1-Flash-1214`** (`high–max`) *(alt: `Gemini Helium High`)* |
| `m30` Smart Survival Builder, decoupled A* scaffolding, 3D cavity planner, batch restock & anti-trap (spec locked with 6 JUnit fixture suites) | 2 | 2 | 1 | 2 | 1 | **8** | **`DeepSeek-V4.1-Flash-1214`** (`max` + separate diff review) **or** **`Gemini Neon (Medium)`** *(Antigravity single-model + `/compact`)* |
| `m11` Blueprint & Schematics Engine (20+ files, binary `.nbt`/`.litematic`/`.schem` parsers, `Dist.CLIENT` Ghost Preview, survival builder + checkpoints) | 2 | 2 | 2 | 2 | 2 | **10** | **Split into smaller milestones first**; if run together, **`Gemini Neon (High)`** single-model + `/compact` |
