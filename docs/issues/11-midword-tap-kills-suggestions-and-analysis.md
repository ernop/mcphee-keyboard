# Issue 11 — Tapping Inside a Word (`ragibf|s`) Disables Suggestions, Wipes McPhee Issues Behind Fake `✓ McPhee ready`, and Shifts the Top Bar Half a Screen

- **Observed on:** Build `a3a4477` (Screenshots 5 → 6)
- **Example transition:** Cursor at `ragibfs|` (`[✕w] | [All] [Copy] [Cut] [Clear]` + `[! 1] [pickleball (pickle ball?)]`) → tap one character left to `ragibf|s` (`[←✕] [✕w] [✕→] [→|] | [All] [Copy] [Cut] [Clear]` + `[✓] McPhee ready`)
- **Status:** Open — awaiting product needs

## Observed behavior

- Moving the cursor inside a typo (`ragibf|s`) to fix it triggers three simultaneous failures:
  1. **Live word suggestions shut off** whenever the cursor has any word character to its right.
  2. **The existing `! 1 [pickleball (pickle ball?)]` issue disappears**, replaced by a green `✓` and `"McPhee ready"` even though `pickleball` and `ragibfs` are still right there in the text.
  3. **Extreme horizontal jump in the top bar:** `[←✕]`, `[✕→]`, and `[→|]` expand on the left, shifting `✕w` itself to the right and shoving `All / Copy / Cut / Clear` nearly half the width of the phone (jamming `Clear` against the right edge).

## Root cause in current code

1. **Mid-word cursor deliberately disables `TapWordSuggester`:**
   - [`TapWordSuggester.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt) (`extractActiveWord`, lines 1149–1154) immediately returns `null` if `textAfterCursor[0]` is a word character, digit, or `_`. Even when the user taps into a misspelled word specifically to fix it, zero replacement chips are computed.
2. **Analysis reset / null `ExtractedText` masquerades as green `✓ McPhee ready`:**
   - In rich-text/WebView editors (such as email compose), tapping into text can restart input (`onStartInput` with `restarting = false`), clearing `latestAnalysis = null` ([`KeyboardService.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt) lines 334–335), or cause `getExtractedText()` to return `null` (line 2163).
   - [`McpheeStripView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/McpheeStripView.kt) (lines 211–217, 374–388) renders `analysis == null` identically to a clean 0-issue check: green `✓` + `"McPhee ready"`.
3. **4-chip `WORD_INSIDE` expansion prepended left of static buttons:**
   - [`ActionUtilityBarView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/ActionUtilityBarView.kt) (lines 119–143) expands `WORD_END` (1 chip: `✕w`) into `WORD_INSIDE` (4 chips: `←✕`, `✕w`, `✕→`, `→|`) to the left of `All / Copy / Cut / Clear`, moving both `✕w` and every field button far rightward (compounding [Issue 06](06-bottom-row-nav-crowding-and-top-bar-jump.md)).

## Product needs

- Keep live word suggestions working when tapping inside a word.
- Never wipe existing McPhee issues behind a fake green `✓` / `"McPhee ready"` when moving the cursor inside a word.
- Eliminate the top-bar horizontal jump when entering a word (see [LAYOUT-AND-UI-DESIGN.md](../LAYOUT-AND-UI-DESIGN.md)).
