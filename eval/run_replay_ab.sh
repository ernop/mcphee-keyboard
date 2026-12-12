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

# 1. Export chronological letter taps (char, canonical_x, canonical_y)
taps_path = os.path.join(out_dir, 'taps.tsv')
rows = con.execute('''
    SELECT lower(key_label), canonical_x, canonical_y
    FROM key_events
    WHERE event_type = 'tap'
      AND length(key_label) = 1
      AND canonical_x IS NOT NULL
      AND canonical_y IS NOT NULL
    ORDER BY id ASC
''').fetchall()
with open(taps_path, 'w') as f:
    for ch, cx, cy in rows:
        if 'a' <= ch <= 'z':
            f.write(f'{ch}\t{cx:.4f}\t{cy:.4f}\n')

# 2. Mine real erased_word -> retyped_word episodes from key_events within each session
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
erasing = False
erased_snapshot = None
erased_pts = None
erased_prev = ''

def flush_retyped():
    global erasing, erased_snapshot, erased_pts, erased_prev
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
            episodes.append((erased_snapshot, retyped, erased_prev, pts_str))
    erasing = False
    erased_snapshot = None
    erased_pts = None

for sess, etype, lbl, cx, cy, active_before, pw in events:
    if sess != cur_sess:
        flush_retyped()
        cur_sess = sess
        buf = []
        prev_word = ''
    if etype == 'tap' and lbl and len(lbl) == 1 and lbl.isalpha():
        buf.append((lbl, cx, cy))
    elif etype == 'backspace':
        if not erasing and len(buf) >= 3:
            erasing = True
            erased_snapshot = ''.join(c for c, _, _ in buf)
            erased_pts = list(buf)
            erased_prev = prev_word
        if buf:
            buf.pop()
    elif etype in ('space', 'enter', 'punct'):
        if erasing:
            flush_retyped()
        if buf:
            prev_word = ''.join(c for c, _, _ in buf)
        buf = []
    else:
        flush_retyped()
        buf = []
flush_retyped()

with open(episodes_path, 'w') as f:
    for e, r, p, pts in episodes:
        f.write(f'{e}\t{r}\t{p}\t{pts}\n')

print(f'Extracted {len(rows)} chronological taps and {len(episodes)} erased->retyped episodes from {db_path}')
PY

# shellcheck source=scripts/toolchain-env.sh
source "$ROOT/scripts/toolchain-env.sh"
init_android_toolchain

cd "$ROOT"
MCPHEE_REPLAY_DIR="$TMP_DIR" ./gradlew :app:testDebugUnitTest \
  --tests "com.fuseki.mcpheekeyboard.TelemetryReplayBenchTest" \
  --rerun-tasks \
  --info 2>&1 | grep -E "=== Offline Replay|Uniform QWERTY|2D Voronoi|Top-1|Top-4|Auto-commit|Sample remaining|BUILD " || true
