#!/usr/bin/env python3
"""
Evaluates and optimizes merged-key layouts (C16, C15) for:
  1. Decoding accuracy, simulated: unigram + en-bigrams top-1 and top-3 over the user's real text.
  2. Same-key consecutive letter pairs (e-r / t-h / i-n double taps).
  3. Lower-right placement under an assumed right-thumb strain model, plus thumb travel in mm.

What it measures and what it assumes:
  - Key positions across a row, merged letter groups, the Space span and the letters-per-key limit
    come from the shipped designs in eval/layout-geometry.json (generated from KeyboardLayout.kt and
    checked by LayoutGeometryParityTest). Row heights on screen include margins and padding the
    manifest does not hold, so each row's vertical center and the keyboard's size in px are measured
    from the newest session that tapped every row on drawn (not adaptation-reshaped) keys of a design
    with the same row heights.
  - The corpus is the text entered in each phone session where that is known (word_evidence.session_texts),
    split by session start time: the earlier sessions train the optimizer, the later
    HELD_OUT_SHARE are only evaluated. Accuracy is reported on both. A shipped board's groups may
    have been chosen using the later sessions too (the Arc groups were), so only groups chosen with
    --optimize get an out-of-sample score.
  - Accuracy is a simulation: the decoder is a stand-in (word rank plus en-bigrams), not the app's
    TapWordSuggester; every press lands on the intended key; and the previous word is the true one
    even after a wrong prediction.
  - The strain model, the phone's width in mm and the strain/travel weighting are assumptions, not
    fitted to touch timing or misses.
"""
import argparse
import json
import math
import os
import random
import re
import sqlite3
import statistics
import sys
from collections import Counter, defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import word_evidence  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GEOMETRY_PATH = os.path.join(ROOT, "eval/layout-geometry.json")
VOWELS = ["a", "e", "i", "o", "u"]
CONSONANTS = [c for c in "abcdefghijklmnopqrstuvwxyz" if c not in VOWELS]
# Share of sessions, latest by start time, kept out of optimization and used only to evaluate.
HELD_OUT_SHARE = 0.2
# Assumed: the keyboard's width in mm, the phone's full screen width (Pixel 9 Pro XL).
W_MM = 70.8


def load_lexicon():
    with open(os.path.join(ROOT, "app/src/main/assets/mcphee/vendor/wordfreq/en-30k.txt")) as f:
        en30k = [line.strip().lower() for line in f if line.strip()]
    word_rank = {}
    for i, w in enumerate(en30k):
        if w.isalpha() and w not in word_rank:
            word_rank[w] = i

    bigrams = {}
    with open(os.path.join(ROOT, "app/src/main/assets/mcphee/vendor/wordfreq/en-bigrams.txt")) as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split()
            i1 = int(parts[0], 36)
            if i1 >= len(en30k):
                continue
            w1 = en30k[i1]
            for tok in parts[1:]:
                p = tok.split(":")
                if len(p) != 2:
                    continue
                i2 = int(p[0], 36)
                q = int(p[1], 36)
                if i2 < len(en30k):
                    bigrams[(w1, en30k[i2])] = q
    return en30k, word_rank, bigrams


def corpus_stats(texts, word_rank):
    """Counts over [texts]. A sentence keeps every token's position: an unknown word is None, so the
    words on either side of it are not taken for neighbors."""
    stats = {
        "word_freq": Counter(),
        "letter_freq": Counter(),
        "char_bg": Counter(),
        "word_start": Counter(),
        "word_end": Counter(),
        "sentences": [],
        "unknown_tokens": 0,
    }
    for t in texts:
        for sent in re.split(r"[.!?\n]+", t):
            toks = [w if w in word_rank else None for w in re.findall(r"[a-zA-Z]+", sent.lower())]
            if not any(toks):
                stats["unknown_tokens"] += len(toks)
                continue
            stats["sentences"].append(toks)
            for w in toks:
                if w is None:
                    stats["unknown_tokens"] += 1
                    continue
                stats["word_freq"][w] += 1
                stats["word_start"][w[0]] += 1
                stats["word_end"][w[-1]] += 1
                for ch in w:
                    stats["letter_freq"][ch] += 1
                for a, b in zip(w, w[1:]):
                    stats["char_bg"][(a, b)] += 1
    return stats


def load_corpus(word_rank, sessions):
    """(train, held_out, session counts) from the sessions whose entered text is known, oldest first:
    the latest HELD_OUT_SHARE of them is held out."""
    texts = [session.text for session in sessions if session.text is not None]
    cut = len(texts) - round(len(texts) * HELD_OUT_SHARE)
    return corpus_stats(texts[:cut], word_rank), corpus_stats(texts[cut:], word_rank), (cut, len(texts) - cut)


def load_manifest():
    with open(GEOMETRY_PATH) as f:
        return json.load(f)


def base_rectangle(mode, adapted_active):
    """Whether a tap recorded the key's drawn rectangle: visible adaptation, once active, records the
    reshaped key's bounds instead. Unknown adaptation (no `adapted_active`) counts as reshaped."""
    if mode in ("off", "invisible"):
        return True
    return mode in ("visible", "diagnostic") and adapted_active == 0


def measured_rows(db_path, manifest, row_heights):
    """Each row's vertical center as a fraction of the keyboard's height, the keyboard's size in px,
    and how many sessions drew it so, from the newest session that tapped every row of a design
    whose current revision has [row_heights]. A session runs one build, so the rows it records belong
    to one drawing of the keyboard; a design's older revisions and later redraws (the bottom row grew
    by its extra paint) show up as other rows. Taps count on the letter layout without a number row
    and on drawn rectangles only ([base_rectangle]). A session whose row shows two rectangles is
    left out."""
    current = {old: entry["currentLayoutId"] for old, entry in manifest["lineage"].items()}
    designs = manifest["designs"]
    con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    taps = con.execute(
        "SELECT session_id, qwerty_design, kb_width_px, kb_height_px, key_row, key_center_y, key_height_px, ts_ms, "
        "touch_adapt_mode, adapted_active FROM key_events "
        "WHERE kb_width_px > 0 AND kb_height_px > 0 AND key_row IS NOT NULL AND key_center_y IS NOT NULL "
        "AND key_height_px IS NOT NULL AND layout = 'QWERTY' AND coalesce(number_row, 0) = 0"
    ).fetchall()
    con.close()
    rects = defaultdict(lambda: defaultdict(set))
    last_tap = {}
    for session, design, w, h, r, cy, kh, ts, mode, active in taps:
        design_id = design if design in designs else current.get(design)
        if design_id not in designs or designs[design_id]["rowHeights"] != row_heights:
            continue
        if not base_rectangle(mode, active):
            continue
        key = (session, w, h)
        rects[key][r].add((cy, kh))
        last_tap[key] = max(last_tap.get(key, ts), ts)
    drawings = []
    for (session, w, h), rows in rects.items():
        if set(rows) != set(range(len(row_heights))) or any(len(v) != 1 for v in rows.values()):
            continue
        drawings.append((last_tap[(session, w, h)], (w, h) + tuple(next(iter(rows[r])) for r in range(len(row_heights)))))
    if not drawings:
        raise ValueError(f"no session tapped every row of a design with row heights {row_heights} on drawn keys")
    newest = max(drawings)[1]
    w, h = newest[0], newest[1]
    return [cy / h for cy, _ in newest[2:]], (w, h), sum(1 for _, d in drawings if d == newest)


def load_board(manifest, design_id, row_centers):
    """A shipped design's letter keys as (letters, letter row, x, y) with x and y as fractions of the
    keyboard's width and height, its Space center, and its most letters on one key. [row_centers]
    are the rows' measured vertical centers, top to bottom, the Space row last."""
    d = manifest["designs"][design_id]
    width = d["rowWidth"]
    by_pos = defaultdict(list)
    for ch, (x, y) in d["keys"].items():
        by_pos[(x, y)].append(ch)
    letter_rows = sorted({y for (_, y) in by_pos})
    if len(d["rowHeights"]) != len(row_centers) or len(letter_rows) + 1 != len(row_centers):
        raise ValueError(
            f"{design_id}: expected {len(row_centers)} rows, letter rows then one Space row; "
            f"got {len(letter_rows)} letter rows of {len(d['rowHeights'])}"
        )
    keys = []
    for (x, y), letters in sorted(by_pos.items(), key=lambda kv: (kv[0][1], kv[0][0])):
        r = letter_rows.index(y)
        keys.append(("".join(sorted(letters)), r, x / width, row_centers[r]))
    spans = {tuple(v) for v in d["spaceBelowX"].values()}
    if len(spans) != 1:
        raise ValueError(f"{design_id}: expected one Space key under the letters, got spans {sorted(spans)}")
    lo, hi = spans.pop()
    space = ((lo + hi) / 2.0 / width, row_centers[-1])
    return keys, space, max(len(k[0]) for k in keys)


def evaluate_partition(groups, eval_vocab, word_rank, bigrams, word_freq, char_bg, sentences):
    ch2k = {}
    for ki, g in enumerate(groups):
        for ch in g:
            ch2k[ch] = ki
    assert len(ch2k) == 26

    buckets = defaultdict(list)
    for w in eval_vocab:
        buckets[tuple(ch2k[c] for c in w)].append(w)

    total_words = sum(word_freq.values())
    total_bg = sum(char_bg.values())
    u_top1_err = 0
    u_top3_err = 0
    coll_pairs = Counter()
    for w, cnt in word_freq.items():
        cands = buckets[tuple(ch2k[c] for c in w)]
        if cands[0] != w:
            u_top1_err += cnt
            coll_pairs[(cands[0], w)] += cnt
        if w not in cands[:3]:
            u_top3_err += cnt

    bg_top1_err = 0
    bg_tot = 0
    bg_colls = Counter()
    for s in sentences:
        prev = None
        for w in s:
            if w is None:
                prev = None
                continue
            bg_tot += 1
            cands = buckets[tuple(ch2k[c] for c in w)]
            if len(cands) == 1:
                pred = cands[0]
            else:
                best_w = cands[0]
                best_sc = 1e9
                for cw in cands:
                    r = word_rank[cw]
                    uni = math.log2(r + 12.0)
                    q = bigrams.get((prev, cw), 0) if prev else 0
                    bonus = max(0.0, (12.0 - q * 0.5) * 0.45) if q > 0 else 0.0
                    sc = uni - bonus
                    if sc < best_sc:
                        best_sc = sc
                        best_w = cw
                pred = best_w
            if pred != w:
                bg_top1_err += 1
                bg_colls[(pred, w)] += 1
            prev = w

    same_key_bg = sum(cnt for (a, b), cnt in char_bg.items() if a != b and ch2k[a] == ch2k[b])
    return {
        "u_top1_acc": 100.0 * (1.0 - u_top1_err / total_words),
        "u_top3_acc": 100.0 * (1.0 - u_top3_err / total_words),
        "bg_top1_acc": 100.0 * (1.0 - bg_top1_err / bg_tot),
        "same_key_pct": 100.0 * same_key_bg / total_bg,
        "top_bg_collisions": bg_colls.most_common(6),
    }


def optimize_partition(K, max_per_key, eval_vocab, word_rank, word_freq, letter_freq, char_bg, seeds=8, steps=2000):
    # The whole vocabulary, by rank, so the first word seen for a key sequence is the one offered.
    active_words = eval_vocab
    active_counts = [word_freq.get(w, 0) for w in active_words]
    joined_words = "\n".join(active_words)
    char_bg_idx = [(ord(a) - 97, ord(b) - 97, cnt) for (a, b), cnt in char_bg.items() if a != b]
    alphabet = "abcdefghijklmnopqrstuvwxyz"
    key_chars = "0123456789ABCDEF"[:K]

    def fast_cost(assign):
        trans = str.maketrans(alphabet, "".join(key_chars[assign[i]] for i in range(26)))
        sigs = joined_words.translate(trans).split("\n")
        seen = set()
        err = 0
        for sig, cnt in zip(sigs, active_counts):
            if sig in seen:
                if cnt:
                    err += cnt
            else:
                seen.add(sig)
        sk = 0
        for a, b, cnt in char_bg_idx:
            if assign[a] == assign[b]:
                sk += cnt
        return err + 0.14 * sk

    best_assign = None
    best_score = 1e18
    for seed in range(seeds):
        rng = random.Random(101 + seed * 997)
        assign = [0] * 26
        counts = [0] * K
        for vi, v in enumerate(VOWELS):
            assign[ord(v) - 97] = vi
            counts[vi] += 1
        cons = CONSONANTS[:]
        rng.shuffle(cons)
        for c in cons:
            avail = [k for k in range(K) if counts[k] < max_per_key]
            empties = [k for k in avail if counts[k] == 0]
            k = rng.choice(empties if empties else avail)
            assign[ord(c) - 97] = k
            counts[k] += 1

        cur = fast_cost(assign)
        if cur < best_score:
            best_score = cur
            best_assign = assign[:]
        for step in range(steps):
            temp = max(1.5, 180.0 * (1.0 - step / steps) ** 2)
            if rng.random() < 0.55:
                c = ord(rng.choice(CONSONANTS)) - 97
                old_k = assign[c]
                if counts[old_k] <= 1:
                    continue
                avail = [k for k in range(K) if k != old_k and counts[k] < max_per_key]
                if not avail:
                    continue
                new_k = rng.choice(avail)
                assign[c] = new_k
                counts[old_k] -= 1
                counts[new_k] += 1
                nxt = fast_cost(assign)
                if nxt <= cur or rng.random() < math.exp((cur - nxt) / temp):
                    cur = nxt
                    if cur < best_score:
                        best_score = cur
                        best_assign = assign[:]
                else:
                    assign[c] = old_k
                    counts[old_k] += 1
                    counts[new_k] -= 1
            else:
                c1 = ord(rng.choice(CONSONANTS)) - 97
                c2 = ord(rng.choice(CONSONANTS)) - 97
                if assign[c1] == assign[c2]:
                    continue
                assign[c1], assign[c2] = assign[c2], assign[c1]
                nxt = fast_cost(assign)
                if nxt <= cur or rng.random() < math.exp((cur - nxt) / temp):
                    cur = nxt
                    if cur < best_score:
                        best_score = cur
                        best_assign = assign[:]
                else:
                    assign[c1], assign[c2] = assign[c2], assign[c1]

    groups = ["" for _ in range(K)]
    for i in range(26):
        groups[best_assign[i]] += chr(97 + i)

    def sort_group(g):
        return "".join(sorted(g, key=lambda c: (0 if c in VOWELS else 1, -letter_freq[c])))

    groups = [sort_group(g) for g in groups]
    groups.sort(key=lambda g: -sum(letter_freq[c] for c in g))
    return groups


def slot_ergo_cost(x, y):
    """
    Assumed right-thumb strain model, not fitted to touch timing or misses (x in [0,1] left to right,
    y in [0,1] top to bottom of the keyboard). It assumes the most comfortable point at x 0.64,
    y 0.54, and reaching left or up costs more than reaching right or down.
    """
    dx = (x - 0.64)
    dy = (y - 0.54)
    # Reaching left (dx < 0) and reaching high (dy < 0) are much harder for a right thumb
    left_pen = (1.65 * abs(dx)) ** 2 if dx < 0 else (1.05 * dx) ** 2
    high_pen = (1.85 * abs(dy)) ** 2 if dy < 0 else (0.9 * dy) ** 2
    return math.sqrt(left_pen + high_pen)


def optimize_spatial_placement(groups, slots, space_xy, h_mm, letter_freq, char_bg, word_start, word_end):
    """
    Assigns K groups to K physical (row, col, x, y) slots via simulated annealing
    minimizing: weighted thumb-strain + weighted bigram travel (including Space transitions).
    """
    K = len(groups)
    assert len(slots) == K
    ch2g = {c: gi for gi, g in enumerate(groups) for c in g}
    g_freq = [sum(letter_freq[c] for c in g) for g in groups]
    g_bg = [[0] * K for _ in range(K)]
    for (a, b), cnt in char_bg.items():
        ga, gb = ch2g[a], ch2g[b]
        if ga != gb:
            g_bg[ga][gb] += cnt
    g_space = [sum(word_start[c] + word_end[c] for c in g) for g in groups]

    def dist_mm(p1, p2):
        return math.hypot((p1[0] - p2[0]) * W_MM, (p1[1] - p2[1]) * h_mm)

    slot_strain = [slot_ergo_cost(s[2], s[3]) for s in slots]
    slot_dist = [[dist_mm((slots[i][2], slots[i][3]), (slots[j][2], slots[j][3])) for j in range(K)] for i in range(K)]
    slot_space_dist = [dist_mm((slots[i][2], slots[i][3]), space_xy) for i in range(K)]

    total_l = sum(g_freq)
    total_trans = sum(sum(row) for row in g_bg) + sum(g_space)

    def cost(perm):
        # perm[slot_idx] = group_idx -> inv[group_idx] = slot_idx
        inv = [0] * K
        for si, gi in enumerate(perm):
            inv[gi] = si
        strain = sum(g_freq[gi] * slot_strain[inv[gi]] for gi in range(K)) / total_l
        travel = 0.0
        for g1 in range(K):
            s1 = inv[g1]
            row = g_bg[g1]
            for g2 in range(K):
                c = row[g2]
                if c:
                    travel += c * slot_dist[s1][inv[g2]]
            travel += g_space[g1] * slot_space_dist[s1]
        mean_travel_mm = travel / total_trans
        return strain * 22.0 + mean_travel_mm

    best_perm = list(range(K))
    best_c = cost(best_perm)
    for seed in range(25):
        rng = random.Random(7 + seed * 313)
        perm = list(range(K))
        rng.shuffle(perm)
        cur = cost(perm)
        for step in range(4000):
            temp = max(0.02, 4.0 * (1.0 - step / 4000.0) ** 2)
            i, j = rng.sample(range(K), 2)
            perm[i], perm[j] = perm[j], perm[i]
            nxt = cost(perm)
            if nxt <= cur or rng.random() < math.exp((cur - nxt) / temp):
                cur = nxt
                if cur < best_c:
                    best_c = cur
                    best_perm = perm[:]
            else:
                perm[i], perm[j] = perm[j], perm[i]
    return best_perm


def ergonomics_report(name, placed_slots, space_xy, h_mm, letter_freq, char_bg, word_start, word_end):
    """placed_slots: list of (group_str, row, x, y)"""
    ch_pos = {}
    row_share = Counter()
    total_l = sum(letter_freq.values())
    wx = wy = 0.0
    strain_sum = 0.0
    for g, r, x, y in placed_slots:
        gf = sum(letter_freq[ch] for ch in g)
        row_share[r] += gf
        wx += gf * x
        wy += gf * y
        strain_sum += gf * slot_ergo_cost(x, y)
        for ch in g:
            ch_pos[ch] = (x, y)
    avg_x = wx / total_l
    avg_y = wy / total_l
    avg_strain = strain_sum / total_l
    # Mean inter-key travel in mm (within words + Space transitions)
    trav = 0.0
    trans = 0
    for (a, b), cnt in char_bg.items():
        p1, p2 = ch_pos[a], ch_pos[b]
        trav += cnt * math.hypot((p1[0] - p2[0]) * W_MM, (p1[1] - p2[1]) * h_mm)
        trans += cnt
    for ch, cnt in word_start.items():
        p = ch_pos[ch]
        trav += cnt * math.hypot((p[0] - space_xy[0]) * W_MM, (p[1] - space_xy[1]) * h_mm)
        trans += cnt
    for ch, cnt in word_end.items():
        p = ch_pos[ch]
        trav += cnt * math.hypot((p[0] - space_xy[0]) * W_MM, (p[1] - space_xy[1]) * h_mm)
        trans += cnt
    mean_mm = trav / trans
    r0 = 100.0 * row_share[0] / total_l
    r1 = 100.0 * row_share[1] / total_l
    r2 = 100.0 * row_share[2] / total_l
    print(
        f"  {name:22s} | centroid=({avg_x:.3f}, {avg_y:.3f}) | R0/R1/R2={r0:4.1f}%/{r1:4.1f}%/{r2:4.1f}% | travel={mean_mm:5.2f}mm | assumed strain={avg_strain:.3f}"
    )


def report_accuracy(label, res):
    print(
        f"  {label:22s} uni_top1={res['u_top1_acc']:.2f}%  bg_top1={res['bg_top1_acc']:.2f}%  "
        f"top3={res['u_top3_acc']:.2f}%  same_key_bg={res['same_key_pct']:.2f}%"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--db", default=os.path.join(ROOT, "eval/data/latest.db"), help="pulled telemetry database")
    parser.add_argument(
        "--write-later-sentences",
        metavar="PATH",
        help="write the later sessions' sentences for ArcDecoderReplayTest (one per line, `_` for an unknown word) and stop",
    )
    parser.add_argument("--optimize", action="store_true", help="also search new letter groups on the shipped C16E and C15E key positions")
    args = parser.parse_args()

    en30k, word_rank, bigrams = load_lexicon()
    sessions = word_evidence.session_texts(args.db)
    print(word_evidence.describe_coverage(sessions))
    train, held_out, (n_train, n_held) = load_corpus(word_rank, sessions)
    if args.write_later_sentences:
        with open(args.write_later_sentences, "w") as f:
            for sent in held_out["sentences"]:
                f.write(" ".join(w if w is not None else "_" for w in sent) + "\n")
        known = sum(held_out["word_freq"].values())
        print(
            f"wrote {len(held_out['sentences'])} sentences of {n_held} later sessions to {args.write_later_sentences}: "
            f"{known} known words; {held_out['unknown_tokens']} outside the frequency list are not scored "
            f"(written as `_` inside sentences, left out with sentences that have no known word)"
        )
        return
    # Every board is judged against the same vocabulary: the bundled frequency list.
    eval_vocab = sorted(word_rank, key=word_rank.get)
    for name, st, n in (("earlier", train, n_train), ("later", held_out, n_held)):
        known = sum(st["word_freq"].values())
        print(f"{name} sessions: {n}, {known} known tokens, {st['unknown_tokens']} unknown tokens (not scored)")
    manifest = load_manifest()
    boards = [("C16 Astra", "compact_16_astra"), ("C15E Arc", "compact_15_arc"), ("C16E Arc", "compact_16_arc")]
    row_heights = manifest["designs"]["compact_16_arc"]["rowHeights"]
    for _, design_id in boards:
        if manifest["designs"][design_id]["rowHeights"] != row_heights:
            raise ValueError(f"{design_id}: row heights differ from compact_16_arc's {row_heights}")
    row_centers, (kb_w, kb_h), n_sessions = measured_rows(args.db, manifest, row_heights)
    h_mm = W_MM * kb_h / kb_w
    print(
        f"Keyboard with row heights {row_heights}, as the newest session drew it ({n_sessions} sessions alike): "
        f"{kb_w} x {kb_h} px, row centers "
        + ", ".join(f"{y:.3f}" for y in row_centers)
        + f" of its height; {W_MM} x {h_mm:.1f} mm (width assumed)"
    )
    print("Accuracy below is simulated: exact key presses, the true previous word as context.")
    print("Positions and travel use the later sessions' letters.\n")

    for label, design_id in boards:
        keys, space, max_per_key = load_board(manifest, design_id, row_centers)
        groups = [k[0] for k in keys]
        print(f"=== {label} ({design_id}): {len(keys)} keys, max {max_per_key} letters/key, Space x={space[0]:.3f} ===")
        print("  (shipped groups: they may have been chosen using the later sessions too)")
        for split_name, st in (("earlier", train), ("later", held_out)):
            report_accuracy(split_name, evaluate_partition(groups, eval_vocab, word_rank, bigrams, st["word_freq"], st["char_bg"], st["sentences"]))
        ergonomics_report(label, keys, space, h_mm, held_out["letter_freq"], held_out["char_bg"], held_out["word_start"], held_out["word_end"])

    if not args.optimize:
        return
    for label, design_id in (("C16E Arc slots", "compact_16_arc"), ("C15E Arc slots", "compact_15_arc")):
        keys, space, max_per_key = load_board(manifest, design_id, row_centers)
        K = len(keys)
        print(f"\n=== Optimizing groups on {label} ({K} keys, max {max_per_key}/key) from the earlier sessions ===")
        grps = optimize_partition(K, max_per_key, eval_vocab, word_rank, train["word_freq"], train["letter_freq"], train["char_bg"], seeds=8, steps=2000)
        perm = optimize_spatial_placement(grps, keys, space, h_mm, train["letter_freq"], train["char_bg"], train["word_start"], train["word_end"])
        placed = [(grps[perm[si]], keys[si][1], keys[si][2], keys[si][3]) for si in range(K)]
        for split_name, st in (("earlier (trained on)", train), ("later (held out)", held_out)):
            report_accuracy(split_name, evaluate_partition(grps, eval_vocab, word_rank, bigrams, st["word_freq"], st["char_bg"], st["sentences"]))
        ergonomics_report(label, placed, space, h_mm, held_out["letter_freq"], held_out["char_bg"], held_out["word_start"], held_out["word_end"])
        for row in sorted({k[1] for k in keys}):
            row_keys = sorted(((g, x) for g, r, x, _ in placed if r == row), key=lambda t: t[1])
            print(f"    Row {row}: " + " | ".join(g.upper() for g, _ in row_keys))


if __name__ == "__main__":
    main()
