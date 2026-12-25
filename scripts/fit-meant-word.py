#!/usr/bin/env python3
"""Fits the numbers by which the keyboard chooses the word that was meant to the typing recorded on the phone.

The app's rule (MeantWord.kt) gives every word that could have been meant one number, the sum of weight times
evidence, and writes the word with the highest. This script finds the numbers of the rule and writes them to
`app/src/main/assets/meant-word-rule.json`, the only place that has them. It takes the recorded words as
`replay-space.py` does, and the evidence from the app's own code (`SpaceReplayTest.kt`):

1. How far presses land from the key they mean, and what each estimate of a word's odds counts for.
2. With these, the weights: a softmax regression over the words that could have been meant, which makes those
   that were meant as likely as it can. One set for the boards with one letter on each key, one for the others.

Weights are always good at the words they come from. So the figures judge each fifth of the days by weights from
the other days, and with `--later` the words from some day on by weights from the days before; first with the
letters touched on the screen before Space, and then with those that the app reads while the word is typed. The file
gets the weights of all days. The lead that another word needs, the share of stray presses and the numbers for the
letters that are read while a word is typed are not fitted: they stay as they are in the file. Only counts are
printed, and the file, which is public, gets none of them but the days the numbers come from; what was typed stays
in a private temporary folder.
"""

from __future__ import annotations

import argparse
import collections
import importlib.util
import json
import math
import statistics
import sys
from pathlib import Path
from typing import Callable, Counter, Dict, Iterable, List, NamedTuple, Optional, Sequence, Tuple

SCRIPTS = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("replay_space", SCRIPTS / "replay-space.py")
replay = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(replay)

RULE = SCRIPTS.parent / replay.RULE
ROW_HEIGHT = 1.25  # SwipeGeometry.ROW_ASPECT
BLOCKS = 5


# --- presses and odds -----------------------------------------------------------------------------------


def spread(words: List[replay.Judged], width: Dict[replay.typing_log.Board, float]) -> dict:
    """How far presses land from the middle of the key they mean, as a standard deviation: from the median distance, which
    the presses on wrong keys hardly change. A finger is as large on every layout, so the shares of the board are too."""
    off: Tuple[List[float], List[float]] = ([], [])
    for word in words:
        meant, presses = replay.typing_log.letters(word.accepted[0]), word.case.presses
        if len(meant) != len(presses):
            continue
        for letter, press in zip(meant, presses):
            if press.x is not None and not press.slid:
                x, y = word.answer["centers"][ord(letter) - ord("a")]
                off[0].append((press.x - x) / width[word.case.word.board])
                off[1].append((press.y - y) / ROW_HEIGHT)
    across, down = (1.4826 * statistics.median(abs(d - middle) for d in part)
                    for part, middle in ((part, statistics.median(part)) for part in off))
    return {"share of the board's width": round(across, 4), "share of a row's height": round(down, 4)}


def mixture(estimates: List[Sequence[float]]) -> List[float]:
    """The shares with which the estimates together make the words that were meant most likely. In each round a word counts
    for the estimates by what they gave it under the shares of the round before (EM); more rounds change nothing."""
    count = len(estimates[0])
    shares = [1 / count] * count
    for _ in range(200):
        counts = [1 / count] * count  # so that none is ever quite ruled out
        for one in estimates:
            parts = [share * odds for share, odds in zip(shares, one)]
            total = sum(parts)
            if total:
                for i, part in enumerate(parts):
                    counts[i] += part / total
        shares = [n / sum(counts) for n in counts]
    return shares


# --- weights --------------------------------------------------------------------------------------------


class Options(NamedTuple):
    """The words that could have been meant for one recorded word, the letters on the screen first."""
    evidence: Sequence[float]  # the numbers of the first, then those of the second, ...
    leads: Sequence[float]  # by how much each must be above the first to be written
    right: List[int]  # those that count as right

    @property
    def count(self) -> int:
        return len(self.leads)

    def numbers(self, weights: List[float]) -> List[float]:
        size = len(weights)
        return [math.sumprod(weights, self.evidence[at:at + size]) for at in range(0, size * self.count, size)]

    def choice(self, numbers: List[float]) -> int:
        """What MeantWord.kt chooses when the words have these numbers: the likeliest of the others or the letters on the screen."""
        other = max(range(1, self.count), key=lambda i: numbers[i] - abs(self.leads[i]), default=0)
        return other if other and numbers[other] - self.leads[other] > numbers[0] - self.leads[0] else 0


def fit(words: List[Options], size: int, start: Optional[List[float]] = None) -> List[float]:
    """The weights under which the words that were meant are most likely. So that evidence which few words have gets no large
    weight by chance, half the square of each weight times the standard deviation of its evidence counts against them.
    Newton's method; the result is the same from every start."""
    words = [word for word in words if word.right]
    sums, squares, rows = [0.0] * size, [0.0] * size, 0
    for word in words:
        rows += word.count
        for k in range(size):
            column = word.evidence[k:size * word.count:size]
            sums[k] += sum(column)
            squares[k] += math.sumprod(column, column)
    variance = [squares[k] / rows - (sums[k] / rows) ** 2 for k in range(size)]
    used = [k for k in range(size) if variance[k] > 1e-9]  # the others say the same of every word here

    def numbers_of(word: Options, weights: List[float]) -> List[float]:
        numbers = word.numbers(weights)
        for other in word.right[1:]:  # as right as the first one: nothing to tell it apart from
            numbers[other] = -math.inf
        return numbers

    def loss(weights: List[float]) -> float:
        total = sum(v * w * w for v, w in zip(variance, weights)) / 2
        for word in words:
            numbers = numbers_of(word, weights)
            top = max(numbers)
            total += top + math.log(sum(math.exp(number - top) for number in numbers)) - numbers[word.right[0]]
        return total

    weights = [start[k] if start and k in used else 0.0 for k in range(size)]
    now = loss(weights)
    while True:
        slope = [v * w for v, w in zip(variance, weights)]
        curve = [[variance[k] if j == k else 0.0 for j in range(size)] for k in range(size)]
        for word in words:
            numbers = numbers_of(word, weights)
            top = max(numbers)
            chances = {i: math.exp(number - top) for i, number in enumerate(numbers) if number - top > -30}
            total, mean = sum(chances.values()), [0.0] * size
            for i, chance in chances.items():
                known = [(k, value) for k, value in enumerate(word.evidence[i * size:(i + 1) * size]) if value]
                for k, value in known:
                    part, row = chance / total * value, curve[k]
                    mean[k] += part
                    for j, other in known:
                        row[j] += part * other
            held = [(k, value) for k, value in enumerate(mean) if value]
            for k, value in held:
                for j, other in held:
                    curve[k][j] -= value * other
            meant = word.evidence[word.right[0] * size:(word.right[0] + 1) * size]
            for k in range(size):
                slope[k] += mean[k] - meant[k]
        step = solve([[curve[k][j] for j in used] for k in used], [slope[k] for k in used])
        gain = math.sumprod(step, [slope[k] for k in used])
        if gain < 1e-6:
            return weights
        while True:
            new = list(weights)
            for k, change in zip(used, step):
                new[k] -= change
            after = loss(new)
            if after < now:
                break
            step = [change / 2 for change in step]
        weights, now = new, after


def solve(rows: List[List[float]], right: List[float]) -> List[float]:
    """The solution of a system of linear equations, by elimination. The rows are those of a positive definite matrix."""
    rows = [row + [value] for row, value in zip(rows, right)]
    for i, pivot in enumerate(rows):
        for row in rows[i + 1:]:
            factor = row[i] / pivot[i]
            row[i:] = [a - factor * b for a, b in zip(row[i:], pivot[i:])]
    found = [0.0] * len(rows)
    for i in reversed(range(len(rows))):
        found[i] = (rows[i][-1] - math.sumprod(rows[i][i + 1:-1], found[i + 1:])) / rows[i][i]
    return found


def blocks(days: List[str]) -> Dict[str, int]:
    """The days, divided in their order into parts with about as many words each."""
    of, passed = {}, 0
    for day, count in sorted(collections.Counter(days).items()):
        of[day] = min(BLOCKS - 1, passed * BLOCKS // len(days))
        passed += count
    return of


# --- the figures ----------------------------------------------------------------------------------------


class Decision(NamedTuple):
    """What Space makes of the letters on the screen."""
    written: str  # by the numbers of the app
    words: List[str]  # those that could be meant, the letters on the screen first
    options: Optional[Options]  # None when something else decides

    def by(self, weights: List[float]) -> str:
        return self.words[self.options.choice(self.options.numbers(weights))] if self.options else self.written


class Word(NamedTuple):
    judged: replay.Judged
    day: str
    touched: Decision  # with the letters touched on the screen, as they stood there when the word was typed
    read: Decision  # with those that the app reads in the presses


def word_of(judged: replay.Judged) -> Word:
    def decision(written: str, words: str, evidence: str, leads: str) -> Decision:
        known = judged.answer.get(words) or []
        right = [i for i, text in enumerate(known) if judged.right(text)]
        return Decision(judged.answer[written], known, Options(judged.answer[evidence], judged.answer[leads], right) if known else None)

    touched = decision("written", "candidates", "evidence", "leads")
    read = judged.answer["read"]
    # Where the presses are not known nothing is read, and often the letters read are those touched.
    is_other = read is not None and read[-1] != judged.case.typed
    return Word(judged, replay.day_of(judged.case.word.ts).isoformat(), touched,
                decision("writtenAsRead", "candidatesAsRead", "evidenceAsRead", "leadsAsRead") if is_other else touched)


WRONG = ("typed right and changed", "mistake left", "another wrong word")


def figures(words: Iterable[Tuple[replay.Judged, str]]) -> Counter[str]:
    """How many of the words are wrong when this is written for them, and in which way."""
    n: Counter[str] = collections.Counter()
    for word, text in words:
        n["words"] += 1
        if not word.right(text):
            typed = word.case.typed
            n[WRONG[0] if word.right(typed) else WRONG[1] if replay.typing_log.same_word(text, typed) else WRONG[2]] += 1
    return n


def show(name: str, n: Counter[str]) -> None:
    wrong = sum(n[way] for way in WRONG)
    print(f"  {name:<46}{n['words']:>7}{wrong:>7}{wrong / n['words']:>7.1%}" + "".join(f"{n[way]:>9}" for way in WRONG))


def check(words: List[Word], weights: List[float]) -> None:
    """The app has to write what its evidence says: everything here rests on that."""
    for word in words:
        for decision in (word.touched, word.read):
            if decision.options:
                numbers, written = decision.options.numbers(weights), decision.words.index(decision.written)
                numbers[written] += 1e-3  # the app counts with fewer digits
                if decision.options.choice(numbers) != written:
                    raise SystemExit(f"EVIDENCE_DOES_NOT_GIVE_WHAT_SPACE_WRITES session {word.judged.case.word.session} at {word.judged.case.word.ts}")


Judging = Tuple[str, List[Tuple[Word, List[float]]]]  # what it is called, and the weights to judge each word by


def fit_all(words: List[Word], size: int, is_later: Callable[[Word], bool]) -> Tuple[List[float], List[Judging]]:
    """The weights of all the words, and weights from other words than those they are to be judged by. All come from the
    decisions about the letters touched: these stood on the screen when the words were typed."""
    def weights_of(some: List[Word], start: Optional[List[float]] = None) -> List[float]:
        return fit([word.touched.options for word in some if word.touched.options], size, start)

    everything = weights_of(words)
    judgings: List[Judging] = []
    block, parts = blocks([word.day for word in words]), []
    for i in range(BLOCKS):
        inside = [word for word in words if block[word.day] == i]
        if inside and len(inside) < len(words):
            weights = weights_of([word for word in words if block[word.day] != i], everything)
            parts += [(word, weights) for word in inside]
    if parts:
        judgings.append(("each fifth of the days by the others", parts))
    later = [word for word in words if is_later(word)]
    if later and len(later) < len(words):
        weights = weights_of([word for word in words if not is_later(word)], everything)
        judgings.append((f"from {min(word.day for word in later)} on by the days before", [(word, weights) for word in later]))
    everything = [round(weight, 4) for weight in everything]
    return everything, judgings + [("the new weights, on the words they come from", [(word, everything) for word in words])]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    replay.add_inputs(parser)
    parser.add_argument("--later", type=replay.edge, action="append", default=[], metavar="[FAMILY=]DAY",
                        help="Judge the words typed from this day on also by weights that come from the days before. Again for a "
                        "layout family with a day of its own: 'QWERTY=2026-12-17'")
    args = parser.parse_args()
    later = dict(args.later)

    recorded = replay.Recorded(args)
    if not recorded.asked:
        print("No words to fit the rule to.", file=sys.stderr)
        return 1
    rule = json.loads(RULE.read_text(encoding="utf-8"))
    answers = recorded.replay.put(candidates=True)
    until_now = recorded.judged(answers)
    rule["spread"] = spread(until_now, recorded.boards.width)
    shares = mixture([word.answer["estimates"] for word in until_now])
    rule["odds"] = {name: round(share, 4) for name, share in zip(answers.estimates, shares, strict=True)}
    # The evidence depends on these numbers, so it is asked for again.
    answers = recorded.replay.put(rule=rule, candidates=True)
    words = [word_of(judged) for judged in recorded.judged(answers)]

    rule["fitted"] = {"by": "scripts/fit-meant-word.py", "days": {}}
    for keys, families in replay.KEYS.items():
        those = [word for word in words if word.judged.case.word.board.family in families]
        if not those:
            raise SystemExit(f"NO_WORDS_ON_BOARDS_WITH {keys}")
        known = rule["weights"][keys]
        check(those, [known[name] for name in answers.evidence])
        days = [word.day for word in those]
        print(f"{keys[0].upper()}{keys[1:]}, typed from {min(days)} to {max(days)}\n{'':48}{'words':>7}{'wrong':>7}{'':7}"
              f"{'changed':>9}{'left':>9}{'other':>9}")

        def is_later(word: Word) -> bool:
            family = word.judged.case.word.board.family
            edge = later.get(family, later.get(None))
            return edge is not None and word.judged.case.word.ts >= edge

        weights, judgings = fit_all(those, len(answers.evidence), is_later)
        rule["weights"][keys] = dict(zip(answers.evidence, weights, strict=True))
        for screen, written in zip(replay.SCREENS, ("written", "writtenAsRead"), strict=True):
            print(f" The letters {screen} on the screen before Space")
            show("the rule of the app until now", figures(
                (word, word.answer[written] or word.answer["written"]) for word in until_now if word.case.word.board.family in families))
            for name, some in judgings:
                show(name, figures((word.judged, getattr(word, screen).by(weights)) for word, weights in some))
        open_words = [word for word in those if word.touched.options]
        missing = sum(not word.touched.options.right for word in open_words)
        print(f"  {len(open_words) - missing} words give the weights. {missing} do not: the word that was meant was not among those that the "
              f"app weighed. For {len(those) - len(open_words)} others the typed letters stood whatever else could be meant.\n"
              f"  What was meant was read by somebody for {sum(word.judged.truth is not None for word in those)} of the words.\n")
        # Only the days: how many words somebody typed does not belong in a public file.
        rule["fitted"]["days"][keys] = {"from": min(days), "to": max(days)}
    print("changed: typed right and changed. left: a mistake that stays. other: a mistake turned into another wrong word.\n"
          "The spread of the presses and the mixture of the odds come from all days in every row: nine numbers. So do those chosen\n"
          "by trying for the letters that are read.")
    RULE.write_text(json.dumps(rule, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Written: {RULE.relative_to(SCRIPTS.parent)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
