#!/usr/bin/env python3
"""Tests for the phone that the scripts' adb commands go to: scripts/which_phone.py, and use_phone in toolchain-env.sh.

No device takes part: a stand-in for adb has made-up ones. Like adb it fails when a command names none of several."""

import os
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent

# Lines of `adb devices -l`. One phone, on the cable and by Wi-Fi: CABLE and WIFI. NOT_ALLOWED: it has not allowed this
# PC on the cable. WIFI_AGAIN: it is back, and adb still lists the connection from before.
CABLE = "MADEUPNUMBER1          device usb:3-2 product:p model:m device:d transport_id:4"
NOT_ALLOWED = "MADEUPNUMBER1          unauthorized usb:3-2 transport_id:4"
WIFI = "adb-MADEUPNUMBER1-AbCdEf._adb-tls-connect._tcp device product:p model:m device:d transport_id:5"
WIFI_AGAIN = "adb-MADEUPNUMBER1-AbCdEf (2)._adb-tls-connect._tcp device product:p model:m device:d transport_id:12"
OTHER_CABLE = "MADEUPNUMBER2          device usb:3-4 product:p model:m device:d transport_id:6"
EMULATOR = "emulator-5554          device product:p model:m device:d transport_id:7"
WIFI_NAME, WIFI_AGAIN_NAME = (line.partition(" device ")[0] for line in (WIFI, WIFI_AGAIN))

# Logs the device each command goes to, and answers what the scripts wait for.
STAND_IN_ADB = f'''#!{sys.executable}
import os, re, subprocess, sys
args = sys.argv[1:]
listed = os.environ["ADB_LISTS"].splitlines()
if args == ["devices", "-l"]:
    print("List of devices attached", *listed, "", sep="\\n")
    sys.exit()
state_of = dict(re.match(r"(.+?) +(device|unauthorized|offline) ", line).groups() for line in listed)
name = os.environ.get("ANDROID_SERIAL")
if args[0] == "-s":
    name, args = args[1], args[2:]
elif not name:
    if len(state_of) != 1:
        sys.exit("error: more than one device/emulator" if state_of else "error: no devices/emulators found")
    [name] = state_of
if state_of.get(name) != "device":
    sys.exit(f"error: device {{state_of[name]}}." if name in state_of else f"error: device '{{name}}' not found")
with open(os.environ["ADB_LOG"], "a") as log:
    print(name, file=log)
command = " ".join(args)
if "tar cf -" in command:
    sys.stdout.buffer.write(open(os.environ["ARCHIVE"], "rb").read())
elif "am instrument" in command:
    print(os.environ.get("TEST_SAYS", "OK (1 test)"))
elif "tar -cf - -C files/layout_screenshots" in command:
    sys.stdout.buffer.write(open(os.environ["PICTURES"], "rb").read())
elif "ime list" in command:
    print("com.fuseki.mcpheekeyboard/.KeyboardService")
elif "content call" in command:
    print("Result: Bundle[{{ok=true}}]")
elif "settings.json" in command:
    # The phone's own shell, in the app's folder. ARRIVES: how many bytes of the file come through.
    sent = sys.stdin.buffer.read()
    done = subprocess.run(["sh", "-c", command.removeprefix("shell run-as com.fuseki.mcpheekeyboard ")],
                          input=sent[:int(os.environ.get("ARRIVES", len(sent)))], cwd=os.environ["APP_FOLDER"])
    sys.exit(done.returncode)
'''


class StandInAdb(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.tools = self.root / "sdk/platform-tools"
        self.program(self.tools / "adb", STAND_IN_ADB)
        self.log = self.root / "adb.log"

    def program(self, path, text):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
        path.chmod(0o755)

    def run_with(self, connections, command, **more):
        """Runs a command with these connections. Gives what became of it, and the devices its adb commands went to."""
        self.log.write_text("")
        env = {name: value for name, value in os.environ.items() if name != "ANDROID_SERIAL"}
        done = subprocess.run(command, capture_output=True, text=True, env={
            **env, "PATH": f"{self.tools}{os.pathsep}{env['PATH']}", "ANDROID_HOME": str(self.root / "sdk"),
            "ADB_LISTS": "\n".join(connections), "ADB_LOG": str(self.log), **more})
        return done, self.log.read_text().splitlines()


class WhichPhoneTest(StandInAdb):
    def which(self, *connections, named="", **more):
        done, _ = self.run_with(connections, [sys.executable, str(SCRIPT_DIR / "which_phone.py"), named], **more)
        return done

    def assert_found(self, name, *connections, says="", **more):
        done = self.which(*connections, **more)
        self.assertEqual((0, name, says), (done.returncode, done.stdout, done.stderr.strip()))

    def assert_refused(self, says, *connections, **more):
        done = self.which(*connections, **more)
        self.assertEqual((1, "", f"ERROR: {says}"), (done.returncode, done.stdout, done.stderr.strip()))

    def test_the_phone_on_the_cable_else_the_only_one(self):
        self.assert_found("MADEUPNUMBER1", CABLE)
        self.assert_found(WIFI_NAME, WIFI)
        self.assert_found("emulator-5554", EMULATOR)
        self.assert_found("MADEUPNUMBER1", CABLE, WIFI)
        self.assert_found("MADEUPNUMBER1", CABLE, EMULATOR)
        self.assert_found(WIFI_AGAIN_NAME, WIFI_AGAIN, WIFI)

    def test_a_phone_that_has_allowed_this_pc_by_wifi_only(self):
        self.assert_found(WIFI_NAME, NOT_ALLOWED, WIFI,
                          says="The phone has not allowed USB debugging from this PC on the cable; its Wi-Fi is used.")

    def test_without_one_phone_it_says_what_is_there(self):
        self.assert_refused("No Android device connected over ADB.")
        not_allowed = "The phone on the cable has not allowed USB debugging from this PC."
        self.assert_refused(not_allowed, NOT_ALLOWED)
        # Neither is the phone on the cable.
        self.assert_refused(not_allowed, NOT_ALLOWED, EMULATOR)
        self.assert_refused(not_allowed, NOT_ALLOWED.replace("R1", "R2"), WIFI)
        self.assert_refused("The phone is not ready (offline).", WIFI.replace(" device ", " offline "))
        self.assert_refused("More than one phone or emulator is connected: MADEUPNUMBER1 on the cable, MADEUPNUMBER2 "
                            "on the cable. ANDROID_SERIAL=<name> before the command chooses one.", CABLE, OTHER_CABLE)
        self.assert_refused(f"More than one phone or emulator is connected: {WIFI_NAME}, emulator-5554. "
                            "ANDROID_SERIAL=<name> before the command chooses one.", WIFI, EMULATOR)

    def test_a_named_phone_is_taken(self):
        self.assert_found("emulator-5554", CABLE, EMULATOR, named="emulator-5554")
        self.assert_found("emulator-5554", CABLE, EMULATOR, ANDROID_SERIAL="emulator-5554")
        self.assert_found("MADEUPNUMBER2", CABLE, OTHER_CABLE, EMULATOR, named="MADEUPNUMBER2",
                          ANDROID_SERIAL="emulator-5554")
        self.assert_refused("adb cannot use MADEUPNUMBER9 (error: device 'MADEUPNUMBER9' not found)", CABLE,
                            named="MADEUPNUMBER9")


class ScriptsTest(StandInAdb):
    """Each script but the pull (test_publish_snapshot.py). The shell scripts run in a copy of the folders they use."""

    SCRIPTS = [  # name, options, how it ends
        ("deploy.sh", ["--skip-build", "--full"], "Deploy complete."),
        ("pull-writing-archive.sh", [], "Pulled 1 archived writings"),
        ("capture-layout-screenshots.sh", [], "main app and user data untouched"),
        ("logcat-filter.sh", [], "Streaming"),
        ("push-llm-settings.sh", [], "Pushed settings.json"),
        ("backfill-personal-dict.py", ["--save-word", "Zorvexa"], "ok=true"),
    ]

    def setUp(self):
        super().setUp()
        for path in (*SCRIPT_DIR.glob("*.sh"), SCRIPT_DIR / "which_phone.py"):
            self.program(self.root / "scripts" / path.name, path.read_text(encoding="utf-8"))
        self.program(self.root / "jdk/bin/java", "#!/bin/sh\necho 'openjdk version \"21.0.1\"' >&2\n")
        self.program(self.root / "gradlew", "#!/bin/sh\n")
        (self.root / "settings.json").write_text('{"endpointUrl": "http://made-up.test", "model": "m"}')
        self.app_folder = self.root / "app"
        self.app_folder.mkdir()
        db = self.root / "mcphee_writing_archive.db"
        con = sqlite3.connect(db)
        con.execute("CREATE TABLE writing_entries (id, created_at_ms, updated_at_ms, source, app_package, title, body, "
                    "word_count, is_pinned)")
        con.execute("INSERT INTO writing_entries VALUES (1, 1, 1, 'made up', '', 'Title', 'Body', 1, 0)")
        con.commit()
        con.close()
        self.pack("archive.tar", db)
        pictures = [self.root / name for name in ("a_board.png", "another_board.png")]
        for picture in pictures:
            picture.write_text(picture.stem)
        self.pack("pictures.tar", *pictures)

    def pack(self, name, *files):
        with tarfile.open(self.root / name, mode="w") as tar:
            for file in files:
                tar.add(file, arcname=file.name)

    def run_script(self, connections, name, options, **more):
        program = ["bash", str(self.root / "scripts" / name)]
        if name.endswith(".py"):
            program = [sys.executable, str(SCRIPT_DIR / name)]
        return self.run_with(connections, [*program, *options], JAVA_HOME=str(self.root / "jdk"),
                             ARCHIVE=str(self.root / "archive.tar"), PICTURES=str(self.root / "pictures.tar"),
                             APP_FOLDER=str(self.app_folder), **more)

    def test_every_command_goes_to_the_one_phone(self):
        for connections, phone in (((CABLE, WIFI), "MADEUPNUMBER1"), ((NOT_ALLOWED, WIFI), WIFI_NAME)):
            for name, options, end in self.SCRIPTS:
                with self.subTest(script=name, connections=connections):
                    done, went_to = self.run_script(connections, name, options)
                    self.assertEqual(0, done.returncode, done.stderr)
                    self.assertIn(end, done.stdout)
                    self.assertEqual({phone}, set(went_to))

    def test_without_one_phone_no_command_goes_out(self):
        for connections, says in (((), "ERROR: No Android device connected over ADB."),
                                  ((CABLE, OTHER_CABLE), "ERROR: More than one phone or emulator is connected")):
            for name, options, _ in self.SCRIPTS:
                with self.subTest(script=name, connections=connections):
                    done, went_to = self.run_script(connections, name, options)
                    self.assertEqual((1, []), (done.returncode, went_to))
                    self.assertIn(says, done.stderr)

    def test_the_device_option_wins(self):
        for name, options in (("deploy.sh", ["--skip-build", "--full"]),
                              ("backfill-personal-dict.py", ["--save-word", "Zorvexa"])):
            with self.subTest(script=name):
                done, went_to = self.run_script((CABLE, WIFI, EMULATOR), name, [*options, "--device", "emulator-5554"])
                self.assertEqual((0, {"emulator-5554"}), (done.returncode, set(went_to)), done.stderr)

    def test_the_pictures_are_copied_only_when_the_test_that_makes_them_went_well(self):
        folder = self.root / "eval/screenshots"
        for says in ("FAILURES!!!\nTests run: 1,  Failures: 1", "INSTRUMENTATION_FAILED: made up", ""):
            with self.subTest(says=says):
                done, _ = self.run_script((CABLE,), "capture-layout-screenshots.sh", [], TEST_SAYS=says)
                self.assertEqual(1, done.returncode)
                self.assertIn("ERROR: the test that renders the pictures failed; none was copied", done.stderr)
                self.assertEqual([], list(folder.iterdir()))
        done, _ = self.run_script((CABLE,), "capture-layout-screenshots.sh", [])
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual({"a_board.png": "a_board", "another_board.png": "another_board"},
                         {picture.name: picture.read_text() for picture in folder.iterdir()})

    def test_the_settings_replace_the_old_ones_only_when_they_arrive_whole(self):
        sent = (self.root / "settings.json").read_bytes()
        kept = self.app_folder / "files/settings.json"

        # An app that was never opened: it has no folder files yet.
        done, _ = self.run_script((CABLE,), "push-llm-settings.sh", [])
        self.assertEqual((0, sent), (done.returncode, kept.read_bytes()), done.stderr)
        self.assertEqual(0o600, kept.stat().st_mode & 0o777)

        kept.write_text("the old settings")
        for arrives in (0, len(sent) - 1):
            with self.subTest(arrives=arrives):
                done, _ = self.run_script((CABLE,), "push-llm-settings.sh", [], ARRIVES=str(arrives))
                self.assertEqual(1, done.returncode)
                self.assertNotIn("Pushed", done.stdout)
                self.assertIn("ERROR: settings.json did not arrive whole.", done.stderr)
                self.assertEqual("the old settings", kept.read_text())

        done, _ = self.run_script((CABLE,), "push-llm-settings.sh", [])
        self.assertEqual((0, sent), (done.returncode, kept.read_bytes()), done.stderr)
        self.assertEqual([kept], list(kept.parent.iterdir()))


if __name__ == "__main__":
    unittest.main()
