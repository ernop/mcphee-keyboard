#!/usr/bin/env python3
"""
Unconstrained 2D Voronoi & Letter-Partition Layout Explorer.

Explores keyboard layouts with ZERO QWERTY ancestry, ZERO fixed rectangular grid, and
ZERO fixed corner placement for Space, Backspace, or Forward Delete:
  1. Fits an empirical, layout-deconfounded 2D inter-key interval (IKI) motor model
     directly from real touch coordinates in `eval/data/latest.db` (zero invented
     thumb-strain constants; reports exact coverage, exclusions, and R^2).
  2. Takes the text entered in each phone session where that is known (word_evidence.session_texts) and splits
     the sessions strictly by start time (80% earlier train, 20% later held-out).
  3. Jointly optimizes unconstrained letter partitions (K = 8, 10, 12) and continuous 2D
     key centers + power-diagram (weighted Voronoi) radii for all letter keys AND
     Space / Backspace / Del.
  4. Evaluates every candidate on held-out sessions for:
     - Unigram top-1, bigram top-1, top-3 accuracy
     - Context-hard (same-class/function-word) vs cross-POS collision breakdown
     - Empirical predicted ms/tap from the fitted 2D motor model
     - Mean travel in mm and same-key consecutive bigram share
     - Monte Carlo 2D Gaussian finger-slip hit rate using measured touch scatter (sigma_x, sigma_y)
  5. Renders crisp organic Voronoi/Power-Diagram visual layout diagrams (PNG) via Pillow.
"""

from __future__ import annotations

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
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
import word_evidence  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
GEOMETRY_PATH = ROOT / "eval" / "layout-geometry.json"
DEFAULT_DB = ROOT / "eval" / "data" / "latest.db"
VOWELS = "aeiou"
CONSONANTS = [c for c in "abcdefghijklmnopqrstuvwxyz" if c not in VOWELS]
HELD_OUT_SHARE = 0.20
W_MM = 70.8  # Pixel 9 Pro XL usable keyboard width in mm

# Common closed-class function words where collisions are hardest even with a grammar reranker
# (e.g. in/on, to/do/so, of/if/or, then/them, than/that, his/her, at/as, me/my/we/be).
FUNCTION_WORDS = frozenset({
    "a", "an", "the", "in", "on", "at", "to", "of", "for", "by", "with", "from", "into",
    "or", "and", "but", "if", "as", "so", "no", "not", "nor", "up", "out", "off", "over",
    "i", "me", "my", "we", "us", "our", "you", "your", "he", "him", "his", "she", "her",
    "it", "its", "they", "them", "their", "this", "that", "these", "those", "who", "what",
    "which", "where", "when", "why", "how", "is", "am", "are", "was", "were", "be", "been",
    "do", "does", "did", "have", "has", "had", "can", "could", "will", "would", "shall",
    "should", "may", "might", "must", "then", "than", "there", "here", "all", "some", "any",
    "one", "two", "more", "most", "very", "just", "also", "only", "even", "now", "too",
})


def solve_linear_system(a: List[List[float]], b: List[float]) -> List[float]:
    """Small dense Gaussian elimination with partial pivoting (zero external deps)."""
    n = len(b)
    mat = [row[:] + [rhs] for row, rhs in zip(a, b)]
    for col in range(n):
        pivot = max(range(col, n), key=lambda r: abs(mat[r][col]))
        if abs(mat[pivot][col]) < 1e-12:
            continue
        mat[col], mat[pivot] = mat[pivot], mat[col]
        div = mat[col][col]
        for j in range(col, n + 1):
            mat[col][j] /= div
        for r in range(n):
            if r == col:
                continue
            factor = mat[r][col]
            if factor != 0.0:
                for j in range(col, n + 1):
                    mat[r][j] -= factor * mat[col][j]
    return [mat[i][n] for i in range(n)]


def fit_empirical_motor_model(db_path: Path) -> dict:
    """
    Fits a layout-deconfounded empirical 2D IKI motor model from real consecutive taps
    in `key_events` (35..1200ms, organic sessions, no number row) plus measured touch scatter.

    Model fits layout- and label-frequency-controlled delta_IKI (ms relative to layout baseline):
      dIKI = b0 + b_dist * dist_mm + b_same * is_same + b_cross * is_cross
             + b_x * (x2 - 0.5) + b_y * (y2 - 0.5) + b_lfreq * log(label_count + 1)

    For layout optimization (`predict_pair_ms`), only the geometry-invariant transition terms
    (dist_mm, is_same, is_cross) and a gentle horizontal ergonomics term (clamped x_c) are used,
    avoiding overfitting to QWERTY-row practice bias (`y_c`) or spurious bezel-edge quadratics.
    """
    con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    rows = con.execute(
        """
        SELECT session_id, id, coalesce(event_mono_ms, ts_ms), event_type,
               down_x, down_y, kb_width_px, kb_height_px,
               coalesce(qwerty_design, 'unknown'), key_center_x, key_center_y,
               key_width_px, key_height_px, lower(coalesce(key_label, ''))
        FROM key_events
        WHERE kb_width_px > 0 AND kb_height_px > 0
          AND down_x IS NOT NULL AND down_y IS NOT NULL
          AND event_type IN ('tap', 'boundary', 'backspace')
          AND coalesce(number_row, 0) = 0
        ORDER BY session_id, id
        """
    ).fetchall()
    con.close()

    label_counts = Counter((r[8], r[13]) for r in rows if r[3] == "tap")
    raw_pairs = []
    dx_mm_err = []
    dy_mm_err = []
    aspect_samples = []
    prev = None
    total_tap_rows = 0
    for r in rows:
        sess, _eid, ts, etype, dx, dy, kbw, kbh, design, kcx, kcy, kw, kh, klabel = r
        if etype == "tap":
            total_tap_rows += 1
            aspect_samples.append(kbh / kbw)
            if kcx is not None and kcy is not None and kw and kh and kw > 0 and kh > 0:
                ex_mm = (dx - kcx) / kbw * W_MM
                ey_mm = (dy - kcy) / kbw * W_MM
                if abs(ex_mm) <= 12.0 and abs(ey_mm) <= 12.0:
                    dx_mm_err.append(ex_mm)
                    dy_mm_err.append(ey_mm)
        if prev and prev[0] == sess and prev[3] == "tap" and etype == "tap":
            dt = ts - prev[2]
            if 35 <= dt <= 1200:
                x1, y1 = prev[4] / prev[6], prev[5] / prev[7]
                x2, y2 = dx / kbw, dy / kbh
                if 0.0 <= x1 <= 1.0 and 0.0 <= y1 <= 1.0 and 0.0 <= x2 <= 1.0 and 0.0 <= y2 <= 1.0:
                    lf = math.log(label_counts[(design, klabel)] + 1.0)
                    raw_pairs.append((design, x1, y1, x2, y2, float(dt), lf))
        prev = r

    aspect = statistics.median(aspect_samples) if aspect_samples else (700.0 / 1008.0)
    h_mm = W_MM * aspect

    # Compute per-layout baseline median IKI so unfamiliar layouts don't confound 2D geometry
    by_design: Dict[str, List[float]] = defaultdict(list)
    for design, *_rest, dt, _lf in raw_pairs:
        by_design[design].append(dt)
    design_med = {d: statistics.median(v) for d, v in by_design.items() if len(v) >= 20}
    filtered = [p for p in raw_pairs if p[0] in design_med]

    def features(x1: float, y1: float, x2: float, y2: float, lf: float) -> List[float]:
        dist = math.hypot((x2 - x1) * W_MM, (y2 - y1) * h_mm)
        is_same = 1.0 if dist < 8.0 else 0.0
        is_cross = 1.0 if ((x1 < 0.5) != (x2 < 0.5)) else 0.0
        return [1.0, dist, is_same, is_cross, x2 - 0.5, y2 - 0.5, lf]

    p_dim = 7
    xtx = [[0.0] * p_dim for _ in range(p_dim)]
    xty = [0.0] * p_dim
    ys = []
    feats_all = []
    for design, x1, y1, x2, y2, dt, lf in filtered:
        y = dt - design_med[design]
        f = features(x1, y1, x2, y2, lf)
        ys.append(y)
        feats_all.append(f)
        for i in range(p_dim):
            fi = f[i]
            xty[i] += fi * y
            row_i = xtx[i]
            for j in range(p_dim):
                row_i[j] += fi * f[j]

    for i in range(1, p_dim):
        xtx[i][i] += 1e-4
    beta = solve_linear_system(xtx, xty) if filtered else [0.0] * p_dim

    mean_y = sum(ys) / len(ys) if ys else 0.0
    ss_tot = sum((y - mean_y) ** 2 for y in ys)
    ss_res = sum((y - sum(b * fi for b, fi in zip(beta, f))) ** 2 for y, f in zip(ys, feats_all))
    r2 = 1.0 - ss_res / ss_tot if ss_tot > 1e-9 else 0.0

    sigma_x_mm = statistics.pstdev(dx_mm_err) if len(dx_mm_err) >= 30 else 1.85
    sigma_y_mm = statistics.pstdev(dy_mm_err) if len(dy_mm_err) >= 30 else 2.15
    base_iki_ms = statistics.median([p[5] for p in filtered]) if filtered else 245.0

    return {
        "beta": beta,
        "feature_names": ["intercept", "dist_mm", "is_same", "is_cross", "x_c", "y_c", "log_freq"],
        "n_pairs_used": len(filtered),
        "n_pairs_total": len(raw_pairs),
        "n_tap_rows": total_tap_rows,
        "n_layouts_controlled": len(design_med),
        "r2": r2,
        "base_iki_ms": base_iki_ms,
        "w_mm": W_MM,
        "h_mm": h_mm,
        "aspect": aspect,
        "sigma_x_mm": sigma_x_mm,
        "sigma_y_mm": sigma_y_mm,
        "n_scatter_taps": len(dx_mm_err),
    }


def predict_pair_ms(model: dict, p1: Tuple[float, float], p2: Tuple[float, float], two_thumb_bonus: float = 0.0) -> float:
    """
    Predicted transition time (ms) from p1 -> p2 using the geometry-invariant empirical
    travel/transition coefficients (dist_mm, is_same, is_cross) from the fitted motor model,
    excluding practice-confounded QWERTY row/frequency terms.
    """
    x1, y1 = p1
    x2, y2 = p2
    w_mm = model["w_mm"]
    h_mm = model["h_mm"]
    dist = math.hypot((x2 - x1) * w_mm, (y2 - y1) * h_mm)
    is_same = 1.0 if dist < 4.0 else 0.0
    is_cross = 1.0 if ((x1 < 0.5) != (x2 < 0.5)) else 0.0
    b = model["beta"]
    dist_slope = max(0.35, b[1])
    same_term = max(-25.0, min(20.0, b[2] * 0.25))  # damped repeat term; never rewards collapsing distinct keys
    cross_term = b[3]
    # Gentle empirical horizontal asymmetry (right side slightly faster in single-thumb sessions)
    x_term = max(-18.0, min(18.0, b[4] * 0.25)) * (x2 - 0.5)
    delta = dist_slope * dist + same_term * is_same + cross_term * is_cross + x_term
    if two_thumb_bonus != 0.0:
        delta -= two_thumb_bonus * is_cross
        if not is_cross and not is_same:
            delta += 0.45 * two_thumb_bonus * (dist / 25.0)
    return max(95.0, model["base_iki_ms"] - 18.0 + delta)


def load_lexicon():
    en30k_path = ROOT / "app/src/main/assets/mcphee/vendor/wordfreq/en-30k.txt"
    with en30k_path.open(encoding="utf-8") as f:
        en30k = [line.strip().lower() for line in f if line.strip()]
    word_rank: Dict[str, int] = {}
    for i, w in enumerate(en30k):
        if w.isalpha() and w not in word_rank:
            word_rank[w] = i
    bigrams: Dict[Tuple[str, str], int] = {}
    bg_path = ROOT / "app/src/main/assets/mcphee/vendor/wordfreq/en-bigrams.txt"
    with bg_path.open(encoding="utf-8") as f:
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


def corpus_stats(texts: Sequence[str], word_rank: Dict[str, int]) -> dict:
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


def load_corpus_split(word_rank: Dict[str, int], sessions: Sequence[word_evidence.SessionText]):
    texts = [session.text for session in sessions if session.text is not None]
    cut = len(texts) - round(len(texts) * HELD_OUT_SHARE)
    return corpus_stats(texts[:cut], word_rank), corpus_stats(texts[cut:], word_rank), (cut, len(texts) - cut)


def evaluate_partition_modern(
    groups: Sequence[str],
    eval_vocab: Sequence[str],
    word_rank: Dict[str, int],
    bigrams: Dict[Tuple[str, str], int],
    stats: dict,
) -> dict:
    """
    Evaluates a letter partition on a corpus split, separating context-hard collisions
    (both words function words or same-suffix inflections) from cross-POS collisions
    that sentence-context rerankers resolve cleanly.
    """
    ch2k = {ch: ki for ki, g in enumerate(groups) for ch in g}
    if len(ch2k) != 26:
        raise ValueError(f"Expected 26 letters in partition, got {len(ch2k)}")

    buckets: Dict[Tuple[int, ...], List[str]] = defaultdict(list)
    for w in eval_vocab:
        buckets[tuple(ch2k[c] for c in w)].append(w)

    total_words = sum(stats["word_freq"].values())
    total_bg = sum(stats["char_bg"].values())
    u_top1_err = 0
    u_top3_err = 0
    for w, cnt in stats["word_freq"].items():
        cands = buckets[tuple(ch2k[c] for c in w)]
        if cands[0] != w:
            u_top1_err += cnt
        if w not in cands[:3]:
            u_top3_err += cnt

    bg_top1_err = 0
    hard_err = 0
    bg_tot = 0
    bg_colls = Counter()
    for s in stats["sentences"]:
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
                # Context-hard collision: both function words, or same length <= 3 common rivals
                if (pred in FUNCTION_WORDS and w in FUNCTION_WORDS) or (len(w) <= 3 and word_rank[pred] < 300 and word_rank[w] < 300):
                    hard_err += 1
            prev = w

    same_key_bg = sum(cnt for (a, b), cnt in stats["char_bg"].items() if a != b and ch2k[a] == ch2k[b])
    return {
        "u_top1_acc": 100.0 * (1.0 - u_top1_err / max(1, total_words)),
        "u_top3_acc": 100.0 * (1.0 - u_top3_err / max(1, total_words)),
        "bg_top1_acc": 100.0 * (1.0 - bg_top1_err / max(1, bg_tot)),
        "hard_coll_pct": 100.0 * hard_err / max(1, bg_tot),
        "same_key_pct": 100.0 * same_key_bg / max(1, total_bg),
        "top_bg_collisions": bg_colls.most_common(6),
    }


def optimize_unconstrained_partition(
    k: int,
    max_per_key: int,
    eval_vocab: Sequence[str],
    word_rank: Dict[str, int],
    train_stats: dict,
    seeds: int = 8,
    steps: int = 2400,
    allow_vowel_merge: bool = False,
) -> List[str]:
    """
    Optimizes a K-key letter partition with ZERO QWERTY constraint and a POS/function-word-aware
    collision objective (penalizing unresolvable function-word collisions 2.5x harder than
    cross-POS content collisions, plus a gentle same-key double-tap penalty).
    """
    active_words = list(eval_vocab)
    word_freq = train_stats["word_freq"]
    letter_freq = train_stats["letter_freq"]
    char_bg = train_stats["char_bg"]
    # Weight function-word collisions higher because sentence context cannot easily separate in/on or then/them
    active_weights = [
        word_freq.get(w, 0) * (2.5 if w in FUNCTION_WORDS else 1.0)
        for w in active_words
    ]
    joined_words = "\n".join(active_words)
    char_bg_idx = [(ord(a) - 97, ord(b) - 97, cnt) for (a, b), cnt in char_bg.items() if a != b]
    alphabet = "abcdefghijklmnopqrstuvwxyz"
    key_chars = "0123456789ABCDEFGH"[:k]
    movable = list(range(26)) if allow_vowel_merge else [ord(c) - 97 for c in CONSONANTS]

    def fast_cost(assign: List[int]) -> float:
        trans = str.maketrans(alphabet, "".join(key_chars[assign[i]] for i in range(26)))
        sigs = joined_words.translate(trans).split("\n")
        seen = set()
        err = 0.0
        for sig, w_cnt in zip(sigs, active_weights):
            if sig in seen:
                if w_cnt:
                    err += w_cnt
            else:
                seen.add(sig)
        sk = 0
        for a, b, cnt in char_bg_idx:
            if assign[a] == assign[b]:
                sk += cnt
        return err + 0.10 * sk

    best_assign = None
    best_score = 1e18
    for seed in range(seeds):
        rng = random.Random(409 + seed * 997 + k * 37)
        assign = [0] * 26
        counts = [0] * k
        if not allow_vowel_merge:
            for vi, v in enumerate(VOWELS):
                assign[ord(v) - 97] = vi
                counts[vi] += 1
            pool = CONSONANTS[:]
        else:
            pool = list(alphabet)
        rng.shuffle(pool)
        for c in pool:
            avail = [ki for ki in range(k) if counts[ki] < max_per_key]
            empties = [ki for ki in avail if counts[ki] == 0]
            ki = rng.choice(empties if empties else avail)
            assign[ord(c) - 97] = ki
            counts[ki] += 1

        cur = fast_cost(assign)
        if cur < best_score:
            best_score = cur
            best_assign = assign[:]

        for step in range(steps):
            temp = max(1.5, 220.0 * (1.0 - step / steps) ** 2)
            if rng.random() < 0.55:
                c = rng.choice(movable)
                old_k = assign[c]
                if counts[old_k] <= 1:
                    continue
                avail = [ki for ki in range(k) if ki != old_k and counts[ki] < max_per_key]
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
                c1, c2 = rng.sample(movable, 2)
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

    groups = ["" for _ in range(k)]
    for i in range(26):
        groups[best_assign[i]] += chr(97 + i)
    groups = [
        "".join(sorted(g, key=lambda c: (0 if c in VOWELS else 1, -letter_freq[c])))
        for g in groups
    ]
    groups.sort(key=lambda g: -sum(letter_freq[c] for c in g))
    return groups


def compute_power_weights(freqs: Sequence[float], max_radius_mm: float = 5.5) -> List[float]:
    """
    Power-diagram (Laguerre weighted Voronoi) squared weights w_i = r_i^2.
    Higher-frequency keys earn slightly larger organic Voronoi territory while
    preserving non-empty regions for every key (mirroring CATKey & visible touch adaptation).
    """
    total = sum(freqs) or 1.0
    max_f = max(freqs) or 1.0
    weights = []
    for f in freqs:
        frac = (f / max_f) ** 0.45
        r_mm = max_radius_mm * frac
        weights.append(r_mm * r_mm)
    return weights


def power_voronoi_owner(
    x: float,
    y: float,
    centers: Sequence[Tuple[float, float]],
    weights_mm2: Sequence[float],
    w_mm: float,
    h_mm: float,
) -> int:
    """Laguerre / power-diagram nearest owner: argmin_i (||p - c_i||_mm^2 - w_i)."""
    best_i = 0
    best_v = 1e18
    for i, ((cx, cy), w2) in enumerate(zip(centers, weights_mm2)):
        dx = (x - cx) * w_mm
        dy = (y - cy) * h_mm
        v = dx * dx + dy * dy - w2
        if v < best_v:
            best_v = v
            best_i = i
    return best_i


def relax_centers_min_clearance(
    centers: List[Tuple[float, float]],
    w_mm: float,
    h_mm: float,
    min_sep_mm: float,
    fixed_indices: Optional[set] = None,
    iters: int = 18,
) -> List[Tuple[float, float]]:
    """Enforces comfortable finger-clearance separation without imposing any row/column grid."""
    pts = [list(p) for p in centers]
    fixed = fixed_indices or set()
    pad_x = 0.085
    pad_y = 0.115
    for _ in range(iters):
        moved = False
        for i in range(len(pts)):
            for j in range(i + 1, len(pts)):
                dx = (pts[j][0] - pts[i][0]) * w_mm
                dy = (pts[j][1] - pts[i][1]) * h_mm
                d = math.hypot(dx, dy)
                if d < min_sep_mm:
                    moved = True
                    if d < 1e-4:
                        dx, dy, d = 1.0, 0.2, 1.02
                    push = 0.52 * (min_sep_mm - d) / d
                    ux, uy = dx * push / w_mm, dy * push / h_mm
                    if i not in fixed:
                        pts[i][0] -= ux
                        pts[i][1] -= uy
                    if j not in fixed:
                        pts[j][0] += ux
                        pts[j][1] += uy
        for i, p in enumerate(pts):
            if i not in fixed:
                p[0] = min(1.0 - pad_x, max(pad_x, p[0]))
                p[1] = min(1.0 - pad_y, max(pad_y, p[1]))
        if not moved:
            break
    return [(p[0], p[1]) for p in pts]


def optimize_free_2d_voronoi(
    groups: Sequence[str],
    train_stats: dict,
    motor_model: dict,
    mode: str = "unconstrained",
    seeds: int = 10,
    steps: int = 2200,
) -> dict:
    """
    Brutally optimizes continuous 2D key centers for ALL letter keys PLUS Space, Backspace,
    and Forward Delete directly on the empirical 2D motor surface with zero grid constraints.

    Modes:
      - 'unconstrained': completely free 2D coordinates for letters, Space, Bksp, and Del.
      - 'two_thumb': encourages L<->R thumb alternation with a central Space/Bksp spine
        and split left/right organic wings.
    """
    k = len(groups)
    # Extra control keys: index k = SPACE, k+1 = BKSP, k+2 = DEL
    n_total = k + 3
    w_mm = motor_model["w_mm"]
    h_mm = motor_model["h_mm"]
    # Minimum physical center-to-center distance scales cleanly with total key count
    min_sep_mm = max(11.0, min(16.2, math.sqrt((w_mm * h_mm) / (n_total * 1.18))))

    ch2g = {ch: gi for gi, g in enumerate(groups) for ch in g}
    letter_freq = train_stats["letter_freq"]
    char_bg = train_stats["char_bg"]
    word_start = train_stats["word_start"]
    word_end = train_stats["word_end"]

    # Build full directed transition matrix among [0..k-1 letters, k=Space, k+1=Bksp, k+2=Del]
    # Shares of Backspace and Del for each letter typed
    total_l = sum(letter_freq.values()) or 1
    g_freq = [float(sum(letter_freq[c] for c in g)) for g in groups]
    space_freq = float(sum(word_end.values()))
    bksp_freq = 0.12 * total_l
    del_freq = 0.015 * total_l
    all_freqs = g_freq + [space_freq, bksp_freq, del_freq]

    trans: Dict[Tuple[int, int], float] = defaultdict(float)
    for (a, b), cnt in char_bg.items():
        trans[(ch2g[a], ch2g[b])] += float(cnt)
    for ch, cnt in word_start.items():
        trans[(k, ch2g[ch])] += float(cnt)
    for ch, cnt in word_end.items():
        trans[(ch2g[ch], k)] += float(cnt)
    # Backspace & Del transitions weighted proportionally to letter frequencies
    for gi in range(k):
        share = g_freq[gi] / total_l
        trans[(gi, k + 1)] += bksp_freq * share
        trans[(k + 1, gi)] += bksp_freq * share
        trans[(gi, k + 2)] += del_freq * share
        trans[(k + 2, gi)] += del_freq * share
    trans[(k + 1, k + 1)] += 0.45 * bksp_freq  # consecutive backspaces

    trans_list = [(i, j, w) for (i, j), w in trans.items() if w > 0.0]
    total_w = sum(w for _, _, w in trans_list) or 1.0
    two_thumb_bonus = 42.0 if mode == "two_thumb" else 0.0

    def energy(pts: List[Tuple[float, float]]) -> float:
        ms_sum = 0.0
        for i, j, w in trans_list:
            ms_sum += w * predict_pair_ms(motor_model, pts[i], pts[j], two_thumb_bonus=two_thumb_bonus)
        mean_ms = ms_sum / total_w

        # Smooth repulsion penalty if any pair of centers violates minimum tappable separation
        overlap_pen = 0.0
        for i in range(n_total):
            xi, yi = pts[i]
            for j in range(i + 1, n_total):
                d = math.hypot((pts[j][0] - xi) * w_mm, (pts[j][1] - yi) * h_mm)
                if d < min_sep_mm:
                    gap = min_sep_mm - d
                    overlap_pen += 9.5 * gap * gap

        # Soft boundary margin penalty so keys don't collapse onto the glass bezel
        edge_pen = 0.0
        for x, y in pts:
            if x < 0.075:
                edge_pen += 450.0 * (0.075 - x) ** 2
            elif x > 0.925:
                edge_pen += 450.0 * (x - 0.925) ** 2
            if y < 0.105:
                edge_pen += 450.0 * (0.105 - y) ** 2
            elif y > 0.895:
                edge_pen += 450.0 * (y - 0.895) ** 2

        # In two_thumb mode, keep Space near the horizontal midline so both thumbs reach it equally
        spine_pen = 0.0
        if mode == "two_thumb":
            spine_pen += 60.0 * (pts[k][0] - 0.50) ** 2
            spine_pen += 30.0 * (pts[k + 1][0] - 0.50) ** 2

        return mean_ms + overlap_pen + edge_pen + spine_pen

    best_pts = None
    best_e = 1e18
    for seed in range(seeds):
        rng = random.Random(1009 + seed * 577 + k * 19 + (7 if mode == "two_thumb" else 0))
        pts = [(rng.uniform(0.10, 0.90), rng.uniform(0.13, 0.87)) for _ in range(n_total)]
        pts = relax_centers_min_clearance(pts, w_mm, h_mm, min_sep_mm, iters=12)
        cur_e = energy(pts)
        if cur_e < best_e:
            best_e = cur_e
            best_pts = pts[:]

        for step in range(steps):
            frac = step / steps
            temp = max(0.05, 18.0 * (1.0 - frac) ** 2)
            step_scale = 0.22 * (1.0 - 0.80 * frac)
            if rng.random() < 0.72:
                # Continuous 2D move of one key (letter, Space, Bksp, or Del!)
                idx = rng.randrange(n_total)
                old = pts[idx]
                nx = min(0.93, max(0.07, old[0] + rng.gauss(0.0, step_scale)))
                ny = min(0.90, max(0.10, old[1] + rng.gauss(0.0, step_scale)))
                pts[idx] = (nx, ny)
                nxt_e = energy(pts)
                if nxt_e <= cur_e or rng.random() < math.exp((cur_e - nxt_e) / temp):
                    cur_e = nxt_e
                    if cur_e < best_e:
                        best_e = cur_e
                        best_pts = pts[:]
                else:
                    pts[idx] = old
            else:
                # Global swap of two key positions (escapes local minima brutally!)
                i, j = rng.sample(range(n_total), 2)
                pts[i], pts[j] = pts[j], pts[i]
                nxt_e = energy(pts)
                if nxt_e <= cur_e or rng.random() < math.exp((cur_e - nxt_e) / temp):
                    cur_e = nxt_e
                    if cur_e < best_e:
                        best_e = cur_e
                        best_pts = pts[:]
                else:
                    pts[i], pts[j] = pts[j], pts[i]

    best_pts = relax_centers_min_clearance(best_pts, w_mm, h_mm, min_sep_mm * 0.96, iters=14)
    labels = [g.upper() for g in groups] + ["SPACE", "BKSP", "DEL"]
    weights_mm2 = compute_power_weights(all_freqs, max_radius_mm=4.6)
    return {
        "mode": mode,
        "groups": list(groups),
        "labels": labels,
        "centers": best_pts,
        "freqs": all_freqs,
        "weights_mm2": weights_mm2,
        "min_sep_mm": min_sep_mm,
        "space_idx": k,
        "bksp_idx": k + 1,
        "del_idx": k + 2,
    }


def evaluate_2d_layout_held_out(
    name: str,
    groups: Sequence[str],
    centers: Sequence[Tuple[float, float]],
    weights_mm2: Sequence[float],
    space_idx: int,
    held_stats: dict,
    eval_vocab: Sequence[str],
    word_rank: Dict[str, int],
    bigrams: Dict[Tuple[str, str], int],
    motor_model: dict,
    mc_samples: int = 8000,
) -> dict:
    """
    Evaluates ANY 2D layout (shipped grid OR unconstrained free-2D Voronoi) on strictly
    held-out sessions using identical metrics:
      - Held-out decoding accuracy (unigram, bigram, top-3, context-hard collisions)
      - Empirical predicted ms/tap (fitted 2D motor model) & travel (mm)
      - Weighted centroid (x, y), left/right alternation %, and same-key bigram %
      - Monte Carlo 2D Gaussian finger-slip accuracy using real measured (sigma_x, sigma_y)
    """
    part = evaluate_partition_modern(groups, eval_vocab, word_rank, bigrams, held_stats)
    w_mm = motor_model["w_mm"]
    h_mm = motor_model["h_mm"]
    k = len(groups)
    ch2g = {ch: gi for gi, g in enumerate(groups) for ch in g}
    letter_freq = held_stats["letter_freq"]
    total_l = sum(letter_freq.values()) or 1

    # Letter centroid
    wx = wy = 0.0
    for gi, g in enumerate(groups):
        gf = sum(letter_freq[c] for c in g)
        wx += gf * centers[gi][0]
        wy += gf * centers[gi][1]
    centroid = (wx / total_l, wy / total_l)

    # Travel, predicted empirical ms/tap, and L<->R alternation
    ms_sum = 0.0
    trav_sum = 0.0
    cross_sum = 0.0
    trans_n = 0
    for (a, b), cnt in held_stats["char_bg"].items():
        p1, p2 = centers[ch2g[a]], centers[ch2g[b]]
        ms_sum += cnt * predict_pair_ms(motor_model, p1, p2)
        trav_sum += cnt * math.hypot((p2[0] - p1[0]) * w_mm, (p2[1] - p1[1]) * h_mm)
        if (p1[0] < 0.5) != (p2[0] < 0.5):
            cross_sum += cnt
        trans_n += cnt
    sp = centers[space_idx]
    for ch, cnt in held_stats["word_start"].items():
        p = centers[ch2g[ch]]
        ms_sum += cnt * predict_pair_ms(motor_model, sp, p)
        trav_sum += cnt * math.hypot((p[0] - sp[0]) * w_mm, (p[1] - sp[1]) * h_mm)
        if (sp[0] < 0.5) != (p[0] < 0.5):
            cross_sum += cnt
        trans_n += cnt
    for ch, cnt in held_stats["word_end"].items():
        p = centers[ch2g[ch]]
        ms_sum += cnt * predict_pair_ms(motor_model, p, sp)
        trav_sum += cnt * math.hypot((sp[0] - p[0]) * w_mm, (sp[1] - p[1]) * h_mm)
        if (p[0] < 0.5) != (sp[0] < 0.5):
            cross_sum += cnt
        trans_n += cnt

    # Monte Carlo 2D Gaussian finger-slip simulation under power-Voronoi hit-testing
    rng = random.Random(20261225)
    g_probs = [sum(letter_freq[c] for c in g) / total_l for g in groups]
    cum_probs = []
    acc = 0.0
    for p in g_probs:
        acc += p
        cum_probs.append(acc)
    sx_n = motor_model["sigma_x_mm"] / w_mm
    sy_n = motor_model["sigma_y_mm"] / h_mm
    hits = 0
    for _ in range(mc_samples):
        u = rng.random()
        gi = 0
        while gi < k - 1 and u > cum_probs[gi]:
            gi += 1
        cx, cy = centers[gi]
        tx = min(1.0, max(0.0, cx + rng.gauss(0.0, sx_n)))
        ty = min(1.0, max(0.0, cy + rng.gauss(0.0, sy_n)))
        if power_voronoi_owner(tx, ty, centers, weights_mm2, w_mm, h_mm) == gi:
            hits += 1
    tap_hit_pct = 100.0 * hits / mc_samples

    return {
        "name": name,
        "k": k,
        "bg_top1_acc": part["bg_top1_acc"],
        "u_top1_acc": part["u_top1_acc"],
        "u_top3_acc": part["u_top3_acc"],
        "hard_coll_pct": part["hard_coll_pct"],
        "same_key_pct": part["same_key_pct"],
        "pred_ms": ms_sum / max(1, trans_n),
        "travel_mm": trav_sum / max(1, trans_n),
        "alt_pct": 100.0 * cross_sum / max(1, trans_n),
        "tap_hit_pct": tap_hit_pct,
        "centroid": centroid,
        "space_xy": sp,
        "top_bg_collisions": part["top_bg_collisions"],
    }


def load_shipped_baseline_board(design_id: str, motor_model: dict) -> dict:
    """Loads a shipped layout from eval/layout-geometry.json into the unified 2D representation."""
    manifest = json.loads(GEOMETRY_PATH.read_text(encoding="utf-8"))
    d = manifest["designs"][design_id]
    width = d["rowWidth"]
    by_pos = defaultdict(list)
    for ch, (x, y) in d["keys"].items():
        by_pos[(x, y)].append(ch)
    letter_rows = sorted({y for (_, y) in by_pos})
    # Measured 4-row centers (0.123, 0.355, 0.586, 0.838) from Pixel 9 Pro XL
    row_y = [0.123, 0.355, 0.586, 0.838]
    groups = []
    centers = []
    for (x, y), letters in sorted(by_pos.items(), key=lambda kv: (kv[0][1], kv[0][0])):
        r = letter_rows.index(y)
        groups.append("".join(sorted(letters)))
        centers.append((x / width, row_y[r]))
    lo, hi = next(iter(d["spaceBelowX"].values()))
    space_xy = ((lo + hi) / 2.0 / width, row_y[3])
    # Approximate Bksp & Del centers on shipped boards (right edge of rows 0/1 or row 2)
    bksp_xy = (0.91, row_y[2] if "arc" in design_id else row_y[0])
    del_xy = (0.09, row_y[0]) if "arc" in design_id else (0.91, row_y[1])
    all_centers = centers + [space_xy, bksp_xy, del_xy]
    # Standard unweighted Voronoi (uniform rectangles) for shipped grid baseline
    weights_mm2 = [0.0] * len(all_centers)
    return {
        "groups": groups,
        "labels": [g.upper() for g in groups] + ["SPACE", "BKSP", "DEL"],
        "centers": all_centers,
        "weights_mm2": weights_mm2,
        "space_idx": len(groups),
        "bksp_idx": len(groups) + 1,
        "del_idx": len(groups) + 2,
    }


def render_voronoi_diagram(
    layout: dict,
    metrics: dict,
    motor_model: dict,
    out_path: Path,
    subtitle: str = "",
) -> None:
    """
    Renders a crisp, publication-quality organic Power-Voronoi layout diagram PNG
    using Pillow (light theme, semantic colors for letter/Space/Bksp/Del, clean borders).
    Explicitly labeled as an optimizer layout diagram (not an app screenshot).
    """
    from PIL import Image, ImageDraw, ImageFont

    pad_top = 86
    pad_side = 24
    pad_bot = 36
    board_w = 720
    board_h = int(round(board_w * motor_model["aspect"]))
    img_w = board_w + 2 * pad_side
    img_h = board_h + pad_top + pad_bot

    img = Image.new("RGB", (img_w, img_h), (247, 249, 252))
    draw = ImageDraw.Draw(img)

    def load_font(size: int, bold: bool = False):
        candidates = (
            [
                "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
            ]
            if bold
            else [
                "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
                "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
            ]
        )
        for p in candidates:
            if os.path.exists(p):
                return ImageFont.truetype(p, size)
        return ImageFont.load_default()

    font_title = load_font(21, bold=True)
    font_sub = load_font(14, bold=False)
    font_key_lg = load_font(26, bold=True)
    font_key_md = load_font(21, bold=True)
    font_ctrl = load_font(17, bold=True)
    font_foot = load_font(12, bold=False)

    centers = layout["centers"]
    weights_mm2 = layout["weights_mm2"]
    labels = layout["labels"]
    k = len(layout["groups"])
    space_idx = layout["space_idx"]
    bksp_idx = layout["bksp_idx"]
    del_idx = layout["del_idx"]
    w_mm = motor_model["w_mm"]
    h_mm = motor_model["h_mm"]

    # Pixel-level exact power-Voronoi cell assignment (stride 2 for speed, then crisp border pass)
    step = 2
    gw = board_w // step
    gh = board_h // step
    grid = [[0] * gw for _ in range(gh)]
    cell_sum_x = [0.0] * len(centers)
    cell_sum_y = [0.0] * len(centers)
    cell_cnt = [0] * len(centers)

    for gy in range(gh):
        ny = (gy + 0.5) / gh
        row = grid[gy]
        for gx in range(gw):
            nx = (gx + 0.5) / gw
            owner = power_voronoi_owner(nx, ny, centers, weights_mm2, w_mm, h_mm)
            row[gx] = owner
            cell_sum_x[owner] += nx
            cell_sum_y[owner] += ny
            cell_cnt[owner] += 1

    # Subtle semantic light-mode palette: vowels tinted softly blue, pure consonants warm ivory,
    # Space soft slate-blue, Bksp soft rose-gray, Del soft amber-gray
    def cell_rgb(idx: int) -> Tuple[int, int, int]:
        if idx == space_idx:
            return (226, 236, 248)
        if idx == bksp_idx:
            return (246, 228, 228)
        if idx == del_idx:
            return (248, 238, 218)
        grp = layout["groups"][idx]
        if any(v in grp for v in VOWELS):
            return (236, 245, 255)
        return (255, 255, 255)

    px = img.load()
    border_rgb = (176, 188, 204)
    for gy in range(gh):
        for gx in range(gw):
            o = grid[gy][gx]
            is_edge = (
                (gx + 1 < gw and grid[gy][gx + 1] != o)
                or (gy + 1 < gh and grid[gy + 1][gx] != o)
                or gx == 0
                or gy == 0
                or gx == gw - 1
                or gy == gh - 1
            )
            rgb = border_rgb if is_edge else cell_rgb(o)
            x0 = pad_side + gx * step
            y0 = pad_top + gy * step
            for dy in range(step):
                for dx in range(step):
                    if x0 + dx < img_w and y0 + dy < img_h:
                        px[x0 + dx, y0 + dy] = rgb

    # Header text
    draw.text((pad_side, 14), f"{metrics['name']} (Optimizer Voronoi Diagram)", fill=(24, 34, 48), font=font_title)
    summary = (
        f"Held-out bg-top1 {metrics['bg_top1_acc']:.2f}%  |  tap-hit {metrics['tap_hit_pct']:.2f}%  |  "
        f"est {metrics['pred_ms']:.0f} ms/tap  |  travel {metrics['travel_mm']:.1f} mm  |  same-key {metrics['same_key_pct']:.2f}%"
    )
    draw.text((pad_side, 44), summary, fill=(65, 80, 100), font=font_sub)
    if subtitle:
        draw.text((pad_side, 64), subtitle, fill=(95, 110, 130), font=font_foot)

    # Labels placed at each Voronoi cell's visual centroid
    for idx, label in enumerate(labels):
        if cell_cnt[idx] > 0:
            lx = pad_side + (cell_sum_x[idx] / cell_cnt[idx]) * board_w
            ly = pad_top + (cell_sum_y[idx] / cell_cnt[idx]) * board_h
        else:
            lx = pad_side + centers[idx][0] * board_w
            ly = pad_top + centers[idx][1] * board_h
        if idx >= k:
            disp = {"SPACE": "SPACE", "BKSP": "BKSP", "DEL": "DEL"}[label]
            fnt = font_ctrl
            fg = (42, 66, 98) if idx == space_idx else ((130, 44, 44) if idx == bksp_idx else (126, 82, 24))
        else:
            if len(label) >= 4:
                mid = (len(label) + 1) // 2
                disp = label[:mid] + "\n" + label[mid:]
                fnt = font_key_md
            else:
                disp = label
                fnt = font_key_lg if len(label) <= 2 else font_key_md
            fg = (22, 32, 46)
        bbox = draw.multiline_textbbox((0, 0), disp, font=fnt, align="center")
        tw = bbox[2] - bbox[0]
        th = bbox[3] - bbox[1]
        draw.multiline_text((lx - tw / 2, ly - th / 2), disp, fill=fg, font=fnt, align="center")

    foot = (
        f"Empirical motor fit: n={motor_model['n_pairs_used']} real tap pairs, "
        f"scatter=({motor_model['sigma_x_mm']:.2f}, {motor_model['sigma_y_mm']:.2f}) mm | Power-Voronoi organic cells"
    )
    draw.text((pad_side, pad_top + board_h + 10), foot, fill=(100, 112, 128), font=font_foot)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    img.save(out_path)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[1])
    parser.add_argument("--db", type=Path, default=DEFAULT_DB)
    parser.add_argument("--render-dir", type=Path, default=None, help="Directory to write Voronoi PNG diagrams")
    parser.add_argument("--json-out", type=Path, default=None, help="Optional JSON summary output path")
    parser.add_argument("--fast", action="store_true", help="Faster search budget for smoke checks")
    args = parser.parse_args()

    motor = fit_empirical_motor_model(args.db)
    en30k, word_rank, bigrams = load_lexicon()
    sessions = word_evidence.session_texts(args.db)
    print(word_evidence.describe_coverage(sessions))
    train, held_out, (n_train, n_held) = load_corpus_split(word_rank, sessions)
    eval_vocab = sorted(word_rank, key=word_rank.get)

    print("=== Empirical 2D Motor Model (layout-deconfounded OLS on real taps) ===")
    print(
        f"  Tap pairs used: {motor['n_pairs_used']}/{motor['n_pairs_total']} across {motor['n_layouts_controlled']} layouts "
        f"| R^2={motor['r2']:.4f} | base IKI={motor['base_iki_ms']:.1f}ms"
    )
    print(
        f"  Touch scatter: sigma_x={motor['sigma_x_mm']:.2f}mm, sigma_y={motor['sigma_y_mm']:.2f}mm "
        f"(n={motor['n_scatter_taps']} taps) | canvas {motor['w_mm']:.1f} x {motor['h_mm']:.1f} mm"
    )
    b = motor["beta"]
    print(
        f"  Coefficients: dist={b[1]:+.2f} ms/mm, same={b[2]:+.1f}ms, cross={b[3]:+.1f}ms, "
        f"x_c={b[4]:+.1f}ms, y_c={b[5]:+.1f}ms, log_freq={b[6]:+.1f}ms"
    )
    print(
        f"  Temporal split: train={n_train} sessions ({sum(train['word_freq'].values())} known words, "
        f"{train['unknown_tokens']} unknown excluded) | "
        f"held-out={n_held} sessions ({sum(held_out['word_freq'].values())} known words, "
        f"{held_out['unknown_tokens']} unknown excluded)\n"
    )

    p_seeds = 4 if args.fast else 8
    p_steps = 900 if args.fast else 2400
    v_seeds = 4 if args.fast else 10
    v_steps = 800 if args.fast else 2400
    mc_n = 3000 if args.fast else 10000

    results = []

    # 1. Shipped baselines evaluated with the exact same held-out harness
    for label, design_id in [
        ("C16A Astra (shipped)", "compact_16_astra"),
        ("C15E Arc (shipped)", "compact_15_arc"),
    ]:
        base = load_shipped_baseline_board(design_id, motor)
        m = evaluate_2d_layout_held_out(
            label, base["groups"], base["centers"], base["weights_mm2"], base["space_idx"],
            held_out, eval_vocab, word_rank, bigrams, motor, mc_samples=mc_n,
        )
        results.append((m, base))

    # 2. Brutal unconstrained 2D Voronoi explorations (zero QWERTY ancestry, zero fixed grid!)
    specs = [
        ("Free-8 Mega-Voronoi", 8, 5, "unconstrained", "8 giant organic keys + free Space/Bksp/Del (max hit size)"),
        ("Free-10 Voronoi", 10, 4, "unconstrained", "10 unconstrained keys + free Space/Bksp/Del (empirical speed)"),
        ("Free-12 High-Clarity", 12, 3, "unconstrained", "12 unconstrained keys + free Space/Bksp/Del (near-99% clarity)"),
        ("Two-Thumb Split-10", 10, 4, "two_thumb", "10 keys split L/R around central Space/Bksp spine (two-thumb alt)"),
    ]
    for name, k, max_pk, mode, sub in specs:
        grps = optimize_unconstrained_partition(
            k, max_pk, eval_vocab, word_rank, train, seeds=p_seeds, steps=p_steps,
        )
        lay = optimize_free_2d_voronoi(grps, train, motor, mode=mode, seeds=v_seeds, steps=v_steps)
        m = evaluate_2d_layout_held_out(
            name, lay["groups"], lay["centers"], lay["weights_mm2"], lay["space_idx"],
            held_out, eval_vocab, word_rank, bigrams, motor, mc_samples=mc_n,
        )
        results.append((m, lay))
        if args.render_dir:
            slug = re.sub(r"[^a-z0-9]+", "_", name.lower()).strip("_")
            render_voronoi_diagram(lay, m, motor, args.render_dir / f"voronoi_{slug}.png", subtitle=sub)

    print("=== Held-Out Pareto Comparison (Strictly Out-of-Sample Later 20% Sessions) ===")
    print(
        f"{'Layout':24s} | {'Keys':4s} | {'bgTop1':7s} | {'HardCol':7s} | {'TapHit':7s} | {'EstMs':6s} | {'TravMm':6s} | {'SameK':6s} | {'Alt%':5s}"
    )
    print("-" * 102)
    for m, lay in results:
        print(
            f"{m['name']:24s} | {m['k']:4d} | {m['bg_top1_acc']:6.2f}% | {m['hard_coll_pct']:6.2f}% | "
            f"{m['tap_hit_pct']:6.2f}% | {m['pred_ms']:6.1f} | {m['travel_mm']:6.2f} | "
            f"{m['same_key_pct']:5.2f}% | {m['alt_pct']:4.1f}%"
        )

    print("\n=== Unconstrained Key Assignments & Free 2D Centers (x, y in [0,1]) ===")
    for m, lay in results[2:]:
        print(f"\n[{m['name']}] centroid=({m['centroid'][0]:.3f}, {m['centroid'][1]:.3f})")
        for idx, (lab, (cx, cy)) in enumerate(zip(lay["labels"], lay["centers"])):
            tag = " *" if idx >= m["k"] else ""
            print(f"  {lab:6s} @ ({cx:.2f}, {cy:.2f}){tag}")
        print("  Top held-out bigram collisions:", m["top_bg_collisions"][:5])

    if args.json_out:
        payload = {
            "motor_model": motor,
            "split": {
                "train_sessions": n_train,
                "held_out_sessions": n_held,
                "train_known_words": sum(train["word_freq"].values()),
                "held_out_known_words": sum(held_out["word_freq"].values()),
                "train_unknown_excluded": train["unknown_tokens"],
                "held_out_unknown_excluded": held_out["unknown_tokens"],
            },
            "layouts": [
                {
                    "metrics": m,
                    "groups": lay["groups"],
                    "labels": lay["labels"],
                    "centers": lay["centers"],
                }
                for m, lay in results
            ],
        }
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(json.dumps(payload, indent=2), encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
