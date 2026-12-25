# McPhee Keyboard Project Plan

Personal Android keyboard (`InputMethodService`) built from scratch in native
Kotlin + Rust Harper JNI (`McPheeEngine` + `HarperGrammarBridge`) over canonical
McPhee spec/dictionary assets (`spec/rules.json`, `en_US_2026`, `en-30k`,
`en-bigrams`, `en-origins`), alongside persistent SQLite clipboard history,
decoupled personal knowledge (`PersonalKnowledgeStore`), causal v2 telemetry,
and configurable AI actions.

See [docs/LAYOUT-AND-UI-DESIGN.md](docs/LAYOUT-AND-UI-DESIGN.md) for the active Android-first
architecture, layout redesign, space-agnostic decoder, and unified Track A/B/C roadmap;
[docs/issues/README.md](docs/issues/README.md) for all tracked field-test and telemetry issues
(`01`–`14`); [docs/MCPHEE-INTEGRATION.md](docs/MCPHEE-INTEGRATION.md) for the native McPhee
engine integration and parity contract; [docs/KEY-BORDERS.md](docs/KEY-BORDERS.md) for how the keyboard learns
where each key is pressed; and [docs/EXISTING-PROJECTS.md](docs/EXISTING-PROJECTS.md)
for the open-source survey.

## Long-Term North Star: Continuous Cross-Device Personalization Loop

McPhee Keyboard is built for one sole user (`@ernop`) as a unified, continually
improving personal input and editing system across all of @ernop's devices (Android
phone now; Linux PC on Ubuntu and Windows laptop later). As more typing data
accumulates across devices, future sessions must treat this iterative loop as the
central direction of the project:

1. **Continuous telemetry collection:** Record structured session, touch
   coordinate, glide trajectory, offered suggestion, accept, ignore, revert,
   undo, and manual edit outcomes locally on device (never the content of password,
   number, no-learning or still-locked fields, and never committing private databases
   or logging prose to Logcat). Live on Android in `mcphee_telemetry.db` via
   `TelemetryStore` and `TelemetryRepository`, pulled privately to `eval/data/`
   with `./scripts/pull-telemetry.sh` and inspected via `scripts/eval-telemetry.py`.
2. **Data-driven failure mining and evaluation:** Measure auto-correct survival,
   suggestion rank acceptance, ignore/revert clusters, and per-key spatial
   offsets from pulled telemetry, export real failure cases into replayable JSON
   sets, and expand `TypingEvalSuiteTest` so real typos and regressions are
   tested automatically on every build.
3. **Unrestricted, modality-aware correction algorithms:** Never restrict typo
   recovery to same-length swaps or Hamming-1 / edit-1 scans. Continuously
   refine multi-edit (`OSA <= 2` and beyond), length-changing, transposition,
   split/merge, real-word neighbor, and contextual ranking models tuned to each
   input modality (mobile thumb tap, mobile slide/glide, and physical PC/laptop
   keyboard), adding lightweight local contextual reranking when justified by
   measured gains on personal data.
4. **Cross-device convergence:** Bring the same McPhee prior-typo fix key,
   alternative fix chips, tone/capitalization controls, navigation ergonomics,
   shared personal vocabulary, and unified device- and modality-tagged telemetry
   to Linux PC (Ubuntu) and Windows laptop so every pulled session improves the
   entire personal typing model across all three platforms.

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

### Phase 3: Native Kotlin McPhee Engine & Cross-Platform Spec Parity (Completed)
- [x] Canonical `spec/rules.json`, `spec/parity-fixtures.json`, and linguistic data assets (`en_US_2026` base dictionary, `en-30k`, `en-bigrams`, `en-origins`) synced via `scripts/sync-mcphee.sh` (`--data-only`)
- [x] Native Kotlin `McPheeEngine` + `HunspellDictionary` + character-lattice Viterbi phrase decoder + Rust `harper-core` JNI grammar engine (`HarperGrammarBridge`), verified by `CrossPlatformParityTest`
- [x] Decoupled `PersonalKnowledgeStore` (`mcphee_personal_knowledge.db`) for custom words, ignored words, not-rare words, repeat-exempt words, personal typos, and private/public personal snippets
- [x] Causal schema v2 telemetry (`mcphee_telemetry.db`) linking operations via `operation_id` / `target_operation_id`, full press/release tap timings, `ui_events`, and `draft_commits`
- [x] Debounced `ExtractedText` analysis with border-scrubbed ghost-placeholder quarantine (`InputBufferBorder`), fail-closed `TextEditPlanner` span verification, and single-step `Undo`
- [x] Top `McpheeStripView`, `ActiveWordStripView`, expandable `McpheePanelView`, and interactive test playground inside `SettingsActivity`

## Active Track (2026-12-25): Personal Ernie Keyboard Style Exploration

Top priority across both `mcphee-keyboard` and `mybrowser/projects/input-stats`: help `@ernop`
discover, customize, and test his ideal personal mobile keyboard style (free-form key placement,
curved right-thumb arcs, lower letter zones, asymmetric key sizes, interlocking Voronoi polygons,
and instant phone preview without APK rebuilds):

- [x] Unified single `master` branch combining live-letters preview, grammar/contraction reranking, learned aim borders, persistent voice dictation, and arbitrary-position free-form Voronoi boards (`BoardFile`, `BoardCells`, `BoardOnScreen`, `BoardLabels`, `BoardImportActivity`, DB v12 `boards` table)
- [x] Interactive browser Layout Studio (`http://input-stats.localhost/boards`) with starter archetypes, all 21 editable built-in layouts, live drag/resize/regroup controls, tap sandbox, and 1-click `mcphee-keyboard://board#...` transfer to phone
- [ ] Iterate directly with `@ernop` on custom Ernie board families (curved thumb fan, top-utility ultra-low deck, 2-row fat deck, familiar right-weighted layouts), live telemetry scoring on real touch clouds, and structured on-device trials

## Planned Phases

### Phase 4: Remote Personal-Knowledge Hub Sync
- [ ] Configure authenticated server hub endpoint in `settings.json` / Settings UI once the cross-device sync interface is finalized
- [ ] Sync `PersonalKnowledgeStore` records (`words`, `personalTypos`, `notRare`, `repeatExempt`, `ignored`, `snippets`) with versioned conflict resolution across Android, Web, and Linux PC

### Phase 5: Explicit LLM Action Toolbar (Completed 2026-12-11)
- [x] Configurable outer-prompt buttons (`{{input}}`) configured via explicit backend choice (`local` llamafile/Ollama on LAN vs explicit remote HTTPS API key in `settings.json` / Settings UI / `scripts/push-llm-settings.sh`, with visible error notices and zero silent fallbacks)
- [x] Selection / full-field preview, `Apply` / `Insert below` / `Copy` / `Retry`, and fail-closed one-tap Undo on replacement

### Phase 6: Cross-Session Rare-Word Repetition Log
- [ ] Local timestamp-only rare-word index across apps and days ("don't use *obstreperous* twice in a week") without storing typed prose

### Phase 7: Cross-Device Input, Shared Telemetry Hub, and Personalized Model Iteration
- [ ] Per-key touch offset calibration, personal typo confusion matrix, and personalized unigram/bigram priors learned from pulled `mcphee_telemetry.db` archives
- [ ] Private centralized telemetry archive and replay evaluation pipeline feeding real mined failures into `TypingEvalSuiteTest`
- [ ] Desktop input/correction companions on Linux PC (Ubuntu) and Windows laptop providing consistent McPhee prior-typo fix ergonomics, alternative-fix chips, navigation/tone tools, and unified device- and modality-tagged telemetry
- [ ] Modality-aware error models (mobile tap, mobile swipe, physical keyboard) and lightweight local contextual reranking evaluated directly against accumulated personal typing data
