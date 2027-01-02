"""The writer's own typing as evidence: what a phone session entered, and which spellings are words.

`session_texts` gives the whole text the writer entered in each phone session, or says why that is not
known, for what needs whole sentences. The word import and the decoder's score count single words
instead (`written_words` in backfill-personal-dict.py): a word typed into a reopened document counts
there, while `session_texts` leaves that session out.

`rejection_reason` decides whether a spelling the bundled dictionaries lack is a word its writer uses
or a typing slip: how often the spelling was typed independently, how often the writer replaced it by
hand, how much more often a neighboring spelling was typed, and whether a broad web frequency list has
it. The thresholds were chosen on hand-labelled spellings (see docs/KEYBOARD-VOCABULARY.md) and hold
for every spelling alike.
"""

from __future__ import annotations

import collections
import sqlite3
import string
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Counter, Dict, Iterable, List, Optional, Set, Tuple

OWN_PACKAGE = "com.fuseki.mcpheekeyboard"
# Input classes of number, phone and date-time fields (`FieldPolicy.NUMBER_CLASSES`): codes and card
# numbers are typed there, and the app recorded them before schema v9.
NUMBER_CLASSES = (2, 3, 4)

# What an applied correction does to the length of the field: its word replaces the one before it, is
# put in beside it, or takes it away. A Space or Backspace pressed for it is a key event of its own.
_REPLACING = frozenset({
    "auto_correct", "auto_correct_reverted", "tap_suggestion_accepted", "suggestion_reverted",
    "capitalize_reverted", "backward_fix_accepted", "backward_alt_accepted", "issue_chip_accepted",
    "panel_fix_accepted", "swipe_alt_accepted", "cross_space_merge", "synonym_chosen", "synonym_ai_chosen"})
_INSERTING = frozenset({"next_word_accepted", "voice_commit"})  # before_word is the word in front of it
_DELETING = frozenset({"swipe_reverted", "word_deleted"})  # after_word is empty or names the kind of deletion
_LENGTH_UNKNOWN = frozenset({"fix_all_accepted", "edit_undone", "ai_replace", "ai_insert_below"})
# The letters of a swiped word are in its key event.
_SAME_LENGTH = frozenset({
    "suggestion_ignored", "word_capitalized", "swipe_commit", "dict_add", "dict_ignore", "dict_not_rare"})

# Key event rows with no key behind them: a caret or selection the editor reported, or input that it
# restarted in the same field.
EDITOR_EVENTS = frozenset({
    "unexpected_selection", "selection_at_known_caret", "unsynced_selection", "own_move_selection", "input_restart"})
_LABEL_KEYS = frozenset({"tap", "boundary", "long_press", "literal_flick", "literal_qwerty", "swipe"})
_DELETE_KEYS = frozenset({"backspace", "forward_delete"})
# A `backspace_swipe` comes with a word_deleted correction, which holds the deleted word.
_NO_TEXT_KEYS = EDITOR_EVENTS | {
    "modifier", "nav", "trackpad", "press_cancel", "swipe_failed", "boundary_absorbed", "backspace_swipe",
    "image_paste", "image_paste_menu", "png_commit", "png_paste_menu"}
_LENGTH_UNKNOWN_KEYS = frozenset({"clip_paste"})

# Spaces the keyboard may put in beside a word on its own. They are not recorded.
_POSSIBLE_SPACES = {"swipe": 1, "tap_suggestion_accepted": 1, "cross_space_merge": 1,
                    "next_word_accepted": 2, "voice_commit": 2}
# Text put into the field whose length is not recorded.
_PASTES = frozenset({("utility_paste", "paste"), ("active_strip_snippet", "accept"),
                     ("strip_writer_return", "insert_manual"), ("strip_writer_return", "auto_apply"),
                     ("strip_writer_return", "auto_apply_unconfirmed")})

BROAD_LIST = Path(__file__).resolve().parents[1] / "app/src/main/assets/en-30k-unverified.txt"

# Independent uses a spelling needs when the broad list lacks it, or is too short for the list to count.
MIN_USES = 2
# The broad list's 1-3 letter rows are mostly fragments, so they need the same uses as unlisted ones.
BROAD_MIN_LENGTH = 4
# A neighbor typed this many times more often explains the spelling as a slip of the fingers
# (swapped, dropped, doubled or adjacent letters), or as any other single-letter change.
SLIP_RATIO = 2
OTHER_RATIO = 10
# The broad list multiplies both ratios: a listed spelling needs a much more frequent neighbor.
BROAD_FACTOR = 10

_ROWS = ("qwertyuiop", "asdfghjkl", "zxcvbnm")
_KEY = {ch: (x + (0.0, 0.25, 0.75)[y], y) for y, row in enumerate(_ROWS) for x, ch in enumerate(row)}

# Corrections the writer made by hand. Automatic corrections are left out: they replace the very
# words the keyboard does not know.
_PHONE_HAND_KINDS = ("tap_suggestion_accepted", "backward_fix_accepted", "backward_alt_accepted",
                     "issue_chip_accepted", "panel_fix_accepted")


def organic_session(alias: str) -> str:
    """SQL condition: the phone session `alias` is ordinary typing in another app, the phone's own rule
    (`LearningQueries.organicSession`). Practice in the app, its playground and number fields are left out."""
    return (f"(COALESCE({alias}.session_origin, 'organic') = 'organic'"
            f" AND COALESCE({alias}.app_package, '') != '{OWN_PACKAGE}'"
            f" AND COALESCE({alias}.input_type, 0) & 15 NOT IN ({', '.join(map(str, NUMBER_CLASSES))}))")


def session_origin(row: sqlite3.Row, sess_cols: Set[str]) -> str:
    """Where a session was typed: "organic" exactly where `organic_session` holds, else where in this app,
    or "number_field".

    Before v8 no origin was recorded, and the v8 migration tags every older session organic,
    this app's own playground included, so a session typed in this app is playground practice.
    A session with no recorded package stays organic."""
    recorded = row["session_origin"] if "session_origin" in sess_cols else None
    if recorded and recorded != "organic":
        return recorded
    if row["app_package"] == OWN_PACKAGE:
        return "playground"
    if (row["input_type"] or 0) & 15 in NUMBER_CLASSES:
        return "number_field"
    return "organic"


def _session_columns(con: sqlite3.Connection) -> Set[str]:
    return {row[1] for row in con.execute("PRAGMA table_info(typing_sessions)")}


def key_length_change(event_type: str, label: Optional[str]) -> Optional[int]:
    """Characters a recorded key event adds to the field, or None when their number was not recorded."""
    if event_type in _LABEL_KEYS:
        return len(label or "")
    if event_type == "enter":
        return 1
    if event_type in _DELETE_KEYS:
        return -1
    if event_type in _NO_TEXT_KEYS:
        return 0
    if event_type in _LENGTH_UNKNOWN_KEYS:
        return None
    raise ValueError(f"Key event whose effect on the text is not listed: {event_type}")


def correction_length_change(kind: str, before: Optional[str], after: Optional[str]) -> Optional[int]:
    """Characters an applied correction adds to the field, or None when its length was not recorded."""
    if kind in _REPLACING:
        return len(after or "") - len(before or "")
    if kind in _INSERTING:
        return len(after or "")
    if kind in _DELETING:
        return -len(before or "")
    if kind in _LENGTH_UNKNOWN:
        return None
    if kind in _SAME_LENGTH:
        return 0
    raise ValueError(f"Correction whose effect on the text is not listed: {kind}")


@dataclass(frozen=True)
class SessionText:
    """What the writer entered in one phone session (`text`), or why it is not used (`left_out`).

    `words` counts the words of `text`, or of the field's recorded text when that is left out; None
    when no text was stored."""
    session_id: int
    text: Optional[str]
    left_out: Optional[str]
    words: Optional[int]


def _length_changes(con: sqlite3.Connection) -> Dict[int, List[Optional[int]]]:
    """For each session, how many characters each recorded event can have added, in the order it happened.

    None stands for text of unrecorded length."""
    changes: Dict[int, List[Optional[int]]] = collections.defaultdict(list)
    for session, source, kind, first, second in con.execute("""
            SELECT session_id, source, kind, first, second FROM (
                SELECT session_id, ts_ms, 1 AS source, id, event_type AS kind, key_label AS first, NULL AS second
                FROM key_events
                UNION ALL
                SELECT session_id, ts_ms, 2, id, kind, before_word, after_word FROM correction_events
                WHERE outcome IN ('applied', 'unverified')
                UNION ALL
                SELECT session_id, ts_ms, 3, id, control_id, action, NULL FROM ui_events
                WHERE outcome IN ('applied', 'unverified', 'dispatched', 'unconfirmed')
            ) ORDER BY session_id, ts_ms, source, id"""):
        if source == 3:
            if (kind, first) in _PASTES:
                changes[session].append(None)
            continue
        change = key_length_change(kind, first) if source == 1 else correction_length_change(kind, first, second)
        changes[session].append(None if change is None else change + _POSSIBLE_SPACES.get(kind, 0))
    return changes


def accounted_length(changes: Iterable[Optional[int]]) -> Optional[int]:
    """The longest text these changes can leave in a field that was empty before them.

    None when one of them put in text of unrecorded length."""
    length = 0
    for change in changes:
        if change is None:
            return None
        length = max(0, length + change)
    return length


def _put_text_in(changes: Iterable[Optional[int]]) -> bool:
    return any(change is None or change > 0 for change in changes)


def _text_before_v9(final_text: str, changes: List[Optional[int]]) -> Tuple[Optional[str], Optional[str]]:
    """The text entered in a session recorded before schema v9, or why it is not known.

    `final_text` is all the field held when the session ended, so some of it may have been there before."""
    text = final_text.strip()  # some editors put white space in on their own
    if not text:
        return (None, "no text recorded") if _put_text_in(changes) else ("", None)
    length = accounted_length(changes)
    if length is None:
        return None, "text of unrecorded length was put in"
    if len(text) > length:
        return None, "longer than the recorded events account for"
    return final_text, None


def session_texts(phone_db: Path) -> List[SessionText]:
    """What the writer entered in each phone session, oldest first.

    Since schema v9 the app measures it: `entered_text`, valid where `entered_text_basis` is 'measured'.
    Before that only the field's whole text at the end was recorded. It counts as entered when it is no
    longer, white space at both ends aside, than the `accounted_length` of the session's own events, and
    is left out whole otherwise. Text typed in this app itself (practice) or in a number field is always
    left out.
    A session in which nothing was entered is not listed."""
    con = sqlite3.connect(f"file:{phone_db}?mode=ro", uri=True)
    con.row_factory = sqlite3.Row
    try:
        columns = _session_columns(con)
        rows = con.execute("SELECT * FROM typing_sessions ORDER BY started_at_ms, id").fetchall()
        changes = _length_changes(con)
    finally:
        con.close()
    out = []
    for row in rows:
        final_text = row["final_text"] or ""
        withheld, basis = ((row["content_withheld"], row["entered_text_basis"])
                           if "entered_text_basis" in columns else (None, None))
        if basis == "measured":
            text, left_out = row["entered_text"], None
        elif withheld:
            text, left_out = None, f"content not stored ({withheld})"
        elif basis:
            text, left_out = (None, f"entered text {basis}") if _put_text_in(changes[row["id"]]) else ("", None)
        else:
            text, left_out = _text_before_v9(final_text, changes[row["id"]])
        if text is not None and not text.strip():
            continue
        origin = session_origin(row, columns)
        if origin != "organic" and not withheld:
            where = "a number field" if origin == "number_field" else f"this app ({origin})"
            text, left_out = None, f"typed in {where}"
        stored = final_text if text is None else text
        out.append(SessionText(row["id"], text, left_out, len(stored.split()) if stored.strip() else None))
    return out


def text_coverage(sessions: Iterable[SessionText]) -> Dict[str, object]:
    """How many sessions and words are used, and how many are left out for which reason.

    `words` is None where no text was stored."""
    used = {"sessions": 0, "words": 0}
    left_out: Dict[str, Dict[str, Optional[int]]] = {}
    for session in sessions:
        cell = used if session.left_out is None else left_out.setdefault(
            session.left_out, {"sessions": 0, "words": None})
        cell["sessions"] += 1
        if session.words is not None:
            cell["words"] = (cell["words"] or 0) + session.words
    return {"used": used, "left_out": dict(sorted(left_out.items(), key=lambda item: -item[1]["sessions"]))}


def describe_coverage(sessions: Iterable[SessionText]) -> str:
    coverage = text_coverage(sessions)

    def amount(cell: Dict[str, Optional[int]]) -> str:
        words = "words not stored" if cell["words"] is None else f"{cell['words']:,} words"
        return f"{cell['sessions']:,} sessions, {words}"

    lines = [f"Phone text used: {amount(coverage['used'])}. Left out:"]
    lines += [f"  {reason}: {amount(cell)}" for reason, cell in coverage["left_out"].items()]
    return "\n".join(lines if coverage["left_out"] else [lines[0] + " nothing"])


def load_broad_list(path: Path = BROAD_LIST) -> Set[str]:
    return {w for w in (line.strip().lower() for line in path.read_text(encoding="utf-8").splitlines())
            if w and not w.startswith("#")}


def edit_neighbors(word: str) -> Iterable[str]:
    """Every spelling one insertion, deletion, substitution or adjacent swap away."""
    for i in range(len(word) + 1):
        left, right = word[:i], word[i:]
        if right:
            yield left + right[1:]
        if len(right) > 1 and right[0] != right[1]:
            yield left + right[1] + right[0] + right[2:]
        for ch in string.ascii_lowercase:
            yield left + ch + right
            if right and ch != right[0]:
                yield left + ch + right[1:]


def _adjacent(a: str, b: str) -> bool:
    if a not in _KEY or b not in _KEY:
        return False
    (ax, ay), (bx, by) = _KEY[a], _KEY[b]
    return abs(ax - bx) <= 1.0 and abs(ay - by) <= 1


def is_finger_slip(typed: str, intended: str) -> bool:
    """True when `typed` is `intended` with letters swapped, dropped, doubled, or an adjacent key hit."""
    if len(typed) == len(intended):
        diff = [i for i in range(len(typed)) if typed[i] != intended[i]]
        if len(diff) == 1:
            return _adjacent(typed[diff[0]], intended[diff[0]])
        return (len(diff) == 2 and diff[1] == diff[0] + 1
                and typed[diff[0]] == intended[diff[1]] and typed[diff[1]] == intended[diff[0]])
    if len(typed) == len(intended) - 1:
        return any(intended[:i] + intended[i + 1:] == typed for i in range(len(intended)))
    if len(typed) == len(intended) + 1:
        extra = next((i for i in range(len(typed)) if typed[:i] + typed[i + 1:] == intended), None)
        if extra is None:
            return False
        beside = [typed[i] for i in (extra - 1, extra + 1) if 0 <= i < len(typed)]
        return any(ch == typed[extra] or _adjacent(ch, typed[extra]) for ch in beside)
    return False


def within_two_edits(a: str, b: str) -> bool:
    """Optimal string alignment distance of at most 2: close enough for one to correct the other."""
    if abs(len(a) - len(b)) > 2:
        return False
    before, prev = None, list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        row = [i]
        for j, cb in enumerate(b, 1):
            cost = min(prev[j] + 1, row[j - 1] + 1, prev[j - 1] + (ca != cb))
            if before is not None and j > 1 and ca == b[j - 2] and a[i - 2] == cb:
                cost = min(cost, before[j - 2] + 1)
            row.append(cost)
        before, prev = prev, row
    return prev[-1] <= 2


def _corrected_spelling(before: Optional[str], after: Optional[str]) -> Optional[str]:
    """The lowercase spelling this change corrected, or None when it is no correction of a spelling."""
    b, a = ((s or "").replace("\u2019", "'").strip().lower() for s in (before, after))
    # Typing on (or erasing the ending) changes the word rather than correcting its spelling.
    if len(b) >= 3 and a and not a.startswith(b) and not b.startswith(a) and within_two_edits(b, a):
        return b
    return None


def load_hand_corrections(pc_db: Path, phone_db: Path) -> List[Tuple[int, str]]:
    """Each time (ms) a spelling was erased and retyped, or replaced by a tapped suggestion.

    Only ever evidence against a spelling, so the computer's keystrokes may supply it (see the source
    rule in backfill-personal-dict.py). Practice in this app is left out."""
    con = sqlite3.connect(f"file:{pc_db}?mode=ro", uri=True)
    try:
        changes = con.execute("SELECT ts_us / 1000, word_before_erase, retyped_word FROM edit_episodes "
                              "WHERE retyped_word IS NOT NULL").fetchall()
    finally:
        con.close()
    con = sqlite3.connect(f"file:{phone_db}?mode=ro", uri=True)
    try:
        marks = ",".join("?" * len(_PHONE_HAND_KINDS))
        changes += con.execute(
            "SELECT c.ts_ms, c.before_word, c.after_word FROM correction_events c "
            f"JOIN typing_sessions s ON s.id = c.session_id WHERE c.kind IN ({marks}) "
            f"AND c.outcome = 'applied' AND {organic_session('s')}", _PHONE_HAND_KINDS).fetchall()
    finally:
        con.close()
    return [(ts_ms, spelling) for ts_ms, before, after in changes
            if (spelling := _corrected_spelling(before, after)) is not None]


def independent_uses(contexts: Set[Tuple[Optional[str], Optional[str]]]) -> int:
    """Uses that differ in both the word before and the word after.

    The phone saves a draft many times while it is written, and an automatic mail repeats itself, so
    the same neighbor again may be the same typing again."""
    return min(len({left for left, _ in contexts}), len({right for _, right in contexts}))


def rejection_reason(
    word: str,
    uses: int,
    typed: Callable[[str], int],
    typed_count: int,
    hand_corrected: int,
    broad: bool,
    deliberate_case: bool,
) -> Optional[str]:
    """None when `word` is accepted. `typed` counts every spelling as `typed_count` counts this one.

    `deliberate_case` is set when the writer repeatedly gave the word capitals of its own (SpaceX, GiB),
    which a slip from an ordinary neighbor (space) does not explain."""
    if hand_corrected >= max(uses, 1):
        return "usually_corrected"
    factor = BROAD_FACTOR if broad else 1
    best: List[Tuple[int, str]] = []
    for other in () if deliberate_case else set(edit_neighbors(word)):
        count = typed(other)
        if count <= typed_count:
            continue
        ratio = SLIP_RATIO if is_finger_slip(word, other) else OTHER_RATIO
        if count >= ratio * factor * max(uses, 1):
            best.append((count, other))
    if best:
        return f"slip_of_{max(best, key=lambda pair: (pair[0], pair[1]))[1]}"
    if uses >= MIN_USES or (broad and len(word) >= BROAD_MIN_LENGTH):
        return None
    return "too_few_uses"
