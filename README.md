*Note: This README and repository documentation were produced by an AI coding agent working for @ernop at their request.*

---

# McPhee Keyboard

An offline Android keyboard with larger keys, direct editing controls, and built-in spelling, grammar, and repetition checking (paired with [McPhee](https://github.com/ernop/mcphee)). Everything runs locally on the phone with no account or cloud sync, and nothing typed in a password field is recorded.

<img src="docs/screenshots/keyboard-c16a.png" width="420" alt="McPhee Keyboard showing the C16A Astra layout with 10 combined letter keys, dedicated Backspace and Delete, cursor arrows, and the editing, tools, and suggestions rows">

*One of the built-in combined-letter layouts (`C16A Astra`): 10 wide letter keys in familiar QWERTY regions with optional keycap styling (even letter spacing, blue vowels, dimmed rare letters, and uppercase labels), dedicated Backspace (`⌫`) and forward Delete (`Del`), word and character arrows, and the editing, tool, and suggestion rows.*

## Appearance & Layouts

On first install, the keyboard starts on a standard QWERTY layout so you can type immediately. When you want to adjust how it looks or behaves, `KB ▾` opens a live switcher directly above the keys so you can test changes in place:

<img src="docs/screenshots/layout-chooser.png" width="420" alt="Live layout switcher dock open above the C16A Astra keyboard">

- **Choice of layouts:** Stay on classic QWERTY, use a navigation-strip or split thumb layout, or try combined-letter layouts (`C1` through `C21`, including `C16A Astra`) that trade extra keys for wider targets while keeping vowels separate and predicting the intended word as you type.
- **Adjustable header and height:** Choose `Compact`, `Normal`, or `Tall` key height, and hide or show the tools row, suggestions row, or number row independently. Hiding tools and suggestions leaves the fixed editing row and a slim `KB ▾` strip.
- **Readable combined keys:** Every letter on a board renders at one uniform size without dot separators. Long-pressing a combined key shows only the letters printed on that key in the exact same order. Optional visual aids let you space letters out inside each key, highlight vowels in blue, dim rare letters, use uppercase keycaps, or sort letters alphabetically inside each key.

<img src="docs/screenshots/keyboard-minimal-styled.png" width="420" alt="Minimal C16A Astra layout with tools and suggestions rows hidden, leaving the fixed editing row and slim layout strip">

*The same `C16A Astra` keyboard configured minimally: tools and suggestions rows hidden, leaving the fixed editing row and slim `KB ▾` strip.*

## Typing, Navigation & Editing

The editing row keeps **Copy All · All · Copy · Paste · Cut · Undo · Clear** in fixed positions. Unavailable commands stay dimmed. **All** selects the field. **Copy** and **Cut** require selected text. **Clear** leaves the clipboard and clipboard history alone. **Undo** gives the cleared text back until something else is typed or pasted or another field starts; private fields have no Undo. Password fields disable the row.

- **Typing and touch adaptation:** Offline word prediction and autocorrect, optional glide typing across keys, and optional touch calibration that adapts tap targets to where your thumbs actually land over time.
- **Direct cursor and delete controls:** Character (`←` / `→`) and word-jumping (`◀W` / `W▶`) arrows, horizontal Spacebar drag to move the cursor, bidirectional slideable Backspace (drag left across the ruler track to mark words backward, slide right to un-mark or cancel at the right edge, and release to delete), single-tap word delete (`✕w`), plus a dedicated navigation pad with sticky text selection.
- **Voice dictation:** Built-in speech input (`🎤`) displays live spoken text across the suggestions bar before inserting it.

## Proofreading & Writing Tools

- **Offline spelling, grammar, and repetition checks:** Catches typos, missing or extra spaces, capitalization mistakes, and grammar issues in any app, with one-tap fixes, undo, and a personal dictionary. Repeated words are highlighted so you can jump between them rather than rewritten automatically. Uses casual rules in messaging apps and normal or formal rules elsewhere (configurable per app), and can also serve as Android's system spell checker for inline underlines.
- **Full-screen Writer mode:** A toolbar button (or Android's Share menu) opens a full-screen review editor with issue and word-origin highlighting, plus an optional local writing archive (off by default, exportable to Markdown).
- **Clipboard history and saved phrases:** Local searchable history for copied text and images with pinning, plus reusable saved phrases with shortcut triggers.
- **Handwritten cards and optional AI tools:** Converts text offline into handwritten-style PNG cards for chats or notes. Optional AI rewrite and cloud image tools stay off unless you add your own API key in Settings.

## Building From Source

For toolchain details and architecture notes, see [docs/SETUP.md](docs/SETUP.md) and [AGENTS.md](AGENTS.md).

```bash
# Run tests and build the app
./scripts/build.sh

# Build, install, enable, and select McPhee Keyboard on a connected phone
./scripts/deploy.sh --full
```
