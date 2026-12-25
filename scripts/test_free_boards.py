#!/usr/bin/env python3
"""Tests for scripts/free_boards.py and scripts/send-board.sh, and for what the replays make of typing on boards without rows."""

import base64
import contextlib
import datetime
import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))
from test_replay_space import HOUR, RecordingTest, board_file, free_boards, recorded, replay  # noqa: E402


class TheKeysOfAFileTest(unittest.TestCase):
    def test_the_letters_of_a_board_are_where_the_file_has_them(self):
        design = free_boards.design(board_file("voronoi_12"))
        self.assertEqual("abcdefghijklmnopqrstuvwxyz", "".join(sorted(design["keys"])))
        # 91.5% of the width, 2.373 key heights down.
        self.assertEqual([9.15, 2.96625], [round(at, 6) for at in design["keys"]["e"]])
        self.assertEqual(design["keys"]["a"], design["keys"]["x"])
        self.assertEqual({"a": "afx", "f": "afx", "x": "afx"}, {ch: design["mergedGroups"][ch] for ch in "afx"})
        self.assertNotIn("e", design["mergedGroups"])

    def test_a_neighbouring_key_is_told_from_one_farther_away(self):
        """The few keys of such a board are farther apart than on layouts with rows, also those beside each other."""
        board = recorded.Board("ten keys anywhere", free_boards.design(board_file("voronoi_10_a")))
        (ex, ey), (rx, ry) = board.center["e"], board.center["r"]
        self.assertAlmostEqual(1.91, ((ex - rx) ** 2 + (ey - ry) ** 2) ** 0.5, delta=0.01)
        self.assertEqual([0.0, 0.5, 1.0], [board.swap(*pair) for pair in ("ec", "er", "es")])
        self.assertTrue(board.related("cat", "rat"))
        self.assertFalse(board.related("ea", "sa"))
        one_key = board_file("voronoi_8", keys=[{"x": 0.5, "y": 1.0, "letters": "abcdefghijklmnopqrstuvwxyz"}])
        self.assertEqual(0.0, recorded.Board("one key", free_boards.design(one_key)).swap("a", "z"))

    def test_a_database_from_before_version_12_has_no_such_boards(self):
        with contextlib.closing(sqlite3.connect(":memory:")) as con:
            self.assertEqual({}, free_boards.files(con))


class TypedOnABoardWithoutRowsTest(RecordingTest):
    def test_the_words_and_their_places_come_back_from_the_recording(self):
        file = board_file("voronoi_12")
        self.phone.has_board("b1:1", file).open(layout="voronoi_12").type("teh ").corrects("teh", "the").type("cat ", off=(0.3, -0.1))
        self.phone.open().type("cat ")
        cases = self.rebuild()
        self.assertEqual([("teh", "the"), ("cat", "cat"), ("cat", "cat")], [(c.typed, c.meant) for c in cases])
        free, _, rows = [c.word.board for c in cases]
        self.assertEqual(("voronoi_12", "other merged", "qwerty_classic"), (free.name, free.family, rows.name))
        self.assertEqual({"voronoi_12": 10.0, "qwerty_classic": 10.0}, {b.name: round(w, 6) for b, w in self.boards.width.items()})
        press = cases[1].presses[0]
        self.assertEqual((free.center["c"][0] + 0.3, free.center["c"][1] - 0.1), (press.x, press.y))
        # The app gets the file, and nothing that was made of it here.
        self.assertEqual({"file": file}, self.boards.to_kotlin(free))

    def test_other_keys_under_the_same_id_are_another_board(self):
        """What is pressed on the one says nothing about the other, and the keyboard reads its records again at once."""
        first = board_file("voronoi_12")
        moved = board_file("voronoi_12", keys=[{**key, "x": round(key["x"] * 0.99, 4)} for key in json.loads(first)["keys"]])
        self.phone.has_board("b1:1", first).open(layout="voronoi_12").type("the cat ")
        self.phone.has_board("b1:2", moved).open(layout="voronoi_12").type("the dog ")
        self.phone.has_board("b1:1", first).open(at=self.phone.now + HOUR, layout="voronoi_12").type("the hen ")
        boards = [case.word.board for case in self.rebuild()]
        self.assertEqual([first] * 2 + [moved] * 2 + [first] * 2, [board.design["file"] for board in boards])
        self.assertIs(boards[0], boards[4])
        presses = replay.presses_of(self.recording, self.typist, self.boards)[False]
        self.assertEqual({first: 12, moved: 6}, {board.design["file"]: len(found) for (board, _), found in presses.letters.items()})
        self.assertEqual([s["started_at_ms"] for s in self.recording.sessions], list(replay.read_times(self.recording).values()))

    def test_the_same_keys_under_another_id_are_the_same_board(self):
        """The recording has the file as it was when these keys were first typed on."""
        self.phone.has_board("b1:1", board_file("voronoi_12")).open(layout="voronoi_12").type("the ")
        self.phone.has_board("b1:1", board_file("voronoi_12", id="my_twelve")).open(layout="my_twelve").type("cat ")
        first, second = [case.word.board for case in self.rebuild()]
        self.assertIs(first, second)

    def test_a_session_without_a_press_on_its_letters_is_left_out(self):
        self.phone.has_board("b1:1", board_file("voronoi_12")).open(layout="voronoi_12").type("the ")
        self.phone.has_board("b1:1", board_file("voronoi_12", id="my_twelve")).open(layout="my_twelve").type("cat ")
        for layout in ("voronoi_12", "my_twelve"):
            self.phone.open(layout=layout).type("7", event_type="symbol", geometry_id=None)
        self.assertEqual(["the", "cat"], [case.typed for case in self.rebuild()])
        self.assertEqual({"no press says which keys its board had": 2}, self.recording.left_out)

    def test_a_layout_that_nothing_is_known_of_stops_the_replay(self):
        self.phone.has_board("b1:1", board_file("voronoi_12")).open(layout="voronoi_12").type("the ")
        self.phone.con.execute("DELETE FROM boards")
        with self.assertRaises(KeyError):
            self.rebuild()


class TheKotlinHalfTest(RecordingTest):
    """SpaceReplayTest.kt answers app/src/test/resources/free-board-replay.jsonl in every build and says what Space must write
    on a board without rows. This is where the file comes from: a made-up phone, as replay-space.py puts its words to the app."""

    FILE = SCRIPT_DIR.parent / "app/src/test/resources/free-board-replay.jsonl"

    def a_made_up_day(self):
        phone = self.phone.has_board("b1:1", board_file("voronoi_12"))
        # In UTC, so that the file is the same everywhere.
        phone.now = int(datetime.datetime(2026, 12, 20, 9, tzinfo=datetime.timezone.utc).timestamp() * 1000)
        # A tap types the first letter of its key: "h" for "d" too, and "i" for "g".
        phone.open(layout="voronoi_12").type("the hoi saw the ilass ")
        # A "t" that can have been meant for Space, just below its border, and one at the lower edge of the board.
        for down in (-0.3, 0.6):
            phone.open(layout="voronoi_12").type("in").type("t", off=(0.0, down)).type("the ")
        asked = self.replayed()
        for case in self.cases:
            asked.ask(case, case.word, meant=case.meant)
        asked.write(self.folder / "questions.jsonl", candidates=True)
        return (self.folder / "questions.jsonl").read_text(encoding="utf-8")

    def test_the_kotlin_half_is_asked_what_the_script_asks(self):
        questions = self.a_made_up_day()
        if os.environ.get("MCPHEE_UPDATE_SPACE_REPLAY") == "true":
            self.FILE.write_text(questions, encoding="utf-8")
        self.assertTrue(self.FILE.read_text(encoding="utf-8") == questions,
                        "replay-space.py asks the app something else now. MCPHEE_UPDATE_SPACE_REPLAY=true writes the file anew; "
                        "then see what SpaceReplayTest.kt says to it.")


class SendBoardTest(unittest.TestCase):
    """No device takes part: a stand-in for adb writes down what the phone would have been told."""

    ADB = f"""#!{sys.executable}
import os, sys
if sys.argv[1:] == ["devices", "-l"]:
    print("List of devices attached", "MADEUPNUMBER1 device usb:3-2 product:p model:m device:d transport_id:4", sep="\\n")
else:
    open(os.environ["ADB_LOG"], "a").write("\\n".join(sys.argv[1:]))
    print(os.environ["PHONE_SAYS"])
    sys.exit(int(os.environ["ENDS_WITH"]))
"""

    def send(self, *arguments, says="Starting: Intent\nStatus: ok\nComplete", ends_with=0):
        """What became of the script, and what the phone was told."""
        with tempfile.TemporaryDirectory() as folder:
            adb, log = Path(folder, "platform-tools/adb"), Path(folder, "adb.log")
            adb.parent.mkdir()
            adb.write_text(self.ADB, encoding="utf-8")
            adb.chmod(0o755)
            log.touch()
            done = subprocess.run(["bash", str(SCRIPT_DIR / "send-board.sh"), *map(str, arguments)], capture_output=True, text=True, env={
                **os.environ, "ANDROID_HOME": folder, "ADB_LOG": str(log), "PHONE_SAYS": says, "ENDS_WITH": str(ends_with)})
            return done, log.read_text(encoding="utf-8")

    def test_the_link_holds_the_file(self):
        with tempfile.NamedTemporaryFile() as file:
            # With "?" and "~" in it, whose base64 has "+" and "/".
            for board in (board_file("voronoi_8"), board_file("voronoi_12", name="Zwölf ~~~???>>>")):
                Path(file.name).write_text(board, encoding="utf-8")
                done, told = self.send(file.name)
                self.assertEqual((0, ""), (done.returncode, done.stderr))
                link = r"shell\nam start -W -a android\.intent\.action\.VIEW -d 'mcphee-keyboard://board#([\w-]+)' com\.fuseki\.mcpheekeyboard"
                self.assertRegex(told, f"^{link}$")
                sent = told.partition("#")[2].partition("'")[0]
                self.assertEqual(board, base64.urlsafe_b64decode(sent + "=" * (-len(sent) % 4)).decode("utf-8"))

    def test_it_says_when_nothing_opened(self):
        for ends_with in (0, 1):
            done, _ = self.send(SCRIPT_DIR / "send-board.sh", says="Error: unable to resolve Intent", ends_with=ends_with)
            self.assertEqual((1, ""), (done.returncode, done.stdout))
            self.assertIn("unable to resolve Intent", done.stderr)

    def test_without_a_file_the_phone_is_told_nothing(self):
        for arguments in ((), ("no such file",), (SCRIPT_DIR / "send-board.sh", "another")):
            done, told = self.send(*arguments)
            self.assertEqual((2, ""), (done.returncode, told))
            self.assertIn("Usage", done.stderr)


if __name__ == "__main__":
    unittest.main()
