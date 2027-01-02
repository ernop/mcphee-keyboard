"""Rebuilds, key by key, what was typed on the phone, and finds what became of every word.

The recording holds every key, correction and (since build 63) the whole text after each pause, but not
the text at each key. `rebuild` types the recorded keys into an empty field and corrects that field
wherever the recording shows more: a text, the word at the caret, a replaced word. No character is ever
removed from it, only marked deleted, so a word can be followed to the text that stood there in the end.
`cases_of` then gives each word its class and the word that was meant.

It also keeps what the keyboard itself remembered while typing (`Typist`): the presses it still had for
the word at the caret, the words taken back, and the letter that each press was meant for. The names follow
KeyboardService.kt.
"""

from __future__ import annotations

import collections
import difflib
import functools
import itertools
import json
import re
import sqlite3
import string
import unicodedata
from dataclasses import dataclass, field, replace
from pathlib import Path
from typing import Callable, Counter, Dict, Iterable, List, NamedTuple, Optional, Tuple

import free_boards
import message_revisions
import word_evidence

LETTERS = frozenset(string.ascii_letters)
WORD_CHARS = LETTERS | {"'", "\u2019"}
CHECKED_BOUNDARIES = frozenset(" .,!?;:")  # Space and AUTO_CORRECT_PUNCTUATION: the keys that check the word everywhere
# WordEnd.Enter: from this build on Enter checks the word before it as Space does, but not in the fields for addresses. Since the
# same build a mark from a popup checks the word too, letters typed directly in front of another word are a word of their own,
# a key that ended no word names none, and a Backspace is recorded before the correction that it takes back, not after it.
ENTER_CHECKS_FROM = 440  # git rev-list --count HEAD
# KeyboardService.endsWord: from this build on every mark checks the word before it where keys carry several letters.
EVERY_MARK_CHECKS_FROM = 516
ADDRESS_FIELDS = frozenset({0x11, 0x21, 0xD1})  # InputType: text that is a web address or an e-mail address
KEPT_BEFORE_CARET = 64  # TypingShadow.TAIL_CHARS
MAX_ACTIVE_WORD = 24  # TapWordSuggester.MAX_ACTIVE_WORD_CHARS
STREAM_CAPACITY = 32  # TapStreamBuffer
FIELD_READ_MS = 60  # KeyboardService.REFRESH_DEBOUNCE_MS
WORDS = re.compile(r"[A-Za-z'\u2019]+")
# A key shows the word before it as the editor last reported it; faster keys can show an older one.
EDITOR_DELAY_MS = 70
SLIDE_PX = 15  # farther outside the painted key than any rounding: the finger came from another key


def letters(text: str) -> str:
    return re.sub(r"[^a-z]", "", text.lower())


def joins_run_to_token(ch: str) -> bool:
    """As TapWordSuggester.joinsRunToToken: the letters beside it are a piece of something longer."""
    return ch.isdigit() or ch == "_" or unicodedata.name(ch, "").startswith("LATIN ")


# --- boards ---------------------------------------------------------------------------------------------


class Board:
    """The keys of one layout as one build painted them, in the form of eval/layout-geometry.json, or of a board without rows
    (`free_boards.design`)."""

    def __init__(self, name: str, design: dict):
        self.name, self.design = name, design
        self.apart = design.get("apart", 1.0)
        self.center = {ch: (float(x), float(y)) for ch, (x, y) in design["keys"].items()}
        groups = design["mergedGroups"]
        self.shared = {ch for ch in self.center if len(groups.get(ch, "")) > 1}  # letters on a key with several
        self.key = {ch: min(groups[ch]) if ch in self.shared else ch for ch in self.center}
        keys = len(set(self.key.values()))
        self.family = "QWERTY" if keys == 26 else "ten keys" if keys == 10 else "other merged"
        self.swap = functools.lru_cache(None)(self._swap)

    def _swap(self, typed: str, meant: str) -> float:
        if self.key[typed] == self.key[meant]:
            return 0.0
        (x1, y1), (x2, y2) = self.center[typed], self.center[meant]
        return 0.5 if (x1 - x2) ** 2 + (y1 - y2) ** 2 <= (1.7 * self.apart) ** 2 else 1.0

    def slips(self, typed: str, word: str) -> List[float]:
        """What it takes to have pressed `typed` for each beginning of `word`, shortest first: 0 for a
        letter on the right key, 0.5 for a neighbouring key, 0.6 for two letters in the wrong order,
        0.8 for a letter too many or too few, 1 for a key farther away."""
        a, b = letters(typed), letters(word)
        before: List[float] = []
        row = [0.8 * j for j in range(len(b) + 1)]
        for i, ch in enumerate(a, 1):
            older, before, row = before, row, [0.8 * i]
            for j, want in enumerate(b, 1):
                best = min(before[j] + 0.8, row[j - 1] + 0.8, before[j - 1] + self.swap(ch, want))
                if i > 1 and j > 1 and ch != a[i - 2] and self.swap(ch, b[j - 2]) == 0 == self.swap(a[i - 2], want):
                    best = min(best, older[j - 2] + 0.6)
                row.append(best)
        return row

    def slip(self, typed: str, word: str) -> float:
        return self.slips(typed, word)[-1]

    def related(self, typed: str, word: str) -> bool:
        """Whether `typed` can be an attempt at `word`: about one slip in a short word, one for each
        four letters in a long one."""
        a, b = letters(typed), letters(word)
        longest = max(len(a), len(b))
        if not a or not b or abs(len(a) - len(b)) > (1 if longest < 5 else 2):
            return a == b
        return self.slip(a, b) <= (0.5 if longest <= 2 else 1.0 if longest <= 4 else max(1.6, 0.25 * longest))


# --- the text field -------------------------------------------------------------------------------------


@dataclass(eq=False)
class Press:
    ch: str
    x: Optional[float]  # the keyboard records no place for a finger that slid here, since version 9
    y: Optional[float]
    ts: int
    key_id: int  # its row in key_events
    chosen: bool = False  # the letter was picked with a long press
    slid: bool = False  # the finger went down on another key
    whole: bool = False  # no press: the letter came with its whole word, from a suggestion, a swipe or a paste, say
    board: Optional[Board] = None  # where the place is
    session: int = 0
    # From when on it was known to be meant for which letter; "" from when that was unknown again.
    meant: List[Tuple[int, str]] = field(default_factory=list)

    @property
    def typed(self) -> bool:
        """TapStreamBuffer.Entry.typed: pressed here, also where the place is not known or no longer kept."""
        return self.key_id != 0

    @property
    def known(self) -> bool:
        """TapStreamBuffer.Entry.isKnown: more is known of it than the letter."""
        return self.typed or self.whole


@dataclass(eq=False)
class Char:
    ch: str
    born: int
    press: Optional[Press] = None
    died: Optional[int] = None
    missing: bool = False  # no key deleted it: a recorded text lacks it at its place
    stands_for: Optional[Press] = None  # what typed the letter in whose place another word has this one

    @property
    def alive(self) -> bool:
        return self.died is None

    @property
    def behind(self) -> Optional[Press]:
        return self.press or self.stands_for


class FieldText:
    """The characters of one text field, deleted ones included, in their order."""

    def __init__(self):
        self.chars: List[Char] = []
        self.caret = 0

    def alive(self) -> List[Char]:
        return [c for c in self.chars if c.alive]

    def text(self) -> str:
        return "".join(c.ch for c in self.chars if c.alive)

    def last_read_so(self, text: str, since: int) -> Optional[int]:
        """When the field last read `text`, blanks at the end aside: at `since` or after a later change.
        None if it never did."""
        moments = {since, *(ts for c in self.chars for ts in (c.born, c.died) if ts is not None and ts > since)}
        return next((ts for ts in sorted(moments, reverse=True) if "".join(
            c.ch for c in self.chars if c.born <= ts and (c.died is None or c.died > ts)).rstrip() == text.rstrip()), None)

    def _walk(self, step: int) -> Iterable[Char]:
        i = self.caret - 1 if step < 0 else self.caret
        while 0 <= i < len(self.chars):
            if self.chars[i].alive:
                yield self.chars[i]
            i += step

    def _run(self, step: int) -> List[Char]:
        run = []
        for c in self._walk(step):
            if c.ch not in WORD_CHARS:
                break
            run.append(c)
        return run

    def with_whole_words(self, chars: List[Char]) -> str:
        """The text of `chars` with the rest of the words that it begins and ends in."""
        alive = self.alive()
        first, last = alive.index(chars[0]), alive.index(chars[-1])
        while first and not alive[first - 1].ch.isspace():
            first -= 1
        while last + 1 < len(alive) and not alive[last + 1].ch.isspace():
            last += 1
        return "".join(c.ch for c in alive[first:last + 1])

    def before(self, limit: int = KEPT_BEFORE_CARET) -> str:
        return "".join(c.ch for c, _ in zip(self._walk(-1), range(limit)))[::-1]

    def run_before(self) -> List[Char]:
        return self._run(-1)[::-1]

    def run_after(self) -> List[Char]:
        return self._run(1)

    def active_word(self) -> Optional[List[Char]]:
        """The word at the caret, by the rules of TapWordSuggester.extractActiveWord."""
        left, right = self.run_before(), self.run_after()
        if not left or len(left) + len(right) > MAX_ACTIVE_WORD or not any(c.ch in LETTERS for c in left + right):
            return None
        around = self.before(len(left) + 1)[:-len(left)] + "".join(
            c.ch for c, _ in zip(self._walk(1), range(len(right) + 1)))[len(right):]
        return None if any(map(joins_run_to_token, around)) else left + right

    def insert(self, chars: List[Char]) -> None:
        self.chars[self.caret:self.caret] = chars
        self.caret += len(chars)

    def write(self, text: str, ts: int) -> List[Char]:
        chars = [Char(ch, ts) for ch in text]
        self.insert(chars)
        return chars

    def stood_before(self, word: List[Char], ts: int) -> str:
        """The text up to and with the letters of `word` as it was just before `ts`, when Space was pressed
        or a suggestion tapped: what these put in its place does not belong to it."""
        stood = [c for c in self.chars[:self.chars.index(word[0])] if c.born < ts and (c.died is None or c.died >= ts)]
        return "".join(c.ch for c in stood + word)[-KEPT_BEFORE_CARET:]

    def backspace(self, ts: int) -> Optional[Char]:
        deleted = next(iter(self._walk(-1)), None)
        if deleted:
            deleted.died = ts
            self.caret = self.chars.index(deleted)
        return deleted

    def forward_delete(self, ts: int) -> Optional[Char]:
        deleted = next(iter(self._walk(1)), None)
        if deleted:
            deleted.died = ts
        return deleted

    def replace(self, old: List[Char], new: str, ts: int) -> List[Char]:
        """Writes `new` in the place of `old`; a caret behind the place stays where it was."""
        if not old:
            return self.write(new, ts)
        at = self.chars.index(old[0])
        for c in old:
            c.died = ts
        chars = [Char(ch, ts) for ch in new]
        self.chars[at:at] = chars
        if self.caret > at:
            self.caret += len(chars)
        return chars

    def offset(self) -> int:
        return sum(1 for c in self.chars[:self.caret] if c.alive)

    def move_to(self, offset: int) -> None:
        self.caret = 0
        while offset > 0 and self.caret < len(self.chars):
            offset -= self.chars[self.caret].alive
            self.caret += 1

    def correct_to(self, text: str, ts: int) -> None:
        """The field is known to read `text`: whatever else stands in it is exchanged."""
        alive = self.alive()
        for from_, to, new_from, new_to in reversed(differences("".join(c.ch for c in alive), text)):
            at = self.chars.index(alive[from_]) if from_ < len(alive) else len(self.chars)
            for c in alive[from_:to]:
                c.died, c.missing = ts, True
            self.chars[at:at] = [Char(ch, ts) for ch in text[new_from:new_to]]
            if self.caret > at:
                self.caret += new_to - new_from


def common_ends(a: str, b: str) -> Tuple[int, int]:
    """How many characters `a` and `b` share at the start, and how many of the rest at the end."""
    shorter = min(len(a), len(b))
    start = next((i for i in range(shorter) if a[i] != b[i]), shorter)
    return start, next((i for i in range(shorter - start) if a[-1 - i] != b[-1 - i]), shorter - start)


def lost_start(have: str, text: str) -> int:
    """How many characters at the start of `have` have no counterpart in `text`: all of them when
    nothing in it goes back to `have`."""
    if common_ends(have, text)[0] >= min(len(have), len(text), 10) and text.strip():
        return 0
    old = [(m.start(), m.group().lower()) for m in WORDS.finditer(have)]
    new = [m.group().lower() for m in WORDS.finditer(text)]
    # From each word of `have` on: what the best match with the whole of `text` is worth, a word found
    # in both counting 1 and one in only one of them -0.5.
    row = [-0.5 * (len(new) - j) for j in range(len(new) + 1)]
    best, at = row[0], len(have)
    for start, word in reversed(old):
        below, row = row, [0.0] * len(new) + [row[-1] - 0.5]
        for j in range(len(new) - 1, -1, -1):
            row[j] = max(below[j] - 0.5, row[j + 1] - 0.5, below[j + 1] + 1 if word == new[j] else -1e9)
        if row[0] >= best:
            best, at = row[0], start
    if at == len(have) and difflib.SequenceMatcher(None, have, text, autojunk=False).ratio() >= 0.6:
        return 0
    return 0 if old and at == old[0][0] else at


def differences(have: str, want: str) -> List[Tuple[int, int, int, int]]:
    """Where `have` differs from `want`, as (from, to, from in want, to in want). Whole words are compared
    first, and their letters only where one word took the place of a similar one."""
    first, last = common_ends(have, want)
    if first == len(have) == len(want):
        return []
    # Back to the edges of words, so that none is compared in part.
    while first and have[first - 1] in WORD_CHARS:
        first -= 1
    while last and have[-last] in WORD_CHARS:
        last -= 1
    split = re.compile(r"[A-Za-z'\u2019]+|\s+|.", re.S)
    a, b = (list(split.finditer(text, first, len(text) - last)) for text in (have, want))

    def start(tokens, i, text):
        return tokens[i].start() if i < len(tokens) else len(text) - last

    found = []
    words = difflib.SequenceMatcher(None, [m.group() for m in a], [m.group() for m in b], autojunk=False)
    for tag, i1, i2, j1, j2 in words.get_opcodes():
        if tag == "equal":
            continue
        from_, to = start(a, i1, have), start(a, i2, have)
        new_from, new_to = start(b, j1, want), start(b, j2, want)
        inside = difflib.SequenceMatcher(None, have[from_:to], want[new_from:new_to], autojunk=False)
        if tag == "replace" and inside.ratio() >= 0.5:
            found += [(from_ + i, from_ + j, new_from + k, new_from + l)
                      for part, i, j, k, l in inside.get_opcodes() if part != "equal"]
        else:
            found.append((from_, to, new_from, new_to))
    return found


# --- the presses the keyboard still has -----------------------------------------------------------------


def spelled(presses: List[Press]) -> str:
    """The letters of the presses: an app may turn what was typed into capitals, or an apostrophe into a curved one."""
    return letters_of("".join(press.ch for press in presses))


def without_places(presses: List[Press]) -> List[Press]:
    return [replace(press, x=None, y=None) for press in presses]


def from_another_board(presses: List[Press]) -> List[Press]:
    """Presses on a board that is no longer in use: a letter with a key of its own there is as certain as a picked one."""
    return [replace(press, x=None, y=None, chosen=press.chosen or press.typed and press.ch.lower() not in press.board.shared)
            for press in presses]


class PressBuffer:
    """TapStreamBuffer: the presses behind the letters before the caret, also those before the last Spaces.
    When the caret leaves a word, it is kept how its letters got there until the caret comes back: with their
    places where one of them was picked by a long press, and also for a word that was put in whole."""

    def __init__(self):
        self.presses: List[Press] = []  # a Space is one too
        self.unread: List[List[Press]] = []  # typed before each report of the caret since a word was begun
        self.after_caret: List[Press] = []  # the rest of the word the caret is in
        self.kept: Dict[str, List[Press]] = {}  # by the letters of the word

    def add(self, press: Press) -> None:
        self.presses = (self.presses + [press])[-STREAM_CAPACITY:]

    def add_space(self) -> None:
        self._keep(self._typed_here())
        self.unread = []
        self.add(Press(" ", None, None, 0, 0))

    def drop_last(self) -> None:
        if self.presses:
            self.presses = self.presses[:-1]
        elif self.unread:
            letters = self.unread.pop()[:-1]
            self.unread += [letters] if letters else []

    def put_whole(self, text: str) -> None:
        self.clear()
        for word in text.split() + WORDS.findall(text):
            self._keep([Press(ch, None, None, 0, 0, whole=True) for ch in word])

    def forget_places(self) -> None:
        """The letters are typed on another board from now on, whose keys lie elsewhere."""
        self.presses, self.after_caret = from_another_board(self.presses), from_another_board(self.after_caret)
        self.unread = [from_another_board(letters) for letters in self.unread]
        self.kept = {text: from_another_board(word) for text, word in self.kept.items()}

    def clear(self) -> None:
        self._keep(self._typed_here() + self.after_caret)
        self.presses, self.unread, self.after_caret = [], [], []

    def lose_caret(self) -> None:
        """The app has reported the caret, and only the text can tell whether it is still just behind the last press."""
        typed = self.unread + [self._letters()]
        self.clear()
        self.unread = [letters for letters in typed if letters]

    def resume(self, word: str, caret: int) -> None:
        """The keyboard has read that the caret stands in `word`, after its first `caret` letters."""
        while self.presses and self.presses[-1].ch == " ":
            self.presses.pop()
        found = self.of(word, caret)
        self.presses = self.presses[:len(self.presses) - len(self._letters())] if len(self._typed(word[:caret])) == caret else []
        self.unread = []
        for press in found[:caret]:
            self.add(press)
        self.after_caret = found[caret:]

    def of(self, word: str, caret: Optional[int] = None) -> List[Press]:
        """The press behind each letter of `word`; one that is not `known` where the keyboard has none."""
        caret = len(word) if caret is None else caret
        typed = self._typed(word[:caret])
        after = self.after_caret if spelled(self.after_caret) == letters_of(word[caret:]) else []
        here = [None] * (caret - len(typed)) + typed + (after or [None] * (len(word) - caret))
        # Typed directly in front of a word, the letters were kept as one of their own.
        kept = self.kept.get(letters_of(word)) or self.kept.get(letters_of(word[:caret]), [])
        return [now if now and now.known else replace(then, ch=ch) if then else Press(ch, None, None, 0, 0)
                for ch, now, then in itertools.zip_longest(word, here, kept)]

    def _letters(self) -> List[Press]:
        """The presses since the last Space."""
        start = next((i for i in range(len(self.presses), 0, -1) if self.presses[i - 1].ch == " "), 0)
        return self.presses[start:]

    def _typed_here(self) -> List[Press]:
        """The letters of the word before the caret, as far as they are known without its text."""
        return sum(self.unread, []) + self._letters()

    def _typed(self, text: str) -> List[Press]:
        """The presses that typed the end of `text`, with as many of the unread ones as it goes on from; none when other
        letters stand there now."""
        last = self._letters()
        for start in range(len(self.unread) + 1):
            typed = sum(self.unread[start:], []) + last
            # With no letter typed since the last report the caret may be behind any word that ends in the same letters.
            fits = len(typed) <= len(text) if last else len(typed) == len(text)
            if fits and letters_of(text).endswith(spelled(typed)):
                return typed
        return []

    def _keep(self, word: List[Press]) -> None:
        letters = spelled(word)
        if any(p.chosen or p.whole for p in word):
            self.kept[letters] = word
        elif any(p.typed for p in word):
            now = without_places(word)
            self.kept[letters] = [press if press.known else added for press, added in zip(self.kept.get(letters, now), now)]


# --- what was typed -------------------------------------------------------------------------------------


@dataclass(eq=False)
class Word:
    """One word at the moment the key behind it was pressed or a suggestion was tapped for it, with all
    the keyboard knew of it then."""
    session: int
    build: int
    board: Board
    how: str  # "space": Space, a mark, or Enter where it checks the word too; "enter": Enter elsewhere; "pick": a suggestion
    boundary: str
    ts: int
    typed: str
    before: str  # the text before the caret, this word included
    held: List[Press]  # each letter's press as the keyboard still had it (PressBuffer.of)
    taken_back: frozenset  # the letters that stay in this field: taken back after a correction, or tapped as typed. If they
    # only name keys, the ones taken back stay only where they spell a word, which the app knows (FieldTyping.tookBack)
    texts_seen: Tuple[int, int]  # the field, and how many of its analysed texts were known by then
    typed_chars: List[Char]
    chars: List[Char]  # these, then what was written in their place
    steps: List[Tuple[str, Char]]  # "+" typed and "-" deleted since its first letter
    whole: bool  # typed from its first letter without moving the caret
    offered: Tuple[str, ...] = ()  # the suggestions the keyboard had for it when it was finished
    verdict: Optional[dict] = None  # how the rule decided about it (RuleVerdict), where the phone recorded that
    changed_to: Optional[str] = None  # the correction the keyboard made
    written: str = ""  # what stood there then: that, a tapped suggestion or the typed letters
    # Filled in by `judge_message`:
    earlier: Optional["Word"] = None  # the word this one is a new attempt at
    end: Optional[str] = None  # what stood in its place in the end
    fate: str = ""
    gone: Optional[int] = None  # when its last letter was deleted
    tokens: Tuple[int, ...] = ()  # which of the words standing in the end hold its letters
    token: int = -1  # or, when it was deleted, the first one that was typed in its place

    @property
    def presses(self) -> List[Optional[Press]]:
        return [c.press for c in self.typed_chars]

    @property
    def first_ts(self) -> int:
        return min((c.press.ts for op, c in self.steps if op == "+" and c.press), default=self.ts)


class Message:
    """One text from the empty field to the end."""

    def __init__(self):
        self.field = FieldText()
        self.words: List[Word] = []
        self.seen_until = 0  # a recorded text shows the field as it was then


class Attempt(NamedTuple):
    """Letters that never ended as a word, and when the last of them was typed."""
    ts: int
    family: str
    why: str
    letters: int


class Typist:
    """Goes through the recorded events in order, typing them and remembering what the keyboard did."""

    def __init__(self):
        self.messages: List[Message] = []
        self.unfinished: List[Attempt] = []
        self.texts: List[List[str]] = []  # by field, the texts the keyboard had analysed
        self.steps: List[Tuple[str, Char]] = []

    # What the keyboard forgets when another field takes the focus.
    def new_field(self) -> None:
        self.buffer = PressBuffer()
        self.follows_text = False
        self.taken_back: set = set()
        self.texts.append([])
        self.start_message()

    def start_message(self) -> None:
        self.message = Message()
        self.messages.append(self.message)
        self.field = self.message.field
        self.steps, self.whole = [], False
        self.last_word: Optional[Word] = None

    def drop_attempt(self, why: str) -> None:
        """The letters typed since the last word never became one."""
        typed = [c for op, c in self.steps if op == "+"]
        if typed:
            standing = any(c.alive for c in typed)
            self.unfinished.append(Attempt(
                typed[-1].born, self.board.family, why if standing else "deleted before the word was finished", len(typed)))
        self.steps, self.whole = [], False

    def leave_field(self) -> None:
        self.drop_attempt("the field was left without a Space behind it")

    def forget_caret(self, ts: int) -> None:
        """The caret is somewhere else; the keyboard finds out where when it reads the field."""
        self.finish_word_left(ts)
        self.buffer.clear()
        self.follows_text = False

    def finish_word_left(self, ts: int) -> None:
        """The caret left the word it was in: with something behind it, that word was finished then."""
        word = self.field.run_before() + self.field.run_after()
        if word and self.field.alive()[-1] is not word[-1]:
            self.tell(word, ts)

    def tell(self, chars: List[Char], ts: int, known: bool = True) -> None:
        """What MeantLetters tells of the presses behind these letters: each was meant for the letter that stands there now, or,
        not `known`, that is unknown again. Of a press in an earlier session nothing is told."""
        for char in chars:
            press, meant = char.behind, letters(char.ch) if known else ""
            if press and press.session == self.id and meant != (press.meant[-1][1] if press.meant else ""):
                press.meant.append((ts, meant))

    def rewrite(self, word: List[Char], new: str, ts: int) -> List[Char]:
        """The field shows `new` in the place of `word` (MeantLetters.becomes): their letters are taken one by one, if there are
        as many."""
        chars = self.field.replace(word, new, ts)
        if any(c.ch.isspace() for c in word):
            return chars  # not a word: nothing is told
        typed, now = ([c for c in some if c.ch in LETTERS] for some in (word, chars))
        one_by_one = len(typed) == len(now) and not any(c.ch.isspace() for c in chars)
        if one_by_one:
            for letter, char in zip(typed, now):
                char.stands_for = letter.behind
        self.tell(now if one_by_one else typed, ts, known=one_by_one)
        return chars

    def read_field(self, ts: int) -> None:
        """After a short pause the keyboard has read what stands at the caret, where it did not know."""
        if self.follows_text or ts - self.last_ts <= FIELD_READ_MS:
            return
        self.follows_text = True
        before, after = ("".join(c.ch for c in run) for run in (self.field.run_before(), self.field.run_after()))
        if self.field.active_word():
            self.buffer.resume(before + after, len(before))
        else:
            self.buffer.unread = []

    # --- one session ---

    def session(self, row: sqlite3.Row, board: Board, events: list, same_field: bool) -> None:
        if not same_field:
            self.leave_field()
            self.new_field()
        elif board is not self.board:
            self.buffer.forget_places()
        self.id, self.build, self.board = row["id"], row["version_code"], board
        self.new_word_ends = self.build >= ENTER_CHECKS_FROM
        self.enter_checks = self.new_word_ends and (row["input_type"] or 0) & 0xFFF not in ADDRESS_FIELDS
        self.every_mark_checks = self.build >= EVERY_MARK_CHECKS_FROM and bool(board.shared)
        if self.new_word_ends:
            events = with_undone_first(events)
        self.texts_recorded = row["message_id"] is not None  # from build 63 on
        self.last_kind, self.last_ts = "", 0
        self.undo_ts: Optional[int] = None
        word_number = None
        for ts, what, r in events:
            if what == "text":
                self.see_text(r["text"], r["caret_end"], ts)
                if r["reason"] == "analyze":
                    self.texts[-1].append(r["text"])
            elif what == "ui":
                self.panel(r["control_id"], ts)
            elif what == "correction":
                self.correction(r, ts)
                self.last_kind = r["kind"]
                if r["kind"] not in ("suggestion_ignored", "dict_add"):
                    word_number = None
            elif r["event_type"] in _TYPING_KEYS:
                kind, shown = r["event_type"], r["active_word_before"]
                if self.new_word_ends and kind == "long_press" and self.checks_word(r["key_label"] or ""):
                    kind = "boundary"  # a mark from a popup ends the word like a tapped one
                if shown and not self.field.chars:
                    self.field.write(shown, ts)  # text from before the recording: only this word is known
                elif kind in _LETTER_KEYS and ts - self.last_ts >= EDITOR_DELAY_MS:
                    self.see_word(shown, ts)
                if (word_number is not None and r["word_seq"] is not None and r["word_seq"] > word_number
                        and self.last_kind in _LETTER_KEYS and self.field.run_before()):
                    # it took the editor's report for a caret moved by hand: the presses stay, the caret is lost
                    self.finish_word_left(ts)
                    self.buffer.lose_caret()
                    self.follows_text = False
                word_number = r["word_seq"] if r["word_seq"] is not None else word_number
                getattr(self, "key_" + kind)(r, ts, r["key_label"] or "")
                self.last_kind, self.last_ts = kind, ts
        if row["final_text"] is not None:
            self.see_final_text(row["final_text"], row["ended_at_ms"] or self.last_ts)

    def see_final_text(self, text: str, ts: int) -> None:
        """The text stored when the session ended. In a field that is empty by then (a message was sent)
        it is the last text the keyboard had read, which can be older than the last keys: the field once
        read so. Those keys were typed all the same, and no text shows what became of their words."""
        old = text.strip() and self.field.text().rstrip() != text.rstrip()
        read_at = self.field.last_read_so(text, self.message.seen_until) if old else None
        if read_at is None:
            self.see_text(text, None, ts)
        else:
            self.message.seen_until = read_at

    def see_text(self, text: str, caret: Optional[int], ts: int) -> None:
        have = self.field.text()
        if have.strip() and have != text:
            sent = self.sent_characters(have, text)
            if sent:
                self.end_message(sent, ts)
        if self.field.text() != text:
            if self.field.chars:
                self.drop_attempt("the text was changed by something else")
            self.field.correct_to(text, ts)
        if caret is not None and caret != self.field.offset():
            self.drop_attempt("the caret was moved")
            self.forget_caret(ts)
            self.field.move_to(caret)
        self.message.seen_until = ts

    def sent_characters(self, have: str, text: str) -> int:
        """How many characters at the start of the field were sent or cleared, by the app or a button,
        before the rest was typed: `text` lacks them, and no Backspace reached their letters in between.
        A deleted Space tells nothing: punctuation takes the place of the one behind a tapped suggestion."""
        count = lost_start(have, text)
        if count in (0, len(have)):
            return count
        alive = self.field.alive()
        last, following = max(c.born for c in alive[:count] if c.ch in WORD_CHARS), alive[count].born
        deleted = any(c.died is not None and last < c.died <= following and c.born <= last and c.ch in WORD_CHARS
                      for c in self.field.chars)
        return 0 if deleted or following <= last else count

    def end_message(self, count: int, ts: int) -> None:
        """The first `count` characters are gone as they stood; what was typed since is a new message."""
        ended, alive = self.message, self.field.alive()
        ended.seen_until = ts
        if count == len(alive):
            self.drop_attempt("the text was sent or cleared")
            self.start_message()
            self.forget_caret(ts)
            return
        last = max(c.born for c in alive[:count] if c.ch in WORD_CHARS)
        cut = self.field.chars.index(alive[count - 1]) + 1
        while self.field.chars[cut].born <= last:
            cut += 1
        steps, whole, last = self.steps, self.whole, self.last_word
        self.start_message()
        self.field.chars, self.field.caret = ended.field.chars[cut:], ended.field.caret - cut
        ended.field.chars = ended.field.chars[:cut]
        sent = {id(c) for c in ended.field.chars}
        self.message.words = [w for w in ended.words if not any(id(c) in sent for c in w.chars)]
        ended.words = [w for w in ended.words if w not in self.message.words]
        self.steps, self.whole, self.last_word = steps, whole, last
        for word in self.message.words:
            word.before = self.field.stood_before(word.typed_chars, word.ts)

    def see_word(self, shown: Optional[str], ts: int) -> None:
        """A key recorded another word at the caret than this one: the caret was moved by touch."""
        run = self.field.run_before() + self.field.run_after()
        mine = "".join(c.ch for c in run)
        if shown is None or mine.startswith(shown):
            return
        if shown and mine.endswith(shown) and not self.field.run_after():
            self.start_word_at(run[-len(shown):])
            return
        self.drop_attempt("the caret was moved")
        self.forget_caret(ts)
        if len(run) and abs(len(shown) - len(mine)) <= 2 and difflib.SequenceMatcher(
                None, mine, shown, autojunk=False).ratio() > 0.6:
            self.correct_word(run, shown, ts)
            return
        here = self.field.offset()
        places = [m.end() for m in WORDS.finditer(self.field.text()) if m.group() == shown]
        if places:
            self.field.move_to(min(places, key=lambda end: abs(end - here)))
        else:
            touching = self.field.before(1)
            self.field.write((" " if touching and touching in WORD_CHARS else "") + shown, ts)

    def start_word_at(self, letters: List[Char]) -> None:
        """The word began with these: what stood in front of them had been sent, or stands elsewhere."""
        own = [step for step in self.steps if step[1] in letters]
        self.steps = [step for step in self.steps if step[1] not in letters]
        self.drop_attempt("the text was sent or cleared")
        self.steps, self.whole = own, True
        self.buffer.presses = self.buffer.presses[-len(letters):]
        self.field.chars.insert(self.field.chars.index(letters[0]), Char(" ", letters[0].born))
        self.field.caret += 1

    def correct_word(self, run: List[Char], shown: str, ts: int) -> None:
        text, start = self.field.text(), self.field.offset() - len(self.field.run_before())
        self.field.correct_to(text[:start] + shown + text[start + len(run):], ts)
        self.field.move_to(start + len(shown))

    # --- keys ---

    def key_tap(self, r, ts: int, label: str, chosen: bool = False) -> None:
        if len(label) == 1 and label in WORD_CHARS:
            press = Press(label, r["canonical_x"], r["canonical_y"], ts, r["id"], chosen, slid(r), board=self.board, session=self.id)
            self.type_letter(Char(label, ts, press))
            return
        if self.field.run_before():
            self.drop_attempt("ended by another character")
        if label == " ":
            self.buffer.add_space()
        else:
            self.buffer.clear()
        self.field.write(label, ts)

    def key_long_press(self, r, ts: int, label: str) -> None:
        if len(label) == 1 and label in LETTERS:
            self.key_tap(r, ts, label, chosen=True)
            return
        if self.field.run_before():
            self.drop_attempt("ended by another character")
        self.forget_caret(ts)
        self.field.write(label, ts)

    key_literal_flick = key_long_press
    key_literal_qwerty = key_long_press

    def type_letter(self, char: Char) -> None:
        self.read_field(char.born)
        if not self.field.run_before() and not self.field.run_after():
            if any(op == "+" and c.alive for op, c in self.steps):
                self.drop_attempt("the caret was moved")
            if not self.texts_recorded:
                self.texts[-1].append(self.field.text())  # analysed in the pause after each word
            if not any(op == "+" for op, _ in self.steps):
                self.steps, self.whole = [], True  # only letters of an earlier word were deleted
        self.buffer.add(char.press)
        self.steps.append(("+", char))
        self.field.insert([char])

    def key_backspace(self, r, ts: int, label: str) -> None:
        if self.undo_ts is not None and ts - self.undo_ts <= 60:
            self.undo_ts = None  # the key that undid a correction, already carried out
            return
        self.read_field(ts)
        run = self.field.run_before()
        deleted = self.field.backspace(ts)
        self.buffer.drop_last()
        if deleted is None:
            return
        self.tell([deleted], ts, known=False)
        if run:
            self.steps.append(("-", deleted))
        else:
            self.drop_attempt("deleted before the word was finished")
        if len(run) <= 1:
            self.follows_text = False

    def key_forward_delete(self, r, ts: int, label: str) -> None:
        self.follows_text = False
        self.buffer.after_caret = self.buffer.after_caret[1:]
        deleted = self.field.forward_delete(ts)
        if deleted:
            self.tell([deleted], ts, known=False)
        self.drop_attempt("edited in the middle")

    def key_enter(self, r, ts: int, label: str) -> None:
        self.read_field(ts)
        if self.enter_checks:
            self.finish("space", "\n", self.word_read(self.field.active_word(), r["active_word_before"], ts), r, ts)
        else:
            self.finish("enter", "\n", self.field.active_word(), r, ts)
        self.buffer.clear()
        self.field.write("\n", ts)

    def key_swipe(self, r, ts: int, label: str) -> None:
        self.drop_attempt("swiped")
        self.forget_caret(ts)
        before = self.field.before(1)
        self.field.write((" " if before and not before.isspace() else "") + label, ts)
        self.buffer.put_whole(label)

    def key_nav(self, r, ts: int, label: str) -> None:
        self.drop_attempt("the caret was moved")
        self.forget_caret(ts)
        self.field.move_to(max(0, self.field.offset() + {-10: -1, -11: 1}.get(r["key_code"], 0)))

    def key_trackpad(self, r, ts: int, label: str) -> None:
        self.drop_attempt("the caret was moved")
        self.forget_caret(ts)

    def key_boundary(self, r, ts: int, label: str) -> None:
        self.read_field(ts)
        active = self.field.active_word()
        if label != " " and self.last_kind == "tap_suggestion_accepted" and self.field.before(1) == " ":
            self.field.backspace(ts)  # punctuation takes the place of the Space a suggestion added
        active = self.word_read(active, r["active_word_before"], ts)
        self.finish("space", label, active if self.checks_word(label) else None, r, ts)
        if label == " ":
            self.buffer.add_space()
        else:
            self.buffer.clear()
        self.field.write(label, ts)

    def key_ignored(self, r, ts: int, label: str) -> None:
        pass

    key_boundary_absorbed = key_backspace_swipe = key_ignored

    def checks_word(self, mark: str) -> bool:
        """Whether Space or this mark, tapped or from a popup, checks the word before it. A saved form that goes on with the
        mark (`w/o`) is no exception here: which forms were saved is not recorded."""
        return mark in CHECKED_BOUNDARIES or (
            self.every_mark_checks and len(mark) == 1 and mark not in WORD_CHARS and not joins_run_to_token(mark))

    def word_read(self, active: Optional[List[Char]], shown: Optional[str], ts: int) -> Optional[List[Char]]:
        """The word at the caret, `active` by the keys typed so far, for a key that read `shown` there."""
        if self.stands_alone(shown):
            return self.field.run_before()
        if shown is None and self.new_word_ends and not self.field.run_after():
            self.drop_attempt("the keyboard read no word before the key")
            return None
        if shown is None or shown == "".join(c.ch for c in active or []):
            return active
        self.drop_attempt("the text was changed by something else")
        self.correct_word(self.field.run_before() + self.field.run_after(), shown, ts)
        self.buffer.resume(shown, len(shown))
        return self.field.active_word()

    def stands_alone(self, shown: Optional[str]) -> bool:
        """Whether `shown` was typed directly in front of another word, and is one of its own (WordEnd.wordBefore)."""
        return self.new_word_ends and bool(self.field.run_after()) and shown == "".join(c.ch for c in self.field.run_before())

    def finish(self, how: str, boundary: str, active: Optional[List[Char]], r, ts: int) -> None:
        """This key ends the word at the caret, when there is one and the caret is behind it."""
        if not active or len(active) > len(self.field.run_before()):
            self.drop_attempt("the caret stood inside the word" if active else "ended by another character")
            return
        word = self.end_word(how, boundary, active, ts)
        word.offered = tuple(json.loads(r["suggestions_json"] or "[]"))
        word.verdict = recorded_verdict(r)

    def end_word(self, how: str, boundary: str, active: List[Char], ts: int) -> Word:
        typed = "".join(c.ch for c in active)
        word = Word(
            session=self.id, build=self.build, board=self.board, how=how, boundary=boundary, ts=ts, typed=typed,
            before=self.field.before(), held=self.buffer.of(typed), taken_back=frozenset(self.taken_back),
            texts_seen=(len(self.texts) - 1, len(self.texts[-1])),
            typed_chars=list(active), chars=list(active), steps=self.steps, whole=self.whole, written=typed)
        self.message.words.append(word)
        self.tell(active, ts)
        self.steps, self.whole = [], False
        self.last_word = word
        return word

    # --- corrections and panels ---

    def correction(self, r, ts: int) -> None:
        kind, before, after = r["kind"], r["before_word"] or "", r["after_word"] or ""
        if kind in ("suggestion_ignored", "dict_add", "swipe_commit"):
            return
        if kind == "auto_correct":
            self.auto_corrected(before, after, ts)
        elif kind in _UNDONE:
            self.taken_back_by_hand(before, after, r["context_after"] or "", ts)
        elif kind == "tap_suggestion_accepted":
            self.picked(before, after, ts)
            self.last_word.verdict = recorded_verdict(r)
        else:
            self.other_edit(kind, before, after, ts)
        if kind in ("auto_correct", "tap_suggestion_accepted") and r["outcome"] == "unverified" and self.last_word:
            self.tell(self.last_word.typed_chars, ts, known=False)  # the field did not show what was written

    def auto_corrected(self, before: str, after: str, ts: int) -> None:
        word = self.last_word
        old = [c for c in word.chars if c.alive] if word and word.typed == before else []
        if "".join(c.ch for c in old) != before:
            self.drop_attempt("the text was changed by something else")
            return
        word.chars = word.chars + self.rewrite(old, after, ts)
        word.written = word.changed_to = after

    def taken_back_by_hand(self, before: str, after: str, left: str, ts: int) -> None:
        """A tap on the typed letters leaves what ended the word (`left`); Backspace takes it along."""
        self.keep(after)
        alive = [c for c in self.field.chars[:self.field.caret] if c.alive]
        text = "".join(c.ch for c in alive)
        end = next((n for n in (len(text) - 1, len(text)) if n >= 0 and text[:n].endswith(before)), None)
        self.drop_attempt("changed in another way")
        if end is None:
            return
        old = alive[end - len(before):end]
        word = next((w for w in reversed(self.message.words) if any(c in w.chars for c in old)), None)
        new = self.field.replace(old, after, ts)
        if left:
            presses = word.presses if word and word.typed == after else []
        else:
            for c in alive[end:]:
                c.died = ts
            self.buffer.resume(after, len(after))
            presses = [press if press.key_id else None for press in self.buffer.of(after)]
            self.undo_ts = ts
        for char, press in zip(new, presses):
            char.press = press
        if word:
            word.chars = word.chars + new
            if word.typed == after:
                for char, typed in zip(new, word.typed_chars):
                    char.stands_for = typed.behind
        self.tell(new, ts)
        self.follows_text = False

    def keep(self, word: str) -> None:
        self.taken_back.add(letters_of(word))

    def picked(self, before: str, after: str, ts: int) -> None:
        run = self.field.run_before() + ([] if self.stands_alone(before) else self.field.run_after())
        if "".join(c.ch for c in run) != before:
            self.drop_attempt("the text was changed by something else")
            self.correct_word(run, before, ts)
            run = self.field.run_before() + self.field.run_after()
        inside = len(run) - len(self.field.run_before())
        word = self.end_word("pick inside" if inside else "pick", " ", run, ts)
        following = "".join(c.ch for c, _ in zip(self.field._walk(1), range(inside + 1)))
        word.chars = word.chars + self.rewrite(run, after, ts)
        word.written = after
        if after == before and all(p.chosen or p.whole or p.ch.lower() not in self.board.shared for p in word.held):
            self.keep(after)
        self.field.caret = self.field.chars.index(word.chars[-1]) + 1 if after else self.field.caret
        if not following[len(following.rstrip(" .,!?;:")):]:
            self.field.write(" ", ts)
        self.forget_caret(ts)
        self.buffer.put_whole(after)

    def other_edit(self, kind: str, before: str, after: str, ts: int) -> None:
        self.drop_attempt("changed in another way")
        self.forget_caret(ts)
        put_in = after
        if kind in ("next_word_accepted", "voice_commit"):
            touching = self.field.before(1)
            self.field.write((" " if touching and not touching.isspace() else "") + after + " ", ts)
        elif before and after:
            at = self.field.text().rfind(before)
            if at >= 0:
                old = self.field.alive()[at:at + len(before)]
                new = self.rewrite(old, after, ts)
                put_in = self.field.with_whole_words(new)
                word = next((w for w in reversed(self.message.words) if any(c in w.chars for c in old)), None)
                if word:
                    word.chars = word.chars + new
        elif kind == "word_deleted":
            self.tell(self.field.run_before() + self.field.run_after(), ts, known=False)
        if kind in _WHOLE_WORDS:
            self.buffer.put_whole(put_in)

    def panel(self, control: str, ts: int) -> None:
        if control == "utility_clear_all":
            self.end_message(len(self.field.alive()), ts)
            self.texts.append([])
        elif control in ("utility_paste", "utility_cut", "utility_undo"):
            self.drop_attempt("changed in another way")
            self.forget_caret(ts)


_LETTER_KEYS = ("tap", "long_press", "literal_flick", "literal_qwerty", "backspace")
_UNDONE = ("auto_correct_reverted", "suggestion_reverted")
# What puts words into the text in one piece (FieldTyping.putIn), besides the suggestions and swipes.
_WHOLE_WORDS = frozenset(("next_word_accepted", "voice_commit", "swipe_alt_accepted", "cross_space_merge", "backward_fix_accepted",
                          "backward_alt_accepted", "issue_chip_accepted", "panel_fix_accepted", "fix_all_accepted"))
_TYPING_KEYS = frozenset(name[4:] for name in vars(Typist) if name.startswith("key_")) - {"ignored"}


def with_undone_first(events: list) -> list:
    """The events with each correction that a Backspace takes back before that Backspace, as older builds recorded them."""
    events = list(events)
    for i in range(1, len(events)):
        (_, before, key), (_, what, r) = events[i - 1], events[i]
        if (what == "correction" and r["kind"] in _UNDONE and not r["context_after"]
                and before == "key" and key["event_type"] == "backspace"):
            events[i - 1], events[i] = events[i], events[i - 1]
    return events


def letters_of(word: str) -> str:
    """The form in which the keyboard keeps the letters that stay (KeptWords)."""
    return word.replace("\u2019", "'").lower()


def slid(r) -> bool:
    """Whether the finger went down on another key than the one it typed."""
    if "key_changed" in r.keys() and r["key_changed"] is not None:
        return bool(r["key_changed"])
    if None in (r["down_x"], r["down_y"], r["key_center_x"], r["key_width_px"]):
        return False
    return (abs(r["down_x"] - r["key_center_x"]) - r["key_width_px"] / 2 > SLIDE_PX
            or abs(r["down_y"] - r["key_center_y"]) - r["key_height_px"] / 2 > SLIDE_PX)


def recorded_verdict(r) -> Optional[dict]:
    """How the rule decided about the word that ended with this row; a database before version 10 has no place for it."""
    return json.loads(r["rule_json"]) if "rule_json" in r.keys() and r["rule_json"] else None


# --- reading the recording ------------------------------------------------------------------------------


class Recording(NamedTuple):
    sessions: List[sqlite3.Row]  # with keys, typed in ordinary fields of other apps, oldest first
    events: Dict[int, List[Tuple[int, str, sqlite3.Row]]]
    left_out: Counter[str]  # sessions with keys that are not used, by reason
    files: Dict[int, str]  # by session, the file of the board without rows that it was typed on


def load(phone_db: Path) -> Recording:
    con = sqlite3.connect(f"file:{phone_db}?mode=ro", uri=True)
    con.row_factory = sqlite3.Row
    try:
        events: Dict[int, list] = collections.defaultdict(list)
        # At one moment an undone correction comes before its Backspace, any other one after its key.
        for r in con.execute("SELECT * FROM key_events"):
            events[r["session_id"]].append((r["ts_ms"], 1, r["id"], "key", r))
        with_keys = set(events)
        for r in con.execute("SELECT * FROM correction_events WHERE outcome IN ('applied', 'unverified')"):
            undo = r["kind"] in _UNDONE
            events[r["session_id"]].append((r["ts_ms"], 0 if undo else 2, r["id"], "correction", r))
        whole_texts = {revision.id: revision.text for revision in message_revisions.revisions(con)}
        for r in con.execute("SELECT * FROM message_revisions"):
            if whole_texts[r["id"]] is None:
                raise ValueError(f"message_revisions {r['id']} does not give back a text of its recorded length")
            events[r["session_id"]].append((r["ts_ms"], 3, r["id"], "text", {**dict(r), "text": whole_texts[r["id"]]}))
        for r in con.execute("SELECT * FROM ui_events WHERE outcome IN ('applied', 'dispatched')"):
            events[r["session_id"]].append((r["ts_ms"], 4, r["id"], "ui", r))
        rows = con.execute("SELECT * FROM typing_sessions ORDER BY started_at_ms, id").fetchall()
        files = free_boards.files(con)
    finally:
        con.close()
    # A board without rows can get other keys under the same id, or another id with the same keys: which ones it had, the
    # presses say.
    on_file = [(sid, r) for sid, found in events.items() for *_, what, r in found if what == "key" and r["geometry_id"] in files]
    typed_on = {sid: files[r["geometry_id"]] for sid, r in on_file}
    ids = {*map(free_boards.id_of, files.values()), *(r["qwerty_design"] for _, r in on_file)}
    sessions, left_out = [], collections.Counter()
    for row in rows:
        if row["id"] not in with_keys:
            continue
        origin = word_evidence.session_origin(row, set(row.keys()))
        if origin != "organic":
            left_out["typed in a number field" if origin == "number_field" else "practice in the keyboard's own app"] += 1
        elif "content_withheld" in row.keys() and row["content_withheld"]:
            left_out["its text is not stored"] += 1
        elif row["qwerty_design"] in ids and row["id"] not in typed_on:
            left_out["no press says which keys its board had"] += 1
        else:
            sessions.append(row)
    return Recording(sessions, {
        sid: [(ts, what, r) for ts, _, _, what, r in sorted(found, key=lambda e: e[:3])]
        for sid, found in events.items()}, left_out, typed_on)


def rebuild(recording: Recording, board_of: Callable[[sqlite3.Row], Board]) -> Typist:
    typist, last = Typist(), None
    for row in recording.sessions:
        same_field = bool(last and row["message_id"] and row["message_id"] == last["message_id"])
        typist.session(row, board_of(row), recording.events[row["id"]], same_field)
        last = row
    typist.leave_field()
    return typist


# --- what became of the words ---------------------------------------------------------------------------


class Token(NamedTuple):
    first: int
    last: int
    text: str
    born: int


def tokens_of(chars: List[Char]) -> List[Token]:
    """The words that stand in the field, with the places of their first and last character."""
    found, run = [], []
    for i, c in enumerate(chars + [Char(" ", 0)]):
        if not c.alive:
            continue
        if c.ch in WORD_CHARS:
            run.append(i)
        elif run:
            found.append(Token(run[0], run[-1], "".join(chars[k].ch for k in run), min(chars[k].born for k in run)))
            run = []
    return found


def judge_message(message: Message) -> List[Word]:
    """Finds what stood in the place of each word in the end, and returns the words that are no new
    attempt at an earlier one. A word some of whose characters still stand is what stands there now. One
    that was deleted whole is compared, in order, with the words typed in its place afterwards."""
    chars = message.field.chars
    tokens = tokens_of(chars)
    place = {id(c): i for i, c in enumerate(chars)}
    token_at = {i: n for n, t in enumerate(tokens) for i in range(t.first, t.last + 1)}
    owner: Dict[int, Word] = {}
    words, deleted = [], []
    shares: Dict[int, List[Word]] = collections.defaultdict(list)
    for w in message.words:
        w.earlier = next((owner[id(c)] for c in w.chars if id(c) in owner), None)
        for c in w.chars:
            owner.setdefault(id(c), w)
        w.chars = [c for c in w.chars if id(c) in place]  # a corrected text can scatter a word's letters
        if w.earlier is not None:
            continue
        words.append(w)
        standing = sorted({token_at[place[id(c)]] for c in w.chars if c.alive and c.ch in WORD_CHARS})
        if standing:
            w.fate, w.end = "stands", " ".join(tokens[n].text for n in range(standing[0], standing[-1] + 1))
            w.tokens = tuple(standing)
            for n in standing:
                shares[n].append(w)
            following = tokens[standing[-1] + 1] if standing[-1] + 1 < len(tokens) else None
            if (len(standing) == 1 and following and following.born > w.ts
                    and w.board.slip(w.typed, w.end + following.text) < w.board.slip(w.typed, w.end) - 0.3):
                w.end = f"{w.end} {following.text}"  # the end of a run-on, typed again behind a Space
        else:
            w.gone = max(c.died for c in w.chars if c.died is not None)
            w.fate = "missing" if any(c.missing for c in w.chars if c.died == w.gone) else "deleted"
            deleted.append(w)
    for n, together in shares.items():
        if len(together) > 1:
            for w in together:
                w.fate = "run together"
    done = set()
    for w in sorted(deleted, key=lambda w: w.gone):
        if id(w) not in done:
            done.update(id(d) for d in _retyped(w, deleted, chars, place, tokens))
    # The words typed in the place of a deleted one are later attempts at it.
    first_tries: Dict[int, Word] = {}
    for w in sorted(words, key=lambda w: w.ts):
        places = [w.token] if w.gone is not None else w.tokens
        first = next((first_tries[n] for n in places if n in first_tries), None)
        if first is not None and w.first_ts >= first.gone:
            w.earlier = first
        elif w.fate == "retyped":
            first_tries.setdefault(w.token, w)
            if " " in w.end:
                first_tries.setdefault(w.token + 1, w)
    return [w for w in words if w.earlier is None]


def _retyped(word: Word, deleted: List[Word], chars, place, tokens) -> List[Word]:
    """Compares the words deleted in one go, `word` the first of them, with what was typed there next."""
    spots = {id(w): [place[id(c)] for c in w.chars] for w in deleted}
    low, high = min(spots[id(word)]), max(spots[id(word)])
    while low and (not chars[low - 1].alive or chars[low - 1].born >= word.gone):
        low -= 1
    while high < len(chars) - 1 and (not chars[high + 1].alive or chars[high + 1].born >= word.gone):
        high += 1
    typed_at = sorted(chars[i].born for i in range(low, high + 1))
    burst = [w for w in deleted if w.gone >= word.gone and low <= min(spots[id(w)]) and max(spots[id(w)]) <= high
             and not any(word.gone < born <= w.gone for born in typed_at)]
    end = max(w.gone for w in burst)
    burst.sort(key=lambda w: min(spots[id(w)]))
    _pair(burst, [n for n, t in enumerate(tokens) if t.first >= low and t.last <= high and t.born >= end], tokens)
    return burst


def _pair(old: List[Word], new: List[int], tokens: List[Token]) -> None:
    """Gives the deleted words the new ones that can be the same words, keeping the order. One old word
    can become two (a missing Space), where that fits better.

    Deleting goes back to the wrong word and typing goes on from there, so the words come again from the
    first one on. The first that does not ends the comparison, and at most one other word may slip in
    before each: behind that stands another text, however alike two words of it are."""
    # By (words, tokens) used up: how well the rest fits, and the pairs that make it so.
    best: Dict[Tuple[int, int], Tuple[float, tuple]] = collections.defaultdict(lambda: (0.0, ()))
    for i in range(len(old) - 1, -1, -1):
        for start in range(len(new) - 1, -1, -1):
            options = [(0.0, ())]
            for j in range(start, min(start + 2, len(new))):
                w, text = old[i], tokens[new[j]].text

                def offer(meant, used):
                    off = w.board.slip(w.typed, meant) / max(len(letters(w.typed)), len(letters(meant)))
                    value, rest = best[i + 1, j + used]
                    options.append((value + 1 - off - 0.1 * (j - start), ((i, j, used), *rest)))

                if w.board.related(w.typed, text):
                    offer(text, 1)
                if j + 1 < len(new):
                    both = text + tokens[new[j + 1]].text
                    if w.board.related(w.typed, both) and w.board.slip(w.typed, both) < w.board.slip(w.typed, text):
                        offer(both, 2)
            best[i, start] = max(options, key=lambda option: option[0])
    for i, j, used in best[0, 0][1]:
        w = old[i]
        w.fate, w.end, w.token = "retyped", " ".join(tokens[n].text for n in new[j:j + used]), new[j]


# --- classes --------------------------------------------------------------------------------------------

# What each class says about its words. The word that was meant is always the one that stood there in the
# end, so a wrong word nobody noticed counts as meant.
CLASSES = {
    "kept": "Space left the typed letters and they stayed",
    "auto_kept": "Space changed them and it stayed",
    "auto_undone": "Space changed them and the change was undone or typed over",
    "picked": "a suggestion was tapped for the finished word",
    "fixed_inside": "letters were deleted and typed again before Space: judged are the first ones, right in a few words",
    "fixed_after": "Space left them and the word was changed afterwards",
    "joined": "a missing Space: two words typed as one",
}


@dataclass(eq=False)
class Case:
    """A word to replay: what Space was given, or would have been, and what it should have written."""
    word: Word
    kind: str
    meant: str
    typed: str
    before: str
    presses: List[Press]
    held: List[Optional[Press]]


def same_word(a: str, b: str) -> bool:
    return letters_of(a) == letters_of(b)


def finished(board: Board, typed: str, picked: str) -> bool:
    """Whether the typed letters reach the end of the picked word, rather than only a part of it."""
    a, b = letters(typed), letters(picked)
    if not a or not b:
        return False
    costs = board.slips(a, b)
    if board.key[a[-1]] == board.key[b[-1]] and len(a) >= len(b) - 1:
        return True
    return costs[-1] <= min(costs[:-1])


def typed_on(word: Word) -> Optional[Tuple[str, List[Press]]]:
    """The letters and presses Space would have got had a word fixed before Space not been fixed: those
    pressed before the first deletion, then the rest of the word as it was pressed in the end.

    The first presses are an attempt at some beginning of the word that was meant; which one is decided
    by the slips it takes (Board.slips). None when that is unclear: another beginning fits almost as well,
    the last letter is also the one that comes next (a wrong letter, or one left out?), or the slips are
    too many for the same word. None as well when the letters that stood at Space do not match the word."""
    if not word.whole:
        return None
    first: List[Char] = []
    for op, c in word.steps:
        if op == "-":
            break
        first.append(c)
    board, meant = word.board, letters(word.end)
    stood = word.typed_chars
    spots = [i for i, c in enumerate(stood) if c.ch in LETTERS]
    if len(spots) != len(meant) or any(board.swap(stood[i].ch.lower(), m) > 0.5 for i, m in zip(spots, meant)):
        return None
    tried = letters("".join(c.ch for c in first))
    if not tried:
        return None
    costs = board.slips(tried, meant)
    reached = min(range(len(costs)), key=costs.__getitem__)
    if costs[reached] > max(1.0, 0.34 * len(tried)):
        return None
    if any(cost < costs[reached] + 0.25 for i, cost in enumerate(costs) if i != reached):
        return None
    last = board.key[tried[-1]]
    if 0 < reached < len(meant) and board.key[meant[reached - 1]] != last == board.key[meant[reached]]:
        return None
    rest = stood[spots[reached]:] if reached < len(spots) else []
    chars = first + rest
    return "".join(c.ch for c in chars), [c.press for c in chars]


def classify(word: Word) -> Tuple[Optional[str], str]:
    """(class, the word that was meant), or (None, why the word is left out)."""
    if word.how == "enter":  # judged is what Space writes, and Enter leaves some words that Space changes
        return None, "ended by Enter"
    if word.fate == "deleted":
        return None, "deleted and not typed again"
    if word.fate == "missing":  # cut or cleared, or typed at another place than the recording tells
        return None, "missing from its place in the next recorded text"
    if word.how == "pick inside":
        return None, "a suggestion was tapped with the caret inside the word"
    board, typed, written, end = word.board, word.typed, word.written, word.end
    if any(p is None or (p.x is None and not p.slid) for p in word.presses):
        return None, "some of its letters have no recorded press"
    if any(p.board is not board for p in word.presses):
        return None, "typed on two layouts"
    stayed = same_word(end, written)
    if word.fate == "run together":
        return None, "run together with another word in the end"
    if " " in end:
        return ("joined", end) if board.related(typed, end) else (None, "replaced by other words")
    if not stayed:
        if not board.related(typed, end):
            return None, "replaced by another word"
        if (len(end) > len(written) and same_word(end[:len(written)], written) and written != typed
                and board.slip(typed, end) > board.slip(typed, written)):
            return None, "letters were added to the corrected word"
    if word.how == "pick":
        return ("picked", end) if finished(board, typed, written) else (None, "a suggestion completed an unfinished word")
    if not stayed:
        return "auto_undone" if word.changed_to else "fixed_after", end
    if any(op == "-" for op, _ in word.steps):
        return "fixed_inside", end
    return "auto_kept" if word.changed_to else "kept", end


def cases_of(messages: List[Message]) -> Tuple[List[Case], List[Tuple[Word, str]]]:
    """Every word that can be judged, and the others with the reason why not. New attempts at a word belong
    to the first one and are in neither list."""
    cases, left_out = [], []
    for message in messages:
        for word in judge_message(message):
            if word.ts > message.seen_until:
                left_out.append((word, "the text was not recorded after it"))
                continue
            kind, meant = classify(word)
            if kind is None:
                left_out.append((word, meant))
                continue
            typed, before = word.typed, word.before
            presses, held = word.presses, word.held
            if kind == "fixed_inside":
                on = typed_on(word)
                if on is None:
                    left_out.append((word, "fixed before Space, the slip is not clear"))
                    continue
                typed, presses = on
                before = (before[:len(before) - len(word.typed)] + typed)[-KEPT_BEFORE_CARET:]
                held = list(presses)
            if len(typed) > MAX_ACTIVE_WORD:
                left_out.append((word, "too long for the app to take it for a word"))
                continue
            cases.append(Case(word, kind, meant, typed, before, presses, held))
    return cases, left_out
