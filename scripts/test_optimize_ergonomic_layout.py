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


ROWS = [0.124, 0.354, 0.586, 0.826]


def key_events_db(path, taps):
    """A pulled-database stand-in holding [taps] as (design, width, height, row, center_y) rows."""
    con = sqlite3.connect(path)
    con.execute(
        "CREATE TABLE key_events (qwerty_design TEXT, kb_width_px INTEGER, kb_height_px INTEGER, "
        "key_row INTEGER, key_center_y REAL, number_row INTEGER)"
    )
    con.executemany("INSERT INTO key_events VALUES (?, ?, ?, ?, ?, 0)", taps)
    con.commit()
    con.close()


class LoadBoardTest(unittest.TestCase):
    def test_the_shipped_arc_boards_come_from_the_geometry_file(self):
        keys, space, max_per_key = opt.load_board("compact_16_arc", ROWS)
        self.assertEqual(10, len(keys))
        self.assertEqual(3, max_per_key)
        self.assertEqual(26, sum(len(letters) for letters, _, _, _ in keys))
        self.assertAlmostEqual(0.665, space[0], places=3)
        self.assertEqual(ROWS[3], space[1])
        groups = {letters for letters, _, _, _ in keys}
        self.assertIn("afx", groups)
        self.assertIn("ej", groups)
        # Each letter row at its measured center, top to bottom.
        self.assertEqual({(0, ROWS[0]), (1, ROWS[1]), (2, ROWS[2])}, {(r, y) for _, r, _, y in keys})
        # Row 0 holds `?`, `Del` and three equal letter keys: the letter keys' centers.
        self.assertEqual(["bn", "afx", "cm"], [g for g, r, _, _ in sorted(keys, key=lambda k: k[2]) if r == 0])
        xs = sorted(x for _, r, x, _ in keys if r == 0)
        self.assertAlmostEqual(xs[1] - xs[0], xs[2] - xs[1], places=3)
        self.assertTrue(0.3 < xs[0] and xs[2] < 0.95)

        keys, space, max_per_key = opt.load_board("compact_15_arc", ROWS)
        self.assertEqual(11, len(keys))
        self.assertEqual(3, max_per_key)
        self.assertIn("e", {g for g, _, _, _ in keys})
        self.assertAlmostEqual(0.665, space[0], places=3)

    def test_astra_keeps_its_four_letter_keys(self):
        keys, _, max_per_key = opt.load_board("compact_16_astra", ROWS)
        self.assertEqual(4, max_per_key)
        self.assertEqual(10, len(keys))

    def test_a_board_whose_rows_do_not_match_the_measurement_is_refused(self):
        with self.assertRaises(ValueError):
            opt.load_board("compact_16_arc", ROWS[:3])


class MeasuredRowsTest(unittest.TestCase):
    def test_row_centers_come_from_the_most_tapped_keyboard_with_that_many_rows(self):
        taps = []
        for row, y in enumerate([87, 248, 410, 578]):
            taps += [("four_rows", 1008, 700, row, y)] * 3
        # A different height, and a 3-row keyboard at the same size: neither counts.
        taps += [("four_rows", 1008, 632, row, 50) for row in range(4)]
        taps += [("three_rows", 1008, 700, row, 10) for row in range(3)] * 5
        with tempfile.TemporaryDirectory() as tmp:
            db = os.path.join(tmp, "t.db")
            key_events_db(db, taps)
            centers, size, n = opt.measured_rows(db, 4)
            self.assertEqual((1008, 700), size)
            self.assertEqual(12, n)
            for got, want in zip(centers, [87, 248, 410, 578]):
                self.assertAlmostEqual(want / 700, got)
            with self.assertRaises(ValueError):
                opt.measured_rows(db, 5)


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
