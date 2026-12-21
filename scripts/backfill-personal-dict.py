#!/usr/bin/env python3
"""Backfill McPhee Keyboard's on-device personal dictionary and contact names from local typing corpora.

Reads local typing sources (PC telemetry SQLite, phone telemetry SQLite, and optionally sent Gmail
via the `gmail` CLI), filters out words already covered natively by bundled en-30k + Hunspell
en_US_2026 + common-names-en.txt, rejects likely typos via OSA-1 proximity and multi-session
corroboration, writes a private audit report under ~/.local/state/mcphee-personal-backfill/ (0600),
and with --apply imports accepted entries into the connected Android device via
PersonalKnowledgeSyncProvider (`adb shell content call`).
"""

from __future__ import annotations

import argparse
import base64
import collections
import email.utils
import json
import os
import re
import sqlite3
import stat
import subprocess
import sys
import unicodedata
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Set, Tuple

REPO_ROOT = Path(__file__).resolve().parent.parent
ASSETS_DIR = REPO_ROOT / "app" / "src" / "main" / "assets"
DEFAULT_PC_DB = Path.home() / ".local" / "share" / "mcphee-pc-telemetry" / "pc_telemetry.db"
DEFAULT_PHONE_DB = REPO_ROOT / "eval" / "data" / "latest.db"
DEFAULT_OUT_DIR = Path.home() / ".local" / "state" / "mcphee-personal-backfill"
SYNC_URI = "content://com.fuseki.mcpheekeyboard.personal_sync"

TOKEN_RE = re.compile(r"\b[A-Za-z][A-Za-z'\u2019]{1,23}\b")
URL_OR_EMAIL_RE = re.compile(
    r"https?://\S+|www\.\S+|\S+@\S+\.\S+|/[A-Za-z0-9_./-]{2,}|[A-Za-z0-9_]+(?:_[A-Za-z0-9_]+)+"
)
CODE_CAMEL_RE = re.compile(r"^[a-z]+[A-Z][A-Za-z]+$")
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

# Keyboard-mash and common chat typos that should never be imported as custom words.
BLOCKED_NONWORDS = frozenset({
    "asdf", "asdfg", "qwer", "qwert", "hjkl", "zxcv", "wasd", "hhhh", "haha",
    "hahaha", "ahahaha", "hehe", "hehehe", "lmao", "lmfao", "rofl", "omg",
    "idk", "imo", "imho", "tbh", "fyi", "btw", "brb", "afk", "ttyl",
    "teh", "taht", "thsi", "wiht", "adn", "jsut", "waht", "thier", "woudl",
    "coudl", "shoudl", "becuase", "definately", "realy", "probaly", "acutally",
    "keybaord", "dont", "cant", "wont", "didnt", "doesnt",
    "isnt", "arent", "wasnt", "werent", "havent", "hasnt", "hadnt", "wouldnt",
    "couldnt", "shouldnt", "thats", "whats", "heres", "theres", "youre",
    "theyre", "weve", "youve", "theyve", "ive", "youll", "theyll",
    "http", "https", "html", "json", "yaml", "toml", "null", "true", "false",
    "const", "println", "printf", "stdout", "stderr", "argv", "argc", "chmod",
    "mkdir", "rmdir", "grep", "rsync", "sudo", "bash", "zsh", "localhost",
})

# Common short ALL-CAPS acronyms allowed if genuinely used across sessions.
VOWELLESS_ACRONYMS_OK = frozenset({
    "adb", "apk", "api", "app", "aws", "cli", "cpu", "css", "csv", "db", "dns",
    "dpi", "dpx", "env", "fps", "git", "gpu", "gui", "http", "https", "ide",
    "ime", "ios", "ipc", "jpg", "jpeg", "jwt", "kb", "kbs", "lan", "llm",
    "llms", "mac", "mcp", "nas", "nvme", "ocr", "os", "pdf", "pdfs", "png",
    "pngs", "pr", "prs", "ram", "rgb", "rpc", "rss", "rtx", "sdk", "sgf",
    "sms", "sql", "ssd", "ssh", "ssl", "svg", "tcp", "tls", "tnas", "tts",
    "udp", "ui", "url", "urls", "usb", "ux", "vm", "vms", "vpn", "vps",
    "wal", "wav", "xml", "zram",
})


def fold_ascii(raw: str) -> str:
    norm = unicodedata.normalize("NFKD", raw.replace("\u2019", "'"))
    return "".join(ch for ch in norm if unicodedata.category(ch) not in ("Mn", "Me", "Mc"))


def has_vowel(word: str) -> bool:
    return any(c in "aeiouy" for c in word.lower())


def osa_dist_is_1(a: str, b: str) -> bool:
    """Fast exact check whether Optimal String Alignment distance between a and b is <= 1."""
    la, lb = len(a), len(b)
    if abs(la - lb) > 1:
        return False
    if a == b:
        return True
    if la == lb:
        diffs = [i for i in range(la) if a[i] != b[i]]
        if len(diffs) == 1:
            return True
        if len(diffs) == 2 and diffs[1] == diffs[0] + 1:
            i, j = diffs[0], diffs[1]
            return a[i] == b[j] and a[j] == b[i]
        return False
    # Insertion / deletion of 1 char
    short, long_ = (a, b) if la < lb else (b, a)
    i = j = 0
    skipped = False
    while i < len(short) and j < len(long_):
        if short[i] == long_[j]:
            i += 1
            j += 1
        elif not skipped:
            skipped = True
            j += 1
        else:
            return False
    return True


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
    no_suggest_flag = ""

    with aff_path.open("r", encoding="utf-8", errors="replace") as f:
        for line in f:
            parts = line.strip().split()
            if not parts:
                continue
            cmd = parts[0]
            if cmd == "NOSUGGEST" and len(parts) >= 2:
                no_suggest_flag = parts[1]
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
        elif w[0].isupper():
            cap_lower_words.add(w.lower())

    with dic_path.open("r", encoding="utf-8", errors="replace") as f:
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
            if no_suggest_flag and no_suggest_flag in flags:
                record(stem)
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
    if not dic.exists():
        aff = vendor_dir / "typo" / "en_US.aff"
        dic = vendor_dir / "typo" / "en_US.dic"
    hunspell_lower, hunspell_cap = load_hunspell_lowercase_words(aff, dic)

    names_lower: Set[str] = set()
    names_path = assets_dir / "names" / "common-names-en.txt"
    if names_path.exists():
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


def tokenize_clean_prose(text: str) -> List[str]:
    cleaned = URL_OR_EMAIL_RE.sub(" ", text)
    return [m.group(0).replace("\u2019", "'") for m in TOKEN_RE.finditer(cleaned)]


def mine_pc_telemetry(db_path: Path) -> List[Tuple[str, List[str]]]:
    if not db_path.exists():
        return []
    con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    docs: List[Tuple[str, List[str]]] = []
    try:
        rows = con.execute(
            "SELECT id, reconstructed_text FROM typing_sessions WHERE reconstructed_text IS NOT NULL"
        ).fetchall()
        for sid, text in rows:
            toks = tokenize_clean_prose(text)
            if toks:
                docs.append((f"pc:{sid}", toks))
    finally:
        con.close()
    return docs


def mine_phone_telemetry(db_path: Path) -> List[Tuple[str, List[str]]]:
    """Deduplicates phone texts by message_id so multi-edit sessions of one draft count once."""
    if not db_path.exists():
        return []
    con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    by_msg: Dict[str, str] = {}
    try:
        tables = {r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        if "draft_commits" in tables:
            for cid, mid, text in con.execute(
                "SELECT id, message_id, text FROM draft_commits WHERE text IS NOT NULL"
            ):
                key = f"msg:{mid}" if mid else f"commit:{cid}"
                if len(text) > len(by_msg.get(key, "")):
                    by_msg[key] = text
        if "typing_sessions" in tables:
            for sid, mid, text in con.execute(
                "SELECT id, message_id, final_text FROM typing_sessions WHERE final_text IS NOT NULL"
            ):
                key = f"msg:{mid}" if mid else f"sess:{sid}"
                if len(text) > len(by_msg.get(key, "")):
                    by_msg[key] = text
    finally:
        con.close()
    docs: List[Tuple[str, List[str]]] = []
    for key, text in by_msg.items():
        toks = tokenize_clean_prose(text)
        if toks:
            docs.append((f"phone:{key}", toks))
    return docs


def _decode_gmail_b64(data: str) -> str:
    if not data:
        return ""
    padded = data + "=" * ((4 - len(data) % 4) % 4)
    try:
        return base64.urlsafe_b64decode(padded.encode("ascii")).decode("utf-8", errors="replace")
    except Exception:
        return ""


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


def parse_gmail_messages(messages: List[dict]) -> Tuple[List[Tuple[str, List[str]]], List[str]]:
    """Extracts user-authored sent-mail prose tokens and To/Cc recipient display names."""
    docs: List[Tuple[str, List[str]]] = []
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
        toks = tokenize_clean_prose(own_text)
        if toks:
            docs.append((f"gmail:{mid}", toks))
    return docs, extract_contact_tokens(raw_names)


def mine_gmail_sent(max_messages: int, cache_path: Optional[Path] = None) -> Tuple[List[Tuple[str, List[str]]], List[str]]:
    """Reads sent emails via `gmail readonly read` (read-only) with private local cache (0600)."""
    if max_messages <= 0:
        return [], []
    if cache_path is not None and cache_path.exists():
        payload = json.loads(cache_path.read_text(encoding="utf-8"))
        messages = payload if isinstance(payload, list) else payload.get("messages", payload.get("results", []))
        return parse_gmail_messages(messages[:max_messages])
    cmd = ["gmail", "readonly", "read", "in:sent", "--max", str(max_messages), "--json"]
    proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if proc.returncode != 0:
        raise RuntimeError(f"gmail CLI failed (exit {proc.returncode}): {proc.stderr.strip()[:300]}")
    payload = json.loads(proc.stdout)
    if cache_path is not None:
        cache_path.parent.mkdir(parents=True, exist_ok=True)
        os.chmod(cache_path.parent, stat.S_IRWXU)
        cache_path.write_text(json.dumps(payload), encoding="utf-8")
        os.chmod(cache_path, stat.S_IRUSR | stat.S_IWUSR)
    messages = payload if isinstance(payload, list) else payload.get("messages", payload.get("results", []))
    return parse_gmail_messages(messages)


def classify_candidates(
    pc_docs: List[Tuple[str, List[str]]],
    phone_docs: List[Tuple[str, List[str]]],
    gmail_docs: List[Tuple[str, List[str]]],
    gmail_recipient_names: List[str],
    en30k_list: List[str],
    hunspell_lower: Set[str],
    hunspell_cap: Set[str],
    common_names_lower: Set[str],
) -> Dict[str, object]:
    """Classifies mined tokens into clean custom_words, contact_names, and rejected audit records."""
    en30k_set = set(en30k_list)
    # Build length-bucketed top-10k English words for fast exact OSA<=1 typo rejection.
    top_common_by_len: Dict[int, List[str]] = collections.defaultdict(list)
    for w in en30k_list[:10_000]:
        if w in hunspell_lower and len(w) >= 3:
            top_common_by_len[len(w)].append(w)

    def near_common_word(low: str) -> Optional[str]:
        n = len(low)
        for cand_len in (n - 1, n, n + 1):
            for cw in top_common_by_len.get(cand_len, ()):
                if cw != low and osa_dist_is_1(low, cw):
                    return cw
        return None

    stats: Dict[str, dict] = {}

    def ingest(source: str, docs: List[Tuple[str, List[str]]]) -> None:
        for doc_id, toks in docs:
            seen_in_doc: Set[str] = set()
            for idx, tok in enumerate(toks):
                low = tok.lower()
                if len(low) < 2 or len(low) > 22:
                    continue
                st = stats.get(low)
                if st is None:
                    st = {
                        "total": 0,
                        "pc_docs": set(),
                        "phone_docs": set(),
                        "gmail_docs": set(),
                        "forms": collections.Counter(),
                        "mid_sentence_cap": 0,
                        "mid_sentence_lower": 0,
                    }
                    stats[low] = st
                st["total"] += 1
                st["forms"][tok] += 1
                if idx > 0:
                    if tok[0].isupper() and not tok.isupper():
                        st["mid_sentence_cap"] += 1
                    elif tok.islower():
                        st["mid_sentence_lower"] += 1
                if low not in seen_in_doc:
                    seen_in_doc.add(low)
                    st[f"{source}_docs"].add(doc_id)

    ingest("pc", pc_docs)
    ingest("phone", phone_docs)
    ingest("gmail", gmail_docs)

    custom_words: List[Tuple[str, dict]] = []
    contact_names: Dict[str, dict] = {}
    rejected: List[Tuple[str, str, dict]] = []

    # 1. Seed contact_names from Gmail To/Cc display names (skipping standard lowercase English words
    #    unless the user explicitly emailed them — TapWordSuggester still guards standard lowercase words).
    for name in gmail_recipient_names:
        low = name.lower()
        if low in hunspell_lower and low not in common_names_lower:
            continue
        contact_names[low] = {
            "display": name,
            "source": "gmail_recipient",
            "pc_docs": len(stats.get(low, {}).get("pc_docs", ())),
            "gmail_docs": len(stats.get(low, {}).get("gmail_docs", ())),
        }

    # 2. Evaluate prose tokens across PC, phone, and sent Gmail.
    for low, st in sorted(stats.items()):
        pc_n = len(st["pc_docs"])
        ph_n = len(st["phone_docs"])
        gm_n = len(st["gmail_docs"])
        clean_n = pc_n + gm_n
        total_docs = pc_n + ph_n + gm_n
        top_form, _ = st["forms"].most_common(1)[0]
        meta = {
            "display": top_form,
            "total": st["total"],
            "pc_docs": pc_n,
            "phone_docs": ph_n,
            "gmail_docs": gm_n,
        }

        if low in BLOCKED_NONWORDS:
            if total_docs >= 2:
                rejected.append((low, "blocked_nonword", meta))
            continue

        # Apostrophe tokens: ignore regular possessives/contractions unless a known name.
        if "'" in low:
            continue

        # Already covered natively by bundled en_US_2026 Hunspell (5+ chars) or en-30k (including proper nouns like California, Linux, Tuesday).
        if low in hunspell_lower and (len(low) >= 5 or low in en30k_set):
            continue
        if low in en30k_set and low in hunspell_cap:
            continue

        # Bundled person names actively used in sent mail or PC typing -> promote to contact_names tier
        # so Ernest's real people outrank generic Census names (never polluting custom_words).
        if low in common_names_lower:
            if (gm_n >= 2 or (pc_n >= 3 and st["mid_sentence_cap"] >= st["mid_sentence_lower"])) and low not in hunspell_lower:
                canon = top_form if top_form[0].isupper() else low.capitalize()
                if low not in contact_names:
                    contact_names[low] = {
                        "display": canon,
                        "source": "active_corpus_name",
                        "pc_docs": pc_n,
                        "gmail_docs": gm_n,
                    }
            continue

        # Require solid multi-session corroboration:
        # - >= 2 distinct sent emails, OR
        # - >= 3 distinct PC sessions, OR
        # - >= 2 across clean sources (PC + Gmail) plus phone presence, OR
        # - >= 5 distinct phone sessions (strict because phone typing has high experimental typo noise).
        corroborated = (
            gm_n >= 2
            or pc_n >= 3
            or (clean_n >= 2 and total_docs >= 3)
            or (ph_n >= 5 and clean_n >= 1)
        )
        if not corroborated:
            if total_docs >= 3:
                rejected.append((low, "insufficient_clean_corroboration", meta))
            continue

        # Reject length < 3 unless it is an explicit known tech acronym.
        if len(low) < 3 and low not in VOWELLESS_ACRONYMS_OK:
            rejected.append((low, "too_short", meta))
            continue

        # Reject code-only camelCase identifiers and repeated-char mashing.
        if CODE_CAMEL_RE.match(top_form):
            rejected.append((low, "camel_case_identifier", meta))
            continue
        if REPEATED_CHAR_RE.search(low):
            rejected.append((low, "repeated_chars", meta))
            continue

        # Require vowel unless explicit tech acronym.
        if not has_vowel(low) and low not in VOWELLESS_ACRONYMS_OK:
            rejected.append((low, "no_vowel", meta))
            continue

        # Strong typo guard: reject words edit-1 away from top-10k English words unless strongly
        # corroborated across clean sources as a deliberate proper/technical term.
        near = near_common_word(low)
        is_consistently_capped = st["mid_sentence_cap"] >= 2 and st["mid_sentence_cap"] > st["mid_sentence_lower"] * 2
        if near is not None:
            is_known_acronym = low in VOWELLESS_ACRONYMS_OK
            strong_proper = is_consistently_capped and clean_n >= 3
            strong_domain = (gm_n >= 3 or pc_n >= 6) and low not in BLOCKED_NONWORDS and len(low) >= 5
            if not (is_known_acronym or strong_proper or strong_domain):
                rejected.append((low, f"edit1_near_{near}", meta))
                continue

        # Choose clean canonical display form:
        # - All-caps known acronym -> keep uppercase if majority uppercase (e.g. GPU, ADB, NAS, LLM)
        # - Consistently Title-Cased mid-sentence -> Title Case (or mixed-case brand like McPhee)
        # - Otherwise lowercase so sentence-start auto-cap and normal casing work naturally.
        if low in VOWELLESS_ACRONYMS_OK and top_form.isupper():
            display = top_form
        elif is_consistently_capped or (low in hunspell_cap and top_form[0].isupper()):
            display = top_form
        else:
            display = low

        # If a token is consistently Title-Cased mid-sentence, absent from Hunspell & acronyms,
        # and looks like an uncommon personal surname/first name (capitalized in Gmail/PC, not tech),
        # keep it in custom_words only if lowercase or tech; wait — proper names from Gmail headers
        # already went to contact_names above, while domain/project/place words go to custom_words.
        meta["display"] = display
        custom_words.append((display, meta))

    custom_words.sort(key=lambda item: (-(item[1]["gmail_docs"] * 3 + item[1]["pc_docs"] * 2 + item[1]["phone_docs"]), item[0].lower()))
    contact_list = sorted(contact_names.values(), key=lambda item: item["display"].lower())
    rejected.sort(key=lambda item: (-(item[2]["gmail_docs"] + item[2]["pc_docs"] + item[2]["phone_docs"]), item[0]))

    return {
        "custom_words": [{"word": w, **m} for w, m in custom_words],
        "contact_names": contact_list,
        "rejected_sample": [{"word": w, "reason": r, **m} for w, r, m in rejected[:200]],
        "summary": {
            "pc_docs": len(pc_docs),
            "phone_docs": len(phone_docs),
            "gmail_docs": len(gmail_docs),
            "gmail_recipient_names": len(gmail_recipient_names),
            "custom_words_selected": len(custom_words),
            "contact_names_selected": len(contact_list),
            "rejected_count": len(rejected),
        },
    }


def adb_content_call(method: str, extras: Optional[List[Tuple[str, str, str]]] = None) -> str:
    cmd = ["adb", "shell", "content", "call", "--uri", SYNC_URI, "--method", method]
    if extras:
        for key, typ, val in extras:
            cmd.extend(["--extra", f"{key}:{typ}:{val}"])
    proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if proc.returncode != 0:
        raise RuntimeError(f"adb content call {method} failed: {proc.stderr.strip() or proc.stdout.strip()}")
    return proc.stdout.strip()


def apply_to_device(custom_words: List[str], contact_names: List[str], sync_contacts: bool) -> Dict[str, str]:
    results: Dict[str, str] = {}
    batch_size = 150
    for i in range(0, max(1, len(custom_words)), batch_size):
        chunk = custom_words[i:i + batch_size]
        if not chunk:
            break
        results[f"custom_batch_{i // batch_size}"] = adb_content_call(
            "import_words", [("custom_words", "s", ",".join(chunk))]
        )
    for i in range(0, max(1, len(contact_names)), batch_size):
        chunk = contact_names[i:i + batch_size]
        if not chunk:
            break
        results[f"contact_batch_{i // batch_size}"] = adb_content_call(
            "import_words", [("contact_names", "s", ",".join(chunk))]
        )
    if sync_contacts:
        results["sync_contacts"] = adb_content_call("sync_contacts")
    results["final_summary"] = adb_content_call("summary")
    return results


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Backfill McPhee Keyboard personal dictionary from local corpora.")
    parser.add_argument("--pc-db", type=Path, default=DEFAULT_PC_DB, help="PC telemetry SQLite path")
    parser.add_argument("--phone-db", type=Path, default=DEFAULT_PHONE_DB, help="Phone telemetry SQLite path")
    parser.add_argument("--gmail-sent-max", type=int, default=0, help="Read up to N recent sent Gmail messages (0=skip)")
    parser.add_argument("--out-dir", type=Path, default=DEFAULT_OUT_DIR, help="Private staging directory (0600)")
    parser.add_argument("--sync-contacts", action="store_true", help="Also invoke on-device Android Contacts sync")
    parser.add_argument("--apply", action="store_true", help="Import selected entries into connected Android device")
    args = parser.parse_args(argv)

    en30k, hunspell_lower, hunspell_cap, common_names_lower = load_bundled_dictionaries(ASSETS_DIR)
    pc_docs = mine_pc_telemetry(args.pc_db)
    phone_docs = mine_phone_telemetry(args.phone_db)
    gmail_cache = args.out_dir / "gmail-sent-cache.json"
    gmail_docs, gmail_recipients = mine_gmail_sent(args.gmail_sent_max, cache_path=gmail_cache)

    plan = classify_candidates(
        pc_docs=pc_docs,
        phone_docs=phone_docs,
        gmail_docs=gmail_docs,
        gmail_recipient_names=gmail_recipients,
        en30k_list=en30k,
        hunspell_lower=hunspell_lower,
        hunspell_cap=hunspell_cap,
        common_names_lower=common_names_lower,
    )

    args.out_dir.mkdir(parents=True, exist_ok=True)
    os.chmod(args.out_dir, stat.S_IRWXU)
    plan_path = args.out_dir / "latest-plan.json"
    with plan_path.open("w", encoding="utf-8") as f:
        json.dump(plan, f, indent=2, ensure_ascii=False)
    os.chmod(plan_path, stat.S_IRUSR | stat.S_IWUSR)

    summary = plan["summary"]
    print(json.dumps(summary, indent=2))
    print(f"Private audit written to: {plan_path} (mode 0600)")

    if args.apply:
        custom_list = [row["word"] for row in plan["custom_words"]]
        contact_list = [row["display"] for row in plan["contact_names"]]
        res = apply_to_device(custom_list, contact_list, sync_contacts=args.sync_contacts)
        print("DEVICE_SYNC_RESULT:")
        print(json.dumps(res, indent=2))
    else:
        print("Dry run only. Pass --apply to import into the connected Android device.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
