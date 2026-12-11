# Issue 03 — Suggestion Strip Contention Between Active Word and Earlier-Message Issues

- **Observed on:** Build `a3a4477` (Screenshots 1 & 3; also reported directly across multi-sentence typing)
- **Example input:** `Testing a oiecebof software which might have b` → strip shows `[! 1] [been] [bug] [bu] [by] [oiecebof] [Clip] [⚙]`
- **Status:** Open — awaiting product needs

## Observed behavior

- While actively typing a new word at the end of a message (`b`), the 46dp strip mixes live completions for the current word (`been`, `bug`, `bu`, `by`) right alongside unresolved issues from the start of the message (`oiecebof`).
- When an earlier typo *does* have a McPhee fix, the pinned `backwardFixBtn` (up to `164dp` wide on the left) claims ~35–45% of the row and pushes active-word candidates into a cramped horizontal scroll zone.
- Conversely, when McPhee runs `nearestBackwardFix`, it strips `caret` (`delete opts.caret`), so an unfinished word currently being typed can also hijack the pinned blue fix button with a wrong fix (e.g. `inequa → unequal`) right next to real completions (`inequality`).

## Root cause in current code

1. **Single 46dp horizontal bar serves five competing roles:**
   - [`McpheeStripView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/McpheeStripView.kt) (lines 99–144, 232–357) places `statusBtn`, variable-width pinned `backwardFixBtn` (max `164dp`), scrollable `chipRow` (`activeSuggestions` + `priorAlts` + `remainingIssues` + `recentClips`), `Clip`, and `⚙` on one row.
   - There is no visual boundary or mode separation between current-word typing candidates and document-level review items.
2. **`nearestBackwardFix` ignores the active caret word:**
   - [`mcphee_bridge.js`](../../app/src/main/assets/mcphee_bridge.js) (lines 393–397) runs `delete opts.caret;` before `sw.nearestMisspellingBehind(text, caret, opts)`, so it fires on unfinished words touching the caret and holds onto old typos from the start of long messages while typing at the end.

## Product needs

<!-- List the product requirements and desired behavior this issue reveals. -->

- 
