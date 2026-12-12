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

## 2. Engine Architecture: JS (QuickJS) vs Native Kotlin

**Question:** Are we required to use JavaScript (`mcphee.js` in QuickJS), and is it fast enough
given our current focus on the Android keyboard?

- **Not required.** QuickJS was chosen originally to share `mcphee.js` verbatim with the web
  app (`../mcphee`) with zero rule drift.
- **Speed reality (measured):**
  - **Live typing / spatial decoding / real-time autocorrect: JS is NOT fast enough** and
    cannot see raw `(x, y)` touch coordinates (`~600ms` init, `~230ms` cold pass, `~214ms` on a
    long Hunspell typo, and misses 3-slip typos like `ragibfs` completely). `TapWordSuggester`
    (`0.2ms`) and `SwipeDecoder` (`0.6ms`) are already native compiled Kotlin.
  - **Full-block review (`McPhee Mode`):** Single-pass cached `analyzeForIme` (`0ms` repeat,
    `~230ms` cold off-UI-thread) is acceptable asynchronously, though slower than native Kotlin.
- **Architectural options:**
  - **Option K1 (Recommended now — Native Kotlin Core + QuickJS Full-Block Review):** Put **100%**
    of live typing, continuous space-agnostic touch-cloud decoding, weird-space live fixes,
    next-word prediction, personal dictionary lookup, clipboard/phrases, and `Fix Spaces` in
    compiled Kotlin (`<1–2ms`). Keep `mcphee.js` *strictly* for asynchronous Full-Text Edit Mode
    (subtle echo/obscure repetitions, caps style, Anglo-Saxon origins, deep Hunspell fallback).
  - **Option K2 (Full Native Kotlin — Retire QuickJS later if Android stays sole focus):**
    Port the remaining full-block rules (repetitions, caps, origins, word lookup) into Kotlin
    and delete `quickjs-kt`. Gains: `~50ms` cold startup (12× faster), `~5–15ms` full-block
    checks (20× faster), smaller APK, removes `compileSdk 37.2` constraint, and lets full-block
    review use touch history directly. Costs: diverges from web `../mcphee` unless web is paused.

---

## 3. Complete Tool Taxonomy & Clipboard Rules

| Category | Home | Key Rules |
|---|---|---|
| **Active-word completion & garble decoding** | Live Typing Strip (always above keys) | Works mid-word too ([Issue 11](issues/11-midword-tap-kills-suggestions-and-analysis.md)); never promotes unresolved typos; bigram next-word chips when between words. |
| **Word power tools** (`✕w`, `←✕`, `✕→`, `→|`, `Undo`, `Del`) | Fixed 1-tap `✕w` in Typing Mode + `⌫` swipe-left gesture + full row in `Nav` & `McPhee Mode` | `✕w` never shifts neighbors; `Undo` reverts last edit/fix/clear/LLM rewrite. |
| **Nav keys** (arrows, word jumps, Home/End, Select, Error jump) | Spacebar horizontal trackpad (0-tap!) + 1-tap `Nav` drawer | Drops duplicate `All/Copy/Cut`; adds `◀ Err` / `Err ▶` issue jumping ([Issue 07](issues/07-nav-duplicate-conflicting-clipboard-keys.md)). |
| **Paste & Full Clipboard History** | 1-tap `Paste` (current clip) + 1-tap `Clip` drawer (keeps **ALL** clips forever) | **Deterministic:** never time-gated ("only if fresh"). Strip `https://`/`http://`/`www.` from URL previews; aggregate/group repeated URLs by domain. Never suggest unsuitable clips (e.g., never URL mid-word or in prose). |
| **Full-Block Review & Editing (`McPhee Mode`)** | 1-tap `[McPhee ! N]` enters dedicated Full-Text Edit Mode in-place | Start-to-finish issues, subtle `echo`/`obscure` repetitions, `Fix All`, `Fix Spaces`, `Caps`, `Origins`, `Dict`, `casual/normal/formal`, plus 1-tap `All`/`CopyAll`/`CutAll`/`Undo`/`◀ Err`/`Err ▶`. |
| **Weird-Space Cleanup** | Live (decoder) + 1-tap `Fix Spaces` in `McPhee Mode` | Live: missing spaces (`oiecebof`, `Ibjustvjee`), split words (`beauti ful`), double spaces, space before punctuation. Full-block: repeated spaces, NBSP/tabs from pastes, stray pre-punctuation spaces, missing post-punctuation spaces, trailing spaces. |
| **Personal Dictionary** | 1-tap inline `+Dict` chip + `Dict` tab in `McPhee Mode` | Confirmed working end-to-end (`McPheeEngine` + `TapWordSuggester` + `SwipeDecoder`). Disable/avoid Android's OS `Add to dictionary` popup (`McPheeSpellCheckerService`). |
| **Future: Personal Phrases** | `Phrases` tab inside `Clip` drawer + explicit shortcut chip in Live Strip | Same 1-tap insert muscle memory as past clips; explicit tap only (no silent expansion). |
| **Future: LLM Writing Tools** | Dedicated `AI` tab/launcher (visible once backend configured) | `Selection` vs `Full block` scope, configurable outer-prompt buttons, preview + 1-tap `Undo`, explicit error notices. |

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
5. **Invisible per-key touch-center calibration from telemetry:** Shift each key's hidden hit
   center toward `@ernop`'s measured `(mean_dx, mean_dy)` (e.g., Row 1 averages `-0.13` high,
   `p` averages `-0.26` left, `q` averages `+0.33` right) while keeping visual labels aligned.
6. **Turn off Android's OS `Add to dictionary` popup:** Make `McPheeSpellCheckerService`
   opt-out/disabled so tapping words never triggers Android's useless system dictionary popup.

---

## 5. Continuous Space-Agnostic Touch-Cloud Decoder (Built for Garble)

Current `TapWordSuggester` fails on `oiecebof` → `piece of`, `Ibjustvjee` → `I just ...`,
`ragibfs` → `ratings`, and `rhabj` → `thank` because of three structural flaws:
1. Hard edit caps (`maxDiffs = 2`, `OSA <= 2`).
2. Spacebar treated as an infallible hard word separator.
3. Raw `(x, y)` coordinates discarded after each Space or when >2 letters differ.

**New Native Kotlin Decoder Design (Track B):**
- **Rolling touch buffer:** Keep the last ~20 raw `(x, y, down/up)` touch events across Space
  boundaries instead of wiping on Space.
- **27-key continuous spatial model (Space = key #27):** Score every tap against all 26 letters
  AND the Spacebar band using a 2D Gaussian calibrated from `@ernop`'s telemetry (including
  per-key bias + variance). A low `b`/`v`/`n` tap naturally carries probability mass for *both*
  that letter and Space.
- **Correlated hand-drift model:** Allow a small shared `(Δx, Δy)` word-level offset so 3–4
  consistently shifted adjacent hits (`ragibfs` → `ratings`, `rhabj` → `thank`) score cleanly
  with zero hard edit-2 rejection cliff.
- **Unified beam / Viterbi phrase search:** Simultaneously explores substitutions (any count,
  continuous distance cost), insertions, deletions, transpositions, missing spaces (multi-word
  splits), and accidental extra spaces (merges) weighted by `en-30k` + `en-bigrams` + personal
  dictionary priors.
- **Anti-garbage filter:** Unresolved unknown strings are NEVER inserted into `cachedContextWords`
  and NEVER boosted as autocomplete candidates.

---

## 6. Continuous Telemetry Loop ("Now and Forever")

Real typing data is already flowing into `mcphee_telemetry.db` on the Pixel 9 Pro XL
(`851` sessions, `9,736` key events, `640` correction events as of 2026-12-11).

**Permanent analysis & improvement pipeline:**
1. **Pull:** `./scripts/pull-telemetry.sh` copies the DB privately to gitignored `eval/data/latest.db`
   and runs `scripts/eval-telemetry.py`.
2. **Diagnose (now fixed & expanded in `eval-telemetry.py`):**
   - True `SwipeGeometry` per-key `(mean_dx, mean_dy, radius_sd)` bias map.
   - Spacebar-band leakage into `z/x/c/v/b/n/m`.
   - Backspace-to-tap ratio, auto-correct survival, tap-suggestion rank curve, and ignored/reverted clusters.
3. **Fix telemetry blind spots (upcoming):**
   - Currently only 40 of 96 keystroke sessions retain `final_text` because chat apps clear the
     compose box when pressing Send *before* `onFinishInputView()` fires. Add periodic/pre-clear
     text snapshots (still skipping passwords & Direct Boot) AND add a session-keystroke
     reconstructor to `eval-telemetry.py` so every typed burst can be audited.
4. **Close the loop:** Export mined failures via `--export-cases`, convert real garbled bursts
   (with their real `(x, y)` tap traces!) into automated `TypingEvalSuiteTest` cases, re-tune
   decoder weights & per-key hit offsets, and measure backspace-ratio drop on the next pull.

---

## 7. Unified Execution Roadmap (Tracks A, B, C)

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
5. **Disable OS dictionary popup:** Stop Android system `Add to dictionary` popups cleanly.

### Track A1 — Stationary Direct Chrome, Full-Text Edit Mode & Clip Drawer (`Issues 03, 05, 06, 07, 08, 11, 12`)
1. Implement zero-jump direct header (chosen **L1 2-Row** or **L2 3-Row** — zero 2-step toolboxes)
   with 1-tap `McPhee Mode` toggle, 1-tap `Clip` drawer, 1-tap `Paste`, 1-tap `✕w`, and 6-key
   bottom row (`5.0u` Spacebar).
2. Dedicate Live Typing Strip strictly to active word (including mid-word cursor), bigram
   next-word prediction, and inline 1-tap `+Dict`; remove false green `✓` and unsuitable clips.
3. Upgrade `Clip` drawer: keep ALL clips, strip `https://`/`http://`/`www.` from URLs, group
   repeated URLs by domain, deterministic rules only.
4. Upgrade `McPhee Mode` (Full-Text Edit drawer): add `Fix Spaces`, direct `All/CopyAll/CutAll/Undo`,
   `◀ Err/Err ▶` jumping, and tap-to-jump on unfixable issues.
5. Upgrade `Nav` pad: drop duplicate `All/Copy/Cut`, add `◀ Err/Err ▶` and `[←✕][✕w][✕→][→|]` row.

### Track B1 — Continuous Space-Agnostic Touch-Cloud Decoder (`Issues 01, 04, 09`)
1. Rolling `(x, y)` tap buffer across Space boundaries.
2. Continuous 27-key Gaussian + correlated hand-drift beam decoder (removes edit-2 cliff and
   handles `oiecebof` → `piece of`, `Ibjustvjee`, `ragibfs` → `ratings`, `rhabj` → `thank`).
3. Per-key invisible hit-center calibration from `eval-telemetry.py`.

### Track A2 & C — Phrases, LLM Tools, Telemetry Capture & Optional Full-Kotlin Cutover
1. Fix pre-Send telemetry text capture + keystroke-session reconstructor in `eval-telemetry.py`.
2. Add `Phrases` tab to `Clip` drawer + explicit shortcut chips in Live Strip.
3. Phase 5 explicit LLM Writing Tools inside `McPhee Mode` (`AI` tab) with preview & Undo.
4. Re-evaluate Option K2 (retiring QuickJS for 100% native Kotlin) once Track B1 is live.
