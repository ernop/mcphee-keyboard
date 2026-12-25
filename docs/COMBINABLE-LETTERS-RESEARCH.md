# Combinable Letters Research & Progressive QWERTY Ladder (`C1`–`C8`)

Summary of empirical corpus experiments (34,280 in-vocabulary words across 3,891 sentences, 5-fold cross-validated bigram Viterbi + out-of-sample `en-bigrams` over a cleaned 25,030-word lexicon) and literature synthesis driving `mcphee-keyboard`'s progressive combinable-QWERTY layouts.

## 1. Core Empirical Findings

### Vowel + Consonant (`V+C`) Complementarity Law
Across all 325 unordered letter pairs, combining a vowel with a consonant is **3×–10× less ambiguous** than combining two consonants (`C+C`) or two vowels (`V+V`), even at nearly double the combined frequency:

| Pair Class | Count (Avg Freq) | Med. Word Err | Avg Viterbi Err |
|---|---:|---:|---:|
| **Vowel + Consonant** | 105 (10.6%) | 231 ppm | 811 ppm |
| **Consonant + Consonant** | 210 (5.9%) | 639 ppm | 1,632 ppm |
| **Vowel + Vowel** | 10 (15.3%) | 4,833 ppm | 5,910 ppm |

Because English syllables alternate consonant and vowel slots, neighboring letters immediately disambiguate `V+C` keys (`TriH = 0.115 bits` vs `0.292` for `C+C` and `0.416` for `V+V`). Every optimal partition from $k = 24$ down to $k = 5$ keeps all 5 vowels (`a, e, i, o, u`) on separate keys; crossing $k = 5 \to 4$ triggers a sharp entropy cliff.

### Zero-Relearning QWERTY-Adjacent Merges & Superkeys
Keeping merged letters in their familiar QWERTY locations (and using vertical `V+C` merges like `a·q`, `i·j`, `o·k` plus horizontal `q·w`, `w·e`, `y·u`, `z·x`, or a 4-way rare superkey `{j,q,x,z}`) gives dramatic key-width gains with near-zero ambiguity:

| Configuration | Keys | Merged Keys | CV Viterbi Err |
|---|---:|---|---:|
| **Rare 4-way Superkey** (`C3S`) | 23 | `j·q·x·z` (22 pure letters) | `0.000%` (0) |
| **H-only 3-pair** | 23 | `q·w \| y·u \| z·x` | `0.000%` (0) |
| **1-per-row 3-pair** (`C3`) | 23 | `q·w \| i·j \| z·x` | `0.000%` (0) |
| **8-Col 4-pair** (`C4`) | 22 | `a·q \| i·j \| y·u \| z·x` | `0.000%` (0) |
| **7-Col 6-pair** (`C6`) | 20 | `a·q \| w·e \| i·j \| o·k \| y·u \| z·x` | `0.029%` (10) |
| **18-Key Super-QWERTY** (`C8`) | 18 | `a·q \| w·e \| g·v \| y·u·h \| i·j \| o·k \| z·x` | `0.076%` (26) |

### Biomechanics × Ambiguity Sweet Spot (Pixel 9 Pro XL, `70.8 mm` width, $\sigma_x = 1.77\text{ mm}$)

| Cols (Keys) | Pitch | Physical Slip/Word | CV Ambiguity |
|---|---:|---:|---:|
| **10 cols (26k)** | 7.08 mm | 26.40% | 0.00% |
| **8 cols (22k)** | 8.85 mm | 9.18% | 0.00% |
| **7 cols (18–20k)** | 10.11 mm | 3.67% | 0.00–0.08% |
| **6 cols (16k)** | 11.80 mm | 0.89% | 0.04% |
| **5 cols (13k)** | 14.16 mm | 0.09% | 0.18% |

## 2. Progressive Combinable-QWERTY Series Implemented in `KeyboardLayout.kt`

All seven boards keep standard **4-row height**, zero dead spacers, consistent muscle memory (**large `Del` flush-right on Row 1 stacked directly above large `⌫` flush-right on Row 2**), QWERTY reading order on keycaps, explicit long-press access to every letter on merged keys (for OOV/tech tokens and passwords), and unlimited k-way superkey disambiguation in `TapWordSuggester`:

1. **`C1` (1 pair, 25 keys, 9-col top):** `q·w` — `0.000%` CV err; `1.44u Del` (`16%`), `1.85u ⌫` (`21%`).
2. **`C2` (2 pairs, 24 keys, 9-col):** `q·w | z·x` — `0.000%` CV err; `1.44u Del` (`16%`), `2.15u ⌫` (`24%`), promoted `?`/`!`.
3. **`C3` (3 pairs, 23 keys, 1 merge/row):** `q·w | i·j | z·x` — `0.000%` CV err; widens all 3 rows, `1.56u Del` (`17%`), `2.15u ⌫` (`24%`).
4. **`C3S` (4-way Rare Superkey, 23 keys):** `j·q·x·z` — `0.000%` CV err; **22 completely pure single-letter keys**, zero pairs to remember, `1.56u Del` (`17%`), `2.15u ⌫` (`24%`).
5. **`C4` (4 pairs, 22 keys, 8-col):** `a·q | i·j | y·u | z·x` — `0.000%` CV err; `+25%` wider top keys (`8.85 mm`, `-65%` physical slips), `1.36u Del` (`17%`), `1.90u ⌫` (`24%`).
6. **`C6` (6 pairs, 20 keys, 7-col):** `a·q | w·e | i·j | o·k | y·u | z·x` — `99.97%` CV acc; `+43%` wider top keys (`10.1 mm`, `-86%` physical slips), `1.26u Del` (`18%`), `1.65u ⌫` (`24%`).
7. **`C8` (18 keys, 7-col super):** `a·q | w·e | g·v | y·u·h | i·j | o·k | z·x` — `99.92%` CV acc; `8.9–10.1 mm` mega keys across all 3 rows, `1.48u Del` (`21%`), `1.81u ⌫` (`26%`), plus 1-tap bottom-row `✕w` word delete.
8. **`C9` (18 keys, Balanced `8/8/8`):** `qzx` rare corner shifts `we` inward beside `16% ⌫` on Row 0; Row 1 (`8×1.0u`) holds `a s d f gv ij ? Del`; Row 2 (`8×1.0u`, equal-width Shift) holds `Shift c b n m l , .`; Row 3 across all `C9`–`C21` boards holds symmetric 7-key `?123 | ◀W | ← | Space (38%) | → | W▶ | ↵` with word-jump arrows.
9. **`C10` (16 keys, Balanced `8/7/7`):** Equal-width tiles per row (`10.2 mm` on Rows 1–2) with `ijgv` and `ml` (`99.71%` top-1 / `100.00%` top-3).
10. **`C11` (15 keys, Pure 1-Line `7/7/7`):** All 21 keys on Rows 0–2 are identical `10.2 mm` width with max 3 letters/key single-line (`qw e r t yuh okp ⌫` | `a s df gv ij ? Del` | `Shift zx cb n ml , .`; `97.93%` clean top-1 / `100.00%` top-3).
11. **`C12` (14 keys, Balanced `7/7/6`):** `qzx we r t yuh p ⌫` | `ac s d fb ijgv ? Del` | `Shift n m okl , .` (`10.2–11.9 mm` equal tiles per row; `97.6%` clean top-1 / `99.9%` top-3).
12. **`C13` (13 keys, Balanced `7/6/6`):** `qzx we r t yuh p ⌫` | `ac s dfb ijgv ? Del` | `Shift n m okl , .` (`10.2–11.9 mm` equal tiles per row, max 4/key).
13. **`C14` (12 keys, Pure 1-Line `6/6/6`):** All 18 keys on Rows 0–2 are identical `11.9 mm` width with max 3 letters/key single-line (`qwe r t yuh okp ⌫` | `a s dfb ijg ? Del` | `Shift zxc vn ml , .`; `97.32%` clean top-1 / `99.64%` top-3).
14. **`C15` (11 keys, Balanced `6/6/5`):** `qzx wer t yuh okp ⌫` | `ac s dfb ijgv ? Del` | `Shift n ml , .` (`11.9–14.3 mm` equal tiles, max 4/key; `96.83%` clean top-1 / `99.55%` top-3).
15. **`C16` (10 keys, Balanced `5/6/5`):** `qwer t yuh okp ⌫` | `zxac s dfb ijgv ? Del` | `Shift n ml , .` (`11.9–14.3 mm` equal tiles, max 4/key — 2+2 stacked; `96.62%` clean top-1 / `99.54%` top-3).
16. **`C17` (9 keys, Symmetric `5/5/5`):** All 15 keys identical `14.3 mm` width, max 4/key (`qwer t yuh okp ⌫` | `zxac s ijgv ? Del` | `Shift dfb nml , .`; `95.22%` clean top-1 / `99.38%` top-3).
17. **`C18` (8 keys, `5/4/5` T9-Killer):** `qwer t yuh okp ⌫` | `zxacs fijgv ? Del` | `Shift dbn ml , .` (`14.3–17.8 mm` equal tiles, max 5/key; `93.93%` clean top-1 / `99.19%` top-3 — beats classic 8-key T9's `91.94%` by `+2.0%` while keeping all 5 vowels separate).
18. **`C19` (7 keys, Balanced `5/4/4`):** `qwer t yuh okpl ⌫` | `zxacs fijgv ? Del` | `Shift dbnm , .` (`14.3–17.8 mm` equal tiles, max 5/key; `90.16%` clean top-1 / `98.66%` top-3).
19. **`C20` (6 keys, Symmetric `4/4/4`):** All 12 keys identical `17.8 mm` width, 4–5/key (`qwer tyuh okpl ⌫` | `zxacs fijgv ? Del` | `Shift dbnm , .`; `87.32%` clean top-1 / `97.54%` top-3).
20. **`C21` (5 keys, `3/4/4` Five-Vowel Paddle):** 5 giant `17.8–23.8 mm` equal-width vowel paddles, 4–6/key (`qzxwer tyuh ⌫` | `acsvb okpml ? Del` | `Shift dijgfn , .`; `82.53%` clean top-1 / `96.06%` top-3).

All merged keycaps across the entire keyboard render **without middle-dot separators**, use one **uniform board-wide letter size** (no size jump between single letters, merged keys, or Shift toggle), and support a live **A–Z Keys** toggle that sorts letters alphabetically inside each merged key (with 1:1 synchronized long-press popup order). Both extra header rows (`Tools Row` and `Suggest Row`) toggle off independently alongside `Num Row` in the Keyboard Chooser and Settings.

### Remaining Next Merges Beyond `C8`/`C9` (18 → 17 keys)
Measured on Ernest's 20,064 real-word telemetry tokens (Hunspell-filtered 12,799-word lexicon + `en-bigrams` Viterbi; `C8`/`C9` base error `0.100%` / `20` errors):
- **Lowest-risk adjacent merges (`+0.03%`–`+0.065%` Viterbi):** `i·j+f` (`+0.030%`, `jar/far`), `i·j+g·v` (`+0.035%`, `jar/var`), `a·q+s` (`+0.035%`, `air/sir`, `coat/cost`), `a·q+z·x` (`+0.040%`, `sea/sex`, frees entire `z·x` key on Row 2), `s+z·x` (`+0.050%`, `test/text`), `g·v+m` (`+0.060%`, `same/save`), `z·x+c` (`+0.065%`, `codex/codec`).
- **Lowest-risk non-adjacent (`+0.005%`–`+0.010%`):** folding `z·x` into `o·k` or `i·j` (`+0.005%`, +1 error), or `b+z·x` (`+0.010%`).
- **High-risk merges to avoid (`+0.30%`–`+1.61%`):** `o·k+p` (`too/top`), `p+l` (`all/app`), `n+m` (`then/them`), `s+d` (`do/so`), `t+d` (`to/do`), `t+s` (`to/so`, `the/she`), `w·e+a·q` (`than/then`), `f+n` (`of/on`, `in/if`), and `i·j+o·k` (`+1.61%`, merges two vowels: `in/on`, `if/of`).

## 3. Lower-Right Letter Rearrangement for One-Handed Typing (2026-12-22)

Measured in the 2026-12-22 pull (`eval/data/latest.db`, Pixel 9 Pro XL, 1,696 sessions with text, `70,688` taps):

- **Which hand types is not established.** `pointer_id` is recorded on `14,803` of the `70,688` taps (21%, the builds that log it), and `14,721` of those (`99.45%`) are the first finger down (`pointer_id = 0`). A first-finger tap can be a thumb or any finger of either hand, so this shows one touch at a time, not right-thumb typing. Phone roll is recorded on the same `14,803` taps (mean `+10.6°`).
- **Short hops are faster:** of `20,880` consecutive tap pairs in a session (gaps up to 2 s), the `2,112` with both taps right of `x = 0.6` have a median gap of `223 ms`, and the `7,866` that cross the board (`|dx| > 0.35`) `316 ms`. Shorter moves are faster with any hand posture, so this does not show which hand types either.
- **`C16 Astra` is top-left heavy:** Row 0 takes `50.6%` of letters in the later sessions (Row 2 only `13.4%`) and the mean letter position is `(x = 0.383, y = 0.269)`. From 9d945a7, not re-measured here: `EQRW` (`19.3%` of letters) sits in the top-left corner with `-1.81 mm` edge bias and `86 ms` dwell, and `⌫`/`Del`/`?`/`,`/`. ` along the right edge push every letter left.
- **Same-key double taps:** `C16 Astra` puts both letters of `7.2%` of letter pairs on one key (earlier sessions; `7.1%` later), mostly `er`/`re` on `EQRW`.

### First-Generation Arc Layouts (`scripts/optimize-ergonomic-layout.py`)

Moving `?`, `Del`, `,` and `.` into a left rail, `⌫` to the right of Row 2 and Space right of center (`x = 0.665`), and regrouping the letters without QWERTY's column order, moves letters right and down and cuts same-key pairs.

How the figures below were made: the script reads key positions across each row, letter groups and Space from `eval/layout-geometry.json`. Row heights on screen include margins and padding, so row centers and the keyboard's size come from the newest session that tapped every row on drawn keys (not reshaped by visible touch adaptation) of a design with the Arc boards' row heights: a `C16 Astra` session of 2026-12-21 on the `1008 × 700` px keyboard, drawn the same way in 11 of the 34 such sessions (older ones drew the bottom row `148` px tall instead of `166`), with rows at `0.123`, `0.355`, `0.586` and `0.838` of its height. Sessions are split by start time: the earlier 1,357 (`32,538` known words) train the optimizer, and the later 339 (`25,513` known words) only test it. Accuracy is simulated. The decoder is a stand-in (word rank plus `en-bigrams`), not the app's `TapWordSuggester`. Every press lands on the intended key, and the previous word is the true one. Letter positions, row shares and travel come from the later sessions' letters. Travel assumes a `70.8 mm` keyboard width. The script's thumb strain score is an assumed model and is not reported here.

| Layout | Keys | Max/Key | Top-1 earlier / later | Same-Key later | Letter mean `(x, y)` | Row 0 / 1 / 2 | Travel/Tap |
|---|---:|---:|---:|---:|---|---:|---:|
| **`C16A Astra`** (shipped) | 10 | 4 | `97.49% / 98.17%` | `7.06%` | `(0.383, 0.269)` | `50.6 / 36.0 / 13.4%` | `26.31 mm` |
| **`C15E Arc`** (shipped, groups from all sessions) | 11 | 3 | `98.52% / 99.09%`* | `1.15%` | `(0.574, 0.398)` | `19.6 / 42.3 / 38.2%` | `23.10 mm` |
| **`C16E Arc`** (shipped, groups from all sessions) | 10 | 3 | `97.94% / 98.74%`* | `1.67%` | `(0.567, 0.382)` | `23.5 / 41.2 / 35.3%` | `23.52 mm` |
| `C15E` positions, groups from earlier sessions | 11 | 3 | `98.87% / 98.70%` | `2.08%` | `(0.576, 0.406)` | `21.5 / 35.1 / 43.4%` | `22.46 mm` |
| `C16E` positions, groups from earlier sessions | 10 | 3 | `98.36% / 98.17%` | `2.51%` | `(0.571, 0.381)` | `21.8 / 45.0 / 33.2%` | `22.96 mm` |

\* In-sample: 9d945a7 chose the shipped Arc groups using every session, the later ones included.

- **Out of sample, a 10-key Arc board matches Astra's accuracy, not more:** with groups chosen from the earlier sessions only, the `C16E` positions score `98.17%` on the later sessions, the same as `C16 Astra`. They keep the other gains: same-key pairs `7.06% -> 2.51%`, letters lower and further right, and about `13%` less travel. With 11 keys, the `C15E` positions score `98.70%`.
- The later sessions are easier for the shipped boards (`C16 Astra`: `97.49%` earlier vs `98.17%` later), while groups chosen on the earlier sessions score a little lower on the later ones (`98.36% -> 98.17%`, `98.87% -> 98.70%`), as groups fitted to one set of text do. Compare boards within one column, not across.
- The optimizer's own groups for those runs: `C16E` positions Row 0 `IPJ | RM | CBV`, Row 1 `NK | ODQ | EF | UHY`, Row 2 `SWZ | AGX | TL`. `C15E` positions Row 0 `CPG | NWZ | UM`, Row 1 `HVX | AK | ODQ | RB`, Row 2 `S | IYJ | TL | EF`.
- **The app's Space check** (`TapWordSuggester` with no personal data, in the opt-in `ArcDecoderReplayTest`; the script writes its input with `--write-later-sentences`) over the same `25,513` later words: the later sessions hold `28,202` words, and the `2,689` outside the frequency list are not scored, so these figures leave out the words the keyboard is worst at (for a score that includes them see [KEYBOARD-VOCABULARY.md](KEYBOARD-VOCABULARY.md#scoring-every-typed-word)). Each word is typed as its keys' letters at the key centers after the true previous word. The app also gives the check the sentence before the word and a grammar tie-break; the replay gives neither, so its figures describe the check without them. On the first suggestion and on what Space leaves, it ranks the boards as the simulation does:

  | Layout | First suggestion | Space leaves the word | Top 3 |
  |---|---:|---:|---:|
  | `C16A Astra` | `96.40%` | `97.54%` | `98.24%` |
  | `C15E Arc` | `97.26%`* | `98.63%`* | `98.23%`* |
  | `C16E Arc` | `96.86%`* | `98.08%`* | `98.22%`* |

  Top 3 is about equal on all three boards. `1.72%` of the words, the same on every board, are among none of the check's (up to 4) suggestions. The shipped Arc groups were chosen with these sessions included.
- Not measured yet: real touch misses on these boards, and thumb strain.

- **`C15E Arc` (11 keys, pure `E`, single-line):** Row 0 `? | Del | UM | RC | SVZ` · Row 1 `, | NB | OLQ | E | HD` · Row 2 `. | GWP | IYJ | AFX | TK | ⌫` · Row 3 `?123 | ← | → | Shift | Space | ↵`.
- **`C16E Arc` (10 giant 5/5/5 keys, zero 4-letter keys):** Row 0 `? | Del | NB | AFX | CM` · Row 1 `, | SVZ | IYP | OLQ | RGW` · Row 2 `. | TK | UHD | EJ | ⌫` · Row 3 `?123 | ← | → | Shift | Space | ↵`.
- **Standing optimization direction:** Continue testing `C14`–`C18` variants alongside `C15E Arc` and `C16E Arc` via `KeyboardTrainerActivity` A/B trials and live telemetry, and explore genuinely unconstrained 2D Voronoi layouts with `scripts/explore-unconstrained-layouts.py` (always judged on strictly held-out sessions).

## 4. Modern 2024–2026 Framework & Unconstrained 2D Voronoi Exploration (2026-12-25)

Classical keyboard optimization (Shannon entropy, fixed-grid Fitts travel, static T9 unigram ambiguity) assumed static rectangular keys and word-isolated decoding. Three 2024–2026 shifts directly govern where `mcphee-keyboard` goes next:

1. **Layout-agnostic neural decoding and on-device context LMs:** Modern mobile decoders decouple touch/gesture recognition from fixed QWERTY weights by passing key coordinates as runtime tensors (e.g., FUTO Swipe's layout-agnostic TCN encoder, runtime layout mapping, and offline context-LM beam reranking, plus neural ambiguity proxies for gesture-distinct layouts such as *KASROZ*). Under a sentence-context reranker (like our Harper UPOS + bigram tie-breaker), cross-POS collisions (`book/took`, `hear/year`, `wide/ride`) are cheap while same-class function-word collisions (`in/on`, `then/them`, `to/do/so`) remain the true bottleneck.
2. **Power-Voronoi touch regions — why `VISIBLE` and `INVISIBLE` adaptation align:** Adaptive soft-keyboard work from *CATKey* through 2023–2026 Voronoi key-region optimization and continual Bayesian/neural-surrogate personalization (CHI/UIST/TOCHI) replaces rigid uniform rectangles with weighted Voronoi (Laguerre power-diagram) cells fitted to the user's touch scatter and key frequencies. When `mcphee-keyboard` runs `VISIBLE` organic touch adaptation, the jagged gap-filling polygons render the exact decision boundary that `INVISIBLE` Bayesian hit-testing already uses underneath — aligning visual targets with motor habit rather than merely adding visual flair.
3. **Multi-objective Pareto search without historical grid constraints:** Rather than hand-nudging QWERTY columns or optimizing a single invented thumb-strain score, modern layout search (*LayoutRL*, multi-objective Pareto / preference studies) frees both letter grouping and 2D coordinates simultaneously, exposing the speed / clarity / tap-hit frontier directly on held-out user data.

### Unconstrained Free-2D Voronoi Results (`scripts/explore-unconstrained-layouts.py`)

Fitted directly to real touches in `eval/data/latest.db` with **zero QWERTY ancestry, zero fixed rectangular grid, and free 2D placement for `Space`, `⌫`, and `Del`**:
- **Empirical 2D motor fit (layout- and label-frequency-controlled OLS):** `19,969 / 20,008` consecutive organic tap pairs (`35–1200 ms`, 19 layouts controlled; `R² = 0.0347`, base IKI `248.0 ms`), measuring **`+0.70 ms/mm`** travel slope, **`-65.1 ms`** same-spot repeat offset, **`+2.4 ms`** midline crossing offset, and **`(2.01 mm, 1.67 mm)`** touch scatter across `27,725` taps on a `70.8 × 49.2 mm` canvas. Only geometry-invariant transition terms drive placement (raw row height `y_c` carries QWERTY practice bias and is excluded from the optimizer objective).
- **Strict temporal split:** Earlier `1,490` sessions train (`39,557` known words; `3,739` unknown excluded); later `373` sessions strictly held out (`28,144` known words; `2,470` unknown excluded). Simulated Gaussian tap hits use real measured `(2.01, 1.67) mm` scatter over Power-Voronoi cells.

| Layout | Keys | Held-out bg-top1 | Hard coll | Tap hit | Est ms/tap | Travel | Same-key | L↔R alt |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| **`C16A Astra`** (shipped) | 10 | `98.34%` | `0.02%` | `99.88%` | `249.7` | `26.27 mm` | `7.32%` | `45.3%` |
| **`C15E Arc`** (shipped) | 11 | `98.95%` | `0.00%` | `99.95%` | `245.8` | `23.00 mm` | `1.19%` | `42.3%` |
| **`Free-8 Mega-Voronoi`** | 8 | `96.86%` | `0.01%` | `100.00%` | `246.5` | `25.41 mm` | `4.54%` | `39.7%` |
| **`Free-10 Voronoi`** | 10 | `98.59%` | `0.02%` | `100.00%` | `247.3` | `25.18 mm` | `2.62%` | `39.0%` |
| **`Free-12 High-Clarity`** | 12 | `99.34%` | `0.00%` | `99.96%` | `247.3` | `24.48 mm` | `1.18%` | `45.9%` |
| **`Two-Thumb Split-10`** | 10 | `98.59%` | `0.02%` | `99.99%` | `249.0` | `27.47 mm` | `2.62%` | `59.9%` |

- **Biggest structural discovery — `Space` belongs in the middle, not on the bottom bezel:** Across every unconstrained run (`Free-10`: `SPACE @ (0.52, 0.43)`, `Free-12`: `SPACE @ (0.59, 0.56)`, `Two-Thumb Split-10`: `SPACE @ (0.48, 0.42)`), the optimizer independently moves `Space` into the center of the board surrounded radially by the highest-frequency letter keys (`E`, `T`, `N`, `AFX`, `OL`, `HDQ`). Because `Space` is the highest-degree hub of every word boundary, placing it centrally cuts radial hop distance and lifts `Two-Thumb Split-10` left↔right alternation to `59.9%` (vs `45.3%` on `C16A Astra`).
- **Held-out clarity ceiling at 12 unconstrained keys:** `Free-12 High-Clarity` reaches **`99.34%`** held-out bigram top-1 (`0.00%` hard function-word collisions, `1.18%` same-key bigrams, `99.96%` simulated tap hit), giving pure dedicated keys to `E`, `T`, and `N` while packing rare letters into 2–3 letter Voronoi cells (`sony/song` is its top collision across 28k words, occurring only 12 times).

## 5. Literature Benchmarks Referenced
- **Foundational theory & semi-ambiguous grids:** Shannon (1951); Arnott & Javed (*AAC* 1992); Rau & Skiena (*JVLC* 1996); Lesher et al. (*IEEE TRE* 1998); MacKenzie et al. (*LetterWise*, UIST 2001); Green et al. (CHI 2004); Gong & Tarasewich (CHI 2005); *QWERTH* (Dunlop et al., MobileHCI 2012); *Optimal-T9* (Qin et al., ACM ISS 2018); Bi, Zhai, Kristensson & Vertanen (*VelociTap*, *WatchWriter*).
- **2024–2026 adaptive Voronoi, neural decoding & Pareto search:** *CATKey* and Voronoi touch-area optimization (including 2023–2026 gaze/touch-aware Voronoi key-region optimization); **FUTO Swipe** (layout-agnostic runtime-geometry TCN encoder, neural clarity layout optimization such as *KASROZ*, offline Context LM beam reranking, `swipe.futo.org`); continual Bayesian/BNN-surrogate human-in-the-loop personalization and multi-objective Pareto/*LayoutRL*/comfort studies (CHI/UIST/TOCHI 2024–2026); *3-Key-Input* (ICASSP 2026, `arXiv:2606.11642`, confirming OOV/tech tokens require fast explicit override + personal dictionary).
