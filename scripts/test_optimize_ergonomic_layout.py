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

from test_word_evidence import PhoneDb, presses  # noqa: E402  (the script puts this folder on the path)


ROWS = [0.123, 0.355, 0.586, 0.838]
MANIFEST = opt.load_manifest()
FOUR = [1.0, 1.0, 1.0, 1.08]


def key_events_db(path, taps):
    """A pulled-database stand-in holding [taps] as (session, design, width, height, row, center_y,
    rect_height, ts, adapt_mode, adapted_active, layout) rows."""
    con = sqlite3.connect(path)
    con.execute(
        "CREATE TABLE key_events (session_id INTEGER, qwerty_design TEXT, kb_width_px INTEGER, kb_height_px INTEGER, "
        "key_row INTEGER, key_center_y REAL, key_height_px REAL, ts_ms INTEGER, touch_adapt_mode TEXT, "
        "adapted_active INTEGER, layout TEXT, number_row INTEGER)"
    )
    con.executemany("INSERT INTO key_events VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)", taps)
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
    NEW = [(86.43, 137), (248.41, 137), (410.39, 137), (586.86, 166)]
    OLD = [(86.43, 137), (248.41, 137), (410.39, 137), (577.86, 148)]

    @staticmethod
    def session(sid, design, rows, ts, size=(1008, 700), mode="off", active=None, layout="QWERTY", repeat=2):
        w, h = size
        return [(sid, design, w, h, r, y, kh, ts + r, mode, active, layout) for r, (y, kh) in enumerate(rows)] * repeat

    def measure(self, taps):
        tmp, db = fixture("t.db", taps)
        with tmp:
            return opt.measured_rows(db, MANIFEST, FOUR)

    def test_the_newest_session_that_drew_every_row_decides(self):
        self.assertEqual(FOUR, MANIFEST["designs"]["compact_16_astra"]["rowHeights"])
        # Many older sessions under a historical id drew the bottom row shorter; the newest drew it taller.
        taps = []
        for sid in range(1, 6):
            taps += self.session(sid, "c16_astra_c", self.OLD, ts=sid * 100)
        taps += self.session(6, "compact_16_astra", self.NEW, ts=1000)
        taps += self.session(7, "compact_16_arc", self.NEW, ts=900)
        centers, size, n = self.measure(taps)
        self.assertEqual((1008, 700), size)
        self.assertEqual(2, n)
        for got, (want, _) in zip(centers, self.NEW):
            self.assertAlmostEqual(want / 700, got)

    def test_a_newer_session_counts_only_if_it_tapped_every_row_on_drawn_keys(self):
        taps = self.session(1, "compact_16_arc", self.OLD, ts=100)
        # Newer, but missing the bottom row; reshaped by visible adaptation; adaptation unknown;
        # a symbol layer; an unknown design; a design with other row heights.
        taps += self.session(2, "compact_16_arc", self.NEW[:3], ts=200)
        taps += self.session(3, "compact_16_arc", self.NEW, ts=300, mode="visible", active=1)
        taps += self.session(4, "compact_16_arc", self.NEW, ts=400, mode="visible", active=None)
        taps += self.session(5, "compact_16_arc", self.NEW, ts=500, layout="SYMBOLS_1")
        taps += self.session(6, "not_a_design", self.NEW, ts=600)
        other = next(d for d, e in MANIFEST["designs"].items() if e["rowHeights"] != FOUR)
        taps += self.session(7, other, self.NEW, ts=700)
        # A row with two rectangles in one session is not one drawing.
        taps += self.session(8, "compact_16_arc", self.NEW, ts=800)
        taps.append((8, "compact_16_arc", 1008, 700, 3, 577.86, 148, 803, "off", None, "QWERTY"))
        centers, _, n = self.measure(taps)
        self.assertEqual(1, n)
        self.assertAlmostEqual(577.86 / 700, centers[3])
        # Adaptation on but not yet active still draws the keys.
        centers, _, _ = self.measure(taps + self.session(9, "compact_16_arc", self.NEW, ts=900, mode="visible", active=0))
        self.assertAlmostEqual(586.86 / 700, centers[3])

    def test_a_row_drawn_two_ways_in_one_session_or_split_across_sizes_is_left_out(self):
        base = self.session(1, "compact_16_arc", self.OLD, ts=100)
        for y, kh in ((586.86, 148), (577.86, 166)):  # the center alone, then the height alone, differs
            taps = base + self.session(2, "compact_16_arc", self.NEW, ts=200)
            taps.append((2, "compact_16_arc", 1008, 700, 3, y, kh, 203, "off", None, "QWERTY"))
            centers, _, n = self.measure(taps)
            self.assertEqual(1, n)
            self.assertAlmostEqual(577.86 / 700, centers[3])
        # One session's rows split across two keyboard sizes: neither size has every row.
        split = self.session(3, "compact_16_arc", self.NEW[:2], ts=300)
        split += [(3, "compact_16_arc", 1008, 632, r, y, kh, 300 + r, "off", None, "QWERTY") for r, (y, kh) in enumerate(self.NEW) if r >= 2]
        centers, size, n = self.measure(base + split)
        self.assertEqual(((1008, 700), 1), (size, n))
        self.assertAlmostEqual(577.86 / 700, centers[3])

    def test_rows_at_other_positions_are_another_drawing(self):
        moved = [(y + 5, kh) for y, kh in self.NEW]
        taps = self.session(1, "compact_16_arc", self.NEW, ts=100) + self.session(2, "compact_16_arc", moved, ts=200)
        centers, _, n = self.measure(taps)
        self.assertEqual(1, n)
        self.assertAlmostEqual(91.43 / 700, centers[0])

    def test_no_complete_session_is_refused(self):
        with self.assertRaises(ValueError):
            self.measure(self.session(1, "compact_16_arc", self.NEW[:3], ts=100))
        tmp, db = fixture("t.db", self.session(1, "compact_16_arc", self.NEW, ts=100))
        with tmp:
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

    def test_the_latest_sessions_with_a_known_text_are_held_out(self):
        with tempfile.TemporaryDirectory() as tmp:
            db = PhoneDb(os.path.join(tmp, "t.db"))
            for i in range(10):
                word = "the" if i < 8 else "cat"
                db.session(word, presses(word))
                # A reopened note between them is in neither part and moves no session to the other.
                db.session("the cat sat on the mat", presses("mat"))
            db.con.close()
            sessions = opt.word_evidence.session_texts(db.path)
        train, held, (n_train, n_held) = opt.load_corpus({"the": 0, "cat": 1, "sat": 2}, sessions)
        self.assertEqual((8, 2), (n_train, n_held))
        self.assertEqual({"the": 8}, dict(train["word_freq"]))
        self.assertEqual({"cat": 2}, dict(held["word_freq"]))


if __name__ == "__main__":
    unittest.main()
