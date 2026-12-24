#!/usr/bin/env python3
"""Unit tests for scripts/backfill-personal-dict.py using purely synthetic data."""

import base64
import collections
import hashlib
import importlib.util
import json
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

import word_evidence  # noqa: E402  (the script puts this folder on the path)
from test_word_evidence import PhoneDb, presses  # noqa: E402


def doc(doc_id, toks):
    """A hand-written document whose first token starts a sentence."""
    return (doc_id, toks, frozenset(i for i in [0] if toks and mod.automatic_capitals(toks[0], True, "sentences")))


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

        pc_docs = [
            doc("pc:1", ["testing", "fuseki", "mcphee", "tnas", "unplugged", "keybaord", "with", "Brian"]),
            doc("pc:2", ["deploying", "fuseki", "mcphee", "tnas", "keybaord", "with", "Brian"]),
            doc("pc:3", ["updated", "fuseki", "mcphee", "tnas", "with", "Brian"]),
        ]
        phone_docs = [
            doc("ph:1", ["fuseki", "shoudl", "typooo"]),
            doc("ph:2", ["shoudl", "typooo"]),
        ]
        gmail_docs = [
            doc("gm:1", ["Hi", "Sarah", "check", "tailscale", "and", "fuseki"]),
            doc("gm:2", ["Hi", "Sarah", "tailscale", "looks", "great"]),
        ]
        plan = mod.classify_candidates(
            pc_docs=pc_docs,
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
            return [(f"{prefix}:{i}", *mod.tokenize_clean_prose(t, caps)) for i, (t, caps) in enumerate(texts)]
        s = "sentences"
        pc = docs("pc", [("Done. Zorvexa works", s), ("We met. Zorvexa was there", s), ("I met Kelbrinx today", s),
                         ("and Kelbrinx too", s), ("McFlurb opened. McFlurb closed", s),
                         ("Later.\nMcFlurb again", s)])
        gmail = docs("gm", [("Hi.\nZorvexa is fine", s), ("with Kelbrinx again", s), ("McFlurb again", s)])
        phone = docs("ph", [("Notes On Quillonx", "words"), ("Quillonx Plans", "words"), ("the quillonx day", s)])
        plan = mod.classify_candidates(pc, phone, gmail, [], ["the"], {"the"}, set(), set())
        words = {r["word"].lower(): r["word"] for r in plan["custom_words"]}
        self.assertEqual("zorvexa", words["zorvexa"])
        self.assertEqual("Kelbrinx", words["kelbrinx"])
        self.assertEqual("McFlurb", words["mcflurb"])
        self.assertEqual("quillonx", words["quillonx"])

    def test_a_phone_document_is_the_text_entered_in_one_session(self):
        with tempfile.TemporaryDirectory() as temp:
            db = PhoneDb(Path(temp) / "synthetic.db")
            first = db.session("kept removed", presses("kept removed"))
            # The same message opened again: its first words were there already.
            db.session("kept removed later", presses(" later"))
            second = db.session("kept later", entered_text="Later", entered_text_basis="measured",
                                input_type=mod.TYPE_CLASS_TEXT | mod.TYPE_TEXT_FLAG_CAP_WORDS)
            db.session("...", presses("..."))
            db.con.close()
            sessions = word_evidence.session_texts(db.path)
            typed = mod.mine_phone_telemetry(sessions)
        # A field that capitalizes every word says nothing about the capital of `Later`.
        self.assertEqual([(f"phone:{first}", ["kept", "removed"], frozenset()),
                          (f"phone:{second}", ["Later"], frozenset({0}))], [t.doc for t in typed])
        self.assertEqual((sessions[0].started_at_ms, sessions[0].ended_at_ms), (typed[0].start_ms, typed[0].end_ms))

    def test_phone_evidence_typos_names_and_acronyms(self):
        vocabulary = (["design", "porter"], {"design", "porter", "same", "phrase", "the", "with", "hello"}, set(), set())
        # The same draft saved three times: one typing of each word, except where the text around it changed.
        phone = [doc(str(i), [context, "glimmerbox", other, "typoxz", "phrase", "teh"])
                 for i, (context, other) in enumerate([("new", "door"), ("our", "wall"), ("the", "roof")])]
        phone += [doc("d%d" % i, ["same", "designn", "phrase"]) for i in range(3)]
        pc = [doc("pc1", ["the", "Norter", "plx"]), doc("pc2", ["with", "norter", "plx"])]
        plan = mod.classify_candidates(pc, phone, [doc("gm1", ["hello", "Norter", "plx"])], [], *vocabulary)
        self.assertEqual({"Norter", "plx", "glimmerbox"},
                         {r["word"] for r in plan["custom_words"]} & {"Norter", "plx", "glimmerbox", "typoxz", "designn"})
        reasons = {r["word"]: r["reason"] for r in plan["rejected"]}
        self.assertEqual("too_few_uses", reasons["typoxz"])
        self.assertEqual("known_typo_or_noise", reasons["teh"])
        self.assertEqual("too_few_uses", reasons["designn"])

    def test_a_slip_from_a_more_frequent_word_is_rejected_even_when_typed_on_both_devices(self):
        ctx = ["alder", "birch", "cedar", "maple", "larch", "aspen", "rowan", "hazel"]
        pc = [doc(f"pc{i}", [c, "thread", "ok"]) for i, c in enumerate(ctx)]
        pc += [doc("pa", ["alder", "therad", "birch"]), doc("pb", ["cedar", "therad", "maple"])]
        phone = [doc("ph", ["larch", "therad", "aspen"])]
        # A word one letter from a dictionary word he does not type is his own word.
        pc += [doc("pc", ["rowan", "sparkline", "hazel"]), doc("pd", ["hazel", "sparkline", "rowan"])]
        plan = mod.classify_candidates(pc, phone, [], [], ["thread"], {"thread", "sparkling", *ctx}, set(), set())
        reasons = {r["word"]: r["reason"] for r in plan["rejected"]}
        self.assertEqual("slip_of_thread", reasons["therad"])
        self.assertIn("sparkline", {r["word"] for r in plan["custom_words"]})

    def test_the_broad_list_and_hand_corrections_decide_single_uses(self):
        once = [doc("ph", ["alder", "lifecycle", "birch", "zorvexa", "cedar", "borked", "maple"])]
        plan = mod.classify_candidates([], once, [], [], [], {"alder", "birch", "cedar", "maple"}, set(), set(),
                                       hand_corrections=collections.Counter({"borked": 1}),
                                       broad_list=frozenset({"lifecycle", "borked"}))
        self.assertEqual({"lifecycle"}, {r["word"] for r in plan["custom_words"]})
        reasons = {r["word"]: r["reason"] for r in plan["rejected"]}
        self.assertEqual("too_few_uses", reasons["zorvexa"])
        self.assertEqual("usually_corrected", reasons["borked"])

    def test_repeated_own_capitals_outweigh_a_frequent_neighbor(self):
        texts = ["the space here", "a space there", "one space now", "my space too", "big space yes",
                 "about SpaceX launches", "when SpaceX lands"]
        docs = [(f"pc{i}", *mod.tokenize_clean_prose(t, "sentences")) for i, t in enumerate(texts)]
        plan = mod.classify_candidates(docs, [], [], [], ["space"], {"space"}, set(), set())
        self.assertIn("SpaceX", {r["word"] for r in plan["custom_words"]})

    def test_a_word_alone_on_its_line_or_field_never_counts(self):
        with tempfile.TemporaryDirectory() as temp:
            db = Path(temp) / "pc.db"
            con = sqlite3.connect(db)
            con.execute("CREATE TABLE typing_sessions(id, started_at_us, ended_at_us, reconstructed_text)")
            con.execute("INSERT INTO typing_sessions VALUES (1, 5000, 9000, ?)",
                        ("open the door\nhunterpass\nsome user\thunterfield\t\nThen close it",))
            con.commit()
            con.close()
            (typed,) = mod.mine_pc_telemetry(db)
        self.assertEqual((5, 9), (typed.start_ms, typed.end_ms))
        self.assertEqual(["open", "the", "door", "some", "user", "Then", "close", "it"], typed.doc[1])
        self.assertEqual({5}, set(typed.doc[2]))

    def test_the_payload_holds_counts_of_accepted_words_only(self):
        docs = [doc("pc1", ["the", "glimmerbox", "opens", "qqtypo", "the", "glimmerbox"])]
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
        plan = mod.classify_candidates([], [], [], ["Glorp", "QXZ"], [], set(), set(), set(), decisions)
        self.assertEqual({"Teh", "QXZ"}, {r["word"] for r in plan["custom_words"]})
        self.assertEqual(["O'Example"], [r["display"] for r in plan["contact_names"]])
        self.assertEqual(["glorp"], [r["word"] for r in plan["rejected"]])
        self.assertTrue(all(r["total"] == 0 for r in plan["custom_words"]))

    def test_full_rejection_audit_and_keyboard_coverage(self):
        words = "Cupertino Palo alto Los Gatos SLO ADB SMS dumpsys OEM Tesla GPU grok Anthropic".split()
        words += "combinable autocompleter vibecoders lockin botlike calc doze slay gunk cron nav desc WIP pho".split()
        words += "GPT BTW FYI HTML SSH GitHub Kubernetes haha zram".split()
        noise = ["qzx" + a + b for a in "abcdefghijklmno" for b in "abcdefghijklmno"]
        plan = mod.classify_candidates([], [doc("ph", words + noise)], [], [],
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
        with mock.patch.object(mod, "adb_content_call", lambda *a: calls.append(a) or "ok=true"):
            self.assertEqual(mod.main(["--remove-word", "typpo", "--remove-word", "wrnog", "--save-word", "Zorvexa"]), 0)
        self.assertEqual(calls, [("edit_words", [("remove", "s", "typpo,wrnog"), ("save", "s", "Zorvexa")])])


if __name__ == "__main__":
    unittest.main()
