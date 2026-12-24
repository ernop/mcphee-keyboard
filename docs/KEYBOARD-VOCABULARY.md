*Written by an AI coding agent for @ernop.*

# Keyboard vocabulary

All shared linguistic assets live upstream in `../mcphee` and sync verbatim into
`app/src/main/assets/mcphee/` via `./scripts/sync-mcphee.sh` (verified with
`--check`). There are no Android-only dictionary forks.

The upstream frequency list (`vendor/wordfreq/en-30k.txt`) and bigram table
(`vendor/wordfreq/en-bigrams.txt`) are cleaned at build time in upstream `mcphee`
(`scripts/build-lexicon.py`), so shipped frequency rows contain verified US English
words and contractions with zero runtime-discarded junk tokens.

Tap and swipe share the index builder in `LexiconConstants.kt`. It combines the
active `en_US_2026` Hunspell dictionary, the synced common US person names
(`vendor/names/common-names-en.txt`), the shared rules (`spec/rules.json`), and
the unified curated vocabulary
([`spec/vocabulary.json`](../app/src/main/assets/mcphee/spec/vocabulary.json)).
`spec/vocabulary.json` holds ranked modern words, two-letter words and acronyms,
brands, places, computing terms, conversational terms, everyday words, crawl
exclusions, and editorial abbreviations for both Web McPhee and Android. Multiword
place names are indexed one word at a time. Ordinary lowercase spellings take
precedence when a name shares the same letters.

An exact spelling, a completion and a spelling correction serve different purposes.
Unranked four-letter words and capitalized forms can appear for literal input
and exact combined keys without becoming general typo or split targets. Short
forms close to function words and contractions keep their spelling as a manual
choice while the keyboard checks for a typo. Editorial abbreviations and short
Roman numerals stay out of the four-letter expansion. Swipe builds templates
for the short and cased additions. The full expansion of longer lowercase
Hunspell words remains specific to tap.

## Personal vocabulary

An explicit `+ word` save goes into the persistent personal dictionary. The
on-device model separately rebuilds temporary candidates from local telemetry.
It looks for an unknown spelling in at least three sessions with different
neighboring words or a linked undo of an automatic correction. A retained
manual correction to a verified spelling blocks promotion. Retained automatic
corrections of the spelling must be fewer than the sessions whose recorded
text contains it (sent drafts and unsent closing text): each kept correction
counts as evidence of a typo. On the pulled phone corpus of 2026-12-20 this
blocks no spelling that would otherwise be learned. For example, `jacky`
appears in 16 sessions against 4 kept corrections. Rebuilding the model
never treats its own candidates as explicit saves. A word the user removed is
not learned again until the user saves it (`PersonalKnowledgeSnapshot.removedWords`),
although the sent text still contains it. Neither tap nor swipe offers
an ignored spelling from the contact or learned lists. A bundled dictionary word
stays available in both even when ignored.

`python3 scripts/backfill-personal-dict.py` previews a private import from the computer's
typing records, the last phone pull and sent mail. Sent mail is whatever was fetched before;
`--gmail-sent-max N` fetches more when the private cache holds fewer than N messages, and
`--gmail-refresh` picks up newly sent mail. Phone text counts once, in the session that entered it.

`./scripts/pull-telemetry.sh` ends with `backfill-personal-dict.py --apply`, so every pull also
updates the phone (`--no-word-sync` leaves it unchanged). The phone receives:

- the accepted words, which replace those of the previous import. Words saved on the phone stay,
  and a word removed on the phone is not imported again unless it is saved there by hand.
- how often each known or accepted word, and each pair of them in a row, was typed on the
  computer and in mail. `PersonalTypingModel` adds these to the phone's own counts. No sentence
  and no rejected spelling is sent.

`--remove-word WORD` and `--save-word WORD` only edit the words saved on the phone, as if done by
hand there: a removed word is not imported again, and a saved one keeps the given capitals.

A word alone on its line, or alone between tabs, is never evidence, never counted and never sent.

### Which phone text was entered

When a session ends, the phone records all the text its field holds (`final_text`), which may be a
document written long before. `session_texts` in [`scripts/word_evidence.py`](../scripts/word_evidence.py)
says for every script which text was entered in a session:

- Since telemetry schema v9 the app measures it: `entered_text`, valid where `entered_text_basis` is
  `measured`. Sessions with an `unknown:` basis or a `content_withheld` reason are left out.
- A session from before v9 counts when its text, white space at both ends aside, is no longer than
  what its recorded events can leave in an empty field; one character more and it is left out whole.
  Typed characters and Enter add their length, and Backspace and Del take one away, never below 0. A
  swiped word adds its length and one space, and a correction the difference it made. A tapped
  suggestion may add one space more, and a predicted word or dictated text two.
- A session from before v9 is left out when text of unrecorded length was put in: a paste, a snippet,
  a return from Writer, an AI edit, "fix all" or an undo.
- Text typed in this app itself (Trainer, playground) never counts.

Every script prints how many sessions and words it used and left out, and why. On the pull of
2026-12-23 the rule uses 857 sessions with 8,530 words. It leaves out 830 sessions (53,434 words)
longer than their events account for, 27 (562 words) with text of unrecorded length and 8 (128 words)
typed in the app; 131 more had something typed but no text recorded.

Check against the app's own snapshots of the field during typing, which 290 of the 857 sessions have:
268 show no earlier text, in 21 the earlier text was gone at the end, and one may still hold 37
characters of it. Of the 335 checkable sessions left out as too long, 312 did hold earlier text; the
other 23 were probably typed whole.

### When a spelling counts as a word

[`scripts/word_evidence.py`](../scripts/word_evidence.py) decides for each spelling the bundled
dictionaries lack. In order:

1. Rejected when the writer erased and retyped it, or replaced it with a tapped suggestion, at
   least as often as it was left standing. Automatic corrections do not count: they replace the
   very words the keyboard lacks.
2. Rejected when a spelling one letter away was typed much more often: 2 times for a slip of the
   fingers (swapped, dropped, doubled or adjacent letters), 10 times for any other letter. Being typed
   on both devices is no excuse, since the same slip happens on both. Repeated capitals of its
   own (`SpaceX`) are.
3. Accepted after 2 independent uses. Phone and mail uses count as independent only when both
   neighboring words differ, because the same message may be typed again.
4. Accepted after 1 use when it has 4 or more letters and stands in the broad web frequency list
   (`scripts/data/en-30k-unverified.txt`, the rows the shipped list drops because Hunspell lacks
   them). For these the ratios in rule 2 are 10 times higher.

The numbers were chosen on spellings from the corpus of 2026-12-23 that an AI agent labelled by
hand (146 words, 109 typos), using the half that starts with a-l and checking on the other half.
On all of them the rule accepts 100 words and 9 typos; the previous rule accepted 43 and 6. Most
accepted typos have no more frequent neighbor to give them away. `overrides.json` corrects any of them.
These counts are from before text that was already in a field was left out. Leaving it out takes the
import of that day from 126 accepted words to 92, `overrides.json` aside.

The default private directory is `~/.local/state/mcphee-personal-backfill/`.
An optional `overrides.json` there takes priority over corpus decisions. A
spelling may appear in only one array, ignoring case. For example,

```json
{
  "custom_words": ["GlimmerBox"],
  "contact_names": ["O'Example"],
  "exclude": ["glimmrebx"]
}
```

`latest-plan.json` contains every selected word, contact, covered spelling and
rejection with evidence counts. The plan and overrides belong outside version
control. Only `--apply` imports words on a connected device. Exclusions prevent
import, including names that `--sync-contacts` reads from the phone's Contacts,
and leave existing device entries in place. A Contacts read that fails reports
`CONTACTS_QUERY_FAILED`, and the script exits with an error.

## Scoring every typed word

`python3 scripts/score-typed-words.py` types every word of the last `--days` days (phone and
computer) through the app's Space check. For the words of a session the check knows what had been
typed on both devices, and corrected by hand, when that session began: no word is scored with
knowledge of itself or of later text. The script scores words outside the dictionaries as their own
group and states how many typed words it left out, so a word the keyboard lacks lowers the score
instead of vanishing from it. Quote this score, not one over dictionary words only, when comparing
layouts or decoder changes.

Result of 2026-12-23 for 3 days: 7,850 words typed, 7,248 scored (92.3%), from 243 sessions; left out
are 415 typos or unproven spellings and 187 with an apostrophe. Of the phone's text only what was
[entered in the session](#which-phone-text-was-entered) counts, here 1,814 words in 170 sessions.
Share of words Space leaves as typed:

| Knowledge | Classic | C16A Astra | C16X Local |
|---|---:|---:|---:|
| Bundled dictionaries | 99.68% | 96.03% | 96.25% |
| + accepted words | 99.88% | 96.67% | 96.92% |
| + phone text | 99.82% | 97.10% | 97.45% |
| + computer counts | 99.82% | 97.42% | 97.70% |

Of the accepted words outside the dictionaries (33 words, 70 uses, 52 of them after the word was
accepted):

| Knowledge | Classic | C16A Astra | C16X Local |
|---|---:|---:|---:|
| Bundled dictionaries | 72.86% | 11.43% | 7.14% |
| + accepted words | 92.86% | 78.57% | 77.14% |
| + phone text | 91.43% | 75.71% | 77.14% |
| + computer counts | 90.00% | 75.71% | 77.14% |

Limits: taps are at key centers with no touch errors, which favors boards with small keys; computer
text counts as if an import had run just before each session; the phone's own corrections are not in
the model; which spellings are words is judged by the rule above on all the text; no mail was available.

The table was made before saved words competed with the other words of their keys
([see below](#words-on-keys-that-carry-several-letters)).

## Replaying every recorded word

`python3 scripts/replay-space.py --phone-words <copy of the phone's mcphee_personal_knowledge.db>` sends every
word typed on the phone, with its recorded presses, through the app's Space check and says how often Space writes
the word that was meant. That is the word that stood there in the end, so a wrong word nobody noticed counts as
meant. The check knows what the keyboard knew when the session began: words and names saved by then, an import
as of that morning, the learned model, touch calibration, the words before this one. `--since` and `--until` choose
the days, so that a rule can be tuned on some and judged on others. `--json` writes the counts, which hold no words.
`--candidates <file>` writes one line for each word with its presses, the key centers and every candidate with the
parts of its score, for trying out rules without the app. That file is private text, so a path inside a git
repository is refused. A run takes about half a minute.

Words are counted by layout family (one key per letter, ten letter keys, other boards with merged keys) and by
what happened to them (`CLASSES` in `scripts/recorded_typing.py`). A word whose letters were fixed before Space
is replayed as if it had been typed on: the presses before the first deletion, then those for the rest of the
word, and only where the slip leaves no doubt about the rest (`typed_on`). The script also measures how many
seconds a repair costs and weighs the words that Space gets wrong now with it (method above `REPAIRS`).

The first lines tell how far to trust the rest. They compare what the replay writes, knowing only what the phone
knew, with what the recorded build wrote. On the recording of 2026-12-23 these agree for 1,160 of 1,207 words
(96.1%) in builds 112, 134 and 187. The differences come from code changed since then: run with each build's own
code, the replay agrees for 1,200, and the other 7 were typed while the keyboard held the names of contacts as
lower-case words of the user. All but one of these words were typed on merged keys. More than half of the words
typed with one key per letter come from builds 35 and 49. With their own code the replay agrees for 5,559 of
5,611 (99.1%); 27 of the others are Spaces pressed inside a word, and those builds did not record the caret.

Result of 2026-12-23 for all days, 11,093 words judged and 3,730 left out (the script gives the reasons):

| Letter keys | Words | Space writes the word | or it is offered | Right letters changed | Known words changed | Repairs for 100 words |
|---|---:|---:|---:|---:|---:|---:|
| One per letter | 7,409 | 89.3% | 95.9% | 2.5% | 0.2% | 20.8 s |
| Ten | 2,370 | 93.5% | 97.2% | 4.2% | 0.4% | 32.3 s |
| Other merged keys | 1,314 | 90.6% | 97.5% | 1.6% | 0.1% | 25.4 s |

With one key per letter, about 70 of the 96 kept words that Space would change now are typos nobody noticed (an
AI agent's reading). "Known words changed" counts only typed letters that are a word the keyboard knows. Few
repairs were timed on merged keys: on ten keys 163 taps and 23 second attempts.

## Words on keys that carry several letters

A tap on a key with several letters types the same letter of that key whichever was meant (`h` for Astra's
`y`, `u` and `h`). The letters typed then name keys and are no evidence of a word. Space weighs every word
those keys spell on the same evidence: how common it is in English and in the user's own writing
(`PersonalTypingModel.usageBits`), and the words around it. This holds for

- a saved or learned word that equals the letters typed. Until 2026-12-23 it always won, so a saved `heh`
  kept `hey` from being written on Astra. A saved word counts as used at least once.
- a word typed in capitals. On a board with one letter per key, capitals stay as typed.

A letter picked from a key's long-press popup is the letter meant. Suggestions and Space keep it in its
place and work out only the tapped letters around it, from the same keys: once a letter is picked, Space
corrects no slips in that word. So a word in no dictionary can be typed on these boards. Picking the letters
a tap does not type is usually enough: in a replay on Astra (2026-12-23) 2,281 of 2,360 uses of such words
then stayed as spelled, against 1,131 before. Picking every letter always is. The picks stay with the word
until the field is left, also when the caret moves away or a correction is undone (`TapStreamBuffer.keepWord`).

A string that taps alone may have typed is not known to be a word. No `+ word`, `+Dict` or `Keep` chip appears
for it, and sent text does not teach it, on whichever board the message went on. One picked letter is enough
to save a word, unless its keys also spell a word suggested for it. A letter that no tap types also shows that
a word was meant, so such words are still learned from sent text (`TapWordSuggester.isUndecidedWord`,
`PersonalTypingModel.TappedLetters`).
