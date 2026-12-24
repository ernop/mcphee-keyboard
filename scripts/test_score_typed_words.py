#!/usr/bin/env python3
"""Tests for scripts/score-typed-words.py: what the keyboard knows for each typed word. Synthetic data only."""

import importlib.util
import json
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("score_typed_words", SCRIPT_DIR / "score-typed-words.py")
score = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(score)

DICTIONARY = {"open", "the", "door", "close", "a", "window"}


def typed(name: str, start_ms: int, end_ms: int, text: str):
    """A phone text; `_` stands for a word the keyboard did not write."""
    return score.backfill.TypedDoc(
        start_ms, end_ms, score.backfill.Doc(name, [None if tok == "_" else tok for tok in text.split()], frozenset()))


class ReplayTest(unittest.TestCase):
    def setUp(self):
        self.asked = []

    def plan_for(self, phone_docs, mail, corrected):
        """Stands in for the typing evidence: accepts every word typed so far that the dictionary lacks."""
        self.asked.append(([d[0] for d in phone_docs], [d[0] for d in mail[0]], dict(corrected)))
        words = {tok for doc in phone_docs for tok in doc.tokens if tok is not None}
        return {"covered": [{"word": w} for w in sorted(DICTIONARY)],
                "custom_words": [{"word": w} for w in sorted(words - DICTIONARY)],
                "contact_names": [{"display": name} for name in mail[1]]}

    def replay(self, phone, since_ms=0, corrections=(), mail=(), own=frozenset({"glimmerbox"})):
        """`mail` holds (sent at, text) pairs; each was sent to a person named after its time."""
        def mail_before(ms):
            sent = [(at, text) for at, text in mail if at < ms]
            return ([score.backfill.Doc(f"mail:{at}", text.split(), frozenset()) for at, text in sent],
                    [f"Name{at}" for at, _ in sent])
        return score.replay([t for t in phone if t.start_ms >= since_ms], phone, list(corrections), mail_before,
                            DICTIONARY, set(own), self.plan_for)

    def test_a_text_knows_everything_that_had_ended_when_it_was_begun(self):
        phone = [typed("a", 0, 10, "open the door"), typed("b", 20, 60, "the window"),
                 typed("c", 40, 50, "close the door"), typed("d", 70, 80, "open a window")]
        found = self.replay(phone, since_ms=15)
        # b had not ended when c was begun. d knows all three, though two of them were typed after the
        # first word that is scored.
        self.assertEqual([["a"], ["a"], ["a", "c", "b"]], [known for known, _, _ in self.asked])
        # Each line adds the texts that are new to it.
        self.assertEqual([[["open the door"]], [], [["close the door"], ["the window"]]],
                         [t["phoneTexts"] for t in found.texts])
        self.assertEqual([["the", "window"], ["close", "the", "door"], ["open", "a", "window"]],
                         [[w["word"] for w in t["words"]] for t in found.texts])
        self.assertEqual([None, "the"], [w["previous"] for w in found.texts[0]["words"]])

    def test_a_new_word_is_learned_for_the_texts_after_it(self):
        phone = [typed("a", 10, 20, "open glimmerbox"), typed("b", 30, 40, "close glimmerbox"),
                 typed("c", 50, 60, "glimmerbox")]
        found = self.replay(phone)
        words = [t["typedLanguage"] and json.loads(t["typedLanguage"])["words"] for t in found.texts]
        # None: an import at the third text would have sent the same as at the second.
        self.assertEqual([[], ["glimmerbox"], None], words)
        self.assertEqual(["own"] * 3, [t["words"][-1]["group"] for t in found.texts])
        self.assertEqual(2, found.accepted_before)

    def test_a_correction_counts_from_when_it_was_made(self):
        phone = [typed("a", 10, 20, "open the door"), typed("b", 30, 40, "close the door")]
        self.replay(phone, corrections=[(5, "teh"), (15, "teh"), (35, "opne")])
        self.assertEqual([{"teh": 1}, {"teh": 2}], [corrected for _, _, corrected in self.asked])

    def test_mail_counts_from_when_it_was_sent(self):
        phone = [typed("a", 10, 20, "open the door"), typed("b", 30, 40, "close the door")]
        found = self.replay(phone, mail=[(5, "the door"), (25, "a window"), (35, "the window")])
        self.assertEqual([["mail:5"], ["mail:5", "mail:25"]], [mail for _, mail, _ in self.asked])
        self.assertEqual([{"door": 1, "the": 1}, {"a": 1, "door": 1, "the": 1, "window": 1}],
                         [json.loads(t["typedLanguage"])["word_counts"] for t in found.texts])
        self.assertEqual([["Name5"], ["Name5", "Name25"]], [t["contacts"] for t in found.texts])

    def test_words_that_are_not_scored_are_counted_and_still_known_later(self):
        phone = [typed("a", 10, 20, "dont' zzyzx"), typed("b", 30, 40, "open zzyzx door")]
        found = self.replay(phone)
        self.assertEqual({"with an apostrophe, digit or hyphen": 1, "typos and unproven spellings": 2},
                         dict(found.left_out))
        (only,) = found.texts
        self.assertEqual([["dont' zzyzx"]], only["phoneTexts"])
        # The word before `door` is not known to be a word, so it gives no context.
        self.assertEqual([(None, "open"), (None, "door")], [(w["previous"], w["word"]) for w in only["words"]])

    def test_a_word_the_keyboard_did_not_write_is_neither_scored_nor_known_nor_context(self):
        phone = [typed("a", 10, 20, "open the _ door"), typed("b", 30, 40, "_ window")]
        found = self.replay(phone)
        self.assertEqual([[(None, "open"), ("open", "the"), (None, "door")], [(None, "window")]],
                         [[(w["previous"], w["word"]) for w in t["words"]] for t in found.texts])
        self.assertEqual({}, dict(found.left_out))
        # The runs the keyboard wrote are apart, so the phone's model counts no pair across the gap.
        self.assertEqual([[], [["open the", "door"]]], [t["phoneTexts"] for t in found.texts])

    def test_the_default_layouts_are_shipped_boards_and_include_the_local_one(self):
        manifest = json.loads((SCRIPT_DIR.parent / "eval/layout-geometry.json").read_text(encoding="utf-8"))
        layouts = score.DEFAULT_LAYOUTS.split(",")
        self.assertIn("compact_16_local", layouts)
        self.assertLessEqual(set(layouts), manifest["designs"].keys())


if __name__ == "__main__":
    unittest.main()
