*Note: This README and repository documentation were produced by an AI coding agent working for @ernop at their request.*

---

# McPhee Keyboard

An Android keyboard focused on larger keys, direct editing controls, offline spelling and grammar checking, and fast text navigation. Built to work with [McPhee](https://github.com/ernop/mcphee) completely offline on the phone.

## Screenshots

All screenshots below were captured directly from the Android app.

### Larger Keys Through Combined Letters

Standard phone keyboards fit 26 narrow letters across the screen while leaving small Backspace and Delete keys. McPhee Keyboard includes a progression of layouts that combine compatible letters onto shared keys—from 1 combined pair down to 5 large keys (keeping all five vowels on separate keys)—while predicting the intended word as you type. Every layout in this series uses one uniform letter size across the whole board, omits dot separators, gives generous space to Backspace (`⌫`) and forward Delete (`Del`), and places word-jumping arrows (`◀W` / `W▶`) beside the spacebar.

![Combined-letter layouts across 12-key, 10-key, 8-key, and 5-key boards](docs/screenshots/combinable-ladder-overview.png)

### Visual Aids for Faster Letter Recognition

When multiple letters share a key, small visual adjustments can make each letter faster to spot. Each option can be turned on or off independently while typing:

- **Spread** — spaces letters evenly across each key instead of clustering them in the center.
- **Vowels** — highlights the five vowels (`a e i o u`) in blue so every key has a clear visual landmark.
- **Dim Rare** — dims the six rarest letters (`q z x j v k`) to lighter gray so common letters stand out immediately.
- **CAPS** — shows uppercase letters on the keys even when Shift is off (without changing lowercase typing).

![Comparison of Spread, Vowels, Dim Rare, CAPS, and all four combined](docs/screenshots/recognition-options.png)

### Optional Extra Rows & Alphabetical Keys

The tools row, autocomplete suggestions row, and number row can each be turned off separately. Hiding both top rows leaves only a slim strip with the layout menu (`KB ▾`). Turning on **A–Z Keys** sorts the letters alphabetically inside every combined key and keeps long-press popups in the exact same order.

![Comparison of default layout with alphabetical keys and hidden header rows](docs/screenshots/c16-default-vs-minimal.png)

### Live Layout Switcher

The `KB ▾` menu switches between combined-letter layouts, split thumb layouts, navigation-strip layouts, and standard QWERTY, changes keyboard height, and toggles options while keeping the keyboard active underneath for immediate testing.

![Live keyboard switcher showing layout buttons and option toggles](docs/screenshots/layout-chooser.png)

## What It Does

- **Combined-letter and standard layouts:** Switch freely between classic QWERTY, navigation-strip layouts, split thumb layouts, and progressive combined-letter boards (`C1`–`C21`). Long-pressing a combined key offers only the letters shown on that key, in the same order.
- **Direct cursor and deletion controls:**
  - Dedicated character (`←` / `→`) and word-jumping (`◀W` / `W▶`) arrows on the bottom row.
  - Drag horizontally across the spacebar to move the cursor.
  - Swipe left from Backspace (`⌫`) to delete a whole word, or use `✕w` on the suggestions bar.
  - Dedicated navigation pad with Home/End, sticky text selection, and error jumping.
- **Offline spelling, grammar, and repetition checks:** Catches typos, missing or extra spaces, capitalization errors, and grammar mistakes directly on the phone, with one-tap fixes and undo. Flags repeated words so you can jump between occurrences without automatic rewriting. Supports a personal dictionary and three formality levels (`casual`, `normal`, `formal`), plus system-wide underline checking.
- **Glide typing and personalized touch targets:** Optional slide typing across keys, plus optional touch calibration that adapts tap targets to where your thumbs actually land over time.
- **Tools bar and clipboard history:** One-tap access to full-text review, full-screen Writer mode, voice dictation, paste, and a searchable clipboard history (text and images) with pinning and reusable saved phrases.
- **Writer mode and handwritten cards:** Expand into a full-screen editor to review longer drafts with issue highlighting and an optional local writing archive (exportable to Markdown), or render text as offline handwritten-style image cards.

## Building From Source

For toolchain requirements, build scripts, and architecture notes, see [docs/SETUP.md](docs/SETUP.md) and [AGENTS.md](AGENTS.md).

```bash
# Run tests and build the app
./scripts/build.sh

# Build, install, enable, and select McPhee Keyboard on a connected phone
./scripts/deploy.sh --full
```
