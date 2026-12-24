# Issue 14 — Touches Starting on Spacebar Drag Upward into `v`/`b`/`n` and Type Letters Instead of Space

- **Observed on:** Build `a3a4477` / `be633f8` (discovered directly from pulled device telemetry `eval/data/latest.db` across 9,736 key events)
- **Telemetry evidence:**
  - `'b'`: **17 / 189 taps (9.0%)** had `canonical_y > 3.125` (touch started inside the Spacebar row, up to `y = 4.558`!)
  - `'v'`: **5 / 87 taps (5.7%)** started inside the Spacebar row (up to `y = 4.489`)
  - `'n'`: **6 / 352 taps (1.7%)** started inside the Spacebar row (up to `y = 3.959`)
  - `'z'`, `'x'`, `'c'`, `'m'`: **0** Spacebar-band touches
- **Status:** Open — smoking-gun root cause verified; high-priority Track B + ergonomics fix

## Observed behavior

- While typing rapidly, intended Spacebar taps frequently turn into `b`, `v`, or `n` stitched between words (`oiecebof`, `Ibjustvjee`, trailing `b` after words), driving a **35.3% backspace-to-tap ratio** (2,174 backspaces across 6,160 taps).

## Root cause in current code

1. **`ACTION_MOVE` lets a Spacebar press mutate into a letter key:**
   - [`KeyboardView.kt`](../../app/src/main/java/com/fuseki/mcpheekeyboard/ui/KeyboardView.kt) (lines 478–490) reassigns `pressedRow`/`pressedCol` to whichever key the thumb rolls onto once displacement exceeds `0.45 * unitW`.
   - When the thumb lands on Spacebar (`downY` in Spacebar band) and rolls slightly upward as it lifts, `ACTION_MOVE` switches `pressedKey` to `b`/`v`/`n`, and `ACTION_UP` commits that letter (while logging the original Spacebar `downY` as `canonicalTap`!).
   - Since telemetry schema v9 a press that slid onto another key is recorded as such (`key_changed`) and gives no canonical position.
2. **Short `44dp` key height amplifies upward roll across row boundaries:**
   - Commit `a3a4477` reduced `key_height` from `52dp` to `44dp` in [`dimens.xml`](../../app/src/main/res/values/dimens.xml), shrinking vertical margin between Spacebar and `v`/`b`/`n`.

## Product needs

- Never allow a touch that starts on the Spacebar to mutate into a letter key via `ACTION_MOVE` (lock Spacebar touches to Spacebar, or horizontal-only Spacebar cursor trackpad).
- Restore taller keys (`52–54dp`, with a taller `56dp` bottom row) and widen Spacebar by removing `Nav` from the bottom row.
- In the probabilistic tap decoder, use real `(x, y)` coordinates (including proximity to the Spacebar band) so borderline `v`/`b`/`n` touches still consider Space as a candidate.
