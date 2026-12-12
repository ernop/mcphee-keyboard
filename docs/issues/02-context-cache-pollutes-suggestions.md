# Issue 02 — Context Cache Pollutes Live Suggestions with Deleted and Partial Prefixes

- **Observed on:** Build `a3a4477` (Screenshot 1)
- **Example input:** `Testing a oiecebof software which might have b` → strip offers `been`, `bug`, `bu`, `by`
- **Status:** Open — awaiting product needs

## Observed behavior

- After typing `might have b`, the keyboard suggests `bug` (#2) and the nonsense 2-letter token `bu` (#3), pushing common completions like `be` and `but` completely off the strip.
- Both `bug` and `bu` appear because an earlier edit in the same compose box passed through `bu` / `bug` before backspacing to `b`.

## Root cause in current code

1. **Monotonic append-only `cachedContextWords` ingests active prefixes, deleted words, and typos:**
   - [`KeyboardService.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt) appends into `cachedContextWords` in three places (`handleBoundaryCommit` line 1616, `refreshCursorAndSuggestions` line 1841, and `scheduleAnalyze` line 2188) and **never prunes** it until the input field changes.
   - `TapWordSuggester.extractContextWords()` ([`TapWordSuggester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt) lines 1174–1193) extracts every ≥2-letter token in the supplied text — including the active unfinished prefix (`bu`) and uncorrected typos (`oiecebof`).
2. **Oversized `CONTEXT_CACHE_BONUS = 4.2f` overrides language priors and even promotes non-lexicon tokens:**
   - In [`TapWordSuggester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt) lines 874–887, any word in `recentContextWords` gets a `-4.2` score bonus (and even out-of-vocabulary strings receive a synthetic rank of `5000` minus `4.2`!).
   - Verified against bundled `en-30k.txt` + `en-bigrams.txt` for `have` + `b`:
     - Baseline scores without cache: `been` (`3.61`), `by` (`5.37`), `be` (`5.58`), `but` (`6.19`); `bug` is `8.57` (rank 2,043) and `bu` is `9.39` (rank 10,251).
     - With `CONTEXT_CACHE_BONUS = 4.2`: `bug` drops to `4.37` (#2) and `bu` drops to `5.19` (#3), reproducing the exact strip order `[been] [bug] [bu] [by]`.
3. **Unfiltered rare 2-letter tokens in `en-30k.txt`:**
   - `en-30k.txt` includes junk/abbreviation 2-letter entries like `bu` (rank 10,251) that are not filtered out of `byFirstLetter` / `entryByLower`.

## Product needs

- Never suggest unresolved/unverified typos (like `oiecebof`) or deleted/partial prefixes (`bu`, `bug`) as autocomplete candidates.
- If a word is new, appears to be a typo, and is not resolved against the dictionary, treat it with high caution and never promote it into autocomplete or context-boosted suggestions.
