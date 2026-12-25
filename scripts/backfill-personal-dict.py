#!/usr/bin/env python3
"""Backfill McPhee Keyboard's on-device personal dictionary and contact names from local typing corpora.

Reads the phone telemetry SQLite and optionally sent Gmail via the `gmail` CLI (and, from PC
telemetry, only words erased and retyped), accounts for the keyboard vocabulary, scores independent
evidence of usage,
applies private overrides, writes a private audit report under ~/.local/state/mcphee-personal-backfill/ (0600),
and with --apply imports accepted entries into the connected Android device via
PersonalKnowledgeSyncProvider (`adb shell content call`).
"""

from __future__ import annotations

import argparse
import base64
import collections
import email.utils
import json
import hashlib
import os
import re
import secrets
import shlex
import sqlite3
import stat
import subprocess
import sys
import time
import unicodedata
from pathlib import Path
from typing import Counter, Dict, FrozenSet, Iterable, List, NamedTuple, Optional, Set, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
import word_evidence  # noqa: E402
from which_phone import NoPhone, which_phone  # noqa: E402

REPO_ROOT = Path(__file__).resolve().parent.parent
ASSETS_DIR = REPO_ROOT / "app" / "src" / "main" / "assets"
DEFAULT_PC_DB = Path.home() / ".local" / "share" / "mcphee-pc-telemetry" / "pc_telemetry.db"
DEFAULT_PHONE_DB = REPO_ROOT / "eval" / "data" / "latest.db"
DEFAULT_OUT_DIR = Path.home() / ".local" / "state" / "mcphee-personal-backfill"
DEVICE: Optional[str] = None  # adb's name for the phone, once main has asked for it
SYNC_URI = "content://com.fuseki.mcpheekeyboard.personal_sync"
GMAIL_SENT_QUERY = "in:sent"

# The phone's words (`PersonalTypingModel.extractCleanTokensWithSurface`): runs of these characters
# outside the spec's non-prose spans (links, addresses, code), trimmed of apostrophes and hyphens,
# holding a letter.
TOKEN_RUN_RE = re.compile(r"[A-Za-z0-9'\u2019-]+")
# McPhee compiles the spec's patterns as JavaScript, `new RegExp(pattern, "gi")`. Engines differ on
# `\s` and on which letters ignoring case folds together, so the import and the phone spell both out
# (`js_pattern`, `McPheeSpec.jsPattern`) and ignore no case: `\s` is JavaScript's white space and line
# terminators, and an ASCII letter matches its two cases and nothing else, as JavaScript's "i" flag
# without "u" folds no other letter to one.
JS_WHITESPACE = r"\t\n\u000b\f\r \u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff"


def js_pattern(pattern: str) -> str:
    r"""A spec pattern as JavaScript matches it with the "gi" flags, spelled out for any engine. A
    construct whose meaning would need more than this (`\w`, `\d`, `\b`, `\p` and other letter escapes,
    a range from a letter to another character, a letter beyond ASCII, a named or flagged group)
    fails, so it is spelled out when the spec first uses it (`McPheeSpec.jsPattern`)."""
    def fail(what: str) -> None:
        raise ValueError(f"SPEC_PATTERN_NEEDS_SPELLING_OUT {what} in {pattern!r}")

    def letter(c: str) -> bool:
        return c.isascii() and c.isalpha()

    out, in_class, i, n = [], False, 0, len(pattern)
    while i < n:
        c = pattern[i]
        if c == "\\":
            if i + 1 == n:
                fail("a trailing backslash")
            e = pattern[i + 1]
            if e == "s":
                out.append(JS_WHITESPACE if in_class else f"[{JS_WHITESPACE}]")
            elif e == "v":  # one character in JavaScript, a class on the JVM
                out.append("\\u000b")
            elif e in "tnrf":
                out.append(c + e)
            elif e.isascii() and e.isalnum():
                fail("\\" + e)
            else:
                out.append(c + e)
            i += 2
            continue
        if not c.isascii() and c.isalpha():
            fail(repr(c))
        if in_class:
            ranged = i + 2 < n and pattern[i + 1] == "-" and pattern[i + 2] != "]"
            if c == "]":
                in_class = False
                out.append(c)
            elif ranged and (letter(c) or letter(pattern[i + 2])):
                hi = pattern[i + 2]
                if not (letter(c) and letter(hi) and c.islower() == hi.islower() and c <= hi):
                    fail(f"the range {c}-{hi}")
                out.append(f"{c}-{hi}{c.swapcase()}-{hi.swapcase()}")
                i += 3
                continue
            else:
                out.append(c + c.swapcase() if letter(c) else c)
        elif c == "[":
            in_class = True
            out.append(c)
        elif c == "(" and pattern.startswith("(?", i) and not pattern.startswith(("(?:", "(?=", "(?!"), i):
            fail("a named or flagged group")
        else:
            out.append(f"[{c}{c.swapcase()}]" if letter(c) else c)
        i += 1
    return "".join(out)


NON_PROSE_RE = re.compile("|".join(
    f"(?:{js_pattern(pattern)})" for pattern in json.loads(
        (REPO_ROOT / "app/src/main/assets/mcphee/spec/rules.json").read_text(encoding="utf-8"))["nonProseExclusions"]["core"]))
# A spelling the phone can save or count: letters and apostrophes.
PLAIN_WORD_RE = re.compile(r"[a-z']*[a-z][a-z']*")
CODE_CAMEL_RE = re.compile(r"^[a-z]+[A-Z][A-Za-z]+$")
# Where the keyboard (or the writer) capitalizes a word because a sentence starts there.
SENTENCE_ENDS = ".!?\n"
SENTENCE_SKIP = " \t\"'()[]\u201c\u201d\u2018\u2019"
# android.text.InputType bits that say what an editor capitalizes by itself.
TYPE_MASK_CLASS = 0x0000000F
TYPE_CLASS_TEXT = 0x00000001
TYPE_TEXT_FLAG_CAP_CHARACTERS = 0x00001000
TYPE_TEXT_FLAG_CAP_WORDS = 0x00002000
REPEATED_CHAR_RE = re.compile(r"(.)\1\1")

CONTACT_SPLIT_RE = re.compile(r"[\s,/()\[\]{}|;:+\"\\-]+")
CONTACT_NOISE_TOKENS = frozenset({
    "mr", "mrs", "ms", "miss", "dr", "prof", "rev", "jr", "sr", "ii", "iii", "iv",
    "phd", "md", "dds", "esq", "inc", "llc", "ltd", "corp", "co", "pllc",
    "the", "and", "for", "of", "in", "at", "on", "to", "by", "from", "with",
    "de", "la", "el", "del", "van", "von", "st", "san", "los", "las",
    "mom", "dad", "home", "work", "cell", "mobile", "office", "fax", "main",
    "other", "unknown", "spam", "scam", "voicemail", "emergency", "ice",
    "doctor", "dentist", "dental", "medical", "clinic", "hospital", "pharmacy",
    "hotel", "bank", "airport", "school", "church", "police", "service", "services",
    "support", "delivery", "customer", "pizza", "auto", "repair", "insurance",
    "realtor", "plumber", "electric", "store", "market", "shop", "cafe", "bar",
    "grill", "restaurant", "group", "team", "center", "centre", "club", "apt",
    "suite", "unit", "room", "floor", "new", "old", "my", "our", "your",
    "noreply", "donotreply", "notifications", "notification", "updates", "update",
    "newsletter", "info", "admin", "hello", "billing", "orders", "order",
    "receipt", "receipts", "account", "accounts", "security", "alert", "alerts",
    "mail", "email", "google", "gmail", "github", "calendar", "amazon", "apple",
    "paypal", "stripe", "bank", "care", "help", "desk", "sales", "marketing",
    "news", "press", "media", "jobs", "careers", "hr", "legal", "privacy",
})


def load_overrides(path: Path) -> Dict[str, Tuple[str, str]]:
    """Optional local decisions. Each spelling has exactly one disposition."""
    if not path.exists():
        return {}
    raw = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(raw, dict) or raw.keys() - {"custom_words", "contact_names", "exclude"}:
        raise ValueError("Expected custom_words, contact_names and/or exclude arrays in overrides.json")
    decisions = {}
    for group, words in raw.items():
        if not isinstance(words, list):
            raise ValueError(f"{group} must be an array")
        for index, word in enumerate(words):
            if not isinstance(word, str) or not re.fullmatch(r"[A-Za-z]+(?:'[A-Za-z]+)*", word):
                raise ValueError(f"Invalid single spelling at {group}[{index}]")
            if group == "contact_names" and len(word) < 2:
                raise ValueError(f"Contact name too short at index {index}")
            if word.lower() in decisions:
                raise ValueError(f"Duplicate override at {group}[{index}]")
            decisions[word.lower()] = group, word
    return decisions


def fold_ascii(raw: str) -> str:
    norm = unicodedata.normalize("NFKD", raw.replace("\u2019", "'"))
    return "".join(ch for ch in norm if unicodedata.category(ch) not in ("Mn", "Me", "Mc"))


def _compile_hunspell_cond(cond: str, is_prefix: bool) -> Optional[re.Pattern]:
    if not cond or cond == ".":
        return None
    if is_prefix:
        return re.compile("^" + cond)
    return re.compile(cond + "$")


def load_hunspell_lowercase_words(aff_path: Path, dic_path: Path) -> Tuple[Set[str], Set[str]]:
    """Expands Hunspell .aff/.dic into (lowercase_words, capitalized_lower_words)."""
    pfx_rules: Dict[str, Tuple[bool, List[Tuple[str, str, Optional[re.Pattern]]]]] = {}
    sfx_rules: Dict[str, Tuple[bool, List[Tuple[str, str, Optional[re.Pattern]]]]] = {}
    compound_only = ""

    with aff_path.open("r", encoding="utf-8") as f:
        for line in f:
            parts = line.strip().split()
            if not parts:
                continue
            cmd = parts[0]
            if cmd == "ONLYINCOMPOUND" and len(parts) >= 2:
                compound_only = parts[1]
            elif cmd in ("PFX", "SFX") and len(parts) >= 4:
                flag = parts[1]
                target = pfx_rules if cmd == "PFX" else sfx_rules
                if len(parts) == 4 and parts[2] in ("Y", "N") and parts[3].isdigit():
                    target[flag] = (parts[2] == "Y", [])
                elif flag in target and len(parts) >= 5:
                    strip = "" if parts[2] == "0" else parts[2]
                    add = "" if parts[3] == "0" else parts[3].split("/")[0]
                    cond = _compile_hunspell_cond(parts[4], cmd == "PFX")
                    target[flag][1].append((strip, add, cond))

    lower_words: Set[str] = set()
    cap_lower_words: Set[str] = set()

    def record(w: str) -> None:
        if not w:
            return
        if w[0].islower() and w.islower():
            lower_words.add(w)
        elif any("A" <= ch <= "Z" for ch in w):
            cap_lower_words.add(w.lower())

    with dic_path.open("r", encoding="utf-8") as f:
        first = True
        for line in f:
            s = line.strip()
            if not s:
                continue
            if first and s.isdigit():
                first = False
                continue
            first = False
            token = s.split()[0]
            if "/" in token:
                stem, flags = token.split("/", 1)
            else:
                stem, flags = token, ""
            if compound_only and compound_only in flags:
                continue
            record(stem)
            cross_pfx: List[str] = []
            for fl in flags:
                if fl in pfx_rules:
                    is_cross, rules = pfx_rules[fl]
                    for strip, add, cond in rules:
                        if strip and not stem.startswith(strip):
                            continue
                        if cond is not None and not cond.search(stem):
                            continue
                        derived = add + stem[len(strip):]
                        record(derived)
                        if is_cross:
                            cross_pfx.append(derived)
            for fl in flags:
                if fl in sfx_rules:
                    is_cross, rules = sfx_rules[fl]
                    for strip, add, cond in rules:
                        if strip and not stem.endswith(strip):
                            continue
                        if cond is not None and not cond.search(stem):
                            continue
                        derived = stem[:len(stem) - len(strip)] + add if strip else stem + add
                        record(derived)
                        if is_cross and cross_pfx:
                            for p in cross_pfx:
                                if strip and not p.endswith(strip):
                                    continue
                                if cond is not None and not cond.search(p):
                                    continue
                                record(p[:len(p) - len(strip)] + add if strip else p + add)
    return lower_words, cap_lower_words


def load_bundled_dictionaries(assets_dir: Path) -> Tuple[List[str], Set[str], Set[str], Set[str]]:
    """Returns (en30k_list, hunspell_lower, hunspell_cap_lower, common_names_lower)."""
    vendor_dir = assets_dir / "mcphee" / "vendor"
    en30k: List[str] = []
    with (vendor_dir / "wordfreq" / "en-30k.txt").open("r", encoding="utf-8") as f:
        for line in f:
            w = line.strip().lower()
            if w and not w.startswith("#"):
                en30k.append(w)

    aff = vendor_dir / "typo" / "en_US_2026.aff"
    dic = vendor_dir / "typo" / "en_US_2026.dic"
    hunspell_lower, hunspell_cap = load_hunspell_lowercase_words(aff, dic)

    names_lower: Set[str] = set()
    names_path = vendor_dir / "names" / "common-names-en.txt"
    with names_path.open("r", encoding="utf-8") as f:
        for line in f:
            s = line.strip()
            if s and not s.startswith("#"):
                names_lower.add(s.lower())
                names_lower.add(re.sub(r"[^a-z]", "", s.lower()))

    return en30k, hunspell_lower, hunspell_cap, names_lower


def extract_contact_tokens(raw_values: Iterable[str]) -> List[str]:
    """Mirrors ContactsNameImporter.extractNameTokens for Gmail headers and contact lists."""
    by_lower: Dict[str, str] = {}
    for raw in raw_values:
        if not raw or not raw.strip():
            continue
        folded = fold_ascii(raw)
        for part in CONTACT_SPLIT_RE.split(folded):
            if not part or "@" in part or any(ch.isdigit() for ch in part):
                continue
            cleaned = part.strip("'.-_")
            if len(cleaned) < 2 or len(cleaned) > 24:
                continue
            if not re.fullmatch(r"[A-Za-z]+(?:'[A-Za-z]+)?", cleaned):
                continue
            low = cleaned.lower()
            if low in CONTACT_NOISE_TOKENS:
                continue
            has_upper = any("A" <= c <= "Z" for c in cleaned)
            has_lower = any("a" <= c <= "z" for c in cleaned)
            if has_upper and has_lower:
                canon = cleaned[0].upper() + cleaned[1:]
            else:
                ap = low.find("'")
                if 1 <= ap <= 2 and ap + 1 < len(low):
                    canon = low[0].upper() + low[1:ap + 1] + low[ap + 1].upper() + low[ap + 2:]
                else:
                    canon = low[0].upper() + low[1:]
            prev = by_lower.get(low)
            has_internal_cap = any("A" <= c <= "Z" for c in canon[1:])
            prev_internal_cap = bool(prev and any("A" <= c <= "Z" for c in prev[1:]))
            if prev is None or (not prev_internal_cap and has_internal_cap):
                by_lower[low] = canon
    return sorted(by_lower.values(), key=str.lower)


def strip_quoted_email_lines(body: str) -> str:
    """Drops quoted replies (`> ...`, `On ... wrote:`) so we only mine text the user wrote."""
    out: List[str] = []
    for line in body.splitlines():
        s = line.strip()
        if s.startswith(">"):
            continue
        if re.match(r"^On .+ wrote:$", s):
            break
        if s.startswith("-----Original Message-----") or s.startswith("---------- Forwarded message"):
            break
        out.append(line)
    return "\n".join(out)


def starts_sentence(text: str, start: int) -> bool:
    """True when the text before `start` is empty or ends a sentence, past spaces, quotes and brackets."""
    i = start - 1
    while i >= 0 and text[i] in SENTENCE_SKIP:
        i -= 1
    return i < 0 or text[i] in SENTENCE_ENDS


def field_caps(input_type: Optional[int], auto_cap_enabled: Optional[int]) -> str:
    """What a phone session's field capitalized by itself, as PersonalTypingModel.FieldCaps.of decides."""
    if input_type is None:
        return "unknown"
    if auto_cap_enabled == 0:
        return "sentences"
    # The capitalization flags share bits with other classes' flags (a signed number).
    if input_type & TYPE_MASK_CLASS != TYPE_CLASS_TEXT:
        return "sentences"
    if input_type & TYPE_TEXT_FLAG_CAP_CHARACTERS:
        return "characters"
    if input_type & TYPE_TEXT_FLAG_CAP_WORDS:
        return "words"
    return "sentences"


def caps_union(a: str, b: str) -> str:
    """The rule whose automatic capitals are those of either rule (PersonalTypingModel.FieldCaps.union),
    for a message typed in sessions whose fields capitalized differently."""
    if a == b or b == "sentences":
        return a
    if a == "sentences":
        return b
    return "unknown"


def automatic_capitals(tok: str, sentence_start: bool, caps: str) -> bool:
    """True when the capitals of `tok` may be the ones its sentence or field put there; inner capitals never are."""
    if not any(c.isupper() for c in tok):
        return False
    first_only = tok[0].isupper() and not any(c.isupper() for c in tok[1:])
    all_caps = not any(c.islower() for c in tok)
    if first_only and sentence_start:
        return True
    return {"sentences": False, "words": first_only, "characters": all_caps,
            "unknown": first_only or all_caps}[caps]


def prose_tokens(text: str) -> List[Tuple[str, int]]:
    """The phone's words of `text`, each with where its run starts."""
    # Excluded spans keep their length, so sentence position is read from the original text.
    cleaned = NON_PROSE_RE.sub(lambda m: "\0" * len(m.group(0)), text)
    out = []
    for m in TOKEN_RUN_RE.finditer(cleaned):
        tok = m.group(0).replace("\u2019", "'").strip("'-")
        if any("a" <= c <= "z" for c in tok.lower()):
            out.append((tok, m.start()))
    return out


def tokenize_clean_prose(text: str, caps: str) -> Tuple[List[str], FrozenSet[int]]:
    """The prose tokens of `text`, and the indices of those whose capitals the sentence or field put there."""
    toks: List[str] = []
    automatic = set()
    for tok, start in prose_tokens(text):
        if automatic_capitals(tok, starts_sentence(text, start), caps):
            automatic.add(len(toks))
        toks.append(tok)
    return toks, frozenset(automatic)


class Doc(NamedTuple):
    """A text and its prose tokens. A phone text's token is None where the keyboard did not write it: it
    is not counted, and breaks the text there."""
    id: str
    tokens: List[Optional[str]]
    automatic: FrozenSet[int]  # the tokens whose capitals its sentences or field put there
    key_letters: FrozenSet[int] = frozenset()  # the tokens that may only name keys (`TappedLetters`)


class TappedLetters(NamedTuple):
    """The letters taps typed on a board, and those of them on keys that carry several letters. The
    phone's model uses the same rule (`PersonalTypingModel.TappedLetters`)."""
    typed: Set[str]
    on_merged_keys: Set[str]

    def may_be_only_keys(self, word: str) -> bool:
        """True when taps alone may have typed `word`: then it can be only the keys pressed, and no word."""
        letters = {c for c in word.lower() if "a" <= c <= "z"}
        return letters <= self.typed and bool(letters & self.on_merged_keys)


class TypedDoc(NamedTuple):
    """A phone text, and when its first session began and its last one ended."""
    start_ms: int
    end_ms: int
    doc: Doc


# Which text may vouch for a word or a count that goes to the phone. The phone never records a
# password, incognito or no-learning field, and sent mail went to another person. The computer's
# recorder logs every key, passwords included, and records nothing that tells a password prompt
# from prose, so its text vouches for nothing: only its erased-and-retyped words count, and only
# against the word erased (`word_evidence.load_hand_corrections`).

# Text typed from the first millisecond up to, not including, the second.
Window = Tuple[int, int]
ALL_TIME: Window = (0, 2**62)

# Corrections whose `after_word` is text the keyboard wrote into the field. A whole-field fix
# records only the start of the field, and an undo no text, so neither is one. The phone's model
# reads the same list (`PersonalTypingModel.WRITTEN_KINDS`).
WRITTEN_KINDS = ("auto_correct", "auto_correct_reverted", "tap_suggestion_accepted", "swipe_commit", "swipe_reverted",
                 "swipe_alt_accepted", "backward_fix_accepted", "backward_alt_accepted", "suggestion_reverted",
                 "next_word_accepted", "issue_chip_accepted", "panel_fix_accepted", "word_capitalized",
                 "capitalize_reverted", "cross_space_merge", "synonym_chosen", "synonym_ai_chosen", "voice_commit")

# Key events that type or erase one character before the caret, each with the editor's word before
# the caret as the keyboard last knew it (`active_word_before`); key events that change the field or
# move the caret without typing before it; and key events where the field may have changed without
# the keyboard. The phone's model reads the same lists (`PersonalTypingModel.PRESS_EVENTS`,
# `EDIT_EVENTS`, `DOUBT_EVENTS`).
PRESS_EVENTS = ("tap", "long_press", "boundary", "enter", "backspace")
EDIT_EVENTS = ("swipe", "nav", "trackpad", "forward_delete", "backspace_swipe", "image_paste", "image_paste_menu",
               "png_commit", "png_paste_menu", "clip_paste")
DOUBT_EVENTS = ("unexpected_selection", "selection_at_known_caret", "unsynced_selection", "own_move_selection",
                "input_restart")
# Letters and apostrophes make the word the editor shows as being typed; digits and hyphens stay in
# the token but end that word; any other character ends the token.
WORD_CHARS = frozenset("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ'\u2019")
TOKEN_CHARS = WORD_CHARS | frozenset("0123456789-")


def word_keys(fragment: Optional[str]) -> List[str]:
    return [tok.lower() for tok, _ in prose_tokens(fragment or "")]


class TypedTokens:
    """The tokens one session's presses typed that the editor never contradicted, counted into `out`.

    The presses' text is kept from the session's start or the last edit event. The editor's word
    recorded with a press proves nothing when empty. Otherwise it must be the word that text ended
    with at this press or, because the keyboard updates the word it knows only after scoring, at an
    earlier press of the same word, no earlier than the press the last recorded word matched: the
    word the keyboard knows only moves forward. If it is neither, but the text ends with it from
    inside letters the presses typed, something they did not type (an accepted suggestion, a
    correction) changed the text before it, and the letters before it are dropped. Any other word
    means the editor holds text the presses did not type, so the token being typed is not counted.
    Nor is one whose last recorded word was an earlier press's: a paste no key event shows can bring
    back an earlier word, and only a word that is the text now shows the token whole. Backspace erases
    a character of the token being typed; with none, it may undo a correction or a swipe, so the
    presses' text starts over.
    The phone's model uses the same rule (`PersonalTypingModel.TypedTokens`)."""

    def __init__(self, out: Counter[str]):
        self.out = out
        self.clear()

    def clear(self) -> None:
        self.text = ""          # what the presses typed
        self.ok: List[bool] = []  # per character: its token was never contradicted
        self.bad = False        # the token being typed was contradicted
        self.start = 0          # where `text` stood when the word being typed began
        self.since = [""]       # the part of `text` after `start` at each press since then
        self.seen = 0           # the first of `since` a recorded word may still be
        self.fresh: Optional[bool] = None  # the last recorded word was the text now (None: none recorded)

    def _token_start(self) -> int:
        i = len(self.text)
        while i and self.text[i - 1] in TOKEN_CHARS:
            i -= 1
        return i

    def _ends(self, part: str, word: str) -> Optional[bool]:
        """Whether the text before `start`, followed by `part`, ends with `word`: None if not, else
        whether `word` starts a word there (no letter or apostrophe before it)."""
        k = len(word) - len(part)
        if k <= 0:
            if not part.endswith(word):
                return None
            before = part[-len(word) - 1] if k < 0 else (self.text[self.start - 1] if self.start else None)
        else:
            if k > self.start or not word.endswith(part) or self.text[self.start - k:self.start] != word[:k]:
                return None
            before = self.text[self.start - k - 1] if self.start > k else None
        return before is None or before not in WORD_CHARS

    def _restart(self) -> None:
        self.start, self.since, self.seen = len(self.text), [""], 0

    def doubt(self) -> None:
        """The field may have changed without a press, so the token being typed, or the next one if
        none is, may hold text the presses did not type: it does not count. A later recorded word that
        fits does not show the token whole, since the change may have put the same letters there."""
        i = self._token_start()
        self.ok[i:] = [False] * (len(self.text) - i)
        self.bad = True

    def end_token(self) -> None:
        i = self._token_start()
        if i < len(self.text) and all(self.ok[i:]):
            if self.fresh is not False:
                self.out.update(word_keys(self.text[i:]))
        self.bad, self.fresh = False, None

    def press(self, event: str, label: Optional[str], word: Optional[str]) -> None:
        """One press of `PRESS_EVENTS`, with the editor's word before the caret as `key_events` records it."""
        if event not in PRESS_EVENTS:
            raise ValueError(f"NOT_A_PRESS {event}")
        if word:
            found = [self._ends(part, word) for part in self.since[self.seen:]]  # the last is the text now
            if True in found:
                self.seen += found.index(True)
                self.fresh = found[-1] is True
            elif found[-1] is False:
                p = len(self.text) - len(word)
                self.text, self.ok = self.text[p:], self.ok[p:]
                self._restart()
                self.fresh = True
            elif False in found:
                self.seen += found.index(False)
                self.fresh = False
            else:
                i = self._token_start()
                self.ok[i:] = [False] * (len(self.text) - i)
                self.bad = True
        if event == "backspace":
            if self._token_start() == len(self.text):
                self.clear()
                return
            self.text, self.ok = self.text[:-1], self.ok[:-1]
            if len(self.text) < self.start:
                self._restart()
            else:
                self.since.append(self.text[self.start:])
        elif event in ("tap", "long_press") and label is not None and len(label) == 1 and label in TOKEN_CHARS:
            continues = bool(self.text) and self.text[-1] in TOKEN_CHARS
            self.ok.append(not self.bad and (self.ok[-1] if continues else True))
            self.text += label
            self.since.append(self.text[self.start:])
        else:
            self.end_token()
            typed = "\n" if event == "enter" else label
            if typed is None:
                raise ValueError(f"KEY_EVENT_WITHOUT_LABEL {event}")
            self.text += typed
            self.ok += [True] * len(typed)
            self._restart()


def counted_text(row: sqlite3.Row) -> str:
    """What a row of `WRITTEN_KINDS` wrote, without the words of a dictation that the recognizer never finished: they
    may be misheard, and teach nothing. `words_in_doubt` has their places among what spaces separate, from schema v11 on."""
    in_doubt = json.loads(row["words_in_doubt"] or "[]") if "words_in_doubt" in row.keys() else []
    return " ".join(word for place, word in enumerate(row["after_word"].split()) if place not in in_doubt)


def written_words(con: sqlite3.Connection) -> Dict[int, Counter[str]]:
    """Per phone session, how many times the keyboard itself wrote each word: the tokens its presses
    typed (`TypedTokens`), and what corrections, swipes and dictation wrote (`counted_text`)."""
    out: Dict[int, Counter[str]] = collections.defaultdict(collections.Counter)
    typed: Dict[int, TypedTokens] = {}
    events = PRESS_EVENTS + EDIT_EVENTS + DOUBT_EVENTS
    marks = ",".join("?" * len(events))
    for sid, event, label, word in con.execute(
            "SELECT session_id, event_type, key_label, active_word_before FROM key_events "
            f"WHERE event_type IN ({marks}) ORDER BY session_id, id", events):
        tokens = typed.get(sid)
        if tokens is None:
            tokens = typed[sid] = TypedTokens(out[sid])
        if event in EDIT_EVENTS:
            tokens.end_token()
            tokens.clear()
        elif event in DOUBT_EVENTS:
            tokens.doubt()
        else:
            tokens.press(event, label, word)
    for tokens in typed.values():
        tokens.end_token()
    marks = ",".join("?" * len(WRITTEN_KINDS))
    writes = con.cursor()
    writes.row_factory = sqlite3.Row
    for row in writes.execute(
            "SELECT * FROM correction_events WHERE after_word IS NOT NULL "
            f"AND COALESCE(outcome, 'applied') = 'applied' AND kind IN ({marks})", WRITTEN_KINDS):
        out[row["session_id"]].update(word_keys(counted_text(row)))
    return out


def tapped_letters(con: sqlite3.Connection) -> Dict[Optional[str], TappedLetters]:
    """By recorded board (None before boards were recorded), the letters its taps typed
    (`TelemetryStore.tappedLettersByBoard`)."""
    out: Dict[Optional[str], TappedLetters] = {}
    for board, letter, merged in con.execute(
            "SELECT DISTINCT qwerty_design, lower(key_label), COALESCE(length(merged_chars), 0) > 1 "
            "FROM key_events WHERE event_type = 'tap' AND length(key_label) = 1"):
        letters = out.setdefault(board, TappedLetters(set(), set()))
        letters.typed.add(letter)
        if merged:
            letters.on_merged_keys.add(letter)
    return out


def keep_written(toks: List[str], sids: Iterable[int], remaining: Dict[int, Counter[str]]) -> List[Optional[str]]:
    """`toks` with None for each token the sessions' remaining written words do not cover. Each
    written word vouches for one use, in the first text that has it, taken from the earliest session."""
    order = sorted(sids)
    kept: List[Optional[str]] = []
    for tok in toks:
        low = tok.lower()
        sid = next((s for s in order if remaining[s][low] > 0), None)
        if sid is None:
            kept.append(None)
        else:
            remaining[sid][low] -= 1
            kept.append(tok)
    return kept


# Why phone text was left out: a whole text for the first four, single words of a text otherwise.
PHONE_LEFT_OUT = ("no_session", "practice_or_number_field", "spans_the_window", "nothing_the_keyboard_wrote",
                  "words_the_keyboard_did_not_write")


def mine_phone_telemetry(
    db_path: Path, window: Window = ALL_TIME,
) -> Tuple[List[TypedDoc], Dict[str, Dict[str, int]]]:
    """The latest revision of each message typed in another app within `window`, a legacy
    close/final mirror counted once, and how many texts and words were left out and why.

    The phone records a field's whole content, so only the words the keyboard wrote in a text's
    sessions count (`written_words`): not a reopened document's or a paste's. A message whose
    sessions began before the window and ended in it, or began in it and ended after, is left out."""
    con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    by_msg: Dict[str, Tuple[str, str]] = {}
    sessions: Dict[str, Set[Optional[int]]] = collections.defaultdict(set)
    last_draft: Dict[int, str] = {}
    boards: Dict[str, Set[Optional[str]]] = collections.defaultdict(set)
    try:
        organic = {sid for (sid,) in con.execute(
            f"SELECT id FROM typing_sessions s WHERE {word_evidence.organic_session('s')}")}
        span: Dict[int, Tuple[int, int]] = {}
        for sid, started, ended, last_commit in con.execute(
                "SELECT s.id, s.started_at_ms, s.ended_at_ms, max(d.ts_ms) FROM typing_sessions s "
                "LEFT JOIN draft_commits d ON d.session_id = s.id GROUP BY s.id"):
            span[sid] = (started, max(t for t in (started, ended, last_commit) if t is not None))
        written = written_words(con)
        tapped = tapped_letters(con)
        for sid, trigger, text, mid, is_final, row_id, input_type, auto_cap, board in con.execute("""
            SELECT d.session_id AS sid, d.trigger, d.text,
                   CASE WHEN d.trigger = 'session_close' THEN s.message_id ELSE d.message_id END,
                   0 AS is_final, d.id AS row_id, s.input_type, s.auto_cap_enabled, s.qwerty_design
            FROM draft_commits d LEFT JOIN typing_sessions s ON d.session_id = s.id
            WHERE length(d.text) > 0
            UNION ALL
            SELECT id, NULL, final_text, message_id, 1, id, input_type, auto_cap_enabled, qwerty_design
            FROM typing_sessions WHERE length(final_text) > 0
            ORDER BY sid, is_final, row_id
        """):
            text = text.strip()
            if not text:
                continue
            previous = last_draft.get(sid)
            if is_final or trigger == "session_close":
                if previous == text:
                    continue
                # Focus-time identity is only reliable until the first send or clear.
                if previous is not None:
                    mid = None
            key = f"msg:{mid}" if mid else (f"session:{sid}" if is_final else f"commit:{row_id}")
            caps = field_caps(input_type, auto_cap)
            if key in by_msg:
                caps = caps_union(by_msg[key][1], caps)
            by_msg[key] = (text, caps)
            boards[key].add(board)  # a message can go on in another session, on another board
            sessions[key].add(sid if sid in span else None)
            last_draft[sid] = text
    finally:
        con.close()
    docs: List[TypedDoc] = []
    left_out = {reason: {"texts": 0, "words": 0} for reason in PHONE_LEFT_OUT}
    lo, hi = window
    for key, (text, caps) in by_msg.items():
        sids = sessions[key]
        toks, automatic = tokenize_clean_prose(text, caps)
        if None in sids:
            reason = "no_session"
        else:
            start, end = min(span[s][0] for s in sids), max(span[s][1] for s in sids)
            if end < lo or start >= hi:
                continue
            if not sids <= organic:
                reason = "practice_or_number_field"
            elif start < lo or end >= hi:
                reason = "spans_the_window"
            else:
                kept = keep_written(toks, sids, written)
                dropped = kept.count(None)
                if dropped == len(toks):
                    reason = "nothing_the_keyboard_wrote"
                else:
                    if dropped:
                        left_out["words_the_keyboard_did_not_write"]["texts"] += 1
                        left_out["words_the_keyboard_did_not_write"]["words"] += dropped
                    on = [tapped[board] for board in boards[key] if board in tapped]
                    key_letters = frozenset(i for i, tok in enumerate(kept) if tok is not None
                                            and any(letters.may_be_only_keys(tok) for letters in on))
                    docs.append(TypedDoc(start, end, Doc(f"phone:{key}", kept, automatic, key_letters)))
                    continue
        if toks:
            left_out[reason]["texts"] += 1
            left_out[reason]["words"] += len(toks)
    return docs, left_out


def _decode_gmail_b64(data: str) -> str:
    if not data:
        return ""
    padded = data + "=" * ((4 - len(data) % 4) % 4)
    return base64.b64decode(padded.encode("ascii"), altchars=b"-_", validate=True).decode("utf-8")


def _extract_gmail_plain_body(payload: dict) -> str:
    mime = str(payload.get("mimeType") or "").lower()
    if mime == "text/plain":
        body_data = (payload.get("body") or {}).get("data")
        if isinstance(body_data, str) and body_data:
            return _decode_gmail_b64(body_data)
    parts = payload.get("parts")
    if isinstance(parts, list):
        chunks = []
        for part in parts:
            if isinstance(part, dict):
                txt = _extract_gmail_plain_body(part)
                if txt:
                    chunks.append(txt)
        if chunks:
            return "\n".join(chunks)
    return ""


def parse_gmail_messages(messages: List[dict]) -> Tuple[List[Doc], List[str]]:
    """Extracts user-authored sent-mail prose tokens and To/Cc recipient display names."""
    docs: List[Doc] = []
    raw_names: List[str] = []
    for idx, msg in enumerate(messages):
        if not isinstance(msg, dict):
            continue
        mid = str(msg.get("id") or idx)
        payload = msg.get("payload") if isinstance(msg.get("payload"), dict) else {}
        headers_list = payload.get("headers") if isinstance(payload.get("headers"), list) else []
        header_map: Dict[str, List[str]] = collections.defaultdict(list)
        for h in headers_list:
            if isinstance(h, dict) and isinstance(h.get("name"), str) and isinstance(h.get("value"), str):
                header_map[h["name"].lower()].append(h["value"])
        # Skip automated cron/script alert emails sent through the user's account
        subj = " ".join(header_map.get("subject", [])) or str(msg.get("subject") or "")
        if re.search(r"\[(cron|alert|backup|overseer|digest)\]|automated", subj, re.IGNORECASE):
            continue
        for hk in ("to", "cc"):
            for hv in header_map.get(hk, []):
                for display_name, _addr in email.utils.getaddresses([hv]):
                    if display_name.strip():
                        raw_names.append(display_name.strip())
        body = _extract_gmail_plain_body(payload) or str(msg.get("body") or msg.get("snippet") or "")
        own_text = subj + "\n" + strip_quoted_email_lines(body)
        toks, automatic = tokenize_clean_prose(own_text, "sentences")
        if toks:
            docs.append(Doc(f"gmail:{mid}", toks, automatic))
    return docs, extract_contact_tokens(raw_names)


def covering_gmail_cache(cache_path: Path, max_messages: int) -> Optional[dict]:
    """The cached fetch, only when it holds at least `max_messages` sent messages.

    A fetch that returned fewer than requested cannot show it was complete, so it is never reused."""
    if not cache_path.exists():
        return None
    cached = json.loads(cache_path.read_text(encoding="utf-8"))
    if (not isinstance(cached, dict) or cached.get("query") != GMAIL_SENT_QUERY
            or len(cached.get("messages", [])) < max_messages):
        return None
    return cached


def mine_gmail_sent(
    max_messages: Optional[int], cache_path: Path, refresh: bool, now_ms: int, window: Window = ALL_TIME,
) -> Tuple[List[Doc], List[str], Optional[dict]]:
    """Reads sent emails via `gmail readonly read` (read-only) with private local cache (0600).

    The cache is reused only when it covers the requested count and `refresh` is off, so a dry
    run and its `--apply` see the same mail. With no count, all mail fetched before is used and
    nothing is fetched. A `window` keeps the mail sent within it; mail with no send time is then
    left out. The returned coverage states what was used."""
    if max_messages is None:
        cached = covering_gmail_cache(cache_path, 0)
        if cached is None:
            return [], [], {"source": "none fetched yet (--gmail-sent-max)", "messages_used": 0}
        max_messages = len(cached["messages"])
    elif max_messages <= 0:
        return [], [], None
    else:
        cached = None if refresh else covering_gmail_cache(cache_path, max_messages)
    if cached is None:
        cmd = ["gmail", "readonly", "read", GMAIL_SENT_QUERY, "--max", str(max_messages), "--json"]
        proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
        if proc.returncode != 0:
            raise RuntimeError(f"gmail CLI failed (exit {proc.returncode}): {proc.stderr.strip()[:300]}")
        payload = json.loads(proc.stdout)
        messages = payload if isinstance(payload, list) else payload.get("messages", payload.get("results", []))
        cached = {"query": GMAIL_SENT_QUERY, "fetched_at_ms": now_ms, "messages": messages}
        cache_path.parent.mkdir(parents=True, exist_ok=True)
        os.chmod(cache_path.parent, stat.S_IRWXU)
        with open(cache_path, "w", encoding="utf-8", opener=lambda path, flags: os.open(path, flags, 0o600)) as f:
            json.dump(cached, f)
        os.chmod(cache_path, stat.S_IRUSR | stat.S_IWUSR)
        source = "gmail"
    else:
        source = "cache"
    used = cached["messages"][:max_messages]
    coverage = {
        "source": source,
        "fetched_at": time.strftime("%Y-%m-%d %H:%M", time.localtime(cached["fetched_at_ms"] / 1000)),
        "messages_requested": max_messages,
    }
    if window != ALL_TIME:
        dated = [m for m in used if isinstance(m, dict) and str(m.get("internalDate", "")).isdigit()]
        coverage["messages_without_send_time"] = len(used) - len(dated)
        used = [m for m in dated if window[0] <= int(m["internalDate"]) < window[1]]
    coverage["messages_used"] = len(used)
    docs, names = parse_gmail_messages(used)
    return docs, names, coverage


def classify_candidates(
    phone_docs: List[Doc],
    gmail_docs: List[Doc],
    gmail_recipient_names: List[str],
    en30k_list: List[str],
    hunspell_lower: Set[str],
    hunspell_cap: Set[str],
    common_names_lower: Set[str],
    overrides: Optional[Dict[str, Tuple[str, str]]] = None,
    hand_corrections: Optional[Counter[str]] = None,
    broad_list: FrozenSet[str] = frozenset(),
) -> Dict[str, object]:
    """Account for each distinct token, including singletons and already covered words.

    Only phone and mail text vouches for a word; `hand_corrections` may count against one."""
    decisions = overrides or {}
    spec = json.loads((ASSETS_DIR / "mcphee/spec/rules.json").read_text(encoding="utf-8"))
    vocab = json.loads((ASSETS_DIR / "mcphee/spec/vocabulary.json").read_text(encoding="utf-8"))
    vocab_words = [w for group in vocab["words"].values() for w in group]
    reviewed = (
        set(vocab["ranked"])
        | set(vocab["shortWords"])
        | {w.lower() for w in vocab.get("shortAcronyms", [])}
        | {item["display"].lower() for item in spec["contractions"]}
        | {w.lower() for w in vocab_words}
    )
    blocked = set(spec["commonTypos"]) | set(vocab["excluded"]) | set(vocab["extraTypos"])
    en30k_set = set(en30k_list)
    corrected = hand_corrections or collections.Counter()

    def bundled(low: str) -> Optional[str]:
        if low in reviewed:
            return "supplement"
        if low in common_names_lower:
            return "common_name"
        if len(low) < 3:
            return None
        if low in hunspell_lower:
            if low in en30k_set or len(low) >= 5:
                return "dictionary"
            if len(low) == 4 and low not in vocab["editorial"] and not re.fullmatch(
                r"c?(?:xc|xl|l?x{0,3})(?:ix|iv|v?i{0,3})", low
            ):
                return "short_candidate"
        if low in hunspell_cap:
            return "proper_candidate"
        return None

    stats: Dict[str, dict] = {}

    def ingest(source: str, docs: List[Doc]) -> None:
        for doc_id, toks, automatic, key_letters in docs:
            for idx, tok in enumerate(toks):
                if tok is None:
                    continue
                low = tok.lower()
                st = stats.get(low)
                if st is None:
                    st = {
                        "total": 0,
                        "phone_docs": set(),
                        "gmail_docs": set(),
                        "forms": collections.Counter(),
                        "internal_caps": collections.Counter(),
                        "capitalized_sources": set(),
                        "phone_contexts": set(),
                        "contexts": set(),
                        "as_key_letters": 0,
                    }
                    stats[low] = st
                st["total"] += 1
                # They may stand for another word of the same keys, so they do not show that this is one.
                if idx in key_letters and bundled(low) is None:
                    st["as_key_letters"] += 1
                    continue
                # Capitals the sentence or field put there say nothing about the word's own casing.
                if idx not in automatic:
                    st["forms"][tok] += 1
                    if tok[0].isupper() and not tok.isupper():
                        st["internal_caps"][tok] += 1
                        st["capitalized_sources"].add(source)
                left = toks[idx - 1].lower() if idx and toks[idx - 1] is not None else None
                right = toks[idx + 1].lower() if idx + 1 < len(toks) and toks[idx + 1] is not None else None
                st["contexts"].add((left, right))
                if source == "phone":
                    st["phone_contexts"].add((left, right))
                st[f"{source}_docs"].add(doc_id)

    ingest("phone", phone_docs)
    ingest("gmail", gmail_docs)

    def typed(low: str) -> int:
        st = stats.get(low)
        return len(st["contexts"]) if st and low not in blocked else 0

    custom_words = []
    contact_names = {}
    rejected = []
    covered = []
    recipients = {name.lower(): name for name in gmail_recipient_names}
    for low in sorted(stats.keys() | decisions.keys() | recipients.keys()):
        st = stats.get(low)
        phone, gmail = (len(st[f"{src}_docs"]) if st else 0 for src in ("phone", "gmail"))
        contexts = len(st["phone_contexts"]) if st else 0
        uses = word_evidence.independent_uses(st["contexts"]) if st else 0
        meta = {"total": st["total"] if st else 0, "phone_docs": phone,
                "gmail_docs": gmail, "phone_contexts": contexts, "uses": uses,
                "as_key_letters": st["as_key_letters"] if st else 0, "hand_corrected": corrected[low]}
        top = st["forms"].most_common(1)[0][0] if st and st["forms"] else recipients.get(low, low)
        if low in decisions:
            group, display = decisions[low]
            if group == "custom_words":
                custom_words.append(dict(meta, word=display, source="override"))
            elif group == "contact_names":
                contact_names[low] = dict(meta, display=display, source="override")
            else:
                rejected.append(dict(meta, word=low, reason="excluded_by_user"))
            continue

        caps = st["internal_caps"] if st else {}
        capped = bool(st) and (len(st["capitalized_sources"]) >= 2 or
                               (sum(caps.values()) >= 2 and sum(caps.values()) > st["forms"][low]))
        acronym = bool(st) and top.isupper() and st["forms"][top] >= 2
        coverage = bundled(low)
        reason = None
        if low in blocked or REPEATED_CHAR_RE.search(low):
            reason = "known_typo_or_noise"
        elif low in recipients and (low not in hunspell_lower or low in common_names_lower):
            contact_names[low] = dict(meta, display=recipients[low], source="gmail_recipient")
            continue
        elif low in common_names_lower and low not in hunspell_lower and gmail >= 2:
            contact_names[low] = dict(meta, display=top if top[0].isupper() else low.capitalize(),
                                      source="active_corpus_name")
            continue
        elif coverage:
            covered.append(dict(meta, word=low, source=coverage))
            continue
        elif not PLAIN_WORD_RE.fullmatch(low):
            reason = "digits_or_hyphens"
        elif "'" in low:
            reason = "apostrophe_form"
        elif len(low) < 3:
            reason = "short_form"
        elif meta["as_key_letters"] and meta["as_key_letters"] == meta["total"]:
            reason = "only_key_letters"
        elif CODE_CAMEL_RE.fullmatch(top) and contexts < 2:
            reason = "identifier"
        else:
            reason = word_evidence.rejection_reason(low, uses, typed, typed(low), corrected[low],
                                                    broad=low in broad_list, deliberate_case=acronym or capped)
            if reason is None:
                display = top if acronym or CODE_CAMEL_RE.fullmatch(top) else (caps.most_common(1)[0][0] if capped else low)
                custom_words.append(dict(meta, word=display, source="corpus", broad_list=low in broad_list))
                continue
        rejected.append(dict(meta, word=low, display=top, reason=reason))

    def order(row: dict):
        return (-(row["phone_docs"] + row["gmail_docs"]), row["word"].lower())

    return {
        "custom_words": sorted(custom_words, key=order),
        "contact_names": list(contact_names.values()),
        "rejected": sorted(rejected, key=order),
        "covered": sorted(covered, key=order),
        "summary": {
            "phone_docs": len(phone_docs),
            "gmail_docs": len(gmail_docs),
            "gmail_recipient_names": len(gmail_recipient_names),
            "custom_words_selected": len(custom_words),
            "contact_names_selected": len(contact_names),
            "covered_count": len(covered),
            "rejected_count": len(rejected),
            "rejection_reasons": dict(collections.Counter(r["reason"].split("_of_")[0] for r in rejected)),
        },
    }


def count_typed_language(docs: Iterable[Doc], sendable: Set[str]) -> Tuple[Counter[str], Counter[Tuple[str, str]]]:
    """How often each of the `sendable` words, and each pair of them in a row, was typed in `docs`."""
    words: Counter[str] = collections.Counter()
    pairs: Counter[Tuple[str, str]] = collections.Counter()
    for doc in docs:
        previous = None
        for tok in doc.tokens:
            low = tok.lower() if tok is not None else None
            # The phone counts only spellings it can save (`TypedLanguageImport`).
            if low not in sendable or not PLAIN_WORD_RE.fullmatch(low):
                previous = None
                continue
            words[low] += 1
            if previous is not None:
                pairs[previous, low] += 1
            previous = low
    return words, pairs


def typed_language_payload(plan: Dict[str, object], mail_docs: Iterable[Doc]) -> bytes:
    """What the phone replaces its last import with: accepted words, and counts of words in sent mail.

    Only words the keyboard knows or this plan accepts are counted; no sentence and no rejected
    spelling leaves this computer, and nothing typed on it does."""
    accepted = [row["word"] for row in plan["custom_words"]]
    sendable = ({row["word"] for row in plan["covered"]} | {w.lower() for w in accepted}
                | {row["display"].lower() for row in plan["contact_names"]})
    words, pairs = count_typed_language(mail_docs, sendable)
    return json.dumps({
        "version": 1,
        "words": sorted(accepted, key=str.lower),
        "word_counts": dict(sorted(words.items())),
        "pair_counts": [[a, b, n] for (a, b), n in sorted(pairs.items())],
    }, separators=(",", ":")).encode("utf-8")


def adb_command(*args: str) -> List[str]:
    return ["adb", "-s", DEVICE, *args]


def push_typed_language(payload: bytes) -> str:
    """Streams the payload into a private file of the keyboard, then has it checked and applied whole."""
    request = secrets.token_hex(12)
    # `adb shell` returns once the phone has written the file, with its exit code; `exec-in` does neither.
    proc = subprocess.run(adb_command("shell", "-T", "content", "write", "--uri",
                                      f"{SYNC_URI}/typed_language/{request}"),
                          input=payload, capture_output=True, check=False)
    if proc.returncode != 0:
        raise RuntimeError(f"Sending typed words to the phone failed (exit {proc.returncode})")
    return adb_content_call("import_typed_language", [
        ("request_id", "s", request), ("sha256", "s", hashlib.sha256(payload).hexdigest())])


def adb_content_call(method: str, extras: Optional[List[Tuple[str, str, str]]] = None) -> str:
    cmd = adb_command("shell", "content", "call", "--uri", SYNC_URI, "--method", method)
    if extras:
        for key, typ, val in extras:
            cmd.extend(["--extra", shlex.quote(f"{key}:{typ}:{val}")])
    proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if proc.returncode != 0 or not re.search(r"\bok=true\b", proc.stdout):
        # The phone's error code, never the words sent.
        code = re.search(r"\berror=([A-Z_:]+)", proc.stdout)
        raise RuntimeError(f"Personal dictionary sync failed at {method} (exit {proc.returncode}"
                           f"{', ' + code.group(1) if code else ''})")
    return proc.stdout.strip()


def edit_words(remove: List[str], save: List[str]) -> str:
    """Removes and saves words on the phone as the user's own edits, which every later import respects."""
    extras = [(key, "s", ",".join(words)) for key, words in (("remove", remove), ("save", save)) if words]
    return adb_content_call("edit_words", extras)


def apply_to_device(
    typed_language: bytes, contact_names: List[str], sync_contacts: bool, excluded: List[str],
) -> Dict[str, str]:
    results: Dict[str, str] = {"typed_language": push_typed_language(typed_language)}
    batch_size = 150
    for i in range(0, max(1, len(contact_names)), batch_size):
        chunk = contact_names[i:i + batch_size]
        if not chunk:
            break
        results[f"contact_batch_{i // batch_size}"] = adb_content_call(
            "import_words", [("contact_names", "s", ",".join(chunk))]
        )
    if sync_contacts:
        # The device reads its own Contacts, so private exclusions must travel with the call.
        results["sync_contacts"] = adb_content_call(
            "sync_contacts", [("exclude", "s", ",".join(excluded))] if excluded else None
        )
    results["final_summary"] = adb_content_call("summary")
    return results


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Backfill McPhee Keyboard personal dictionary from local corpora.")
    parser.add_argument("--pc-db", type=Path, default=DEFAULT_PC_DB,
                        help="PC telemetry SQLite path; only its erased-and-retyped words are read")
    parser.add_argument("--phone-db", type=Path, default=DEFAULT_PHONE_DB, help="Phone telemetry SQLite path")
    parser.add_argument("--gmail-sent-max", type=int, default=None,
                        help="Read up to N recent sent Gmail messages (default: those fetched before; 0=no mail)")
    parser.add_argument("--gmail-refresh", action="store_true",
                        help="Fetch sent Gmail again even when the private cache covers --gmail-sent-max")
    parser.add_argument("--out-dir", type=Path, default=DEFAULT_OUT_DIR, help="Private staging directory (0600)")
    parser.add_argument("--sync-contacts", action="store_true", help="Also invoke on-device Android Contacts sync")
    parser.add_argument("--device", help="adb serial, else which_phone.py finds the phone")
    parser.add_argument("--apply", action="store_true", help="Import selected entries into connected Android device")
    parser.add_argument("--remove-word", action="append", default=[], metavar="WORD",
                        help="Only remove this saved word from the phone, for good (repeatable)")
    parser.add_argument("--save-word", action="append", default=[], metavar="WORD",
                        help="Only save this word on the phone, spelled as given (repeatable)")
    args = parser.parse_args(argv)
    global DEVICE
    if args.apply or args.remove_word or args.save_word:
        try:
            DEVICE = which_phone(args.device)
        except NoPhone as e:
            print(f"ERROR: {e}", file=sys.stderr)
            return 1
    if args.remove_word or args.save_word:
        print(edit_words(args.remove_word, args.save_word))
        return 0

    en30k, hunspell_lower, hunspell_cap, common_names_lower = load_bundled_dictionaries(ASSETS_DIR)
    phone_texts, phone_left_out = mine_phone_telemetry(args.phone_db)
    gmail_cache = args.out_dir / "gmail-sent-cache.json"
    gmail_docs, gmail_recipients, gmail_coverage = mine_gmail_sent(
        args.gmail_sent_max, gmail_cache, refresh=args.gmail_refresh, now_ms=int(time.time() * 1000)
    )
    overrides = load_overrides(args.out_dir / "overrides.json")

    plan = classify_candidates(
        phone_docs=[typed.doc for typed in phone_texts],
        gmail_docs=gmail_docs,
        gmail_recipient_names=gmail_recipients,
        en30k_list=en30k,
        hunspell_lower=hunspell_lower,
        hunspell_cap=hunspell_cap,
        common_names_lower=common_names_lower,
        overrides=overrides,
        hand_corrections=collections.Counter(
            word for _, word in word_evidence.load_hand_corrections(args.pc_db, args.phone_db)),
        broad_list=frozenset(word_evidence.load_broad_list()),
    )
    plan["summary"]["phone_left_out"] = phone_left_out
    plan["summary"]["gmail"] = gmail_coverage
    # The phone counts its own text; it receives only the counts of sent mail.
    payload = typed_language_payload(plan, gmail_docs)
    sent = json.loads(payload)
    plan["summary"]["typed_language"] = {
        "bytes": len(payload), "words": len(sent["words"]), "counted_words": len(sent["word_counts"]),
        "counted_uses": sum(sent["word_counts"].values()), "counted_pairs": len(sent["pair_counts"])}

    args.out_dir.mkdir(parents=True, exist_ok=True)
    os.chmod(args.out_dir, stat.S_IRWXU)
    plan_path = args.out_dir / "latest-plan.json"
    with open(plan_path, "w", encoding="utf-8", opener=lambda path, flags: os.open(path, flags, 0o600)) as f:
        json.dump(plan, f, indent=2, ensure_ascii=False)
    os.chmod(plan_path, stat.S_IRUSR | stat.S_IWUSR)

    summary = plan["summary"]
    print(json.dumps(summary, indent=2))
    print(f"Private audit written to: {plan_path} (mode 0600)")

    if args.apply:
        contact_list = [row["display"] for row in plan["contact_names"]]
        excluded = sorted(display for group, display in overrides.values() if group == "exclude")
        res = apply_to_device(payload, contact_list, sync_contacts=args.sync_contacts, excluded=excluded)
        print("DEVICE_SYNC_RESULT:")
        print(json.dumps(res, indent=2))
    else:
        print("Dry run only. Pass --apply to import into the connected Android device.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
