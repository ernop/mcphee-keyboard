# McPhee Keyboard — Project Index for Agents

Standalone Android input method (`com.fuseki.mcpheekeyboard`) written in Kotlin UI/IME shell +
unified Rust JNI (`libmcphee_jni.so` built from `../mcphee/core` + `../mcphee/typing` + `mcphee-jni/`, zero JavaScript/QuickJS runtime), combining precision-tap
(`TapWordSuggester` backed by Rust `mcphee-typing`: one rule fitted to recorded typing, `MeantWord`, chooses the word that Space writes, `its` or `it's` by
the odds of the two words in the contraction, `ListedWords`, and the row of suggestions marks it beforehand),
offline slide QWERTY (`SwipeDecoder` backed by Rust `mcphee-typing`), persistent manual-stop buffered voice dictation (`VoiceDictationController`),
in-app `KeyboardTrainerActivity` (`DRILL` telemetry isolated from personal models), persistent SQLite clipboard
history (text + images), a 21-layout canonical catalog (`C<N> = 26 - letterKeyCount`, geometry-only `geometry_id`,
telemetry `layout_lineage`, including lower-right `C15E Arc` and `C16E Arc` grouped and placed by
`scripts/optimize-ergonomic-layout.py`), and the canonical Rust McPhee engine (`McpheeNativeBridge` + thin Kotlin
handles `SharedHunspellCache`, `HunspellDictionary`, `McPheeEngine`, `PersonalFormIndex`, `HarperGrammarBridge`,
`SpaceCleaner`, `McPheeSpec`, `PersonalTypingModel`, `TapWordSuggester`, `SwipeDecoder` running `mcphee-core` +
`mcphee-typing` with `harper-core 3.2` POS-tagged grammar over ONE shared immutable native asset bundle) synced from `../mcphee` 4.0.0.

All durable project decisions, measurements, and guides live in checked-in
Markdown files linked through this index. Global workspace rules come from
`~/proj/AGENTS.md` (symlinked to `~/proj/mybrowser/config/agent-rules/global-rules.md`),
and cross-platform McPhee architectural principles live in
`../mcphee/docs/ARCHITECTURE-PRINCIPLES.md`.

## Long-Term Goal & Iteration Loop

This project exists to build and continually improve `@ernop`'s personal input
and correction system across every device (Android phone now, then Linux PC on
Ubuntu and Windows laptop) using a closed telemetry-and-evaluation loop: collect
structured typing/correction telemetry on device (nothing typed in password, number,
no-learning or still-locked fields), pull and analyze real accepts/reverts/ignores/offsets in
`eval/data/` outside git, convert real failures into automated tests, and keep
improving unrestricted multi-edit, length-changing, real-word neighbor, and
contextual algorithms per modality. See [PLAN.md](PLAN.md) for the full north
star and Phase 7 roadmap. What comes next, and by which numbers it is judged, is kept in
the hub repo: `~/proj/mybrowser/projects/input-stats/docs/goal.md`.

## Central Hub & Documentation Tree

This repository (`~/proj/mcphee-keyboard`) is the **central hub** for all McPhee Keyboard
organization, product requirements, UI architecture, issue tracking, and telemetry analysis
(current primary focus: Android keyboard).

- [README.md](README.md) — product overview, feature summary, and quick-start build/deploy commands.
- [docs/LAYOUT-AND-UI-DESIGN.md](docs/LAYOUT-AND-UI-DESIGN.md) — **master architecture & UI plan**: JS vs Kotlin decision, tool taxonomy, 2-row vs 3-row layout, Typing Mode vs Full-Text Edit (`McPhee`) Mode, Clip drawer rules, space-agnostic touch-cloud decoder, telemetry loop, and unified Track A/B/C roadmap.
- [docs/issues/README.md](docs/issues/README.md) — field-test & telemetry issue tracker (`01`–`14`, with verified root causes and `@ernop`'s recorded product needs).
- [PLAN.md](PLAN.md) — active personal-keyboard style exploration track, long-term cross-device personalization north star, completed Phases 1–3 and 5, and upcoming Phases 4, 6, and 7.
- [docs/FREE-BOARDS.md](docs/FREE-BOARDS.md) — arbitrary-position Voronoi board file format (`BoardFile`, `BoardCells`, `BoardOnScreen`, `BoardLabels`, `BoardImportActivity`, DB v12 `boards` table) paired with the browser Layout Studio (`http://input-stats.localhost/boards`).
- [docs/MCPHEE-INTEGRATION.md](docs/MCPHEE-INTEGRATION.md) — active unified Rust `mcphee-core` JNI (`mcphee-jni/` -> `libmcphee_jni.so`) + `spec/rules.json` integration contract (`CrossPlatformParityTest`, `--data-only` sync) and archived historical records.
- [docs/KEYBOARD-VOCABULARY.md](docs/KEYBOARD-VOCABULARY.md) — tap and swipe vocabulary, typo recovery, on-device learning, and private import decisions.
- [docs/KEY-BORDERS.md](docs/KEY-BORDERS.md) — which key a press belongs to: how the keyboard learns where each letter key is pressed and puts the borders there, how it is known what a press was meant for, the four settings of Touch Adaptation, and what was measured.
- [docs/COMBINABLE-LETTERS-RESEARCH.md](docs/COMBINABLE-LETTERS-RESEARCH.md) — empirical & literature research on combinable letters, k-way superkeys across Ernest's corpus (`V+C` complementarity law, biomechanics × ambiguity sweet spot), and lower-right letter rearrangement for one-handed typing (`C15E Arc`, `C16E Arc`, `scripts/optimize-ergonomic-layout.py`; simulated, and out of sample only for groups the script picks from earlier sessions; which hand types not yet measured).
- [docs/HANDWRITING-PNG-OUTPUT.md](docs/HANDWRITING-PNG-OUTPUT.md) — local offline handwritten PNG renderer (`LocalHandwritingRenderer` + bundled SIL OFL fonts), MultiImageClient-aligned AI image provider clients (`Google Nano Banana`, `OpenAI GPT Image`, `xAI Grok`, `Ideogram`, `Recraft`, `BFL FLUX`), editable `{{input}}` outer prompts, and `commitContent` / `MediaStore` / Share delivery.
- [../mcphee/docs/ARCHITECTURE-PRINCIPLES.md](../mcphee/docs/ARCHITECTURE-PRINCIPLES.md) — shared cross-platform engineering principles (internal honesty, border quarantine, causal telemetry, Layer A/B/C separation, no fake loading placeholders, mandatory workaround call-out).
- [docs/SETUP.md](docs/SETUP.md) — PC toolchain (JDK 21, Android SDK, Gradle 9.8.0 / AGP 9.4.1), Pixel 9 Pro XL ADB workflow, and debugging commands.
- [docs/EXISTING-PROJECTS.md](docs/EXISTING-PROJECTS.md) — prior-art survey comparing FlorisBoard, HeliBoard, LeanType, FUTO, and Simple Keyboard.

## Commands

Run from the repository root:

```bash
# Test and rebuild unified native Rust McPhee + Typing + Harper JNI libs (host Linux x86_64 for JVM tests + Android arm64-v8a),
# after every change in ../mcphee/core/, ../mcphee/typing/, or mcphee-jni/; HarperLibraryTest fails while one of them is older than its source
./scripts/build-mcphee-jni.sh

# Run all JVM unit tests (unified Rust McPhee JNI + TapWordSuggester + SwipeDecoder) and build APK
./scripts/build.sh

# Build, install, enable/set IME, and open the test playground on a connected device
./scripts/deploy.sh --full

# Open a board from a file on the connected phone: the app shows it and can add it (docs/FREE-BOARDS.md)
./scripts/send-board.sh <file>

# Stream structured diagnostics (no typed prose or clip content logged)
./scripts/logcat-filter.sh

# Pull local typing telemetry from an ADB device into eval/data/latest.db (the file it replaces stays,
# under its date, only when the new snapshot lacks sessions or rows of it) and summarize, then send accepted
# words and sent-mail word counts to the phone (--copy-only to stop after the copy); a second pull waits
# until the one running has ended
./scripts/pull-telemetry.sh

# Score the decoder on every word typed on the phone lately, including words outside the dictionaries
python3 scripts/score-typed-words.py --days 3

# Replay every recorded word through the Space check with its real presses, and read its letters as the screen shows
# them until then (--since/--until: only some days; --truth: the words that were really meant; --against: word by word
# against another run's --candidates file)
python3 scripts/replay-space.py --phone-words <copy of the phone's mcphee_personal_knowledge.db>

# Count the letters from a wrong key in the same words: as recorded, and with each setting of Touch Adaptation, whose
# borders have learned only from what was typed before
python3 scripts/count-wrong-letters.py --truth <file of meant words>

# Fit the numbers by which Space chooses a word (app/src/main/assets/meant-word-rule.json) to the same words and
# print how they do on days they do not come from; before that, read docs/KEYBOARD-VOCABULARY.md on fitting again
python3 scripts/fit-meant-word.py --phone-words <the same> --truth <file of meant words> --later <day>

# Re-run offline analysis against the latest pulled Android database
python3 scripts/eval-telemetry.py eval/data/latest.db

# Backfill personal dictionary + Contacts names privately from local corpora (dry-run default)
python3 scripts/backfill-personal-dict.py --gmail-sent-max 60 [--apply --sync-contacts]

# Analyze PC full-typing telemetry side-by-side with Android (from hub repo mybrowser)
python3 ../mybrowser/utilities/pc-typing-telemetry/eval_pc_telemetry.py

# Render real on-device layout PNGs (leaves the keyboard on the phone and its data as they are)
./scripts/capture-layout-screenshots.sh [output_dir]
```

## Guardrails

- **Android's test task runs on emulators only, and the build sees to it.** `connectedDebugAndroidTest`, which
  `connectedCheck` runs too, can uninstall the app when it is done, and with it the recordings, learned words, clips and
  settings. Before it installs anything, `app/build.gradle.kts` asks adb about every device the task would use (those
  named by its `--serial` or by `ANDROID_SERIAL`, else all) and fails unless each says of itself that it is an emulator
  (`ro.boot.qemu`). A phone that connects in the moment after that is why `gradle.properties` also has such a run leave
  the app installed. With a phone connected beside the emulator, `ANDROID_SERIAL=<emulator>` makes the task use the
  emulator alone. A test on the phone goes without that task: `./gradlew assembleDebugAndroidTest`, install ONLY
  `app-debug-androidTest.apk`, run `adb shell am instrument`, and uninstall ONLY `com.fuseki.mcpheekeyboard.test` (see
  `./scripts/capture-layout-screenshots.sh`).

- **No single-example mini-hacks; analyze across the full sample space.** Never
  propose or ship quick ad-hoc threshold tweaks, hardcoded word patches, or
  special-case blockers based on one anecdote. Before changing gesture
  detection, hit-testing, swipe-vs-tap rules, autocorrect, or UI behavior,
  evaluate the candidate change against the entire collected telemetry corpus
  (`eval/data/`) across all typing modes and contexts (measuring both the
  failures it fixes and the valid behaviors it could regress), present the
  full-sample trade-offs, and back any accepted change with unit tests covering
  both sides.
- **Unified Rust `mcphee-core` JNI + thin Kotlin handles (no JS/QuickJS runtime or duplicated Kotlin analyzer).** Keep
  all linguistic logic (Hunspell parsing/lookup, Viterbi phrase decoding, region/context fixing, repetition detection,
  caps/origins/thesaurus analysis, personal-style conformance, and `harper-core` grammar) in the single canonical
  Rust crate (`../mcphee/core`, shared with Web WASM) exposed via `mcphee-jni/` (`libmcphee_jni.so` -> `McpheeNativeBridge.kt`),
  with thin Kotlin wrappers (`HunspellDictionary.kt`, `McPheeEngine.kt`, `PersonalFormIndex.kt`, `HarperGrammarBridge.kt`)
  and Android-specific tap/swipe/voice code (`TapWordSuggester.kt`, `SwipeDecoder.kt`, `PersonalKnowledgeStore.kt`) over
  the bundled spec (`app/src/main/assets/mcphee/spec/`) and vendor assets (`app/src/main/assets/mcphee/vendor/`),
  synced from `../mcphee` via `./scripts/sync-mcphee.sh` (`--data-only`) and verified by `CrossPlatformParityTest` and
  `HarperLibraryTest`.
- **Internal honesty and border quarantine.** Never misclassify one concept onto another internal
  pipeline (such as stuffing synthetic image labels into clip `content`, piggybacking origin tags
  into error issues, or passing `viterbi = true` on non-Viterbi fixes). Quarantine external host
  app quirks (such as Gmail/WebView ghost placeholders) strictly inside `InputBufferBorder` and
  `ClipboardRepository`.
- **Call out workarounds immediately.** Whenever reading code containing a hack, lie, or arbitrary
  workaround, point it out directly and propose the natural structural fix instead of building on
  top of it.
- **No fake loading placeholders.** Never use blurred, pulsing, or skeleton placeholder shapes for
  unloaded content in any UI panel or strip.
- **Causal telemetry, schema/geometry parity, and decoupled personal knowledge.** Every
  correction, revert, undo, and UI click carries a causal `operation_id` (and `target_operation_id`
  on reverts/undos), monotonic `event_mono_ms`, and the `outcome` the field showed after the edit:
  `applied`, `no_op`, `editor_rejected`, `unverified`, or `aborted*` when nothing was sent. An edit
  goes through `replaceAroundCaretVerified` or `replacePlannedVerified`, and a dictation through
  `commitVoiceDictation`, which read the field back; an editor's `true` proves nothing. The row of the
  key or tapped suggestion that ended a word says how the rule decided (`rule_json`, a `RuleVerdict`), so that
  `scripts/replay-space.py` can hold the replay against it. The rows name the letters touched, not those that the
  screen showed for them ([docs/KEYBOARD-VOCABULARY.md](docs/KEYBOARD-VOCABULARY.md), "Which letters stand on
  the screen while a word is typed"): the key of a press, and the word at a Space, a mark or Enter. A correction row
  stands wherever the word written differs from that, `applied` also when it stood there already. The row of a letter
  tap says which letter it was meant for (`meant_letter`), from which the key borders are learned: a new way to change
  text in the field tells `FieldTyping`, which passes it on to `MeantLetters`. Whenever
  adding/editing a `QwertyDesign`, regenerate
  `eval/layout-geometry.json` (`LayoutGeometryParityTest` enforces Kotlin↔Python parity). A change
  to the telemetry tables gets a new version and step in `TelemetrySchema.kt` and its exported
  `eval/telemetry-schema/v<n>.json`; `scripts/test_telemetry_schema.py` runs every upgrade in real
  SQLite. Keep durable user knowledge (`PersonalKnowledgeStore`) strictly separate from diagnostic telemetry
  (`TelemetryStore`), and pull device DBs exclusively via `./scripts/pull-telemetry.sh` (atomic
  on-device snapshot + `PRAGMA integrity_check`).
- **Never auto-fix repetitions.** `echo` and `obscure` chips jump between
  occurrences and open dismissal/dictionary actions; choosing a replacement word
  stays the author's job.
- **Fail closed on text edits.** Always verify the live `ExtractedText` slice
  matches `expectedOriginal` before calling `setSelection` + `commitText`.
- **A typed letter is read before it is written.** `KeyboardService.writeLetter` is the one place where a letter,
  tapped or picked from a popup, gets into a word. It writes once, the text grows by one character, and it neither
  waits for the app nor reads the field. Letters that stand there already change with it only while every caret that
  the letters before must have led to was reported. `TypingShadow` and `TapStreamBuffer` hold the letters on the
  screen, and `TapStreamBuffer.Entry.key` the letter touched. What is verified, replaced, checked or given back goes
  by the first; what is recorded goes by the second (`FieldTyping.touched`). The key borders learn from the letter
  that a press was meant for, which `MeantLetters` works out once the word has ended.
- **One decision about field content.** `FieldPolicy.contentWithheld` alone decides whether a
  field's text may be stored, learned from, sent to an AI provider or handed to the speech recognizer
  (withheld: password; number, phone and date-time; no-learning; locked; plus any field while it shows a
  private clip, a private snippet or words dictated in such a field, whoever put them there and also when
  it is entered again: `PrivateTexts`). Every new path that takes text out of a field asks
  `isContentWithheld()` first, and one that stores what it read calls `noticePrivateText` before that
  (`ContentWithheldTest`).
- **Cloud voice dictation (Gemini Transcribe Live) and vocabulary policy (Ernest, 2026-12-29).** Dictation uses
  Gemini Transcribe Live with Ernest's configured Gemini API key (`settings.json`). Sending non-withheld
  personal dictionary words (saved custom words, learned words, mended dictation corrections) and
  non-withheld surrounding field text as `customVocabulary` (capped at Gemini's 1,000-term limit) is
  explicitly authorized. Address-book contact names remain excluded from cloud `customVocabulary` unless
  Ernest explicitly authorizes them. Withheld fields (`isContentWithheld()`) never send audio or text, and
  `VoiceRequestTest` holds the Gemini Live wire schema against the live protocol.
- **Every edit goes through `currentInputConnection`.** It (`MeteredInputConnection`) ticks the edit
  clock, so a field read that an edit overtook is not applied, and it counts what the keyboard sends,
  which is how `EnteredText` tells the user's text from text the app put into the field. An edit that
  reaches the app another way is recorded as the app's.
- **Work that stores something says when it could not.** The keyboard, its screens and their databases share
  one process, so an exception from a write in a scope of its own would end the keyboard. Such work runs in
  the service's scope or a screen's `storingScope()`, where a refused write ends that work alone and shows
  `Not done: storage is full` (`StorageProblem.kt`). "Saved" is said only after the write.
- **A new store gets a place in the daily copy.** The words, saved phrases and settings on the phone are copied to
  the PC every day by the hub repo (`projects/input-stats/src/input_stats/phone_data.py`), which names each file that it
  takes, and in the clips' database each table. Whoever adds a file, or a table there, that the user would miss names it
  in that program too. The clips themselves stay out.
- **Privacy-safe logging.** Never log typed prose, field contents, private snippets, or clipboard
  items to Logcat; log only structured error codes, counts, and timings.
- **No silent fallbacks or env-var config.** Keep configuration in
  `settings.json` (`settings.example.json` checked in) and surface failures
  explicitly with retry controls.
- **Keep AGP 9.x Kotlin convention.** Do not re-add `org.jetbrains.kotlin.android`
  to `app/build.gradle.kts` (AGP 9.4.1 provides built-in Kotlin support).
