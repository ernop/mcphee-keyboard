#!/usr/bin/env python3
"""Unit tests for scripts/backfill-personal-dict.py using purely synthetic data."""

import base64
import importlib.util
import unittest
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parent / "backfill-personal-dict.py"
spec = importlib.util.spec_from_file_location("backfill_personal_dict", SCRIPT_PATH)
mod = importlib.util.module_from_spec(spec)
assert spec and spec.loader
spec.loader.exec_module(mod)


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
            ("pc:1", ["testing", "fuseki", "mcphee", "tnas", "unplugged", "keybaord", "with", "Brian"]),
            ("pc:2", ["deploying", "fuseki", "mcphee", "tnas", "keybaord", "with", "Brian"]),
            ("pc:3", ["updated", "fuseki", "mcphee", "tnas", "with", "Brian"]),
        ]
        phone_docs = [
            ("ph:1", ["fuseki", "shoudl", "typooo"]),
            ("ph:2", ["shoudl", "typooo"]),
        ]
        gmail_docs = [
            ("gm:1", ["Hi", "Sarah", "check", "tailscale", "and", "fuseki"]),
            ("gm:2", ["Hi", "Sarah", "tailscale", "looks", "great"]),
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


if __name__ == "__main__":
    unittest.main()
