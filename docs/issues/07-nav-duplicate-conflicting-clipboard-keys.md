# Issue 07 — Duplicate `All`/`Copy`/`Cut` on `Nav` + Top Bar with Conflicting Scope (and No Jump to Unfixable Error)

- **Observed on:** Build `a3a4477` (Screenshot 3)
- **Example state:** `Nav` layout open with `[All] [Copy] [Cut] [Clear]` directly above `[Select] [Home] [↑] [End] [All]` and `[Cut] [Copy] [Paste] [⌫]`, plus dead `[oiecebof]` chip in the strip
- **Status:** Open — awaiting product needs

## Observed behavior

- When `Nav` is open, three actions appear **twice** on screen ~50dp apart: `All`, `Copy`, and `Cut`.
- **Hidden destructive mismatch:** The identically labeled buttons do **different things**:
  - Top bar `Copy` copies the **entire field** (`Copy all`).
  - Top bar `Cut` selects all and cuts the **entire field** (`Cut all`), even if the user just selected a single word using `Nav`'s `Select` + `◀ Word`.
  - `Nav` `Copy` and `Cut` operate on the **current selection only**.
- Three of the 14 `Nav` keys are spent duplicating the bar immediately above them, and `Nav` is needed in the first place partly because tapping an unfixable issue chip (`[oiecebof]`) does **not** jump the cursor to `oiecebof`.

## Root cause in current code

1. **Duplicate controls with divergent handlers:**
   - [`ActionUtilityBarView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/ActionUtilityBarView.kt) (lines 149–162) labels `onCopyAll()` as `"Copy"` and `onCutAll()` as `"Cut"` (renamed from `Copy all` / `Cut all` in commit `74b7dd6` to save width, hiding their whole-field scope).
   - [`KeyboardLayout.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/KeyboardLayout.kt) (lines 182–209) places `All`, `Cut`, and `Copy` on `navRows`, wired in [`KeyboardService.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt) (lines 2116–2134) to selection-scoped `android.R.id.copy` / `android.R.id.cut`, while `ActionUtilityBarView` remains visible above `Nav`.
2. **Tapping an unfixable issue chip opens the drawer instead of jumping to the word:**
   - [`KeyboardService.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt) (`onIssueChipClicked`, lines 949–971) only jumps the cursor for `echo` and `obscure` issues. For a typo with `bestFix == null` (like `oiecebof`), it opens `McpheePanelView` (which also has zero fixes to apply) instead of moving the caret to the word for manual editing.

## Product needs

<!-- List the product requirements and desired behavior this issue reveals. -->

- 
