#!/usr/bin/env bash
# Cross-compile qemu-system-arm for Android arm64-v8a with the Android NDK.
#
# It builds the QEMU dependencies (zlib, pcre2, glib, pixman, libslirp,
# libfdt) into a static prefix, then builds QEMU v10.2.4 with the ios3ds
# nintendo3ds machine and the YmirOS patches.
#
# Usage:
#   scripts/build-android-qemu.sh [--clean]
#
# Needs: git, curl, meson, ninja, pkg-config, a host C compiler, and an
# Android NDK r27 or newer (set ANDROID_NDK_HOME, ANDROID_NDK_LATEST_HOME, or
# ANDROID_SDK_ROOT/ANDROID_HOME with an ndk/ folder).
#
# Output: build/android-qemu/out/qemu-system-arm
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="${YMIR_ANDROID_BUILD:-$ROOT/build/android-qemu}"
DL="$WORK/dl"
SRC="$WORK/src"
BTMP="$WORK/build"
PREFIX="$WORK/prefix/arm64-v8a"
OUT="$WORK/out"
IOS3DS="$SRC/ios3ds"
QEMU="$SRC/qemu"
QEMU_BUILD="$BTMP/qemu"
LLVM=""
JOBS="$(nproc 2>/dev/null || echo 4)"

IOS3DS_URL="https://github.com/devilAPI/ios3ds.git"
IOS3DS_REV="2850825e83e840e6298795369ab8bbaaed7a96fd"
QEMU_URL="https://gitlab.com/qemu-project/qemu.git"
QEMU_TAG="v10.2.4"

ABI="arm64-v8a"
API=28
TRIPLE="aarch64-linux-android$API"

ZLIB_VERSION=1.3.1
PCRE2_VERSION=10.45
GLIB_VERSION=2.80.2
PIXMAN_VERSION=0.46.2
SLIRP_VERSION=4.8.0
DTC_VERSION=1.7.0

say() { printf '\n== %s\n' "$*"; }
note() { printf '   %s\n' "$*"; }

if [[ "${1:-}" == "--clean" ]]; then
    say "cleaning $WORK"
    rm -rf "$WORK"
fi

if [[ "${1:-}" != "" && "${1:-}" != "--clean" ]]; then
    echo "unknown argument: $1" >&2
    exit 2
fi

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
    if [[ -n "${ANDROID_NDK_LATEST_HOME:-}" ]]; then
        ANDROID_NDK_HOME="$ANDROID_NDK_LATEST_HOME"
    elif [[ -n "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}" ]]; then
        SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
        if [[ -d "$SDK/ndk" ]]; then
            NDK_DIR="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
            ANDROID_NDK_HOME="${NDK_DIR:-}"
        fi
    fi
fi
if [[ -z "$ANDROID_NDK_HOME" || ! -d "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64" ]]; then
    echo "Android NDK not found. Set ANDROID_NDK_HOME." >&2
    exit 1
fi
NDK="$ANDROID_NDK_HOME"
LLVM="$NDK/toolchains/llvm/prebuilt/linux-x86_64"

for tool in git curl tar make meson ninja pkg-config "${LLVM}/bin/${TRIPLE}-clang"; do
    if ! command -v "$tool" >/dev/null 2>&1 && [[ ! -x "$tool" ]]; then
        echo "missing tool: $tool" >&2
        exit 1
    fi
done

mkdir -p "$DL" "$BTMP" "$OUT"
say "toolchain"
note "NDK: $NDK"
note "meson $(meson --version), ninja $(ninja --version), $JOBS jobs"

fetch() { # fetch <url> <file> [fallback url]
    local url="$1" file="$DL/$2" alt="${3:-}"
    if [[ -s "$file" ]]; then
        if tar -tf "$file" >/dev/null 2>&1; then
            note "have $2"
            return 0
        fi
        note "removing bad $2"
        rm -f "$file"
    fi
    note "downloading $2"
    for attempt in 1 2 3; do
        if curl -fL --retry 5 --retry-delay 3 --connect-timeout 30 \
            -o "$file.part" "$url" && tar -tf "$file.part" >/dev/null 2>&1; then
            mv "$file.part" "$file"
            return 0
        fi
        rm -f "$file.part"
        if [[ -n "$alt" && "$attempt" == "1" ]]; then
            note "trying fallback url for $2"
            url="$alt"
        fi
        note "download failed for $2 (try $attempt)"
        sleep 5
    done
    echo "could not download a valid $2" >&2
    return 1
}

unpack() { # unpack <tarball> <dir name>
    local tarball="$DL/$1" dir="$DL/$2"
    [[ -d "$dir" ]] && return 0
    note "unpacking $1"
    case "$1" in
        *.tar.xz) tar xJf "$tarball" -C "$DL" ;;
        *.tar.bz2) tar xjf "$tarball" -C "$DL" ;;
        *) tar xzf "$tarball" -C "$DL" ;;
    esac
    if [[ ! -d "$dir" ]]; then
        local newest
        newest="$(ls -dt "$DL"/*/ | head -1)"
        [[ -n "$newest" ]] && mv "$newest" "$dir"
    fi
}

cross_file() { # cross_file <output path>
    cat > "$1" <<EOF
[binaries]
c = '$LLVM/bin/$TRIPLE-clang'
cpp = '$LLVM/bin/$TRIPLE-clang++'
ar = '$LLVM/bin/llvm-ar'
strip = '$LLVM/bin/llvm-strip'
nm = '$LLVM/bin/llvm-nm'
objcopy = '$LLVM/bin/llvm-objcopy'
readelf = '$LLVM/bin/llvm-readelf'
ld = '$LLVM/bin/ld'
pkgconfig = 'pkg-config'

[properties]
pkg_config_libdir = '$PREFIX/lib/pkgconfig'
root = '$PREFIX'

[host_machine]
system = 'android'
kernel = 'linux'
subtype = ''
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'

[built-in options]
c_args = ['-D_FORTIFY_SOURCE=2', '-fno-stack-protector', '-ffunction-sections', '-fdata-sections', '-Wno-unused-command-line-argument']
cpp_args = ['-D_FORTIFY_SOURCE=2', '-fno-stack-protector', '-ffunction-sections', '-fdata-sections', '-Wno-unused-command-line-argument']
b_lto = false
b_pie = true
default_library = 'static'
c_link_args = ['-Wl,--gc-sections', '-Wl,--as-needed', '-static-libstdc++', '-Wl,-z,max-page-size=16384', '-Wl,-z,common-page-size=16384']
cpp_link_args = ['-Wl,--gc-sections', '-Wl,--as-needed', '-static-libstdc++', '-Wl,-z,max-page-size=16384', '-Wl,-z,common-page-size=16384']
EOF
}

meson_dep() { # meson_dep <name> <src dir> <options...>
    local name="$1" src="$2"; shift 2
    local bdir="$BTMP/$name"
    [[ -f "$bdir/.stamp" ]] && { note "have $name"; return 0; }
    rm -rf "$bdir"
    mkdir -p "$bdir"
    cross_file "$bdir/cross.txt"
    PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig" \
        meson setup "$bdir" "$src" --cross-file "$bdir/cross.txt" \
            --prefix "$PREFIX" --libdir lib --buildtype release "$@" \
            >"$bdir/meson.log" 2>&1 || {
        echo "--- meson setup failed for $name ---" >&2
        tail -60 "$bdir/meson.log" >&2
        exit 1
    }
    meson compile -C "$bdir" -j "$JOBS" >"$bdir/build.log" 2>&1 || {
        echo "--- build failed for $name ---" >&2
        tail -60 "$bdir/build.log" >&2
        exit 1
    }
    meson install -C "$bdir" >"$bdir/install.log" 2>&1 || {
        echo "--- install failed for $name ---" >&2
        tail -40 "$bdir/install.log" >&2
        exit 1
    }
    touch "$bdir/.stamp"
    note "built $name"
}

configure_dep() { # configure_dep <name> <src dir> <options...>
    local name="$1" src="$2"; shift 2
    local bdir="$BTMP/$name"
    local log="$BTMP/$name.log"
    [[ -f "$bdir/.stamp" ]] && { note "have $name"; return 0; }
    rm -rf "$bdir"
    mkdir -p "$bdir"
    ( cd "$bdir" && \
        CC="$LLVM/bin/$TRIPLE-clang" \
        CXX="$LLVM/bin/$TRIPLE-clang++" \
        AR="$LLVM/bin/llvm-ar" \
        RANLIB="$LLVM/bin/llvm-ranlib" \
        STRIP="$LLVM/bin/llvm-strip" \
        NM="$LLVM/bin/llvm-nm" \
        CFLAGS="-O2 -fPIC -D_FORTIFY_SOURCE=2" \
        "$src/configure" --host=aarch64-linux-android --prefix="$PREFIX" \
            --enable-static --disable-shared "$@" ) >"$log" 2>&1 || {
        echo "--- configure failed for $name ---" >&2
        tail -60 "$log" >&2
        exit 1
    }
    ( cd "$bdir" && make -j "$JOBS" ) >>"$log" 2>&1 || {
        echo "--- build failed for $name ---" >&2
        tail -60 "$log" >&2
        exit 1
    }
    ( cd "$bdir" && make install ) >>"$log" 2>&1 || {
        echo "--- install failed for $name ---" >&2
        tail -40 "$log" >&2
        exit 1
    }
    touch "$bdir/.stamp"
    note "built $name"
}

apply_if_needed() { # apply_if_needed <dir> <patch>
    local dir="$1" patch="$2"
    if git -C "$dir" apply --reverse --check "$patch" >/dev/null 2>&1; then
        return 0
    fi
    if ! git -C "$dir" apply "$patch"; then
        echo "--- patch failed: $patch ---" >&2
        exit 1
    fi
    note "applied $(basename "$patch")"
}

fetch_sources() {
    fetch "https://zlib.net/fossils/zlib-$ZLIB_VERSION.tar.gz" "zlib-$ZLIB_VERSION.tar.gz" \
        "https://github.com/madler/zlib/releases/download/v$ZLIB_VERSION/zlib-$ZLIB_VERSION.tar.gz"
    fetch "https://github.com/PCRE2Project/pcre2/releases/download/pcre2-$PCRE2_VERSION/pcre2-$PCRE2_VERSION.tar.bz2" "pcre2-$PCRE2_VERSION.tar.bz2"
    fetch "https://download.gnome.org/sources/glib/2.80/glib-$GLIB_VERSION.tar.xz" "glib-$GLIB_VERSION.tar.xz"
    fetch "https://www.cairographics.org/releases/pixman-$PIXMAN_VERSION.tar.gz" "pixman-$PIXMAN_VERSION.tar.gz"
    fetch "https://distfiles.macports.org/libslirp/libslirp-$SLIRP_VERSION.tar.bz2" "libslirp-$SLIRP_VERSION.tar.bz2"
    fetch "https://mirrors.edge.kernel.org/pub/software/utils/dtc/dtc-$DTC_VERSION.tar.xz" "dtc-$DTC_VERSION.tar.xz"

    if [[ ! -d "$IOS3DS/.git" ]]; then
        note "cloning ios3ds"
        mkdir -p "$IOS3DS"
        git -C "$IOS3DS" init -q
        git -C "$IOS3DS" remote add origin "$IOS3DS_URL"
        git -C "$IOS3DS" fetch -q --depth 1 origin "$IOS3DS_REV"
        git -C "$IOS3DS" checkout -q FETCH_HEAD
    fi

    if [[ ! -d "$QEMU/.git" ]]; then
        note "cloning QEMU $QEMU_TAG"
        rm -rf "$QEMU"
        if ! git clone -q --depth 1 --branch "$QEMU_TAG" "$QEMU_URL" "$QEMU"; then
            rm -rf "$QEMU"
            git clone -q --depth 1 --branch "$QEMU_TAG" \
                "https://github.com/qemu/qemu.git" "$QEMU"
        fi
    fi
}

build_deps() {
    say "zlib $ZLIB_VERSION"
    unpack "zlib-$ZLIB_VERSION.tar.gz" "zlib-$ZLIB_VERSION"
    if [[ ! -f "$BTMP/zlib/.stamp" ]]; then
        rm -rf "$BTMP/zlib"
        mkdir -p "$BTMP/zlib"
        ( cd "$BTMP/zlib" && \
            CC="$LLVM/bin/$TRIPLE-clang" \
            AR="$LLVM/bin/llvm-ar" \
            RANLIB="$LLVM/bin/llvm-ranlib" \
            CFLAGS="-O2 -fPIC -D_FORTIFY_SOURCE=2" \
            "$DL/zlib-$ZLIB_VERSION/configure" --prefix "$PREFIX" --static ) \
            >"$BTMP/zlib.log" 2>&1 || {
            echo "--- configure failed for zlib ---" >&2
            tail -40 "$BTMP/zlib.log" >&2
            exit 1
        }
        ( make -C "$BTMP/zlib" -j "$JOBS" && make -C "$BTMP/zlib" install ) \
            >>"$BTMP/zlib.log" 2>&1 || {
            echo "--- build failed for zlib ---" >&2
            tail -40 "$BTMP/zlib.log" >&2
            exit 1
        }
        touch "$BTMP/zlib/.stamp"
    fi
    note "built zlib"

    say "pcre2 $PCRE2_VERSION"
    unpack "pcre2-$PCRE2_VERSION.tar.bz2" "pcre2-$PCRE2_VERSION"
    configure_dep pcre2 "$DL/pcre2-$PCRE2_VERSION" \
        --enable-pcre2-8 --disable-pcre2-16 --disable-pcre2-32 \
        --disable-pcre2grep --disable-pcre2test --disable-jit

    say "glib $GLIB_VERSION"
    mkdir -p "$PREFIX/lib/pkgconfig"
    cat > "$PREFIX/lib/pkgconfig/iconv.pc" <<EOF
prefix=$PREFIX
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib
includedir=\${prefix}/include

Name: iconv
Description: iconv comes from bionic libc
Version: 1.0
Libs:
Cflags:
EOF
    unpack "glib-$GLIB_VERSION.tar.xz" "glib-$GLIB_VERSION"
    meson_dep glib "$DL/glib-$GLIB_VERSION" \
        -Ddefault_library=static -Db_staticpic=true -Dnls=disabled \
        -Dselinux=disabled -Dlibmount=disabled -Dman-pages=disabled \
        -Ddocumentation=false -Dtests=false -Dglib_debug=disabled \
        -Dinstalled_tests=false -Dintrospection=disabled \
        -Dglib_assert=false -Dsysprof=disabled -Ddtrace=false

    say "pixman $PIXMAN_VERSION"
    unpack "pixman-$PIXMAN_VERSION.tar.gz" "pixman-$PIXMAN_VERSION"
    meson_dep pixman "$DL/pixman-$PIXMAN_VERSION" \
        -Ddefault_library=static -Dgtk=disabled -Dlibpng=disabled \
        -Dtests=disabled -Ddemos=disabled -Dtimers=false -Dopenmp=disabled \
        -Dloongson-mmi=disabled -Dmmx=disabled -Dsse2=disabled -Dssse3=disabled \
        -Dvmx=disabled -Dneon=disabled -Darm-simd=disabled -Drvv=disabled \
        -Dtls=enabled

    say "libslirp $SLIRP_VERSION"
    unpack "libslirp-$SLIRP_VERSION.tar.bz2" "libslirp-$SLIRP_VERSION"
    meson_dep libslirp "$DL/libslirp-$SLIRP_VERSION" -Ddefault_library=static

    say "libfdt (dtc $DTC_VERSION)"
    unpack "dtc-$DTC_VERSION.tar.xz" "dtc-$DTC_VERSION"
    if [[ ! -f "$BTMP/libfdt/.stamp" ]]; then
        rm -rf "$BTMP/libfdt"
        mkdir -p "$BTMP/libfdt" "$PREFIX/lib" "$PREFIX/include"
        ( make -C "$DL/dtc-$DTC_VERSION" -j "$JOBS" \
            CC="$LLVM/bin/$TRIPLE-clang" AR="$LLVM/bin/llvm-ar" \
            CFLAGS="-O2 -fPIC -D_FORTIFY_SOURCE=2" libfdt/libfdt.a ) \
            >"$BTMP/libfdt.log" 2>&1 || {
            echo "--- build failed for libfdt ---" >&2
            tail -40 "$BTMP/libfdt.log" >&2
            exit 1
        }
        cp -f "$DL/dtc-$DTC_VERSION/libfdt/libfdt.a" "$PREFIX/lib/"
        cp -f "$DL/dtc-$DTC_VERSION/libfdt/libfdt.h" \
              "$DL/dtc-$DTC_VERSION/libfdt/libfdt_env.h" \
              "$DL/dtc-$DTC_VERSION/libfdt/fdt.h" "$PREFIX/include/"
        touch "$BTMP/libfdt/.stamp"
    fi
    note "built libfdt"
}

prepare_qemu() {
    say "preparing sources"
    apply_if_needed "$IOS3DS" "$ROOT/patches/ios3ds-nintendo3ds.patch"

    # ios3ds machine patches first, then YmirOS patches on top.
    for p in "$IOS3DS"/emu/qemu/patches/*.patch; do
        apply_if_needed "$QEMU" "$p"
    done
    apply_if_needed "$QEMU" "$ROOT/patches/qemu-arm_gic.patch"
    apply_if_needed "$QEMU" "$ROOT/patches/qemu-android.patch"

    ln -sf "$IOS3DS/emu/qemu/hw/arm/nintendo3ds.c" "$QEMU/hw/arm/nintendo3ds.c"
    ln -sf "$IOS3DS/tools/ios3ds-pica/sim/picasim.c" "$QEMU/hw/arm/picasim.c"
    ln -sf "$IOS3DS/tools/ios3ds-pica/sim/picasim.h" "$QEMU/hw/arm/picasim.h"
    ln -sf "$IOS3DS/emu/qemu/hw/arm/ctr_csnd.c" "$QEMU/hw/arm/ctr_csnd.c"
    ln -sf "$IOS3DS/emu/qemu/hw/arm/ctr_csnd.h" "$QEMU/hw/arm/ctr_csnd.h"
    ln -sf "$IOS3DS/emu/qemu/hw/arm/ctr_cam.c" "$QEMU/hw/arm/ctr_cam.c"
    ln -sf "$IOS3DS/emu/qemu/hw/arm/ctr_cam.h" "$QEMU/hw/arm/ctr_cam.h"
    ln -sf "$IOS3DS/boot/common/cam_proto.h" "$QEMU/hw/arm/cam_proto.h"
    ln -sf "$IOS3DS/boot/common/cam_pattern.h" "$QEMU/hw/arm/cam_pattern.h"
    ln -sf "$IOS3DS/boot/common/stereo.h" "$QEMU/hw/arm/stereo.h"
    ln -sf "$IOS3DS/emu/qemu/hw/arm/ctr_wifi.c" "$QEMU/hw/arm/ctr_wifi.c"
    ln -sf "$IOS3DS/emu/qemu/hw/arm/ctr_wifi.h" "$QEMU/hw/arm/ctr_wifi.h"

    if ! grep -q nintendo3ds "$QEMU/hw/arm/meson.build"; then
        sed -i "2a arm_common_ss.add(when: 'CONFIG_NINTENDO3DS', if_true: files('nintendo3ds.c'))" \
            "$QEMU/hw/arm/meson.build"
    fi
    if ! grep -q picasim "$QEMU/hw/arm/meson.build"; then
        sed -i "s/files('nintendo3ds.c')/files('nintendo3ds.c', 'picasim.c')/" "$QEMU/hw/arm/meson.build"
    fi
    if ! grep -q ctr_csnd "$QEMU/hw/arm/meson.build"; then
        sed -i "s/'picasim.c')/'picasim.c', 'ctr_csnd.c')/" "$QEMU/hw/arm/meson.build"
    fi
    if ! grep -q ctr_wifi "$QEMU/hw/arm/meson.build"; then
        sed -i "s/'ctr_csnd.c')/'ctr_csnd.c', 'ctr_wifi.c')/" "$QEMU/hw/arm/meson.build"
    fi
    if ! grep -q ctr_cam "$QEMU/hw/arm/meson.build"; then
        sed -i "s/'ctr_wifi.c')/'ctr_wifi.c', 'ctr_cam.c')/" "$QEMU/hw/arm/meson.build"
    fi
    if ! grep -q NINTENDO3DS "$QEMU/hw/arm/Kconfig"; then
        cat >> "$QEMU/hw/arm/Kconfig" <<'KC'

config NINTENDO3DS
    bool
    default y
    depends on TCG && ARM
    select ARM11MPCORE
    select SD
    select UNIMP
KC
    fi
}

build_qemu() {
    say "QEMU $QEMU_TAG"
    if [[ -f "$BTMP/qemu/.stamp" ]]; then
        note "have QEMU"
        return 0
    fi
    rm -rf "$QEMU_BUILD"
    mkdir -p "$QEMU_BUILD"

    mkdir -p "$BTMP/hostbin" "$BTMP/targetbin"
    cat > "$BTMP/hostbin/pkg-config" <<'EOF'
#!/bin/sh
PKG_CONFIG_LIBDIR="${PKG_CONFIG_LIBDIR_HOST:-/usr/lib/x86_64-linux-gnu/pkgconfig:/usr/share/pkgconfig:/usr/lib/pkgconfig}" \
    exec /usr/bin/pkg-config "$@"
EOF
    cat > "$BTMP/targetbin/pkg-config" <<EOF
#!/bin/sh
PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig" exec /usr/bin/pkg-config "\$@"
EOF
    chmod +x "$BTMP/hostbin/pkg-config" "$BTMP/targetbin/pkg-config"

    local configure_log="$BTMP/qemu-configure.log"
    local build_log="$BTMP/qemu-build.log"

    ( cd "$QEMU_BUILD" && \
        PATH="$BTMP/hostbin:$PATH" \
        CC="$LLVM/bin/$TRIPLE-clang" \
        CXX="$LLVM/bin/$TRIPLE-clang++" \
        AR="$LLVM/bin/llvm-ar" \
        RANLIB="$LLVM/bin/llvm-ranlib" \
        STRIP="$LLVM/bin/llvm-strip" \
        NM="$LLVM/bin/llvm-nm" \
        OBJCOPY="$LLVM/bin/llvm-objcopy" \
        READELF="$LLVM/bin/llvm-readelf" \
        LD="$LLVM/bin/ld.lld" \
        PKG_CONFIG="$BTMP/targetbin/pkg-config" \
        PKG_CONFIG_PATH= \
        "$QEMU/configure" \
            --cross-prefix= \
            --cpu=aarch64 \
            --host-cc=gcc \
            --prefix="$PREFIX" \
            --target-list=arm-softmmu \
            --disable-docs \
            --extra-cflags="-I$PREFIX/include" \
            --extra-cxxflags="-I$PREFIX/include" \
            --extra-ldflags="-L$PREFIX/lib -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384" \
            -Dwerror=false \
            -Dslirp=enabled \
            -Dpixman=enabled \
            -Dgtk=disabled \
            -Dsdl=disabled \
            -Dvnc=disabled \
            -Dopengl=disabled \
            -Dvirglrenderer=disabled \
            -Dspice=disabled \
            -Dcurl=disabled \
            -Dlibssh=disabled \
            -Dcapstone=disabled \
            -Dbrlapi=disabled \
            -Dkvm=disabled \
            -Dxen=disabled \
            -Dhvf=disabled \
            -Dnvmm=disabled \
            -Dwhpx=disabled \
            -Dmshv=disabled \
            -Dtpm=disabled \
            -Dlibudev=disabled \
            -Dlibusb=disabled \
            -Dvhost_user=disabled \
            -Dvhost_net=disabled \
            -Dvhost_kernel=disabled \
            -Dvirtfs=disabled \
            -Dlinux_aio=disabled \
            -Dlinux_io_uring=disabled \
            -Dseccomp=disabled \
            -Dnuma=disabled \
            -Dfuse=disabled \
            -Dfuse_lseek=disabled \
            -Ddbus_display=disabled \
            -Dmodules=disabled \
            -Dplugins=false \
            -Dguest_agent=disabled \
            -Dtools=disabled \
            -Dinstall_blobs=false \
            -Drust=disabled ) >"$configure_log" 2>&1 || {
        echo "--- QEMU configure failed ---" >&2
        tail -80 "$configure_log" >&2
        exit 1
    }

    ( cd "$QEMU_BUILD" && ninja -j "$JOBS" qemu-system-arm ) >"$build_log" 2>&1 || {
        echo "--- QEMU build failed ---" >&2
        tail -100 "$build_log" >&2
        exit 1
    }
    touch "$BTMP/qemu/.stamp"
    note "built QEMU"
}

stage_output() {
    say "staging output"
    local bin="$QEMU_BUILD/qemu-system-arm"
    [[ -f "$bin" ]] || { echo "missing $bin" >&2; exit 1; }
    cp -f "$bin" "$OUT/qemu-system-arm"
    "$LLVM/bin/llvm-strip" --strip-all "$OUT/qemu-system-arm" 2>/dev/null || true
    chmod 755 "$OUT/qemu-system-arm"
    note "wrote $OUT/qemu-system-arm"
}

fetch_sources
build_deps
prepare_qemu
build_qemu
stage_output

say "done"
ls -lh "$OUT/qemu-system-arm"
file "$OUT/qemu-system-arm" 2>/dev/null || true
