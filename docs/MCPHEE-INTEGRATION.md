# McPhee on Android — Architecture and Integration Record

## Active Architecture (Unified Rust `mcphee-core` + `mcphee-typing` JNI, 2026-12-28)

Android runs **both** canonical Rust engines — `../mcphee/core` (linguistic checking, spacing cleaner, `spec` rules/vocabulary, `harper-core 3.2` grammar) and `../mcphee/typing` (tap suggester, swipe decoder, meant-word Bayesian scoring, live reading, personal typing model, lexicon/bigram indexing) — packaged into one JNI library (`mcphee-jni/` -> `libmcphee_jni.so`), with zero duplicated linguistic or typing algorithms in Kotlin:

- **Single shared immutable native asset bundle (`SharedAssets`):** `SharedHunspellCache` parses `en_US_2026` Hunspell, `en-30k.txt`, `en-bigrams.txt`, `ListedWords`, and `common-names-en.txt` ONCE in Rust and attaches the same `Arc` tables to `McPheeEngine`, `SwipeDecoder`, and `TapWordSuggester`.
- **Single native library (`mcphee-jni/` -> `libmcphee_jni.so`):** Exposes `McpheeNativeBridge` (with API-28-compatible `NativeHandleReaper`) for `McPheeEngine`, `HunspellDictionary`, `PersonalFormIndex`, `HarperGrammarBridge`, `SpaceCleaner`, `McPheeSpec`, `PersonalTypingModel`, `TapWordSuggester`, `SwipeDecoder`, and `SwipeTextHelper`.
- **Source-freshness gate (`HarperLibraryTest`):** `mcphee-jni/build.rs` embeds a SHA-256 digest over `mcphee-jni/` + `../mcphee/core/` + `../mcphee/typing/` + `../mcphee/spec/`; `HarperLibraryTest` verifies both host Linux `x86_64` and Android `arm64-v8a` `.so` artifacts match the checked-in sources (`./scripts/build-mcphee-jni.sh`).
- **Thin Kotlin handles:** The Kotlin layer retains only Android IME / View / SQLite / Preferences / Audio / Clipboard / Compose UI and thin JNI wrappers (`TapWordSuggester.kt`, `SwipeDecoder.kt`, `PersonalTypingModel.kt`, `McPheeEngine.kt`, `McPheeSpec.kt`, `SpaceCleaner.kt`, `SwipeTextHelper.kt`, `LexiconConstants.kt`, `HunspellDictionary.kt`, `PersonalFormIndex.kt`). 16 obsolete algorithmic Kotlin files (`MeantWord`, `LiveReading`, `PressReading`, `TouchChances`, `NearestWords`, `GeneralWords`, `WordOdds`, `BeginningOdds`, `WordsByBeginning`, `WordsByLetters`, `LetterOrder`, `TypedLetters`, `UserOverlay`, `WordAlignment`, `ListedWords`, `SwipeBigramTable`) were deleted after porting their logic and fuzz/unit tests to `../mcphee/typing`.
- **Canonical data sync:** `app/src/main/assets/mcphee/` is synced verbatim from `../mcphee` via `./scripts/sync-mcphee.sh` (`--data-only`) and verified identically on Web (WASM/Node) and Android (JNI/JVM) by `CrossPlatformParityTest` and `PersonalStyleConformanceTest`. `mcphee-typing` also compiles cleanly to `wasm32-unknown-unknown` for future PC/browser reuse.

---

## Superseded Intermediate Architecture (Native Kotlin + Separate `harper-jni`, 2026-12-11 – 2026-12-27)

QuickJS (`quickjs-kt`), `mcphee.js`, `mcphee_bridge.js`, and `typo.min.js` were
retired on 2026-12-11 in favor of a native Kotlin engine + separate `libharper_jni.so`,
which was unified into `../mcphee/core` + `libmcphee_jni.so` on 2026-12-27 to eliminate
the 3,600+ line Kotlin/JS duplication.

- **Measured native Kotlin vs QuickJS baseline:** `init` `616ms -> 110ms` (5.6x),
  cold `analyze` `261ms -> 4ms` (65x), `analyzeForIme` `241ms -> 8ms` (30x),
  long Hunspell typo `underilnes -> underlines` `214ms -> 6ms` (35x).

---

## Archived Historical Record: 2026-12-10 QuickJS Prototype (Retired)

> The section below is retained only as historical context for why QuickJS was
> originally prototyped and later replaced by native Kotlin + `spec/rules.json`.

Originally investigated 2026-09-01; implemented and verified 2026-12-10 in the
standalone `mcphee-keyboard` repository against **McPhee 3.14.2** (`ernop/mcphee`).

### Historical Prototype Decision (Superseded): Embed QuickJS, Run Canonical `mcphee.js` Verbatim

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
