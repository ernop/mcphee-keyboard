# Issue 01 — Combined Typo + Bottom-Row Spacebar Miss Gets Zero Suggestions

- **Observed on:** Build `a3a4477` (Screenshots 1 & 3)
- **Example input:** `Testing a oiecebof software which might have b` (intended: `piece of`)
- **Status:** Open — awaiting product needs

## Observed behavior

- Typing `piece of` with two simultaneous slips — `o` instead of `p` (adjacent key) and `b` instead of Space (bottom row directly above spacebar) — produces `oiecebof`.
- Neither live tap auto-correct on Space nor McPhee post-check produces a single suggestion for `oiecebof`.
- The word stays underlined in red inside the host app, the strip shows `! 1` plus a dead pink `[oiecebof]` chip with no `→ fix`, and tapping the red underline opens Android's OS popup with zero replacements (only `Delete` / `Add to dictionary`).

## Root cause in current code

1. **`TapWordSuggester.addSpaceSplits()` requires both halves to be exact lexicon matches when removing a fat-fingered bottom-row key (`c/v/b/n/m`):**
   - In [`app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt) (`addSpaceSplits`, lines 768–785), dropping `b` at index 5 yields `left = "oiece"` and `right = "of"`. Because `"oiece"` is 1 key away from `"piece"` rather than exact, `resolvePart("oiece")` returns `null` and the split is discarded.
   - Even the pure missing-space loop (lines 702–766) only allows a 1-key slip on a 2–3 character right word when the left word is exact — never a typo on the left word or combined with a dropped `c/v/b/n/m`.
2. **Canonical McPhee (`mcphee.js`) also yields zero suggestions:**
   - `oiecebof` requires 2 edits across a word boundary (`o → p` and `b → ' '`), which exceeds both Hunspell single-word suggestions and McPhee's compound splitter.
   - `mcphee_bridge.js` (`nearestBackwardFix`) therefore returns `{ found: false }`, and `McpheeStripView` falls back to rendering a raw `[oiecebof]` chip with no fix.

## Product needs

- Do not require exact left/right halves or rigid edit-distance caps when splitting run-ons.
- Explore the full probabilistic space of likely intended words/phrases from the raw touch points: fat-finger hits, nearby-key slips, drag-typos, mistaken extra spaces, missing spaces, and missing/extra letters together.
- Dislike the Android system-based `Add to dictionary` popup; personal dictionary additions should stay inside McPhee's own UI, not Android's OS popup.
