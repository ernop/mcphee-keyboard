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
spell exactly is weighed against the other words (see "How the word is chosen"):
`ees` on C16X Local spells `Wes`, and gives `was` for somebody who writes that often.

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
neighboring words or a linked undo of an automatic correction. A retained manual
correction to a verified spelling blocks promotion. Retained automatic
corrections of the spelling must be fewer than the sessions whose recorded text
contains it (sent drafts and unsent closing text): each kept correction counts
as evidence of a typo. In the recording of 2026-12-20 this blocked no spelling
that would otherwise be learned. Rebuilding the model never treats its own
candidates as explicit saves. A word the user removed is not learned again until
the user saves it (`PersonalKnowledgeSnapshot.removedWords`), although the sent
text still contains it. Tap never offers an ignored word; typed, it stays as it
is. Swipe leaves out ignored spellings of the contact and learned lists and
still offers an ignored word of the dictionary.

One rule writes a word, whichever way it was typed (`UserOverlay.formOf`): as the user saved it,
else as the user's own texts or accepted corrections show it, else as a contact's name is written,
else as in the dictionary. A contact does not respell an ordinary word with its letters (`will`).
The start of a sentence adds a capital to any of these forms except a word with a capital further
in (`iPhone`). The tap and swipe engines get saved words and contacts' names from the personal store
alone, both at once (`SwipeEngineCoordinator.updateKnowledge`), so it does not matter whether the
engines or the store are ready first. The checker keeps lowercase keys only and hands no words on.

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

The saved words, names, typo fixes, rules and counts are one database on the phone. If SQLite finds it
damaged, the file stays, as `databases/mcphee_personal_knowledge.damaged-<ms>.db`; Settings lists it,
and the keyboard goes on with a new one. The next import brings back the accepted words and the
counts. What was saved by hand is only in the kept file.

`--remove-word WORD` and `--save-word WORD` only edit the words saved on the phone, as if done by
hand there: a removed word is not imported again, and a saved one keeps the given capitals. The
phone checks the whole request first (each removal names a saved word, each save is one word) and
then applies it in one transaction. A removal is remembered even when it arrives, by a style bundle,
before the import that would add the word.

Only phone and mail text vouches for a word or a count. The phone never records what is typed in a
password, incognito or no-learning field, nor since telemetry schema v9 in a number field, and sent mail
went to another person. The computer's recorder logs
every key, passwords included, and records nothing that tells a password prompt from prose: a
passphrase typed with spaces reads like any sentence. Nothing typed on the computer therefore
reaches the phone; its erased-and-retyped words count only against the word erased.

The phone records a field's whole content, which can hold a reopened document or a paste. Of a
text typed in another app (the phone's own rule, so not in the app's playground or practice, and not
in a number field), only the words the keyboard wrote in its sessions count:

- the tokens its presses typed. Letters, digits, apostrophes and hyphens build a token, and Space,
  punctuation, Enter or any other character ends it. Each press records the word before the caret
  as the keyboard knows it, which can be the word of a few presses earlier: the keyboard learns the
  word only after scoring it, and on builds before 110 it was sometimes late, more often when letters
  came quickly. A recorded word must be one the presses' text ended with, now or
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
  after a long press, typing in front of a word). The recording so far holds few of those moves beside
  the presses of Space and punctuation, but it does not show jumps, word-end
  moves, spacing cleanup and typing while the field is unknown, so the next
  build's records give the number of words left out. Builds so far record none of these, so a paste
  between presses is caught only when a later recorded word shows it. Android reports no edit that
  leaves the selection where it was, so such an edit by another app is not seen; a typed word it
  replaced then still vouches for one use of that word.
- what corrections, swipes, merges, chosen synonyms and dictation wrote (`WRITTEN_KINDS`). A whole-field
  fix records only the start of the field, so it is not one. Of a dictation the words are left out that the
  recognizer showed and never finished (`words_in_doubt`, since telemetry schema v11): they may be misheard.

Each written word vouches for one use, in the first text of its session that has it. Every other word
is left out and breaks the text there, so no pair is counted across it. The import and the phone's own
model split text into words the same way (letters, digits, apostrophes and hyphens outside the spec's
links, addresses and code, with the spec's patterns matching as in JavaScript, where McPhee compiles
them: its white space, and each ASCII letter in both cases and no other letter) and use this rule; `eval/written-words-fixture.json` checks that both keep the same words. A
spelling with digits or hyphens can be a neighbor but is never imported.

The plan's summary says under `phone_left_out` how many texts and words this leaves out. On the pull of
2026-12-23 it kept nearly every word of the texts that hold no more letters than were typed, somewhat
fewer on builds before 110, and next to none of the others. On earlier builds a recorded word
contradicts the presses mostly after a Backspace past the typed letters, or where letters joined a
word already in the field.

### Which phone text was entered

The layout optimizer needs whole sentences, so it uses a session's text whole or not at all. When a
session ends, the phone records all the text its field holds (`final_text`), which may be a document
written long before. `session_texts` in [`scripts/word_evidence.py`](../scripts/word_evidence.py) says
which text was entered in a session. The import and the score of every typed word do not use it: they
count single words, as above, also those typed into a reopened document.

- Since telemetry schema v9 the app measures it: `entered_text`, valid where `entered_text_basis` is
  `measured`. Sessions with an `unknown:` basis or a `content_withheld` reason are left out.
- A session from before v9 counts when its text, white space at both ends aside, is no longer than
  what its recorded events can leave in an empty field; one character more and it is left out whole.
  Typed characters and Enter add their length, and Backspace and Del take one away, never below 0. A
  swiped word adds its length and one space, and a correction the difference it made. A tapped
  suggestion may add one space more, and a predicted word or dictated text two.
- A session from before v9 is left out when text of unrecorded length was put in: a paste, a snippet,
  a return from Writer, an AI edit, "fix all" or an undo.
- Text typed in this app itself (Trainer, playground) or in a number field never counts.

The optimizer prints how many sessions and words it used and left out, and why. On the pull of
2026-12-23 most of those left out are longer than their events account for.

This was checked there against the app's own snapshots of the field during typing, which some sessions
have. The sessions used held no earlier text at the end, with one possible exception. Nearly all of those
left out as too long did hold some, and the few others were probably typed whole.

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
hand, using the half that starts with a-l and checking on the other half. The rule accepts many more
of the words than the previous one did, and a few more of the typos. Most accepted typos have no
more frequent neighbor to give them away. `overrides.json` corrects any of them. That check counted
each computer session as a use and every phone text. The labels were not kept, so it has not been
repeated on phone and mail text only. From the words the keyboard wrote the rule accepts far fewer
than it did with the computer's text or with every phone text.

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

## How the word is chosen

At Space, at the marks `. , ! ? ; :` and at Enter the keyboard writes the word that was most likely meant. Every word
that could be meant gets one number, the sum of weight times evidence, and the highest wins. The letters typed are one
of these words, and another one takes their place only when its number is higher by the *lead* (1.0). No other margin
decides, and being a word already does not exempt a string.

**The row of suggestions says beforehand what Space will write.** Both ask one function, `TapWordSuggester.decide`, with
one input, a `WordQuestion`: the letters, the word before them, the presses, and what the field and the settings allow.
The answer, a `WordDecision`, holds the word to be written and the row, so the two cannot differ:

- When another word takes the place of the letters, it stands first in the row, on a filled blue chip, and the letters
  stand second, unless they only name keys. When the letters stay, nothing is marked and the words keep the order the
  scorer gives them, also when that puts another word than the letters first.
- The keyboard keeps the answer the row shows. Space uses it when its own question is equal: the same letters, presses
  and word before. When Space comes before the row has caught up with the last letter, it works out the answer by
  itself. So nothing is worked out twice, and a mark that is shown is what gets written, also when the learned words
  were loaded anew in between.
- Both can only be about the same word if the keyboard takes note of every key, chip, paste and move of the caret. The
  tests go through runs of these (`FieldTypingTest`) and check that every function that edits the text reports it
  (`WordEndWiringTest`). The replay below cannot show such an error: it makes both questions from one recording.

The Harper grammar check used to have a say in close calls, for Space alone. On the recorded words it changed next to
nothing, made nothing better, and let the row and Space differ, so it was removed.

The rule is [`MeantWord.kt`](../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/MeantWord.kt), and all its numbers
are in [`meant-word-rule.json`](../app/src/main/assets/meant-word-rule.json): the weights, one set for boards with one
letter per key and one for boards with several, how far presses land from their key, what each estimate of a word's
odds counts for, the lead, and the days whose words the numbers come from. `scripts/fit-meant-word.py` writes
that file (below).

**The words that could be meant** are

- the letters typed;
- what the scorer finds (`TapWordSuggester`, which also orders the suggestion row): words of the same keys, words near
  the presses, common slips, missed apostrophes, missed Spaces, names, corrections the user made before;
- the words nearest to the presses among the general ones and among those the user saved or wrote at least twice, with
  as many letters, two of them swapped, one press too many or one letter missed (`NearestWords.kt`);
- pairs of words, for a Space that was missed or pressed too high, on a letter.

**The evidence** (`Evidence` in `MeantWordRule.kt`):

- *The presses* (`TouchChances.kt`, `PressReading.kt`): how likely they are when the letters of this word were meant.
  Presses spread round the place where the user presses each key ([its aim point](KEY-BORDERS.md#learning-the-aim-points),
  the same as for the borders between the keys), by 2.65% of the board's width across and 15% of a row's height down, on
  every layout; 2% land anywhere. When the place of a press is not known (the caret was moved,
  for example), its key still is: the chance that a press meant for one letter falls on that key, from the same spread,
  takes its part.
- *Slips*: two letters swapped, a press too many, a letter missed, all of these for each letter typed, and a press for
  the Space that landed on a letter above it.
- *The odds of the word* after the one before it (`WordOdds.kt`): one mixture of six estimates. How often the user
  wrote this pair of words counts for 10%, how often this word 28%, the pair in general English 25%, the word in general
  English 34%, being listed without a known frequency 1%, and how word-like the spelling is 3%. The word before is the
  last one in the same sentence, past digits and brackets. The start of a sentence counts as a word of its own in the
  user's pairs, except in the pairs imported from mail, which have no starts.
- *The letters typed*: that they are what was typed, and for a string no list has how long it is and how word-like.
- That the word is *two words*, or *a person's name*.
- *The scorer's opinion*: its first, second or a later place, and how far behind the first one the word is.

**Apostrophes and quote marks** come from the same key. Round a word they are no part of it: `'house'` is decided like
`house`, unless the word is one that is written with an apostrophe (`dont'`, `don't`). Further in, the last one divides
the word. What stands in front of it is decided like any other word, so `technology's` stands as firmly as `technology`,
and gets the same form (`McPhee's`). Behind it stands one of the endings that any word may have, `s`, `d`, `ll`, `re` or
`ve`, with as many letters as were pressed there; how likely each of them is comes from the listed words that have it.
Other letters behind it are as likely as the spelling goes on like that (`rock'n'roll`). The words that are listed with an
apostrophe (`don't`, `o'clock`) are weighed as well.

**What stays as it is, whatever the evidence**

- letters that were put back in this field after a change, or tapped in the row as typed, whatever word they are and
  with the capitals they have. Letters that only name keys and spell no word are worked out again: another word was
  meant, or only the Space was too much;
- letters picked from a key's popup, each in its place; around them no slip is corrected;
- words that came into the text in one piece: by a chip, a swipe or dictation, with a paste, a saved phrase or snippet,
  a fix, or a text of the AI writer, also when the caret comes back to them later;
- words with no letter typed here: what stood in the field when it was entered, and what the app puts in by itself, by
  its own menu for example. The row offers other words for them, and only a tap changes them;
- words in capitals, and capitals inside a word. Where taps only name keys, the letters are still worked out and the
  capitals stay;
- a word the user saved, typed exactly on a board with one letter per key; only its capitals are restored. The same for
  a personal form (`w/o`);
- a word on the ignore list. It is also never written for other letters nor offered, not even as one of two words or
  as the next word;
- an apostrophe that was typed between letters: only words that have one can take their place;
- strings without a letter, and letters that touch a digit, a `_` or an accented letter: they are a piece of something
  longer (`1990s`, `mañana`);
- anything when auto-correct is off or the field does not allow it;
- with the caret inside a word: what stands behind the caret, and what stands before it unless every letter of that was
  typed here.

Always written: a saved shorthand that is set to expand by itself (the row marks it too, also one that ends in a mark,
as `w/` does), and `I` for `i`. Never written for other letters: words the dictionary only accepts and never suggests
(`!`; keys that only spell one are worked out like any others), known typos of the word list, and spellings that are only
recognized when typed exactly (on keys with several letters, by their keys) until the user has written them twice: from
then on they count among the user's own words. A name typed by its letters gets its spelling (`obrien`, `O'Brien`),
except where the letters are an ordinary word. In the casual profile `i` and names stay as they are typed.

**Taking a change back** is one tap, for a real word as for any other string:

- before Space, on the letters in the row, beside the marked word;
- after Space or a mark, on `↶` and the letters, left of the next words. The Space or mark stays, so typing goes on. The
  chip is there until the next key. After a line break there is none, because a second line break could send the text of
  a web page; nor is there one for letters that only name keys;
- after Space, a mark or a line break, on Backspace or Undo. They take the Space, mark or break away too, so that more
  letters can follow.

From then on these letters stay in this field, however often they are typed, also within quote marks (`KeptWords`), unless
they only name keys and spell no word.

**What the keyboard knows of the typing in a field** is in one place, `FieldTyping.kt`: the press behind each letter, the
words that came in one piece, the letters that stay, and the answer the row shows. The service only reports what happens
and hands over the text it reads. When another field starts, the answer of the row is forgotten. How the words of a field
got there is kept for the way back to it, unless its text is private, and letters that stay count from then on as put in
whole: they stay where they stand, and are worked out again when they are typed again. When the layout is switched inside
a word, the places of its presses are forgotten, since they belong to the keys of the other layout; the letters count from
then on as pressed somewhere on their keys.

An app may report the caret only after more letters were typed, and such a report looks the same as one of another place.
The letters typed before each report are therefore kept until the text shows whether the word at the caret goes on from
them (`TapStreamBuffer.loseCaret`).

**The phone records how each word was decided**, from version 10 of its database on: in `rule_json`, on the row in
`key_events` of the Space, mark or Enter that ended the word, or on the row in `correction_events` of the tapped
suggestion. It holds the version of the numbers (the first 12 digits of git's name for `meant-word-rule.json`), what
stands when the letters are left, the likeliest other word, how far that one was ahead of the letters with the lead taken
off (above 0 it is written), and the chance that the word chosen was the one that was meant (`RuleVerdict`). It is empty
where the rule was not asked. A field whose text may not be stored has no such rows.

The chance means what it says, also on days the weights do not come from: where it is 70 to 80%, the word chosen was
the meant one about that often, and the same holds up to 99%. Most words have a chance above 99%, and hardly any of
these is wrong.

**What was measured** on the words recorded from 2026-12-11 to 2026-12-23, replayed with the old and the new rule (next
sections). An AI agent had two independent readers label what was meant for the doubtful ones and for some others drawn
at random; for the rest it is what stood there in the end. For the new rule each fifth of the days is judged by
weights from the other days, and the later days by weights from the days before. `fit-meant-word.py` prints the figures;
they are counts of private typing, so they do not stand here. They show:

- On boards with one letter per key the new rule writes less than half as many wrong words as the old one, on boards
  with several clearly fewer. The later days alone show the same.
- What it gains are mistakes that used to stay. About as many words that were typed right are changed as before, and
  more mistakes than before become another wrong word.
- Most of the words typed right and changed are in no dictionary (short forms, names of things, playful spellings) and
  have a common word one slip away. The others are known words next to a commoner one, some of them different only by
  an apostrophe. Not all of them were read by somebody, so some may be mistakes that were not noticed. Saving such a
  word settles it on boards with one letter per key.
- Without anything learned about the user, as on a new phone, more words are wrong, but far fewer than with the old rule.

Tried and left out, because the words of other days came out no better: the user's own sequences of three words, a
mixture for each kind of context, a second look once the next word is typed, finer models of the touches, one spread
for each family of layouts, signs of deliberate typing, earlier corrections as evidence of their own, and counting an
unknown string from its first use. How often the user wrote the letters typed is no evidence of its own either, beside
its part in the odds: it gave hardly any more right words, and with nothing learned about the user it changed more words
that were typed right.

**Chosen by hand**, not fitted, are

- *the lead*, 1.0. It says how sure the rule must be before it replaces what was typed. It was compared with 0, 0.5, 1.5
  and 2.0, by weights of other days. A lower lead leaves a few words fewer wrong on boards with one letter per key, but
  changes more that were typed right. A higher one changes fewer of these and leaves many more mistakes. 1.0 was taken
  because a right word that changes is worse than a mistake that stays;
- *the share of presses that land anywhere*, 2%;
- *how many words are weighed*: of those nearest to the presses 30 with as many letters, 8 with two of them swapped, 15
  with a press too many and 15 with a letter missed, and the 12 nearest pairs, made of the 5 best halves at each place.
  With four times as many of each nothing is written differently;
- *how far behind* the best one the score of a word counts: up to 12. Without this bound as many words are right, but
  the chances fit a little worse;
- a few constants in the models of spellings and presses, which stand in the source (`GeneralWords.kt`,
  `TouchChances.kt`, `PressReading.kt`).

### Fitting the rule again

After more typing, pull the phone's data and copy its `mcphee_personal_knowledge.db`, then:

```bash
python3 scripts/fit-meant-word.py --phone-words <copy of mcphee_personal_knowledge.db> --truth <file of meant words> \
  --later QWERTY=<day> --later <day>
```

It replays the words twice (`replay-space.py` below): first to measure how far presses land from their keys and what
each estimate of the odds should count for, then, with these, for the evidence of every word that could be meant. The
weights are those that make the words that were meant most likely (softmax regression with a small penalty). It prints
the figures of the rule so far and of the new weights, judged as above, and writes `meant-word-rule.json`. `--later`
names the days for the second kind of figures; QWERTY stands for the boards with one letter per key. It takes about
three minutes and needs Python 3.12 or later and what the build needs.

- **Labels first.** A wrong word that Space wrote and nobody noticed counts as meant, so a fit without a file for
  `--truth` learns the rule's own mistakes. The doubtful words to have read are those where the replay writes something
  else than what stood there in the end, words left as typed that no list has, and words changed afterwards. The file
  used so far also has others, drawn at random, to see how often an undoubtful word is wrong.
- The numbers chosen by hand (above) are not fitted. The lead and the share of stray presses are kept from the file.
- A new kind of evidence goes into `Evidence`, with any weight in the file for the first run.
- Then `./scripts/build.sh`. Words that are nearly as likely as each other can swap places, so the made-up recording
  (`SpaceReplayTest`) and a few single words in other tests can need another look; the test of listed names
  (`CertainWordsTest`) says whether names typed exactly still stand.

## Scoring every typed word

`python3 scripts/score-typed-words.py` types every word the keyboard wrote in phone texts of the
last `--days` days through the rule above. For the words of a text the rule knows what had
been typed on the phone, corrected by hand and sent as mail when that text was begun: no word is
scored with knowledge of itself or of later text. The words are those the import counts (above); a
message begun before the period is not scored. `overrides.json` records no dates, so it judges which
spellings are words but teaches the rule nothing. The script scores words outside the dictionaries as
their own group and states how many typed words it left out, so a word the keyboard lacks lowers the
score instead of vanishing from it. Compare layouts or decoder changes by this score, not by one over
dictionary words only.

The score is given for the bundled dictionaries alone, and then with the accepted words, the phone's text and the mail
counts added one after the other. For the 3 days before 2026-12-24 Space leaves nearly every word as typed on Classic,
as with the rule before. On Astra it leaves a little fewer, but more than with the rule before. What was learned from the
user helps on both. Limits: taps are at key centers with no touch errors, which favors boards with small keys;
the rule's weights come from these days too; the phone's own corrections are not in the model; which
spellings are words is judged by the evidence above on all the text; no mail was available then.

## Replaying every recorded word

`python3 scripts/replay-space.py --phone-words <copy of the phone's mcphee_personal_knowledge.db>` sends every
word typed on the phone, with its recorded presses, through the rule above and says how often Space writes the word
that was meant. A run takes less than a minute. The report and `--json` hold counts only. `--candidates`
and `--differing` write typed text, so a path inside a git repository is refused.

**The word that was meant** is the one that stood there in the end, so a wrong word nobody noticed counts as
meant. That is often so: most words that had stayed as typed and that Space changed in the first version of this
replay were typing mistakes nobody had noticed (read by an AI agent on 2026-12-23). `--truth <file>` puts that
right for the words somebody has read. It is a private file with a JSON line for each of them:

- `session`, `ts` and `typed` name the word as in the file of `--candidates`;
- `accepted` lists the words that count as right;
- `kind` is `right`, `slip` (a typing mistake), `keys` (the right keys of a merged layout, which show other
  letters), `reworded` (another word was put in its place later) or `unclear`. Unclear words are left out.

The report says how many words were judged by the file and how many by what stood there in the end.

**What the keyboard knew** is only what it could know when the word was typed:

- the words before it, and from the phone's own records what it had learned about words and touches when it last
  read them (at the start of a session, at most once a minute). What each press was meant for is worked out from the
  recorded typing up to then ([the rule](KEY-BORDERS.md#what-a-press-was-meant-for)), also for builds that did not store
  it, and the aim points are learned as the phone learns them;
- the words and names saved or ignored on the phone, each from then on. Without `--phone-words` they are unknown;
- an import from the computer as of that morning: the text typed on the phone and the words corrected by hand
  until then, and mail from when it was sent. Mail without a time is left out. `overrides.json` keeps no dates,
  so it counts from its last change on and is unknown before.

The report says how much of this there was. On the recording of 2026-12-23 no word had mail or `overrides.json`
behind it: no mail was stored that the import can read, and the list was last changed after the last word.

**To compare two rules**, run the replay with each of them:

- `--since` and `--until` choose the words to judge, so that a rule can be tuned on some days and judged on others.
  A layout family can have its own day: `--since QWERTY=2026-12-17 --since 'ten keys=2026-12-21'`. Boards with
  merged keys came into use on 2026-12-18, ten keys on 2026-12-19. Most words on the other merged boards
  were typed on 2026-12-19, so no day divides those fairly.
- `--candidates <file>` writes every word with all that Space weighed for it, for trying out rules without the app.
- `--against <file>` compares this run with the file that another one wrote with `--candidates`, on the words in
  both. It counts by layout family and class the words won and lost, apart for letters that were right and that
  Space changed and for mistakes that it did not correct, and says how often chance alone splits as many words at
  least as unevenly (exact two-sided sign test). `--differing <file>` writes these words, to be read.

**How far to trust it.** For builds that chose by the rule, the first lines of the report compare what today's code
writes, knowing only what the phone knew, with what the build wrote. Where `rule_json` was recorded by the same version of
the rule, they also say for how many words the likeliest other word is the same and how far the margins are apart. That
shows an error in the replay before it changes a word. Not compared are words typed with corrections switched off or on a
screen whose width is not recorded, words with letters that came into the text in an unknown way, and suggestions tapped
inside a word; the report counts them. No typing on a build that chose by the rule is recorded yet. The same comparison
was made on 2026-12-23 for the rule before: run with each build's own code, the replay wrote the same for nearly every
word typed on builds 35, 49, 112, 134 and 187 (`SpaceReplayTest.kt` fitted into
private copies of these builds; the repository has no script for it). In every build of the app `SpaceReplayTest.kt` also
answers a small made-up recording, which `test_replay_space.py` makes.

Words are counted by layout family (one key per letter, ten letter keys, other boards with merged keys) and by
what happened to them (`CLASSES` in `scripts/recorded_typing.py`). A word whose letters were fixed before Space
is replayed as if it had been typed on: the presses before the first deletion, then those for the rest of the
word, and only where the slip leaves no doubt about the rest (`typed_on`). In a few of these words the first
letters had no slip after all.

A word that Enter ended counts like one before Space, from the first build on whose Enter checks the word
(`ENTER_CHECKS_FROM`). Older builds left it, and so does Enter in a field for addresses; of such a word only the
decision that the phone recorded is compared. From the same build on a mark from a popup ends a word as well, and
letters typed directly in front of another word are a word of their own.

**What a wrong word costs** is measured on the recording: the extra seconds of a tapped suggestion and of a fix
after Space, only at words that Space gets wrong (the method stands in the script under "what repairs cost"). The
range in brackets holds 95% of the results when as many repairs and words are drawn anew from the recorded ones.

The report has a line for each family of boards: how often Space writes the word that was meant, how often that word is
at least offered, how many right letters and how many known words are changed, and the seconds of repairs for 100
words. On the recording of 2026-12-24 Space writes the word clearly more often than with the rule before, on every
family, and repairs take half the time or little more. The numbers of the rule come from the same words, which favors
it a little (see "How the word is chosen" for days they do not come from).

"Known words changed" counts only typed letters that are a word the keyboard knows. The seconds on merged keys are
rough, because they rest on few words fixed after Space.

Not measured:

- the words left out and those never finished, a good part of all letters typed. They can hold more mistakes
  than the others;
- how many overlooked mistakes Space leaves alone too, as long as no file for `--truth` covers them;
- what would have been typed next, had Space written something else;
- words that were swiped or dictated, and typing in number fields and in the keyboard's own app;
- how the rules would do for anybody else: this is one person's typing.

### What `--candidates` writes

One JSON line for each judged word:

- `session`, `ts` (the time of the key or tap that ended the word) and `typed` name the word in every file about
  it. `class`, `family`, `layout` and `build` say what became of it and where it was typed.
- `meant` is the word that stood there in the end. `accepted` holds the words that count as right, and `truth`
  their kind in the file of `--truth`, or null when they come from the text.
- `before` is the text before the caret, the typed letters included; `previous` the word before; `boundary` the
  key that ended the word; `taken_back` the letters that stay in this text, because they were given back after a change
  or tapped as typed.
- `presses` has the place of each press in units of keys, `slid` when the finger came from another key, `chosen`
  when the letter was picked with a long press. `centers` is where each key is taken to be pressed.
- `written` is what Space writes, `row` the suggestions shown before it.
- `candidates` are the words that could have been meant, each with its `number` (the lead already taken from all but
  the typed letters), the highest first, and the `evidence` behind it by the names of `meant-word-rule.json`, where
  zeros are left out. The list is empty when the letters stand whatever the evidence.

## Words on keys that carry several letters

A tap on a key with several letters types the same letter of that key whichever was meant (`h` for Astra's
`y`, `u` and `h`). The letters typed then name keys, and that they spell a word says little. These boards have
weights of their own (see "How the word is chosen"), by which Space weighs every word of those keys and the words
one slip away. This holds for

- a saved or learned word that equals the letters typed. Until 2026-12-23 it always won, so a saved `heh`
  kept `hey` from being written on Astra.
- a word typed in capitals. On a board with one letter per key, capitals stay as typed.

A saved word not yet typed on the phone can therefore lose to a commoner word of the same keys. It stays on
offer, and every use counts, also one tapped in the row: most words saved on the phone, typed with exact taps
on ten letter keys at the start of a text, are written at once, and the others after some more uses. An
accepted word that displaces a common word belongs in `exclude` in `overrides.json`.

A letter picked from a key's long-press popup is the letter meant. Suggestions and Space keep it in its place
and work out only the tapped letters around it, from the same keys: once a letter is picked, Space corrects no
slips in that word. So a word in no dictionary can be typed on these boards. Picking the letters a tap does
not type is nearly always enough. Picking every letter always is. The picks stay with the word, also when the
caret moves away, another letter of the word is changed, a correction is undone or the field is left and
entered again; only a private field forgets them once it is left (`TapStreamBuffer`).

A word put in by a chip, a swipe, dictation, a saved phrase, shortcut or snippet, a clip, a paste or Writer is the
word meant, so Space leaves it as it is, also when taps alone could have typed its letters. An ending typed directly
behind it is typed letters behind that word: Space may correct those and keeps the others. When the caret comes back
to a finished word, the strip offers the other words of its keys, since Space may have written the wrong one.
Space never writes those; only choosing one changes the word.

A string that taps alone may have typed is not known to be a word. No `+ word`, `↶`, `+Dict` or `Keep` chip appears
for it, and sent text does not teach it, on whichever board the message went on. One picked letter is enough
to save a word, unless its keys also spell a word suggested for it. A letter that no tap types also shows that
a word was meant, so such words are still learned from sent text (`TapWordSuggester.isUndecidedWord`,
`PersonalTypingModel.TappedLetters`). The import from the computer follows the same rule: a spelling that taps
alone may have typed on the board of its message shows nothing about that word, unless the bundled word lists
have it. The audit lists a word with no other evidence under `only_key_letters`, and `as_key_letters` counts
such uses of every word (`TappedLetters` in `scripts/backfill-personal-dict.py`).

What Space does here, the marks `. , ! ? ; :` do too, tapped or picked from a held key, and so does Enter. Enter writes
the last word first and then breaks the line, searches or sends. Where the field may show only half of that word after
the change, Enter does nothing more, a notice says so, and the next Enter takes the text as it stands. Backspace right
after a line break gives the typed letters back, as after Space; what was sent cannot be taken back. An app's own send
button tells the keyboard nothing before it sends, so the last word of a message sent with it stays as typed. Until
2026-12-23 Enter left the last word as its keys' letters. No key changes a word with no letter typed in this field; that
one was typed here is still known when the touches are forgotten because the keyboard was hidden or the field was left in
between. A picked or dictated word, a saved phrase, a paste, a draft or what a search box filled in goes out as it is. In
address and e-mail fields and in private text Enter corrects no slips either; there it only works out letters that name
keys, around picked ones too (`WordEnd.Enter`). A text is private because of its field, or because a private clip, a
private snippet or words dictated in such a field stand in it. Some apps begin their input anew at every
change of the text, which closes the connection right after the word is written. Enter then waits and acts as soon as the
same field shows that word before the cursor, or a notice says that it was skipped (`HeldEnter`).

With the cursor directly in front of another word, Space, a mark or a line break ends the letters before the
cursor as a word of their own, if all of them were typed there. A word that was there before, swiped or pasted
is parted as it stands, and sending changes no part of a word (`WordEnd.wordBefore`). The row is about these letters
too: it marks what Space makes of them, and a tap in it replaces them alone (`FieldTyping.wordAt`). With the cursor
inside a word, also one whose first letters were deleted and are typed anew, the row is about the whole word, for a tap
to replace it, and marks nothing. Space there still works out the letters before the cursor if they were all typed there.
