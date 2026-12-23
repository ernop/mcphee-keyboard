#!/usr/bin/env python3
"""Tests for scripts/optimize-ergonomic-layout.py: shipped geometry, word positions and the session split."""

import importlib.util
import os
import sqlite3
import tempfile
import unittest

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
_spec = importlib.util.spec_from_file_location("optimize_ergonomic_layout", os.path.join(SCRIPT_DIR, "optimize-ergonomic-layout.py"))
opt = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(opt)


class LoadBoardTest(unittest.TestCase):
    def test_the_shipped_arc_boards_come_from_the_geometry_file(self):
        keys, space, max_per_key = opt.load_board("compact_16_arc")
        self.assertEqual(10, len(keys))
        self.assertEqual(3, max_per_key)
        self.assertEqual(26, sum(len(letters) for letters, _, _, _ in keys))
        self.assertAlmostEqual(0.665, space[0], places=3)
        groups = {letters for letters, _, _, _ in keys}
        self.assertIn("afx", groups)
        self.assertIn("ej", groups)
        # Letter rows, then the Space row, top to bottom.
        rows = sorted({(r, y) for _, r, _, y in keys})
        self.assertEqual([0, 1, 2], [r for r, _ in rows])
        self.assertTrue(rows[0][1] < rows[1][1] < rows[2][1] < space[1] < 1.0)

    def test_astra_keeps_its_four_letter_keys(self):
        keys, _, max_per_key = opt.load_board("compact_16_astra")
        self.assertEqual(4, max_per_key)
        self.assertEqual(10, len(keys))


class CorpusTest(unittest.TestCase):
    def test_an_unknown_word_keeps_its_place_and_breaks_the_context(self):
        word_rank = {"the": 0, "cat": 1, "sat": 2}
        st = opt.corpus_stats(["the cat zzyzx sat"], word_rank)
        self.assertEqual([["the", "cat", None, "sat"]], st["sentences"])
        self.assertEqual(1, st["unknown_tokens"])
        self.assertEqual(3, sum(st["word_freq"].values()))
        # `c` and `s` share a key, so `cat` and `sat` collide; `cat` is the more common word.
        groups = ["cs"] + [c for c in "abdefghijklmnopqrtuvwxyz"]
        bigrams = {("cat", "sat"): 1}
        res = opt.evaluate_partition(groups, ["the", "cat", "sat"], word_rank, bigrams, st["word_freq"], st["char_bg"], st["sentences"])
        # `sat` follows an unknown word, so it is scored with no previous word and taken for `cat`:
        # read as the word after `cat`, the bigram would have picked it.
        self.assertAlmostEqual(200.0 / 3.0, res["bg_top1_acc"])

    def test_the_latest_sessions_are_held_out(self):
        with tempfile.TemporaryDirectory() as tmp:
            db = os.path.join(tmp, "t.db")
            con = sqlite3.connect(db)
            con.execute("CREATE TABLE typing_sessions (id INTEGER PRIMARY KEY, started_at_ms INTEGER, final_text TEXT)")
            for i in range(10):
                con.execute("INSERT INTO typing_sessions VALUES (?, ?, ?)", (i, 1000 - i, "cat" if i < 2 else "the"))
            con.execute("INSERT INTO typing_sessions VALUES (99, 5, '')")
            con.commit()
            con.close()
            train, held, (n_train, n_held) = opt.load_corpus({"the": 0, "cat": 1}, db)
        self.assertEqual((8, 2), (n_train, n_held))
        # Sessions 0 and 1 started last.
        self.assertEqual(2, held["word_freq"]["cat"])
        self.assertEqual(0, train["word_freq"]["cat"])


if __name__ == "__main__":
    unittest.main()
