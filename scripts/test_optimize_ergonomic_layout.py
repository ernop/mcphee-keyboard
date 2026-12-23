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


ROWS = [0.123, 0.355, 0.586, 0.838]
MANIFEST = opt.load_manifest()
FOUR = [1.0, 1.0, 1.0, 1.08]


def key_events_db(path, taps):
    """A pulled-database stand-in holding [taps] as
    (design, width, height, row, center_y, rect_height, ts, adapt_mode, adapted_active, layout) rows."""
    con = sqlite3.connect(path)
    con.execute(
        "CREATE TABLE key_events (qwerty_design TEXT, kb_width_px INTEGER, kb_height_px INTEGER, key_row INTEGER, "
        "key_center_y REAL, key_height_px REAL, ts_ms INTEGER, touch_adapt_mode TEXT, adapted_active INTEGER, "
        "layout TEXT, number_row INTEGER)"
    )
    con.executemany("INSERT INTO key_events VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)", taps)
    con.commit()
    con.close()


def fixture(name, taps):
    tmp = tempfile.TemporaryDirectory()
    db = os.path.join(tmp.name, name)
    key_events_db(db, taps)
    return tmp, db


class LoadBoardTest(unittest.TestCase):
    def test_the_shipped_arc_boards_come_from_the_geometry_file(self):
        keys, space, max_per_key = opt.load_board(MANIFEST, "compact_16_arc", ROWS)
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

        keys, space, max_per_key = opt.load_board(MANIFEST, "compact_15_arc", ROWS)
        self.assertEqual(11, len(keys))
        self.assertEqual(3, max_per_key)
        self.assertIn("e", {g for g, _, _, _ in keys})
        self.assertAlmostEqual(0.665, space[0], places=3)

    def test_astra_keeps_its_four_letter_keys(self):
        keys, _, max_per_key = opt.load_board(MANIFEST, "compact_16_astra", ROWS)
        self.assertEqual(4, max_per_key)
        self.assertEqual(10, len(keys))

    def test_a_board_whose_rows_do_not_match_the_measurement_is_refused(self):
        with self.assertRaises(ValueError):
            opt.load_board(MANIFEST, "compact_16_arc", ROWS[:3])


class MeasuredRowsTest(unittest.TestCase):
    CENTERS = [86.43, 248.41, 410.39, 586.86]

    def drawn(self, design, size=(1008, 700), ts=100, bottom=(166, 586.86)):
        w, h = size
        out = [(design, w, h, r, y, 137, ts, "off", None, "QWERTY") for r, y in enumerate(self.CENTERS[:3])]
        out.append((design, w, h, 3, bottom[1], bottom[0], ts, "off", None, "QWERTY"))
        return out

    def test_rows_come_from_drawn_keys_of_designs_with_the_same_row_heights(self):
        self.assertEqual(FOUR, MANIFEST["designs"]["compact_16_astra"]["rowHeights"])
        taps = self.drawn("c16_astra_c") * 3  # a historical id, mapped to compact_16_astra
        # Reshaped by visible adaptation, or adaptation unknown: not the drawn rows.
        taps += [("c16_astra_c", 1008, 700, r, 10.0, 90, 200, "visible", 1, "QWERTY") for r in range(4)] * 9
        taps += [("c16_astra_c", 1008, 700, r, 10.0, 90, 200, "visible", None, "QWERTY") for r in range(4)] * 9
        # A symbol layer, an unknown design, and a design with other row heights, more often tapped.
        taps += [("c16_astra_c", 1008, 700, r, 20.0, 137, 200, "off", None, "SYMBOLS_1") for r in range(4)] * 9
        taps += [("not_a_design", 1008, 700, r, 30.0, 137, 200, "off", None, "QWERTY") for r in range(4)] * 9
        other = next(d for d, e in MANIFEST["designs"].items() if e["rowHeights"] != FOUR)
        taps += [(other, 1008, 700, r, 40.0, 137, 200, "off", None, "QWERTY") for r in range(4)] * 9
        # Adaptation on but not yet active still draws the keys.
        taps += [("compact_16_astra", 1008, 700, r, y, 137, 50, "visible", 0, "QWERTY") for r, y in enumerate(self.CENTERS[:3])]
        tmp, db = fixture("t.db", taps)
        with tmp:
            centers, size, n, spreads = opt.measured_rows(db, MANIFEST, FOUR)
        self.assertEqual((1008, 700), size)
        self.assertEqual(15, n)
        self.assertEqual([0.0] * 4, spreads)
        for got, want in zip(centers, self.CENTERS):
            self.assertAlmostEqual(want / 700, got)

    def test_a_redrawn_row_is_measured_as_last_drawn(self):
        # The bottom row grew from 148 to 166 px in a later build; older taps are the majority.
        taps = self.drawn("compact_16_arc", ts=10, bottom=(148, 577.86)) * 5 + self.drawn("compact_16_arc", ts=20)
        tmp, db = fixture("t.db", taps)
        with tmp:
            centers, _, _, _ = opt.measured_rows(db, MANIFEST, FOUR)
        self.assertAlmostEqual(586.86 / 700, centers[3])
        self.assertAlmostEqual(86.43 / 700, centers[0])

    def test_the_most_tapped_size_wins_and_a_missing_row_is_refused(self):
        taps = self.drawn("compact_16_arc") * 2 + self.drawn("compact_16_arc", size=(1008, 632))
        tmp, db = fixture("t.db", taps)
        with tmp:
            self.assertEqual((1008, 700), opt.measured_rows(db, MANIFEST, FOUR)[1])
        tmp, db = fixture("t.db", self.drawn("compact_16_arc")[:3])
        with tmp:
            with self.assertRaises(ValueError):
                opt.measured_rows(db, MANIFEST, FOUR)
            with self.assertRaises(ValueError):
                opt.measured_rows(db, MANIFEST, [9.0])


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
