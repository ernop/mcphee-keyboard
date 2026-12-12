# Issue 13 — Pressing Enter in Multi-Line Search Boxes Inserts a Newline Instead of Triggering Search

- **Observed on:** Build `a3a4477` / `be633f8` (reported alongside Issue 09 review as `09b`)
- **Example state:** Google Search app (`com.google.android.googlequicksearchbox`) with `IME_ACTION_SEARCH` label shown on the Enter key → tapping Enter inserts a newline instead of running the search; user has to tap Google's arrow button at the top of the screen
- **Status:** Open — root cause verified in code and telemetry; ready to fix

## Observed behavior

- In Google Search (and similar modern multi-line search bars), the keyboard renders the blue `Search` action key, but tapping it inserts `\n` instead of executing the search action.

## Root cause in current code

1. **Telemetry confirmation (`eval/data/latest.db`):**
   - Google Search (`com.google.android.googlequicksearchbox`) sessions report `inputType = 0x220001` and `0x2ac001` — **both** set `TYPE_TEXT_FLAG_MULTI_LINE` (`0x20000`) *alongside* `IME_ACTION_SEARCH` (without `IME_FLAG_NO_ENTER_ACTION`).
2. **Wrong precedence in `KeyboardService.handleEnter()`:**
   - [`KeyboardService.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt) (lines 1685–1708) checks:
     ```kotlin
     if (!multiLine && !noEnterAction && action != IME_ACTION_NONE && action != IME_ACTION_UNSPECIFIED) {
         ic.performEditorAction(action)
     } else {
         ic.commitText("\n", 1)
     }
     ```
   - Because `!multiLine` is checked before `action`, any wrapping/multi-line search box that requests `IME_ACTION_SEARCH` (or `GO` / `NEXT` / `PREVIOUS`) without setting `IME_FLAG_NO_ENTER_ACTION` falls straight through to `ic.commitText("\n", 1)`.

## Product needs

- When `!noEnterAction` and `action` is an explicit submit/navigation action (`IME_ACTION_SEARCH`, `IME_ACTION_GO`, `IME_ACTION_NEXT`, `IME_ACTION_PREVIOUS`, or `IME_ACTION_DONE` when not explicitly wanting newline), tapping Enter must invoke `ic.performEditorAction(action)` even if `TYPE_TEXT_FLAG_MULTI_LINE` is set.
- Keep `commitText("\n", 1)` for true multi-line prose editors (which either set `IME_FLAG_NO_ENTER_ACTION`, `IME_ACTION_NONE`, or `IME_ACTION_UNSPECIFIED`).
