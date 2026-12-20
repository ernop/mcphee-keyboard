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
8. **`C9` (18 keys, top-row equal `Del`+`⌫`, balanced Row 2 `,`/`.`):** Same 18 superkeys as `C8`, with equal `18.3% Del` + `18.3% ⌫` on Row 0 flush-right (`w·e r t y·u·h o·k p | Del | ⌫`), `i·j` dropped into Row 1's QWERTY `j` slot (`a·q s d f g·v i·j l`, `7 × 10.1 mm`), `z·x` dropped back to Row 2 left (`Shift z·x c b n m , .`), and a spacious Row 3 (`?123 ← → Space(40%) ? ↵`).
9. **`C10` (16 keys, 6-col `C9`, `5+6+5`):** Merges `o·k + l → o·k·l` (widening Row 0 letters to `8.5 mm` and top-row `Del`+`⌫` to `20%` each) and adjacent `g·v + i·j → i·j·g·v` on Row 1 (`11.8 mm` home row; `99.73%` online top-1 / `100.00%` top-3).
10. **`C11` (15 keys, 6-col `C9`, `5+6+4`):** Adds adjacent `z·x + c → z·x·c` on Row 2 of `C10`, widening Row 2 letters to `11.1 mm` and `,`/`.` to `9.9 mm` (`99.70%` online top-1 / `100.00%` top-3).
11. **`C12` (14 keys, 5-col `C9`, `5+5+4`):** Folds `z·x` up into `a·q·z·x` and merges `d + f → d·f` so Row 1 becomes `5 × 14.2 mm` (`2×` QWERTY width) while keeping top-row `20% Del`+`⌫` (`99.59%` online top-1 / `99.996%` top-3).
12. **`C13` (13 keys, 5-col `C9`, `5+5+3`):** Adds `c + b → c·b` on Row 2 of `C12`, widening Row 2 letters (`c·b`, `n`, `m`) to `13.9 mm` (`99.45%` online top-1 / `99.996%` top-3).
13. **`C14` (12 keys, 5-col Super-Top `C9`, `4+5+3`):** Adds `w·e + r → w·e·r` on Row 0 of `C13`, widening top-row letters to `9.8 mm` and top-row `Del`+`⌫` to `22.4%` each (`99.07%` online top-1 / `99.98%` top-3; max 4 letters/key).
14. **`C15` (10 keys, 4-col Giant `C9`, `4+4+2`):** Extreme 4-col `C9` (`17.7 mm` home row, `19.8 mm` `n`/`l·m`, top-row `23% Del`+`⌫`, all 5 vowels separate; `98.28%` online top-1 / `99.87%` top-3).

### Remaining Next Merges Beyond `C8`/`C9` (18 → 17 keys)
Measured on Ernest's 20,064 real-word telemetry tokens (Hunspell-filtered 12,799-word lexicon + `en-bigrams` Viterbi; `C8`/`C9` base error `0.100%` / `20` errors):
- **Lowest-risk adjacent merges (`+0.03%`–`+0.065%` Viterbi):** `i·j+f` (`+0.030%`, `jar/far`), `i·j+g·v` (`+0.035%`, `jar/var`), `a·q+s` (`+0.035%`, `air/sir`, `coat/cost`), `a·q+z·x` (`+0.040%`, `sea/sex`, frees entire `z·x` key on Row 2), `s+z·x` (`+0.050%`, `test/text`), `g·v+m` (`+0.060%`, `same/save`), `z·x+c` (`+0.065%`, `codex/codec`).
- **Lowest-risk non-adjacent (`+0.005%`–`+0.010%`):** folding `z·x` into `o·k` or `i·j` (`+0.005%`, +1 error), or `b+z·x` (`+0.010%`).
- **High-risk merges to avoid (`+0.30%`–`+1.61%`):** `o·k+p` (`too/top`), `p+l` (`all/app`), `n+m` (`then/them`), `s+d` (`do/so`), `t+d` (`to/do`), `t+s` (`to/so`, `the/she`), `w·e+a·q` (`than/then`), `f+n` (`of/on`, `in/if`), and `i·j+o·k` (`+1.61%`, merges two vowels: `in/on`, `if/of`).

## 3. Literature Benchmarks Referenced
- **Information-theoretic floor & HMM/optimal partitioning:** Shannon (1951); Arnott & Javed (*AAC* 1992); Rau & Skiena (*JVLC* 1996); Lesher, Moulton & Higginbotham (*IEEE TRE* 1998); MacKenzie et al. (*LetterWise*, UIST 2001).
- **Semi-ambiguous QWERTY & learnability:** Green et al. (CHI 2004); Gong & Tarasewich (CHI 2005); BlackBerry SureType (14k); 1LineKeyboard (UIST 2011) / Minuum; **QWERTH** (Dunlop et al., MobileHCI 2012); **Optimal-T9** (Qin et al., ACM ISS 2018).
- **Continuous Bayesian & neural decoding:** Bi, Zhai, Kristensson & Vertanen (*VelociTap*, *WatchWriter*); *3-Key-Input* (ICASSP 2026, `arXiv:2606.11642`, confirming technical/OOV tokens require fast explicit override + personal dictionary).
