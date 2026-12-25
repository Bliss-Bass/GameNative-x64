#!/bin/sh
# Build the glibc x86_64 SysV SHM interposer Ubuntu guests LD_PRELOAD.
# The Android/bionic libandroid-sysvshm.so cannot load in the Ubuntu rootfs.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
SRC="$ROOT/app/src/main/cpp/winlator/sysvshm_interposer.c"
OUT_DIR="$ROOT/app/src/modernX64/assets"
OUT="$OUT_DIR/libgamenative-sysvshm-glibc-x86_64.so"
CC=${CC:-x86_64-linux-gnu-gcc}

mkdir -p "$OUT_DIR"
"$CC" -shared -fPIC -O2 -Wall -Wextra -o "$OUT" "$SRC" -lpthread -ldl
file "$OUT" | grep -q 'x86-64' || {
    echo "build-linux-sysvshm: $OUT is not x86-64" >&2
    exit 1
}
if readelf -l "$OUT" | grep -q 'Requesting program interpreter: /system/bin/linker'; then
    echo "build-linux-sysvshm: $OUT is an Android binary" >&2
    exit 1
fi
nm -D "$OUT" | grep -q ' shmget$' || {
    echo "build-linux-sysvshm: $OUT does not export shmget" >&2
    exit 1
}
nm -D "$OUT" | grep -q ' semget$' || {
    echo "build-linux-sysvshm: $OUT does not export semget" >&2
    exit 1
}
nm -D "$OUT" | grep -q ' getresuid$' || {
    echo "build-linux-sysvshm: $OUT does not export getresuid" >&2
    exit 1
}
echo "staged $OUT"
