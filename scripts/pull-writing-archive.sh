#!/usr/bin/env bash
# Pulls Ernest's opt-in local digital writing archive (`mcphee_writing_archive.db`) from the
# connected Android phone and exports all archived entries to Markdown under eval/writing-archive/ (gitignored).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
OUT_DIR="${1:-$ROOT/eval/writing-archive}"
PKG="com.fuseki.mcpheekeyboard"
STAMP="$(date +%Y%m%d-%H%M%S)"
DB_OUT="$OUT_DIR/writing-archive-$STAMP.db"
MD_OUT="$OUT_DIR/writing-archive-$STAMP.md"

cd "$ROOT"
# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain --no-jdk

if ! adb get-state >/dev/null 2>&1; then
  echo "ERROR: No Android device connected over ADB." >&2
  exit 1
fi

mkdir -p "$OUT_DIR/raw-$STAMP"
adb exec-out "run-as $PKG sh -c 'cd databases && tar cf - mcphee_writing_archive.db*'" \
  | tar xf - -C "$OUT_DIR/raw-$STAMP"

if [[ ! -f "$OUT_DIR/raw-$STAMP/mcphee_writing_archive.db" ]]; then
  rm -rf "$OUT_DIR/raw-$STAMP"
  echo "No mcphee_writing_archive.db found yet (opt-in Writing Archive has no saved entries)."
  exit 0
fi

python3 - "$OUT_DIR/raw-$STAMP/mcphee_writing_archive.db" "$DB_OUT" "$MD_OUT" <<'PY'
import datetime, sqlite3, sys

src_db, out_db, md_out = sys.argv[1], sys.argv[2], sys.argv[3]
conn = sqlite3.connect(src_db)
conn.execute("PRAGMA wal_checkpoint(TRUNCATE)")
dst = sqlite3.connect(out_db)
conn.backup(dst)
conn.close()

rows = dst.execute("""
    SELECT id, created_at_ms, updated_at_ms, source, app_package, title, body, word_count, is_pinned
    FROM writing_entries
    ORDER BY is_pinned DESC, updated_at_ms DESC
""").fetchall()
dst.close()

with open(md_out, "w", encoding="utf-8") as f:
    f.write(f"# McPhee Writing Archive\n\nEntries: {len(rows)}\n\n")
    for row in rows:
        _, _, updated_ms, source, app_pkg, title, body, words, pinned = row
        dt = datetime.datetime.fromtimestamp(updated_ms / 1000.0).strftime("%Y-%m-%d %H:%M")
        pin_tag = " [pinned]" if pinned else ""
        app_tag = f" · {app_pkg.split('.')[-1]}" if app_pkg else ""
        f.write("---\n\n")
        f.write(f"## {title}{pin_tag}\n")
        f.write(f"_{dt} · {source}{app_tag} · {words} words_\n\n")
        f.write(body.strip() + "\n\n")

print(f"Pulled {len(rows)} archived writings -> {md_out}")
PY

rm -rf "$OUT_DIR/raw-$STAMP"
cp "$MD_OUT" "$OUT_DIR/latest.md"
