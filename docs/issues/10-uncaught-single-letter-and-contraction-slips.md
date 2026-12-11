# Issue 10 — Single-Letter Non-Word Slips (`s` → `a`) and Contextually Clear Contractions (`that id love`) Escape Both Suggester and McPhee

- **Observed on:** Build `a3a4477` (Screenshots 5 & 6)
- **Example input:** `... that id love to ... I've got s pickleball event ...` (intended: `that I'd love`, `got a pickleball event`)
- **Status:** Open — awaiting product needs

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
