#!/usr/bin/env python3
"""Counts how many of the letters typed on the phone came from a wrong key, and how many would have with each setting of
Touch Adaptation.

`recorded_typing.py` rebuilds what was typed and finds the word that was meant. Where that has as many letters as were
pressed, each press was meant for the letter in its place. `LettersReplayTest.kt` then asks the app's own code which key each
press hits: a painted one, or one with the borders that the keyboard had learned when the field was opened. It learns
only from presses made before that, so no press is judged by borders that it has moved itself.

What the fingers aimed at were the keys that the recorded builds showed. Whether they would have gone elsewhere with
others on the screen cannot be seen here. Only counts are printed; what was typed stays in a private temporary folder.
"""

from __future__ import annotations

import argparse
import collections
import importlib.util
import json
import sys
import tempfile
from pathlib import Path
from typing import Counter, Dict, List, NamedTuple, Tuple

SCRIPTS = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("replay_space", SCRIPTS / "replay-space.py")
replay = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(replay)
typing_log = replay.typing_log


class Pressed(NamedTuple):
    """A press that can be judged."""
    press: typing_log.Press
    meant: str  # the letter

    @property
    def hit(self) -> bool:
        return self.on(self.press.ch.lower())

    def on(self, letter: str) -> bool:
        """Whether this is a letter of the key that was meant; a blank stands for a key without letters."""
        key = self.press.board.key
        return letter in key and key[letter] == key[self.meant]


def pressed_letters(words: replay.MeantWords) -> Tuple[List[Pressed], Counter[str]]:
    """The presses of the words, and how many letters are not judged and why."""
    found, left_out = [], collections.Counter()
    for case, line in words.cases:
        presses = [press for press in case.presses if press.ch in typing_log.LETTERS]
        meant = typing_log.letters(line["accepted"][0])
        if len(presses) != len(meant):
            left_out["in a word with more or fewer letters than were meant"] += len(presses)
            continue
        for press, letter in zip(presses, meant):
            if press.chosen or press.slid or press.x is None:
                left_out["picked with a long press, or the finger came from another key"] += 1
            else:
                found.append(Pressed(press, letter))
    return found, left_out


class Answers(NamedTuple):
    """What the app says. The middles are counts, as `Middles` in LettersReplayTest.kt names them."""
    keys: List[Dict[str, str]]  # for each press, by setting, a letter of the key it hits
    middles: Counter[str]  # of the recorded layouts, for every time that their borders are drawn
    layouts: Dict[str, Dict[str, int]]  # of every layout of the app, pressed as far beside its keys


def questions(words: replay.MeantWords, asked: List[Pressed]) -> Tuple[List[dict], List[List[int]]]:
    """What LettersReplayTest reads, line by line, and for each group in it which of the presses it has."""
    sessions = {s["id"]: s for s in words.recording.sessions}
    read_at, presses = replay.read_times(words.recording), replay.presses_of(words.recording, words.typist, words.boards)[False]
    boards, pressed_on, groups, members = list(words.boards.width), {}, {}, {}
    for number, (press, _) in enumerate(asked):
        keys, at = (press.board, sessions[press.session]["height_preset"]), read_at[press.session]
        group = groups.setdefault((keys, at), {
            "board": boards.index(keys[0]), "height": keys[1], "readAt": at, "pressedOn": pressed_on.setdefault(keys, len(pressed_on)),
            "letterPresses": presses.until(keys, at)["letterPresses"], "places": []})
        group["places"].append([press.x, press.y])
        members.setdefault((keys, at), []).append(number)
    first = {"boards": [words.boards.to_kotlin(board) for board in boards],
             "designs": [words.boards.of_the_app(board) for board in boards],
             "pressed": [[press for _, press in presses.letters[keys]] for keys in pressed_on]}
    return [first, *groups.values()], list(members.values())


def ask(words: replay.MeantWords, asked: List[Pressed]) -> Answers:
    lines, members = questions(words, asked)
    with tempfile.TemporaryDirectory(prefix="letters-replay-") as temp:  # mode 0700
        path = Path(temp) / "input.jsonl"
        path.write_text("".join(json.dumps(line) + "\n" for line in lines), encoding="utf-8")
        *answers, layouts = run_kotlin(path)
    keys: List[Dict[str, str]] = [{} for _ in asked]
    middles: Counter[str] = collections.Counter()
    for numbers, answer in zip(members, answers, strict=True):
        for setting, hit in answer["keys"].items():
            for number, letter in zip(numbers, hit, strict=True):
                keys[number][setting] = letter
        middles.update(answer["middles"], times=1)
    return Answers(keys, middles, layouts)


def run_kotlin(path: Path) -> List[dict]:
    """Puts the presses in `path` to the app's code."""
    replay.run_test("LettersReplayTest.answerForEveryRecordedPress", MCPHEE_LETTERS_REPLAY=str(path))
    with Path(f"{path}.answers").open(encoding="utf-8") as lines:
        return list(map(json.loads, lines))


def count(asked: List[Pressed], answers: Answers) -> Dict[str, Counter[str]]:
    """By layout family: how many presses, and how many of them hit a wrong key, then and with each setting."""
    found: Dict[str, Counter[str]] = {family: collections.Counter() for family in replay.FAMILIES}
    for one, keys in zip(asked, answers.keys, strict=True):
        cell = found[one.press.board.family]
        cell["presses"] += 1
        cell["as recorded"] += not one.hit
        for setting, letter in keys.items():
            cell[setting] += not one.on(letter)
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    replay.add_recording(parser)
    parser.add_argument("--json", type=Path, help="Write the counts here; they hold no words")
    args = parser.parse_args()

    words = replay.MeantWords(args.phone_db, args.truth)
    asked, left_out = pressed_letters(words)
    if not asked:
        print("No letters to judge.", file=sys.stderr)
        return 1
    answers = ask(words, asked)
    found = count(asked, answers)
    retired = sum(words.boards.of_the_app(one.press.board) is None and "file" not in one.press.board.design for one in asked)

    settings = list(answers.keys[0])
    print(f"Letters from a wrong key\n{'':14}{'letters':>9}" + "".join(f"{name:>13}" for name in ("as recorded", *settings)))
    for family, n in found.items():
        if n["presses"]:
            print(f"{family:14}{n['presses']:>9}" + "".join(f"{replay.share(n[name], n['presses']):>13}" for name in ("as recorded", *settings)))
    print(f"Of the {len(asked)} letters, {retired} were typed on layouts that the app has no more, or that only builds before 134 painted. "
          "There a painted key is taken to reach half the way to the next one, and keys without letters are left out.")
    if left_out:
        print("Not judged: " + ", ".join(f"{n} {why}" for why, n in left_out.most_common()) + ".")
    layouts = sum((collections.Counter(middles) for middles in answers.layouts.values()), collections.Counter())
    for what, n in ((f"The borders were drawn {answers.middles['times']} times.", answers.middles),
                    (f"Had the {len(answers.layouts)} layouts of the app been pressed as far beside the middles of their keys:", layouts)):
        print(f"\n{what} {n['keys']} times a key was painted. In {n['crossed']} cases its painted middle would have typed another "
              f"key, had each letter only the room that its presses and its share in English give it; {n['lifted']} times a key "
              f"was given more. In {n['lost']} cases the painted middle types another key.")
    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps({"letters": found, "left_out": left_out, "on_layouts_not_in_the_app": retired,
                                         "middles": answers.middles, "layouts": answers.layouts}, indent=1) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
