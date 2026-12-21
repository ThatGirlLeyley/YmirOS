#!/usr/bin/env bash
# Build a 64 MB FAT32 SD image for AuroraOS from release files.
# Needs dosfstools (mkfs.vfat) and mtools (mmd, mcopy).
#
# Usage:
#   scripts/make-sd.sh FIRMWARE_DIR OUT_IMAGE [TETRIS_BIN]
#
# FIRMWARE_DIR must hold AURORAOS.BIN and assets.pak from the AuroraOS
# release. TETRIS_BIN is optional; when given, it goes to /Aurora/Apps.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FIRM_DIR="${1:-$ROOT/aurora}"
OUT="${2:-$ROOT/aurora-sd.img}"
TETRIS="${3:-}"

if [[ ! -f "$FIRM_DIR/AURORAOS.BIN" || ! -f "$FIRM_DIR/assets.pak" ]]; then
    echo "missing $FIRM_DIR/AURORAOS.BIN or $FIRM_DIR/assets.pak" >&2
    exit 1
fi

rm -f "$OUT"
dd if=/dev/zero of="$OUT" bs=1M count=64 status=none
mkfs.vfat -F 32 -n AURORA "$OUT" >/dev/null
mcopy -i "$OUT" "$FIRM_DIR/AURORAOS.BIN" ::/AURORAOS.BIN
mmd -i "$OUT" ::/Aurora
mcopy -i "$OUT" "$FIRM_DIR/assets.pak" ::/Aurora/assets.pak
if [[ -n "$TETRIS" ]]; then
    mmd -i "$OUT" ::/Aurora/Apps
    mcopy -i "$OUT" "$TETRIS" ::/Aurora/Apps/Tetris.BIN
fi
echo "made: $OUT"
