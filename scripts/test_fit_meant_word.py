#!/usr/bin/env python3
"""Tests for scripts/fit-meant-word.py on made-up choices and a made-up recording."""

import contextlib
import importlib.util
import io
import json
import math
import random
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))
import test_replay_space  # noqa: E402
from test_replay_space import DESIGNS, HOUR, START  # noqa: E402

_spec = importlib.util.spec_from_file_location("fit_meant_word", SCRIPT_DIR / "fit-meant-word.py")
fitting = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(fitting)


def options(right, *evidence, leads=None):
    """Words with this evidence; without `leads` each but the first needs one of 1."""
    return fitting.Options([value for one in evidence for value in one], leads or [0.0] + [1.0] * (len(evidence) - 1), right)


class TheWeightsTest(unittest.TestCase):
    TRUE = [1.5, -2.0, 0.5]

    def choices(self, count, blind=()):
        """Words whose meant one was drawn by the true weights, with any evidence out of `blind` hidden."""
        draw, words = random.Random(1), []
        for _ in range(count):
            evidence = [[draw.gauss(0, 1), draw.gauss(0, 2), draw.random()] for _ in range(4)]
            chances = [math.exp(math.sumprod(self.TRUE, one)) for one in evidence]
            meant = draw.choices(range(4), chances)[0]
            words.append(options([meant], *([0.0 if k in blind else value for k, value in enumerate(one)] for one in evidence)))
        return words

    def test_the_weights_behind_the_choices_are_found(self):
        words = self.choices(4000)
        for weight, true in zip(found := fitting.fit(words, 3), self.TRUE):
            self.assertAlmostEqual(true, weight, delta=0.25)
        # From another start too.
        for weight, again in zip(found, fitting.fit(words, 3, [-3.0, 4.0, 9.0])):
            self.assertAlmostEqual(weight, again, places=3)

    def test_evidence_that_says_the_same_of_every_word_gets_no_weight(self):
        for start in (None, [1.0, -1.0, 2.0]):  # nor does it keep the one that other words gave it
            self.assertEqual(0.0, fitting.fit(self.choices(200, blind=[2]), 3, start)[2])

    def test_words_that_nobody_could_choose_right_say_nothing(self):
        words = self.choices(200)
        self.assertEqual(fitting.fit(words, 3), fitting.fit(words + [options([], [9.0, 9.0, 9.0], [0.0, 0.0, 0.0])] * 50, 3))

    def test_two_words_that_are_both_right_do_not_compete(self):
        # The second right word has a number so much higher that beside it the first one's chance is no number any more. It
        # must neither count against the first nor stop the fit.
        words, both = self.choices(2000), options([1, 2], [0.0, 0.0, 0.0], [1.0, 0.0, 0.0], [600.0, 0.0, 0.0])
        for weight, with_both in zip(fitting.fit(words, 3), fitting.fit(words + [both], 3)):
            self.assertAlmostEqual(weight, with_both, delta=0.3)

    def test_the_typed_letters_stay_unless_another_word_leads(self):
        def choice(numbers, *leads):
            return options([1], *([0.0] for _ in numbers), leads=leads).choice(numbers)
        self.assertEqual(0, choice([1.0, 1.9, 1.7], 0.0, 1.0, 1.0))
        self.assertEqual(1, choice([1.0, 2.1, 1.7], 0.0, 1.0, 1.0))
        self.assertEqual(2, choice([1.0, 1.9, 1.1], 0.0, 1.0, 0.0), "a word with the same letters needs none")
        # Two words that miss only their Space are written though the letters are a little ahead, but they are no likelier than
        # another word for that.
        self.assertEqual(1, choice([1.0, 0.1, -0.5], 0.0, -1.0, 1.0))
        self.assertEqual(0, choice([1.0, -0.1, -0.5], 0.0, -1.0, 1.0))
        self.assertEqual(0, choice([1.0, 0.1, 0.5], 0.0, -1.0, 1.0))
        self.assertEqual(1, choice([9.0, 0.1], math.inf, 1.0), "a letter that never stays")
        self.assertEqual(0, choice([9.0], math.inf), "and there is no other word")


class ThePressesAndOddsTest(unittest.TestCase):
    def test_the_spread_is_that_of_the_presses_round_their_own_keys(self):
        draw, board = random.Random(2), "a board"
        words = []
        for i in range(2000):
            centers = [[letter % 10, letter // 10 * 1.25] for letter in range(26)]
            # The key is pressed a little beside its middle; two in every hundred presses are far off.
            presses = [SimpleNamespace(x=centers[letter][0] + 0.1 + draw.gauss(0, 0.3) + (5 if i % 50 == 0 else 0),
                                       y=centers[letter][1] + draw.gauss(0, 0.2), slid=False) for letter in (2, 0, 19)]
            words.append(SimpleNamespace(accepted=["cat"], answer={"centers": centers},
                                         case=SimpleNamespace(presses=presses, word=SimpleNamespace(board=board))))
        # A word with a letter too many has no key for each press, and a finger that slid none for where it landed.
        slid = SimpleNamespace(x=9.0, y=9.0, slid=True)
        words += [SimpleNamespace(accepted=["at"], answer=words[0].answer, case=words[0].case),
                  SimpleNamespace(accepted=["cat"], answer=words[0].answer, case=SimpleNamespace(presses=[slid] * 3, word=words[0].case.word))] * 200
        found = fitting.spread(words, {board: 10.0})
        self.assertAlmostEqual(0.03, found["share of the board's width"], delta=0.003)
        self.assertAlmostEqual(0.16, found["share of a row's height"], delta=0.016)

    def test_the_shares_of_the_estimates_are_found(self):
        draw = random.Random(3)
        estimates = [[0.7, 0.1, 0.1, 0.1], [0.05, 0.05, 0.1, 0.8], [0.25, 0.25, 0.25, 0.25]]  # each of four words
        true = [0.6, 0.3, 0.1]
        drawn = [draw.choices(range(4), estimates[draw.choices(range(3), true)[0]])[0] for _ in range(20_000)]
        found = fitting.mixture([[one[word] for one in estimates] for word in drawn])
        self.assertAlmostEqual(1.0, sum(found), places=9)
        for share, expected in zip(found, true):
            self.assertAlmostEqual(expected, share, delta=0.05)

    def test_an_estimate_that_never_knew_the_word_counts_next_to_nothing(self):
        self.assertLess(fitting.mixture([[0.0, 0.01]] * 1000)[0], 0.001)


class TheFiguresTest(unittest.TestCase):
    def test_the_days_are_split_in_order_into_parts_of_about_as_many_words(self):
        days = ["2026-12-13"] * 10 + ["2026-12-11"] * 10 + ["2026-12-12"] * 60 + ["2026-12-14"] * 20
        self.assertEqual({"2026-12-11": 0, "2026-12-12": 0, "2026-12-13": 3, "2026-12-14": 4}, fitting.blocks(days))

    def test_the_ways_to_be_wrong(self):
        def word(typed, meant):
            return fitting.replay.Judged(SimpleNamespace(typed=typed), {}, [meant], None)
        found = fitting.figures([(word("the", "the"), "the"), (word("The", "the"), "The"), (word("hone", "hone"), "home"),
                                 (word("teh", "the"), "teh"), (word("teh", "the"), "tech"), (word("teh", "the"), "the")])
        self.assertEqual({"words": 6, "typed right and changed": 1, "mistake left": 1, "another wrong word": 1}, dict(found))


class TheWholeRunTest(test_replay_space.RecordingTest):
    """The script on a made-up recording, with made-up evidence in the place of the app's."""

    script = fitting.replay

    def setUp(self):
        super().setUp()
        self.rule = json.loads(fitting.RULE.read_text(encoding="utf-8"))
        self.file = self.folder / "rule.json"
        self.file.write_text(json.dumps(self.rule), encoding="utf-8")
        self.names = list(self.rule["weights"]["one letter on each key"])
        self.asked = []
        self.shown = {}  # what the app reads in the presses of a word, where it is not what was touched
        for day in range(5):  # on one kind of board, and the first two also on the other
            self.phone.open(at=START + day * 24 * HOUR).type("we glimmerbox teh ").corrects("teh", "the").type("quolp ", off=(0.2, 0.1))
            if day < 2:
                self.phone.open(layout="compact_16_astra").type("we too ")
        self.phone.close()

    def run_script(self, *args, written=None):
        """What the app would answer: `teh` can mean "the", and every other word only itself."""
        def answers(path):
            rule, typed = None, []
            for line in path.read_text(encoding="utf-8").splitlines():
                line = json.loads(line)
                rule, typed = line.get("rule", rule), typed + line.get("typed", [])
            self.asked.append(rule)
            def numbers(words, typed):
                evidence = [dict(touch=0.0 if text == typed else -4.0, odds={"teh": -20.0, "quilt": 5.0}.get(text, -5.0),
                                 typed=float(text == typed)) for text in words]
                return [one.get(name, 0.0) for one in evidence for name in self.names]

            def leads(words):
                return [0.0] + [self.rule["lead"]] * (len(words) - 1)

            of = {}
            for word in typed:
                text = word["word"]
                words = [text, *(["the"] if text == "teh" else [])]
                of[word["id"]] = {
                    "written": (written or {}).get(text, words[-1]), "row": [], "known": True, "previous": "",
                    "centers": [DESIGNS["classic"]["keys"].get(letter, [0, 0]) for letter in "abcdefghijklmnopqrstuvwxyz"],
                    "candidates": words, "evidence": numbers(words, text), "leads": leads(words), "estimates": [0.4, 0.2, 0.1, 0.1, 0.1, 0.0, 0.1],
                    "read": [text], "writtenAsRead": words[-1]}
                if text in self.shown:
                    shown = self.shown[text], *words
                    of[word["id"]].update(read=[shown[0]], writtenAsRead=(written or {}).get(shown[0], shown[0]),
                                          candidatesAsRead=shown, evidenceAsRead=numbers(shown, text), leadsAsRead=leads(shown))
            return fitting.replay.Answers(of, self.names, list(self.rule["odds"]))

        printed = io.StringIO()
        with (mock.patch.object(fitting.replay, "run_kotlin", answers), mock.patch.object(fitting, "RULE", self.file),
              mock.patch.object(fitting, "SCRIPTS", self.file.parent / "scripts"),
              mock.patch.object(sys, "argv", ["fit-meant-word.py", "--phone-db", str(self.phone.path), "--pc-db", str(self.pc),
                                              "--private-dir", str(self.private), *args]),
              contextlib.redirect_stdout(printed), contextlib.redirect_stderr(printed)):
            self.assertEqual(0, fitting.main())
        return json.loads(self.file.read_text(encoding="utf-8")), printed.getvalue()

    def test_the_file_gets_every_number_and_says_where_they_come_from(self):
        rule, printed = self.run_script("--later", "2026-12-23", "--later", "ten keys=2026-12-21")
        # The app reads this file: the same names, nothing more and nothing less.
        self.assertEqual({part: set(self.rule[part]) for part in ("spread", "odds")}, {part: set(rule[part]) for part in ("spread", "odds")})
        self.assertEqual({keys: set(self.names) for keys in self.rule["weights"]}, {keys: set(known) for keys, known in rule["weights"].items()})
        self.assertEqual(set(self.rule), set(rule))
        for chosen in ("lead", "strayPresses", "whileTyping"):
            self.assertEqual(self.rule[chosen], rule[chosen])
        self.assertEqual({"by": "scripts/fit-meant-word.py", "days": {
            "one letter on each key": {"from": "2026-12-20", "to": "2026-12-24"},
            "several letters on a key": {"from": "2026-12-20", "to": "2026-12-21"},
        }}, rule["fitted"])
        # The evidence is asked for with the numbers of the app first, then with the new spread and odds.
        self.assertIsNone(self.asked[0])
        self.assertEqual((rule["spread"], rule["odds"]), (self.asked[1]["spread"], self.asked[1]["odds"]))
        self.assertAlmostEqual(1.0, sum(rule["odds"].values()), places=3)
        self.assertGreater(rule["weights"]["one letter on each key"]["odds"], 0)
        for line in ("One letter on each key, typed from 2026-12-20 to 2026-12-24", "each fifth of the days by the others",
                     "from 2026-12-23 on by the days before", "from 2026-12-21 on by the days before",
                     "20 words give the weights.", "4 words give the weights.", "read by somebody for 0 of the words"):
            self.assertIn(line, printed)
        for word in ("glimmerbox", "quolp", "teh"):
            self.assertNotIn(word, printed)

    def test_the_letters_that_are_read_are_judged_by_the_same_weights(self):
        def wrong(printed):
            """By screen, the words that come out wrong in each row for the boards with one letter per key."""
            touched, read = printed.partition("Several letters")[0].split(" The letters ")[1:]
            return [[int(row[48:].split()[1]) for row in part.splitlines() if "%" in row] for part in (touched, read)]
        self.assertEqual([[0, 0, 0, 0]] * 2, wrong(self.run_script("--later", "2026-12-23")[1]))
        # `quolp` was meant each time, and the evidence speaks for what stands there in its place.
        self.shown = {"quolp": "quilt"}
        rule, printed = self.run_script("--later", "2026-12-23")
        self.assertEqual([[0, 0, 0, 0], [5, 5, 2, 5]], wrong(printed))
        self.shown = {}
        self.assertEqual(self.run_script("--later", "2026-12-23")[0], rule, "the weights come from what was touched")

    def test_evidence_that_does_not_give_what_space_writes_stops_the_run(self):
        before = self.file.read_text(encoding="utf-8")
        self.shown = {"quolp": "quilt"}
        for other in ({"teh": "teh"}, {"quilt": "quolp"}):
            with self.assertRaisesRegex(SystemExit, "EVIDENCE_DOES_NOT_GIVE_WHAT_SPACE_WRITES session 1 at"):
                self.run_script(written=other)
        self.assertEqual(before, self.file.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
