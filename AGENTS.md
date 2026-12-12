# McPhee Keyboard — Project Index for Agents

Standalone Android input method (`com.fuseki.mcpheekeyboard`) combining precision-tap (with
`TapWordSuggester` spatial touch + contraction + prefix chips) and offline slide QWERTY
input, persistent SQLite clipboard history, and canonical McPhee (`personalized-spelling`)
checking executed verbatim inside an embedded QuickJS runtime.

All durable project decisions, measurements, and guides live in checked-in
Markdown files linked through this index. Global workspace rules come from
`~/proj/AGENTS.md` (symlinked to `~/proj/mybrowser/config/agent-rules/global-rules.md`).

## Long-Term Goal & Iteration Loop

This project exists to build and continually improve `@ernop`'s personal input
and correction system across every device (Android phone now, then Linux PC on
Ubuntu and Windows laptop) using a closed telemetry-and-evaluation loop: collect
structured typing/correction telemetry on device (skipping password fields and
locked Direct Boot), pull and analyze real accepts/reverts/ignores/offsets in
`eval/data/` outside git, convert real failures into automated tests, and keep
improving unrestricted multi-edit, length-changing, real-word neighbor, and
contextual algorithms per modality. See [PLAN.md](PLAN.md) for the full north
star and Phase 7 roadmap.

## Documentation Tree

- [README.md](README.md) — product overview, feature summary, and quick-start build/deploy commands.
- [PLAN.md](PLAN.md) — long-term cross-device personalization north star, completed Phases 1–3, and upcoming Phases 4–7 (hub sync, LLM actions, repetition log, and desktop/telemetry iteration).
- [docs/MCPHEE-INTEGRATION.md](docs/MCPHEE-INTEGRATION.md) — architecture decision (canonical `mcphee.js` in `quickjs-kt`, no Kotlin port), bridge contract, runtime measurements, and UI design.
- [docs/SETUP.md](docs/SETUP.md) — PC toolchain (JDK 21, Android SDK, Gradle 9.8.0 / AGP 9.4.1), Pixel 9 Pro XL ADB workflow, and debugging commands.
- [docs/EXISTING-PROJECTS.md](docs/EXISTING-PROJECTS.md) — prior-art survey comparing FlorisBoard, HeliBoard, LeanType, FUTO, and Simple Keyboard.
- [docs/LAYOUT-AND-UI-DESIGN.md](docs/LAYOUT-AND-UI-DESIGN.md) — full button/tool taxonomy, fixed 2-row + drawer bay layout architecture, and phased UI redesign plan.
- [docs/issues/README.md](docs/issues/README.md) — field-test issue pages (one page per observed keyboard issue, with code root causes and product-needs sections).

## Commands

Run from the repository root:

```bash
# Sync McPhee 3.14.3 assets verbatim from ../mcphee
./scripts/sync-mcphee.sh

# Verify asset parity, run JVM QuickJS tests, and build app-debug.apk
./scripts/build.sh

# Build, install, enable/set IME, and open the test playground on a connected device
./scripts/deploy.sh --full

# Stream structured diagnostics (no typed prose or clip content logged)
./scripts/logcat-filter.sh

# Pull local typing telemetry SQLite DB from an ADB device and summarize
./scripts/pull-telemetry.sh

# Re-run offline analysis against the latest pulled database
python3 scripts/eval-telemetry.py eval/data/latest.db
```

## Guardrails

- **Never port McPhee rules to Kotlin.** Keep `app/src/main/assets/mcphee/`
  byte-identical to `../mcphee` via `./scripts/sync-mcphee.sh`. Put only thin
  host/UI glue in `app/src/main/assets/mcphee_bridge.js` and `McPheeEngine.kt`.
- **Never auto-fix repetitions.** `echo` and `obscure` chips jump between
  occurrences and open dismissal/dictionary actions; choosing a replacement word
  stays the author's job.
- **Fail closed on text edits.** Always verify the live `ExtractedText` slice
  matches `expectedOriginal` before calling `setSelection` + `commitText`.
- **Privacy-safe logging.** Never log typed prose, field contents, or clipboard
  items to Logcat; log only structured error codes, counts, and timings.
- **No silent fallbacks or env-var config.** Keep configuration in
  `settings.json` (`settings.example.json` checked in) and surface failures
  explicitly with retry controls.
- **Keep AGP 9.x Kotlin convention.** Do not re-add `org.jetbrains.kotlin.android`
  to `app/build.gradle.kts` (AGP 9.4.1 provides built-in Kotlin support), and
  preserve `compileSdk` >= 37.2 required by `quickjs-kt-android:1.1.3`.
