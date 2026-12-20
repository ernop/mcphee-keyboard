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
8. **`C9` (18 keys, Balanced `8/8/8` Option A):** `q·z·x` rare corner (`0.38%` combined) shifts `w·e` inward (`x = 18%`) beside wide `20% ⌫` on Row 0; Row 1 holds `8` equal `1.0u` keys (`a s d f g·v i·j ? Del`, pure `a`, promoted `?`, normal-width `Del`); Row 2 drops `l` beside `m` (`Shift c b n m l , .`); Row 3 centers a `50%` Spacebar (`25%..75%`, matching Ernest's measured `0.50..0.63` landing zone) straddled by `←` and `→` (`?123 ← Space → ↵`).
9. **`C10` (16 keys, `8/7/7` `C9`):** Adds two adjacent horizontal merges (`i·j·g·v` on Row 1, `m·l` on Row 2; `99.71%` online top-1 / `100.00%` top-3).
10. **`C11` (15 keys, Symmetric `7/7/7` `C9`):** `10.1 mm` keys across all 3 rows with `24%` top `⌫` via `o·k·l` (Row 2 beside `m`), `i·j·g·v`, and `c·b` (`99.60%` online top-1 / `100.00%` top-3).
11. **`C12` (14 keys, `7/7/6` `C9`):** Folds `c → a·c` and `b → f·b`, widening Row 2 letters (`n`, `m`, `o·k·l`) to `14.4 mm` (`99.44%` online top-1 / `100.00%` top-3).
12. **`C13` (13 keys, `7/6/6` `C9`):** Merges `d + f·b → d·f·b` for an `11.8 mm` Row 1 + `14.2 mm` Row 2 (`99.18%` online top-1 / `99.99%` top-3; max 4 letters/key).
13. **`C14` (12 keys, Symmetric `6/6/6` Mega `C9`):** Adds `w·e·r` on Row 0 for `11.8 mm+` keys across all 3 rows and `24%` top `⌫` (`98.73%` online top-1 / `99.98%` top-3; max 4 letters/key).
14. **`C15` (11 keys, `6/6/5` Giant `C9`):** Keeps `q·z·x` protecting `e` while merging `o·k·p`, `i·j·g·v·f·b`, and `m·l` for `20.8 mm` `n`/`m·l` keys (`96.88%` clean top-1 / `99.51%` top-3; `93.90%` unfiltered).
15. **`C16` (10 keys, `5/6/5` Giant `C9`):** Folds `q·z·x` down into `q·z·x·a·c` on Row 1, dropping Row 0 to 4 giant `14 mm` letter tiles + `24% ⌫` (`96.73%` clean top-1 / `99.49%` top-3; only `-0.15%` below `C15`).
16. **`C17` (9 keys, Symmetric `5/5/5` Giant `C9`):** Drops `d` into `d·m·l` directly beneath it for a symmetric `5-5-5` grid of `14–21 mm` tiles (`95.61%` clean top-1 / `99.43%` top-3; max 6 letters/key).
17. **`C18` (8 keys, `5/4/5` T9-Killer QWERTY):** Folds `s` into `q·z·x·a·c·s` for `23 mm` Row 1 tiles and max 6 letters/key (`94.18%` clean top-1 / `99.02%` top-3 — **beats classic 8-key alphabetical T9's `92.00%` by `+2.18%`** while keeping all 5 vowels separate).
18. **`C19` (7 keys, `5/4/4` Ultra Giant):** Places `d` onto `d·i·j·g·v·f·b` and merges `n·m·l` into a single `42 mm` Row 2 paddle (`91.97%` clean top-1 / `98.35%` top-3 — virtually ties 8-key T9 with only 7 letter keys).
19. **`C20` (6 keys, Symmetric `4/4/4` Mega):** Merges `t` into `t·y·u·h` for a completely symmetric `4-4-4` grid of `18–42 mm` giant tiles with all 5 vowels still separated (`87.70%` clean top-1 / `97.41%` top-3).
20. **`C21` (5 keys, `4/3/4` Five-Vowel Paddle):** Experimental 5-letter-key frontier giving **one giant `18–46 mm` paddle per vowel** (`w·e·r`, `t·y·u·h`, `o·k·p·m·l`, `q·z·x·a·c·s`, `d·i·j·g·v·f·b·n`; `81.91%` clean top-1 / `96.21%` top-3).

### Remaining Next Merges Beyond `C8`/`C9` (18 → 17 keys)
Measured on Ernest's 20,064 real-word telemetry tokens (Hunspell-filtered 12,799-word lexicon + `en-bigrams` Viterbi; `C8`/`C9` base error `0.100%` / `20` errors):
- **Lowest-risk adjacent merges (`+0.03%`–`+0.065%` Viterbi):** `i·j+f` (`+0.030%`, `jar/far`), `i·j+g·v` (`+0.035%`, `jar/var`), `a·q+s` (`+0.035%`, `air/sir`, `coat/cost`), `a·q+z·x` (`+0.040%`, `sea/sex`, frees entire `z·x` key on Row 2), `s+z·x` (`+0.050%`, `test/text`), `g·v+m` (`+0.060%`, `same/save`), `z·x+c` (`+0.065%`, `codex/codec`).
- **Lowest-risk non-adjacent (`+0.005%`–`+0.010%`):** folding `z·x` into `o·k` or `i·j` (`+0.005%`, +1 error), or `b+z·x` (`+0.010%`).
- **High-risk merges to avoid (`+0.30%`–`+1.61%`):** `o·k+p` (`too/top`), `p+l` (`all/app`), `n+m` (`then/them`), `s+d` (`do/so`), `t+d` (`to/do`), `t+s` (`to/so`, `the/she`), `w·e+a·q` (`than/then`), `f+n` (`of/on`, `in/if`), and `i·j+o·k` (`+1.61%`, merges two vowels: `in/on`, `if/of`).

## 3. Literature Benchmarks Referenced
- **Information-theoretic floor & HMM/optimal partitioning:** Shannon (1951); Arnott & Javed (*AAC* 1992); Rau & Skiena (*JVLC* 1996); Lesher, Moulton & Higginbotham (*IEEE TRE* 1998); MacKenzie et al. (*LetterWise*, UIST 2001).
- **Semi-ambiguous QWERTY & learnability:** Green et al. (CHI 2004); Gong & Tarasewich (CHI 2005); BlackBerry SureType (14k); 1LineKeyboard (UIST 2011) / Minuum; **QWERTH** (Dunlop et al., MobileHCI 2012); **Optimal-T9** (Qin et al., ACM ISS 2018).
- **Continuous Bayesian & neural decoding:** Bi, Zhai, Kristensson & Vertanen (*VelociTap*, *WatchWriter*); *3-Key-Input* (ICASSP 2026, `arXiv:2606.11642`, confirming technical/OOV tokens require fast explicit override + personal dictionary).
