# Issue 04 — Multi-Word Spacebar-Miss Chains and Chronic `v/b/n` vs Spacebar Collisions

- **Observed on:** Build `a3a4477` (Screenshot 2; also Screenshot 1)
- **Example input:** `Ibjustvjee` (intended: `I` + Space + `just` + Space + `need`/`keep`…, where `b` and `v` were hit instead of Space)
- **Status:** Open — awaiting product needs

## Observed behavior

- Missing the spacebar onto the bottom letter row (`b`, `v`) happens repeatedly during normal thumb typing — once in `oiecebof` (`piece` + `b` + `of`) and twice in a row in `Ibjustvjee` (`I` + `b` + `just` + `v` + `jee`).
- Once two spacebar misses chain together (or one word in the chain is partial/misspelled), the keyboard produces **zero** split or correction candidates, leaving a 10-character unrecoverable blob.
- Because `Ibjustvjee` has no spaces, `✕w` in the top utility bar treats the entire 3-word run as one word.

## Root cause in current code

1. **Spacebar geometry and neutral midpoint hit-testing:**
   - [`dimens.xml`](../../app/src/main/res/values/dimens.xml) sets compact `key_height = 44dp`.
   - [`KeyboardLayout.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/KeyboardLayout.kt) (lines 98–106) packs 7 keys onto the bottom row (`?123`, `Nav`, `,`, `Space (4.0)`, `.`, `Del`, `↵`), placing `v`, `b`, and `n` directly above the spacebar target zone.
   - [`KeyboardHitTester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/KeyboardHitTester.kt) (lines 29–47) picks the nearest row strictly by unweighted vertical distance to row centers, with no downward bias toward Space near the `v/b/n` lower edge and no context-aware tap disambiguation.
2. **Splitter only handles 2 exact words:**
   - [`TapWordSuggester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt) (`addSpaceSplits`, lines 681–785) only considers a single split point into 2 words, never multi-word Viterbi segmentation (`I` + `just` + prefix/typo) and never incremental split offers as soon as `Ibjust` forms.
   - Single-word `addUnrestrictedOsaCandidates` (OSA ≤ 2) and prefix completion also find nothing for a 3-word concatenated run.

## Product needs

- Stop treating "space" or "no space" as sacred ground truth; treat Space as a noisy key that can be missed, doubled, or typo'd onto `v`/`b`/`n` just like any other letter.
- Use actual touch `(x, y)` coordinates (especially vertical proximity to the Spacebar band) so presses near the bottom edge of `v`/`b`/`n` score smoothly as either letter or Space in a continuous phrase decoder.
- Prevent presses that start inside the Spacebar band from mutating into `v`/`b`/`n` on slight upward thumb drift (see [Issue 14](14-spacebar-drag-mutates-to-vbn.md)).
