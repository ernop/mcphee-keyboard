# Issue 10 — Single-Letter Non-Word Slips (`s` → `a`) and Contextually Clear Contractions (`that id love`) Escape Both Suggester and McPhee

- **Observed on:** Build `a3a4477` (Screenshots 5 & 6)
- **Example input:** `... that id love to ... I've got s pickleball event ...` (intended: `that I'd love`, `got a pickleball event`)
- **Status:** Lone letters and contractions are weighed at Space like any other word

## Current rules

- **Space** weighs every word that could be meant, one of a single letter too ("How the word is chosen" in
  [KEYBOARD-VOCABULARY.md](../KEYBOARD-VOCABULARY.md)): `a` or `I` takes the place of a lone letter beside it when
  the press was near the edge between the two keys and the word often follows the one before. `id`, `its` or `were`
  become `I'd`, `it's` or `we're` the same way, by the word before them.
- **The checker** changes `s` to `a` only between two words that `a` stands between (`McPheeEngine.isPlaceForA`),
  and `id` to `I'd` only before a verb and not after a word like `user` or `your`.

Until 2026-12-23 every lone `s` became `a`, also in `(s)`; then, until 2026-12-24, only after words that `a` often
follows, wherever the key was pressed. Measured on the user's own texts (2026-12-24), as if `s` had been typed for
every lone letter there, by where the press was on the way from the middle of `s` to the middle of `a`:

| Letter in the text | Space writes `a`: up to 0.3 | 0.35 | 0.4 | 0.45 |
|---|---:|---:|---:|---:|
| `a` | 8 of 1,071 | 182 | 586 | 784 |
| another letter | 0 of 245 | 2 | 14 | 34 |
| `s` | 0 of 29 | 4 | 4 | 4 |

The recording has 10 lone letters typed for `a` or `I` on boards with one letter per key: Space corrects one of them,
the rule before none. Of 21 others typed there it changes one.

What the checker reads as `a` (2026-12-23, letters between two words; elsewhere it changes none): 510 of 615 `a`, 4 of
98 other letters, 0 of 28 `s`. Its `id` rule is unchanged:
it applies to 8 of the 17 `id` in those texts, all meant as `I'd`, and misreads 2 of 329 nouns used like `id`
(`name`, `number`).

## Observed behavior

- Two obvious typos sit cleanly in the completed prose with **zero** auto-correction on Space and **zero** McPhee issue chips afterward (`! 1` only flags `pickleball`):
  1. Standalone `s` in `I've got s pickleball event` (`s` is right next to `a` on QWERTY, and `s` is not a standalone English word).
  2. `id` in `that id love to` (overwhelmingly `I'd`, not the noun `id`).

## Root cause in current code

1. **1-letter slips are skipped in both `TapWordSuggester` and canonical `mcphee.js`:**
   - [`TapWordSuggester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt) (line 191) gates spatial and OSA correction behind `lower.length in 2..MAX_SPATIAL_LEN`. A 1-letter tap adjacent to `a` (`s`, `q`, `w`, `z`) or `I` (`u`, `o`, `j`, `k`) is never corrected on Space.
   - Canonical [`mcphee.js`](../../app/src/main/assets/mcphee/mcphee.js) (line 1167: `if (word.length <= 1 || /[\p{N}_]/u.test(word)) return "ok";`) unconditionally marks every 1-character token valid, even though only `a` and `I` are valid standalone English words in prose.
2. **Ambiguous contractions (`id` / `I'd`, `ill` / `I'll`, `were` / `we're`) never auto-correct and ignore following-word context:**
   - [`TapWordSuggester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt) (lines 171–183) sets `autoEligible = false` unconditionally for `AMBIGUOUS_CONTRACTIONS`, and `"that"` is not in `PREV_CONTRACTION_CUES` (lines 1065–1069).
   - Because `"id"` is in Hunspell, `mcphee.js` does not re-evaluate `id` once the next word (`love`, `like`, `rather`, `have`, `be`) makes `I'd` unambiguous after the fact.

## Product needs

<!-- List the product requirements and desired behavior this issue reveals. -->

- 
