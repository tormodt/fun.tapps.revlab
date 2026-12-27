#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IOS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$IOS_DIR/.." && pwd)"
SRC="$REPO_ROOT/firing-order.cpp"
OUT_DIR="$IOS_DIR/FiringOrder/Native/Generated"
OUT="$OUT_DIR/firing_order_eco_gen.inc"
TMP="$OUT.tmp"

mkdir -p "$OUT_DIR"

python3 - "$SRC" "$TMP" <<'PY'
import sys

src_path, tmp_path = sys.argv[1], sys.argv[2]
with open(src_path, "r", encoding="utf-8") as f:
    content = f.read()

old = "constexpr int    RATE = 48000;"
new = "constexpr int    RATE = 24000;"
if old not in content:
    sys.stderr.write(f"ERROR: Could not find '{old}' in {src_path}\n")
    sys.exit(1)

eco = content.replace(old, new, 1)
with open(tmp_path, "w", encoding="utf-8") as f:
    f.write(eco)
PY

if [ -f "$OUT" ] && cmp -s "$TMP" "$OUT"; then
  rm -f "$TMP"
else
  mv "$TMP" "$OUT"
  echo "Generated $OUT"
fi
