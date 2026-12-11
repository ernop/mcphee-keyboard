# McPhee Keyboard Project Plan

Personal Android keyboard (`InputMethodService`) built from scratch in Kotlin,
running canonical McPhee (`mcphee.js`) via embedded QuickJS alongside deep
SQLite paste history and configurable AI actions.

See [docs/MCPHEE-INTEGRATION.md](docs/MCPHEE-INTEGRATION.md) for the settled
McPhee architecture and measurements, and [docs/EXISTING-PROJECTS.md](docs/EXISTING-PROJECTS.md)
for the open-source survey.

## Completed Phases

### Phase 1: Precise QWERTY Foundation
- [x] `InputMethodService` lifecycle, field-type detection (`QWERTY`, `NUMBER`, `PHONE`), and dynamic Enter action labels
- [x] Shift state machine (`OFF` / `SHIFTED` / `CAPS_LOCK`), symbol layers (`SYMBOLS_1`, `SYMBOLS_2`), optional number row, and height presets
- [x] Floating key preview, long-press alternate character popup, hold-to-repeat Backspace (`⌫`) and forward `Del` keys, haptic toggle, and IME picker button
- [x] Offline slide (glide) typing across QWERTY letter keys powered by SHARK² + key-alignment decoding over bundled `en-30k` / `en-bigrams` + McPhee custom dictionary words, with tapered Canvas trail, candidate swap chips in the top strip, auto-spacing, single-tap swipe-backspace, and Settings toggle
- [x] Android 15–17 navigation bar bottom inset handling (`WindowInsetsCompat`)

### Phase 2: Persistent SQLite Paste History & Local Typing Telemetry
- [x] `ClipboardStore` (`SQLiteOpenHelper`) with category detection (`text`, `url`, `code`), pinning, duplicate timestamp bumping, search, and pruning of unpinned items
- [x] `ClipboardRepository` capturing system clipboard on IME focus/show (`Android 10+` compliant) and clipboard change events
- [x] Quick-bar clips in the top strip when McPhee finds zero issues, in-keyboard clipboard drawer (`ClipboardPanelView`), and full searchable `ClipboardHistoryActivity`
- [x] Local typing telemetry (`TelemetryStore` + `TelemetryRepository` in `mcphee_telemetry.db`, toggleable in Settings, password/Direct Boot excluded) with `./scripts/pull-telemetry.sh` and `scripts/eval-telemetry.py`

### Phase 3: Canonical McPhee Integration (v3.14.2 via QuickJS)
- [x] Verbatim `mcphee.js` + dual Hunspell dictionaries + 30k frequencies + 100k bigrams + 60k word origins synced via `scripts/sync-mcphee.sh`
- [x] `McPheeEngine` running `quickjs-kt-android` (with `quickjs-kt-jvm` substitution for host unit tests) and `SharedPreferences` `localStorage` bridge
- [x] Debounced `ExtractedText` analysis with caret-word hiding, fail-closed `TextEditPlanner` span verification, and single-step `Undo`
- [x] Top `McpheeStripView` (issue chips, backward `Fix`, status/retry recovery) and expandable `McpheePanelView` (`Issues`, `Caps`, `Origins`, `Dict`, per-package formality profiles)
- [x] Interactive test playground inside `SettingsActivity`

## Planned Phases

### Phase 4: Remote Dictionary Hub Sync
- [ ] Configure authenticated server hub URL (`/<ADMIN_PREFIX>/api/mcphee/dict/`) in `settings.json` / Settings UI
- [ ] Connect McPhee's built-in `options.remote` `fetch` bridge to `HttpURLConnection`/OkHttp so personal dictionary, ignored words, and `notRare` sets union-sync across desktop, web, and phone

### Phase 5: Explicit LLM Action Toolbar
- [ ] Configurable outer-prompt buttons (`{{input}}`) configured via explicit backend choice (`local` llamafile/Ollama on LAN vs explicit remote API key, with visible error notices and zero silent fallbacks)
- [ ] Selection / full-field preview and one-tap Undo on replacement

### Phase 6: Cross-Session Rare-Word Repetition Log
- [ ] Local timestamp-only rare-word index across apps and days ("don't use *obstreperous* twice in a week") without storing typed prose
