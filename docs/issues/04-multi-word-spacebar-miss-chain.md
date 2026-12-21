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

## Layout-aware Space neighbors (evaluated 2026-12-21)

Each layout's letters on keys directly above a Space key are now derived from its rows
(`KeyGeometry.spaceNeighbors`; one, shifted, or split Space keys; every letter on a merged key).
Examples: classic `bcnvxz`, C16 `lmn`, 16R `hntuy`, KALQ `bo`. The two split decoders
(`addSpaceSplits`, `addMultiWordChainSplits`) still use classic's `vbn`, because switching them
to the derived sets was measured and rejected for now:

- **Recorded words:** replaying the 3,448 boundary-committed tapped words that have press
  positions (of 13,233; the rest were unaligned or lacked positions) changed 4 top results. One was
  a gain: on C16, `itloht` became an automatic `it out`, matching what was finally sent.
- **False splits on classic-shaped layouts:** `c`, `x`, `z` sit over Space on classic, A1, A2, R2
  and C6. With a centered `c` press, `outcone` auto-commits `out one` (now `outcome`), and `becone`
  ranks `be one` first. `cvbnm` was narrowed to `vbn` on 2026-12-13 for the same reason.
- **Where Space is pressed:** Space presses are narrower than the Space keys. Classic presses
  run from x 5.43 to 6.40 (10th to 90th percentile), under `v` and `b` and the edge of `n`; none
  reach `c` (x 4.0). C16's run under the `ml` key. A mean ± 2 standard deviation band reproduces
  `vbn` on classic, but as a hard cut it would lose real recoveries (one A2 `v`).
- **Accepted letter-for-Space fixes:** only `b`, `v`, `n` on classic-shaped layouts, and none
  on C16 layouts. Of 54 automatic ones with a press record, 10 were pressed near the key's center,
  so requiring a low press would also lose real recoveries.
- **Little to gain on C16 now:** merged keys type their main letter, so `vbn` there acts as `n`
  alone; the derived set adds only `l`.

Next step: score the replaced press in both decoders instead of checking a letter list. That
means weighing how far the press sits toward Space (height) and inside the measured Space-press
range (horizontal reach, per layout and height, from Space presses kept separate from letter
calibration), with a geometry-based prior when nothing is measured yet. It should be fitted to the
accepted fixes and checked against `outcone`-style cases, with and without press positions.

