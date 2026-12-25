#!/usr/bin/env python3
"""Tests for scripts/count-wrong-letters.py on a made-up recording."""

import contextlib
import datetime
import importlib.util
import io
import json
import os
import sys
import unittest
from pathlib import Path
from unittest import mock

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))
import test_replay_space  # noqa: E402
from test_replay_space import DESIGNS, HOUR, MINUTE, board_file  # noqa: E402

_spec = importlib.util.spec_from_file_location("count_wrong_letters", SCRIPT_DIR / "count-wrong-letters.py")
counting = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(counting)


class LettersTest(test_replay_space.RecordingTest):
    script = counting.replay

    def letters(self, truth=None):
        """The words of the made-up phone, and its presses that can be judged."""
        if self.phone.session:
            self.phone.close()
        words = counting.replay.MeantWords(self.phone.path, truth)
        return words, *counting.pressed_letters(words)


class WhichLettersTest(LettersTest):
    def test_each_press_was_meant_for_the_letter_in_its_place(self):
        self.phone.open().type("teh ").corrects("teh", "the").type("dont ").corrects("dont", "don't")
        self.phone.open(layout="merge_03_jk").type("just ")
        _, asked, left_out = self.letters()
        self.assertEqual([("t", "t"), ("e", "h"), ("h", "e"), *zip("dont", "dont"), *zip("just", "just")],
                         [(one.press.ch, one.meant) for one in asked])
        self.assertEqual({}, left_out)
        self.assertEqual([True, False, False] + 8 * [True], [one.hit for one in asked])
        # Every letter of a key is on it, and none is on a key without letters.
        self.assertEqual([True, False, False], [asked[7].on(letter) for letter in "kh "])

    def test_letters_that_say_nothing_are_counted(self):
        self.phone.open().type("kno ").corrects("kno", "know").type("ca").type("t", event_type="long_press").type(" we")
        self.phone.type("n", key_changed=1).type("t ")
        _, asked, left_out = self.letters()
        self.assertEqual("cawet", "".join(one.press.ch for one in asked))
        self.assertEqual({"in a word with more or fewer letters than were meant": 3,
                          "picked with a long press, or the finger came from another key": 2}, left_out)

    def test_the_file_of_meant_words_goes_first(self):
        self.phone.open().type("tje dig ")
        words = [{"session": case.word.session, "ts": case.word.ts, "typed": case.typed, "accepted": [meant], "kind": kind}
                 for (case, _), meant, kind in zip(self.letters()[0].cases, ("the", "dog"), ("slip", "unclear"))]
        self.folder.joinpath("truth.jsonl").write_text("".join(json.dumps(line) + "\n" for line in words), encoding="utf-8")
        self.assertEqual([("t", "t"), ("j", "h"), ("e", "e")],
                         [(one.press.ch, one.meant) for one in self.letters(self.folder / "truth.jsonl")[1]])


class TheKotlinHalfTest(LettersTest):
    """LettersReplayTest.kt answers app/src/test/resources/letters-replay.jsonl in every build and says which keys must be
    hit. This is where the file comes from: a made-up phone, as count-wrong-letters.py puts its presses to the app."""

    FILE = SCRIPT_DIR.parent / "app/src/test/resources/letters-replay.jsonl"

    def a_made_up_day(self):
        phone, jk = self.phone, "merge_03_jk"
        # In UTC, so that the file is the same everywhere.
        phone.now = int(datetime.datetime(2026, 12, 20, 9, tzinfo=datetime.timezone.utc).timestamp() * 1000)

        def opens(layout="qwerty_classic", **session):
            """The keyboard reads its own records again when a minute has passed."""
            return phone.open(at=phone.now + 2 * MINUTE, layout=layout, **session)

        # The same presses twice: as far to the right of their keys as all before the second time.
        for _ in range(2):
            opens().type("we saw them ", off=(0.55, 0.0))
        # Another keyboard height has keys of its own.
        opens(height_preset="tall").type("we saw them ", off=(0.55, 0.0))
        # A layout that the app has, with the keys beside its letters: at "a" that is one without letters.
        painted = {"geometry_id": DESIGNS[jk]["geometryId"]}
        opens(jk).type("ask a jet ", **painted).type("ask ", off=(-0.75, 0.0), **painted)
        for _ in range(4):
            opens(jk).type("a cat sat at a gate ", off=(-0.4, 0.2), **painted)
        opens(jk).type("ask ", off=(-0.75, 0.0), **painted)
        # A board without rows, of which the recording has the file, and then the same letters where nobody has pressed them yet.
        for geometry, height in (("b1:1", 4.3), ("b1:1", 4.3), ("b1:2", 4.4)):
            phone.has_board(geometry, board_file("voronoi_12", height=height))
            opens("voronoi_12").type("a cat sat at the gate ", off=(0.8, 0.0))
        words, asked, _ = self.letters()
        return "".join(json.dumps(line) + "\n" for line in counting.questions(words, asked)[0])

    def test_the_kotlin_half_is_asked_what_the_script_asks(self):
        questions = self.a_made_up_day()
        if os.environ.get("MCPHEE_UPDATE_LETTERS_REPLAY") == "true":
            self.FILE.write_text(questions, encoding="utf-8")
        self.assertTrue(self.FILE.read_text(encoding="utf-8") == questions,
                        "count-wrong-letters.py asks the app something else now. MCPHEE_UPDATE_LETTERS_REPLAY=true writes the "
                        "file anew; then see what LettersReplayTest.kt says to it.")


class TheRunTest(LettersTest):
    MIDDLES = {"keys": 26, "crossed": 1, "lifted": 2, "lost": 0}

    def run_script(self, *args, standard=lambda letter: letter, visible=lambda letter: letter):
        """Runs the script with an app that types these letters of the ones that were recorded; returns (exit code, output)."""
        self.asked = []
        letters = iter([one.press.ch.lower() for one in self.letters()[1]])

        def answers(path):
            self.asked = [json.loads(line) for line in Path(path).read_text(encoding="utf-8").splitlines()]
            for group in self.asked[1:]:
                pressed = [next(letters) for _ in group["places"]]
                yield {"keys": {name: "".join(map(form, pressed)) for name, form in (("Standard", standard), ("Visible", visible))},
                       "middles": self.MIDDLES}
            yield {"one layout": self.MIDDLES, "another": self.MIDDLES}

        printed = io.StringIO()
        with (mock.patch.object(counting, "run_kotlin", answers),
              mock.patch.object(sys, "argv", ["count-wrong-letters.py", "--phone-db", str(self.phone.path), *map(str, args)]),
              contextlib.redirect_stdout(printed), contextlib.redirect_stderr(printed)):
            return counting.main(), printed.getvalue()

    def test_wrong_letters_are_counted_by_layout_family_and_setting(self):
        self.phone.open().type("teh ").corrects("teh", "the").type("cat ")
        self.phone.open(at=self.phone.now + HOUR, layout="merge_03_jk").type("jest ")
        code, printed = self.run_script("--json", self.folder / "counts.json", standard=lambda ch: "k" if ch == "j" else ch,
                                        visible=lambda ch: {"e": "h", "h": "e"}.get(ch, " " if ch == "j" else ch))
        self.assertEqual(0, code)
        counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))
        # "teh" had two wrong letters; with the borders it would be "the". The "k" is on the key of the "j".
        self.assertEqual({"presses": 6, "as recorded": 2, "Standard": 2, "Visible": 0}, counts["letters"]["QWERTY"])
        self.assertEqual({"presses": 4, "as recorded": 0, "Standard": 0, "Visible": 2}, counts["letters"]["other merged"])
        self.assertEqual({"times": 2, "keys": 52, "crossed": 2, "lifted": 4, "lost": 0}, counts["middles"])
        self.assertRegex(printed, r"QWERTY +6 +33\.3% +33\.3% +0\.0%\n")
        self.assertIn("Of the 10 letters, 10 were typed on layouts that the app has no more", printed)
        self.assertIn("The borders were drawn 2 times. 52 times a key was painted. In 2 cases its painted middle would have", printed)
        self.assertIn("In 0 cases the painted middle types another key.", printed)

    def test_a_board_from_a_file_is_none_that_the_app_has_no_more(self):
        self.phone.open().type("cat ")
        self.phone.has_board("b1:1", board_file("voronoi_12")).open(layout="voronoi_12").type("sat on ")
        _, printed = self.run_script()
        self.assertIn("Of the 8 letters, 3 were typed on layouts that the app has no more", printed)

    def test_a_press_is_asked_about_with_what_was_known_when_the_field_opened(self):
        self.phone.open().type("cat sat ")
        self.phone.open(at=self.phone.now + HOUR).type("the rat")
        self.phone.open(at=self.phone.now + HOUR, height_preset="tall").type("one ")
        self.phone.open(at=self.phone.now + HOUR).type("two ")
        self.run_script()
        first, *groups = self.asked
        self.assertEqual([0, 6, 0, 9], [group["letterPresses"] for group in groups])  # "rat" never ended as a word
        self.assertEqual(groups[0]["pressedOn"], groups[1]["pressedOn"])
        self.assertNotEqual(groups[0]["pressedOn"], groups[2]["pressedOn"])
        self.assertEqual("catsatthetwo", "".join(press["meant"][-1]["letter"] for press in first["pressed"][0]))

    def test_only_counts_come_out(self):
        self.phone.open().type("glimmerbox zorp ").corrects("zorp", "zarp")
        _, printed = self.run_script("--json", self.folder / "counts.json")
        for word in ("glimmerbox", "zorp", "zarp"):
            self.assertNotIn(word, printed + (self.folder / "counts.json").read_text(encoding="utf-8"))

    def test_nothing_to_judge(self):
        self.phone.open().type("cat")
        self.assertEqual((1, "No letters to judge.\n"), self.run_script())


if __name__ == "__main__":
    unittest.main()
