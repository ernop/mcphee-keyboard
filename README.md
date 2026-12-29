*Note: This README and repository documentation were produced by an AI coding agent working for @ernop at their request.*

---

# McPhee Keyboard

An Android keyboard built around larger customizable keys, active typo and writing prompts, a personal dictionary that learns your vocabulary, and direct editing tools that help keep you from losing text.

<img src="docs/screenshots/keyboard-c16a.png" width="420" alt="McPhee Keyboard showing the C16A Astra layout with 10 combined letter keys, dedicated Backspace and Delete, cursor arrows, and the editing, tools, and suggestions rows">

*`C16A Astra`, one of the built-in combined-letter layouts: 10 wide letter keys in familiar QWERTY regions, dedicated Backspace (`⌫`) and forward Delete (`Del`), word and character cursor arrows, and the editing, tools, and suggestions rows.*

## Control Your Layout & Make Room on the Keys

Standard phone keyboards give rare letters like `Q`, `Z`, and `X` the same space as common letters, leaving every key cramped and leaving little room for editing controls. McPhee Keyboard starts on standard QWERTY on first install, and lets you adjust the layout live from the `KB ▾` dock whenever you want:

<img src="docs/screenshots/layout-chooser.png" width="420" alt="Live layout switcher dock open above the C16A Astra keyboard">

- **Combine letters for wider targets and fewer typos:** Stay on classic QWERTY, or switch to combined-letter layouts (`C1` through `C21`, including `C16A Astra`) that group compatible letters onto wider keys while predicting the intended word as you type.
- **Use the saved space for editing keys:** Combining rare letters opens room for larger `Backspace` and forward `Del` keys, dedicated character (`←` / `→`) and word (`◀W` / `W▶`) arrows, and top editing controls.
- **Keep multi-letter keys readable:** Every letter renders at one uniform size without dot separators, and long-pressing a combined key shows only the letters printed on it in the same order. Optional keycap aids add even letter spacing, blue vowels, dimmed rare letters, uppercase labels, or alphabetical letter order.
- **Adapt to your thumbs and screen:** Optional touch calibration adjusts tap targets to where your thumbs actually land over time. Choose `Compact`, `Normal`, or `Tall` height, and toggle the tools, suggestions, or number row independently.

<img src="docs/screenshots/keyboard-minimal-styled.png" width="420" alt="Minimal C16A Astra layout with tools and suggestions rows hidden, leaving the fixed editing row and slim layout strip">

*`C16A Astra` with the tools and suggestions rows hidden, leaving the fixed editing row and a slim `KB ▾` strip.*

## Catch Typos Instead of Letting Them Go

Most phone keyboards only suggest while you are on the current word and leave earlier mistakes alone once you press Space. Paired with [McPhee](https://github.com/ernop/mcphee), the keyboard checks the whole text field as you write and prompts you when something looks wrong:

- **Visible prompts and one-tap fixes:** Missed typos, missing or extra spaces, capitalization mistakes, and grammar errors show a count indicator (`! 1`) and offer one-tap fixes in the bar. Repeated words are highlighted so you can jump between them instead of being rewritten automatically.
- **Context-aware rules:** Uses casual rules in messaging apps and normal or formal rules elsewhere (configurable per app), and can also act as Android's system spell checker for inline underlines.
- **Personal dictionary that learns:** Learns the words, names, and spellings you actually use. You can save words, protect a reverted word from future autocorrect, or add a preference rule from the suggestions bar instead of undoing the same correction repeatedly.

## Edit Directly & Avoid Losing Text

- **Fixed editing row:** **Copy All · All · Copy · Paste · Cut · Undo · Clear** stay in fixed positions across apps (unavailable buttons stay dimmed; password fields disable the row). `Clear` leaves the clipboard alone and keeps `Undo` available until new text is entered or you switch fields.
- **Reversible Backspace slider:** Drag left from `⌫` to open a full-row ruler that marks words backward; slide right to un-mark words you want to keep (or return to the right edge to cancel), then release to delete with one-tap `Undo`. Single-tap `✕w`, Spacebar cursor dragging, and a sticky-selection navigation pad are also built in.
- **Clipboard history and saved phrases:** Searchable local history for copied text and images with pinning, plus reusable saved phrases with shortcut triggers.
- **Recoverable dictation and Writer mode:** Voice dictation (`🎤`) buffers live spoken text across the bar so you can review it before inserting and recover recent drafts if interrupted. A full-screen Writer view highlights issues across longer drafts and includes an optional local writing archive (off by default, exportable to Markdown) so longer text is not lost when an app resets.

## Local by Default

Word prediction, proofreading, touch calibration, clipboard history, and handwritten PNG card export all run locally on the phone with no account or cloud sync. Nothing typed in password fields is recorded. Optional AI rewrite and cloud image tools stay off unless you enter your own API key in Settings.

## Building From Source

For toolchain details and architecture notes, see [docs/SETUP.md](docs/SETUP.md) and [AGENTS.md](AGENTS.md).

```bash
# Run tests and build the app
./scripts/build.sh

# Build, install, enable, and select McPhee Keyboard on a connected phone
./scripts/deploy.sh --full
```
