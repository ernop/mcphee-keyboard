#!/usr/bin/env python3
"""Unit tests for scripts/backfill-personal-dict.py using purely synthetic data."""

import base64
import collections
import hashlib
import importlib.util
import json
import re
import sqlite3
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPT_PATH = Path(__file__).resolve().parent / "backfill-personal-dict.py"
spec = importlib.util.spec_from_file_location("backfill_personal_dict", SCRIPT_PATH)
mod = importlib.util.module_from_spec(spec)
assert spec and spec.loader
spec.loader.exec_module(mod)
LAYOUTS = json.loads((mod.REPO_ROOT / "eval/layout-geometry.json").read_text(encoding="utf-8"))["designs"]



def doc(doc_id, toks):
    """A hand-written document whose first token starts a sentence."""
    return mod.Doc(doc_id, toks, frozenset(i for i in [0] if toks and mod.automatic_capitals(toks[0], True, "sentences")))

def phone_word(field):
    """The word before the caret as the phone finds it (`TapWordSuggester.extractActiveWord`): letters
    and apostrophes, at most 24, not joined to a digit or `_` before them."""
    i = len(field)
    while i and field[i - 1] in mod.WORD_CHARS:
        i -= 1
    run = field[i:]
    return run if run and len(run) <= 24 and not (i and (field[i - 1].isdigit() or field[i - 1] == "_")) else None


def key_presses(keys):
    """Key events for typing `keys` key by key, each with the word before the caret as the phone
    finds it (`phone_word`) and records it when the keyboard knows the field at once: a letter, digit,
    apostrophe or hyphen is a tap, "\b" a Backspace, "\n" Enter, text in [brackets] enters the field
    with no press (a paste), and anything else a Space or punctuation press. A list is already the
    key events, as (event, label, word) rows."""
    if isinstance(keys, list):
        return keys
    rows, field, pasting = [], "", False
    for ch in keys:
        if ch in "[]":
            pasting = ch == "["
            continue
        if pasting:
            field += ch
            continue
        before = phone_word(field)
        if ch == "\b":
            rows.append(("backspace", "\u232b", before))
            field = field[:-1]
        elif ch.isascii() and (ch.isalnum() or ch in "'-"):
            rows.append(("tap", ch, before))
            field += ch
        else:
            rows.append(("enter" if ch == "\n" else "boundary", ch, before))
            field += ch
    return rows


def key_letters(text, board):
    """What the keys of `board` write for `text`: a key with several letters writes one of them for all.
    Which one does not matter here; it is the most frequent one in English, as on the phone's Astra."""
    merged = LAYOUTS[board].get("mergedGroups", {})
    return "".join(min(merged[ch], key="etaoinshrdlcumwfgypbvkjxqz".index) if ch in merged else ch for ch in text)


def phone_db(folder, sessions, drafts=(), corrections=(), boards=None):
    """A phone telemetry file with only the columns the import reads.

    A session is (id, started, final text, message id[, keys, origin, package, ended, input type]); without
    keys its text is typed key by key (`key_presses`). A correction is (session, kind, before, after[, outcome, places of
    the words in doubt]).
    `boards` names the board of a session, by its id; the others were typed on QWERTY. A letter that no tap
    writes there was picked from the popup of its key."""
    db = folder / "phone.db"
    con = sqlite3.connect(db)
    con.executescript("""
        CREATE TABLE typing_sessions(id, started_at_ms, ended_at_ms, app_package, session_origin, final_text,
                                     message_id, input_type, auto_cap_enabled, qwerty_design);
        CREATE TABLE draft_commits(id, session_id, ts_ms, message_id, trigger, text);
        CREATE TABLE key_events(id INTEGER PRIMARY KEY, session_id, event_type, key_label, active_word_before,
                                qwerty_design, merged_chars);
        CREATE TABLE correction_events(session_id, ts_ms, kind, before_word, after_word, outcome, words_in_doubt);
    """)
    for sid, started, text, mid, *rest in sessions:
        keys, origin, package, ended, input_type = (*rest, *(None, "organic", "com.example.mail", None, 1)[len(rest):])
        board = (boards or {}).get(sid, "qwerty_classic")
        merged = LAYOUTS[board].get("mergedGroups", {})
        con.execute("INSERT INTO typing_sessions VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?)",
                    (sid, started, ended or started + 1, package, origin, text, mid, input_type, board))
        con.executemany("INSERT INTO key_events(session_id, event_type, key_label, active_word_before, qwerty_design,"
                        " merged_chars) VALUES (?, ?, ?, ?, ?, ?)",
                        [(sid, "long_press" if event == "tap" and label.lower() != key_letters(label.lower(), board) else event,
                          label, word, board, merged.get(label.lower()) if event == "tap" else None)
                         for event, label, word in key_presses(text if keys is None else keys)])
    for row_id, sid, mid, trigger, text in drafts:
        con.execute("INSERT INTO draft_commits VALUES (?, ?, NULL, ?, ?, ?)", (row_id, sid, mid, trigger, text))
    for sid, kind, before, after, *rest in corrections:
        outcome, in_doubt = (*rest, *("applied", None)[len(rest):])
        con.execute("INSERT INTO correction_events VALUES (?, 1, ?, ?, ?, ?, ?)",
                    (sid, kind, before, after, outcome, in_doubt and json.dumps(in_doubt)))
    con.commit()
    con.close()
    return db


def pc_db(folder, texts=(), edits=()):
    db = folder / "pc.db"
    con = sqlite3.connect(db)
    con.execute("CREATE TABLE typing_sessions(id INTEGER PRIMARY KEY, started_at_us, reconstructed_text)")
    con.execute("CREATE TABLE edit_episodes(ts_us, word_before_erase, retyped_word)")
    con.executemany("INSERT INTO typing_sessions(started_at_us, reconstructed_text) VALUES (1000, ?)",
                    [(t,) for t in texts])
    con.executemany("INSERT INTO edit_episodes VALUES (1000, ?, ?)", edits)
    con.commit()
    con.close()
    return db


class BackfillPersonalDictTest(unittest.TestCase):
    def test_extract_contact_tokens_filters_noise_and_keeps_mixed_case(self):
        tokens = mod.extract_contact_tokens([
            "Dr. Jean-Luc Picard",
            "O'Brien",
            "McDonald",
            "mcdonald",
            "José García",
            "NoReply Notifications",
            "alice@example.com",
            "555-1234",
            "J. R. Tolkien",
        ])
        self.assertIn("Jean", tokens)
        self.assertIn("Luc", tokens)
        self.assertIn("Picard", tokens)
        self.assertIn("O'Brien", tokens)
        self.assertIn("McDonald", tokens)
        self.assertIn("Jose", tokens)
        self.assertIn("Garcia", tokens)
        self.assertIn("Tolkien", tokens)
        self.assertNotIn("Dr", tokens)
        self.assertNotIn("NoReply", tokens)
        self.assertNotIn("Notifications", tokens)
        self.assertNotIn("J", tokens)

    def test_strip_quoted_email_lines_drops_replies(self):
        body = "Thanks for checking fuseki!\n\nOn Mon, Jan 1 someone wrote:\n> quoted typo xyzzy\n"
        stripped = mod.strip_quoted_email_lines(body)
        self.assertIn("fuseki", stripped)
        self.assertNotIn("xyzzy", stripped)

    def test_parse_gmail_messages_extracts_headers_and_skips_cron_alerts(self):
        body_b64 = base64.urlsafe_b64encode(b"Meeting with Katarzyna about fuseki.\n> quoted noise").decode("ascii")
        msgs = [
            {
                "id": "m1",
                "payload": {
                    "mimeType": "text/plain",
                    "headers": [
                        {"name": "Subject", "value": "Re: weekend plans"},
                        {"name": "To", "value": "Katarzyna Kowalski <kat@example.test>, O'Brien <ob@example.test>"},
                    ],
                    "body": {"data": body_b64},
                },
            },
            {
                "id": "m2",
                "payload": {
                    "mimeType": "text/plain",
                    "headers": [
                        {"name": "Subject", "value": "[cron] daily backup alert"},
                        {"name": "To", "value": "Admin Bot <admin@example.test>"},
                    ],
                    "body": {"data": base64.urlsafe_b64encode(b"automated noise").decode("ascii")},
                },
            },
        ]
        docs, recipients = mod.parse_gmail_messages(msgs)
        self.assertEqual(len(docs), 1)
        self.assertIn("fuseki", docs[0][1])
        self.assertNotIn("noise", docs[0][1])
        self.assertIn("Katarzyna", recipients)
        self.assertIn("Kowalski", recipients)
        self.assertIn("O'Brien", recipients)
        self.assertNotIn("Admin", recipients)

    def test_classify_candidates_keeps_domain_terms_and_rejects_typos(self):
        en30k = ["the", "and", "with", "keyboard", "because", "should", "rearrange", "swipe", "will", "may"]
        hunspell_lower = set(en30k) | {"unplugged", "abbreviate", "backspace"}
        hunspell_cap = {"california", "github"}
        common_names_lower = {"brian", "sarah", "kowalski", "will", "may"}

        phone_docs = [
            doc("ph:1", ["testing", "fuseki", "mcphee", "tnas", "unplugged", "keybaord", "with", "Brian"]),
            doc("ph:2", ["deploying", "fuseki", "and", "mcphee", "on", "tnas", "keybaord", "for", "Brian"]),
            doc("ph:3", ["updated", "fuseki", "now", "shoudl", "typooo"]),
            doc("ph:4", ["shoudl", "typooo"]),
        ]
        gmail_docs = [
            doc("gm:1", ["Hi", "Sarah", "check", "tailscale", "and", "fuseki", "with", "Brian"]),
            doc("gm:2", ["Hi", "Sarah", "tailscale", "looks", "great", "Brian", "said"]),
        ]
        plan = mod.classify_candidates(
            phone_docs=phone_docs,
            gmail_docs=gmail_docs,
            gmail_recipient_names=["Katarzyna", "Will"],
            en30k_list=en30k,
            hunspell_lower=hunspell_lower,
            hunspell_cap=hunspell_cap,
            common_names_lower=common_names_lower,
        )
        custom = {row["word"].lower() for row in plan["custom_words"]}
        contacts = {row["display"] for row in plan["contact_names"]}

        self.assertIn("fuseki", custom)
        self.assertIn("mcphee", custom)
        self.assertIn("tnas", custom)
        self.assertIn("tailscale", custom)
        # Already in Hunspell -> excluded from redundant custom_words
        self.assertNotIn("unplugged", custom)
        # Common typos -> rejected
        self.assertNotIn("keybaord", custom)
        self.assertNotIn("shoudl", custom)
        self.assertNotIn("typooo", custom)
        # Names go to contact_names, NOT custom_words
        self.assertIn("Katarzyna", contacts)
        self.assertIn("Sarah", contacts)
        self.assertIn("Brian", contacts)
        self.assertNotIn("brian", custom)
        self.assertNotIn("sarah", custom)


    def test_sentence_starts_are_read_from_the_original_text(self):
        toks, automatic = mod.tokenize_clean_prose(
            'Done. Zorvexa works. "Again" (here)\nnext https://example.test Kelbrinx said hi a@b.com. Later on.'
            ' McFlurb and NASA', "sentences")
        self.assertEqual(["Done", "Zorvexa", "works", "Again", "here", "next", "Kelbrinx", "said", "hi", "Later",
                          "on", "McFlurb", "and", "NASA"], toks)
        self.assertEqual({0, 1, 3, 9}, set(automatic))
        self.assertEqual({0, 1, 2}, set(mod.tokenize_clean_prose("Notes On Vantrel McFlurb", "words")[1]))
        self.assertEqual({0, 1}, set(mod.tokenize_clean_prose("Done. NASA said McFlurb", "characters")[1]))
        self.assertEqual({1, 2}, set(mod.tokenize_clean_prose("in Vantrel NASA McFlurb", "unknown")[1]))

    def test_the_joined_rule_of_two_fields_puts_the_capitals_either_would_put(self):
        rules = ("sentences", "words", "characters", "unknown")
        for a in rules:
            for b in rules:
                for tok in ("Zorvexa", "ZORVEXA", "zorvexa", "McFlurb", "Z"):
                    for start in (True, False):
                        self.assertEqual(
                            mod.automatic_capitals(tok, start, a) or mod.automatic_capitals(tok, start, b),
                            mod.automatic_capitals(tok, start, mod.caps_union(a, b)), (a, b, tok, start))

    def test_a_message_continued_in_a_field_with_other_capitals_rules_keeps_the_earlier_capitals_automatic(self):
        words_field = 0x2001
        for first_type, automatic in ((words_field, {0, 1}), (1, {0})):
            sessions = [(1, 10, "Meet Zorbix", "m1", "Meet Zorbix ", "organic", "com.example.mail", None, first_type),
                        (2, 20, "Meet Zorbix today", "m1", "today ")]
            with tempfile.TemporaryDirectory() as temp:
                docs, _ = mod.mine_phone_telemetry(phone_db(Path(temp), sessions))
            self.assertEqual([("phone:msg:m1", ["Meet", "Zorbix", "today"], automatic)],
                             [(t.doc.id, t.doc.tokens, set(t.doc.automatic)) for t in docs], first_type)

    def test_field_caps_follow_the_editor_type_and_the_setting(self):
        self.assertEqual("words", mod.field_caps(0x2001, 1))
        self.assertEqual("words", mod.field_caps(0x2001, None))
        self.assertEqual("sentences", mod.field_caps(0x2001, 0))
        self.assertEqual("characters", mod.field_caps(0x1001, 1))
        self.assertEqual("sentences", mod.field_caps(0x1002, 1))  # a signed number, not capitals
        self.assertEqual("sentences", mod.field_caps(0x4001, 1))
        self.assertEqual("unknown", mod.field_caps(None, None))

    def test_a_capital_only_where_sentences_start_is_not_a_words_casing(self):
        def docs(prefix, texts):
            return [mod.Doc(f"{prefix}:{i}", *mod.tokenize_clean_prose(t, caps)) for i, (t, caps) in enumerate(texts)]
        s = "sentences"
        gmail = docs("gm", [("Hi.\nZorvexa is fine", s), ("with Kelbrinx again", s), ("McFlurb again", s)])
        phone = docs("ph", [("Done. Zorvexa works", s), ("We met. Zorvexa was there", s), ("I met Kelbrinx today", s),
                            ("and Kelbrinx too", s), ("McFlurb opened. McFlurb closed", s),
                            ("Later.\nMcFlurb again", s), ("Notes On Quillonx", "words"), ("Quillonx Plans", "words"),
                            ("the quillonx day", s)])
        plan = mod.classify_candidates(phone, gmail, [], ["the"], {"the"}, set(), set())
        words = {r["word"].lower(): r["word"] for r in plan["custom_words"]}
        self.assertEqual("zorvexa", words["zorvexa"])
        self.assertEqual("Kelbrinx", words["kelbrinx"])
        self.assertEqual("McFlurb", words["mcflurb"])
        self.assertEqual("quillonx", words["quillonx"])

    def test_phone_messages_use_latest_revision_and_do_not_duplicate_session_mirrors(self):
        with tempfile.TemporaryDirectory() as temp:
            db = phone_db(Path(temp), sessions=[
                (5, 10, "kept removed ", "msg"), (6, 20, "kept", "msg"), (7, 30, "legacy", None),
                (8, 40, "sent", None), (9, 50, "continued outdated", "next"), (10, 60, "continued", "next")],
                drafts=[(1, 5, "msg", "enter_send", "kept removed"), (2, 6, "msg", "session_close_unsent", "kept"),
                        (3, 7, None, "session_close", "legacy"), (4, 8, None, "enter_send", "sent"),
                        (5, 8, None, "session_close", "sent")])
            docs, _ = mod.mine_phone_telemetry(db)
        self.assertEqual([["kept"], ["legacy"], ["sent"], ["continued"]], [typed.doc[1] for typed in docs])
        # A message lasts from its first session's start to its last one's end.
        self.assertEqual([(10, 21), (30, 31), (40, 41), (50, 61)], [(t.start_ms, t.end_ms) for t in docs])

    def test_only_the_words_the_keyboard_wrote_in_another_app_count(self):
        with tempfile.TemporaryDirectory() as temp:
            db = phone_db(Path(temp), sessions=[
                (1, 10, "typed here", "a"),
                # A reopened document: only the word typed into it counts, and the text breaks there.
                (2, 20, "a long document opened again", "b", "long "),
                # Swipes and dictation write without letter presses; dictation's record names the word before it.
                (3, 30, "hello swiped and dictated words", "c", "hello "),
                # Typing erased, then a paste: the erased words vouch for nothing.
                (4, 35, "pasted text", "f", "gone\b\b\b\b"),
                (5, 40, "the practice board", "d", None, "organic", mod.word_evidence.OWN_PACKAGE),
                (6, 50, "a playground text", "e", None, "playground")],
                drafts=[(1, 9, "z", "enter_send", "drafted without a session")],
                corrections=[(3, "swipe_commit", None, "swiped"), (3, "voice_commit", "hello", "and dictated words"),
                             (3, "suggestion_ignored", "x", "unwritten words here"),
                             (4, "voice_commit", "gone", "pasted text", "unverified")])
            docs, left_out = mod.mine_phone_telemetry(db)
        self.assertEqual([["typed", "here"], [None, "long", None, None, None],
                          ["hello", "swiped", "and", "dictated", "words"]], [typed.doc[1] for typed in docs])
        self.assertEqual({"no_session": {"texts": 1, "words": 4}, "practice_or_number_field": {"texts": 2, "words": 6},
                          "spans_the_window": {"texts": 0, "words": 0},
                          "nothing_the_keyboard_wrote": {"texts": 1, "words": 2},
                          "words_the_keyboard_did_not_write": {"texts": 1, "words": 4}}, left_out)

    def test_sessions_of_schema_9_count_what_was_typed_in_them_once(self):
        """In the phone's own tables, with the rows the app writes when a message is sent and when a session ends."""
        schema = json.loads((mod.REPO_ROOT / "eval/telemetry-schema/v9.json").read_text())
        text_field, number_field = 0x20001, 2
        # (keys, final text, entered text, input type, drafts as (trigger, message, text))
        sessions = [
            ("see you", "a long quoted text, see you", "see you", text_field,
             [("session_close_unsent", "a", "a long quoted text, see you")]),
            # The app's own button took the first message; the second one was sent with Enter.
            ("one two\nthree four\n", "three four", "one two\nthree four", text_field,
             [("app_cleared", "b", "one two"), ("enter_send", "c", "three four")]),
            # What was entered could not be told from what the app wrote; the keys still can.
            ("still counts", "still counts", None, text_field, [("session_close_unsent", "d", "still counts")]),
            ("", "written yesterday", "", text_field, [("session_close_unsent", "e", "written yesterday")]),
            ("forty two", "forty two", None, number_field, [("session_close_unsent", "f", "forty two")]),
            ("", None, None, number_field, []),  # content withheld: the session's row alone
        ]
        with tempfile.TemporaryDirectory() as temp:
            db = Path(temp) / "phone.db"
            con = sqlite3.connect(db)
            for statement in schema["create"]:
                con.execute(statement)
            for sid, (keys, final, entered, input_type, drafts) in enumerate(sessions, 1):
                con.execute("INSERT INTO typing_sessions(id, started_at_ms, app_package, profile, version_code, git_ref,"
                            " height_preset, schema_version, input_type, auto_cap_enabled, final_text, entered_text)"
                            " VALUES (?, ?, 'com.example.mail', '', 1, '', '', 9, ?, 1, ?, ?)",
                            (sid, sid * 10, input_type, final, entered))
                con.executemany("INSERT INTO key_events(session_id, ts_ms, key_code, event_type, key_label,"
                                " active_word_before) VALUES (?, 1, 0, ?, ?, ?)",
                                [(sid, *row) for row in key_presses(keys)])
                con.executemany("INSERT INTO draft_commits(session_id, ts_ms, word_count, trigger, message_id, text)"
                                " VALUES (?, 1, 1, ?, ?, ?)", [(sid, *draft) for draft in drafts])
            con.commit()
            con.close()
            docs, left_out = mod.mine_phone_telemetry(db)
        self.assertEqual([[None, None, None, None, "see", "you"], ["one", "two"], ["three", "four"], ["still", "counts"]],
                         [typed.doc[1] for typed in docs])
        self.assertEqual({"no_session": {"texts": 0, "words": 0}, "practice_or_number_field": {"texts": 1, "words": 2},
                          "spans_the_window": {"texts": 0, "words": 0},
                          "nothing_the_keyboard_wrote": {"texts": 1, "words": 2},
                          "words_the_keyboard_did_not_write": {"texts": 1, "words": 4}}, left_out)

    def plan_of_texts(self, *typed):
        """The plan from messages given as (text, board), with `see`, `the` and `quilt` in the dictionary."""
        with tempfile.TemporaryDirectory() as temp:
            docs, _ = mod.mine_phone_telemetry(phone_db(
                Path(temp), [(i, i * 10, text, f"m{i}") for i, (text, _) in enumerate(typed, 1)],
                boards={i: board for i, (_, board) in enumerate(typed, 1)}))
        known = {"see", "the", "quilt", "again", "now"}
        return mod.classify_candidates([t.doc for t in docs], [], [], sorted(known), known, set(), set())

    def test_letters_that_only_name_keys_are_no_word_the_phone_learns(self):
        """On a board with several letters on a key an uncorrected word stands in the text as its key letters."""
        around = ["see {} now", "the {} again", "quilt {}", "{} see the"]
        for word in ("work", "home"):
            raw = key_letters(word, "compact_16_astra")
            self.assertNotEqual(word, raw)
            texts = [t.format(raw) for t in around]
            plan = self.plan_of_texts(*((t, "compact_16_astra") for t in texts))
            self.assertNotIn(raw, {r["word"] for r in plan["custom_words"]})
            self.assertEqual({"reason": "only_key_letters", "as_key_letters": 4, "uses": 0},
                             {k: v for r in plan["rejected"] if r["word"] == raw for k, v in r.items()
                              if k in ("reason", "as_key_letters", "uses")})
            # The same letters typed on a board where each has a key of its own were meant.
            plan = self.plan_of_texts(*((t, "qwerty_classic") for t in texts))
            self.assertIn(raw, {r["word"] for r in plan["custom_words"]})
        # A tap writes neither p nor k there, so this spelling was picked letter by letter.
        plan = self.plan_of_texts(*((t.format("plonk"), "compact_16_astra") for t in around))
        self.assertIn("plonk", {r["word"] for r in plan["custom_words"]})
        # Uses on another board count beside those that show nothing.
        plan = self.plan_of_texts(*((t.format(raw), board) for t, board in zip(
            around, ["compact_16_astra", "qwerty_classic", "compact_16_astra", "qwerty_classic"])))
        self.assertEqual([(4, 2, 2)], [(r["total"], r["as_key_letters"], r["uses"]) for r in plan["custom_words"]])

    def test_a_word_of_the_dictionary_counts_on_every_board(self):
        plan = self.plan_of_texts(("see the see", "compact_16_astra"), ("the see", "compact_16_astra"))
        self.assertEqual({"see": 3, "the": 2}, {r["word"]: r["total"] for r in plan["covered"]})

    def test_the_import_keeps_what_the_phones_model_keeps_from_the_shared_fixture(self):
        fixture = json.loads((mod.REPO_ROOT / "eval" / "written-words-fixture.json").read_text(encoding="utf-8"))
        sessions, drafts, corrections, expected = [], [], [], {}
        for session in fixture["sessions"]:
            sid = session["id"]
            sessions.append((sid, sid * 10, None, None, session["events"] if "events" in session else session["keys"]))
            corrections += [(sid, kind, None, *written) for kind, *written in session["writes"]]
            for text in session["texts"]:
                drafts.append((len(drafts) + 1, sid, text["message"], "draft", text["text"]))
                if "kept" in text:
                    expected[text["message"]] = text["kept"]
                else:
                    expected.pop(text["message"], None)
        with tempfile.TemporaryDirectory() as temp:
            docs, _ = mod.mine_phone_telemetry(phone_db(Path(temp), sessions, drafts, corrections))
        # A text of which the keyboard wrote nothing is no document.
        self.assertEqual({m: kept for m, kept in expected.items() if any(kept)},
                         {t.doc.id.removeprefix("phone:msg:"): [tok and tok.lower() for tok in t.doc.tokens]
                          for t in docs})

    def test_a_spec_pattern_matches_what_it_matches_in_javascript(self):
        for space in " \t\x0b\u00a0\u2009\u2028\u3000\ufeff":
            self.assertEqual("https://x.example/a", mod.NON_PROSE_RE.search(f"see https://x.example/a{space}now").group(),
                             hex(ord(space)))
        # Spaces to some engines, not to JavaScript.
        for other in "\x1c\x85\u200b":
            self.assertEqual(f"https://x.example/a{other}now",
                             mod.NON_PROSE_RE.search(f"see https://x.example/a{other}now").group(), hex(ord(other)))
        self.assertEqual("HTTPS://X.example/a", mod.NON_PROSE_RE.search("see HTTPS://X.example/a now").group())
        self.assertEqual("a@b.Co", mod.NON_PROSE_RE.search("mail a@b.Co ok").group())
        # Letters other engines fold to s and k when ignoring case; JavaScript does not.
        self.assertIsNone(mod.NON_PROSE_RE.search("see http\u017f://x.example/a now"))
        self.assertIsNone(mod.NON_PROSE_RE.search("mail a@b.\u212ao ok"))
        ws = mod.JS_WHITESPACE
        self.assertEqual(f"[^{ws}<>()]", mod.js_pattern("[^\\s<>()]"))
        self.assertEqual(f"[aA][{ws}][bB]", mod.js_pattern("a\\sb"))
        self.assertEqual("[A-Za-z0-9.-]", mod.js_pattern("[A-Z0-9.-]"))
        self.assertEqual("\\u000b\\.", mod.js_pattern("\\v\\."))
        for pattern in ("[@#][\\w']+", "\\d", "[0-z]", "\u00e9", "(?<n>a)", "(?i)a"):
            with self.assertRaises(ValueError, msg=pattern):
                mod.js_pattern(pattern)
        spec = (mod.REPO_ROOT / "app/src/main/java/com/fuseki/mcpheekeyboard/mcphee/McPheeSpec.kt").read_text()
        phone = spec.split('const val JS_WHITESPACE = "', 1)[1].split('"', 1)[0]
        self.assertEqual(mod.JS_WHITESPACE, phone.replace("\\\\", "\\"))

    def test_the_import_reads_the_phones_lists_of_corrections_that_write_and_of_key_events(self):
        model = (mod.REPO_ROOT / "app/src/main/java/com/fuseki/mcpheekeyboard/suggest/PersonalTypingModel.kt").read_text()
        for name in ("WRITTEN_KINDS", "PRESS_EVENTS", "EDIT_EVENTS", "DOUBT_EVENTS"):
            listed = model.split(f"val {name} = listOf(", 1)[1].split(")", 1)[0]
            self.assertEqual(list(getattr(mod, name)), re.findall(r'"([a-z_]+)"', listed), name)
        self.assertEqual(mod.word_evidence.EDITOR_EVENTS, set(mod.DOUBT_EVENTS))

    def test_a_message_typed_across_the_cutoff_is_in_neither_window(self):
        with tempfile.TemporaryDirectory() as temp:
            db = phone_db(Path(temp), sessions=[
                (1, 100, "before the cutoff", "a", None, "organic", "app", 150),
                (2, 180, "across the cutoff", "b", None, "organic", "app", 250),
                (3, 300, "after the cutoff", "c", None, "organic", "app", 350),
                (4, 120, "continued later", "d", None, "organic", "app", 130),
                (5, 400, "continued later on", "d", None, "organic", "app", 410)])
            before, left_before = mod.mine_phone_telemetry(db, (0, 200))
            after, left_after = mod.mine_phone_telemetry(db, (200, 2**62))
        self.assertEqual([["before", "the", "cutoff"]], [typed.doc[1] for typed in before])
        self.assertEqual([["after", "the", "cutoff"]], [typed.doc[1] for typed in after])
        self.assertEqual({"texts": 2, "words": 6}, left_before["spans_the_window"])
        self.assertEqual({"texts": 2, "words": 6}, left_after["spans_the_window"])

    def test_corrections_made_in_practice_do_not_count(self):
        with tempfile.TemporaryDirectory() as temp:
            phone = phone_db(Path(temp), sessions=[
                (1, 10, "x", "a"), (2, 20, "y", "b", None, "playground")],
                corrections=[(1, "tap_suggestion_accepted", "wrold", "world"),
                             (2, "tap_suggestion_accepted", "wrold", "world"),
                             (2, "backward_fix_accepted", "teh", "the")])
            pc = pc_db(Path(temp), edits=[("hte", "the")])
            corrected = mod.word_evidence.load_hand_corrections(pc, phone)
        self.assertEqual([(1, "hte"), (1, "wrold")], sorted(corrected))

    def test_the_phones_rule_for_ordinary_typing_is_the_apps_own(self):
        # LearningQueriesTest keeps the file equal to what the phone runs.
        phone = json.loads((mod.REPO_ROOT / "eval/telemetry-schema/learning-queries.json").read_text())
        self.assertEqual(phone["organic_session"], mod.word_evidence.organic_session("s"))

    def test_nothing_typed_on_the_computer_reaches_the_phone(self):
        sent = []
        with tempfile.TemporaryDirectory() as temp:
            out = Path(temp) / "private"
            phone = phone_db(Path(temp), sessions=[(1, 10, "the door opens", "a"), (2, 20, "a door shuts", "b")])
            # The recorder logs every key, so a passphrase reads like any sentence.
            pc = pc_db(Path(temp), texts=["correct horse battery staple\nthe door opens", "glimmerbox zorvexa now"] * 3,
                       edits=[("glimerbox", "glimmerbox")])
            with mock.patch.object(mod, "apply_to_device", lambda payload, *a, **k: sent.append(payload) or {}), \
                    mock.patch.object(mod, "which_phone", return_value="serial1"), mock.patch("builtins.print"):
                self.assertEqual(0, mod.main(["--pc-db", str(pc), "--phone-db", str(phone), "--out-dir", str(out),
                                              "--gmail-sent-max", "0", "--apply"]))
            plan = json.loads((out / "latest-plan.json").read_text())
        payload = json.loads(sent[0])
        self.assertEqual(({}, []), (payload["word_counts"], payload["pair_counts"]))
        self.assertEqual([], payload["words"])
        everything = {row.get("word") or row.get("display") for key in ("custom_words", "contact_names", "rejected",
                                                                        "covered") for row in plan[key]}
        self.assertFalse({"horse", "battery", "staple", "glimmerbox", "zorvexa"} & everything)

    def test_mail_is_split_by_when_it_was_sent(self):
        with tempfile.TemporaryDirectory() as temp, mock.patch.object(mod.subprocess, "run") as run:
            cache = Path(temp) / "gmail-sent-cache.json"
            cache.write_text(json.dumps({"query": mod.GMAIL_SENT_QUERY, "fetched_at_ms": 1, "messages": [
                {"id": "m1", "internalDate": "100", "payload": {}, "snippet": "early glimmerbox"},
                {"id": "m2", "internalDate": "300", "payload": {}, "snippet": "late zorvexa"},
                {"id": "m3", "payload": {}, "snippet": "undated quillonx"}]}))
            everything = mod.mine_gmail_sent(None, cache, refresh=False, now_ms=2)
            early = mod.mine_gmail_sent(None, cache, refresh=False, now_ms=2, window=(0, 200))
            run.assert_not_called()
        self.assertEqual(3, len(everything[0]))
        self.assertEqual([["early", "glimmerbox"]], [d[1] for d in early[0]])
        self.assertEqual((1, 1), (early[2]["messages_without_send_time"], early[2]["messages_used"]))

    def test_phone_evidence_typos_names_and_acronyms(self):
        vocabulary = (["design", "porter"], {"design", "porter", "same", "phrase", "the", "with", "hello"}, set(), set())
        # The same draft saved three times: one typing of each word, except where the text around it changed.
        phone = [doc(str(i), [context, "glimmerbox", other, "typoxz", "phrase", "teh"])
                 for i, (context, other) in enumerate([("new", "door"), ("our", "wall"), ("the", "roof")])]
        phone += [doc("d%d" % i, ["same", "designn", "phrase"]) for i in range(3)]
        phone += [doc("p1", ["the", "Norter", "plx", "won"]), doc("p2", ["with", "norter", "and", "plx"])]
        plan = mod.classify_candidates(phone, [doc("gm1", ["hello", "Norter", "plx"])], [], *vocabulary)
        self.assertEqual({"Norter", "plx", "glimmerbox"},
                         {r["word"] for r in plan["custom_words"]} & {"Norter", "plx", "glimmerbox", "typoxz", "designn"})
        reasons = {r["word"]: r["reason"] for r in plan["rejected"]}
        self.assertEqual("too_few_uses", reasons["typoxz"])
        self.assertEqual("known_typo_or_noise", reasons["teh"])
        self.assertEqual("too_few_uses", reasons["designn"])

    def test_a_slip_from_a_more_frequent_word_is_rejected_even_when_typed_on_both_phone_and_mail(self):
        ctx = ["alder", "birch", "cedar", "maple", "larch", "aspen", "rowan", "hazel"]
        phone = [doc(f"ph{i}", [c, "thread", r]) for i, (c, r) in enumerate(zip(ctx, reversed(ctx)))]
        phone += [doc("pa", ["alder", "therad", "birch"]), doc("pb", ["cedar", "therad", "maple"])]
        mail = [doc("gm", ["larch", "therad", "aspen"])]
        # A word one letter from a dictionary word the writer does not type is the writer's own word.
        phone += [doc("pc", ["rowan", "sparkline", "hazel"]), doc("pd", ["hazel", "sparkline", "rowan"])]
        plan = mod.classify_candidates(phone, mail, [], ["thread"], {"thread", "sparkling", *ctx}, set(), set())
        reasons = {r["word"]: r["reason"] for r in plan["rejected"]}
        self.assertEqual("slip_of_thread", reasons["therad"])
        self.assertIn("sparkline", {r["word"] for r in plan["custom_words"]})

    def test_the_broad_list_and_hand_corrections_decide_single_uses(self):
        once = [doc("ph", ["alder", "lifecycle", "birch", "zorvexa", "cedar", "borked", "maple"])]
        plan = mod.classify_candidates(once, [], [], [], {"alder", "birch", "cedar", "maple"}, set(), set(),
                                       hand_corrections=collections.Counter({"borked": 1}),
                                       broad_list=frozenset({"lifecycle", "borked"}))
        self.assertEqual({"lifecycle"}, {r["word"] for r in plan["custom_words"]})
        reasons = {r["word"]: r["reason"] for r in plan["rejected"]}
        self.assertEqual("too_few_uses", reasons["zorvexa"])
        self.assertEqual("usually_corrected", reasons["borked"])

    def test_repeated_own_capitals_outweigh_a_frequent_neighbor(self):
        texts = ["the space here", "a space there", "one space now", "my space too", "big space yes",
                 "about SpaceX launches", "when SpaceX lands"]
        docs = [mod.Doc(f"ph{i}", *mod.tokenize_clean_prose(t, "sentences")) for i, t in enumerate(texts)]
        plan = mod.classify_candidates(docs, [], [], ["space"], {"space"}, set(), set())
        self.assertIn("SpaceX", {r["word"] for r in plan["custom_words"]})

    def test_the_payload_holds_counts_of_accepted_words_only(self):
        docs = [doc("gm1", ["the", "glimmerbox", "opens", "qqtypo", "the", "glimmerbox"])]
        plan = {"covered": [{"word": "the"}, {"word": "opens"}], "custom_words": [{"word": "GlimmerBox"}],
                "contact_names": []}
        self.assertEqual({"version": 1, "words": ["GlimmerBox"],
                          "word_counts": {"glimmerbox": 2, "opens": 1, "the": 2},
                          "pair_counts": [["glimmerbox", "opens", 1], ["the", "glimmerbox", 2]]},
                         json.loads(mod.typed_language_payload(plan, docs)))

    def test_private_overrides_win_without_importing_contacts_twice(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "overrides.json"
            self.assertEqual({}, mod.load_overrides(path))
            path.write_text(json.dumps({"custom_words": ["Teh", "QXZ"], "contact_names": ["O'Example"],
                                        "exclude": ["Glorp"]}))
            decisions = mod.load_overrides(path)
            path.write_text(json.dumps({"custom_words": ["one"], "exclude": ["ONE"]}))
            with self.assertRaises(ValueError):
                mod.load_overrides(path)
            path.write_text(json.dumps({"contact_names": ["bad,entry"]}))
            with self.assertRaises(ValueError):
                mod.load_overrides(path)
        plan = mod.classify_candidates([], [], ["Glorp", "QXZ"], [], set(), set(), set(), decisions)
        self.assertEqual({"Teh", "QXZ"}, {r["word"] for r in plan["custom_words"]})
        self.assertEqual(["O'Example"], [r["display"] for r in plan["contact_names"]])
        self.assertEqual(["glorp"], [r["word"] for r in plan["rejected"]])
        self.assertTrue(all(r["total"] == 0 for r in plan["custom_words"]))

    def test_full_rejection_audit_and_keyboard_coverage(self):
        words = "Cupertino Palo alto Los Gatos SLO ADB SMS dumpsys OEM Tesla GPU grok Anthropic".split()
        words += "combinable autocompleter vibecoders lockin botlike calc doze slay gunk cron nav desc WIP pho".split()
        words += "GPT BTW FYI HTML SSH GitHub Kubernetes haha zram".split()
        noise = ["qzx" + a + b for a in "abcdefghijklmno" for b in "abcdefghijklmno"]
        plan = mod.classify_candidates([doc("ph", words + noise)], [], [],
                                       *mod.load_bundled_dictionaries(mod.ASSETS_DIR))
        self.assertEqual({w.lower() for w in words}, {r["word"] for r in plan["covered"]})
        self.assertEqual(set(noise), {r["word"] for r in plan["rejected"]})
        self.assertEqual(len(noise), plan["summary"]["rejected_count"])
        self.assertFalse(plan["custom_words"])

    def test_gmail_cache_is_reused_only_when_it_covers_the_request(self):
        fetched = []
        available = [5]

        def fake_run(cmd, **_kwargs):
            count = int(cmd[cmd.index("--max") + 1])
            fetched.append(count)
            msgs = [{"id": f"m{i}", "payload": {}, "snippet": f"Note {i} about glimmerbox"}
                    for i in range(min(count, available[0]))]
            return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps(msgs), stderr="")

        with tempfile.TemporaryDirectory() as temp, mock.patch.object(mod.subprocess, "run", fake_run):
            cache = Path(temp) / "private" / "gmail-sent-cache.json"
            # A cache written before coverage was recorded cannot satisfy any request.
            cache.parent.mkdir()
            cache.write_text(json.dumps([{"id": "old", "payload": {}, "snippet": "stale"}]))
            docs, _, cov = mod.mine_gmail_sent(2, cache, refresh=False, now_ms=1_000)
            self.assertEqual([2], fetched)
            self.assertEqual(("gmail", 2, 2), (cov["source"], cov["messages_requested"], cov["messages_used"]))
            self.assertEqual(2, len(docs))
            self.assertEqual(0o600, cache.stat().st_mode & 0o777)
            # A smaller or equal request reuses the recorded fetch.
            docs, _, cov = mod.mine_gmail_sent(1, cache, refresh=False, now_ms=2_000)
            self.assertEqual([2], fetched)
            self.assertEqual(("cache", 1, 1), (cov["source"], cov["messages_requested"], cov["messages_used"]))
            # A larger request fetches again instead of silently using the smaller cache.
            docs, _, cov = mod.mine_gmail_sent(4, cache, refresh=False, now_ms=3_000)
            self.assertEqual([2, 4], fetched)
            self.assertEqual(4, len(docs))
            # A short answer cannot prove it was complete, so the same request fetches again.
            _, _, cov = mod.mine_gmail_sent(8, cache, refresh=False, now_ms=4_000)
            self.assertEqual(("gmail", 8, 5), (cov["source"], cov["messages_requested"], cov["messages_used"]))
            mod.mine_gmail_sent(8, cache, refresh=False, now_ms=5_000)
            self.assertEqual([2, 4, 8, 8], fetched)
            # Refresh picks up newly sent mail even when the cache covers the count.
            mod.mine_gmail_sent(3, cache, refresh=True, now_ms=6_000)
            self.assertEqual([2, 4, 8, 8, 3], fetched)
            self.assertEqual(3, len(json.loads(cache.read_text())["messages"]))

    def test_fetched_mail_is_used_without_asking_for_a_count(self):
        with tempfile.TemporaryDirectory() as temp, mock.patch.object(mod.subprocess, "run") as run:
            cache = Path(temp) / "gmail-sent-cache.json"
            self.assertEqual(0, mod.mine_gmail_sent(None, cache, refresh=False, now_ms=1)[2]["messages_used"])
            cache.write_text(json.dumps({"query": mod.GMAIL_SENT_QUERY, "fetched_at_ms": 1,
                                         "messages": [{"id": "m", "payload": {}, "snippet": "about glimmerbox"}]}))
            docs, _, coverage = mod.mine_gmail_sent(None, cache, refresh=False, now_ms=2)
            self.assertEqual((1, "cache", 1), (len(docs), coverage["source"], coverage["messages_used"]))
            run.assert_not_called()

    def test_typed_language_is_streamed_and_then_checked_by_its_hash(self):
        runs = []

        def fake_run(cmd, **kwargs):
            runs.append((cmd, kwargs.get("input")))
            return subprocess.CompletedProcess(cmd, 0, stdout="Result: Bundle[{ok=true}]", stderr="")

        with mock.patch.object(mod.subprocess, "run", fake_run), mock.patch.object(mod, "DEVICE", "serial1"):
            mod.push_typed_language(b"{}")
        (write, sent), (call, _) = runs
        self.assertEqual(["adb", "-s", "serial1", "shell", "-T"], write[:5])
        self.assertEqual(b"{}", sent)
        request = write[-1].rsplit("/", 1)[1]
        self.assertIn(f"request_id:s:{request}", call)
        self.assertIn(f"sha256:s:{hashlib.sha256(b'{}').hexdigest()}", call)

    def test_contacts_sync_carries_private_exclusions_to_the_device(self):
        calls = []

        def fake_call(method, extras=None):
            calls.append((method, extras))
            return "Result: Bundle[{ok=true}]"

        with mock.patch.object(mod, "adb_content_call", fake_call), \
                mock.patch.object(mod, "push_typed_language", lambda payload: "ok"):
            mod.apply_to_device(b"", [], sync_contacts=True, excluded=["Glorp", "O'Example"])
            mod.apply_to_device(b"", [], sync_contacts=True, excluded=[])
        self.assertEqual(("sync_contacts", [("exclude", "s", "Glorp,O'Example")]), calls[0])
        self.assertEqual(("sync_contacts", None), calls[2])

    def test_word_edits_only_touch_the_words_named(self):
        calls = []
        with mock.patch.object(mod, "adb_content_call", lambda *a: calls.append(a) or "ok=true"), \
                mock.patch.object(mod, "which_phone", return_value="serial1"), mock.patch.object(mod, "DEVICE", None):
            self.assertEqual(mod.main(["--remove-word", "typpo", "--remove-word", "wrnog", "--save-word", "Zorvexa"]), 0)
        self.assertEqual(calls, [("edit_words", [("remove", "s", "typpo,wrnog"), ("save", "s", "Zorvexa")])])


if __name__ == "__main__":
    unittest.main()
