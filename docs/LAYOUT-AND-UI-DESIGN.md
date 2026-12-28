# McPhee Keyboard — Central Architecture, Layout & Redesign Plan

Status: **v2 Unified Plan (2026-12-11)** — incorporates `@ernop`'s design feedback, real
9,736-keystroke Pixel 9 Pro XL telemetry findings, and [Field-Test Issues `01`–`14`](issues/README.md).
This repository (`~/proj/mcphee-keyboard`) is the **central hub** for all keyboard
organization, product design, issue tracking, telemetry evaluation, and implementation work
(Android keyboard primary focus for now).

---

## 1. Core Principles (Settled)

1. **Zero 2-step "toolbox → tool" menus:** Never bury frequent actions behind an intermediate
   `Edit ▾` or `Tools ▾` expander. Frequent tools must be **1-tap direct** or **0-tap gestures**;
   full-block review/history lives in an explicit, 1-tap top-level mode/drawer (`McPhee Mode`,
   `Clip Drawer`, `Nav Pad`) that swaps in-place over the keys while leaving the host app visible.
2. **Zero horizontal jumping:** Every always-visible button sits at a permanent X coordinate.
   Contextual buttons never prepend left of static buttons ([Issue 06](issues/06-bottom-row-nav-crowding-and-top-bar-jump.md),
   [Issue 11](issues/11-midword-tap-kills-suggestions-and-analysis.md)).
3. **Absolute, deterministic behavior (no "only if fresh" mental tracking):** Never hide or
   surface clips/tools based on opaque recency timers. Rules must be 100% predictable by cursor
   state and field context.
4. **Built for heavy real-world garble (Space is NOT sacred):** Telemetry shows a **35.3%
   backspace-to-tap ratio** (2,174 backspaces / 6,160 taps) and chronic `v`/`b`/`n` ↔ Spacebar
   collisions. The decoder must treat Space as a noisy 27th key and score continuous 2D touch
   distances with correlated hand-drift tolerance — no rigid edit-2 or exact-split cliffs
   ([Issues 01, 04, 09, 14](issues/README.md)).
5. **Strict anti-garbage suggestion rule:** Never promote an unresolved/unverified new typo
   into autocomplete or context-boosted suggestions ([Issue 02](issues/02-context-cache-pollutes-suggestions.md)).
6. **Taller, thumb-friendly keys & willingness to break mainstream QWERTY habits:** Restore
   `key_height` from `44dp` back to `52–54dp` (bottom row `56dp`) and use aggressive ergonomics
   mainstream keyboards avoid (Spacebar drift-lock + trackpad, invisible per-key touch-center
   calibration, wider Spacebar, turning off Android's OS `Add to dictionary` popup).

---

## 2. Engine Architecture: Unified Rust `mcphee-core` JNI + Kotlin Modality Shell (Unified 2026-12-27)

QuickJS (`quickjs-kt-android`, `quickjs-kt-jvm`, `mcphee.js`, `mcphee_bridge.js`, `typo.min.js`)
was retired on 2026-12-11, and the duplicated Kotlin linguistic re-implementation (`McPheeEngine.kt`,
`HunspellDictionary.kt`, `McPheeThesaurus.kt`, `PersonalFormIndex.kt` matching) plus separate
`libharper_jni.so` were unified on 2026-12-27 into **one canonical Rust crate** (`../mcphee/core`
with `features = ["harper"]`) compiled into `libmcphee_jni.so` (via `McpheeNativeBridge.kt`) while
keeping Android-specific tap/swipe/voice decoding (`TapWordSuggester.kt`, `SwipeDecoder.kt`,
`VoiceDictationController.kt`) in native Kotlin:

- **Init:** `616ms` → **`110ms`** (5.6× faster; parallel asset loading on `Dispatchers.Default`).
- **Full-block `analyze` cold:** `261ms` → **`4ms`** (65× faster); cached **`0ms`**.
- **Single-pass `analyzeForIme` cold:** `241ms` → **`8ms`** (30× faster); cached **`0ms`**.
- **Long Hunspell typo (`underilnes` → `underlines`):** `214ms` → **`6ms`** (35× faster).
- **Contextual/split checks (`walke`, `beauti ful`, `cuta ll`):** `22–46ms` → **`1–2ms`** (23× faster).
- **Cross-platform rule parity:** Shared linguistic tables and Viterbi scoring constants live in
  `spec/rules.json` (synced via `./scripts/sync-mcphee.sh --data-only`) and are verified
  identically on Web (Node) and Android (JVM) by `CrossPlatformParityTest`.

*(Why Kotlin for tap/spell/Viterbi + Rust JNI only for whole-sentence Harper grammar? ART AOT
compiles Kotlin directly to ARM64 machine code with 0.3ms tap queries, avoiding per-keystroke
JNI marshaling while leveraging `harper-core`'s compiled Rust POS tagger on debounced sentence
passes.)*

---

## 3. Complete Tool Taxonomy & Clipboard Rules

### Current editing row

A fixed 40 dp row spans the keyboard above the optional tools and suggestions.
**Copy All · All · Copy · Paste · Cut · Undo · Clear** keep their positions, even when disabled.
The tools strip contains McPhee, Writer, AI, Clip, Mic and Nav (where needed), plus contextual cursor controls.
The earlier layouts and restart behavior in the roadmap below are historical.

Copy All and Clear require matching whole-field reads or a verified host selection.
Reads alone count only when the selection ends at the text's end, so the check past the end
asks for one character; a host that caps long reads could otherwise return the same prefix twice.
Otherwise the keyboard uses Select All, and Copy All then puts the earlier selection back.
The same rule applies to the exact Undo offered when reverting a correction leaves unexpected
text: it exists only when no text follows the cursor, because a revert cannot run Select All.
Cut rechecks a nonempty range after clipboard readback and removes only that range.
Clear has no clipboard access. Its in-memory Undo is captured before deleting, so it also covers
a deletion the editor cannot confirm, and it restores only once the field reads back blank. A last
newline or the app's placeholder counts as blank, also after the cursor. An Undo that cannot read the
field changes nothing and keeps the record. Clear's Undo has no time limit. It ends once the
app has taken something typed, pasted or put in by a chip, a swipe or dictation, or an Enter, when a read
shows text or a selection in the field again, or when another field starts. Backspace, cursor moves, a
hidden keyboard, an Undo or a write the app refuses, a return from Writer that the field does not show, and
a restart of input in the same field leave it (`EditSession`).
Android reports a move between fields of one web page as a restart, so only their input types tell those
fields apart.
Private sessions have no Undo or editing telemetry. Their explicit copies use Android's
sensitive flag and skip history. Password fields disable the editing row.

| Category | Home | Key Rules |
|---|---|---|
| **Active-word completion & garble decoding** | Live Typing Strip (always above keys) | Works mid-word too ([Issue 11](issues/11-midword-tap-kills-suggestions-and-analysis.md)); never promotes unresolved typos; bigram next-word chips when between words. |
| **Word power tools** (`✕w`, `←✕`, `✕→`, `→|`, `Undo`, `Del`) | Fixed 1-tap `✕w` in Typing Mode + `⌫` swipe-left gesture + full row in `Nav` & `McPhee Mode` | `✕w` never shifts neighbors; `Undo` reverts last edit/fix/clear/LLM rewrite. |
| **Nav keys** (arrows, word jumps, Home/End, Select, Error jump) | Spacebar horizontal trackpad (0-tap!) + 1-tap `Nav` drawer | Drops duplicate `All/Copy/Cut`; adds `◀ Err` / `Err ▶` issue jumping ([Issue 07](issues/07-nav-duplicate-conflicting-clipboard-keys.md)). |
| **Paste & Full Clipboard History** | 1-tap `Paste` (current clip) + 1-tap `Clip` drawer (keeps **ALL** clips forever) | **Deterministic:** never time-gated ("only if fresh"). Smart preview shortening & hygiene (below). Never suggest unsuitable clips (e.g., never URL mid-word or in prose). |
| **Full-Block Review & Editing (`McPhee Mode`)** | 1-tap `[McPhee ! N]` enters dedicated Full-Text Edit Mode in-place | Start-to-finish issues, subtle `echo`/`obscure` repetitions, `Fix All`, `Fix Spaces`, `Caps`, `Origins`, `Dict`, `casual/normal/formal`, plus issue navigation and the shared editing row. |
| **Weird-Space Cleanup** | Live (decoder) + 1-tap `Fix Spaces` in `McPhee Mode` | Live: missing spaces (`oiecebof`, `Ibjustvjee`), split words (`beauti ful`), double spaces, space before punctuation. Full-block: repeated spaces, NBSP/tabs from pastes, stray pre-punctuation spaces, missing post-punctuation spaces, trailing spaces. |
| **Personal Dictionary** | 1-tap inline `+Dict` chip + `Dict` tab in `McPhee Mode` | Confirmed working end-to-end (`McPheeEngine` + `TapWordSuggester` + `SwipeDecoder`). Disable/avoid Android's OS `Add to dictionary` popup (`McPheeSpellCheckerService`). |
| **Future: Personal Phrases** | `Phrases` tab inside `Clip` drawer + explicit shortcut chip in Live Strip | Same 1-tap insert muscle memory as past clips; explicit tap only (no silent expansion). |
| **Future: LLM Writing Tools** | Dedicated `AI` tab/launcher (visible once backend configured) | `Selection` vs `Full block` scope, configurable outer-prompt buttons, preview + 1-tap `Undo`, explicit error notices. |

### Current Shift and automatic capitals

- **A tap** turns the capital of the next letter on, or an automatic one off. A second tap within 350 ms locks
  the capitals, whatever the first one did, and the next tap ends the lock.
- **Held** while another finger types, Shift makes every letter a capital until it is let go. A letter that
  lands before Shift is let go and lifts after it follows the tap.
- **Automatic capitals** follow what the field asks for at the cursor, wherever the cursor is and also when
  selected text is typed over. A field that asks for capitals throughout has them locked, for typed and swiped
  words. One tap types small letters for the word at hand.
- What the user set by hand stays until a letter is typed or the cursor moves, and a lock set by hand until
  the next tap or another field (`ShiftStateMachine`).

### Current letters while typing

The letters on the screen can follow the word: after each press the string is shown that the presses most likely mean,
so letters that stand there already can change ([which letters stand on the
screen](KEYBOARD-VOCABULARY.md#which-letters-stand-on-the-screen-while-a-word-is-typed)). They do so on layouts with
several letters on a key, and stand as touched on the others, until the setting **Letters while typing** says otherwise.
It has a row for each of the two kinds in Settings, `Follow the word` or `As touched`, and in the layout bar the pill
`Follow the word` for the kind of the layout in use. A word being typed stays as it stands when the setting is switched.

### Current suggestion row

While a word is typed, the words it could be stand under the right thumb, the best one at the far right. They follow
each letter at once. Where they do not all fit, they stand closer to the edges of their chips (8 dp instead of 12), and
if that is not enough, the row scrolls sideways.

- **Filled with the blue of the Enter key** is the word that Space or a mark will write in place of the one on the
  screen. An open tool has the same look: it is what is in effect. Where Space leaves the word on the screen, no word is
  filled or bold.
- **The letters touched** have a chip whenever the screen shows others, and a tap writes them (`WordRow`). With one
  letter on each key they are what was typed: they stand at the far right, or beside the filled word. On keys with
  several letters they mostly spell nothing, but names and abbreviations are typed that way. So they are always there
  and cost no word its place: they stand at the left end of what can be seen without scrolling. Where no word fits the
  keys pressed, they stand beside the filled word, together with `+` to save them as a word and `↑` to write them with a
  capital.
- `+` and `↑` for the word on the screen are there when no list has it, with several letters on a key at the left end.
- Enter writes the filled word too, except in address, e-mail and private fields, unless the letters on the screen only
  name keys. There it leaves the word as it stands (`WordEnd.Enter`).
- A word with no letter typed here is left as it stands by every key, so none is filled for it. A tap still changes it.
- **`↶` with the word that stood there**, on a plain chip left of the next words, is there when Space or a mark has just
  written another one, until the next key. A tap puts it back and leaves the Space or mark. The filled chip alone often
  comes too late to stop Space, which follows the last letter within a fraction of a second. How else a change is taken
  back, and for how long the word then stays, is told in the same place as how the word is chosen (below).
- Chips stand whole. What does not fit the row begins further left and is reached by scrolling.
- **Light blue** chips offer something else than another word for these letters: a shorthand or phrase to write out, two
  words to join, the other readings of a swipe, a draft to insert.
- How the word is chosen, and why the row and Space cannot differ, is described in
  [KEYBOARD-VOCABULARY.md](KEYBOARD-VOCABULARY.md#how-the-word-is-chosen).

### Current notices and offers

- **What is offered for the last word** ends with the next other change of the field, a move to another word
  or a hidden keyboard: the other readings of a swipe, `Keep` and `Prefer` after a correction taken back, and
  Backspace's way back to what stood there before a correction.
- **Next words** wait until the field shows the word before them. After an edit the app refused, the row goes
  back to the word that is still there (`offerNextWords`).
- **Notices** stand whole to the left of the chips, on up to two lines, for 2.5 seconds, and the chips scroll
  in the room beside them. An answer to what was just done shows at once. A report nobody asked for (recording
  stopped, saved words unreadable, a layout retired) waits until the place is free, and comes again when it was
  cut short (`NoticeLine`). They stand on the voice deck while it is open, and are toasts when there is no row.
- **A draft from Writer** that is not in its field yet keeps its `Apply Writer` chip also while a word is at the
  cursor. A notice tells when a draft did not get into the field by itself.

### Current deleting, held keys and pads

- **Backspace and Del** take one sign, a composed emoji whole: a skin color, a flag, a heart, a keycap, a family.
  An accent goes before its letter (`Deletion`). Right after a correction or a tapped suggestion Backspace brings
  back what stood on the screen before it, and right after a swipe it takes the word. Where the correction left the
  word that stood there, it takes one sign as usual.
- **The word delete** (`✕w`, or a swipe left from Backspace) takes the selection or the word at the cursor. Where
  no word touches the cursor it takes the last word with the spaces and marks behind it, the last emoji, or at
  the beginning of a line the line break.
- **A held key** opens on the character it stands for, wherever its popup has to be to fit the screen, and
  follows the finger as soon as that slides. A mark picked there ends the word before it exactly as a tapped one.
- **The phone-number pad** has the frame of the number pad, with Backspace and Enter in the same places, and the
  signs `+ - * #`.

### Current dictation deck

Dictation listens until Insert, Pause or Cancel. Its deck takes the place of the tools strip and the
suggestion row, and shows notices and errors on its status line.

- **The recognizer** is the phone's own, which works without the internet. On a phone without one, dictation says
  so and opens no other.
- **The user's words** go to the recognizer each time it opens, so that it can tell them from similar ones. In
  this order (`DictationWordPicker`): unusual words of the dictation so far and of the field's text, those nearest
  to the cursor first; words that the user put in the place of dictated ones, the newest first; saved words; learned
  words and those the user typed in three texts, the most used first. Common words stay out, also those that are a name as well.
  Contacts' names are not on the list; the recognizer is asked to look them up itself. The text of a password,
  number or no-learning field gives none. A recognizer whose app has permission to use the internet gets no list,
  and Android is asked about that each time.
- **Words put in for dictated ones** are read from the recording (`PersonalTypingModel.mendedWords`): what stands
  between two dictated words where others are gone, whether typed, picked or made by changing letters. The model is
  built again as soon as such a text is recorded, so the next dictation knows them.
- **Learning:** dictated words teach the keyboard like typed ones, except unconfirmed ones, which may be misheard. The
  `voice_commit` row in the recording says which these were (`words_in_doubt`).
- **What it knows about each word:** from Android 14 on the recognizer is asked how sure it is of each word, from 1
  to 5, and when the word began. A finished piece can also say which stretches of it could be read another way
  (`HeardSpeech.kt`). The deck shows none of this. What the recognizer does not say is unknown, which is neither
  sure nor unsure.
- **Pauses** end nothing. The recognizer is asked for one session of five minutes, the longest it accepts, and
  gives the text in segments, one for each stretch between two pauses (`dictationRequest`). After that it ends at
  the next silence, and another session begins. A recognizer that ignores the request ends one at every pause.
- **Status:** `Listening` in red means that the microphone is open. While it is closed, at the start and between
  two sessions, the line says `Starting…`: what is said then is not heard.
- **Undo** takes back one piece with each tap, the words still being recognized before the finished ones. For
  these the recognizer begins anew, because it would send them all the same.
- **Set aside:** a key, a slide, a cursor move, another field or another screen closes the microphone.
  Words still being recognized join the draft, which waits as a `Dictation (Nw)` chip beside the
  suggestions, or as the open deck when the suggestion row is off. It reaches a field only through
  Insert here. A private field shows nothing of it and deletes nothing.
- **Unconfirmed words:** words that were shown and never got a final result stay at the end of the
  draft, grey and underlined like words still being recognized. Insert stops on them once; `Drop` removes them.
- **After Insert** the field is read once. Only a field that reads exactly as before keeps the words on
  the deck, because nothing was inserted. After any other read they leave it, so a second Insert cannot
  repeat them. Undo is offered when the read shows the words.
- **Cancel** closes the deck and leaves the field alone. Words that were still being recognized are kept with
  the others, as unconfirmed.
- **Last** stands in the place of Undo on a deck that listens and has no words yet. It shows what the deck held
  when it was last closed, by Insert or Cancel, or before the last Undo, whichever was later. Undo then goes on to
  what it held before that (`VoiceDraftStore.past`). All of it stays until the next dictation is inserted, so
  neither a slip of the finger nor a sound that the microphone catches loses anything. Words shown again are no
  unsent draft, and a restart does not bring them back by itself.
- **Without words** a dictation that stops ends, and its deck closes. One set aside before any word
  gives way to a new one.
- **Number fields** take dictation, but words spoken or inserted there are not stored: they are known only until
  the keyboard's process ends. What was spoken in another field before or after them is stored as usual.
- **Capitals and spaces:** the recognizer starts every transcript with a capital, also one that goes on
  after a pause. Inside a sentence an ordinary first word loses it; names, `I` and words that can also
  be a name keep it.
- **Measurement:** each dictation adds one row of counts and times, never words, to `voice_dictations`
  (columns described at `VoiceDictationTable`), and none when any of it was said, or ends, in a password, number or
  no-learning field. Speaking speed is `word_count * 60000.0 / listening_ms`. Since schema v11 the row also has how long the
  microphone took to open, how often the recognizer stopped by itself and how long the microphone was closed then, the time
  from Insert to the text, how many of the user's words the recognizer got, and for each word how sure it was
  and when the word was said. Of other readings only their number is kept.

### Current screens of the app

- **Settings and the Trainer** stand in a frame that ends where the keyboard begins, so a tapped field scrolls
  into view (`ScrollingPage.kt`). Back closes the keyboard first; only then does Settings ask about an AI entry that
  is not saved.
- **PNG Studio, Paste History and the Trainer** opened from the keyboard are a task of their own, which ends with
  them, so closing them leads back to the app underneath, also with Settings left open in the background. There
  is one Settings screen: opened again it comes forward and goes to the part asked for.
- **The clip list and the phrases** open at their beginning. The search in Paste History looks at the line a clip
  shows there, so a picture is found by `Image` or its size.
- **Writer and PNG Studio** ask for a capital at the start of a sentence, as most apps do.

### Full storage and damaged files

- **A write that the full storage refuses** ends alone, and the row says `Not done: storage is full`; a screen of
  the app says it as a toast. The keyboard goes on. Work that stores something runs in a scope with
  `toldWhenNotStored` (`StorageProblem.kt`), and changes of the saved words go through `changeSavedWords`.
  Nothing is reported as saved before it is, and no text goes to Android's log.
- **The keyboard starts without its saved words** when their file cannot be opened, says so, and takes them up at
  a later opening.
- **A damaged database** (recording, saved words, clips and phrases, Writer's archive) is kept beside the new one
  as `<name>.damaged-<ms>.db` and listed in Settings (`DamagedDatabaseKeeper`).

### Smart Clipboard Shortening & Normalization Rules (Beyond Stripping `https://`)

1. **URL previews & aggregation:**
   - Strip redundant scheme & prefixes: `https://`, `http://`, `www.`, `m.` (mobile subdomain).
   - Strip noisy tracking parameters in previews (and offer clean-paste option): `utm_*`,
     `si`, `fbclid`, `gclid`, `ref_src`, `feature=shared`, X/Twitter `s`/`t` share tokens.
   - **Middle-truncate** long paths to keep **host + meaningful tail** (`github.com/…/KeyboardService.kt`
     instead of useless prefix truncation like `github.com/ernop/mcphee-keyb…`).
   - Normalize trailing `/` and tracking params when deduplicating, and group multiple clips
     from the same domain (`github.com (3)` expandable in the Clip drawer).
2. **Text & pasted-prose hygiene:**
   - Strip invisible clipboard junk in previews (and optionally on paste): zero-width spaces
     (`\u200B`), BOM (`\uFEFF`), and non-breaking spaces (`\u00A0` → regular space).
   - Collapse multi-line whitespace/tabs into compact `↵` / single-space preview lines; trim
     leading/trailing whitespace.
   - Show compact type/length badges (`URL`, `OTP`, `Code`, `Email`, `Phone`, `42w`) so you
     recognize clips at a glance without reading 80 characters.
3. **Deterministic context suitability:**
   - Never surface clipboard chips while `activeWord != null` (mid-word).
   - Prefer `OTP` / numeric codes in verification/number fields, `URL` clips in URL/empty fields,
     and text snippets in prose fields — strictly deterministic from field type + cursor state.

---

## 4. High-Level Layout: Two-Mode Architecture & 2-Row vs 3-Row Budget

On Pixel 9 Pro XL (`1008×2244` @ `360dpi` = **`448dp × 997dp`**), restoring taller keys
(`52dp` letter rows, `56dp` bottom row = `218dp` key grid) leaves generous vertical room:

| Header Option | Header Height | Total KB Height (`52dp` keys) | % of Pixel 9 Height | Trade-off |
|---|---|---|---|---|
| **Implemented (2026-12-11): 3-Row Separated Chrome + Full-Text Edit Mode** | `116dp` (`38 + 38 + 40`) | `334dp` | **33.5%** | Completely separates Row 1 (stationary Utility bar: `✕w`, `Nav`, `Paste`, `All`, `Copy`, `Cut`, `Clear`, `↶`), Row 2 (start-to-end Full-Text McPhee review + `Clip` + compact `30dp` `⚙`), and Row 3 (strictly Active-Word live typing suggestions, `↑X` unknown-name capitalize chip, cross-space merge, phrase shortcuts, `+ dict`, next-word predictions). Zero contention between full-message issues and live word typing. |

### Unconventional Personal-Keyboard Ergonomics (Breaking Mainstream QWERTY Habits)

Because this keyboard is built for one user, we can adopt high-leverage ergonomics mainstream
keyboards refuse to ship:

1. **Restore taller keys (`52–54dp` letters, `56dp` bottom row):** Reverts the `44dp` shrink
   from `a3a4477` that caused chronic vertical slips.
2. **Lock Spacebar touches against upward drift ([Issue 14](issues/14-spacebar-drag-mutates-to-vbn.md)):**
   Telemetry proved **28 presses** (including **9.0% of all `'b'` taps**) started inside the
   Spacebar band (`y > 3.125`) and mutated into `b`/`v`/`n` via `ACTION_MOVE`. Locking Spacebar
   down-events so vertical roll can NEVER become a letter eliminates a major source of garble.
3. **0-tap gestures on existing keys:**
   - **Spacebar horizontal drag → cursor trackpad** (fine cursor placement without opening `Nav`).
   - **Backspace (`⌫`) swipe-left → delete whole word (`✕w`)** (even faster than reaching Row 1).
4. **6-key bottom row with `5.0u–5.8u` Spacebar:** Move `Nav` off the bottom row to Row 1
   (fixes `,` ↔ `Nav` mis-taps in [Issue 06](issues/06-bottom-row-nav-crowding-and-top-bar-jump.md)
   and expands Space to `4.9–5.0u`; optionally relocating forward `Del` expands Space to `5.8u`
   cleanly spanning `c v b n m`).
5. **Borders between the letter keys learned from typing** ([KEY-BORDERS.md](KEY-BORDERS.md)):
   the keyboard learns from the recorded presses where the user presses each letter key, and puts
   the borders there. Settings offers **Standard** (the keys as painted), **Invisible** (drawn as
   painted, presses follow the learned borders), **Visible** (drawn within the learned borders, so
   what is drawn is what is hit) and **Diagnostic** (the same with a dot where each key is aimed
   for). A press in the painted middle of a key always types that key, keys without letters keep
   their place, and what is learned is measured from the painted keys, so it cannot change its own
   measure.
   Mid-word, a press becomes a swipe only after reaching other letter keys; arrows, Shift, and
   other controls between letters do not count (Q12 places arrows inside a letter row).
   Each layout's letters directly above a Space key are derived from its rows
   (`KeyGeometry.spaceNeighbors` and the Space span below each, exported to
   `eval/layout-geometry.json`). The split decoders treat a press on one as a possible missed Space
   and score it: low on its key, and within where this layout's Space presses land at this
   height (measured from the presses of Space alone)
   ([Issue 04](issues/04-multi-word-spacebar-miss-chain.md#press-scoring-for-a-letter-typed-in-place-of-space-2026-12-21)).
   Every layout's canonical key centers come from its own rows (x in median letter-key widths
   across the row, y one row unit per letter row), and `CanonicalKeyMapper` maps a press the same
   way from the painted keys, so a press on the middle of a painted key reaches the decoders,
   telemetry and the learning as that key's center; `CanonicalGeometryAlignmentTest` checks this
   for every design. (Until 2026-12-21, Classic, A1, A2 and A3 were mapped onto a fixed even grid,
   which stopped matching Classic, A1 and A2 when their lower rows got uneven key widths.) Each key
   event records the painted layout revision (`geometry_id`), and the aim points and Space reach
   come only from presses on the revision painted now
   ([what is recorded with a press](KEY-BORDERS.md#what-is-recorded-with-a-press)).
6. **Turn off Android's OS `Add to dictionary` popup (implemented):** `deploy.sh --full` sets
   `spell_checker_enabled 0` and `SettingsActivity` recommends keeping Android's system spell
   checker OFF so Gboard and Android's hardcoded `"Add to dictionary"` popup never interfere.

---

## 5. Detailed Plan: Eliminating All Hard Limits (Continuous Space-Agnostic Touch-Cloud Decoder)

Current `TapWordSuggester` fails on `oiecebof` → `piece of`, `Ibjustvjee` → `I just need`,
`ragibfs` → `ratings`, and `rhabj` → `thank` because of three hard-coded cliffs:
1. Hard substitution/edit caps (`maxDiffs = 2`, `OSA <= 2`).
2. Spacebar treated as an infallible delimiter, and split logic requiring exact/edit-0 halves.
3. Raw `(x, y)` coordinates wiped at every Space and ignored whenever >2 letters differ.

### 4-Stage Native Kotlin Replacement Plan (Target: `< 1.0ms` per tap)

1. **Stage 1 — Touch Physics & Rolling Stream (`TapStreamBuffer`):**
   - Lock Spacebar down-events against upward `ACTION_MOVE` mutation into `v`/`b`/`n` ([Issue 14](issues/14-spacebar-drag-mutates-to-vbn.md)).
   - Keep a rolling ring buffer of the last ~24 raw touches `(downX, downY, upX, upY, durationMs, committedChar)`
     **across Space boundaries** instead of clearing on Space.
   - Calibrate per-key Gaussian centers `(μ_x[k], μ_y[k], σ_x[k], σ_y[k])` from telemetry.
2. **Stage 2 — Continuous 27-Key Emission + Correlated Hand-Drift Scoring (Kills Edit-2 Cliff):**
   - Treat **Space as key #27** with its real spatial band (`y = 3.75`, `x ∈ [2.2..7.8]`). Every
     touch `t_i` emits continuous Gaussian log-likelihood `E(t_i | k)` for `a..z` AND `SPACE`.
   - Replace `if (diffs > 2) break` with **cumulative spatial cost pruning** (`totalCost > beamBudget`).
   - Add **word-level correlated drift compensation:** for candidate word `w` of length `L`,
     estimate shared thumb drift `(Δx*, Δy*) = clamp(mean(t_i - center(w_i)), ±0.85)` and score
     `driftPenalty(Δx*, Δy*) + Σ ||t_i - (center(w_i) + Δ*)||²`. When 3–4 adjacent keys shift
     together (`ragibfs` → `ratings`, `rhabj` → `thank`), residual error collapses and the word wins.
3. **Stage 3 — Unified Flat-Trie Beam Phrase Decoder (Kills Sacred Space & Exact-Half Rules):**
   - Build a flat primitive `IntArray` prefix trie over `en-30k` + contractions + custom words
     (~75k nodes, ~2MB RAM, <15ms init).
   - Advance a beam of `K = 32` hypotheses across `t_0..t_{n-1}` with **5 unified transitions**
     (no separate exact-split hacks!):
     1. **Letter advance:** step trie to child `c` paying `E(t_i | c)` (any number of slips!).
     2. **Word boundary (noisy Space):** from any word-end trie node, pay bigram LM cost
        `SwipeBigramTable(prevWord, word)` and jump to trie root via EITHER `E(t_i | SPACE)`
        (recovers low `b`/`v`/`n` hits like `oiecebof` → `piece of`, `Ibjustvjee` → `I just ...`)
        OR zero-touch missed-space penalty `λ_miss_space` (recovers `thequick`, `readyti`).
     3. **Extra touch / drag-typo / accidental space skip:** skip `t_i` with penalty `λ_del`
        (discounted when `t_i` is an accidental Space mid-word like `beauti ful` → `beautiful`
        or right next to `t_{i-1}` like `ggreat`).
     4. **Dropped letter:** advance trie one child without consuming `t_i` (`λ_ins`, recovers `abou`, `walke`).
     5. **Adjacent transposition:** lookahead swap `(t_i, t_{i+1})` (`λ_trans`, recovers `oshuld`, `teh`).
   - **Performance budget:** `L <= 16` × `K = 32` × ~5 top transitions ≈ 2,500 primitive array ops
     → **`~0.4–1.0ms` in native Kotlin**.
4. **Stage 4 — Anti-Garbage Filter & Confidence Calibration:**
   - Never insert unresolved/unknown tokens into `cachedContextWords` or autocomplete ([Issue 02](issues/02-context-cache-pollutes-suggestions.md)).
   - Auto-commit only when `best` is a verified dictionary/custom phrase AND beats runner-up by
     a calibrated margin; otherwise offer top 3–4 candidates as 1-tap chips in the Live Strip.

---

## 6. Evolving Cross-Device Telemetry Architecture (Android + PC)

Telemetry evaluation is a **living foundation that evolves with the data**, not a frozen script:

- **Android collector (`mcphee_telemetry.db`):** A message that leaves the field on Send is kept,
  whether Enter or the app's own button sent it (`draft_commits`). `final_text` is what the field
  showed last, text of earlier sessions included; what was typed in this one is `entered_text`.
  Baseline (`eval/data/latest.db`): `35.3%` backspace-to-tap ratio (`2,174 / 6,160`, vs typical
  smartphone `10–15%`).
- **PC collector (`~/proj/mybrowser/utilities/pc-typing-telemetry/`):** Hardened `evdev`
  service (`mcphee-pc-telemetry.service`, `User=ef`, `SupplementaryGroups=input`, `UMask=0077`)
  capturing microsecond hold/flight/rollover timings, full keystreams, and auto-mined
  `edit_episodes` (`erased_text` → `retyped_word`) into private `0600` SQLite, with `ScrollLock`
  instant privacy pause and side-by-side Android comparison (`eval_pc_telemetry.py`).
- **How evaluation will grow over time:**
  1. **Now (v1 descriptive):** Backspace rates, Spacebar leakage, true per-key `(dx, dy)` bias,
     and mined revert/erase pairs across Android + PC.
  2. **Next (v2 offline replay A/B harness):** Replay historical raw `(x, y)` touch streams
     through old vs new decoders to measure exact top-1 / top-3 recovery and simulated backspace
     reduction before deploying changes.
  3. **Later (v3 rolling drift & personal model training):** Track weekly trends per app/device,
     cluster newly emerging typo patterns, auto-fit per-key Gaussian hit boxes & confusion
     matrices, and train lightweight personal language/reranking models across Android + PC.

---

## 7. Unified Execution Roadmap (Tracks A, B, C)

### Completed (2026-12-11)
- [x] **100% Native Kotlin engine cutover:** Retired QuickJS/`mcphee.js`; `65×` faster cold analysis (`3–4ms`), `35×` faster Hunspell (`6ms`), `46/46` tests passing.
- [x] **Android pre-Send telemetry fix:** Retain last non-empty session text before Send/Enter clears the field.
- [x] **PC full-typing telemetry service built & dry-run verified** in `mybrowser/utilities/pc-typing-telemetry/`.
- [x] **3-way 2D Voronoi Adaptive Touch Calibration (`Standard` / `Invisible hitboxes` / `Visible adaptive keys`):** Live on-device calibration from `mcphee_telemetry.db` with softened `q`/`p` outer-edge droop and fixed-canonical anti-runaway anchoring.
- [x] **Android system spell checker disabled:** Set `spell_checker_enabled 0` on Pixel 9 Pro XL, updated `deploy.sh --full`, and flipped `SettingsActivity` status to recommend OFF.
- [x] **Track B0 — Ergonomics & High-Impact Fixes (`Issues 02, 05, 06, 07, 08, 10, 11, 12, 13, 14`):**
  - Restored taller `52dp` letter rows (`56dp` bottom row) + spacious 6-key bottom row (`4.9u` Spacebar, moved `Nav` to Row 1).
  - Locked Spacebar down-touches against upward drift into `v`/`b`/`n` (`Issue 14`) + added 0-tap Spacebar horizontal cursor trackpad and Backspace swipe-left whole-word delete.
  - Fixed `handleEnter()` so explicit `IME_ACTION_SEARCH`/`GO`/`NEXT`/`PREVIOUS` executes even in multi-line boxes (`Issue 13`).
  - Zero-jump stationary top utility bar (`✕w`, `Nav`, `Paste`, `All`, `Copy`, `Cut`, `Clear`, `↶` at fixed X slots; mid-word actions strictly to the right) (`Issues 06, 11`).
  - Upgraded `Nav` pad: dropped duplicate `All`/`Cut`/`Copy`/`Paste`, added `◀ Err`/`Err ▶` issue jump and `←✕`/`✕w`/`✕→` (`Issue 07`).
  - Killed false green `✓` and mid-word clipboard takeover (`Issues 05, 08`); added O(1) bigram next-word prediction, inline 1-tap `+ <word>` personal-dictionary chip, modern everyday word supplement (`pickleball`, etc.), and smart URL/whitespace preview shortening (`ClipItem`).
  - Fixed mid-word active-word extraction & replacement (`Issue 11`: `ragibf|s` → `ratings`), anti-garbage context cache filtering (`Issue 02`), standalone `s` → `a`, and contextual `id` → `I'd` (`Issue 10`).
- [x] **Track B1 Core Decoder (`Issues 01, 04, 09`) & Rolling `TapStreamBuffer`:**
  - Correlated hand-drift & 3–4 neighbor-slip scoring (`ragibfs` → `ratings`, `rhabj` → `thank`).
  - Compound fuzzy+spacebar splits (`oiecebof` → `piece of`) and multi-word spacebar-miss chain beam decoder (`Ibjustvjee` → `I just need`), keeping avg tap query at `0.28ms`.
  - Rolling `TapStreamBuffer` retains raw `(x, y)` coordinates across Space boundaries (survives backspacing across Space) and surfaces live 1-tap cross-space merges (`beauti ful` → `beautiful`).
- [x] **Clip Drawer Domain Grouping, Unlimited Archive & Personal Phrases (`ClipboardPanelView`, `ClipboardStore` v2):**
  - Removed the 150-clip auto-prune cap (keeps ALL clips forever in SQLite), grouped repeated unpinned URL clips by domain (`github.com (3)` expandable inline), and added a 1-tap `Phrases` tab (`+ Field`, `+ Clip`, pin, delete) plus explicit Live Strip shortcut chips (`shortcut: body`).
- [x] **McPhee Full-Text Edit Mode Enhancements (`SpaceCleaner`, `McpheePanelView`):**
  - Added 1-tap `Spaces` cleanup (`SpaceCleaner`: NBSP/ZWSP/tabs, double spaces, stray pre-punctuation spaces, missing post-punctuation spaces, URL/email safe, 1-tap `Undo`), tap-to-jump on all issue headers (including unfixable issues), and `◀` / `▶` issue stepping inside the panel.
- [x] **Offline Chronological A/B Replay Harness (`eval/run_replay_ab.sh`, `TelemetryReplayBenchTest`):**
  - Replays real pulled `eval/data/*.db` taps (70/30 chronological split) and mined erased→retyped episodes directly through compiled Kotlin `TouchCalibration`, `PersonalTypingModel`, and `TapWordSuggester`.
- [x] **3-Row Separated Chrome, Smart Punctuation, Gmail Clear Undo & Single-URL Compression:**
  - Separated Row 1 (Utility), Row 2 (Start-to-End Full-Text McPhee + 1-tap `AI` + `Clip` + `30dp` `⚙`), and Row 3 (Active-Word live suggestions + `↑X` compact capitalize chip for unknown lowercase names).
  - Smart punctuation retracts auto-inserted trailing space before `,`, `.`, `!`, `?`, `;`, `:`, `)`, `]`, `}`.
  - Filtered Gmail's `"\u200bHelp me writeSwipe ➞"` ghost placeholder and preserved full-field `Clear` Undo across `restartInput()`.
  - Structural single-URL compression for any host (strips scheme/mobile prefix/tracking params and compresses UUIDs/opaque IDs).
- [x] **On-Device Personal & Context-Aware Decoder (`PersonalTypingModel`, Calibrated Touch, Weighted OSA-2 & Fuzzy Prefix):**
  - Learns personal unigrams, bigrams, 26×26 character confusions, and verified non-reverted corrections locally from `mcphee_telemetry.db`; scores taps against calibrated per-key landing sites and boosts document context across all correction paths (causal A/B replay Top-1 `33.3% → 47.2%`, Top-4 `52.8% → 63.9%`).
- [x] **Phase 5 LLM Writing & Agent Tab (`AI` tab, `LlmConfig`, `LlmClient`, `SettingsActivity`):**
  - 1-tap `AI` trigger on Row 2 + `AI` tab inside `McpheePanelView`, `Selection` vs `Full block` scope, configurable `{{input}}` prompt buttons (`Fix & Polish`, `Tighten`, `Clearer`, `Casual`, `Formal`, `Agent Fill`, `Summarize`, editable in Settings or `settings.json` via `scripts/push-llm-settings.sh`), live preview + fail-closed `Apply` / `Insert below` with 1-tap `Undo`, no time limit on a request (it ends with its answer, a lost connection, or `Cancel`), LAN-only cleartext guard, and safe non-JSON proxy error handling.
- [x] **Experimental Relayout Suite (`R1`–`R5`), Markov Merged Keys, Right-Aligned Suggestions & Voronoi Geometry Fixes (2026-12-18):**
  - **5 live testable relayouts** selectable 1-tap via the Row 2 active-layout code pill (`R1`–`R5`, `A1`–`A3`, `QW`) → live stateful `LayoutSwitcherBarView` above the active typing keys (keeps the keyboard visible and typable underneath, stays open across switches until `Done`, supports `◀`/`▶` stepping, 1-tap `⇄` previous-layout A/B flip, long-press quick-swap on the Row 2 chip, plus live Height / Num Row / Touch Adapt / Swipe / AutoCorrect / AutoCap / Haptics toggles):
    - `R1_BIG8_QUASI`: 8-column big-key quasi-QWERTY (`2u ⌫` on right, `1.5u Del` on left, rare `q z x j` on Row 3).
    - `R2_MERGED_QWERTY`: Smart-merged QWERTY (`q·w`, `z·x`, `j·k` auto-disambiguated at 0 edit cost via `TapWordSuggester` + explicit long-press for secondary letter; `1.3u` home-row `Del` + `2.0u ⌫`).
    - `R3_SPLIT_QWERTY`: Split-center thumb QWERTY (`Del` / `⌫` / `✕w` center spine + `q·z` merged).
    - `R4_KALQ`: Authentic CHI 2013 KALQ split two-thumb layout (`2.4u ⌫` + `1.4u Del` + `✕w`).
    - `R5_ERNEST_SPLIT`: Personal two-thumb split optimized on 195k combined Android+PC bigrams (`70.6%` thumb alternation, `50/50` balance, `q·z` merged, `2.3u ⌫` + `1.5u Del`).
  - **Layout-aware decoder (`KeyGeometry`):** `TapWordSuggester` and `TouchCalibration` now derive exact key coordinates, neighbors, and merged partners dynamically from `KeyboardLayout.computeKeyGeometry(design)` instead of hardcoded QWERTY coordinates; QWERTY glide-swipe automatically disables on non-QWERTY layouts (`supportsQwertySwipe`).
  - **Right-aligned best suggestion (`ActiveWordStripView`):** Reversed suggestion, swipe-alt, and next-word order so rank-0 (best) sits at the far right edge under the right thumb.
  - **Gear (`⚙`) relocated (`McpheeStripView` → `McpheePanelView`):** Removed from the top strip and placed in the `McP` panel header next to `↻`.
  - **Voronoi `A`/`L`/`K` geometry fixes (`TouchCalibration`):** Bounded each row's Voronoi cells to its actual letter span (`+0.08u` slack) so `A` and `L` never swallow `0.5u` dead edge spacers; replaced the hardcoded oblique `3x + y` cut (which sliced `K` diagonally on `A2`) with general axis-aligned obstacle clipping against interior non-letter boxes; narrowed `widthWeight` to `[0.84, 1.18]`.
  - **Complete v2 per-layout telemetry:** Added `modifier` (`SHIFT`/`SYMBOLS`/`LETTERS`) and `trackpad` (`onCursorStep`) key events, `ui_events` for panel/layout/clip/nav controls, automatic session isolation & calibration refresh on layout switch, and per-layout breakdown in `scripts/eval-telemetry.py`.
  - **Safe on-device screenshot harness (`LayoutScreenshotTest`, `scripts/capture-layout-screenshots.sh`):** Renders real PNGs directly from Android's View/Canvas pipeline without uninstalling the app.
- [x] **Unified Shared Tool Area, Enlarged `⌫`/`Del`, Live Chooser Stats, Full-Screen Writer & Opt-In Digital Writing Archive (2026-12-19):**
  - **Enlarged `⌫` and `Del` across layouts (`KeyboardLayout`):** Expanded `A2` (`1.85u ⌫`, `1.45u Del` stacked cleanly on right, eliminating wasted A-row spacers), `A1` (`1.45u` each), `Classic` (`1.80u ⌫`, `1.45u Del`), and `R1`–`R5` (`2.0–2.55u ⌫`, `1.48–1.80u Del`).
  - **Large Combined & Shared Tool Area (`UnifiedToolAreaView`):** Replaced the separate `McpheeStripView` + `ActiveWordStripView` bars with one cohesive `88dp` tool workspace: predicted continuations take top priority on the lower band (best on far right under right thumb), unused room fills dynamically with deduplicated global correction ideas (`UnifiedToolAreaPlanner`), a single `Clip` button hooks into the clipboard drawer (clipboard items never appear in the tool area), `McP` / `⤢` / `AI` / `🎤` sit on fixed coordinates, and a dedicated full-height right-side rail toggles the Keyboard Chooser open/closed.
  - **Keyboard Chooser Details & Real Per-Layout Stats (`LayoutSwitcherBarView`, `KeyboardChangerState`, `TelemetryStore`):** Shows authoritative `⌫`/`Del`/row/merged specs derived directly from `KeyboardLayout` alongside real per-layout v3 telemetry stats (taps, `⌫` %, `Del`, AC survival, merged taps, avg hold ms, sessions).
  - **Full-Screen Writing & Color-Review Mode (`WritingComposerActivity`, `WritingSpanHighlighter`, `WriterHandoff`):** 1-tap `⤢` takes over the whole screen with a live color-highlighted review canvas (Issues lens: red spelling, amber grammar/Harper, purple repeats, teal spacing/caps; Origins lens: Germanic/Romance/Greek coloring; Clean lens), interactive caret fix inspector (`◀`/`▶`, 1-tap fixes, `+ Dict`, `Ignore`, `Fix All`, `Spaces`, `Undo`), fail-closed `Send Back` to the host app, plus `Copy` and Android `Share` (`ACTION_SEND`) to any app. Send Back replaces the whole host field, so Writer opens bound to a field only after the keyboard proves it read all of that field (`FieldEditing.readWhole`: a read with the caret at the end, else Select All, which is then put back), and the draft is written only through `FieldEditing.rewriteWhole` on a field proven whole the same way. The automatic return belongs to one editor session (`WriterAutoReturnGate`, held with the pending draft so a recreated keyboard service cannot start it over): the first editor another app starts after Send Back, and only when it is the draft's own app and field. Writer's own editor and window-focus starts without an editor do not count; any other editor ends the automatic return (`OTHER_EDITOR_FIRST`), because app, field id and text can match another editor (two empty compose boxes, fields without an id). In all 9 recorded automatic returns, the draft's field was that first editor. The automatic return proves by reading alone and writes only while the field still holds exactly the text Writer opened with. A return counts as delivered only when a whole-field read shows the draft; anything else keeps the `Apply Writer` chip, an emptied draft included (`0w`). An undelivered draft stays pending until delivered or replaced by a newer Send Back; a new bound Writer launch keeps it one `Undo` away when `Undo` is free. A new handoff, share or archive `Open` keeps the previous Writer draft one `Undo` away, and `Undo` returns it to its own archive entry (`WriterDraftSession`). Archive saves run one at a time outside the activity (`WriterArchiveQueue`), so closing Writer never cancels one, and a draft's first save makes its entry once. Each draft's archive row carries its draft key (archive schema v2, `draft_key`), so a Writer recreated before a save finished (rotation, or process death after the screen state was saved) still finds the row instead of adding another.
  - **Opt-In Digital Writing Archive (`WritingArchiveStore`, `PrefsStore.writingArchiveEnabled`, `scripts/pull-writing-archive.sh`):** Strictly opt-in (`default = false`) local durable SQLite archive (`mcphee_writing_archive.db`, separate from telemetry) with search, pin, re-open in Writer, in-app `.md` export (`ACTION_CREATE_DOCUMENT`), and PC ADB pull-to-Markdown script.
- [x] **Progressive Combinable-QWERTY Ladder (`C1`–`C8`) & Unlimited k-Way Superkey Decoder (2026-12-19):**
  - Grounded in [COMBINABLE-LETTERS-RESEARCH.md](COMBINABLE-LETTERS-RESEARCH.md) (34,280-word personal corpus + 5-fold CV Viterbi):
    - `C1` (1 pair `q·w`, 9-col top, `0.000%` CV err), `C2` (2 pairs `q·w | z·x`, `0.000%`), `C3` (3 pairs `q·w | i·j | z·x` — 1 merge/row, `0.000%`), `C3S` (4-way Rare Superkey `j·q·x·z`, 22 pure keys, `0.000%`), `C4` (8-col 4 pairs `a·q | i·j | y·u | z·x`, `0.000%`, `-65%` physical slips), `C6` (7-col 6 pairs `a·q | w·e | i·j | o·k | y·u | z·x`, `99.97%`, `-86%` slips), `C8` (18-key super-QWERTY adding `y·u·h` & `g·v`, `99.92%`, giant `21% Del` / `26% ⌫` + `✕w`).
  - Upgraded `KeyGeometry` (`mergedGroups`), `TapWordSuggester` (unlimited `byFirstTwoLetters` bucket exact & prefix matching with zero `maxSlots` cap + merged-key boundary auto-commit fixing `"mu"→"my"`), and `KeyboardView` (2-line stacked rendering for 4-way superkeys like `j·q` / `x·z`).
- [x] **Handwritten PNG Output & Multi-Provider AI Image Clients ([HANDWRITING-PNG-OUTPUT.md](HANDWRITING-PNG-OUTPUT.md), 2026-12-19):**
  - **Local offline phone PNG renderer (`LocalHandwritingRenderer`, `HandwritingLayoutPlanner`):** Deterministic Android `Canvas` renderer over 5 bundled SIL OFL 1.1 handwriting fonts, 6 procedural paper surfaces, 5 inks, 5 card sizes (including 300-DPI 4×6 print), and 6 curated 1-tap presets.
  - **Multi-provider AI image clients (`ImageProviderClient`, `ImageGenConfig`):** Proper wire-contract clients matching `MultiImageClient` for Google Nano Banana (`3`/`2.1`/`Pro`), OpenAI GPT Image (`2.6`/`2.5`/`2`), xAI Grok (`2.0`/`1.0`), Ideogram (`4.6`/`4.5`/`v3`), Recraft (`v4.1`/`v4`/`v3`), and BFL FLUX (`3`/`2`) with per-provider isolated API keys in `settings.json`, multiple editable `{{input}}` outer prompts, full-screen `HandwritingOutputActivity` studio, Writer `PNG` trigger, Settings configuration UI, and in-keyboard `PNG` panel tab emitting directly via `InputConnectionCompat.commitContent`.

- [x] **2-Row Tall Letter-Sized Unified Tool Area, Full-Width Voice Banner & `C9` Super-QWERTY + Glide Swipe (2026-12-19):**
  - **2-row tall top area (`UnifiedToolAreaView`, deleted obsolete `ActionUtilityBarView`):** Replaced the 3-row (`132dp`) top stack with two `64dp` rows (`130dp` total) whose buttons match lower-level tall letters (`~59dp × 58dp`): Row 1 shows 6 primary buttons edge-to-edge (`McP`, `⤢`, `AI`, `Clip`, `🎤`, `Paste`) with scrollable secondary edit controls (`↶`, `Clear`, `CopyAll`, `All`, `Cut`, optional `Nav`, and mid-word `←✕`/`✕→`/`→|`); Row 2 anchors stationary letter-sized `✕w` on the far left beside right-aligned tall predictions + global correction fill (and expands into a full-width 3-line auto-scrolling transcript banner while voice dictation is active); the right-side `KB ▾` chooser rail spans both rows.
  - **`C9` (`C9_SUPER_NAV`, 17th chooser design) & deeper `C9` ladder (`C10`–`C21`):** Balanced Option A architecture (`8/8/8` on `C9` stepping cleanly through `7/7/7` on `C11`, `6/6/6` on `C14`, `5/5/5` on `C17`, 8-key T9-beating `5/4/5` on `C18`, `4/4/4` on `C20`, all the way to 5-key 5-vowel-separated `4/3/4` on `C21`): wide `20–24% ⌫` on Row 0; promoted `?` + `Del` on Row 1; shrunk `⇧` + `,` `.` on Row 2; centered `50%` Spacebar (`25%..75%`) straddled by `←` and `→` (`?123 ← Space → ↵`) on Row 3. All 5 vowels stay strictly separated across every board down to 5-key `C21`, with full tap disambiguation, glide swipe, and Voronoi calibration (`>= 4` letter keys) verified across `C9`–`C21`.
  - **Clean merged-key long-press popups (`KeyDef.effectiveLongPressChars`, `KeyboardHitTester.layoutPopupHorizontal`):** All merged/superkeys across every layout expose ONLY the letters printed on the keycap (no hidden digits or diacritics) in exact keycap left-to-right reading order, suppress redundant corner hints on merged keycaps, and anchor the highest-frequency non-primary letter directly above the resting thumb (`lastX`) with zero 1px jitter jump.
  - **Tile-adaptive keycap typography (`KeyboardHitTester.resolveKeyTextSizePx`, `KeyboardView`):** Keycap letters now scale to each key's actual tile dimensions (up to `58%` key height for single letters, `53%` for 2-letter keys, `48%` for 3-letter keys, and `39%` per line for 2-line 4–6-letter superkeys, nearly `2×` larger on `C15`'s `i·j·g / v·f·b`) with automatic `measureText` horizontal fitting across lowercase, Shift/uppercase, and Voronoi-adapted cells.
- [x] **Key borders that follow the user's own presses in full ([KEY-BORDERS.md](KEY-BORDERS.md), 2026-12-24):**
  - Takes the place of the touch calibration of 2026-12-11 and its geometry rules of 2026-12-18: no damping, no limit on how far a border may move, and no number of presses to be collected first.
  - Each press is stored with the letter it was meant for (`meant_letter`, `MeantLetters`), known once its word has ended, so misses teach the borders too.
  - The Visible keys are drawn where the borders are. `scripts/count-wrong-letters.py` counts the letters from a wrong key with each setting.

### Next Up — Cross-Device Unification
1. **Cross-device Android + PC telemetry unification:** Compare Android vs PC backspace/typo distributions and feed combined personal confusion tables & vocabulary back into the decoder.
