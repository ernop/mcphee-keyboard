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

Each layout's letters on keys directly above a Space key are derived from its rows
(`KeyGeometry.spaceNeighbors`; one, shifted, or split Space keys; every letter on a merged key).
Examples: classic `bcnvxz`, C16 `lmn`, 16R `hntuy`, KALQ `bo`. Using these sets as they are was
measured and rejected:

- **False splits on classic-shaped layouts:** `c`, `x`, `z` sit over Space on classic, A1, A2, R2
  and C6. With a centered `c` press, `outcone` auto-committed `out one`, and `becone` ranked
  `be one` first. `cvbnm` was narrowed to `vbn` on 2026-12-13 for the same reason.
- **Where Space is pressed:** Space presses are narrower than the Space keys. Classic presses
  run from x 5.43 to 6.40 (10th to 90th percentile), under `v` and `b` and the edge of `n`; none
  reach `c` (x 4.0). C16's run under the `ml` key.
- **Accepted letter-for-Space fixes:** only `b`, `v`, `n` on classic-shaped layouts, and none
  on C16 layouts. Of 54 automatic ones with a press record, 10 were pressed near the key's center,
  so requiring a low press would lose real recoveries.

## Press scoring for a letter typed in place of Space (2026-12-21)

Since 2026-12-24 this scoring finds and orders the splits, and no longer decides which of them Space writes: a split
is one of the words that could be meant, weighed like the others ("How the word is chosen" in
[KEYBOARD-VOCABULARY.md](../KEYBOARD-VOCABULARY.md)). The notes on automatic commits below describe the rule before.

Both split decoders (`addSpaceSplits`, and transition A of `addMultiWordChainSplits`) now take
each layout's `spaceNeighbors` as candidates and score the replaced press itself
(`TapWordSuggester.missedSpaceEvidence`):

- **Height:** a press in the lower, Space-facing part of its own key (`KeyGeometry.isLowOnKey`)
  takes 1.0 off the split's cost, as the old low-press bonus did.
- **Horizontal reach:** where Space presses land is measured per layout and keyboard height from
  Space presses alone (`TouchCalibration.SpaceReach`: mean and spread of canonical x, kept apart
  from letter calibration, ready at 8 presses whatever the letters' readiness). A press within 3.5
  standard deviations costs nothing; beyond, it costs the Gaussian log-likelihood past that
  boundary. All 20 accepted fixes on measured layouts landed within 3.05. Without a press position,
  the key's center stands in.
- **Before measurement:** the Space key's own span below the letter stands in for the reach
  (`KeyGeometry.spaceBelowX`; presses taken as spread evenly over it). That span cannot tell `c` from
  `b` on classic, so until measured a split commits on its own only for a low press; centered and
  unknown presses are offered.
- **Auto-commit** also needs the press within reach (cost zero), on top of the old rank and edit
  checks.

Measured Space reach on 2026-12-21 (canonical x; 16 layout and height pairs have 8 or more presses):

| Layout, height | Presses | Mean | SD |
|---|---:|---:|---:|
| C16 10K, tall | 955 | 2.62 | 0.24 |
| R2, tall | 693 | 5.13 | 0.36 |
| C9, tall | 560 | 3.95 | 0.32 |
| classic, normal | 405 | 5.89 | 0.42 |
| A2, tall | 290 | 6.69 | 0.34 |

On classic, `c` sits 4.5 standard deviations from the mean (cost 4.0), `m` 5.0 (6.4); `v`, `b`,
`n` cost nothing, so classic splits as before. On C16, `l` and `m` are in reach and `n` is not.

Evaluation against the 2026-12-21 pull:

- **Recorded words with press positions** (3,448 of 13,233 boundary-committed words): 3 top
  results changed, none for the worse. On C16, `itloht` (low `l`) became an automatic `it out`,
  matching what was finally sent. On R1, `Letsxrssearch` and `tryxtixreally` are now offered as
  `Lets research` and `try it really` (R1's `x` is over Space).
- **Accepted letter-for-Space fixes** (20 with a recorded layout): 19 still top and 18 automatic,
  as before.
- **Recorded words without aligned presses** (344, replayed without positions): 1 changed. On R1,
  `thexonly` now commits `the only`; the old build committed `them only`, which stayed in the sent
  text ("how them only genes of his…").
- **`outcone`, `becone`, `sixcone`** on measured classic: no `c` split ranks first, with or without
  positions, centered or low.

Not covered on the JVM: the Space-press query in `TelemetryStore.computeTouchCalibration` (Android
SQLite). It sums in SQL (count, sum, sum of squares) through the layout-and-height index. Run by
hand against the pull it gives 405 classic presses at normal height (mean 5.886, SD 0.423), and it
takes about 5 ms on the desktop for C16's 955 presses among 100,270 key events.

Known gaps (Codex audit #1175):

- Space spans for classic-shaped layouts come from touch intervals. The view's mapper measures key
  pitch between painted centers, and the outer keys get an extra half gap, so the two scales differ
  by about 0.6% (0.03 key widths at the far end of classic's Space). Measured reach uses mapped
  presses only, so only the unmeasured span is affected.
- The McPhee panel's text-only splits (`McPheeEngine.kt`) still use `vbn` and can be marked
  automatic, so its Fix All can apply a split that typing-time recovery now rejects. In the
  2026-12-21 pull no Fix All was recorded and no letter-for-Space fix came from the panel (all 113
  came from typing: 62 automatic, 51 tapped). Changing that policy is a product decision.

