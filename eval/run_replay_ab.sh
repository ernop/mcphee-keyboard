#!/usr/bin/env bash
# Offline chronological A/B replay harness over a pulled mcphee_telemetry.db.
# Extracts anonymized tap coordinates and erased->retyped word episodes into a temp folder
# and evaluates them through the REAL compiled Kotlin TouchCalibration & TapWordSuggester.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
DB_PATH="${1:-$ROOT/eval/data/latest.db}"

if [[ ! -f "$DB_PATH" ]]; then
  echo "ERROR: Telemetry DB not found at $DB_PATH" >&2
  echo "Pull it first with: ./scripts/pull-telemetry.sh" >&2
  exit 1
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

python3 - "$DB_PATH" "$TMP_DIR" <<'PY'
import sqlite3, sys, os

db_path, out_dir = sys.argv[1], sys.argv[2]
con = sqlite3.connect(f'file:{db_path}?mode=ro', uri=True)

# 1. Export chronological surviving letter taps on legacy/standard QWERTY geometries only
# (prevents non-QWERTY relayouts like R1-R5 or C1-C8 from contaminating classic Voronoi replay).
taps_path = os.path.join(out_dir, 'taps.tsv')
key_cols = {r[1] for r in con.execute('PRAGMA table_info(key_events)').fetchall()}
surv_clause = 'AND (survived IS NULL OR survived = 1)' if 'survived' in key_cols else ''
geom_clause = (
    "AND (qwerty_design IS NULL OR qwerty_design IN ('classic', 'a1_inverted_t', 'a2_nav_strip', 'a3_one_handed'))"
    if 'qwerty_design' in key_cols
    else ''
)
rows = con.execute(f'''
    SELECT lower(key_label), canonical_x, canonical_y
    FROM key_events
    WHERE event_type = 'tap'
      AND length(key_label) = 1
      AND canonical_x IS NOT NULL
      AND canonical_y IS NOT NULL
      {surv_clause}
      {geom_clause}
    ORDER BY id ASC
''').fetchall()
with open(taps_path, 'w') as f:
    for ch, cx, cy in rows:
        if 'a' <= ch <= 'z':
            f.write(f'{ch}\t{cx:.4f}\t{cy:.4f}\n')

# 2. Export chronological sessions (session_id, final_text) and causal correction_events
sessions_path = os.path.join(out_dir, 'sessions.tsv')
sess_rows = con.execute('''
    SELECT id, coalesce(app_package, ''), final_text
    FROM typing_sessions
    WHERE final_text IS NOT NULL AND length(final_text) > 0
    ORDER BY id ASC
''').fetchall()
with open(sessions_path, 'w') as f:
    for sid, pkg, txt in sess_rows:
        clean = txt.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
        f.write(f'{sid}\t{pkg}\t{clean}\n')

corr_cols = {r[1] for r in con.execute('PRAGMA table_info(correction_events)').fetchall()}
op_expr = "coalesce(operation_id, '')" if 'operation_id' in corr_cols else "''"
tgt_expr = "coalesce(target_operation_id, '')" if 'target_operation_id' in corr_cols else "''"
out_expr = "coalesce(outcome, 'applied')" if 'outcome' in corr_cols else "'applied'"
corr_path = os.path.join(out_dir, 'corrections.tsv')
corr_rows = con.execute(f'''
    SELECT session_id, kind, coalesce(before_word, ''), coalesce(after_word, ''), {op_expr}, {tgt_expr}, {out_expr}
    FROM correction_events
    WHERE (before_word IS NOT NULL AND after_word IS NOT NULL)
       OR {tgt_expr} != ''
    ORDER BY session_id ASC, id ASC
''').fetchall()
with open(corr_path, 'w') as f:
    for sid, kind, bw, aw, op_id, tgt_id, outcome in corr_rows:
        b = bw.replace('\t', ' ').replace('\n', ' ')
        a = aw.replace('\t', ' ').replace('\n', ' ')
        f.write(f'{sid}\t{kind}\t{b}\t{a}\t{op_id}\t{tgt_id}\t{outcome}\n')

# 3. Mine real erased_word -> retyped_word episodes from key_events within each session (including session_id + earlier session words)
episodes_path = os.path.join(out_dir, 'episodes.tsv')
events = con.execute('''
    SELECT session_id, event_type, key_label, canonical_x, canonical_y, active_word_before, prev_word
    FROM key_events
    ORDER BY session_id ASC, id ASC
''').fetchall()

episodes = []
cur_sess = None
buf = []        # list of (ch, cx, cy)
prev_word = ''
session_words = []
erasing = False
erased_snapshot = None
erased_pts = None
erased_prev = ''
erased_ctx = ''

def flush_retyped():
    global erasing, erased_snapshot, erased_pts, erased_prev, erased_ctx
    if erasing and erased_snapshot and buf:
        retyped = ''.join(c for c, _, _ in buf)
        if (
            len(erased_snapshot) >= 3
            and len(retyped) >= 3
            and erased_snapshot.isalpha()
            and retyped.isalpha()
            and erased_snapshot.lower() != retyped.lower()
            and abs(len(erased_snapshot) - len(retyped)) <= 4
        ):
            pts_str = ';'.join(
                f'{x:.3f},{y:.3f}' for _, x, y in erased_pts if x is not None and y is not None
            ) if erased_pts and len(erased_pts) == len(erased_snapshot) else ''
            episodes.append((cur_sess or 0, erased_snapshot, retyped, erased_prev, pts_str, erased_ctx))
    erasing = False
    erased_snapshot = None
    erased_pts = None

for sess, etype, lbl, cx, cy, active_before, pw in events:
    if sess != cur_sess:
        flush_retyped()
        cur_sess = sess
        buf = []
        prev_word = ''
        session_words = []
    if etype == 'tap' and lbl and len(lbl) == 1 and lbl.isalpha():
        buf.append((lbl, cx, cy))
    elif etype == 'backspace':
        if not erasing and len(buf) >= 3:
            erasing = True
            erased_snapshot = ''.join(c for c, _, _ in buf)
            erased_pts = list(buf)
            erased_prev = prev_word
            erased_ctx = ','.join(sorted(set(w.lower() for w in session_words[-30:] if len(w) >= 3)))
        if buf:
            buf.pop()
    elif etype in ('space', 'enter', 'punct', 'boundary'):
        if erasing:
            flush_retyped()
        if buf:
            w = ''.join(c for c, _, _ in buf)
            prev_word = w
            session_words.append(w)
        buf = []
    else:
        flush_retyped()
        buf = []
flush_retyped()

with open(episodes_path, 'w') as f:
    for sid, e, r, p, pts, ctx in episodes:
        f.write(f'{sid}\t{e}\t{r}\t{p}\t{pts}\t{ctx}\n')

# 4. Mine real swipe trajectories (verified survived accepted vs alt-accepted/reverted with ground-truth target)
import json, re
from collections import defaultdict

swipes_path = os.path.join(out_dir, 'swipes.tsv')
sess_final_words = {}
for sid, ft in con.execute('SELECT id, final_text FROM typing_sessions WHERE final_text IS NOT NULL AND length(final_text) > 0'):
    if 'Help me writeSwipe' in ft:
        continue
    sess_final_words[sid] = set(re.findall(r"[a-zA-Z']+", ft.lower()))

alts = defaultdict(list)
revs = defaultdict(list)
for sid, ts, kind, bw, aw in con.execute('''
    SELECT session_id, ts_ms, kind, coalesce(before_word, ''), coalesce(after_word, '')
    FROM correction_events
    WHERE kind IN ('swipe_alt_accepted', 'swipe_reverted')
    ORDER BY session_id ASC, ts_ms ASC, id ASC
'''):
    if kind == 'swipe_alt_accepted':
        alts[sid].append((ts, bw.lower(), aw))
    else:
        revs[sid].append((ts, bw.lower()))

swipe_events = con.execute('''
    SELECT id, session_id, ts_ms, event_type, coalesce(key_label, ''), coalesce(prev_word, ''), swipe_points_json
    FROM key_events
    ORDER BY session_id ASC, id ASC
''').fetchall()

by_sess = defaultdict(list)
for r in swipe_events:
    by_sess[r[1]].append(r)

swipe_rows = []
for sid, evs in by_sess.items():
    sess_alts = list(alts.get(sid, []))
    sess_revs = list(revs.get(sid, []))
    sess_words = []
    tap_buf = []
    for idx, (eid, _, ts, etype, lbl, pw, pts_json) in enumerate(evs):
        if etype == 'tap' and len(lbl) == 1 and lbl.isalpha():
            tap_buf.append(lbl)
        elif etype == 'backspace':
            if tap_buf:
                tap_buf.pop()
        elif etype in ('boundary', 'space', 'enter', 'punct'):
            if tap_buf:
                sess_words.append(''.join(tap_buf))
                tap_buf = []
        if etype != 'swipe' or not pts_json or not lbl:
            continue
        tap_buf = []
        try:
            pts = json.loads(pts_json)
        except Exception:
            continue
        if not pts or len(pts) < 2:
            continue
        pts_str = ';'.join(f'{p[0]:.3f},{p[1]:.3f}' for p in pts if len(p) >= 2)
        ctx_str = ','.join(sorted(set(w.lower() for w in sess_words[-30:] if len(w) >= 3)))
        low = lbl.lower()

        alt_match = None
        for a_i, (ats, abw, aaw) in enumerate(sess_alts):
            if 0 <= ats - ts <= 15000 and abw == low:
                alt_match = aaw
                sess_alts.pop(a_i)
                break
        if alt_match:
            swipe_rows.append((sid, 'alt', lbl, alt_match, pw, ctx_str, pts_str))
            sess_words.append(alt_match)
            continue

        rev_match = False
        for r_i, (rts, rbw) in enumerate(sess_revs):
            if 0 <= rts - ts <= 15000 and rbw == low:
                rev_match = True
                sess_revs.pop(r_i)
                break
        if rev_match:
            buf = []
            target = None
            for j in range(idx + 1, min(len(evs), idx + 35)):
                _, _, jts, jet, jlbl, _, _ = evs[j]
                if jet == 'swipe' and jlbl:
                    is_next_rev = any(0 <= rts - jts <= 15000 and rbw == jlbl.lower() for rts, rbw in sess_revs)
                    if not is_next_rev:
                        target = jlbl
                        break
                elif jet == 'tap' and len(jlbl) == 1 and jlbl.isalpha():
                    buf.append(jlbl)
                elif jet == 'backspace':
                    if buf:
                        buf.pop()
                elif jet in ('boundary', 'space', 'enter', 'punct'):
                    if buf:
                        target = ''.join(buf)
                        break
            if target and target.lower() != low and len(target) >= 2:
                swipe_rows.append((sid, 'reverted', lbl, target, pw, ctx_str, pts_str))
            continue

        bs_count = 0
        for j in range(idx + 1, min(len(evs), idx + len(lbl) + 3)):
            if evs[j][3] == 'backspace':
                bs_count += 1
            else:
                break
        if bs_count >= max(2, len(lbl) - 1):
            continue
        # When final_text is captured, only count swipes that actually survived in the sent message
        # (filters out unreverted swipe errors like "bette", "Figs", "irr" that were edited later).
        ft_words = sess_final_words.get(sid)
        if ft_words is not None and low not in ft_words:
            continue
        swipe_rows.append((sid, 'accepted', lbl, lbl, pw, ctx_str, pts_str))
        sess_words.append(lbl)

with open(swipes_path, 'w') as f:
    for sid, kind, got, target, pw, ctx_str, pts_str in swipe_rows:
        f.write(f'{sid}\t{kind}\t{got}\t{target}\t{pw}\t{ctx_str}\t{pts_str}\n')

print(f'Extracted {len(rows)} taps, {len(sess_rows)} sessions, {len(corr_rows)} corrections, {len(episodes)} episodes, {len(swipe_rows)} swipes from {db_path}')
PY

# shellcheck source=scripts/toolchain-env.sh
source "$ROOT/scripts/toolchain-env.sh"
init_android_toolchain

cd "$ROOT"
GRADLE_LOG="$TMP_DIR/gradle-replay.log"
set +e
MCPHEE_REPLAY_DIR="$TMP_DIR" ./gradlew :app:testDebugUnitTest \
  --tests "com.fuseki.mcpheekeyboard.TelemetryReplayBenchTest" \
  --rerun-tasks \
  --info >"$GRADLE_LOG" 2>&1
GRADLE_RC=$?
set -e

grep -E "=== Offline Replay|Uniform QWERTY|2D Voronoi|Baseline|Personalized|Accepted|Reverted|Top-1|Top-4|Auto-commit|Sample remaining|Recovered|Regressed|BUILD " "$GRADLE_LOG" || true
if [[ "$GRADLE_RC" -ne 0 ]]; then
  echo "ERROR: TelemetryReplayBenchTest failed (exit $GRADLE_RC). Tail of log:" >&2
  tail -n 60 "$GRADLE_LOG" >&2
  exit "$GRADLE_RC"
fi
