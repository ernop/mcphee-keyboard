# Issue 12 — Modern Dictionary Gap (`pickleball` Flagged as `pickle ball?`) and High Friction to Learn Words

- **Observed on:** Build `a3a4477` (Screenshot 5)
- **Example input:** `... pickleball event today ...` → strip shows `[! 1] [pickleball (pickle ball?)]`
- **Status:** Open — awaiting product needs

## Observed behavior

- Common modern word `pickleball` is flagged as misspelled with a bogus split suggestion `pickle ball?`.
- There is no inline one-tap `+Dict` or `Ignore` action on the strip chip: tapping `[pickleball (pickle ball?)]` opens the full McPhee drawer, adding extra taps just to teach a valid word.
- In WebView/rich-text email compose bodies, no inline red underline appears on `pickleball` or `ragibfs`, so the strip chip is the only visible indicator.

## Root cause in current code

1. **Missing entry in bundled Hunspell dictionaries:**
   - Neither `app/src/main/assets/mcphee/vendor/typo/en_US.dic` nor `en_US_2026.dic` (synced verbatim from upstream `mcphee`) contains `pickleball`.
   - Because `pickle` and `ball` are both valid words, McPhee's compound splitter proposes `pickle ball` as a non-automatic suggestion (`bestFix == null`).
2. **Strip chip has no quick-learn / dismiss path:**
   - [`McpheeStripView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/McpheeStripView.kt) (line 411) renders `"${issue.value} (${issue.suggestions.first().to}?)"` for issues with `bestFix == null`, and [`KeyboardService.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt) (`onIssueChipClicked`, lines 967–970) always opens `McpheePanelView` instead of offering a fast `+Dict` / `Ignore` action (e.g., long-press or secondary pill).

## Product needs

- **Verified working today (inside McPhee drawer):** `onAddCustomWord()` persists the word in McPhee's `SharedPreferences` custom dictionary, immediately pushes it to both `SwipeDecoder` and `TapWordSuggester` via `SwipeEngineHolder.updateUserLists()`, and invalidates McPhee's analysis cache.
- **Needed improvements:** Make `+Dict` 1-tap inline (zero multi-step drawer friction) and turn off / avoid the Android OS system `Add to dictionary` popup (`McPheeSpellCheckerService` → system `UserDictionary`), which McPhee ignores and `@ernop` dislikes.
