#!/usr/bin/env python3
"""
Optimizes lower-right right-thumb merged-key layouts (C16, C15, C14) jointly for:
  1. Decoding accuracy (unigram + en-bigrams top-1 & top-3 on Ernest's real corpus)
  2. Low same-key consecutive bigram rate (avoiding e-r / t-h / i-n double-taps)
  3. Right-thumb lower-right biomechanics on Pixel 9 Pro XL (low avg_y, high avg_x,
     minimal Row 0 & far-left strain, and short inter-key thumb travel in mm).
"""
import json
import math
import os
import random
import re
import sqlite3
from collections import Counter, defaultdict

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
VOWELS = ["a", "e", "i", "o", "u"]
CONSONANTS = [c for c in "abcdefghijklmnopqrstuvwxyz" if c not in VOWELS]


def load_assets():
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

    db_path = os.path.join(ROOT, "eval/data/latest.db")
    con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    texts = [
        r[0]
        for r in con.execute(
            "SELECT final_text FROM typing_sessions WHERE final_text IS NOT NULL AND length(final_text) > 0"
        ).fetchall()
    ]
    con.close()

    word_freq = Counter()
    letter_freq = Counter()
    char_bg = Counter()
    word_start = Counter()
    word_end = Counter()
    sentences = []
    for t in texts:
        for sent in re.split(r"[.!?\n]+", t):
            toks = [w for w in re.findall(r"[a-zA-Z]+", sent.lower()) if w in word_rank]
            if toks:
                sentences.append(toks)
                for w in toks:
                    word_freq[w] += 1
                    word_start[w[0]] += 1
                    word_end[w[-1]] += 1
                    for ch in w:
                        letter_freq[ch] += 1
                    for a, b in zip(w, w[1:]):
                        char_bg[(a, b)] += 1

    return en30k, word_rank, bigrams, word_freq, letter_freq, char_bg, word_start, word_end, sentences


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
            bg_tot += 1
            cands = buckets[tuple(ch2k[c] for c in w)]
            if len(cands) == 1:
                pred = cands[0]
            else:
                best_w = cands[0]
                best_sc = 1e9
                for cw in cands[:8]:
                    r = word_rank.get(cw, 25000)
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
    # Full exact unigram set (top 10,000 + all Ernest words) sorted by rank ASC so first seen per signature wins.
    active_words = sorted(set(eval_vocab[:10000]) | set(word_freq.keys()), key=lambda w: word_rank[w])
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
    Empirical single right-thumb strain model on 70.8mm wide Pixel 9 Pro XL
    (normalized x in [0,1] left->right, y in [0,1] top->bottom; letter rows at y=0.13, 0.36, 0.59).
    Optimal comfort arc sits at x ~ 0.62, y ~ 0.52 (Row 1-2 center-right).
    Strongly penalizes top row (y=0.13) and far-left reach (x<0.30).
    """
    dx = (x - 0.64)
    dy = (y - 0.54)
    # Reaching left (dx < 0) and reaching high (dy < 0) are much harder for a right thumb
    left_pen = (1.65 * abs(dx)) ** 2 if dx < 0 else (1.05 * dx) ** 2
    high_pen = (1.85 * abs(dy)) ** 2 if dy < 0 else (0.9 * dy) ** 2
    return math.sqrt(left_pen + high_pen)


def optimize_spatial_placement(groups, slots, space_xy, letter_freq, char_bg, word_start, word_end):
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

    # Pixel 9 Pro XL physical dimensions: width ~ 70.8 mm, 4-row keyboard height ~ 52 mm
    W_MM, H_MM = 70.8, 52.0

    def dist_mm(p1, p2):
        return math.hypot((p1[0] - p2[0]) * W_MM, (p1[1] - p2[1]) * H_MM)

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


def ergonomics_report(name, placed_slots, space_xy, letter_freq, char_bg, word_start, word_end):
    """placed_slots: list of (group_str, row, col, x, y)"""
    W_MM, H_MM = 70.8, 52.0
    ch_pos = {}
    row_share = Counter()
    total_l = sum(letter_freq.values())
    wx = wy = 0.0
    strain_sum = 0.0
    for g, r, c, x, y in placed_slots:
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
        trav += cnt * math.hypot((p1[0] - p2[0]) * W_MM, (p1[1] - p2[1]) * H_MM)
        trans += cnt
    for ch, cnt in word_start.items():
        p = ch_pos[ch]
        trav += cnt * math.hypot((p[0] - space_xy[0]) * W_MM, (p[1] - space_xy[1]) * H_MM)
        trans += cnt
    for ch, cnt in word_end.items():
        p = ch_pos[ch]
        trav += cnt * math.hypot((p[0] - space_xy[0]) * W_MM, (p[1] - space_xy[1]) * H_MM)
        trans += cnt
    mean_mm = trav / trans
    r0 = 100.0 * row_share[0] / total_l
    r1 = 100.0 * row_share[1] / total_l
    r2 = 100.0 * row_share[2] / total_l
    print(
        f"  {name:22s} | centroid=({avg_x:.3f}, {avg_y:.3f}) | R0/R1/R2={r0:4.1f}%/{r1:4.1f}%/{r2:4.1f}% | travel={mean_mm:5.2f}mm | strain={avg_strain:.3f}"
    )


def main():
    en30k, word_rank, bigrams, word_freq, letter_freq, char_bg, word_start, word_end, sentences = load_assets()
    eval_vocab = list(set(list(word_rank.keys())[:15000]) | set(word_freq.keys()))
    eval_vocab.sort(key=lambda w: word_rank.get(w, 999999))
    print(f"Loaded {len(word_rank)} vocab, {len(bigrams)} bigrams, {sum(word_freq.values())} Ernest tokens\n")

    # 1. Benchmark C16 Astra baseline (exact current geometry)
    astra_placed = [
        ("eqrw", 0, 0, 0.10, 0.13),
        ("t", 0, 1, 0.31, 0.13),
        ("huy", 0, 2, 0.51, 0.13),
        ("kop", 0, 3, 0.72, 0.13),
        ("acxz", 1, 0, 0.09, 0.35),
        ("s", 1, 1, 0.27, 0.35),
        ("bdf", 1, 2, 0.46, 0.35),
        ("gijv", 1, 3, 0.64, 0.35),
        ("n", 2, 2, 0.37, 0.58),
        ("lm", 2, 3, 0.59, 0.58),
    ]
    astra_res = evaluate_partition([p[0] for p in astra_placed], eval_vocab, word_rank, bigrams, word_freq, char_bg, sentences)
    print("=== Baseline: C16 Astra (Current) ===")
    print(f"  Accuracy: uni_top1={astra_res['u_top1_acc']:.2f}%  bg_top1={astra_res['bg_top1_acc']:.2f}%  top3={astra_res['u_top3_acc']:.2f}%  same_key_bg={astra_res['same_key_pct']:.2f}%")
    print(f"  Top bg collisions: {astra_res['top_bg_collisions']}")
    ergonomics_report("C16 Astra (current)", astra_placed, (0.46, 0.84), letter_freq, char_bg, word_start, word_end)

    # 2. Define lower-right ergonomic 10-key grid (3/4/3 letters, left utility rail + Row 2 right Backspace):
    # Row 0: [?] (0.85) | [Del] (0.95) | [L0] (1.10) | [L1] (1.10) | [L2] (1.10)  -> total 5.10
    # Row 1: [,] (0.85) | [L3] (1.05)  | [L4] (1.05) | [L5] (1.05) | [L6] (1.10)  -> total 5.10
    # Row 2: [.] (0.85) | [L7] (1.05)  | [L8] (1.05) | [L9] (1.05) | [⌫]  (1.10)  -> total 5.10
    # Row 3: [?123](0.90) | [Shift](0.90) | [Space](2.45) | [←](0.75) | [→](0.75) | [↵](0.95) -> Space center ~ 0.45..0.55
    # Wait: put [←] [→] on the LEFT of Space so Space shifts RIGHT to x=0.58!
    # Row 3: [?123](0.85) | [←](0.70) | [→](0.70) | [Shift](0.85) | [Space](2.25) | [↵](0.95) -> total 6.30 -> Space x = (3.10 + 1.125)/6.30 = 0.67!
    def row_centers(widths, y):
        tot = sum(widths)
        x = 0.0
        out = []
        for w in widths:
            out.append(((x + w / 2.0) / tot, y))
            x += w
        return out

    r0_10 = row_centers([0.85, 0.95, 1.10, 1.10, 1.10], 0.13)
    r1_10 = row_centers([0.85, 1.05, 1.05, 1.05, 1.10], 0.36)
    r2_10 = row_centers([0.85, 1.05, 1.05, 1.05, 1.10], 0.59)
    slots_10 = [
        (0, 2, r0_10[2][0], r0_10[2][1]),
        (0, 3, r0_10[3][0], r0_10[3][1]),
        (0, 4, r0_10[4][0], r0_10[4][1]),
        (1, 1, r1_10[1][0], r1_10[1][1]),
        (1, 2, r1_10[2][0], r1_10[2][1]),
        (1, 3, r1_10[3][0], r1_10[3][1]),
        (1, 4, r1_10[4][0], r1_10[4][1]),
        (2, 1, r2_10[1][0], r2_10[1][1]),
        (2, 2, r2_10[2][0], r2_10[2][1]),
        (2, 3, r2_10[3][0], r2_10[3][1]),
    ]
    space_right_xy = (0.63, 0.84)

    # Also 11-key lower-right grid (3/4/4 letters, max 3 letters/key!):
    # Row 0: [?] (0.80) | [Del] (0.90) | [L0] (1.10) | [L1] (1.10) | [L2] (1.10)
    # Row 1: [,] (0.80) | [L3] (1.05) | [L4] (1.05) | [L5] (1.05) | [L6] (1.05)
    # Row 2: [.] (0.70) | [L7] (0.95) | [L8] (0.95) | [L9] (0.95) | [L10] (0.95) | [⌫] (1.00)
    r0_11 = row_centers([0.80, 0.90, 1.10, 1.10, 1.10], 0.13)
    r1_11 = row_centers([0.80, 1.05, 1.05, 1.05, 1.05], 0.36)
    r2_11 = row_centers([0.70, 0.95, 0.95, 0.95, 0.95, 1.00], 0.59)
    slots_11 = [
        (0, 2, r0_11[2][0], r0_11[2][1]),
        (0, 3, r0_11[3][0], r0_11[3][1]),
        (0, 4, r0_11[4][0], r0_11[4][1]),
        (1, 1, r1_11[1][0], r1_11[1][1]),
        (1, 2, r1_11[2][0], r1_11[2][1]),
        (1, 3, r1_11[3][0], r1_11[3][1]),
        (1, 4, r1_11[4][0], r1_11[4][1]),
        (2, 1, r2_11[1][0], r2_11[1][1]),
        (2, 2, r2_11[2][0], r2_11[2][1]),
        (2, 3, r2_11[3][0], r2_11[3][1]),
        (2, 4, r2_11[4][0], r2_11[4][1]),
    ]

    # 3. Evaluate QWERTY-familiar groups lowered into slots_10 (C16 Low-Q):
    # Row 0 (top, rare/secondary): [?] [Del] [bdf] [n] [lm]  (wait - keep left-to-right QWERTY cols!)
    # Actually invert QWERTY rows vertically (Bottom -> Row 0, Middle -> Row 1, Top -> Row 2) + shift right!
    # Row 0: [?] [Del] [bdf] [n] [lm]
    # Row 1: [,] [acxz] [s] [gijv] [kop]
    # Row 2: [.] [eqrw] [t] [huy] [⌫]
    lowq_placed = [
        ("bdf", slots_10[0][0], slots_10[0][1], slots_10[0][2], slots_10[0][3]),
        ("n", slots_10[1][0], slots_10[1][1], slots_10[1][2], slots_10[1][3]),
        ("lm", slots_10[2][0], slots_10[2][1], slots_10[2][2], slots_10[2][3]),
        ("acxz", slots_10[3][0], slots_10[3][1], slots_10[3][2], slots_10[3][3]),
        ("s", slots_10[4][0], slots_10[4][1], slots_10[4][2], slots_10[4][3]),
        ("gijv", slots_10[5][0], slots_10[5][1], slots_10[5][2], slots_10[5][3]),
        ("kop", slots_10[6][0], slots_10[6][1], slots_10[6][2], slots_10[6][3]),
        ("eqrw", slots_10[7][0], slots_10[7][1], slots_10[7][2], slots_10[7][3]),
        ("t", slots_10[8][0], slots_10[8][1], slots_10[8][2], slots_10[8][3]),
        ("huy", slots_10[9][0], slots_10[9][1], slots_10[9][2], slots_10[9][3]),
    ]
    print("\n=== QWERTY-Familiar Lower-Right (C16 Low-Q) ===")
    ergonomics_report("C16 Low-Q (QWERTY)", lowq_placed, space_right_xy, letter_freq, char_bg, word_start, word_end)

    # 4. Optimize C16 Arc (10 keys, max 4/key) and C15 Arc (11 keys, max 3/key) from scratch!
    for label, K, max_cap, slots in [
        ("C16 Arc (10k, max4)", 10, 4, slots_10),
        ("C15 Arc (11k, max3)", 11, 3, slots_11),
    ]:
        print(f"\n=== Optimizing {label} ===")
        grps = optimize_partition(K, max_cap, eval_vocab, word_rank, word_freq, letter_freq, char_bg, seeds=8, steps=2000)
        res = evaluate_partition(grps, eval_vocab, word_rank, bigrams, word_freq, char_bg, sentences)
        perm = optimize_spatial_placement(grps, slots, space_right_xy, letter_freq, char_bg, word_start, word_end)
        placed = [(grps[perm[si]], slots[si][0], slots[si][1], slots[si][2], slots[si][3]) for si in range(K)]
        print(f"  Accuracy: uni_top1={res['u_top1_acc']:.2f}%  bg_top1={res['bg_top1_acc']:.2f}%  top3={res['u_top3_acc']:.2f}%  same_key_bg={res['same_key_pct']:.2f}%")
        print(f"  Top bg collisions: {res['top_bg_collisions']}")
        ergonomics_report(label, placed, space_right_xy, letter_freq, char_bg, word_start, word_end)
        for row in [0, 1, 2]:
            row_keys = [(g, c) for g, r, c, _, _ in placed if r == row]
            row_keys.sort(key=lambda t: t[1])
            tot_l = sum(letter_freq.values())
            desc = " | ".join(f"{g.upper()}({100*sum(letter_freq[ch] for ch in g)/tot_l:.1f}%)" for g, _ in row_keys)
            print(f"    Row {row}: {desc}")


if __name__ == "__main__":
    main()
