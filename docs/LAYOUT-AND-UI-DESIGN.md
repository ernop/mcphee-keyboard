# McPhee Keyboard — Central Architecture, Layout & Redesign Plan

Status: **v2 Unified Plan (2026-12-11)** — incorporates `@ernop`'s design feedback, real
9,736-keystroke Pixel 9 Pro XL telemetry findings, and [Field-Test Issues `01`–`14`](issues/README.md).
This repository (`~/proj/mcphee-keyboard`) is the **central hub** for all keyboard
organization, product design, issue tracking, telemetry evaluation, and implementation work
(Android keyboard primary focus for now).

---

## 1. Core Principles (Settled)

1. **Zero 2-step "toolbox → tool" menus:** Never bury frequent actions behind an intermediate
   `Edit ▾` or `Tools ▾` expander. Frequent tools must be **1-tap direct** or **0-tap gestures**;
   full-block review/history lives in an explicit, 1-tap top-level mode/drawer (`McPhee Mode`,
   `Clip Drawer`, `Nav Pad`) that swaps in-place over the keys while leaving the host app visible.
2. **Zero horizontal jumping:** Every always-visible button sits at a permanent X coordinate.
   Contextual buttons never prepend left of static buttons ([Issue 06](issues/06-bottom-row-nav-crowding-and-top-bar-jump.md),
   [Issue 11](issues/11-midword-tap-kills-suggestions-and-analysis.md)).
3. **Absolute, deterministic behavior (no "only if fresh" mental tracking):** Never hide or
   surface clips/tools based on opaque recency timers. Rules must be 100% predictable by cursor
   state and field context.
4. **Built for heavy real-world garble (Space is NOT sacred):** Telemetry shows a **35.3%
   backspace-to-tap ratio** (2,174 backspaces / 6,160 taps) and chronic `v`/`b`/`n` ↔ Spacebar
   collisions. The decoder must treat Space as a noisy 27th key and score continuous 2D touch
   distances with correlated hand-drift tolerance — no rigid edit-2 or exact-split cliffs
   ([Issues 01, 04, 09, 14](issues/README.md)).
5. **Strict anti-garbage suggestion rule:** Never promote an unresolved/unverified new typo
   into autocomplete or context-boosted suggestions ([Issue 02](issues/02-context-cache-pollutes-suggestions.md)).
6. **Taller, thumb-friendly keys & willingness to break mainstream QWERTY habits:** Restore
   `key_height` from `44dp` back to `52–54dp` (bottom row `56dp`) and use aggressive ergonomics
   mainstream keyboards avoid (Spacebar drift-lock + trackpad, invisible per-key touch-center
   calibration, wider Spacebar, turning off Android's OS `Add to dictionary` popup).

---

## 2. Engine Architecture: 100% Native Kotlin (Completed 2026-12-11)

QuickJS (`quickjs-kt-android`, `quickjs-kt-jvm`, `mcphee.js`, `mcphee_bridge.js`, `typo.min.js`)
has been **completely retired** in favor of **100% native compiled Kotlin** (`HunspellDictionary.kt`
+ `McPheeEngine.kt` + `TapWordSuggester.kt` + `SwipeDecoder.kt`), running native ARM64 machine
code under ART with zero JNI marshaling overhead:

- **Init:** `616ms` → **`110ms`** (5.6× faster; parallel asset loading on `Dispatchers.Default`).
- **Full-block `analyze` cold:** `261ms` → **`4ms`** (65× faster); cached **`0ms`**.
- **Single-pass `analyzeForIme` cold:** `241ms` → **`8ms`** (30× faster); cached **`0ms`**.
- **Long Hunspell typo (`underilnes` → `underlines`):** `214ms` → **`6ms`** (35× faster).
- **Contextual/split checks (`walke`, `beauti ful`, `cuta ll`):** `22–46ms` → **`1–2ms`** (23× faster).
- **Zero JS native `.so` bloat** across all 4 ABIs, and all future full-block checks can share
  touch-coordinate streams and lexicon indexes directly in RAM.

*(Why Kotlin over C++/Rust NDK? ART AOT compiles Kotlin directly to ARM64 machine code with
0.2ms tap queries — 40× faster than a 120Hz frame — while avoiding NDK cross-compile toolchains
and per-keystroke JNI marshaling overhead.)*

---

## 3. Complete Tool Taxonomy & Clipboard Rules

| Category | Home | Key Rules |
|---|---|---|
| **Active-word completion & garble decoding** | Live Typing Strip (always above keys) | Works mid-word too ([Issue 11](issues/11-midword-tap-kills-suggestions-and-analysis.md)); never promotes unresolved typos; bigram next-word chips when between words. |
| **Word power tools** (`✕w`, `←✕`, `✕→`, `→|`, `Undo`, `Del`) | Fixed 1-tap `✕w` in Typing Mode + `⌫` swipe-left gesture + full row in `Nav` & `McPhee Mode` | `✕w` never shifts neighbors; `Undo` reverts last edit/fix/clear/LLM rewrite. |
| **Nav keys** (arrows, word jumps, Home/End, Select, Error jump) | Spacebar horizontal trackpad (0-tap!) + 1-tap `Nav` drawer | Drops duplicate `All/Copy/Cut`; adds `◀ Err` / `Err ▶` issue jumping ([Issue 07](issues/07-nav-duplicate-conflicting-clipboard-keys.md)). |
| **Paste & Full Clipboard History** | 1-tap `Paste` (current clip) + 1-tap `Clip` drawer (keeps **ALL** clips forever) | **Deterministic:** never time-gated ("only if fresh"). Smart preview shortening & hygiene (below). Never suggest unsuitable clips (e.g., never URL mid-word or in prose). |
| **Full-Block Review & Editing (`McPhee Mode`)** | 1-tap `[McPhee ! N]` enters dedicated Full-Text Edit Mode in-place | Start-to-finish issues, subtle `echo`/`obscure` repetitions, `Fix All`, `Fix Spaces`, `Caps`, `Origins`, `Dict`, `casual/normal/formal`, plus 1-tap `All`/`CopyAll`/`CutAll`/`Undo`/`◀ Err`/`Err ▶`. |
| **Weird-Space Cleanup** | Live (decoder) + 1-tap `Fix Spaces` in `McPhee Mode` | Live: missing spaces (`oiecebof`, `Ibjustvjee`), split words (`beauti ful`), double spaces, space before punctuation. Full-block: repeated spaces, NBSP/tabs from pastes, stray pre-punctuation spaces, missing post-punctuation spaces, trailing spaces. |
| **Personal Dictionary** | 1-tap inline `+Dict` chip + `Dict` tab in `McPhee Mode` | Confirmed working end-to-end (`McPheeEngine` + `TapWordSuggester` + `SwipeDecoder`). Disable/avoid Android's OS `Add to dictionary` popup (`McPheeSpellCheckerService`). |
| **Future: Personal Phrases** | `Phrases` tab inside `Clip` drawer + explicit shortcut chip in Live Strip | Same 1-tap insert muscle memory as past clips; explicit tap only (no silent expansion). |
| **Future: LLM Writing Tools** | Dedicated `AI` tab/launcher (visible once backend configured) | `Selection` vs `Full block` scope, configurable outer-prompt buttons, preview + 1-tap `Undo`, explicit error notices. |

### Smart Clipboard Shortening & Normalization Rules (Beyond Stripping `https://`)

1. **URL previews & aggregation:**
   - Strip redundant scheme & prefixes: `https://`, `http://`, `www.`, `m.` (mobile subdomain).
   - Strip noisy tracking parameters in previews (and offer clean-paste option): `utm_*`,
     `si`, `fbclid`, `gclid`, `ref_src`, `feature=shared`, X/Twitter `s`/`t` share tokens.
   - **Middle-truncate** long paths to keep **host + meaningful tail** (`github.com/…/KeyboardService.kt`
     instead of useless prefix truncation like `github.com/ernop/mcphee-keyb…`).
   - Normalize trailing `/` and tracking params when deduplicating, and group multiple clips
     from the same domain (`github.com (3)` expandable in the Clip drawer).
2. **Text & pasted-prose hygiene:**
   - Strip invisible clipboard junk in previews (and optionally on paste): zero-width spaces
     (`\u200B`), BOM (`\uFEFF`), and non-breaking spaces (`\u00A0` → regular space).
   - Collapse multi-line whitespace/tabs into compact `↵` / single-space preview lines; trim
     leading/trailing whitespace.
   - Show compact type/length badges (`URL`, `OTP`, `Code`, `Email`, `Phone`, `42w`) so you
     recognize clips at a glance without reading 80 characters.
3. **Deterministic context suitability:**
   - Never surface clipboard chips while `activeWord != null` (mid-word).
   - Prefer `OTP` / numeric codes in verification/number fields, `URL` clips in URL/empty fields,
     and text snippets in prose fields — strictly deterministic from field type + cursor state.

---

## 4. High-Level Layout: Two-Mode Architecture & 2-Row vs 3-Row Budget

On Pixel 9 Pro XL (`1008×2244` @ `360dpi` = **`448dp × 997dp`**), restoring taller keys
(`52dp` letter rows, `56dp` bottom row = `218dp` key grid) leaves generous vertical room:

| Header Option | Header Height | Total KB Height (`52dp` keys) | % of Pixel 9 Height | Trade-off |
|---|---|---|---|---|
| **Layout L1 (Recommended): 2-Row Direct Typing + Full-Text Edit Mode** | `92dp` (`46 + 46`) | `310dp` | **31.1%** | Zero 2-step menus: Row 1 holds 7 fixed 1-tap buttons (`McPhee !N`, `Nav`, `Clip`, `Paste`, `✕w`, `Copy`, `Clear`); Row 2 is 100% live word strip. `All`, `CutAll`, `Fix All`, `Fix Spaces`, `Caps`, `Origins`, `Dict`, `◀ Err/Err ▶` live 1-tap inside `McPhee Mode` (1 tap to enter/leave). |
| **Layout L2: 3-Row Power Header + Full-Text Edit Mode** | `132dp` (`42 + 44 + 46`) | `350dp` | **35.1%** | Even `All`, `Cut`, `Undo`, `←✕`, `✕→`, `→|` stay 1-tap visible during normal typing (Row 1: Mode Dock, Row 2: Permanent Edit/Word Power Bar, Row 3: Live Word Strip). Costs `40dp` (+4% screen) for zero mode-switching on field/word edits. |

### Unconventional Personal-Keyboard Ergonomics (Breaking Mainstream QWERTY Habits)

Because this keyboard is built for one user, we can adopt high-leverage ergonomics mainstream
keyboards refuse to ship:

1. **Restore taller keys (`52–54dp` letters, `56dp` bottom row):** Reverts the `44dp` shrink
   from `a3a4477` that caused chronic vertical slips.
2. **Lock Spacebar touches against upward drift ([Issue 14](issues/14-spacebar-drag-mutates-to-vbn.md)):**
   Telemetry proved **28 presses** (including **9.0% of all `'b'` taps**) started inside the
   Spacebar band (`y > 3.125`) and mutated into `b`/`v`/`n` via `ACTION_MOVE`. Locking Spacebar
   down-events so vertical roll can NEVER become a letter eliminates a major source of garble.
3. **0-tap gestures on existing keys:**
   - **Spacebar horizontal drag → cursor trackpad** (fine cursor placement without opening `Nav`).
   - **Backspace (`⌫`) swipe-left → delete whole word (`✕w`)** (even faster than reaching Row 1).
4. **6-key bottom row with `5.0u–5.8u` Spacebar:** Move `Nav` off the bottom row to Row 1
   (fixes `,` ↔ `Nav` mis-taps in [Issue 06](issues/06-bottom-row-nav-crowding-and-top-bar-jump.md)
   and expands Space to `4.9–5.0u`; optionally relocating forward `Del` expands Space to `5.8u`
   cleanly spanning `c v b n m`).
5. **Per-key 2D Voronoi touch adaptation from telemetry (implemented as 3-way option):**
   `TouchCalibration` computes a 2D Power-Diagram (weighted Voronoi) tessellation over all 26
   letters from local `mcphee_telemetry.db` while anchoring `SwipeCoordMapper` to fixed uniform
   key rects (anti-runaway invariant). User picks **Standard (uniform)**, **Invisible hitboxes**
   (uniform keycaps + 2D Voronoi tap zones), or **Visible adaptive keys** (2D morphed rounded
   polygon borders across horizontal, vertical, and diagonal neighbors + subtle thumb-landing
   dots + 1:1 WYSIWYG hitboxes) in `SettingsActivity`.
6. **Turn off Android's OS `Add to dictionary` popup (implemented):** `deploy.sh --full` sets
   `spell_checker_enabled 0` and `SettingsActivity` recommends keeping Android's system spell
   checker OFF so Gboard and Android's hardcoded `"Add to dictionary"` popup never interfere.

---

## 5. Detailed Plan: Eliminating All Hard Limits (Continuous Space-Agnostic Touch-Cloud Decoder)

Current `TapWordSuggester` fails on `oiecebof` → `piece of`, `Ibjustvjee` → `I just need`,
`ragibfs` → `ratings`, and `rhabj` → `thank` because of three hard-coded cliffs:
1. Hard substitution/edit caps (`maxDiffs = 2`, `OSA <= 2`).
2. Spacebar treated as an infallible delimiter, and split logic requiring exact/edit-0 halves.
3. Raw `(x, y)` coordinates wiped at every Space and ignored whenever >2 letters differ.

### 4-Stage Native Kotlin Replacement Plan (Target: `< 1.0ms` per tap)

1. **Stage 1 — Touch Physics & Rolling Stream (`TapStreamBuffer`):**
   - Lock Spacebar down-events against upward `ACTION_MOVE` mutation into `v`/`b`/`n` ([Issue 14](issues/14-spacebar-drag-mutates-to-vbn.md)).
   - Keep a rolling ring buffer of the last ~24 raw touches `(downX, downY, upX, upY, durationMs, committedChar)`
     **across Space boundaries** instead of clearing on Space.
   - Calibrate per-key Gaussian centers `(μ_x[k], μ_y[k], σ_x[k], σ_y[k])` from telemetry.
2. **Stage 2 — Continuous 27-Key Emission + Correlated Hand-Drift Scoring (Kills Edit-2 Cliff):**
   - Treat **Space as key #27** with its real spatial band (`y = 3.75`, `x ∈ [2.2..7.8]`). Every
     touch `t_i` emits continuous Gaussian log-likelihood `E(t_i | k)` for `a..z` AND `SPACE`.
   - Replace `if (diffs > 2) break` with **cumulative spatial cost pruning** (`totalCost > beamBudget`).
   - Add **word-level correlated drift compensation:** for candidate word `w` of length `L`,
     estimate shared thumb drift `(Δx*, Δy*) = clamp(mean(t_i - center(w_i)), ±0.85)` and score
     `driftPenalty(Δx*, Δy*) + Σ ||t_i - (center(w_i) + Δ*)||²`. When 3–4 adjacent keys shift
     together (`ragibfs` → `ratings`, `rhabj` → `thank`), residual error collapses and the word wins.
3. **Stage 3 — Unified Flat-Trie Beam Phrase Decoder (Kills Sacred Space & Exact-Half Rules):**
   - Build a flat primitive `IntArray` prefix trie over `en-30k` + contractions + custom words
     (~75k nodes, ~2MB RAM, <15ms init).
   - Advance a beam of `K = 32` hypotheses across `t_0..t_{n-1}` with **5 unified transitions**
     (no separate exact-split hacks!):
     1. **Letter advance:** step trie to child `c` paying `E(t_i | c)` (any number of slips!).
     2. **Word boundary (noisy Space):** from any word-end trie node, pay bigram LM cost
        `SwipeBigramTable(prevWord, word)` and jump to trie root via EITHER `E(t_i | SPACE)`
        (recovers low `b`/`v`/`n` hits like `oiecebof` → `piece of`, `Ibjustvjee` → `I just ...`)
        OR zero-touch missed-space penalty `λ_miss_space` (recovers `thequick`, `readyti`).
     3. **Extra touch / drag-typo / accidental space skip:** skip `t_i` with penalty `λ_del`
        (discounted when `t_i` is an accidental Space mid-word like `beauti ful` → `beautiful`
        or right next to `t_{i-1}` like `ggreat`).
     4. **Dropped letter:** advance trie one child without consuming `t_i` (`λ_ins`, recovers `abou`, `walke`).
     5. **Adjacent transposition:** lookahead swap `(t_i, t_{i+1})` (`λ_trans`, recovers `oshuld`, `teh`).
   - **Performance budget:** `L <= 16` × `K = 32` × ~5 top transitions ≈ 2,500 primitive array ops
     → **`~0.4–1.0ms` in native Kotlin**.
4. **Stage 4 — Anti-Garbage Filter & Confidence Calibration:**
   - Never insert unresolved/unknown tokens into `cachedContextWords` or autocomplete ([Issue 02](issues/02-context-cache-pollutes-suggestions.md)).
   - Auto-commit only when `best` is a verified dictionary/custom phrase AND beats runner-up by
     a calibrated margin; otherwise offer top 3–4 candidates as 1-tap chips in the Live Strip.

---

## 6. Evolving Cross-Device Telemetry Architecture (Android + PC)

Telemetry evaluation is a **living foundation that evolves with the data**, not a frozen script:

- **Android collector (`mcphee_telemetry.db`):** Pre-Send `final_text` retention fixed
  (2026-12-11) so chat/search apps that clear the box on Send no longer drop typed text.
  Baseline (`eval/data/latest.db`): `35.3%` backspace-to-tap ratio (`2,174 / 6,160`, vs typical
  smartphone `10–15%`).
- **PC collector (`~/proj/mybrowser/utilities/pc-typing-telemetry/`):** Hardened `evdev`
  service (`mcphee-pc-telemetry.service`, `User=ef`, `SupplementaryGroups=input`, `UMask=0077`)
  capturing microsecond hold/flight/rollover timings, full keystreams, and auto-mined
  `edit_episodes` (`erased_text` → `retyped_word`) into private `0600` SQLite, with `ScrollLock`
  instant privacy pause and side-by-side Android comparison (`eval_pc_telemetry.py`).
- **How evaluation will grow over time:**
  1. **Now (v1 descriptive):** Backspace rates, Spacebar leakage, true per-key `(dx, dy)` bias,
     and mined revert/erase pairs across Android + PC.
  2. **Next (v2 offline replay A/B harness):** Replay historical raw `(x, y)` touch streams
     through old vs new decoders to measure exact top-1 / top-3 recovery and simulated backspace
     reduction before deploying changes.
  3. **Later (v3 rolling drift & personal model training):** Track weekly trends per app/device,
     cluster newly emerging typo patterns, auto-fit per-key Gaussian hit boxes & confusion
     matrices, and train lightweight personal language/reranking models across Android + PC.

---

## 7. Unified Execution Roadmap (Tracks A, B, C)

### Completed (2026-12-11)
- [x] **100% Native Kotlin engine cutover:** Retired QuickJS/`mcphee.js`; `65×` faster cold analysis (`4ms`), `35×` faster Hunspell (`6ms`), `38/38` tests passing.
- [x] **Android pre-Send telemetry fix:** Retain last non-empty session text before Send/Enter clears the field.
- [x] **PC full-typing telemetry service built & dry-run verified** in `mybrowser/utilities/pc-typing-telemetry/`.
- [x] **3-way Adaptive Touch Calibration (`Standard` / `Invisible hitboxes` / `Visible adaptive keys`):** Live on-device calibration from `mcphee_telemetry.db` with fixed-canonical anti-runaway anchoring.
- [x] **Android system spell checker disabled:** Set `spell_checker_enabled 0` on Pixel 9 Pro XL, updated `deploy.sh --full`, and flipped `SettingsActivity` status to recommend OFF.

### Track B0 — Immediate High-Impact Bugs & Ergonomics (Zero UI-Decision Blockers)
1. **[Issue 14](issues/14-spacebar-drag-mutates-to-vbn.md):** Lock Spacebar down-touches against
   upward `ACTION_MOVE` mutation into `v`/`b`/`n` + add Spacebar horizontal cursor trackpad.
2. **[Issue 13](issues/13-search-enter-inserts-newline.md):** Fix `handleEnter()` so explicit
   `IME_ACTION_SEARCH`/`GO`/`NEXT`/`PREVIOUS` triggers `performEditorAction()` even when
   `TYPE_TEXT_FLAG_MULTI_LINE` is set.
3. **Restore taller keys:** Change `key_height` from `44dp` back to `52dp` (bottom row `56dp`).
4. **[Issue 02](issues/02-context-cache-pollutes-suggestions.md) & [Issue 10](issues/10-uncaught-single-letter-and-contraction-slips.md):**
   Stop polluting `cachedContextWords` with unverified/partial prefixes; catch standalone `s` → `a`
   and contextual `id` → `I'd`.

### Track A1 — Stationary Direct Chrome, Full-Text Edit Mode & Smart Clip Drawer (`Issues 03, 05, 06, 07, 08, 11, 12`)
1. Implement zero-jump direct header (chosen **L1 2-Row** or **L2 3-Row** — zero 2-step toolboxes)
   with 1-tap `McPhee Mode` toggle, 1-tap `Clip` drawer, 1-tap `Paste`, 1-tap `✕w`, and 6-key
   bottom row (`5.0u` Spacebar).
2. Dedicate Live Typing Strip strictly to active word (including mid-word cursor), bigram
   next-word prediction, and inline 1-tap `+Dict`; remove false green `✓` and unsuitable clips.
3. Upgrade `Clip` drawer: keep ALL clips, apply smart URL/text shortenings (strip scheme/`www.`/`m.`/tracking params, middle-truncate paths, domain aggregation, invisible-char hygiene), deterministic rules only.
4. Upgrade `McPhee Mode` (Full-Text Edit drawer): add `Fix Spaces`, direct `All/CopyAll/CutAll/Undo`,
   `◀ Err/Err ▶` jumping, and tap-to-jump on unfixable issues.
5. Upgrade `Nav` pad: drop duplicate `All/Copy/Cut`, add `◀ Err/Err ▶` and `[←✕][✕w][✕→][→|]` row.

### Track B1 — Continuous Space-Agnostic Touch-Cloud Decoder (`Issues 01, 04, 09`)
1. `TapStreamBuffer` (rolling `(x, y)` touch history across Space boundaries).
2. Flat-trie 27-key Gaussian + correlated hand-drift beam decoder (Section 5 Stages 1–4).
3. Offline replay harness over pulled `eval/data/*.db` + per-key hit-center calibration.

### Track A2 & C — Phrases, LLM Tools & Cross-Device Unification
1. Add `Phrases` tab to `Clip` drawer + explicit shortcut chips in Live Strip.
2. Phase 5 explicit LLM Writing Tools inside `McPhee Mode` (`AI` tab) with preview & Undo.
3. Unify Android + PC telemetry analysis and personal typo/vocabulary adaptation.
