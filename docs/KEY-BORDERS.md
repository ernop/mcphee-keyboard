# Which Key a Press Belongs To

The keyboard learns from the user's own typing where each letter key is pressed, and puts the borders between the letter
keys there. This page says how that works, what is recorded for it, and how to measure it again.

## The four settings

`Touch Adaptation` in Settings. The layout chooser has the same four as `Uniform`, `Invis Adapt`, `Vis Adapt` and
`Diag Dots`.

| Setting | The keys are drawn | A press types |
|---|---|---|
| Standard | as painted | the key painted nearest to it |
| Invisible | as painted | the key within whose learned borders it is |
| Visible | within their learned borders | the same: what is drawn is what is hit |
| Diagnostic | as in Visible, with a dot where each key is aimed for | the same |

With Standard nothing learned about the presses is used, also not where Space chooses a word.

Only letter keys have learned borders. Shift, Backspace, Space, the arrows and the marks keep their place in every setting,
up to the middle of the gap round them. On [boards without rows](FREE-BOARDS.md) there is no gap: all keys have the borders
described below, in every setting, and only those of a letter key move with what is learned.

## What a press was meant for

A press that hit the key beside the right one says where the right one is pressed, but only if it is known which one that
was. The row of each letter tap says it (`key_events.meant_letter`, from version 11 of the database on). The rule is in
`MeantLetters.kt`:

- **When the word has ended**, its presses were meant for the letters of the word that then stands there. A word ends with
  Space, with one of the marks `. , ! ? ; :`, with Enter, or with a tap on a suggestion. If another word was written for the
  letters typed, its letters are taken one by one. That needs as many letters as there were presses, and no blank in the new
  word. Otherwise nothing is known of these presses.
- **When a change is taken back**, the letters typed are the ones that were meant.
- **When the word is changed later**, by hand, by another suggestion or by a fix from McPhee, the presses that are left in it
  get the letters of the new word. A deleted letter is unknown again. A word changed by hand counts once it has ended again,
  or once the caret leaves it and something stands behind it.

It stays unknown for

- a word that did not end: the field was closed in the middle of it, or the app's own button sent the message;
- a word that another character ended (a digit, `/`), or that a swipe or a paste follows directly;
- a word after which the caret went elsewhere while nothing stood behind it;
- a change that the field did not show afterwards.

Once the recorded session has ended, nothing in it is changed any more. The rows from before version 11 have the letter
that was typed where the word stayed as typed (`survived = 1`), and are unknown elsewhere. A wrong word that nobody noticed
counts as meant.

`survived` answers another question, whether the tap itself was kept (`TapSurvivalTracker`). Nothing is learned from it.

## Learning the aim points

An aim point is where the user presses a key. It is measured from the painted middle of the key: across as a share of the
keyboard's width, down in rows of letters. It is always measured from the painted keys and never from the learned borders,
so what is learned cannot change its own measure.

`AimLearning.kt` takes the presses with a known letter in the order of typing, for each painted layout and height apart:

1. **Each key has a shift of its own**, the mean of the presses that were meant for it. With every new press the earlier ones
   keep 99 of 100 parts of their weight, so about the last hundred decide. The mean of all keys counts as 20 presses more:
   a key that is seldom pressed stays close to the others. In that mean the painted middles count as 30 presses.
2. **Each quarter of the board has a quick shift on top:** the left and the right half, the lowest row of letters apart from
   those above it. It is the mean of what the keys' own shifts leave over. The earlier presses keep 95 of 100 parts, and no
   shift at all counts as 5 presses. How the phone is held changes faster than how the user aims for a key, and for one hand
   at a time.
3. **A press far from its key counts less.** The distance is counted in spreads: how far the presses on this key usually land
   from its aim point (one standard deviation), learned from its presses and 20 more with the spread of
   `meant-word-rule.json`. Up to 2.5 spreads a press counts in full, beyond that by 2.5 divided by the distance, and from 5
   on not at all. It is measured from the aim point as it was when the field was opened.

The letters of one key share its aim point. There is no limit on how far an aim point may be from the painted middle, and
nothing has to be collected first: without presses the aim points are the painted middles.

Presses do not count when they are practice (the Trainer and the playground), when the letter was picked from a popup, or
when the finger came from another key.

**The borders do not move while a field is open** (`AimPointsInUse.kt`). The keyboard learns the aim points anew when a field
closes, at most once a minute, and when the saved words change. The next field that opens gets them. Only after a start of
the app, and when the layout or its height has changed, are there none to go by yet. Then the painted keys count until the
first reading is done, and the borders come in at that moment, even if the user is typing already.

Only the newest 459 presses of each letter are read (`LearningQueries.letterPresses`): all the earlier ones together would
count less than one new press. So reading them takes no longer after a year of typing than after some weeks. The presses of
Space all count; the database adds them up (`LearningQueries.spacePresses`).

## The borders

A press belongs to the key for which this number is the smallest (`KeyBorders.kt`):

> (distance across / 2.65% of the width)² + (distance down / 18% of a row)² − ln(share of the key's letters in English)

The distances are those from the aim point. Between two keys the one that is meant more often has more room. How often
each letter comes in English is counted in `en-30k.txt`, the word list of general English.

All these borders are straight lines (a power diagram), so the keys can be drawn exactly as they are hit
(`LetterBoard.cells`). Two kinds of places stay empty in the drawing, and a press there still types a key:

- the free space beside a row and in the middle of a split keyboard. It types a key beside it;
- a small corner beside a key that is no letter, because a letter key is cut off straight there. It types the letter key
  that the rule above gives. What a letter key types of its own painted place is always drawn.

The letters on these keys stay near their painted places, where the eye looks for them (`KeyLabels.kt`). Where a border is in
the way, they stand beside that place, as near to it as they have room. They are as large as in the Standard setting. Only if
a key has no room for its letters near their place are the letters of all keys smaller. With one letter on a key that hardly
ever happens. Where three letters share a key no wider than one of QWERTY they can be clearly smaller.

**A press in the painted middle of a key always types that key.** Where a border would come nearer to a painted middle than
the gap painted between two keys, that key gets more room, and only as much as it takes. This is seldom needed. The log
says when it was (`KEY_BORDERS_HELD_OFF_PAINTED_MIDDLES`). If the aim points were so far off that no such borders exist, it
says that as an error (`KEY_BORDERS_CROSS_A_PAINTED_MIDDLE`). On the recording so far this never happens, on any layout.

## What else goes by the aim points

- The check at Space and the row of suggestions measure every press from the same aim points
  (`TapWordSuggester.CalibratedKeyCenters`, `TouchChances`;
  [how the word is chosen](KEYBOARD-VOCABULARY.md#how-the-word-is-chosen)).
- Whether a letter was typed where a Space was meant goes by where Space is pressed on this layout. That is measured from
  the presses of Space alone (`TouchCalibration.SpaceReach`).
- Swiped words go by the painted keys. In Visible the letters stay near these, but the middles of the drawn keys can lie
  farther away: a finger that follows the middles gets about one more word in a hundred wrong (tried with made-up swipes).

## What is recorded with a press

- `geometry_id` names the painted layout: a digest of the width and place of every key, the heights of the rows and the
  middles of the letter keys (`KeyboardLayout.geometryId`). A layout keeps its name when its keys are resized, so by the name
  alone presses on different keys would be mixed. Only presses on the layout as it is painted now are learned from. Rows
  from before version 7 do not say on which revision they were pressed, so nothing is learned from them on the phone.
- `height_preset`: on a higher or lower keyboard the thumbs land elsewhere on the keys.
- `canonical_x` and `canonical_y` say where the finger went down, in units of keys: the middle of each painted key is its
  place in `KeyGeometry`, whatever the screen.
- `key_changed` is 1 when the finger went down on another key and slid onto the one recorded. `down_x/y` is where it went
  down, `up_x/y` where it lifted. Such a press has no canonical place, so neither the check at Space nor the learning takes it
  for one on the key where it ended. A row from before version 9 does not say it: there only a touch-down within the key as it
  was drawn counts. `eval-telemetry.py` leaves such presses out of its figures on aim.
- `adapted_active` is 1 when presses followed learned borders. In sessions from before version 11 (`schema_version`) these
  were the borders of the rule before.

## What was measured

The typing of one person, recorded from 2026-12-11 to 2026-12-24. For the recorded words it is known what was meant
([how](KEYBOARD-VOCABULARY.md#replaying-every-recorded-word)), so each press can be asked whether its key types the letter
that was meant. The borders had learned only from what was typed before each field was opened. The figures count private
typing, so they do not stand here; the script below prints them. They show:

- On boards with one letter per key the learned borders give less than half as many letters from a wrong key as the painted
  keys, and about half as many as the rule before gave in its Visible setting, which moved the drawn keys by a third of what
  it had learned. On boards with two or three letters per key it is about a quarter fewer than with that rule. On ten
  letter keys hardly a letter is wrong with any borders, so nothing is gained there.
- After Space fewer words are wrong as well, but not nearly by as much: the check at Space had put most of these letters
  right before.
- Each part adds to it: no limit on the shift, newer presses that count more, learning from the words that Space wrote and
  not only from those that stayed as typed, the quick shift of the quarters, and more room for frequent letters.
- Not every letter gains. U comes out worse than with the rule before, mostly as an I, the more frequent letter beside it,
  which has more room now. Perhaps W and J do too. The rarest letters were typed too seldom to say.
- Every painted layout is learned by itself and starts at its painted keys. At first the gain is small; it grows over the
  first few thousand letters. The lowest row of letters of the classic layout was painted anew after most of the recording,
  so that layout starts there again.
- What was meant often comes from the app's own correction, so a wrong correction that nobody noticed counts as right. Where
  it comes from elsewhere, from words the user fixed or picked or that somebody has read, the gain is about as large.

Tried and left out:

- borders that move after every word: hardly better, and the keys would move while the user types;
- the full weight for how often a letter is meant (twice the logarithm). In all it gives slightly fewer wrong letters, but
  the rare letters are missed much more often;
- the angle, size and pressure of the touch and the tilt of the phone. They explain only few of the misses.

The numbers in `AimLearning.kt` and `KeyBorders.kt` were found by comparing others on this recording. The fingers aimed at
the keys that the builds of that time showed. Whether they go elsewhere when the keys are drawn otherwise can only be seen
in new recordings.

The aim points stay as they are within a field, and what is left over there is learned both for the key and for its quarter.
So after a very long field they can go a little too far for a while.

### Measuring again

```bash
python3 scripts/count-wrong-letters.py --truth <file of meant words>
```

It counts the letters from a wrong key in the latest pulled recording (`--phone-db` for another one): as recorded, and with
each of the four settings. The app's own code answers which key a press hits (`LettersReplayTest.kt`). Where a layout of the
recording is not in the app any more, its letter keys are laid out from the file of layouts in the commit of the build that
painted them. The builds until 57 had no such file; `eval/layout-geometry-until-build-57.json` has their keys, worked out
later from the rows in their source. The files of boards without rows are in the recording. The script also says how often a
key needed more room round its painted middle, on these layouts and on all layouts of the app pressed as far beside their
keys.
[Replaying the words](KEYBOARD-VOCABULARY.md#replaying-every-recorded-word) with `replay-space.py` learns in the same way.
Both work out from the recorded typing what each press was meant for, also for builds that did not store it.
