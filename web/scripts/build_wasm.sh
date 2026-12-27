#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WEB_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$WEB_DIR/.." && pwd)"
OUT_DIR="${1:-$WEB_DIR/dist/wasm}"
BUILD_DIR="$WEB_DIR/.build"

mkdir -p "$OUT_DIR" "$BUILD_DIR"

# Generate 24 kHz out / 48 kHz sim ECO copy without modifying firing-order.cpp.
python3 - "$REPO_ROOT/firing-order.cpp" "$BUILD_DIR/firing-order.cpp" <<'PY'
import sys
src, dst = sys.argv[1], sys.argv[2]
with open(src, "r", encoding="utf-8") as f:
    text = f.read()
old = "constexpr int    RATE = 48000;"
new = "constexpr int    RATE = 24000;"
if old not in text:
    sys.stderr.write(f"ERROR: Could not find '{old}' in {src}\n")
    sys.exit(1)
with open(dst, "w", encoding="utf-8") as f:
    f.write(text.replace(old, new, 1))
PY

COMMON_FLAGS=(
  -O3 -fno-math-errno -fno-trapping-math -std=c++17
  -s WASM=1
  -s MODULARIZE=1
  -s EXPORT_ES6=1
  -s ENVIRONMENT=worker
  -s FILESYSTEM=0
  -s ALLOW_MEMORY_GROWTH=1
  -s INITIAL_MEMORY=33554432
  -s EXPORTED_FUNCTIONS='["_fo_init","_fo_sample_rate","_fo_engine_count","_fo_engine_info","_fo_select_engine","_fo_set_pedals","_fo_shift","_fo_toggle_ignition","_fo_cold_start","_fo_set_auto_drive","_fo_set_auto_gearbox","_fo_set_traction","_fo_set_mic","_fo_set_volume","_fo_render","_fo_get_telemetry_d","_fo_get_telemetry_i","_malloc","_free"]'
  -s EXPORTED_RUNTIME_METHODS='["UTF8ToString","HEAPF32","HEAPF64","HEAP32"]'
  -s NO_EXIT_RUNTIME=1
  -s TEXTDECODER=0
)

echo "Building HQ WASM (48 kHz out / 96 kHz sim)..."
emcc "$WEB_DIR/wasm/firing_order_wasm.cpp" \
  -I"$REPO_ROOT" \
  "${COMMON_FLAGS[@]}" \
  -s EXPORT_NAME=createFiringOrderHq \
  -o "$OUT_DIR/firing_order_hq.js"

echo "Building ECO WASM (24 kHz out / 48 kHz sim)..."
emcc "$WEB_DIR/wasm/firing_order_wasm.cpp" \
  -I"$BUILD_DIR" \
  "${COMMON_FLAGS[@]}" \
  -s EXPORT_NAME=createFiringOrderEco \
  -o "$OUT_DIR/firing_order_eco.js"

ls -lh "$OUT_DIR"
