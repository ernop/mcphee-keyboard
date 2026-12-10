# Smart Keyboard

Personal Android keyboard (`InputMethodService`) built for precise tapping,
persistent clipboard history, and [personalized-spelling](https://github.com/ernop/mcphee)
(`McPhee`) spellcheck and repetition detection on-device.

## Features

- **Clean QWERTY Layout (No Slide Typing)** — Dark, high-contrast Canvas
  keyboard with shift/caps lock, two symbol layers, number/phone layouts,
  optional top number row, floating key preview, hold-to-pick alternates,
  hold-to-repeat backspace, and a one-tap IME switcher key.
- **McPhee Suggestion Strip & Panel** — Runs canonical `mcphee.js` (v3.14.2) in
  an embedded QuickJS engine over both English Hunspell dictionaries, 30k word
  ranks, 100k bigrams (Viterbi split-word and contextual fixes), and word-origin
  data:
  - Color-coded issue chips above the keys (`misspelled`, `unknown`, `culture`,
    `doublespace`, `echo`, `obscure`, `caps`, `capitalization`).
  - One-tap auto-fixes for clear misspellings, Viterbi phrase splits, culture
    capitalization, and extra spaces, plus a `Fix` backward-fix chip and single-step
    `Undo`.
  - Occurrence cycling (`Jump`) for `echo` and `obscure` repetitions (never
    auto-fixed).
  - Expandable McPhee panel with per-app formality profiles (`casual` default for
    messaging apps, `normal`, `formal`), `+Dict`, `Ignore`, `Not rare`,
    `Dismiss repeat`, `Caps` style conversion, and `Origins` Anglo-Saxon swaps.
- **Persistent Paste History** — SQLite-backed clipboard capture on IME open and
  system clipboard events, quick-access recent clips when no McPhee issues are
  shown, in-keyboard clipboard drawer with pinning/deletion, and a full
  searchable history screen.
- **Interactive Test Playground** — Built into the companion launcher app so
  spelling, Viterbi splits, repetitions, and dictionary persistence can be
  tested right after install.

## Quick Start

Requires JDK 21 and Android SDK (platform 37.2, build-tools, platform-tools).
See [docs/SETUP.md](docs/SETUP.md) for toolchain details and [AGENTS.md](AGENTS.md)
for technical documentation.

```bash
# Verify McPhee asset sync, run JVM QuickJS tests, and build app-debug.apk
./scripts/build.sh

# Build, install, enable, select Smart Keyboard, and open the playground
./scripts/deploy.sh --full
```
