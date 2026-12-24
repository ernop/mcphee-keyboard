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
precedence when a name shares the same letters. On combined keys a name the keys
spell exactly is listed first, but Space writes it only when the user typed a
capital mid-sentence or it scores clearly ahead of every ordinary word offered
(`ees` on C16X Local spells `Wes`; when the user's typing makes `we` or `was` as
likely, Space leaves the letters).

Enter checks the word before it as Space does, before it sends, moves to the next field
or types a new line. A correction and its new line are one edit, so Backspace right
after puts back the letters as typed. An app's own send button tells the keyboard
nothing before it sends, so the last word of a message sent with it stays as typed.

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

`python3 scripts/backfill-personal-dict.py` previews a private import from the last phone pull and
sent mail. Sent mail is whatever was fetched before;
`--gmail-sent-max N` fetches more when the private cache holds fewer than N messages, and
`--gmail-refresh` picks up newly sent mail. The script counts the latest revision per phone
message, keeps separate sends distinct and ignores duplicate closing snapshots.

`./scripts/pull-telemetry.sh` ends with `backfill-personal-dict.py --apply`, so every pull also
updates the phone (`--copy-only` leaves it unchanged). The phone receives:

- the accepted words, which replace those of the previous import. Words saved on the phone stay,
  and a word removed on the phone is not imported again unless it is saved there by hand.
- how often each known or accepted word, and each pair of them in a row, was written in sent
  mail. `PersonalTypingModel` adds these to the phone's own counts. No sentence and no rejected
  spelling is sent.

The phone rebuilds its model from one snapshot of the saved words, names and imported counts
whenever any of them changes, so a count is never dropped for a word the model does not know yet.
The first import of 2026-12-23 also learned from text typed on the computer (below); installing a
later build removes its words and counts from the phone, and the next import brings back what
phone and mail text still vouch for. Words saved or removed by hand stay.

`--remove-word WORD` and `--save-word WORD` only edit the words saved on the phone, as if done by
hand there: a removed word is not imported again, and a saved one keeps the given capitals. The
phone checks the whole request first (each removal names a saved word, each save is one word) and
then applies it in one transaction. A removal is remembered even when it arrives, by a style bundle,
before the import that would add the word.

Only phone and mail text vouches for a word or a count. The phone never records a password,
incognito or no-learning field, and sent mail went to another person. The computer's recorder logs
every key, passwords included, and records nothing that tells a password prompt from prose: a
passphrase typed with spaces reads like any sentence. Nothing typed on the computer therefore
reaches the phone; its erased-and-retyped words count only against the word erased.

The phone records a field's whole content, which can hold a reopened document or a paste. Of a
text typed in another app (the phone's own rule, so not in the app's playground or practice),
only the words the keyboard wrote in its sessions count:

- the tokens its presses typed. Letters, digits, apostrophes and hyphens build a token, and Space,
  punctuation, Enter or any other character ends it. Each press records the word before the caret
  as the keyboard knows it, which can be the word of a few presses earlier: the keyboard learns the
  word only after scoring it, and on builds before 110 it was late at 1 letter in 23 (1 in 10 when
  letters came under 100 ms apart). A recorded word must be one the presses' text ended with, now or
  at an earlier press of the same word, and never earlier than the press the last recorded word
  matched, since the word the keyboard knows only moves forward. An empty one proves nothing.
  Otherwise the editor holds text the presses did not type, and the token is not counted, so a
  pasted word, or one finished by a single tap, is not taken for typed. A word that ends the
  presses' text from inside their letters means a suggestion or correction changed the text before
  it, and only the letters after count. A token counts only if its last recorded word was the text
  at that press: a paste no key event shows can make an earlier press's word fit again, so an
  earlier one does not show the token whole. Space and punctuation record the word they read from
  the field; from the next build they do so also when auto-correct is off, and Enter does too, where
  older builds recorded the word last known. The text starts over when a swipe, the cursor keys, the trackpad, a swipe on
  Backspace, a forward delete, an inserted image, or (from the next build) a pasted clip changes the field outside the
  presses (`EDIT_EVENTS`), and at a Backspace with no token to erase, which can undo a correction.
  From the next build the keyboard also records every selection change other than the echo of its
  own keystrokes (`DOUBT_EVENTS`): a paste from the app's menu, a tap in the text, the app's own
  edit, or an echo it did not queue, which it cannot tell apart, noting whether it knew the field
  then, whether the caret is the one it knew (as a late echo's is), and whether the selection is one
  a move of its own set (a word-end move, a jump to an issue, a swipe alternative, dictation, a fix
  or rewrite, selecting the whole field), since a user's selection at the same place reads the same,
  and every restart of input in the same field, after which the app may show other text or another
  caret without reporting a selection change.
  The token being typed then, or the next one if none is, does not count, even when the words known
  after it fit, since a paste can put the same letters back. This leaves out words next to the
  keyboard's own moves and words typed while it does not know the field (before its first read,
  after a long press, typing in front of a word). Organic sessions so far record about 70 of those
  moves (29 dictations, 20 swipe alternatives, 9 rewrites, 6 chip fixes, 4 backward
  fixes, 1 panel fix, 1 word delete) against 16,644 Space and punctuation presses; jumps, word-end
  moves, spacing cleanup and typing while the field is unknown are not counted there, so the next
  build's records give the number of words left out. Builds so far record none of these, so a paste
  between presses is caught only when a later recorded word shows it. Android reports no edit that
  leaves the selection where it was, so such an edit by another app is not seen; a typed word it
  replaced then still vouches for one use of that word.
- what corrections, swipes, merges, chosen synonyms and dictation wrote (`WRITTEN_KINDS`). A whole-field
  fix records only the start of the field, so it is not one.

Each written word vouches for one use, in the first text of its session that has it. Every other word
is left out and breaks the text there, so no pair is counted across it. The import and the phone's own
model split text into words the same way (letters, digits, apostrophes and hyphens outside the spec's
links, addresses and code, with the spec's patterns matching as in JavaScript, where McPhee compiles
them: its white space, and each ASCII letter in both cases and no other letter) and use this rule; `eval/written-words-fixture.json` checks that both keep the same words. A
spelling with digits or hyphens can be a neighbor but is never imported.

On the pull of 2026-12-23 this keeps words of 1,114 texts. It leaves out 336 texts of which the
keyboard wrote nothing (about 24,000 words), about 24,000 words from 538 texts it partly wrote, and
8 practice texts. In texts holding no more letters than were typed, it keeps 98% of the words on
builds since 110 and 91% on earlier ones; in the others, 1 to 8%. On earlier builds a recorded word
contradicts the presses mostly after a Backspace past the typed letters, or where letters joined a
word already in the field. The plan's summary gives these counts under `phone_left_out`.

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
3. Accepted after 2 independent uses. Uses count as independent only when both neighboring
   words differ, because drafts are saved many times and an automatic mail repeats itself.
4. Accepted after 1 use when it has 4 or more letters and stands in the broad web frequency list
   (`scripts/data/en-30k-unverified.txt`, the rows the shipped list drops because Hunspell lacks
   them). For these the ratios in rule 2 are 10 times higher.

The numbers were chosen on spellings from the corpus of 2026-12-23 that an AI agent labelled by
hand (146 words, 109 typos), using the half that starts with a-l and checking on the other half.
On all of them the rule accepts 100 words and 9 typos; the previous rule accepted 43 and 6. Most
accepted typos have no more frequent neighbor to give them away. `overrides.json` corrects any of them.
That check counted each computer session as a use and every phone text. The labels were not kept,
so it has not been repeated on phone and mail text only. On the pull of 2026-12-23 the rule accepts
22 words and 1 name from the words the keyboard wrote; it accepted 84 words and 7 names with the
computer's text, and 125 and 5 with every phone text as well.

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

`python3 scripts/score-typed-words.py` types every word the keyboard wrote in phone texts of the
last `--days` days through the app's Space check, which knows only what was typed and sent before
that. The words are those the import counts (above); a message typed across the cutoff is in neither
part, and mail counts as known only when it was sent before the cutoff. `overrides.json` records no
dates, so it judges which spellings are words but teaches the check nothing before the cutoff. It scores words outside the dictionaries as
their own group and states how many typed words it left out, so a word the keyboard lacks lowers the
score instead of vanishing from it. Quote this score, not one over dictionary words only, when
comparing layouts or decoder changes.

Result of 2026-12-23 for the 3 days from 2026-12-20 18:34: the keyboard wrote 2,271 words in phone
texts, 2,072 scored (91.2%); left out are 154 typos, unproven spellings or single letters outside the
dictionaries, and 45 with an apostrophe, digit or hyphen. Not counted are 48 texts of which it wrote
nothing (11,716 words), 13,122 words it did not write in 67 others, and 2 practice texts. Share of
words Space leaves as typed:

| Knowledge | Classic, all | Astra, all | Astra, other words |
|---|---:|---:|---:|
| Bundled dictionaries | 99.42% | 96.86% | 0.00% |
| + accepted words | 99.76% | 97.30% | 75.00% |
| + phone text | 99.66% | 97.73% | 75.00% |
| + mail counts | 99.66% | 97.73% | 75.00% |

"Other words" are only 12 uses of 5 accepted words outside the dictionaries; 3 of the 5 could be
accepted from the earlier text. Limits: taps are at key centers with no touch errors, which favors
boards with small keys; the phone's own corrections are not in the model; which spellings are words is
judged by the rule above on all the text; no mail was available, so the last row repeats the one
before. The first result of 2026-12-23, which counted a reopened document four times, is withdrawn.

On merged keys the typed letters are one reading of the keys pressed. A saved, ignored or learned
spelling equal to them is weighed with the other readings before it is protected: another reading
that wins is written. Replayed over all 9,071 typed phone words with the 125 words the earlier import
accepted (in sample), this writes 17 to 29 more dictionary words correctly on Astra and the Arc
boards once the phone text is known, keeps every saved word on Astra and C16E Arc, and loses 2 on C15E Arc.
A saved word the dictionaries lack still counts as a common word there, so a saved `heh` still wins
over `hey`. Counting it as a rare word instead wrote 4 more dictionary words on Astra but lost 8 of the
102 uses of saved words; that was not taken. An accepted word that displaces a common word this way
belongs in `exclude` in `overrides.json`.
