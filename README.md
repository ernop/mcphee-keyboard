*Note: This README and repository documentation were produced by an AI coding agent working for @ernop at their request.*

---

# McPhee Keyboard

Personal Android keyboard (`InputMethodService`) built for precision tapping,
offline slide typing, persistent clipboard history, and
[personalized-spelling](https://github.com/ernop/mcphee) (`McPhee`) spellcheck
and repetition detection on-device.

## Features

- **Nav layout** (`Nav` key on the QWERTY bottom row): arrows, up/down, by-word moves, Home/End, a sticky `Select` toggle that extends the selection while moving, Select all, Cut/Copy/Paste. Arrows send DPAD key events (Ctrl for word, Shift while Select is on), so it works in Firefox. Arrow and word keys repeat on hold.

- **Top Edit & Word Utility Bar** — Always-visible 34dp action strip directly
  above the McPhee suggestion bar with top-level `Select all`, `Cut all`,
  `Copy all`, and `Clear` (clears the field without touching the clipboard, with
  `Undo`), plus word-scoped `→End`, `Del word`, `Del ←w`, and `Del w→` actions
  whenever the cursor is inside or touching a word.

- **Clean QWERTY Layout & Offline Slide Typing** — Light, high-contrast Canvas
  keyboard with shift/caps lock, two symbol layers, number/phone layouts,
  optional top number row, floating key preview, hold-to-pick alternates,
  dedicated Backspace (`⌫`) and forward `Del` keys with hold-to-repeat, a wider
  spacebar, and toggleable glide typing across QWERTY letter keys:
  - Offline SHARK² + key-alignment decoder over McPhee's bundled 30k frequency
    lexicon (`en-30k.txt`), 100k bigram model (`en-bigrams.txt`), common
    contractions, and synced personal dictionary words.
  - Auto-spacing, active shift casing, alternative-candidate chips in the top
    strip for one-tap replacement, and one-tap Backspace to remove the just-swiped
    word.
- **McPhee System Spell Checker** — Bundles an Android `SpellCheckerService`
  (`McPheeSpellCheckerService`) backed by the same process-wide McPhee engine
  and personal dictionary, adding live inline red typo underlines, blue
  grammar/style underlines (extra spaces, culture capitalization, sentence caps),
  and tap-to-fix suggestions inside Signal, Gmail, and native Android text fields.
- **McPhee Suggestion Strip & Panel** — Runs canonical `mcphee.js` (v3.14.3) in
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

# Build, install, enable, select McPhee Keyboard, and open the playground
./scripts/deploy.sh --full
```
