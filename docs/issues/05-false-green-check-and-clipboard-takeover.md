# Issue 05 — False Green `✓` and Clipboard URL Takeover on Unrecognized Active Word

- **Observed on:** Build `a3a4477` (Screenshot 2)
- **Example input:** `Ibjustvjee` in compose box → strip displays green `✓` and `<recent clip URL>`
- **Status:** Open — awaiting product needs

## Observed behavior

- With an obviously garbled 10-letter string (`Ibjustvjee`) sitting right at the cursor as the only text in the box:
  1. The status button on the left displays a **green checkmark `✓`**, falsely signaling zero issues.
  2. The suggestion area displays a **recent clipboard URL** in the exact slot where typing suggestions appear — one accidental tap pastes a URL straight into the middle of the word being typed.

## Root cause in current code

1. **Caret-word suppression makes `statusBtn` lie when the only word is active:**
   - [`KeyboardService.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt) (lines 2165–2177) passes `caret` into `engine.analyze()`, which suppresses the word touching the caret so users aren't nagged mid-word.
   - When the active word is the only text in the field, `analysis.counts.total == 0`, and [`McpheeStripView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/McpheeStripView.kt) (lines 211–217) unconditionally draws a green `✓` rather than distinguishing "active word unknown / unchecked" from "clean completed text."
2. **Empty `activeSuggestions` unconditionally falls through to clipboard chips mid-word:**
   - In [`McpheeStripView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/McpheeStripView.kt) (lines 262–372), when `TapWordSuggester.suggest()` returns empty and McPhee has no non-caret issues, `showedPrimaryContent` stays `false` and the strip falls straight through to `recentClips.take(3)` — even when `activeWord != null` (the user is actively mid-word!).

## Product needs

- Never display clipboard items in contexts where they are unsuitable (such as mid-word typing or pasting a URL into active prose).
- Compact pasteable URL previews by stripping redundant prefixes (`https://`, `http://`, `www.`) and aggregating/grouping repeated URLs by domain inside the Clip drawer.
- Use **absolute, deterministic visibility rules** for clipboard chips — do NOT use `"only if fresh"` time-expiry rules that force the user to track whether a clip is still considered fresh.
- Keep ALL saved clips accessible in the Clip drawer.
