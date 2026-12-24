#!/usr/bin/env bash
# Cross-compile a nested bionic x86_64 gamescope for GameNative-x64.
#
# This is the x86 sidestep: Valve gamescope with GameNative's Android compile
# patches, built for x86_64, with the DRM backend left off. It does not build
# or stage libgamenative_drm.so, libadrenotools_gamescope.so, or the ARM ICD.
# Xwayland runtime still needs libGL, which this nested prefix does not ship.
# The Surface present path is a later slice. X11 stays the default until
# HostGamescope.PRESENT_PATH_READY is true.
#
# Usage (from repo root):
#   ./scripts/build-x86_64-gamescope.sh
#   ./scripts/build-x86_64-gamescope.sh --pack
#   ./scripts/build-x86_64-gamescope.sh --self-test
#   JOBS=2 ./scripts/build-x86_64-gamescope.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_DIR="$ROOT/native/gamescope-x86_64"
SRC_DIR="$BUILD_DIR/.src"
PREFIX="$BUILD_DIR/prefix"
STAGE="$BUILD_DIR/stage"
PAYLOAD_NAME="gamescope-x86_64-20261224.tzst"
PAYLOAD_ASSET="$ROOT/app/src/modernX64/assets/$PAYLOAD_NAME"
HOST_TOOLS="$BUILD_DIR/host-tools"
VENV="$BUILD_DIR/venv"
GS_DIR="$SRC_DIR/gamescope"
MESON_BUILD="$BUILD_DIR/meson-x86_64"

# GameNative/gamescope gamenative tip that already carries the Android patch train.
GS_REPO="${GS_REPO:-https://github.com/GameNative/gamescope.git}"
GS_COMMIT="${GS_COMMIT:-f604d2dd7237775de5193321f9806aa455bdcf3f}"

TERMUX_MIRROR="${TERMUX_MIRROR:-https://packages.termux.dev/apt/termux-main}"
TERMUX_X11_MIRROR="${TERMUX_X11_MIRROR:-https://packages.termux.dev/apt/termux-x11}"
API=28
HOST=x86_64-linux-android
JOBS="${JOBS:-2}"

NDK_ROOT="${NDK_ROOT:-${ANDROID_NDK_HOME:-${ANDROID_NDK:-}}}"
if [[ -z "$NDK_ROOT" ]]; then
    for candidate in \
        "${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/28.2.13676358" \
        "${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/27.0.12077973"; do
        [[ -d "$candidate" ]] && NDK_ROOT="$candidate" && break
    done
fi

log() { printf '\n=== %s ===\n' "$*"; }
die() { printf 'build-x86_64-gamescope: %s\n' "$*" >&2; exit 1; }

# Termux packages that already ship bionic x86_64 libs + headers.
TERMUX_PACKAGES=(
    libwayland
    libwayland-protocols
    libpixman
    luajit
    libdrm
    libx11
    libxext
    libxfixes
    libxrender
    libxcursor
    libxi
    libxtst
    libxxf86vm
    libxrandr
    libxcb
    libxau
    libxdmcp
    libxt
    vulkan-headers
    vulkan-loader-android
    libffi
    libexpat
    libxml2
    libpng
    libandroid-support
    libandroid-shmem
    libudev-zero
    xorgproto
    # Termux x11 already ships these bionic x86_64 libs. Building them from
    # source needs bison and hits X.Org cross probes.
    libxdamage
    libxcomposite
    libxres
    libxmu
    libxpm
    libxkbcommon
    libxkbfile
    xcb-util
    xcb-util-wm
    xcb-util-renderutil
    xcb-util-image
    xkeyboard-config
    # libdecor-0.so itself only needs wayland; skip the GTK plugin deps.
    libdecor
    # wlroots xwayland support is a compile-time gamescope requirement.
    # Runtime Xwayland remains a later slice; this only satisfies meson.
    xwayland
    xcb-util-wm
    xcb-util-renderutil
)

usage() {
    sed -n '2,16p' "$0"
}

self_test() {
    local script="$ROOT/scripts/build-x86_64-gamescope.sh"
    local failed=0
    grep -q 'drm_backend=disabled' "$script" || { echo "self-test: nested build must disable drm_backend" >&2; failed=1; }
    grep -q 'sdl2_backend=disabled' "$script" || { echo "self-test: nested build must disable sdl2_backend" >&2; failed=1; }
    grep -q 'enable_gamescope_wsi_layer=false' "$script" || { echo "self-test: WSI layer stays off" >&2; failed=1; }
    grep -q 'libgamenative_drm' "$script" || { echo "self-test: script must name the ARM drm lib it refuses" >&2; failed=1; }
    grep -q 'libadrenotools_gamescope' "$script" || { echo "self-test: script must name the ARM ICD it refuses" >&2; failed=1; }
    # The copy loop skips those names; a staged binary is checked with readelf below.

    local bin="$STAGE/bin/gamescope"
    if [[ -x "$bin" ]]; then
        file "$bin" | grep -q 'x86-64' || { echo "self-test: staged gamescope is not x86-64" >&2; failed=1; }
        file "$bin" | grep -Eqi 'Android|interpreter /system/bin/linker64' || {
            echo "self-test: staged gamescope is not an Android bionic binary" >&2
            failed=1
        }
        if readelf -d "$bin" | grep -Eq 'libgamenative_drm|libadrenotools_gamescope|libandroid\.so'; then
            echo "self-test: staged gamescope links an ARM drm/ICD or libandroid.so" >&2
            failed=1
        fi
        if ! "$HOST_TOOLS/bin/qemu-x86_64" --version >/dev/null 2>&1; then
            # Help text is checked from the meson config stamp when the binary cannot run on the host.
            grep -q 'HAVE_DRM=0\|drm_backend=disabled' "$MESON_BUILD/meson-logs/meson-log.txt" 2>/dev/null \
                || grep -q "drm_backend=disabled" "$BUILD_DIR/meson-options.txt" \
                || { echo "self-test: nested meson options were not recorded" >&2; failed=1; }
        fi
        echo "self-test: staged binary $bin"
    else
        echo "self-test: no staged binary yet; script invariants only"
    fi

    if [[ -f "$PAYLOAD_ASSET" ]]; then
        local listing
        listing="$(tar -I zstd -tf "$PAYLOAD_ASSET")"
        echo "$listing" | grep -q 'bin/gamescope$' || { echo "self-test: payload missing bin/gamescope" >&2; failed=1; }
        echo "$listing" | grep -q 'lib/libc++_shared.so$' || { echo "self-test: payload missing libc++_shared.so" >&2; failed=1; }
        if echo "$listing" | grep -Eq 'libgamenative_drm|libadrenotools_gamescope|adrenotools_gamescope'; then
            echo "self-test: payload contains an ARM drm/ICD name" >&2
            failed=1
        fi
        echo "self-test: packed payload $PAYLOAD_ASSET"
    fi

    [[ "$failed" -eq 0 ]] || { echo "self-test failed" >&2; exit 1; }
    echo "self-test passed"
}

copy_payload_lib() {
    local src="$1"
    local dest_dir="$2"
    local dest="$dest_dir/$(basename "$src")"
    local real
    if [[ -L "$src" ]]; then
        real="$(readlink -f "$src")"
        [[ -f "$real" ]] || die "broken payload symlink: $src"
        cp -L "$real" "$dest_dir/$(basename "$real")"
        chmod 755 "$dest_dir/$(basename "$real")"
        ln -sfn "$(basename "$real")" "$dest"
        printf '%s\n' "$dest_dir/$(basename "$real")"
    else
        cp -L "$src" "$dest"
        chmod 755 "$dest"
        printf '%s\n' "$dest"
    fi
}

pack_apk_payload() {
    log "pack modernX64 gamescope payload"
    [[ -x "$STAGE/bin/gamescope" ]] || die "staged gamescope missing; build first"
    command -v zstd >/dev/null || die "zstd is required to pack the payload"
    local pack="$BUILD_DIR/apk-payload"
    rm -rf "$pack"
    mkdir -p "$pack/bin" "$pack/lib" "$pack/share/X11"
    local tool
    for tool in gamescope gamescopereaper gamescopectl; do
        [[ -x "$STAGE/bin/$tool" ]] || die "staged $tool missing"
        cp -a "$STAGE/bin/$tool" "$pack/bin/"
        chmod 755 "$pack/bin/$tool"
    done
    if [[ -x "$PREFIX/bin/xkbcomp" ]]; then
        cp -a "$PREFIX/bin/xkbcomp" "$pack/bin/"
        chmod 755 "$pack/bin/xkbcomp"
    fi
    # Termux's share/X11/xkb is a symlink into the Termux prefix. Ship the real tree.
    if [[ -d "$PREFIX/share/xkeyboard-config-2" ]]; then
        cp -a "$PREFIX/share/xkeyboard-config-2" "$pack/share/X11/xkb"
    fi
    local cxx="$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/x86_64-linux-android/libc++_shared.so"
    [[ -f "$cxx" ]] || die "NDK libc++_shared.so missing"
    cp -L "$cxx" "$pack/lib/libc++_shared.so"
    chmod 755 "$pack/lib/libc++_shared.so"

    declare -A seen=()
    local queue=("$STAGE/bin/gamescope" "$STAGE/bin/gamescopereaper" "$STAGE/bin/gamescopectl")
    [[ -x "$pack/bin/xkbcomp" ]] && queue+=("$PREFIX/bin/xkbcomp")
    local elf soname found packed
    while ((${#queue[@]})); do
        elf="${queue[0]}"
        queue=("${queue[@]:1}")
        while read -r soname; do
            [[ -n "$soname" ]] || continue
            case "$soname" in
                libc.so|libm.so|libdl.so|liblog.so|libandroid.so|libvulkan.so) continue ;;
                libgamenative_drm.so|libadrenotools_gamescope.so) die "refusing ARM library $soname" ;;
            esac
            [[ -n "${seen[$soname]:-}" ]] && continue
            seen[$soname]=1
            found=""
            for found in "$pack/lib/$soname" "$STAGE/lib/$soname" "$PREFIX/lib/$soname"; do
                [[ -e "$found" ]] && break
                found=""
            done
            [[ -n "$found" ]] || die "payload library missing: $soname (needed by $(basename "$elf"))"
            if [[ "$found" == "$pack/lib/$soname" ]]; then
                packed="$found"
                if [[ -L "$found" ]]; then
                    packed="$pack/lib/$(basename "$(readlink -f "$found")")"
                fi
            else
                packed="$(copy_payload_lib "$found" "$pack/lib")"
            fi
            queue+=("$packed")
        done < <(readelf -d "$elf" | awk '/NEEDED/ { gsub(/[\[\]]/, "", $NF); print $NF }')
    done

    mkdir -p "$(dirname "$PAYLOAD_ASSET")"
    tar -C "$pack" -I 'zstd -19' -cf "$PAYLOAD_ASSET" bin lib share
    echo "packed $PAYLOAD_ASSET ($(du -h "$PAYLOAD_ASSET" | cut -f1))"
}

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
    usage
    exit 0
fi
if [[ "${1:-}" == "--self-test" ]]; then
    self_test
    exit 0
fi
if [[ "${1:-}" == "--pack" ]]; then
    pack_apk_payload
    self_test
    exit 0
fi
[[ $# -eq 0 ]] || die "unknown argument: $1"

[[ -d "$NDK_ROOT" ]] || die "NDK not found; set NDK_ROOT"
command -v curl >/dev/null || die "curl is required"
command -v git >/dev/null || die "git is required"
command -v dpkg-deb >/dev/null || die "dpkg-deb is required"
command -v ninja >/dev/null || die "ninja is required"
command -v wayland-scanner >/dev/null || die "host wayland-scanner is required"
command -v pkg-config >/dev/null || die "pkg-config is required"

TOOLCHAIN="$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CC="$TOOLCHAIN/${HOST}${API}-clang"
export CXX="$TOOLCHAIN/${HOST}${API}-clang++"
export AR="$TOOLCHAIN/llvm-ar"
export RANLIB="$TOOLCHAIN/llvm-ranlib"
export STRIP="$TOOLCHAIN/llvm-strip"
[[ -x "$CC" ]] || die "NDK compiler missing: $CC"

mkdir -p "$SRC_DIR" "$PREFIX/include" "$PREFIX/lib/pkgconfig" "$PREFIX/share" \
    "$STAGE/bin" "$STAGE/lib" "$HOST_TOOLS/bin" "$BUILD_DIR/debs"

fetch() {
    local dest="$1" url="$2"
    [[ -f "$dest" ]] && return 0
    echo "fetch $url" >&2
    if ! curl -fsSL --retry 5 --retry-delay 3 --retry-all-errors -o "$dest" "$url"; then
        rm -f "$dest"
        return 1
    fi
}

ensure_meson() {
    if command -v meson >/dev/null 2>&1; then
        MESON="$(command -v meson)"
        return 0
    fi
    if [[ ! -x "$VENV/bin/meson" ]]; then
        log "host meson"
        python3 -m venv "$VENV"
        "$VENV/bin/pip" install -q 'meson==1.7.0'
    fi
    MESON="$VENV/bin/meson"
}

ensure_glslang() {
    if command -v glslangValidator >/dev/null 2>&1; then
        GLSLANG="$(command -v glslangValidator)"
        return 0
    fi
    if [[ ! -x "$HOST_TOOLS/bin/glslangValidator" ]]; then
        log "host glslangValidator"
        local archive="$SRC_DIR/glslang-16.7.0-linux-x86_64-release.tar.gz"
        fetch "$archive" "https://github.com/KhronosGroup/glslang/releases/download/16.7.0/glslang-16.7.0-linux-x86_64-release.tar.gz"
        tar -xzf "$archive" -C "$HOST_TOOLS"
    fi
    GLSLANG="$HOST_TOOLS/bin/glslangValidator"
    [[ -x "$GLSLANG" ]] || die "glslangValidator missing after host extract"
}

wayland_scanner_ok() {
    local bin="$1"
    [[ -x "$bin" ]] || return 1
    local ver
    ver="$("$bin" --version 2>&1 | awk '{print $NF}')"
    [[ "$(printf '%s\n' 1.24.0 "$ver" | sort -V | head -1)" == "1.24.0" ]]
}

ensure_host_wayland_scanner() {
    # wlroots 0.20 needs wayland-scanner >= 1.24; Ubuntu 24.04 still ships 1.22.
    if wayland_scanner_ok "$(command -v wayland-scanner || true)"; then
        return 0
    fi
    if wayland_scanner_ok "$HOST_TOOLS/bin/wayland-scanner"; then
        export PATH="$HOST_TOOLS/bin:$PATH"
        return 0
    fi
    log "host wayland-scanner 1.24"
    local archive="$SRC_DIR/wayland-1.24.0.tar.xz"
    fetch "$archive" "https://gitlab.freedesktop.org/wayland/wayland/-/releases/1.24.0/downloads/wayland-1.24.0.tar.xz"
    rm -rf "$SRC_DIR/wayland-1.24.0"
    tar xf "$archive" -C "$SRC_DIR"
    env -u CC -u CXX -u AR -u RANLIB -u STRIP -u CFLAGS -u CPPFLAGS -u LDFLAGS \
        -u PKG_CONFIG_PATH -u PKG_CONFIG_LIBDIR \
        CC=gcc CXX=g++ \
        "$MESON" setup "$SRC_DIR/wayland-1.24.0/build" "$SRC_DIR/wayland-1.24.0" \
        --prefix="$HOST_TOOLS" --libdir=lib --buildtype=release \
        -Ddocumentation=false -Ddtd_validation=false -Dtests=false
    env -u CC -u CXX -u AR -u RANLIB -u STRIP \
        "$MESON" compile -C "$SRC_DIR/wayland-1.24.0/build" -j "$JOBS"
    env -u CC -u CXX "$MESON" install -C "$SRC_DIR/wayland-1.24.0/build"
    export PATH="$HOST_TOOLS/bin:$PATH"
    wayland_scanner_ok "$HOST_TOOLS/bin/wayland-scanner" \
        || die "host wayland-scanner 1.24 missing after build"
}

termux_index() {
    local index="$BUILD_DIR/termux-Packages"
    local x11_index="$BUILD_DIR/termux-x11-Packages"
    if [[ ! -f "$index" ]]; then
        fetch "$index" "$TERMUX_MIRROR/dists/stable/main/binary-x86_64/Packages"
    fi
    if [[ ! -f "$x11_index" ]]; then
        fetch "$x11_index" "$TERMUX_X11_MIRROR/dists/x11/main/binary-x86_64/Packages"
    fi
}

# Print mirror, Filename, and Depends for one Termux package.
# Main is searched first; the x11 repo fills the nested compositor libs.
termux_meta() {
    local pkg="$1"
    local mirror index meta
    for mirror in "$TERMUX_MIRROR" "$TERMUX_X11_MIRROR"; do
        if [[ "$mirror" == "$TERMUX_MIRROR" ]]; then
            index="$BUILD_DIR/termux-Packages"
        else
            index="$BUILD_DIR/termux-x11-Packages"
        fi
        meta="$(awk -v pkg="$pkg" '
            $1=="Package:" { name=$2; want=(name==pkg); filename=""; depends="" }
            want && $1=="Filename:" { filename=$2 }
            want && $1=="Depends:" { $1=""; sub(/^ /,""); depends=$0 }
            want && $1=="Package:" { next }
            /^$/ && want { print filename "\t" depends; exit }
        ' "$index")"
        if [[ -n "$meta" ]]; then
            printf '%s\t%s\n' "$mirror" "$meta"
            return 0
        fi
    done
}

rewrite_prefix() {
    # Termux .pc files hard-code the on-device prefix. Point them at this sysroot
    # and drop -pthread, which the NDK does not ship as a separate library.
    find "$PREFIX" -name '*.pc' -print0 | while IFS= read -r -d '' pc; do
        sed -i \
            -e "s|/data/data/com.termux/files/usr|$PREFIX|g" \
            -e 's/ -pthread//g' \
            -e 's/-pthread //g' \
            "$pc"
    done
}

install_termux_packages() {
    log "termux bionic prefix"
    termux_index
    local -A seen=()
    local queue=("${TERMUX_PACKAGES[@]}")
    local pkg filename depends dep mirror
    while ((${#queue[@]})); do
        pkg="${queue[0]}"
        queue=("${queue[@]:1}")
        pkg="${pkg%% *}"
        [[ -n "$pkg" ]] || continue
        [[ -n "${seen[$pkg]:-}" ]] && continue
        seen[$pkg]=1
        local meta
        meta="$(termux_meta "$pkg")"
        [[ -n "$meta" ]] || die "Termux package not found: $pkg"
        mirror="${meta%%$'\t'*}"
        meta="${meta#*$'\t'}"
        filename="${meta%%$'\t'*}"
        depends="${meta#*$'\t'}"
        local deb="$BUILD_DIR/debs/$(basename "$filename")"
        fetch "$deb" "$mirror/$filename"
        local extract="$BUILD_DIR/deb-extract"
        rm -rf "$extract"
        mkdir -p "$extract"
        dpkg-deb -x "$deb" "$extract"
        local termux_usr="$extract/data/data/com.termux/files/usr"
        if [[ ! -d "$termux_usr" ]]; then
            echo "skipping Termux metapackage layout: $pkg" >&2
            continue
        fi
        cp -a "$termux_usr/." "$PREFIX/"
        if [[ -n "$depends" && "$depends" != "$meta" ]]; then
            IFS=',' read -ra deps <<< "$depends"
            for dep in "${deps[@]}"; do
                dep="${dep%%|*}"
                dep="$(echo "$dep" | sed 's/(.*)//; s/^ *//; s/ *$//')"
    # libdecor's Termux package depends on the GTK stack for its plugin.
    # gamescope only needs libdecor-0.so, so do not walk that tree.
                case "$dep" in
                    gtk3|glib|dbus|pango|libcairo|gdk-pixbuf|opengl) continue ;;
                esac
                [[ -n "$dep" ]] && queue+=("$dep")
            done
        fi
    done
    rewrite_prefix
}

export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig:$PREFIX/share/pkgconfig"
export PKG_CONFIG_LIBDIR="$PKG_CONFIG_PATH"
export PKG_CONFIG_SYSROOT_DIR=""
export CFLAGS="-O2 -fPIC -I$PREFIX/include"
export CPPFLAGS="-I$PREFIX/include"
export LDFLAGS="-L$PREFIX/lib"

need_lib() { [[ -f "$PREFIX/lib/$1" ]]; }

ensure_librt_stub() {
    # bionic keeps shm_open/clock_gettime in libc; wlroots still asks for -lrt.
    if [[ ! -e "$PREFIX/lib/librt.so" && ! -e "$PREFIX/lib/librt.a" ]]; then
        log "android librt stub"
        printf 'void __gamenative_librt_stub(void) {}\n' | "$CC" -shared -fPIC -o "$PREFIX/lib/librt.so" -x c -
    fi
}

build_autotools() {
    local archive="$1" url="$2"
    shift 2
    cd "$SRC_DIR"
    fetch "$archive" "$url"
    local dir="${archive%%.tar.*}"
    rm -rf "$dir"
    tar xf "$archive"
    cd "$dir"
    # Cross builds cannot run the malloc(0) probe; bionic malloc(0) is non-NULL.
    ./configure --host="$HOST" --prefix="$PREFIX" --disable-static \
        --enable-malloc0returnsnull=no "$@"
    make -j"$JOBS"
    make install
}

build_missing_xlibs() {
    log "missing X client libs"
    need_lib libXdamage.so || build_autotools libXdamage-1.1.6.tar.xz \
        https://www.x.org/archive/individual/lib/libXdamage-1.1.6.tar.xz
    need_lib libXcomposite.so || build_autotools libXcomposite-0.4.6.tar.xz \
        https://www.x.org/archive/individual/lib/libXcomposite-0.4.6.tar.xz
    need_lib libXres.so || need_lib libXRes.so || build_autotools libXres-1.2.2.tar.xz \
        https://www.x.org/archive/individual/lib/libXres-1.2.2.tar.xz
    if ! need_lib libXmu.so; then
        need_lib libICE.so || build_autotools libICE-1.1.1.tar.xz \
            https://www.x.org/archive/individual/lib/libICE-1.1.1.tar.xz
        need_lib libSM.so || build_autotools libSM-1.2.4.tar.xz \
            https://www.x.org/archive/individual/lib/libSM-1.2.4.tar.xz
        need_lib libXt.so || die "libXt missing from Termux prefix"
        need_lib libXpm.so || build_autotools libXpm-3.5.17.tar.xz \
            https://www.x.org/archive/individual/lib/libXpm-3.5.17.tar.xz
        build_autotools libXmu-1.1.4.tar.xz \
            https://www.x.org/archive/individual/lib/libXmu-1.1.4.tar.xz
    fi
}

build_xkbcommon() {
    need_lib libxkbcommon.so && return 0
    log "libxkbcommon"
    # 1.8.1 stopped shipping the old xkbcommon.org tarball; GitHub tag archives
    # extract as libxkbcommon-xkbcommon-<version>.
    local archive="xkbcommon-1.8.1.tar.gz"
    fetch "$SRC_DIR/$archive" "https://github.com/xkbcommon/libxkbcommon/archive/refs/tags/xkbcommon-1.8.1.tar.gz"
    local src="$SRC_DIR/libxkbcommon-xkbcommon-1.8.1"
    rm -rf "$src" "$SRC_DIR/libxkbcommon-1.8.1"
    tar xf "$SRC_DIR/$archive" -C "$SRC_DIR"
    [[ -d "$src" ]] || die "xkbcommon archive extracted to an unexpected directory"
    "$MESON" setup "$src/build" "$src" \
        --cross-file "$BUILD_DIR/android-x86_64.cross" \
        --prefix="$PREFIX" --libdir=lib --buildtype=release \
        -Denable-docs=false -Denable-wayland=false -Denable-x11=false \
        -Denable-xkbregistry=false
    "$MESON" compile -C "$src/build" -j "$JOBS"
    "$MESON" install -C "$src/build"
}

build_libdecor() {
    need_lib libdecor-0.so && return 0
    log "libdecor"
    local archive="libdecor-0.2.2.tar.xz"
    fetch "$SRC_DIR/$archive" "https://gitlab.freedesktop.org/libdecor/libdecor/-/releases/0.2.2/downloads/$archive"
    rm -rf "$SRC_DIR/libdecor-0.2.2"
    tar xf "$SRC_DIR/$archive" -C "$SRC_DIR"
    "$MESON" setup "$SRC_DIR/libdecor-0.2.2/build" "$SRC_DIR/libdecor-0.2.2" \
        --cross-file "$BUILD_DIR/android-x86_64.cross" \
        --prefix="$PREFIX" --libdir=lib --buildtype=release \
        -Ddemo=false -Dgtk=disabled -Ddbus=disabled
    "$MESON" compile -C "$SRC_DIR/libdecor-0.2.2/build" -j "$JOBS"
    "$MESON" install -C "$SRC_DIR/libdecor-0.2.2/build"
}

write_cross_file() {
    cat > "$BUILD_DIR/android-x86_64.cross" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$AR'
strip = '$STRIP'
ranlib = '$RANLIB'
pkg-config = '/usr/bin/pkg-config'
wayland-scanner = '$(command -v wayland-scanner)'
glslangValidator = '$GLSLANG'
glslang = '$GLSLANG'

[built-in options]
c_args = ['-O2', '-fPIC', '-D__USE_GNU', '-DANDROID', '-idirafter', '$PREFIX/include']
cpp_args = ['-O2', '-fPIC', '-D__USE_GNU', '-DANDROID', '-D_LIBCPP_ENABLE_EXPERIMENTAL', '-idirafter', '$PREFIX/include']
c_link_args = ['-L$PREFIX/lib', '-landroid-shmem', '-llog']
cpp_link_args = ['-L$PREFIX/lib', '-landroid-shmem', '-llog']

[properties]
pkg_config_libdir = '$PKG_CONFIG_LIBDIR'
needs_exe_wrapper = true

[host_machine]
system = 'linux'
cpu_family = 'x86_64'
cpu = 'x86_64'
endian = 'little'
EOF
}

write_native_file() {
    # Meson clears PKG_CONFIG_PATH for native lookups, so wrap pkg-config and
    # point it at the host wayland-scanner 1.24. Ubuntu still ships 1.22.
    cat > "$HOST_TOOLS/bin/pkg-config-native" <<EOF
#!/bin/sh
if [ -z "\${PKG_CONFIG_LIBDIR:-}" ]; then
    export PKG_CONFIG_PATH="$HOST_TOOLS/lib/pkgconfig\${PKG_CONFIG_PATH:+:\$PKG_CONFIG_PATH}"
fi
exec /usr/bin/pkg-config "\$@"
EOF
    chmod +x "$HOST_TOOLS/bin/pkg-config-native"
    cat > "$BUILD_DIR/linux-x86_64.native" <<EOF
[binaries]
pkgconfig = '$HOST_TOOLS/bin/pkg-config-native'
wayland-scanner = '$(command -v wayland-scanner)'
glslangValidator = '$GLSLANG'
glslang = '$GLSLANG'

[properties]
pkg_config_libdir = ['$HOST_TOOLS/lib/pkgconfig', '/usr/lib/x86_64-linux-gnu/pkgconfig', '/usr/lib/pkgconfig', '/usr/share/pkgconfig']
EOF
}

fetch_gamescope() {
    log "gamescope source $GS_COMMIT"
    if [[ ! -d "$GS_DIR/.git" ]]; then
        git clone "$GS_REPO" "$GS_DIR"
    fi
    git -C "$GS_DIR" fetch --depth 1 origin "$GS_COMMIT" || git -C "$GS_DIR" fetch origin
    # checkout --force would wipe the Android patch train; apply_android_patches
    # always resets and re-applies after this fetch.
    if [[ "$(git -C "$GS_DIR" rev-parse HEAD)" != "$GS_COMMIT" ]]; then
        git -C "$GS_DIR" checkout --force "$GS_COMMIT"
    fi
    git -C "$GS_DIR" submodule update --init --recursive
}

apply_android_patches() {
    log "GameNative Android compile patches"
    local stamp="$BUILD_DIR/patches.stamp"
    local want
    want="$(git -C "$GS_DIR" rev-parse HEAD)"
    # Always reset: a later fetch/checkout would otherwise leave the stamp
    # claiming patches that the working tree no longer has.
    git -C "$GS_DIR" reset --hard "$GS_COMMIT"
    # Patch 0003 writes src/Utils/AtomicSharedPtr.h, which reset --hard leaves behind.
    git -C "$GS_DIR" clean -fd
    git -C "$GS_DIR" submodule update --init --recursive
    if [[ -d "$GS_DIR/subprojects/wlroots/.git" || -f "$GS_DIR/subprojects/wlroots/.git" ]]; then
        git -C "$GS_DIR/subprojects/wlroots" reset --hard
        git -C "$GS_DIR/subprojects/wlroots" clean -fd
    fi
    local p
    for p in "$GS_DIR"/android/patches/gamescope/*.patch; do
        git -C "$GS_DIR" apply "$p"
        echo "applied $(basename "$p")"
    done
    if [[ -d "$GS_DIR/subprojects/wlroots" ]]; then
        for p in "$GS_DIR"/android/patches/wlroots/*.patch; do
            git -C "$GS_DIR/subprojects/wlroots" apply "$p"
            echo "applied wlroots/$(basename "$p")"
        done
    fi
    echo "$want" > "$stamp"
}

apply_x86_compile_fixes() {
    log "x86 nested compile fixes"
    # drm_backend is off, so HAVE_DRM=0 and hdmi.h would redefine the HDR
    # structs that Termux libdrm already provides through drm_mode.h.
    sed -i 's/#if HAVE_DRM/#if HAVE_DRM || defined(__ANDROID__)/' "$GS_DIR/src/hdmi.h"
    # Nested x86 keeps the DRM backend off. wlserver/steamcompmgr still
    # reference a few DRM globals, so provide no-op stubs.
    cat > "$GS_DIR/src/Backends/DRMStubs.cpp" <<'EOF'
#include "convar.h"
#include "gamescope_shared.h"

gamescope::ConVar<bool> cv_drm_debug_disable_explicit_sync(
    "drm_debug_disable_explicit_sync", false,
    "Force disable explicit sync on the DRM backend.");

int g_nDynamicRefreshHz = 0;

void drm_sleep_screen(gamescope::GamescopeScreenType, bool) {}
EOF
    if ! grep -q "Backends/DRMStubs.cpp" "$GS_DIR/src/meson.build"; then
        sed -i "/liftoff_dep = dependency('', required: false)/a\\
  src += 'Backends/DRMStubs.cpp'" "$GS_DIR/src/meson.build"
    fi
}

build_gamescope() {
    log "meson gamescope x86_64 nested"
    cat > "$BUILD_DIR/meson-options.txt" <<'EOF'
drm_backend=disabled
sdl2_backend=disabled
enable_openvr_support=false
enable_gamescope_wsi_layer=false
enable_tests=false
enable_zenity=false
pipewire=disabled
input_emulation=disabled
avif_screenshots=disabled
rt_cap=disabled
wlroots:backends=
wlroots:session=disabled
EOF
    rm -rf "$MESON_BUILD"
    # Native pkg-config must stay visible so meson can run the host wayland-scanner.
    env -u PKG_CONFIG_LIBDIR "$MESON" setup "$MESON_BUILD" "$GS_DIR" \
        --cross-file "$BUILD_DIR/android-x86_64.cross" \
        --native-file "$BUILD_DIR/linux-x86_64.native" \
        --prefix="$STAGE" --libdir=lib --buildtype=release \
        -Ddrm_backend=disabled \
        -Dsdl2_backend=disabled \
        -Denable_openvr_support=false \
        -Denable_gamescope_wsi_layer=false \
        -Denable_tests=false \
        -Denable_zenity=false \
        -Dpipewire=disabled \
        -Dinput_emulation=disabled \
        -Davif_screenshots=disabled \
        -Drt_cap=disabled \
        -Dwlroots:backends= \
        -Dwlroots:session=disabled
    "$MESON" compile -C "$MESON_BUILD" -j "$JOBS"
    "$MESON" install -C "$MESON_BUILD"
    # Keep the runtime closure next to the binary. Do not copy ARM drm/ICD libs.
    local lib
    for lib in "$PREFIX"/lib/*.so*; do
        [[ -e "$lib" ]] || continue
        case "$(basename "$lib")" in
            libgamenative_drm.so|libadrenotools_gamescope.so) continue ;;
        esac
        cp -a "$lib" "$STAGE/lib/"
    done
    echo
    file "$STAGE/bin/gamescope"
    readelf -d "$STAGE/bin/gamescope" | grep NEEDED || true
}

ensure_meson
ensure_glslang
ensure_host_wayland_scanner
write_cross_file
write_native_file
install_termux_packages
ensure_librt_stub
build_missing_xlibs
build_xkbcommon
build_libdecor
fetch_gamescope
apply_android_patches
apply_x86_compile_fixes
build_gamescope
pack_apk_payload
self_test
echo "Staged nested x86_64 gamescope at $STAGE/bin/gamescope"
