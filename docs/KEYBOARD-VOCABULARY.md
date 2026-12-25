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

Each written word vouches for one use, in the first text of its session that has it. So a word counts as often
as it stands in the texts, whether its letters were touched, read while it was typed, corrected or picked: a
correction adds no use of its own. Every other word is left out and breaks the text there, so no pair is counted
across it. The import and the phone's own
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
   (`app/src/main/assets/en-30k-unverified.txt`, the rows the shipped list drops because Hunspell
   lacks them). For these the ratios in rule 2 are 10 times higher.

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

At Space, at the marks `. , ! ? ; :` (on keys with several letters at every mark that cannot belong to a word) and at
Enter the keyboard writes the word that was most likely meant. Every word that could be meant gets one number, the sum
of weight times evidence, and the highest wins. The letters typed are one of these words, and another one takes their
place only when its number is higher by the *lead* (1.0). Being a word already does not exempt a string. The lead speaks
for what was typed, so three kinds of words that were typed just as much do not need it:

- the word with the same letters and an apostrophe: the apostrophe is not among the letter keys, so that none was typed
  does not speak against it;
- on keys with several letters, another word of the same keys. There the letters on the screen only say which keys were
  pressed: those of `cook` are also those of `coop` where `k` and `p` share a key;
- two words that have all the letters typed and miss only the Space between them, where no list has these letters as one
  word. So `tinroof` is rather `tin roof`: here the letters need the lead to stay.

**The row of suggestions says beforehand what Space will write.** Both ask one function, `TapWordSuggester.decide`, with
one input, a `WordQuestion`: the letters, the word before them, the presses, and what the field and the settings allow.
The answer, a `WordDecision`, holds the word to be written and the row, so the two cannot differ:

- When another word takes the place of the letters, it stands first in the row, on a filled blue chip, and the letters
  stand second; those that only name keys stand at the row's left end. When the letters stay, nothing is marked and the
  words keep the order the scorer gives them, also when that puts another word than the letters first.
- The keyboard keeps the answer the row shows. Space uses it when its own question is equal: the same letters, presses
  and word before. When Space comes before the row has caught up with the last letter, it works out the answer by
  itself. So nothing is worked out twice, and a mark that is shown is what gets written, also when the learned words
  were loaded anew in between.
- Both can only be about the same word if the keyboard takes note of every key, chip, paste and move of the caret. The
  tests go through runs of these (`FieldTypingTest`) and check that every function that edits the text reports it
  (`WordEndWiringTest`). The replay below cannot show such an error: it makes both questions from one recording.

The Harper grammar check has no part in this. It used to have a say in close calls, for Space alone. On the recorded
words it changed next to nothing, made nothing better, and let the row and Space differ, so it was removed. What it
knows of the kinds of words (pronoun, verb, determiner, noun) was then tried as evidence like any other: how often a
word of this kind follows one of the kind before it. With the odds below it made the words of other days no better,
neither all of them nor those that differ only by an apostrophe.

The rule is [`MeantWord.kt`](../app/src/main/java/com/fuseki/mcpheekeyboard/suggest/MeantWord.kt), and all its numbers
are in [`meant-word-rule.json`](../app/src/main/assets/meant-word-rule.json): the weights, one set for boards with one
letter per key and one for boards with several, how far presses land from their key, what each estimate of a word's
odds counts for, the lead, and the days whose words the numbers come from. `scripts/fit-meant-word.py` writes
that file (below).

**The words that could be meant** are

- the letters typed;
- what the scorer finds (`TapWordSuggester`, which also orders the suggestion row): words of the same keys, words near
  the presses, common slips, missed apostrophes, missed Spaces, names, corrections the user made before;
- for each of these the word that differs from it only by an apostrophe, where both are listed (`its`, `it's`);
- the words nearest to the presses among the general ones and among those the user saved or wrote at least twice, with
  as many letters, two of them swapped, one press too many or one letter missed (`NearestWords.kt`);
- in the same four ways the nearest of the other words the keyboard knows, whose frequency no list gives. They are more
  than twice as many as the general ones, so they have places of their own and push no common word out;
- pairs of words, for a Space that was missed or pressed too high, on a letter;
- for a letter typed alone, what it may stand for (below).

**The evidence** (`Evidence` in `MeantWordRule.kt`):

- *The presses* (`TouchChances.kt`, `PressReading.kt`): how likely they are when the letters of this word were meant.
  Presses spread round the place where the user presses each key ([its aim point](KEY-BORDERS.md#learning-the-aim-points),
  the same as for the borders between the keys), by 2.65% of the board's width across and 15% of a row's height down, on
  every layout; 2% land anywhere. When the place of a press is not known (the caret was moved,
  for example), its key still is: the chance that a press meant for one letter falls on that key, from the same spread,
  takes its part.
- *Slips*: two letters swapped, a press too many, a letter missed, all of these for each letter typed, and a press for
  the Space that landed on a letter above it.
- *The odds of the word* after the one before it (`WordOdds.kt`): one mixture of seven estimates. How often the user
  wrote this pair of words counts for 10%, how often this word 27%, the pair in general English 26%, the word in general
  English 33%, being known without a frequency 1%, standing in the web list 0.1%, and how word-like the spelling is 2%.
  The word before is the last one in the same sentence, past digits and brackets. Behind a comma, or a dash with a space
  in front of it, there is none, because a clause often begins there whatever word the mark follows. The start of a
  sentence and that of a clause each count as a word of their own in the user's pairs. The pairs imported from mail have
  neither: there the words on both sides of a mark count as a pair.
- *The letters typed*: that they are what was typed, with or without an apostrophe more, and for a string no list has
  how long it is and how word-like.
- That the word is *two words*, or *a person's name*.
- *The scorer's opinion*: its first, second or a later place, and how far behind the first one the word is.

**Words that nobody counted.** The frequency list has about 25,000 words of general English. Two of the seven estimates
speak for what it lacks, where only the spelling would be left:

- *Known word.* The dictionaries and names hold about 69,000 more words, and no list says how frequent each of them is.
  Together they are what is meant about once in a hundred words, so each gets an equal part of that; so does a word the
  user saved that is on no list. It is little, but far more than the spelling gives a word of some length. So `touchpad`
  is not taken for `touch pad`, and `whitefish` is found also when several letters miss their keys.
- *Word of the web list.* [`en-30k-unverified.txt`](../app/src/main/assets/en-30k-unverified.txt) holds the rows of the
  web frequency list that no dictionary has: names of products and places, British spellings, abbreviations, and web
  typos among them. A row says that people write this string, not that it is right. So it counts for the letters typed
  alone. It helps them to stand (`timeframe`), and is never offered nor written for other letters. What speaks against
  a string that no dictionary has still counts. Left out are the rows of fewer than 4 letters, which are mostly fragments
  that a slip produces as well, the known typos, and words the dictionary accepts but never suggests. A few dozen common
  misspellings are rows as well (`accomodation`) and stand like the others until mcphee's `rules.json` has them among its
  `commonTypos`. By the list alone they cannot be told from the names and foreign words that are one letter from an
  English one.

**Contractions.** Nothing in the presses tells `its` from `it's`, so the odds decide between them: by what comes before,
and where that says nothing by how common each is. The public lists cannot say it. The web texts that they were counted
in had been taken apart at the apostrophe, so most contractions are missing there and the others have next to no pairs.
But a contraction is two words, and those are there. From them the odds of the contractions in mcphee's `rules.json` are
worked out when the app starts (`ListedWords.kt`, `WordOdds.kt`), by the same rules for all of them and without a list
of neighbours for any:

- *In front of it* stands what stands in front of its first word. `we're` follows what `we` follows, as often as its
  part in all uses of `we` says. The words that follow it are those that follow the second one, `are`. Where that can be
  either of two (`is` and `has` in `it's`), each counts by how often it follows the first. The few pairs that were
  counted of a contraction itself count where they are more.
- *A clause begins* with a subject and its verb, and with `let's`. Behind `think` or `because` that is often so, behind
  `my` or `the` hardly ever. How often is told by `I`, `he`, `she`, `we` and `they`, the words that are nothing but
  subjects: by how much oftener or more rarely than elsewhere they follow this word, in general English and in the
  user's own texts. They and the contractions that begin with them are likelier or less likely there by as much; for
  `it's`, `that's` and the others all five count together.
- *Where a clause goes on*, no other begins: behind a subject, which waits for its verb (`she lets`), behind a helping
  verb (`does its`) and behind a contraction (`I'm ill`). `are we` is a frequent pair, but that `we` is the subject of
  `are`, and nobody writes `are we're`. So the pairs of the first word do not count there, and the word itself counts 2%
  of what it does elsewhere: `the trouble is it's shut` is still possible.
- *What the user typed without the apostrophe* may have been meant with it. So `its` in the user's texts counts for both
  words, for each by its part of the two in general English behind the word before. With an apostrophe it counts for
  that word alone.

**Both spellings are always offered.** Whichever of the two stands on the screen or will be written, the other one
stands beside it in the row, in the place of the least likely word. This holds for the listed contractions. A possessive
(`dog's`) is none: it is offered when its odds put it there.

**A letter typed alone** in a sentence is mostly a slip, or short for a word. So three readings compete by the touch and
the odds like all others: a word of one letter whose key is near the touch (`a`, `I`), the word that people write with
this letter in messages, from [`one-letter-words.txt`](../app/src/main/assets/one-letter-words.txt) (`n` for `and`), and
the letter itself, which wins behind words like `plan` or `vitamin`. The row offers them behind the longer words that
begin with the letter. The file also marks a letter that nobody means as itself in a sentence, `u`: it never stays.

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
- a letter alone that is meant as one: with a capital typed inside a sentence (`plan B`), joined to something by a mark
  (`x/y`), between quote marks, and with a period behind it, as an initial or the mark of a list, unless it is one that
  never stays or only names its key;
- anything when auto-correct is off or the field does not allow it;
- with the caret inside a word: what stands behind the caret, and what stands before it unless every letter of that was
  typed here.

Always written: a saved shorthand that is set to expand by itself (the row marks it too, also one that ends in a mark,
as `w/` does), `I` for `i`, and a word for a small `u` alone in a sentence. Never written for other letters: words the
dictionary only accepts and never suggests (`!`), known typos of the word list, and, until the user has written them
twice, strings of the web list and spellings that are only recognized when typed exactly (on keys with several letters,
by their keys): from then on they count among the user's own words. A name typed by its letters gets its spelling
(`obrien`, `O'Brien`), except where the letters are an ordinary word. In the casual profile `i` and names stay as they
are typed. Taps on keys with several letters can happen to spell a word that is never suggested. Nobody typed it then,
so they are decided like any other taps there, and the word stands only when its letters were picked.

**Taking a change back** is one tap, for a real word as for any other string:

- before Space, on the word that stands on the screen, or on the letters touched where these are others: both are in the
  row beside the marked word;
- after Space or a mark, on `↶` and the word that stood there, left of the next words. The Space or mark stays, so
  typing goes on. The chip is there until the next key. After a line break there is none, because a second line break
  could send the text of a web page; nor is there one for letters that only name keys;
- after Space, a mark, a line break or a tapped suggestion, on Backspace or Undo. They take the Space, mark or break
  away too, so that more letters can follow.

What comes back is what stood on the screen before the change. From then on it stays in this field, however often it is
typed, also within quote marks (`KeptWords`), unless its letters only name keys and spell no word.

**What the keyboard knows of the typing in a field** is in one place, `FieldTyping.kt`: the press behind each letter,
the words that came in one piece, the letters that stay, and the answer the row shows. The service only reports what
happens and hands over the text it reads. When another field starts, the answer of the row is forgotten. How the words
of a field got there is kept for the way back to it, unless its text is private, and letters that stay count from then
on as put in whole: they stay where they stand, and are worked out again when they are typed again. The fields of all
chats of an app can have the same name. So the words are known again only where the text that stood before the caret
when the field was left stands there again, and nothing is kept of a field that was left empty.

When the layout is switched inside a word, the letters that stand there are the ones typed. The places of their presses
are forgotten, since they belong to the keys of the other layout. A letter that was read there, or that had a key for
itself, is certain from then on; only the first letter of a key with several may still stand for the others.

An app may report the caret only after more letters were typed, and such a report looks the same as one of another
place. The letters typed before each report are therefore kept, with the places of their presses, until the text shows
whether the word at the caret goes on from them (`TapStreamBuffer.loseCaret`).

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
they are counts of private typing, so they do not stand here. They show the following. The last point, and the comparison
of leads below, were measured before the rule looked for the known words by their touches and had the web list.

- On boards with one letter per key the new rule writes less than half as many wrong words as the old one, on boards
  with several clearly fewer. The later days alone show the same.
- What it gains are mistakes that used to stay. About as many words that were typed right are changed as before, and
  more mistakes than before become another wrong word.
- Most of the words typed right and changed are in no dictionary (short forms, names of things, playful spellings) and
  have a common word one slip away. The others are known words next to a commoner one, some of them different only by
  an apostrophe. Not all of them were read by somebody, so some may be mistakes that were not noticed. Saving such a
  word settles it on boards with one letter per key.
- Without anything learned about the user, as on a new phone, more words are wrong, but far fewer than with the old rule.

The search for the known words and the web list were judged in the same way: the words replayed with and without each,
by weights from other days, all of them and separately the words meant that are known without a frequency, only in the
web list, or on no list. Since the known words are found by their touches, somewhat fewer words come out wrong, nearly
all of the difference among these words. The web list makes no clear difference to the whole: strings in it that were
meant stand more often, and a few others that are on no list are changed instead, because the weights shift.
`scripts/fit-meant-word.py` prints the figures for the rule as it is. For the figures without the web list, let
`webShare` in `GeneralWords.kt` return 0 and fit again; for those without the search, take it out of `MeantWord.kt` and
fit again.

The odds of the contractions were judged in the same way, and apart for the words that differ only by an apostrophe.
With them many more of these come out as meant on every family of boards, and all words together do too. A few plain
ones now get an apostrophe that they should not have, where only the words behind them tell which of the two was meant.
That was read from the sentence, since a plain one that nobody labelled counts as meant so (see "Fitting the rule
again").

Tried and left out, because the words of other days came out no better: the user's own sequences of three words, a
mixture for each kind of context, a second look once the next word is typed, finer models of the touches, one spread for
each family of layouts, signs of deliberate typing, earlier corrections as evidence of their own, counting an unknown
string from its first use, an estimate for unknown strings the user typed before (as good as the web list, and no better
together with it), the kinds of words that Harper knows (above), lower odds for a frequent word behind one that it was
never counted behind, and counting `it` by the beginnings of clauses too, though it is as often an object. How often the
user wrote the letters typed is no evidence of its own either, beside its part in the odds: it gave hardly any more
right words, and with nothing learned about the user it changed more words that were typed right.

**More pairs of words would help**, and are not in yet. mcphee's `en-bigrams.txt` holds the 100,000 most frequent of the
about 240,000 pairs of listed words that its source counts. A pair that it lacks is judged by its words alone: `very
ill` comes out as `very I'll`, and a string that is two words may stay as it is. With all of them somewhat fewer words
come out wrong by weights of other days on both kinds of boards, and the recorded swipes come out as before. The file
grows from 0.5 to 1.3 MB, the app by 0.3 MB, and the start takes about a quarter longer. It takes a higher `--limit` of
`scripts/build-bigrams.py` in mcphee, whose web pages load the same file, then here `PLACE_BITS` 19 in
`SwipeBigramTable.kt` and a new fit.

**Chosen by hand**, not fitted, are

- *the lead*, 1.0. It says how sure the rule must be before it replaces what was typed. It was compared with 0, 0.5, 1.5
  and 2.0, by weights of other days. A lower lead leaves a few words fewer wrong on boards with one letter per key, but
  changes more that were typed right. A higher one changes fewer of these and leaves many more mistakes. 1.0 was taken
  because a right word that changes is worse than a mistake that stays. Once the letters are read while typing (below),
  1.0 also leaves the fewest wrong words: with 1.5 fewer words change that stand right on the screen, but more mistakes
  stay. That two words which miss only their Space have it over letters no list has was compared with no lead for either
  and with the usual one: more of those that were meant come out right, and hardly a string that was meant is parted.
  With a fitted weight of their own for such letters, besides, fewer words came out right.
  That words of the same keys need none leaves fewer wrong words on ten letter keys, also by weights of other days, and
  changes a few more that were typed right; on other boards with several letters on a key it makes no difference;
- *how much the public pairs weigh against the user's own texts* where both say how often a clause begins behind a word:
  as much as 30% of the words in which the rarest of these pairs shows once. Between 10% and 100% the choice hardly
  changes;
- *how often a contraction begins a clause where another goes on*, 2% of the usual. The recorded texts hardly have one
  there;
- *the words that people write with one letter*, and that `u` never stays;
- *the share of presses that land anywhere*, 2%;
- *how many words are weighed*: of those nearest to the presses 30 with as many letters, 8 with two of them swapped, 15
  with a press too many and 15 with a letter missed; of the known words without a frequency 12, 8, 6 and 6; and the 12
  nearest pairs, made of the 5 best halves at each place. With four times as many of each, or a quarter of the known
  words, as many come out right;
- *how long a string of the web list must be*, 4 letters, as for the words the import accepts after one use (above). With
  3 about as many words come out right, with 2 fewer;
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
weights are those that make the words that were meant most likely (softmax regression with a small penalty), with the
letters touched on the screen, as they stood there when the words were typed. It prints the figures of the rule so far and
of the new weights, judged as above, once with these letters and once with those that would be read while typing (below),
and writes `meant-word-rule.json`. `--later` names the days for the second kind of figures; QWERTY stands for the boards
with one letter per key. It takes about three minutes and needs Python 3.12 or later and what the build needs.

- **Labels first.** A wrong word that Space wrote and nobody noticed counts as meant, so a fit without a file for
  `--truth` learns the rule's own mistakes. The doubtful words to have read are those where the replay writes something
  else than what stood there in the end, words left as typed that no list has, and words changed afterwards. The file
  used so far also has others, drawn at random, to see how often an undoubtful word is wrong.
- **Read every plain word that has the letters of a contraction** (`its`, `were`, `well`), whether Space changes it or
  not. Most of those in the recordings were meant with the apostrophe, and nobody had put it in. Counted as meant so,
  they teach the rule to leave it out, and every one that it puts in rightly counts as an error.
- The numbers chosen by hand (above) are not fitted. The lead and the share of stray presses are kept from the file.
- A new kind of evidence goes into `Evidence`, with any weight in the file for the first run.
- Then `./scripts/build.sh`. Words that are nearly as likely as each other can swap places, so the made-up recording
  (`SpaceReplayTest`) and a few single words in other tests can need another look; the test of listed names
  (`CertainWordsTest`) says whether names typed exactly still stand.

## Which letters stand on the screen while a word is typed

If each key typed the letter it shows, a press beside its key would stand on the screen as a wrong letter until Space
corrects the word, and on keys with several letters most words could not be read until then. An app's own send button
tells the keyboard nothing, so a message could end in the letters of keys. Therefore the letters follow the word: after
each press `TapWordSuggester.read` says which letters all presses so far most likely mean, read with the whole word, and
these are shown. An earlier letter changes when a later one makes the word clear: when the first press lands between `o`
and `p`, the screen shows `p`, and then `ov`, `ove`, `over`.

**The setting "Letters while typing"** is `Follow the word` or `As touched`, kept apart for layouts with several letters
on a key, where the letters follow at first, and for those with one, where they stand as touched at first. The layout
bar switches it for the layout in use. A switch leaves the word that is being typed as it stands; its next letter goes
by the new setting.

With one letter on each key the letters stand as touched whatever the setting says when the phone lies on its side, and
on screens from 600 dp of width on. As far as is recorded, every press that the rule was measured on came from the phone
held upright. The rule takes it that presses miss their keys by a share of the board's width. On a wide board that share
is a longer way, and fingers may well miss by less, so letters touched right could be read otherwise too often. Typing
there has to be recorded and looked at first. On keys with several letters they follow there too, because the letters of
the keys are no text that anybody could read.

**How they get into the field** (`KeyboardService.writeLetter`). The letters are read before anything is written, so the
new one is right from the start, and each press makes the text longer by exactly one letter: the app reports it like
that of any other key. Nothing waits for the app, and the field is not read for it.

- Earlier letters that change go in with the new one, in one edit. While the app keeps the word marked as being typed
  (the composing span), the word is sent again whole; else the letters from the first changed one on are deleted and
  written.
- They change only while it is sure what stands in the field: every caret that the letters before must have led to was
  reported, or a read has shown the text. Two thumbs can be quicker than an app that reports late. Then the new letter
  is still read, and those that stand there wait for the next press.
- An app may refuse such a change, or make something else of it. After a refused one the letters stay as they stood, and
  the new one goes in as touched. What an app has made of a change shows in the next read, which runs in the background
  anyway, and the row then says `Edit left unexpected text`. In both cases the letters that stand in that field are left
  alone from then on, and only new ones are read.
- Where the text before the caret is not known, as right after the caret was moved or a word was put in, the letter goes
  in as touched. A read follows, and the next letters are read with it.

**The rule** (`LiveReading.kt`). After each press all strings of as many letters are weighed. The number of a string is
the sum of two logs: of the chance of the presses when these letters are meant, and of the odds that a word begins with
them.

- *The presses* count as at Space, with the same places of the keys and the same spread. Where each key has one letter,
  though, only 0.01% of them land anywhere, not 2%: there a letter far from the finger is no help on the screen. Such
  slips, and on all boards letters that were swapped, missed or pressed too often, are left to Space.
- *The odds* (`BeginningOdds.kt`) are those of Space, by the same estimates and shares and after the same word before,
  summed over all words that begin with the letters. A word that ends there counts three times more than one that goes
  on. How word-like the letters are counts for the beginning alone, since it does not say where a word ends. The web
  list does not count: it speaks for leaving a string, not for showing one.

The string with the highest number is shown, but letters that stand there already change only when it leads the best one
that keeps them by some distance (the lead, below). What stands on the screen is always one of the strings weighed, so
typing goes on from there after Backspace too.

Only letters are read: a typed apostrophe stays in its place, and so does a capital. The apostrophe divides the word as
at Space, and says that the one in front of it is finished. A letter picked from a popup is certain, and so are the
letters of a word that came in one piece. Letters stay as they stand where the place of their presses is not known: the
word was there before, or the caret was elsewhere in between. The letters typed on behind them stand as touched where
each key carries one letter. On keys with several they are read, with those in front of them taken as certain.

**As touched** the screen shows the letters that Space would leave or write out as typed whatever else fits (above), so
that they do not change before it either: letters given back in this field, these from the first one on, a shorthand
that expands by itself and, on boards with one letter per key, a word that the user saved or ignored, a personal form, a
word with a capital further in, and one that the dictionary accepts and never suggests. The first letters of a saved
word are read like any others until it is complete: left as touched they were wrong more often than right where the two
differ. The letters touched stand there also where those read would make a word that the user ignores or that the
dictionary never suggests. Anything else can stand there for them, also a string that Space never writes for others,
such as a known typo: letters are weighed here, not words, and most strings are only the beginning of one.

Nothing is read where Space may change no word: with auto-correct off, and in a field that does not allow it. Nor is it
with other letters directly behind the caret, in a drill of the Trainer, which measures the keys touched, and in a
terminal, which acts on every letter at once. With one letter on each key letters also stand as touched in fields for
addresses and where the app asks for no suggestions.

**Back to the letters touched** there are three ways, for a word that the keyboard does not know:

- they stand in the row whenever other letters are on the screen (see [the
  row](LAYOUT-AND-UI-DESIGN.md#current-suggestion-row)). One tap writes them, and they stay in this field. On keys with
  several letters a word that they spell does not: the next time the same keys can mean another one;
- Backspace, and the same key again. Where another letter had been shown for the key, its own is meant now, on the screen
  and at Space, whatever else fits. This holds for the first letter after Backspace, and for keys that carry one letter;
- after Space has changed the word, to take that back (above). What comes back is what stood on the screen, and the row
  has the letters touched again. Letters typed on behind them are read with them as usual, so they can still change: a
  word that was given back and went on ended with other letters about as often as with the same.

Where Space, a mark, Enter or a tap in the row leaves the word that stands on the screen, nothing is written again: only
the Space or mark goes in, and Backspace after it takes one sign as usual.

**The recording speaks of the letters touched**, as it always did. The row of a key names the key, and the word that the
row of a Space, a mark or Enter names is that of the keys. A correction row from the letters touched to the word written
stands beside it exactly where the two differ, also when the word stood there already and only the Space went in: it is
`applied` then, since the app took what ended the word. So nothing changes for whoever reads older recordings. What stood
on the screen is the `letters` of `rule_json`, and the `after_word` of the row that says what a Backspace gave back. The
row of a letter tap also says which letter it was meant for (`meant_letter`), known when the word has ended: the borders
between the keys are learned from that, not from what the screen showed on the way.

**At Space** the string on the screen has the part that the letters typed have above: it is always weighed, and it stays
unless another word leads it by the lead (1.0). The letters touched are weighed like any other word, and all that speaks
for typed letters speaks for them. Once the places of the presses are forgotten, each letter on the screen counts as
pressed somewhere on its own key, for it says more than the key that was touched. Where no letter was read otherwise the
two are the same, and what is said above holds unchanged. Where one was,

- a string that was given back in this field stays, as it stands on the screen;
- a picked letter and a capital inside the word keep their places in every word that is weighed;
- the letters do not stay because they are saved, ignored, a shorthand or a personal form. All this holds for letters that
  were typed as they are, and these were typed by nobody. Only a form with a mark in it (`w/o`) goes by the screen, because
  it is one word only as it stands there;
- the string is written in the form that any word gets which the keyboard finds (`Monday` for `monday`), in the casual
  profile as it stands. When the letters touched take its place, they are written as they were typed;
- the row offers it beside a word that is marked; with one letter on each key the letters touched stand between the two.

**Chosen by trying**, not fitted, are the three numbers of this rule. They stand in `meant-word-rule.json` under
`whileTyping`, one set for boards with one letter per key and one for the others, and `fit-meant-word.py` leaves them as
they are. Other values were tried on all recorded words, also two and three at a time, and judged on the earlier days first
and then on the later ones: by how often wrong letters stand on the screen after a press and at the end of a word, also for
the words in no list alone, how often letters that stood there change, and how often a key touched right shows another
letter.

- *The lead*, 1.0 with one letter per key and 1.25 with several. A smaller one leaves fewer letters wrong, but more of those
  that stand there change, most of all on ten keys. With 3 more are wrong.
- *The share of presses that land anywhere*, 0.01% with one letter per key. With the 2% of Space more letters are wrong
  there, above all in words that are in no list. On keys with several letters it is these 2%: what stands there is worked
  out from the word in any case, and with less one slip hides a common word up to its last letter (`nueder` for `number`).
- *How much more a word counts that ends there*, 3 times. A wrong string then counts four times as much at the end of a
  word as before it. With 1 more words are wrong at their last letter. With 10 fewer are, on ten keys above all, but more
  letters are wrong on the way there and more of them change. So on keys with several letters a short word can stand there
  as the beginning of others that are likelier together (`de` for `he`), also when each key was touched in its middle. The
  row marks the word, and Space writes it.

Tried and left out were

- keeping half or twice as many strings after each press (30 are kept): it changes next to nothing;
- weighing swapped, missed and extra letters while the word is typed, as Space does: no fewer words are wrong on the screen;
- trusting a press more when it comes after Backspace: such presses are hardly more careful than others;
- letting the letters touched stay at Space in place of those on the screen: in all more words come out wrong, and more
  of those that stood there right.

Words that are in no list come out worse: at their last letter they stand there wrong more often than as they were
touched, because a listed word near them is likelier.

**To measure this again** run the replay below. It reads each recorded word in this way, press by press, with what the
keyboard knew then, gives the result to Space, and prints both beside the letters touched, for all words and for those in
no list. The presses are those that were left when the word was finished: letters deleted on the way are not read again,
and nobody can say from a recording which of them the user would have left standing. For other numbers change them in the
file and run it again.

The replay uses the weights of the file, which come from the same words, so what it says of Space is somewhat too good on
both sides. `fit-meant-word.py` (above) judges both by weights from other days. Where each key has one letter, fewer words
come out wrong when the letters were read before Space. On ten keys no fewer do: Space reads the whole word in any case,
and the gain is on the screen before it.

With `--times` the replay also says how long a letter takes: on the computer well under a millisecond. The words of the
user are put in order when their model is made (`PersonalTypingModel.Builder`), away from the thread that takes the
presses; handing over the finished model (`TapWordSuggester.updatePersonalModel`) takes about as long as a few letters.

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
that was meant. It also says how often wrong letters stand on the screen until then, as the keys were touched and as they
are read with the whole word (see "Which letters stand on the screen"). A run takes about a minute. The report and `--json`
hold counts only. `--candidates` and `--differing` write typed text, so a path inside a git repository is refused.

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
  read them: [when a field had closed, at most once a minute](KEY-BORDERS.md#learning-the-aim-points). For the comparison
  with a recorded build it is when that one read them, at the start of a session. What each press was meant for is worked
  out from the recorded typing up to then ([the rule](KEY-BORDERS.md#what-a-press-was-meant-for)), also for builds that
  did not store it, and the aim points are learned as the phone learns them;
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
letters typed directly in front of another word are a word of their own. On keys with several letters every mark that
cannot belong to a word ends one since a later build (`EVERY_MARK_CHECKS_FROM`).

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

A second table is about the words that their letters alone do not tell: those meant with an apostrophe, those meant
without one though a contraction has their letters (`its`, `were`), a single letter typed, and those meant as two words.
For each it says how often Space writes the word that was meant, how often that one, and not just any with an
apostrophe, is at least offered, and how often Space puts an apostrophe or a gap where none was meant.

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
- `read` is what stands on the screen after each press when the letters are read with the whole word, or null when none are
  read because the place of a press is not known, and `written_as_read` what Space makes of the last of these.
- `candidates` are the words that could have been meant, each with its `number`, the highest first, and the `evidence`
  behind it by the names of `meant-word-rule.json`, where zeros are left out. `lead` says by how much the number must be
  above that of the letters typed for the word to be written: below 0 where these need a lead themselves, and null for a
  letter that never stays. The list is empty when the letters stand whatever the evidence.

## Words on keys that carry several letters

A tap on a key with several letters counts as the same letter of that key whichever was meant (`h` for Astra's
`y`, `u` and `h`). The letters touched then name keys, and that they spell a word says little. These boards have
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

A string that taps alone may have typed is not known to be a word. No `↶`, `+Dict` or `Keep` chip appears for it, and
sent text does not teach it, on whichever board the message went on. A `+` chip saves the letters touched only where no
word fits the keys pressed, as with a name spelled out on them. One picked letter is enough to save a word, unless its
keys also spell a word suggested for it. A letter that no tap types also shows that a word was meant, so such words are
still learned from sent text (`TapWordSuggester.isUndecidedWord`, `PersonalTypingModel.TappedLetters`). The import from
the computer follows the same rule: a spelling that taps alone may have typed on the board of its message shows nothing
about that word, unless the bundled word lists have it. The audit lists a word with no other evidence under
`only_key_letters`, and `as_key_letters` counts such uses of every word (`TappedLetters` in
`scripts/backfill-personal-dict.py`).

What Space does here, every mark does too that cannot belong to a word, tapped or picked from a held key, so that no
letters of keys are left in front of a bracket or a dash; only with a mark that goes on with a saved form (`w/o`) the
word goes on. With one letter on each key it is the marks `. , ! ? ; :`, for there the letters are what was typed. Enter
does the same: it writes the last word first and then breaks the line, searches or sends. Where the field may show only
half of that word after the change, Enter does nothing more, a notice says so, and the next Enter takes the text as it
stands. Backspace right after a line break gives back what stood there, as after Space; what was sent cannot be taken
back. An app's own send button tells the keyboard nothing before it sends, so it takes the last word as the screen shows
it: mostly as the word that was meant when the letters follow it, and as the letters of its keys with `As touched`. No
key changes a word with no letter typed in this field; that one was typed here is still known when the touches are
forgotten because the keyboard was hidden or the field was left in between. A picked or dictated word, a saved phrase, a
paste, a draft or what a search box filled in goes out as it is. In address and e-mail fields and in private text Enter
corrects no slips either; there it only works out letters that name keys, around picked ones too (`WordEnd.Enter`). A
text is private because of its field, or because a private clip, a private snippet or words dictated in such a field
stand in it. Some apps begin their input anew at every change of the text, which closes the connection right after the
word is written. Enter then waits and acts as soon as the same field shows that word before the cursor, or a notice says
that it was skipped (`HeldEnter`).

With the cursor directly in front of another word, Space, a mark or a line break ends the letters before the
cursor as a word of their own, if all of them were typed there. A word that was there before, swiped or pasted
is parted as it stands, and sending changes no part of a word (`WordEnd.wordBefore`). The row is about these letters
too: it marks what Space makes of them, and a tap in it replaces them alone (`FieldTyping.wordAt`). With the cursor
inside a word, also one whose first letters were deleted and are typed anew, the row is about the whole word, for a tap
to replace it, and marks nothing. Space there still works out the letters before the cursor if they were all typed there.
