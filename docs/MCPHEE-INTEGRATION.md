# McPhee on Android — Architecture and Integration Record

> **2026-12-11 Cutover to 100% Native Kotlin:** QuickJS (`quickjs-kt`), `mcphee.js`,
> `mcphee_bridge.js`, and `typo.min.js` were retired on 2026-12-11 in favor of a pure
> native Kotlin implementation (`HunspellDictionary.kt` + `McPheeEngine.kt`) over the
> bundled dictionary/frequency/bigram/origin data assets. Measured JVM speedups:
> `init` `616ms → 110ms` (5.6×), cold `analyze` `261ms → 4ms` (65×), `analyzeForIme`
> `241ms → 8ms` (30×), Hunspell `underilnes` `214ms → 6ms` (35×). See
> [LAYOUT-AND-UI-DESIGN.md](LAYOUT-AND-UI-DESIGN.md#2-engine-architecture-100-native-kotlin-completed-2026-12-11).
> The historical QuickJS integration record below is kept for context only.

Originally investigated 2026-09-01; implemented and verified 2026-12-10 in the
standalone `mcphee-keyboard` repository against **McPhee 3.14.2** (`ernop/mcphee`).

## Settled Architecture Decision: Embed QuickJS, Run Canonical `mcphee.js` Verbatim

McPhee's headless analysis API (`McPhee.create()`, `analyze()`, `pickCorrection()`,
`suggest()`, `nearestMisspellingBehind()`, `localFix()`, `capsReport()`,
`convertCaps()`, `originReport()`, and dictionary/ignore/notRare mutations) has
zero DOM requirement. Every rule stays in `~/proj/mcphee/`; this repo consumes
the built bundle verbatim via `scripts/sync-mcphee.sh`:

- **Chosen engine:** `io.github.dokar3:quickjs-kt-android:1.1.3` in the APK,
  paired with Gradle `dependencySubstitution` to
  `io.github.dokar3:quickjs-kt-jvm:1.1.3` for `*UnitTest*Classpath` so
  `./gradlew :app:testDebugUnitTest` executes the exact `mcphee.js` +
  `mcphee_bridge.js` code inside real QuickJS on Linux x86_64.
- **Rejected alternatives:**
  - *Kotlin port of McPhee rules*: rejected permanently due to rule drift.
  - *Hidden WebView inside `InputMethodService`*: rejected due to ~50+ MB memory
    overhead and page lifecycle complexity inside an eagerly killed IME process.

## Host Shims and Implementation Discoveries

1. **Top-level script binding (`(0, eval)(...)`):** `quickjs-kt` evaluates code
   with `JS_EVAL_FLAG_ASYNC`. Evaluating `typo.min.js` and `mcphee.js` via
   indirect `(0, eval)(__readAsset(...))` runs them in global scope so `Typo`
   and `McPhee` attach cleanly to `globalThis`.
2. **Do not stub `setTimeout` as a no-op:** `McPhee.create()`'s internal
   `yieldTask()` helper (`08-dock-guard.js`) checks `typeof setTimeout === "function"`
   and awaits `new Promise(resolve => setTimeout(resolve, 0))` if defined, or
   returns `Promise.resolve()` when `setTimeout` is undefined. Leaving `setTimeout`
   undefined lets `McPhee.create()` resolve cleanly without hanging.
3. **Latin-1 encoding on `en_US.aff` / `en_US.dic`:** The original vendored
   Hunspell files declare `SET ISO8859-1` and contain 127 Latin-1 accented
   entries (`abbé`, `adiós`, `blasé`). Strict UTF-8 `Files.readString()` throws
   `MalformedInputException` on them. `McPheeAssetLoader.charsetForAsset()`
   decodes `vendor/typo/en_US.aff` and `vendor/typo/en_US.dic` as `ISO-8859-1`
   and all remaining assets (`en_US_2026.*`, `en-30k.txt`, `en-bigrams.txt`,
   `en-origins.txt`, JS files) as `UTF-8`.
4. **QuickJS stack limit & thread priority:** QuickJS's default 256 KB stack is
   tight for Hunspell affix recursion and Viterbi decoding. `McPheeEngine` sets
   `maxStackSize = 4 MB`, `memoryLimit = 256 MB`, and pins one dedicated
   `Thread.NORM_PRIORITY` single-threaded executor so Android background cgroups
   do not throttle typing checks.
5. **Safe argument passing:** User text and dictionary terms pass through
   host function slots (`__arg0()`..`__arg2()`) rather than JS string
   interpolation, keeping UTF-16 character offsets identical between Kotlin
   `String` / Android `ExtractedText` and JavaScript regexes.

## Verified Timings (Measured 2026-12-10, JVM x86_64 `quickjs-kt-jvm:1.1.3`, McPhee 3.14.2)

Measured in `McPheeEngineTest` loading full `en_US` + `en_US_2026` Hunspell
dictionaries, `en-30k.txt`, `en-bigrams.txt`, and `en-origins.txt`:

| Step | Measured Time |
| --- | --- |
| `McPhee.create` (JVM x86_64, bootstrap + all dictionaries/tables) | **618 ms** |
| First `analyze()` (JVM x86_64, cold dictionary bucket build, 5 issues) | **237 ms** |
| Warm repeat `analyze()` (JVM x86_64) | **3 ms** |
| `McPhee.create` (Pixel 9 Pro XL `arm64-v8a` Android 17, verified in logcat) | **1,047 ms** |

Because `McPheeRuntimeHolder` keeps a single process-wide `McPheeEngine`
instance initialized asynchronously off the main thread, startup happens once
per IME process and warm typing checks complete in a few milliseconds.

## IME Integration Behavior

- **Whole-field access & fail-closed edits:** `KeyboardService` reads
  `InputConnection.getExtractedText()` with a 280 ms debounce (shorter 120 ms on
  space/punctuation). Before any strip fix or panel fix edits the field,
  `TextEditPlanner.planReplacement()` verifies the live text slice at
  `[start, end)` still matches `expectedOriginal`, discarding stale async offsets.
- **No auto-fix for repetitions:** `mcphee_bridge.js` groups `echo` and `obscure`
  matches by `(kind, norm)` with `bestFix = null` and `suggestions = []`. Tapping
  a repetition chip cycles selection across all occurrences in the field (`Jump`).
- **Per-app profile memory:** `PrefsStore.profileForPackage()` remembers the
  selected profile (`casual` / `standard` / `strict`) per target app package name,
  defaulting messaging apps to `casual` and prose/playground fields to `standard`.
- **Disabled fields:** Password, numeric, phone, datetime, and `TYPE_TEXT_FLAG_NO_SUGGESTIONS`
  fields skip McPhee analysis and clear the issue strip.
