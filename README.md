*Note: This README and repository documentation were produced by an AI coding agent working for @ernop at their request.*

---

# McPhee Keyboard

Personal Android keyboard (`InputMethodService`) built in native Kotlin and Rust (`harper-core` JNI) for precision tapping, combinable-key QWERTY experiments, offline slide typing, persistent clipboard history, and on-device [McPhee](https://github.com/ernop/mcphee) spelling, grammar, and repetition checking.

## Screenshots

All screenshots below are captured directly from the compiled Android IME (`LayoutScreenshotTest`, Pixel 9 Pro XL `448dp` width, `Tall` height preset).

### Combinable-QWERTY Ladder (`C1`–`C21`)

Uniform board-wide letter sizing, dot-free merged keys, equal-width rows, enlarged Backspace (`⌫`) and forward `Del`, and symmetric word-jumping arrows (`◀W ← Space → W▶`), scaling from 25-key single-merge QWERTY down to 5-key 5-vowel paddles while keeping all five vowels on distinct keys:

![Combinable-QWERTY progression across C14, C16, C18, and C21](docs/screenshots/combinable-ladder-overview.png)

### Keycap Recognition Options (`Spread`, `Vowels`, `Dim Rare`, `CAPS`)

Each visual recognition aid toggles independently in the live Keyboard Chooser (`KB ▾`) and Settings:

![Comparison of Spread, Vowels, Dim Rare, CAPS, and combined on C16 and C18](docs/screenshots/recognition-options.png)

### Independent Header Rows & Alphabetical Key Order

The tools row, autocomplete/suggestions row, and number row each toggle independently; hiding both header rows collapses the top chrome to a slim `KB ▾` strip. Enabling `A–Z Keys` sorts letters alphabetically inside each combined key (synchronized 1:1 with long-press popups):

![C16 default mode compared with A-Z Keys enabled and extra header rows hidden](docs/screenshots/c16-default-vs-minimal.png)

### Live Keyboard Chooser

Switches layouts (`C1`–`C21`, split/experimental `R1`–`R5`, nav layouts `A1`–`A3`, and `Classic`), height presets, header rows, keycap options, and per-layout telemetry stats directly above the active keyboard:

![Live Keyboard Chooser dock showing layout selector and live toggle pills](docs/screenshots/layout-chooser.png)

## Features

- **Native Kotlin + Rust `harper-core` Engine** — Runs McPhee's Hunspell dictionaries (`en_US` + `en_US_2026`), 30k frequency lexicon, 100k bigram model (Viterbi split-word and contextual fixes), word-origin data, and Rust `harper-core` grammar checks natively on-device with zero JavaScript runtime.
- **Progressive Combinable-QWERTY Ladder (`C1`–`C21`) & Experimental Layouts (`R1`–`R5`, `A1`–`A3`)** — Unlimited k-way superkey disambiguation in `TapWordSuggester` and `SwipeDecoder`, 1:1 keycap-to-long-press popup ordering, uniform board-wide letter sizing, and optional 2D Voronoi touch-hitbox adaptation learned from local typing history.
- **Unified 2-Row Tool & Suggestion Area** — Top row (`McP` full-text review, Writer mode expand, `AI` tools, `Clip` history, voice dictation, `Paste`) and bottom row (`✕w` word delete, active-word predictions, live voice preview, and global-fix overflow), with a right-aligned `KB ▾` chooser toggle and independent visibility toggles for each row.
- **Navigation & Word-Jumping Arrows** — Dedicated `◀W` / `W▶` word-jump and `←` / `→` character arrows on `C9`–`C21`, Spacebar horizontal cursor trackpad, Backspace swipe-left whole-word delete, plus full `Nav` layer (`Home`/`End`, sticky `Select`, `◀ Err`/`Err ▶`).
- **McPhee Panel & System Spell Checker** — Color-coded issue chips (`misspelled`, `unknown`, `culture`, `doublespace`, `echo`, `obscure`, `caps`), one-tap fixes with single-step `Undo`, occurrence stepping for repetitions (never auto-replaced), per-app formality profiles (`casual`, `normal`, `formal`), personal dictionary management, and an Android `SpellCheckerService`.
- **Persistent Clipboard, Personal Phrases, Writer Mode & Handwriting PNGs** — Local SQLite clipboard history (text and images) with pinning and search, reusable text snippets/phrases, full-screen Writer mode with optional local Markdown-exportable writing archive, and offline handwritten PNG card rendering.

## Quick Start

Requires JDK 21, Rust toolchain (if rebuilding `harper-jni`), and Android SDK (platform 37.2, build-tools, platform-tools). See [docs/SETUP.md](docs/SETUP.md) for toolchain details and [AGENTS.md](AGENTS.md) for architecture and engineering notes.

```bash
# Run JVM unit tests (native Kotlin McPhee, Harper JNI, TapWordSuggester, SwipeDecoder) and build app-debug.apk
./scripts/build.sh

# Build, install, enable, select McPhee Keyboard, and open the test playground
./scripts/deploy.sh --full

# Capture real on-device screenshots safely without uninstalling the app or wiping user data
./scripts/capture-layout-screenshots.sh
```
