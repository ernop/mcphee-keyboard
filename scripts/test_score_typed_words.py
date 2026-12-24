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
    return score.backfill.TypedDoc(start_ms, end_ms, (name, text.split(), frozenset()))


class ReplayTest(unittest.TestCase):
    def setUp(self):
        self.asked = []

    def plan_for(self, pc_docs, phone_docs, corrected):
        """Stands in for the typing evidence: accepts every word typed so far that the dictionary lacks."""
        self.asked.append(([d[0] for d in pc_docs], [d[0] for d in phone_docs], dict(corrected)))
        words = {tok for _, toks, _ in pc_docs + phone_docs for tok in toks}
        return {"covered": [{"word": w} for w in sorted(DICTIONARY)],
                "custom_words": [{"word": w} for w in sorted(words - DICTIONARY)], "contact_names": []}

    def replay(self, pc, phone, since_ms, corrections=(), own=frozenset({"glimmerbox"})):
        return score.replay(pc, phone, list(corrections), [], since_ms, DICTIONARY, set(own), self.plan_for)

    def test_a_session_knows_everything_that_had_ended_when_it_began(self):
        phone = [typed("phone:1", 0, 10, "open the door"), typed("phone:2", 40, 50, "close the door"),
                 typed("phone:3", 70, 80, "open a window")]
        pc = [typed("pc:1", 20, 60, "the window")]
        found = self.replay(pc, phone, since_ms=15)
        # pc:1 had not ended when phone:2 began. phone:3 knows all three, though two of them were typed
        # after the first word that is scored.
        self.assertEqual([([], ["phone:1"], {}), ([], ["phone:1"], {}), (["pc:1"], ["phone:1", "phone:2"], {})],
                         self.asked)
        # Each line adds the phone texts that are new to it.
        self.assertEqual([["open the door"], [], ["close the door"]], [s["phoneTexts"] for s in found.sessions])
        self.assertEqual([["the", "window"], ["close", "the", "door"], ["open", "a", "window"]],
                         [[w["word"] for w in s["words"]] for s in found.sessions])
        self.assertEqual([None, "the"], [w["previous"] for w in found.sessions[0]["words"]])

    def test_a_new_word_is_learned_for_the_sessions_after_it(self):
        phone = [typed("phone:1", 10, 20, "open glimmerbox"), typed("phone:2", 30, 40, "close glimmerbox"),
                 typed("phone:3", 50, 60, "glimmerbox")]
        found = self.replay([], phone, since_ms=0)
        words = [s["typedLanguage"] and json.loads(s["typedLanguage"])["words"] for s in found.sessions]
        # None: an import at the third session would have sent the same as at the second.
        self.assertEqual([[], ["glimmerbox"], None], words)
        self.assertEqual(["own"] * 3, [s["words"][-1]["group"] for s in found.sessions])
        self.assertEqual(2, found.accepted_before)

    def test_a_correction_counts_from_when_it_was_made(self):
        phone = [typed("phone:1", 10, 20, "open the door"), typed("phone:2", 30, 40, "close the door")]
        self.replay([], phone, since_ms=0, corrections=[(5, "teh"), (15, "teh"), (35, "opne")])
        self.assertEqual([{"teh": 1}, {"teh": 2}], [corrected for _, _, corrected in self.asked])

    def test_words_that_are_not_scored_are_counted_and_still_known_later(self):
        phone = [typed("phone:1", 10, 20, "dont' zzyzx"), typed("phone:2", 30, 40, "open zzyzx door")]
        found = self.replay([], phone, since_ms=0)
        self.assertEqual({"with an apostrophe": 1, "typos and unproven spellings": 2}, dict(found.left_out))
        (only,) = found.sessions
        self.assertEqual(["dont' zzyzx"], only["phoneTexts"])
        # The word before `door` is not known to be a word, so it gives no context.
        self.assertEqual([(None, "open"), (None, "door")], [(w["previous"], w["word"]) for w in only["words"]])

    def test_the_default_layouts_are_shipped_boards_and_include_the_local_one(self):
        manifest = json.loads((SCRIPT_DIR.parent / "eval/layout-geometry.json").read_text(encoding="utf-8"))
        layouts = score.DEFAULT_LAYOUTS.split(",")
        self.assertIn("compact_16_local", layouts)
        self.assertLessEqual(set(layouts), manifest["designs"].keys())


if __name__ == "__main__":
    unittest.main()
