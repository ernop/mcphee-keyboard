#!/usr/bin/env python3
"""Prints the name adb has for the phone: the one all adb commands of a script go to.

adb takes a phone that is on the cable and on Wi-Fi for two devices, and a command that names neither fails with "more
than one device/emulator". So each script asks here once, at its start: the Python scripts call `which_phone` and give
the answer to `adb -s`, the shell scripts call `use_phone` in toolchain-env.sh, which exports adb's own ANDROID_SERIAL.

A phone the user names, with a script's --device or with ANDROID_SERIAL, is taken as it is. Otherwise it is the phone
on the cable, else the only one there is. The serial number in their names shows that two connections are one phone:
one that has not allowed this PC on the cable is reached by its Wi-Fi. Another phone or an emulator never stands in for
the one on the cable.
"""

import os
import re
import subprocess
import sys
from typing import NamedTuple, Optional

# A line of `adb devices -l`: name, state, and what else adb knows, the id last. By cable the name is the phone's serial
# number; by Wi-Fi it holds that number and can hold a space.
CONNECTION = re.compile(r"(adb-(.+)-\w+(?: \(\d+\))?\._adb-tls-connect\._tcp|\S+) +(.+?)( usb:\S+)?(?: \w+:.*)? "
                        r"transport_id:(\d+)")


class NoPhone(Exception):
    """Why adb has no phone for the script."""


class Connection(NamedTuple):
    """One line of adb's list. The best of a phone's connections is the greatest."""
    ready: bool
    by_cable: bool  # not known on Windows, where adb does not say it
    id: int  # adb counts on: of two by Wi-Fi, the older one can be dead already
    phone: str
    name: str
    state: str

    def __str__(self) -> str:
        return f"{self.name}{' on the cable' if self.by_cable else ''}{'' if self.ready else f' ({self.state})'}"

    def problem(self) -> str:
        if self.state == "unauthorized":
            return "has not allowed USB debugging from this PC"
        return f"is not ready ({self.state})"


def connected_phone() -> str:
    listed = subprocess.run(["adb", "devices", "-l"], stdout=subprocess.PIPE, text=True, check=True).stdout
    connections = [Connection(line[3] == "device", bool(line[4]), int(line[5]), line[2] or line[1], line[1], line[3])
                   for line in map(CONNECTION.match, listed.splitlines()) if line]
    by_cable = [each for each in connections if each.by_cable]
    phones = {each.phone for each in by_cable or connections}
    if not phones:
        raise NoPhone("No Android device connected over ADB.")
    if len(phones) > 1:
        raise NoPhone(f"More than one phone or emulator is connected: {', '.join(map(str, connections))}. "
                      "ANDROID_SERIAL=<name> before the command chooses one.")
    best = max(each for each in connections if each.phone in phones)
    if not best.ready:
        raise NoPhone(f"The phone{' on the cable' if best.by_cable else ''} {best.problem()}.")
    if by_cable and not best.by_cable:
        print(f"The phone {by_cable[0].problem()} on the cable; its Wi-Fi is used.", file=sys.stderr)
    return best.name


def which_phone(named: Optional[str] = None) -> str:
    """The name for `adb -s`. Raises NoPhone when adb cannot use that phone."""
    named = named or os.environ.get("ANDROID_SERIAL")
    if not named:
        return connected_phone()
    asked = subprocess.run(["adb", "-s", named, "get-state"], stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
                           text=True)
    if asked.returncode:
        reason = asked.stderr.partition("\n")[0]
        raise NoPhone(f"adb cannot use {named} ({reason})")
    return named


if __name__ == "__main__":
    try:
        print(which_phone(*sys.argv[1:]), end="")  # no line end, which Git Bash would keep half of on Windows
    except NoPhone as e:
        sys.exit(f"ERROR: {e}")
