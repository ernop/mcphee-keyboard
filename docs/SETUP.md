# McPhee Keyboard Development Setup

Build, test, and device deployment runbook for PC and Pixel 9 Pro XL.

## Toolchain

- **JDK:** JDK 21 at `~/.local/opt/jdk-21.0.12.1+1` (AGP `9.4.1`, Gradle `9.8.0`).
- **Android SDK:** `~/Android/Sdk` with `platforms;android-37.2` (required by
  `quickjs-kt-android:1.1.3` `compileSdk`), `build-tools`, and `platform-tools`
  (`adb`). `targetSdk = 36`, `minSdk = 28`.
- **`local.properties`** (gitignored):
  ```properties
  sdk.dir=/path/to/Android/Sdk
  ```

## Syncing McPhee Assets

Whenever `../mcphee` updates, sync verbatim assets before building:

```bash
./scripts/sync-mcphee.sh
./scripts/sync-mcphee.sh --check
```

## Build and Unit Tests

`./scripts/build.sh` verifies McPhee asset parity (if `../mcphee` exists), runs
all JVM unit tests (including `McPheeEngineTest` executing real `mcphee.js`
inside `quickjs-kt-jvm`), and produces `app/build/outputs/apk/debug/app-debug.apk`:

```bash
./scripts/build.sh
```

### Trying dictation in an emulator

The real recognizers of an emulator hear nothing without their language files, which they load from Google. A
made-up `RecognitionService` can answer in the place of the phone's own one, for a minute each time:

```bash
adb -s <emulator> shell service call speech_recognition 2 i32 1 s16 <package> s16 <full name of the service class>
```

Its app needs the permission `RECORD_AUDIO` and a `<queries>` entry for the keyboard. Whether a real recognizer reads
the request as it was meant shows in the log even without language files: under the tag `Bundle`, Android writes down
each value that an app reads as another type than it was sent.

## Deploy to Pixel 9 Pro XL

Connect the phone via USB (or wireless ADB) and verify `adb devices` lists it,
then run:

```bash
./scripts/deploy.sh --full
```

All scripts take the phone on the cable, else the only one connected
(`scripts/which_phone.py`). A phone on the cable and on Wi-Fi at once is two devices
to `adb`, so a plain `adb` command like those below fails with "more than one
device/emulator"; `adb -d` is the cable. The scripts take the cable then, or the
phone's Wi-Fi when it has not allowed this PC on the cable. `ANDROID_SERIAL=<name>`
before a script chooses another device, as does `--device <name>` where a script has it.

`--full` builds, installs (`adb install -r`), enables and selects
`com.fuseki.mcpheekeyboard/.KeyboardService`, disables Android's system spell
checker (`spell_checker_enabled 0` so Gboard and Android's `"Add to dictionary"`
popup do not interfere), and opens `SettingsActivity` with the interactive
McPhee Test Playground.

To enable or switch keyboards manually over ADB:

```bash
adb shell ime enable com.fuseki.mcpheekeyboard/.KeyboardService
adb shell ime set com.fuseki.mcpheekeyboard/.KeyboardService
```

To disable Android's system spell checker manually over ADB (recommended —
prevents Gboard's spell checker and Android's system `"Add to dictionary"` popup
from competing with McPhee's own dictionary and strip):

```bash
adb shell settings put secure spell_checker_enabled 0
adb shell dumpsys textservices | tail -n 10
```

To hide Android's bottom-right single-tap keyboard switcher button (which appears
whenever more than one IME is enabled), disable Gboard so McPhee Keyboard is the
sole enabled keyboard (or re-enable Gboard if needed later):

```bash
# Disable Gboard (hides the system IME switcher button)
adb shell ime disable com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME

# Re-enable Gboard if ever needed
adb shell ime enable com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME
```

## Viewing Logs

```bash
./scripts/logcat-filter.sh
```

Logs record only structured diagnostic codes, counts, and timings — never typed
text or clipboard contents.

## Pulling & Evaluating Typing Telemetry

McPhee Keyboard records local-only tap coordinates, swipe trajectories, offered
suggestions, accepts, reverts, undos, and session outcomes in `mcphee_telemetry.db`
(never the content of password, number, no-learning or still-locked fields; pulled files are
gitignored under `eval/data/`):

```bash
# Replaces eval/data/latest.db. The file it replaces stays, as latest-<date it was pulled>.db, only when
# the new snapshot lacks sessions or rows of it (the app's data was reset). Pulls run one at a time: a
# second one, such as the hourly copy, waits until the one running has ended
./scripts/pull-telemetry.sh
python3 scripts/eval-telemetry.py eval/data/latest.db --export-cases eval/data/cases.json

# message_revisions rows hold only what changed; this gives whole texts back to scripts and,
# as a command, checks that every row still does (counts only)
python3 scripts/message_revisions.py eval/data/latest.db
```

`typing_sessions.final_text` is what the field showed last, including a draft that was there before.
`entered_text` holds only what was entered through the keyboard in that session, and
`entered_text_basis` is `measured`, or names the reason why it cannot be told and `entered_text` is NULL.
`draft_commits` has a row per message: sent with Enter (`enter_send`), taken out of the field by the app
(`app_cleared`, its own Send button), or still there at the end (`session_close_unsent`).
The personal model does not read `entered_text`. In sessions of every schema it learns the words of the
stored texts that the keyboard wrote, told from the recorded keys and corrections
([KEYBOARD-VOCABULARY.md](KEYBOARD-VOCABULARY.md), queries in `LearningQueries.kt`). `voice_dictations`
has a row per dictation with its times and counts, and no words. The words stand in `after_word` of the
`voice_commit` with the same `operation_id`, and `word_certainty` has a digit for each of them: 1 (least sure) to 5 as the
recognizer said, 0 where it said nothing. A cancelled dictation that was shown again and inserted has such a commit too, so
that one, and not `outcome`, tells whether a dictation got into a field. `boards` has the file of every
[board without rows](FREE-BOARDS.md#what-is-recorded) that was typed on.
`rule_json` in `key_events` and `correction_events`, on the row that ended a word, says how the rule decided about that
word and how sure it was ([its fields](KEYBOARD-VOCABULARY.md#how-the-word-is-chosen)). `replay-space.py` compares it
with what the rule makes of the same typing on the computer.

A failed write never disturbs typing. While writes fail, the keyboard's strip and Settings say so,
with the reason; once writing works again, a `ui_events` row (`recording` / `gap`) holds since when and
how many writes were lost, so a hole in the data is not mistaken for a pause in typing. A database that
SQLite finds damaged is not deleted: it stays next to the new one as
`databases/mcphee_telemetry.damaged-<ms>.db`, with its `-wal` file, and Settings lists it. The databases of
saved words, clips and Writer's archive are kept in the same way.
