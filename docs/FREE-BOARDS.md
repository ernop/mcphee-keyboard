# Boards Whose Keys Stand Anywhere

Beside the layouts that are built into the app, whose keys stand in rows, the keyboard takes boards from files. On these a key
can stand anywhere. There are no rows and no gaps: the keys fill the whole board, and all borders between them are straight
lines. A new board needs no new build of the app.

This page describes the file, the rule that says which press belongs to which key, what the choice of words takes from such a
board, and what is recorded.

## The rule

A board is a rectangle as wide as the screen and some key heights high. Every key has a point on it. A press belongs to the
key for which this number is the smallest (`KeyBorders.kt`):

> (distance across / 2.65% of the width)² + (distance down / 18% of a key height)² − weight

This is the rule by which the [letter keys of the other layouts](KEY-BORDERS.md#the-borders) share their room. Here all keys
follow it, Space and Shift as well. It is counted in steps: one step is 2.65% of the width across, or 18% of a key height down.

The weight of a key is ln(presses of the key for each letter typed) + `room`.

| Key | Presses for each letter typed |
|---|---|
| Letters | the share of its letters in English (`KeyBorders.SHARES`) |
| Space | 0.21 |
| Backspace | 0.05 |
| Shift | 0.03 |
| Full stop, comma, Enter, symbols | 0.012 each |
| Every other key | 0.004 |

These say how often people in general press a key, not one of them. `room` is what the maker of a board adds or takes away.
Between two keys whose points are 20% of the width apart, 1 more moves the border by 0.18% of the width. A large Space needs
20 or more.

**A press on the point of a key always types that key**, and so does one up to a quarter of a step beside it, which is about
half a millimetre on a phone. Where a border would come nearer than that to a point, the weight of that key is raised, and
only as far as it takes. In other words: the weights are the smallest ones that are not below the weights above and for which

> weight of a key ≥ weight of another key + distance / 2 − distance²

holds for every two keys, with the distance between their points in steps. There always are such weights, because no two
points of a board are nearer to each other than 0.56 steps.

**One key height is the distance between two rows of letters on the other layouts** at the height that is set for the
keyboard: 53.5 dp times 0.88, 1 or 1.14 (Compact, Normal, Tall), and 11 dp for the gap. The spread of the presses, which the
rule counts in, was measured in these rows. So a board with a height of 4.3 is about as high as a layout with four rows.

**The digits**, where the number row is switched on, stand in a strip above the board, one key height high. Their points are
in the middle of it, at 5%, 15% ... 95% of the width, and they follow the same rule.

**When the keyboard has learned where the user presses for a letter key**, the point of that key moves there, as on the other
layouts. The points of keys without letters stay where they are. A press on a point of the file still types its key then. On a
board without rows the lowest row, for which there is a quick shift of its own, is every letter key less than one key height
above the lowest one.

`BoardCells.kt` gives both the key that a press belongs to and the shape of each key, from the same numbers.

## The file

```json
{"format": 1, "id": "free_example", "name": "Example", "code": "EX", "height": 4.1,
 "keys": [
  {"x": 0.17, "y": 0.5, "letters": "abc"},
  {"x": 0.5, "y": 0.45, "letters": "edf"},
  {"x": 0.83, "y": 0.5, "letters": "igh"},
  {"x": 0.13, "y": 1.6, "letters": "ljk"},
  {"x": 0.5, "y": 1.6, "does": "space", "room": 25},
  {"x": 0.87, "y": 1.6, "letters": "onm"},
  {"x": 0.17, "y": 2.7, "letters": "srpq"},
  {"x": 0.5, "y": 2.8, "letters": "tuv"},
  {"x": 0.83, "y": 2.7, "letters": "wyxz"},
  {"x": 0.08, "y": 3.7, "does": "shift"},
  {"x": 0.27, "y": 3.75, "does": "symbols"},
  {"x": 0.45, "y": 3.8, "types": ",", "long": "'\""},
  {"x": 0.6, "y": 3.8, "types": ".", "long": "?!,;:-/"},
  {"x": 0.76, "y": 3.75, "does": "enter"},
  {"x": 0.93, "y": 3.6, "does": "delete"}
 ]}
```

It is JSON in UTF-8. The order of the keys says nothing.

| Field of the board | |
|---|---|
| `format` | 1 |
| `id` | names the board in the recording: lowercase letters, digits and `_`. No layout of the app may have it or have had it |
| `name` | up to 40 characters |
| `code` | up to 5 characters, for the small button |
| `height` | in key heights, up to 10 |
| `shape` | optional: `voronoi` (default), `rectilinear` (stepped rows), or `rect` (uniform rows) |
| `face` | optional: `plain` (default), `hero`, `compass`, `flow`, or `spectrum` multi-letter layout |
| `center_dot` | optional boolean: show or hide the subtle center dot on letter keys |
| `tool_row_dp` | optional integer `32..96`: vertical height of the tool row in dp (default `64`) |
| `row_heights` | optional list of per-row heights in key-height units (for rectilinear/rect modes) |
| `keys` | the list of keys |

| Field of a key | |
|---|---|
| `x` | share of the width, from the left |
| `y` | key heights from the upper edge, so that a file says the same at every height of the keyboard |
| `letters` | its letters. A tap types the first one as long as nothing says otherwise |
| `does` | a function: the names of `KeyCode` in lowercase, such as `space`, `delete` (Backspace), `forward_delete`, `shift`, `enter`, `symbols`, `left`, `word_left` |
| `types` | a mark: one character that is not a letter from a to z |
| `long` | the characters that a long press offers, for a key that types a mark or has one letter. A key with several letters offers these |
| `room` | added to the weight; 0 if not given |
| `w` | optional positive relative width weight for rectilinear/rect modes |

A key has one of `letters`, `does` and `types`.

A file is refused, and the reason is said, if

- a field is missing, is there twice or is not one of these, or its value is of another kind;
- a letter from a to z is on no key, or on two;
- `space`, `delete`, `enter`, `shift` or `symbols` is on no key. More than one key can do the same;
- a point is outside the board, or two points are nearer to each other than a tenth of a key height down, or as far across in
  steps (1.5% of the width);
- it has more keys than a finger can hit: on average a key has to be as large as the spread of the presses to both sides of
  its point, which leaves room for about 50 keys on each key height;
- `long` has more than 18 characters. They stand in one row across the screen, and the same holds for them;
- the board is higher than 10 key heights, since what is written has to stay in sight above it;
- `room` is larger than the whole board is (about 2000). From there on a key has all the room there is, and more changes
  nothing;
- a text has characters that cannot be seen, or that turn the direction of the text round.

The file comes by a link, `mcphee-keyboard://board#` and the file as base64url. `scripts/send-board.sh <file>` opens that link
on the connected phone. Anybody can write such a link, so nothing in a file can make the reading take long (`BoardFile.kt`).

The app keeps the boards in a private folder, one file for each id, and reads them when it starts and when a board is added or
removed (`BoardFiles.kt`). From there on a board is a layout like all others (`PrefsStore.QwertyDesign`): it stands in the same
list, after the built-in ones. If the file of the chosen board is gone or cannot be read, the default layout takes its place,
a notice says so, and the log has `CHOSEN_BOARD_HAS_NO_FILE`.

## What the choice of words takes from a board

`BoardGeometry.kt` answers what the engine asks about the keys. A board is 10 units wide for it, whatever is on it, and one row
high for each key height, counted from its upper edge. So a recorded press can be read with the file alone. The spread of the
presses, counted by the width and by rows, is the same as on every layout.

What layouts with rows tell by their rows comes from the borders of the keys, as they are before anything has been learned:

- **Whether a press on a letter was meant for Space.** On rows that can be every press low on the letters. Here it can be one
  up to 3.2 spreads of a press from the border of Space, which is 6 mm on a phone 70.8 mm wide (`BoardGeometry.SPACE_REACH`).
  If the place of the press is not known, it can be one on every key that comes as near to Space as that.
- **What a press says whose place is not known.** The chances are taken over the whole shape of its key.
- **How far apart two keys are.** The older part of the engine counts in key widths. On a board without rows that is the middle
  width of its letter keys, each taken as wide as a key of its size is in a row.

Whole words cannot be swiped on these boards.

## What is recorded

A press has the same columns as on other layouts. The board's `id` stands where the id of the layout stands, and its geometry
id where theirs stands. The table `boards` has the file of each geometry once, from the first field on in which it was used, so
every later reader can draw the board and rebuild what was typed on it. `replay-space.py` and `count-wrong-letters.py` give this
file to the app's code, and `eval-telemetry.py` takes the places of the letters from it (`scripts/free_boards.py`).

The geometry id is `b1:` and the first 16 hexadecimal digits of the SHA-256 of a text. It names the places of the keys and what
they do, not `id`, `name` and `code`. So a moved key makes a new geometry under the same name, and a board that is only called
otherwise keeps what has been learned on it. The text has the height, and for every key a line break, `x`, `y`, `room` and
then `letters|does|types|long`. The keys stand from the top down, those of the same height from left to right. Each number is
written as the bits of its 64-bit form in hexadecimal digits, without leading zeros, with a space after it.
