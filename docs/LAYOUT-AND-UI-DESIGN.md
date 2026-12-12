# McPhee Keyboard — Tool Taxonomy, High-Level Layout & UI Design Plan

Status: **Draft design plan for `@ernop` review** (2026-12-11).
Consolidates real-device findings from [Field-Test Issue Pages](issues/README.md) (`01`–`12`)
and long-term capabilities from [PLAN.md](../PLAN.md) into one coherent button taxonomy,
spatial layout, and phased implementation plan.

---

## 1. Design Principles

1. **Zero horizontal jumping (muscle-memory invariance):** Always-available launchers and
   primary tools occupy fixed horizontal slots. Contextual controls never prepend left of
   static buttons ([Issue 06](issues/06-bottom-row-nav-crowding-and-top-bar-jump.md),
   [Issue 11](issues/11-midword-tap-kills-suggestions-and-analysis.md)).
2. **Strict lane separation ("typing now" vs "whole-block review & tools"):** Active-word
   completions/corrections never compete on the same strip with earlier-message McPhee
   issues or clipboard chips ([Issue 03](issues/03-strip-contention-active-vs-prior.md),
   [Issue 05](issues/05-false-green-check-and-clipboard-takeover.md)).
3. **One unambiguous edit scope (no conflicting duplicates):** Never show two buttons with
   identical labels (`Copy`, `Cut`, `All`) that operate on different scopes (selection vs
   whole field) ([Issue 07](issues/07-nav-duplicate-conflicting-clipboard-keys.md)).
4. **Honest status signals:** Never show a green `✓` when the host field is unreadable,
   analysis has not run, or the only text is an unrecognized active word
   ([Issue 05](issues/05-false-green-check-and-clipboard-takeover.md),
   [Issue 08](issues/08-search-field-blind-state-and-empty-chrome.md),
   [Issue 11](issues/11-midword-tap-kills-suggestions-and-analysis.md)).
5. **Fixed 2-row ceiling with a pluggable drawer bay:** Every current and future tool
   category (Clipboard, Phrases, McPhee Review, Nav, LLM Writing) fits inside a fixed
   2-row header (`~86dp`, collapsing to 1 row in single-line search boxes) plus a
   key-height drawer bay (`~220dp`) that replaces the QWERTY grid in place.

---

## 2. Complete Button & Feature Taxonomy

Grouped by user intent and mapped to interaction frequency:

- **Tier 0 (Every keystroke, inline):** Live Typing Strip (Row 2).
- **Tier 1 (Every sentence / edit, 1 tap, fixed slot):** Top Command & Quick-Tools Bar (Row 1).
- **Tier 2 (Multi-step / review / history, 1 tap open + 1 tap act):** Keyboard Drawer Bay.
- **Tier 3 (Rare config / bulk management, 2 taps):** Drawer headers & Settings activity.

### A. Predictive Text & Active-Word Fixing (Tier 0 — Live Typing Strip)
- **Active-word completions & typo fixes:** Spatial tap recovery, length-changing &
  multi-edit typos, contractions (`im` → `I'm`, `id` → `I'd`), prefix completions, and
  mid-word cursor replacement (keeps working when tapping inside a word, fixing
  [Issue 11](issues/11-midword-tap-kills-suggestions-and-analysis.md)).
- **Post-commit swap / instant revert:** Right after Space, autocorrect, or swipe commit,
  surface `[↶ orig]` + runner-up word alternatives for one-tap recovery.
- **Next-word prediction:** After a word boundary (when no active word is being typed),
  offer 3–4 bigram/personal next-word chips instead of dead `"McPhee ready"` text
  ([Issue 08](issues/08-search-field-blind-state-and-empty-chrome.md)).

### B. Word Power Tools (Tier 1 fixed + Tier 2 Nav pad)
- **Delete whole word (`✕w`):** Fixed-slot one-tap button on Row 1 (dims when cursor is
  not on a word instead of vanishing and shifting neighbors).
- **Directional word chop & jump (`←✕`, `✕→`, `→|`):** Delete before cursor in word,
  delete after cursor in word, jump to end of word — accessed via long-press on `✕w`
  and permanently laid out on their own row inside the `Nav` pad (eliminating the
  4-button mid-word horizontal jump).
- **One-step Undo (`↶`):** Reverts last autocorrect, backward fix, word delete, `Clear`,
  `Fix all`, `Fix spaces`, or LLM rewrite.
- **Character delete (`⌫` hold-repeat + forward `Del`):** Stay on QWERTY / Symbols / Nav.

### C. Navigation & Selection Keys (Tier 1 launcher + Tier 2 Nav Pad)
- **Launcher moved off QWERTY bottom row to Row 1:** Eliminates the `,` ↔ `Nav` collision
  ([Issue 06](issues/06-bottom-row-nav-crowding-and-top-bar-jump.md)) and widens the
  Spacebar to cut `v`/`b`/`n` spacebar misses ([Issue 04](issues/04-multi-word-spacebar-miss-chain.md)).
- **Nav Pad controls:** Character arrows (`← ↑ ↓ →`), word jumps (`◀ Word`, `Word ▶`),
  line edges (`Home`, `End`), sticky `Select` toggle, and **issue jumping (`◀ Err`, `Err ▶`)**
  to jump straight to unfixable McPhee typos without manually hunting with arrows
  ([Issue 07](issues/07-nav-duplicate-conflicting-clipboard-keys.md)).

### D. Field & Selection Edit Fast Tools (Tier 1 contextual mode — single source of truth)
- **Controls:** `All`, `Copy`, `Cut`, `Paste`, `Clear`.
- **Single-scope rule:**
  - When a text selection exists, Row 1 automatically switches to **Selection Edit mode**
    (`Sel`: `Copy`, `Cut`, `Paste`, `Clear`, `All` — acting strictly on the selection).
  - When no selection exists, whole-field actions (`All`, `Copy all`, `Cut all`, `Clear`)
    live behind one explicit `[Edit]` toggle on Row 1 (or in the Nav header) with explicit
    whole-field labels — never duplicated with conflicting meanings across two stacked bars.

### E. Paste Fast Tools & Full Clipboard History (Tier 1 quick paste + Tier 2 drawer)
- **Instant current-clip insert (`Paste`):** Fixed one-tap `Paste` action on Row 1 (or
  one-tap clipboard pill on Row 2 *only* when idle/empty right after a new copy — never
  while typing a word, fixing [Issue 05](issues/05-false-green-check-and-clipboard-takeover.md)).
- **Clipboard Drawer (`Clip`):** One-tap launcher on Row 1 opening the key-height drawer:
  - Current clipboard pinned at top with 1-tap insert.
  - Scrollable past history (recent + pinned filter), inline search, pin/delete controls,
    and jump to full-screen `ClipboardHistoryActivity`.

### F. Full-Block Analysis & Subtle Start-to-Finish Review — McPhee (Tier 1 badge + Tier 2 drawer)
- **Status badge (`McPhee`) on Row 1:** Always fixed on the far left showing honest state:
  - `✓` (green): full block analyzed and clean.
  - `! N` (amber/red): `N` unresolved issues in the message (misspellings, weird spaces,
    style/repetitions, caps).
  - `•` / `?` (neutral): field unreadable, disabled (password), or active word unchecked.
- **Idle quick-fix bridge:** When cursor pauses after a boundary (not mid-word) and McPhee
  has a nearest backward fix (`walke → walked`), Row 2 offers a single non-intrusive
  `Fix` pill that yields instantly when the next letter is typed.
- **McPhee Review Drawer (full start-to-finish block workflow):**
  - Header: `[Keys]` `[casual | normal | formal]` `[↻]` `[Fix all]` `[⚙]`
  - **Issues tab:** Ordered start-to-finish list of misspellings, context/Viterbi swaps,
    weird-space fixes, culture/caps issues, and subtle `echo`/`obscure` repetitions.
    Every card supports 1-tap `Fix`, `Jump` (even for unfixable typos like `oiecebof`),
    `+Dict`, `Ignore`, and `Not rare` / `Dismiss repeat`.
  - **Caps tab:** Sentence capitalization consistency report + 1-tap style conversion.
  - **Origins tab:** Subtle Anglo-Saxon vs Latinate word-choice review.
  - **Dict tab:** Manage personal dictionary, ignored words, and not-rare words.

### G. Weird-Space Cleanup (Tier 0 live + Tier 2 full-block tool)
- **Live while typing:**
  - Recover missing spaces (run-ons like `thequick` → `the quick`, `oiecebof` → `piece of`,
    `inbthe` → `in the`).
  - Merge accidental mid-word spaces (`beauti ful` → `beautiful`).
  - Collapse double spaces (`  ` → ` `) and flag stray spaces before punctuation (`word ,`).
- **Full-block "Fix spaces" action:**
  - Dedicated one-tap **Spaces** cleanup button inside the McPhee Review drawer (and
    included in `Fix all`) that normalizes the whole block with one-tap `Undo`:
    1. Repeated ASCII spaces (`  +` → ` `).
    2. Exotic whitespace from pastes (NBSP `\u00A0`, zero-width/stray tabs).
    3. Stray space before punctuation (`word ,` / `word .` / `word ?`) and missing space
       after sentence punctuation (`hello.World`, excluding URLs/decimals/domains).
    4. Stray leading/trailing line spaces.

### H. Personal Dictionary Usage (Tier 0 inline + Tier 2 Dict tab)
- **Low-friction inline learn:** When an unknown word is active in Row 2 or flagged in the
  McPhee strip/drawer (e.g., `pickleball` in [Issue 12](issues/12-modern-dict-gap-and-learn-friction.md)),
  expose a direct `+Dict` (permanent) and `Ignore` (session/field) action via long-press
  or compact action pill — immediately updating both `McPheeEngine` and `TapWordSuggester`.
- **Management & sync:** View/add/remove custom, ignored, and not-rare words in the
  McPhee `Dict` tab; Phase 4 syncs these sets across phone, Linux, and Windows.

### I. Future: Personal Phrases & Snippets (Tier 0 trigger + Tier 2 drawer tab)
- **Browse & 1-tap insert:** Second tab (`Phrases`) inside the `Clip` drawer (`Clips | Phrases`),
  using the same 1-tap insert and search flow as clipboard history (grouped by tag/pinned:
  greetings, addresses, links, frequent replies).
- **Optional trigger expansion:** Typing a short user-defined trigger (e.g., `;addr` or
  custom shortcut) surfaces the expanded phrase as a bold chip in Row 2 (explicit tap to
  insert, never silent expansion).

### J. Future: LLM Writing Tools (Tier 1 launcher + Tier 2 AI drawer — Phase 5)
- **Launcher:** Dedicated `AI` slot in Row 1 (shown once a local or remote LLM backend is
  configured in `settings.json` / Settings; hidden until configured so zero dead buttons
  appear).
- **AI Drawer (key-height bay):**
  - Explicit scope switch: `Selection` (default when text is selected) vs `Full block`.
  - Configurable outer-prompt buttons (`Tighten`, `Fix flow`, `Casual`, `Formal`,
    `Bulletize`, `Reply`, plus custom prompts).
  - Explicit result preview with `Apply`, `Retry`, and `Cancel`, plus one-tap `Undo` after
    applying and visible inline error messages on failure (zero silent fallbacks).

---

## 3. High-Level Layout Architecture

### Recommended Structure: Fixed 2-Row Header + Unified Drawer Bay + 6-Key Bottom Row

```text
┌──────────────────────────────────────────────────────────┐
│ ROW 1: Top Command & Quick-Tools Dock (42dp, NEVER JUMPS)│
│  [McPhee !2] [Nav] [Clip] [AI*]  │  [✕w] [Paste] [Edit]  │
│  *(Selection active → auto-swaps to: [Sel: Copy Cut Paste Clear])│
│  *(Edit tapped → swaps to: [←] [All] [CopyAll] [CutAll] [Clear]) │
├──────────────────────────────────────────────────────────┤
│ ROW 2: Live Typing Strip (44dp, CURRENT CURSOR MOMENT)   │
│  Typing word:  [been]  [bug]  [by]  [+Dict*]             │
│  After Space:  [↶ orig] [alt1] [alt2]  OR next-word chips│
│  Idle w/ fix:  [Fix: walke → walked] [walk] [walker]     │
│  Idle w/ clip: [📋 Paste: "https://..."] (only if fresh) │
├──────────────────────────────────────────────────────────┤
│ KEY / DRAWER BAY (~220dp, swapped in-place by Row 1)     │
│                                                          │
│  Default: QWERTY (6-key bottom row — wider Spacebar)     │
│    q  w  e  r  t  y  u  i  o  p                          │
│     a  s  d  f  g  h  j  k  l                            │
│    ⇧  z  x  c  v  b  n  m  ⌫                             │
│    [?123] [ , ] [     Space (4.9u)     ] [ . ] [Del] [↵] │
│                                                          │
│  Drawer 1 (McPhee): [Keys][cas|nor|for][↻][Spaces][FixAll][⚙]│
│                     Tabs: Issues | Caps | Origins | Dict │
│  Drawer 2 (Nav):    Row1: [Select][Home][↑][End][◀Err/Err▶]│
│                     Row2: [◀Word][←][↓][→][Word▶]        │
│                     Row3: [←✕][✕w][✕→][→|][⌫]            │
│                     Row4: [ABC][   Space   ][Del][↵]     │
│  Drawer 3 (Clip):   [Keys] Tabs: Clips | Pinned | Phrases [⚙]│
│  Drawer 4 (AI*):    [Keys] Scope: Sel|All  Prompt grid [⚙]│
└──────────────────────────────────────────────────────────┘
```

### Key Layout Wins Over Current Design

1. **Zero horizontal jumping:** Every button in Row 1 (`McPhee`, `Nav`, `Clip`, `AI*`,
   `✕w`, `Paste`, `Edit`) sits at a permanent X coordinate. `✕w` dims when not on a word
   instead of disappearing; directional word tools (`←✕`, `✕→`, `→|`) live on `✕w`
   long-press and in `Nav` Row 3.
2. **Zero active-word vs document contention:** Row 2 is 100% owned by the active word
   while typing. Earlier-message issues stay visible via Row 1's `[! N]` badge and open
   cleanly in the McPhee drawer (or surface as a single backward-fix pill only when paused
   between words).
3. **Zero duplicate/conflicting `Copy`/`Cut`/`All` buttons:** Selection-scoped edit tools
   appear automatically in Row 1 when text is selected; whole-field tools (`Copy all`,
   `Cut all`, `Clear`) sit explicitly labeled behind `[Edit]`. `Nav` drops its 3 duplicate
   keys and gains `◀ Err` / `Err ▶` plus the full word-chop row.
4. **Better QWERTY bottom row:** Moving `Nav` to Row 1 changes the bottom row from 7
   cramped keys to 6 (`?123`, `,`, `Space`, `.`, `Del`, `↵`), eliminating `,` ↔ `Nav`
   mis-taps and expanding `Space` from `4.0` to `4.9` width units.
5. **Settings `⚙` off the hot bar:** Moving `⚙` into the top-right header of every drawer
   frees ~44dp of permanent typing-bar width while staying 2 taps away.
6. **Field-aware compact mode for Search / URL boxes:** When `IME_ACTION_SEARCH` or a
   single-line URL field is focused, collapse Row 1 into a compact right-edge `[⋯]` toggle
   on Row 2 (`44dp` total chrome instead of `92dp`), reclaiming vertical space for search
   results ([Issue 08](issues/08-search-field-blind-state-and-empty-chrome.md)).

---

## 4. Layout Alternatives Considered

| Option | Summary | Trade-off |
|---|---|---|
| **A (Recommended)** | Fixed 2-row header (Row 1 Command Dock + Row 2 Live Strip) + Drawer Bay + 6-key bottom row | Best balance of 1-tap power tools, zero jump, zero contention, and future room for Phrases + AI. Uses `86dp` above keys in multi-line editors (`44dp` in search). |
| **B (Ultra-compact)** | Single 46dp header bar toggling between Live Suggestions and Command Dock | Reclaims `40dp` everywhere, but hides McPhee `! N` badge, `✕w`, `Paste`, and `Nav` behind an extra tap during typing. |
| **C (Minimal delta)** | Keep `All/Copy/Cut/Clear` permanently on Row 1 (right-aligned) and split Row 2 into fixed left/right lanes | Smallest code change, but permanently spends ~60% of Row 1 on low-frequency whole-field actions and leaves no clean slot for `Nav`, `Paste`, `Phrases`, or `AI`. |

---

## 5. Phased Implementation Plan

### Milestone 1 — Stationary Chrome, Lane Split & Nav Cleanup (Fixes Issues 03, 05, 06, 07, 11)
1. Refactor `ActionUtilityBarView` into the fixed-slot **Top Command Dock (Row 1)** with
   `[McPhee ! N]`, `[Nav]`, `[Clip]`, `[✕w]` (long-press for `←✕`/`✕→`/`→|`), `[Paste]`,
   and `[Edit]` (toggling explicit `All`/`Copy all`/`Cut all`/`Clear`, or auto-switching
   to selection-scoped `Copy`/`Cut`/`Paste`/`Clear` when `hasSelection == true`).
2. Refactor `McpheeStripView` into the dedicated **Live Typing Strip (Row 2)**:
   - Active word suggestions stay active even when cursor is mid-word.
   - Never fall through to clipboard chips while `activeWord != null`.
   - Separate honest status states (`✓` clean, `! N` issues, `•` unread/unchecked).
   - Keep earlier-message issues in Row 1's `[! N]` drawer and idle-only backward fix.
3. Update `KeyboardLayout.kt`:
   - Remove `Nav` from QWERTY bottom row; widen `Space` to `4.9f`.
   - Redesign `Nav` pad: remove duplicate `All`/`Copy`/`Cut`; add `◀ Err`, `Err ▶`, and
     dedicated `[←✕] [✕w] [✕→] [→|]` word-power row.
4. Move `⚙` Settings icon into drawer headers (`McpheePanelView`, `ClipboardPanelView`).

### Milestone 2 — Search Mode, Next-Word Prediction, Quick `+Dict` & Weird Spaces (Fixes Issues 08, 12)
1. Fix `InputConnection` blind spot (`getSurroundingText` null recovery + explicit logging)
   and add single-row compact mode for `IME_ACTION_SEARCH` / URL fields.
2. Add bigram-backed next-word prediction in `TapWordSuggester` when `activeWord == null`.
3. Add inline 1-tap/long-press `+Dict` & `Ignore` on unknown active words and McPhee chips,
   updating both `McPheeEngine` and `TapWordSuggester` immediately.
4. Add dedicated **Fix spaces** whole-block cleaner (repeated spaces, NBSP/tabs, stray
   punctuation spacing, missing post-punctuation spaces) with 1-tap `Undo`, plus wire
   unfixable issue chips (`oiecebof`) to jump the cursor straight to the span.

### Milestone 3 — Personal Phrases & Snippets (Extends `Clip` Drawer)
1. Add SQLite `phrases` table (`shortcut`, `label`, `body`, `pinned`, `usage_count`) and
   `Phrases` tab inside `ClipboardPanelView` + `SettingsActivity` manager.
2. Surface matching shortcut triggers in Row 2 for explicit 1-tap insertion.

### Milestone 4 — Explicit LLM Writing Drawer (Phase 5)
1. Add explicit backend config (`settings.json` / Settings UI) and `AI` slot in Row 1 when
   configured.
2. Build `AiPanelView` drawer in the key bay with `Selection`/`Full block` scope, custom
   outer-prompt buttons, diff/text preview, explicit error notices, and 1-tap `Undo`.

---

## 6. Open Design Decisions for `@ernop`

1. **Row 1 quick-tools set (right side of dock):**
   - *Option 1 (Recommended):* `[✕w]` `[Paste]` `[Edit]` (with `Edit` expanding `All / Copy all / Cut all / Clear`, and `✕w` long-press revealing `←✕ / ✕→ / →|`).
   - *Option 2:* Keep `[Clear]` directly on Row 1 instead of behind `[Edit]` (at the cost of moving `[Paste]` inside `[Clip]` or hiding `[Edit]`).
2. **Row 1 Undo placement:**
   - *Option 1 (Recommended):* When an undoable edit just occurred, `[↶]` appears on the left of **Row 2** (live strip) so Row 1 never changes layout.
   - *Option 2:* `[↶]` temporarily replaces `[✕w]` in its fixed Row 1 slot for one action.
3. **Search / single-line field compact mode:**
   - *Option 1 (Recommended):* Collapse Row 1 automatically in `IME_ACTION_SEARCH` / URL boxes (`44dp` chrome, expandable via `[⋯]`).
   - *Option 2:* Keep both rows (`86dp`) in all fields for maximum consistency.
4. **`Paste` fast tool vs `Clip` drawer:**
   - *Option 1 (Recommended):* Dedicated 1-tap `[Paste]` button on Row 1 (pastes current clip immediately) **plus** `[Clip]` drawer button (opens history & future Phrases).
   - *Option 2:* Single `[Clip]` button (tap opens drawer, long-press pastes current clip) to free one extra slot on Row 1.
