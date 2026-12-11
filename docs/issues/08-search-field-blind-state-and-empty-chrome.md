# Issue 08 — Blind/Dead `"McPhee ready"` State in Search Fields, Missing Next-Word Prediction, and 92dp Wasted Chrome

- **Observed on:** Build `a3a4477` (Screenshot 4)
- **Example state:** Google Search app with `baseball` in the search box (`IME_ACTION_SEARCH`) → top bar `[All] [Copy] [Cut] [Clear]` (no `✕w`), strip `[✓] McPhee ready [Clip] [⚙]`
- **Status:** Open — awaiting product needs

## Observed behavior

- While `baseball` is in the search box and the Google Search app displays 8 autocomplete continuations directly above the keyboard (`baseball playoffs`, `baseball games today`, …):
  1. `✕w` is missing from the top bar even though `baseball` is in the box.
  2. The McPhee strip shows `[✓]` and the dead placeholder text `"McPhee ready"` — zero active-word suggestions and zero next-word predictions.
  3. Two full 46dp bars (`92dp` total) sit above the keys showing mostly empty space and clipping search results in a short single-line search UI that already provides its own `×` clear button.
- Note: `"McPhee ready"` also only renders when `recentClips` is empty — if clips were not manually cleared between Screenshots 2 (11:02) and 4 (11:10), clip history retention/collection should also be verified.

## Root cause in current code

1. **Silent `InputConnection` blind spot on Android 12+ (`API 31+`):**
   - [`KeyboardService.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt) (`readSurrounding`, lines 2363–2387) calls `ic.getSurroundingText(beforeChars, afterChars, 0)` and, if the host app's custom search box returns `null`, **silently returns `SurroundingSnapshot("", "", false)`** without logging an error or reading `getTextBeforeCursor` — making the keyboard blind to `baseball` (hiding `✕w` and clearing `activeSuggestions`).
   - Similarly, `scheduleAnalyze` (line 2163) returns silently when `getExtractedText()` returns `null`, leaving `latestAnalysis == null`, which [`McpheeStripView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/McpheeStripView.kt) (lines 211–217) renders as a green `✓` (`count == 0`) + `"McPhee ready"`.
2. **No next-word prediction after a word boundary (if `"baseball "` has a trailing space):**
   - `TextEditPlanner.findCursorWord()` and `TapWordSuggester.extractActiveWord()` both return `null` after a trailing space (including the space auto-appended by `onActiveSuggestionClicked` at line 825).
   - Although `en-bigrams.txt` is already loaded in RAM, `TapWordSuggester` has no next-word prediction mode when `activeWord == null`, so the strip falls through to clips or the dead `"McPhee ready"` label (lines 374–388).
3. **No field-aware chrome density for search / single-line boxes:**
   - Both 46dp bars (`ActionUtilityBarView` + `McpheeStripView`) are always rendered at full height regardless of `EditorInfo.IME_ACTION_SEARCH` / single-line context.

## Product needs

<!-- List the product requirements and desired behavior this issue reveals. -->

- 
