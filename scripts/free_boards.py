"""The boards without rows that were typed on (docs/FREE-BOARDS.md). The recording has their files, one for each geometry id."""

from __future__ import annotations

import json
import math
import sqlite3
import statistics
from typing import Dict

# The units in which presses on them are recorded: BoardGeometry.WIDTH, and SwipeGeometry.ROW_ASPECT for each key height.
WIDTH, KEY_HEIGHT = 10.0, 1.25


def files(con: sqlite3.Connection) -> Dict[str, str]:
    """By geometry id. The table is new in version 12 of the database; before that there were no such boards."""
    if not con.execute("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'boards'").fetchone():
        return {}
    return {geometry: file for geometry, file in con.execute("SELECT geometry_id, file FROM boards")}


def id_of(file: str) -> str:
    return json.loads(file)["id"]


def design(file: str) -> dict:
    """The letters of a board in the form of eval/layout-geometry.json, and the `file` itself, from which the app knows the rest.
    `apart` is how far the letter keys beside each other are apart, in the middle one of all cases; on layouts with rows that
    is one unit."""
    keys = [(key["letters"], (key["x"] * WIDTH, key["y"] * KEY_HEIGHT)) for key in json.loads(file)["keys"] if "letters" in key]
    nearest = [min(math.dist(at, other) for _, other in keys if other != at) for _, at in keys if len(keys) > 1]
    return {
        "file": file,
        "keys": {ch: list(at) for letters, at in keys for ch in letters},
        "mergedGroups": {ch: letters for letters, _ in keys for ch in letters if len(letters) > 1},
        "apart": statistics.median(nearest or [1.0]),
    }
