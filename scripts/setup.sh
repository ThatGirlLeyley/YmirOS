#!/usr/bin/env bash
# Clone ios3ds and QEMU 10.2.4, apply the YmirOS patches, and build
# qemu-system-arm.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IOS3DS="${IOS3DS_DIR:-$ROOT/ios3ds}"

if [[ ! -d "$IOS3DS/.git" ]]; then
    git clone https://github.com/devilAPI/ios3ds.git "$IOS3DS"
fi

# The ios3ds script clones QEMU v10.2.4, applies its own QEMU patches, and
# builds once. After that, the YmirOS patches go on top and we rebuild.
if [[ ! -f "$IOS3DS/build/qemu/b/qemu-system-arm" ]]; then
    "$IOS3DS/emu/build-qemu.sh"
fi

if git -C "$IOS3DS" apply --check "$ROOT/patches/ios3ds-nintendo3ds.patch" 2>/dev/null; then
    git -C "$IOS3DS" apply "$ROOT/patches/ios3ds-nintendo3ds.patch"
    echo "applied ios3ds-nintendo3ds.patch"
fi

if git -C "$IOS3DS/build/qemu" apply --check "$ROOT/patches/qemu-arm_gic.patch" 2>/dev/null; then
    git -C "$IOS3DS/build/qemu" apply "$ROOT/patches/qemu-arm_gic.patch"
    echo "applied qemu-arm_gic.patch"
fi

ninja -C "$IOS3DS/build/qemu/b" qemu-system-arm
echo "built: $IOS3DS/build/qemu/b/qemu-system-arm"
