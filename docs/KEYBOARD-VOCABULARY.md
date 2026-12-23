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
never treats its own candidates as explicit saves. Neither tap nor swipe offers
an ignored spelling from the contact or learned lists. A bundled dictionary word
stays available in both even when ignored.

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

The computer's recorder also sees passwords. A word alone on its line, or alone between tabs, is
therefore never evidence, never counted and never sent.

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

Result of 2026-12-23 for 3 days: 30,861 words typed, 29,079 scored (94.2%); left out are 899 with an
apostrophe and 883 typos or unproven spellings. Share of words Space leaves as typed:

| Knowledge | Classic, all | Astra, all | Astra, other words |
|---|---:|---:|---:|
| Bundled dictionaries | 99.38% | 96.03% | 15.17% |
| + accepted words | 99.70% | 96.44% | 57.30% |
| + phone text | 99.67% | 96.76% | 57.02% |
| + computer and mail counts | 99.67% | 97.08% | 57.30% |

"Other words" are 356 uses of 49 accepted words outside the dictionaries; 23 of the 49 could be
accepted from the earlier text. Limits: taps are at key centers, no touch errors; the phone's own
corrections, learned from telemetry, are not in the model; which spellings are words is judged by the
rule above on all the text; mail counts as known beforehand because the cutoff does not apply to it.
