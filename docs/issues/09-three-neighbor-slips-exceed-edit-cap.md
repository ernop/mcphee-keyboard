# Issue 09 — 3+ Adjacent-Key Spatial Slips (`ragibfs` → `ratings`) Get Zero Suggestions

- **Observed on:** Build `a3a4477` (Screenshots 5 & 6)
- **Example input:** `... event today with ragibfs` (intended: `ratings`)
- **Status:** Open — awaiting product needs

## Observed behavior

- Typing `ratings` with a slight downward/left thumb drift produces `ragibfs`:
  - `g` → `t` (direct neighbor, QWERTY distance `1.03`)
  - `b` → `n` (direct neighbor, QWERTY distance `1.00`)
  - `f` → `g` (direct neighbor, QWERTY distance `1.00`)
- Every slipped character is within ~1 key of `ratings` (a top-500 English word, rank `464` in `en-30k.txt`), yet the keyboard produces **zero** suggestions in the strip (`! 1 [pickleball (pickle ball?)]` only), forcing manual cursor placement inside the word.

## Root cause in current code

1. **Hard cap at 2 substitutions in `TapWordSuggester.scoreSpatialNeighbors()`:**
   - [`TapWordSuggester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt) (line 351) hard-codes `val maxDiffs = if (len <= 8) 2 else 1`.
   - Even when every tap coordinate lies within 1 key of a common target word, `diffs > maxDiffs` rejects `ratings` on the 3rd slip (`diffs == 3`).
2. **Hard cap at OSA ≤ 2 in `addUnrestrictedOsaCandidates()`:**
   - [`TapWordSuggester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt) (lines 425–549) also stops at edit distance 2, so neither the spatial scorer nor the OSA fallback can recover 3+ adjacent-key slips in a 7-letter word.
3. **No global thumb-offset / per-key spatial bias model yet:**
   - All three slips in `ragibfs` (`t→g`, `n→b`, `g→f`) share a consistent ~1-key down/left offset, which a continuous total-spatial-cost scorer (bounding total squared distance rather than hard-capping character diff count at 2) would score easily near the top.

## Product needs

- Remove hard rejection of 3+ adjacent-key slips (`maxDiffs = 2`, `OSA <= 2`), especially when slips are spatially close or correlated in finger offset (e.g. `ragibfs` → `ratings`, `rhabj` → `thank`).
- Score words continuously using 2D touch distance from raw tap coordinates (plus correlated hand-drift tolerance) instead of rigid character-edit cliffs.
- Note on why McPhee did not recover `ragibfs` either: `mcphee.js` delegates to Hunspell `suggest()` over plain text with zero touch-coordinate awareness and an edit-distance limit that misses 3-substitution words. Touch-aware recovery must live in the native Kotlin decoder.
- Search Enter-key newline bug noted alongside this review is tracked separately in [Issue 13](13-search-enter-inserts-newline.md).
