# Issue 06 — Crowded `Nav`/`,` Bottom Row and Horizontal Jumping in the Top Utility Bar

- **Observed on:** Build `a3a4477` (Screenshots 1 → 3; also reported as issue #5 in conversation)
- **Example transition:** `might have b` (QWERTY, `[✕w] | [All] [Copy] [Cut] [Clear]`) → `might have b,` (switched to `Nav`, `[All] [Copy] [Cut] [Clear]`)
- **Status:** Open — awaiting product needs

## Observed behavior

- **Bottom-row crowding / mis-taps:** Between Screenshots 1 and 3, an unwanted comma `,` was typed right before entering `Nav` (`b` → `b,` + `Nav` layout). On QWERTY, `?123` (`1.2`), `Nav` (`0.9`), and `,` (`0.8`) sit tightly packed to the left of Space, making accidental `,` ↔ `Nav` hits frequent.
- **Top utility bar jumps horizontally on almost every word:** As soon as the cursor leaves a word (space, comma, period) or enters a word (first letter) or enters mid-word or gets an autocorrect undo (`↶ word`), `All`, `Copy`, `Cut`, and `Clear` jump left and right by variable widths — often right as the thumb moves toward them.

## Root cause in current code

1. **7-key QWERTY bottom row:**
   - [`KeyboardLayout.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/KeyboardLayout.kt) (lines 98–106) squeezes `?123` (`1.2`), `Nav` (`0.9`), `,` (`0.8`), `Space` (`4.0`), `.` (`0.8`), `Del` (`1.0`), and `↵` (`1.3`) onto one row, giving `,` and `Nav` very narrow hit targets directly adjacent to each other.
2. **Dynamic chips prepended left of static chips in `ActionUtilityBarView`:**
   - [`ActionUtilityBarView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/ActionUtilityBarView.kt) (lines 108–143) inserts `Undo` (`↶ word`), `←✕`, `✕w`, `✕→`, and `→|` **before** `All`, `Copy`, `Cut`, and `Clear` inside a single left-aligned `LinearLayout`.
   - Every transition between `WORD_NONE`, `WORD_END`, `WORD_START`, `WORD_INSIDE`, and `hasUndo` destroys all views (`chipRow.removeAllViews()`) and shifts the static buttons horizontally.

## Product needs

<!-- List the product requirements and desired behavior this issue reveals. -->

- 
