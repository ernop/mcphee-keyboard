"""Decides whether a spelling the bundled dictionaries lack is a word its writer uses or a typing slip.

The evidence is the writer's own text: how often the spelling was typed independently, how often the
writer replaced it by hand, how much more often a neighboring spelling was typed, and whether a broad
web frequency list has it. The thresholds were chosen on hand-labelled spellings (see
docs/KEYBOARD-VOCABULARY.md) and hold for every spelling alike.
"""

from __future__ import annotations

import collections
import sqlite3
import string
from pathlib import Path
from typing import Callable, Counter, Iterable, List, Optional, Set, Tuple

BROAD_LIST = Path(__file__).resolve().parent / "data" / "en-30k-unverified.txt"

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
OWN_PACKAGE = "com.fuseki.mcpheekeyboard"


def organic_session(alias: str) -> str:
    """SQL condition: the phone session `alias` is ordinary typing in another app, the phone's own rule
    (`TelemetryStore.organicSession`). Practice in the app and its playground are left out."""
    return (f"(COALESCE({alias}.session_origin, 'organic') = 'organic'"
            f" AND COALESCE({alias}.app_package, '') != '{OWN_PACKAGE}')")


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


def _add_correction(out: Counter[str], before: Optional[str], after: Optional[str]) -> None:
    b, a = ((s or "").replace("\u2019", "'").strip().lower() for s in (before, after))
    # Typing on (or erasing the ending) changes the word rather than correcting its spelling.
    if len(b) >= 3 and a and not a.startswith(b) and not b.startswith(a) and within_two_edits(b, a):
        out[b] += 1


def load_hand_corrections(
    pc_db: Path, phone_db: Path, window: Tuple[int, int] = (0, 2**62),
) -> Counter[str]:
    """How often each lowercase spelling was erased and retyped, or replaced by a tapped suggestion.

    Only ever evidence against a spelling, so the computer's keystrokes may supply it (see the source
    rule in backfill-personal-dict.py). `window` is the first millisecond and the one after the last."""
    out: Counter[str] = collections.Counter()
    con = sqlite3.connect(f"file:{pc_db}?mode=ro", uri=True)
    try:
        for before, after in con.execute(
                "SELECT word_before_erase, retyped_word FROM edit_episodes WHERE retyped_word IS NOT NULL "
                "AND ts_us / 1000 >= ? AND ts_us / 1000 < ?", window):
            _add_correction(out, before, after)
    finally:
        con.close()
    con = sqlite3.connect(f"file:{phone_db}?mode=ro", uri=True)
    try:
        marks = ",".join("?" * len(_PHONE_HAND_KINDS))
        for before, after in con.execute(
                "SELECT c.before_word, c.after_word FROM correction_events c "
                f"JOIN typing_sessions s ON s.id = c.session_id WHERE c.kind IN ({marks}) "
                f"AND c.outcome = 'applied' AND {organic_session('s')} AND c.ts_ms >= ? AND c.ts_ms < ?",
                (*_PHONE_HAND_KINDS, *window)):
            _add_correction(out, before, after)
    finally:
        con.close()
    return out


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
