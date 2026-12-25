#!/usr/bin/env python3
"""Unit tests for scripts/explore-unconstrained-layouts.py."""

import importlib.util
import sqlite3
import tempfile
import unittest
from collections import Counter
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parent / "explore-unconstrained-layouts.py"
spec = importlib.util.spec_from_file_location("explore_unconstrained", SCRIPT_PATH)
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)


class ExploreUnconstrainedLayoutsTest(unittest.TestCase):
    def test_solve_linear_system_exact(self):
        a = [[2.0, 1.0], [1.0, 3.0]]
        b = [5.0, 10.0]
        x = mod.solve_linear_system(a, b)
        self.assertAlmostEqual(x[0], 1.0, places=6)
        self.assertAlmostEqual(x[1], 3.0, places=6)

    def test_fit_empirical_motor_model_deconfounds_layout_baseline(self):
        with tempfile.TemporaryDirectory() as td:
            db = Path(td) / "synth.db"
            con = sqlite3.connect(db)
            con.execute(
                """
                CREATE TABLE key_events (
                    id INTEGER PRIMARY KEY,
                    session_id INTEGER,
                    ts_ms INTEGER,
                    event_mono_ms INTEGER,
                    event_type TEXT,
                    down_x REAL,
                    down_y REAL,
                    kb_width_px REAL,
                    kb_height_px REAL,
                    qwerty_design TEXT,
                    key_center_x REAL,
                    key_center_y REAL,
                    key_width_px REAL,
                    key_height_px REAL,
                    number_row INTEGER,
                    key_label TEXT
                )
                """
            )
            # Two layouts with different baselines (150ms vs 350ms) but identical +2ms/mm distance slope
            eid = 1
            for sess, design, base_ms in [(1, "classic", 150), (2, "c16", 350)]:
                t = 1000
                pts = [(100, 100), (900, 100), (150, 120), (850, 500), (200, 600)] * 10
                for idx, (x, y) in enumerate(pts):
                    if idx > 0:
                        px, py = pts[idx - 1]
                        dist_mm = ((x - px) ** 2 + (y - py) ** 2) ** 0.5 / 1000.0 * mod.W_MM
                        t += int(round(base_ms + 2.0 * dist_mm))
                    con.execute(
                        "INSERT INTO key_events VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        (eid, sess, t, t, "tap", x, y, 1000.0, 700.0, design, x + 10.0, y - 8.0, 100.0, 100.0, 0, "a"),
                    )
                    eid += 1
            con.commit()
            con.close()

            model = mod.fit_empirical_motor_model(db)
            self.assertEqual(model["n_layouts_controlled"], 2)
            self.assertGreater(model["n_pairs_used"], 80)
            # Distance coefficient should be clearly positive (~2 ms/mm), not corrupted by 200ms layout offset
            self.assertGreater(model["beta"][1], 1.2)
            self.assertLess(model["beta"][1], 3.0)

    def test_power_voronoi_and_relaxation_cover_all_26_letters(self):
        groups = ["aei"[:1] + "rst", "e" + "nd", "i" + "lc", "o" + "mp", "u" + "gh", "bfv", "kwy", "jqxz"]
        # Use a clean 8-key partition covering all 26 letters exactly once
        groups = ["arst", "end", "ilc", "omp", "ugh", "bfv", "kwy", "jqxz"]
        self.assertEqual(len("".join(groups)), 26)
        self.assertEqual(len(set("".join(groups))), 26)

        pts = [(0.5, 0.5)] * 11
        relaxed = mod.relax_centers_min_clearance(pts, 70.8, 49.2, min_sep_mm=12.0, iters=30)
        self.assertEqual(len(relaxed), 11)
        # Every point stays strictly inside [0, 1]^2 and separates meaningfully
        for x, y in relaxed:
            self.assertTrue(0.05 <= x <= 0.95 and 0.08 <= y <= 0.92)
        dists = [
            ((relaxed[i][0] - relaxed[j][0]) * 70.8) ** 2 + ((relaxed[i][1] - relaxed[j][1]) * 49.2) ** 2
            for i in range(len(relaxed))
            for j in range(i + 1, len(relaxed))
        ]
        self.assertGreater(min(dists) ** 0.5, 9.0)

        # Higher power weight expands ownership past the unweighted midpoint
        owners_eq = mod.power_voronoi_owner(0.49, 0.5, [(0.3, 0.5), (0.7, 0.5)], [0.0, 0.0], 70.8, 49.2)
        owners_wt = mod.power_voronoi_owner(0.49, 0.5, [(0.3, 0.5), (0.7, 0.5)], [0.0, 50.0], 70.8, 49.2)
        self.assertEqual(owners_eq, 0)
        self.assertEqual(owners_wt, 1)

    def test_render_voronoi_diagram_writes_valid_png(self):
        motor = {
            "beta": [0.0, 1.0, -10.0, 5.0, 0.0, 0.0, 0.0, 0.0],
            "n_pairs_used": 100,
            "base_iki_ms": 220.0,
            "w_mm": 70.8,
            "h_mm": 49.2,
            "aspect": 49.2 / 70.8,
            "sigma_x_mm": 1.8,
            "sigma_y_mm": 2.1,
        }
        groups = ["arst", "end", "ilc", "omp", "ugh", "bfv", "kwy", "jqxz"]
        centers = [
            (0.2, 0.25), (0.5, 0.25), (0.8, 0.25),
            (0.2, 0.55), (0.5, 0.55), (0.8, 0.55),
            (0.25, 0.82), (0.75, 0.82),
            (0.50, 0.82), (0.88, 0.78), (0.12, 0.78),
        ]
        layout = {
            "groups": groups,
            "labels": [g.upper() for g in groups] + ["SPACE", "BKSP", "DEL"],
            "centers": centers,
            "weights_mm2": [10.0] * 11,
            "space_idx": 8,
            "bksp_idx": 9,
            "del_idx": 10,
        }
        metrics = {
            "name": "Test-8",
            "k": 8,
            "bg_top1_acc": 96.5,
            "tap_hit_pct": 99.1,
            "pred_ms": 225.0,
            "travel_mm": 19.5,
            "same_key_pct": 3.1,
        }
        with tempfile.TemporaryDirectory() as td:
            out = Path(td) / "diag.png"
            mod.render_voronoi_diagram(layout, metrics, motor, out)
            self.assertTrue(out.exists())
            self.assertGreater(out.stat().st_size, 5000)


if __name__ == "__main__":
    unittest.main()
