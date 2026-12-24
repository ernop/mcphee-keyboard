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

One rule writes a word, whichever way it was typed (`UserOverlay.formOf`): as the user saved it,
else as the user's own texts or accepted corrections show it, else as a contact's name is written,
else as in the dictionary. A contact does not respell an ordinary word with its letters (`will`).
The start of a sentence adds a capital to any of these forms except a word with a capital further
in (`iPhone`).

`python3 scripts/backfill-personal-dict.py` previews a private import from the computer's
typing records, the last phone pull and sent mail. Sent mail is whatever was fetched before;
`--gmail-sent-max N` fetches more when the private cache holds fewer than N messages, and
`--gmail-refresh` picks up newly sent mail. The script counts the latest revision per phone
message, keeps separate sends distinct and ignores duplicate closing snapshots.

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
   neighboring words differ, because drafts are saved many times.
4. Accepted after 1 use when it has 4 or more letters and stands in the broad web frequency list
   (`scripts/data/en-30k-unverified.txt`, the rows the shipped list drops because Hunspell lacks
   them). For these the ratios in rule 2 are 10 times higher.

The numbers were chosen on spellings from the corpus of 2026-12-23 that an AI agent labelled by
hand (146 words, 109 typos), using the half that starts with a-l and checking on the other half.
On all of them the rule accepts 100 words and 9 typos; the previous rule accepted 43 and 6. Most
accepted typos have no more frequent neighbor to give them away. `overrides.json` corrects any of them.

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
computer) through the app's Space check, which knows only what was typed before that. It scores words
outside the dictionaries as their own group and states how many typed words it left out, so a
word the keyboard lacks lowers the score instead of vanishing from it. Quote this score, not
one over dictionary words only, when comparing layouts or decoder changes.

**The script does not yet separate typed text from text that was already in the field.** The phone
records a field's whole content, so one reopened document of 5,600 words entered the first result
(2026-12-23) four times with 84 taps. That result is withdrawn. The figures below leave out field texts
with more than 3 letters per tap, dictated ones excepted; that filter was applied by hand and is not in the script.

Result of 2026-12-23 for 3 days: 8,330 words typed, 7,690 scored (92.3%); left out are 437 typos or
unproven spellings and 203 with an apostrophe. Share of words Space leaves as typed:

| Knowledge | Classic, all | Astra, all | Astra, other words |
|---|---:|---:|---:|
| Bundled dictionaries | 99.71% | 96.10% | 10.45% |
| + accepted words | 99.88% | 96.61% | 79.10% |
| + phone text | 99.83% | 97.10% | 76.12% |
| + computer counts | 99.84% | 97.17% | 76.12% |

"Other words" are only 67 uses of 31 accepted words outside the dictionaries; 19 of the 31 could be
accepted from the earlier text. Limits: taps are at key centers with no touch errors, which favors
boards with small keys; the phone's own corrections are not in the model; which spellings are words is
judged by the rule above on all the text; no mail was available.

The table was made before saved words competed with the other words of their keys (next section).

## Words on keys that carry several letters

A tap on a key with several letters types the same letter of that key whichever was meant (`h` for Astra's
`y`, `u` and `h`). The letters typed then name keys and are no evidence of a word. Space weighs every word
those keys spell on the same evidence: how common it is in English and in the user's own writing
(`PersonalTypingModel.usageBits`), and the words around it. This holds for

- a saved or learned word that equals the letters typed. Until 2026-12-23 it always won, so a saved `heh`
  kept `hey` from being written on Astra. A saved word counts as used at least once.
- a word typed in capitals. On a board with one letter per key, capitals stay as typed.

A saved word not yet typed on the phone can therefore lose to a commoner word of the same keys. It stays on
offer, and every use counts. In a replay on Astra (2026-12-23) Space wrote 125 of 132 later uses of words
already saved, against 128 before, and 59 more dictionary words of 37,865. Counting a save as anything from
0.3 to 5 uses changed the words written correctly by at most 7 of 42,182. Words saved but not yet used were
later used less often than one use predicts, so a save counts as no more than that.

A letter picked from a key's long-press popup is the letter meant. Suggestions and Space keep it in its
place and work out only the tapped letters around it, from the same keys: once a letter is picked, Space
corrects no slips in that word. So a word in no dictionary can be typed on these boards. Picking the letters
a tap does not type is usually enough: in a replay on Astra (2026-12-23) 2,281 of 2,360 uses of such words
then stayed as spelled, against 1,131 before. Picking every letter always is. The picks stay with the word
until the field is left, also when the caret moves away, another letter of the word is changed or a correction
is undone (`TapStreamBuffer`).

A word put in by a chip or a swipe is the word meant, so Space leaves it as it is, also when taps alone could
have typed its letters. When the caret comes back to a finished word, the strip offers the other words of its
keys, since Space may have written the wrong one. Space never writes those; only choosing one changes the word.

A string that taps alone may have typed is not known to be a word. No `+ word`, `+Dict` or `Keep` chip appears
for it, and sent text does not teach it, on whichever board the message went on. One picked letter is enough
to save a word, unless its keys also spell a word suggested for it. A letter that no tap types also shows that
a word was meant, so such words are still learned from sent text (`TapWordSuggester.isUndecidedWord`,
`PersonalTypingModel.TappedLetters`).
