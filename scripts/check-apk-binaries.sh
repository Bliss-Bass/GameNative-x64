#!/usr/bin/env bash
# Inventory packaged native binaries and compare them to a known-good APK or tree.
#
# After an upstream merge, prebuilt .so / .tzst / .dll payloads are easy to drop
# even when Kotlin still compiles. This check lists those payloads from an APK,
# or from the modernX64 source tree when a new APK is not built yet, and reports
# missing, added, and size-changed entries.
#
# Usage (from repo root):
#   ./scripts/check-apk-binaries.sh
#   ./scripts/check-apk-binaries.sh --baseline last.apk --current .
#   ./scripts/check-apk-binaries.sh --baseline last.apk --current new.apk
#   ./scripts/check-apk-binaries.sh --list app/build/outputs/apk/modernX64/release/app-modernX64-release.apk
#   ./scripts/check-apk-binaries.sh --self-test
#
# Exit 0 when every baseline payload this port still needs is present.
# Exit 1 when a required or baseline payload is missing.
# Size changes and additions are reported and do not fail the check.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ALLOW_MISSING_DEFAULT="$ROOT/scripts/check-apk-binaries.allow-missing"
FLAVOR_ABI="x86_64"
BASELINE=""
CURRENT=""
LIST_ONLY=""
ALLOW_MISSING="$ALLOW_MISSING_DEFAULT"
SELF_TEST=0

usage() {
    sed -n '2,20p' "$0" | sed 's/^# \?//'
}

die() {
    echo "check-apk-binaries: $*" >&2
    exit 2
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --baseline)
            [[ $# -ge 2 ]] || die "--baseline needs a path"
            BASELINE="$2"
            shift 2
            ;;
        --current)
            [[ $# -ge 2 ]] || die "--current needs a path"
            CURRENT="$2"
            shift 2
            ;;
        --list)
            [[ $# -ge 2 ]] || die "--list needs a path"
            LIST_ONLY="$2"
            shift 2
            ;;
        --allow-missing)
            [[ $# -ge 2 ]] || die "--allow-missing needs a path"
            ALLOW_MISSING="$2"
            shift 2
            ;;
        --self-test)
            SELF_TEST=1
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            die "unknown argument: $1"
            ;;
    esac
done

if ! command -v python3 >/dev/null 2>&1; then
    die "python3 is required"
fi

inventory() {
    local target="$1"
    python3 - "$ROOT" "$target" "$FLAVOR_ABI" <<'PY'
import os, sys, zipfile

root, target, abi = sys.argv[1], sys.argv[2], sys.argv[3]
PAYLOAD_EXT = (
    ".so", ".tzst", ".dll", ".exe", ".dex", ".zip", ".zst", ".tar", ".gz", ".bin",
)

def is_payload(name: str) -> bool:
    if not name or name.endswith("/"):
        return False
    base = name.rsplit("/", 1)[-1]
    lower = name.lower()
    if name.startswith("lib/") and (base.endswith(".so") or ".so." in base):
        return True
    if name.startswith("assets/"):
        if any(base.endswith(ext) for ext in PAYLOAD_EXT):
            return True
        if "/lsfg_vk/" in name or "/gamescope" in lower:
            return True
        if base.endswith(".so") or ".so." in base:
            return True
    return False

def emit(mapping):
    for name in sorted(mapping):
        print(f"{name}\t{mapping[name]}")

def inventory_apk(path):
    mapping = {}
    with zipfile.ZipFile(path) as zf:
        for info in zf.infolist():
            if is_payload(info.filename):
                mapping[info.filename] = info.file_size
    emit(mapping)

def add_file(mapping, apk_name, fs_path):
    mapping[apk_name] = os.path.getsize(fs_path)

def inventory_tree(path):
    mapping = {}
    # Accept either the repo root or an already-extracted APK-like tree.
    if os.path.isdir(os.path.join(path, "lib")) or os.path.isdir(os.path.join(path, "assets")):
        for dirpath, _, files in os.walk(path):
            for fname in files:
                full = os.path.join(dirpath, fname)
                rel = os.path.relpath(full, path).replace(os.sep, "/")
                if is_payload(rel):
                    add_file(mapping, rel, full)
        emit(mapping)
        return

    jni = os.path.join(path, "app", "src", "modernX64", "jniLibs")
    if os.path.isdir(jni):
        for dirpath, _, files in os.walk(jni):
            for fname in files:
                if not (fname.endswith(".so") or ".so." in fname):
                    continue
                full = os.path.join(dirpath, fname)
                rel = os.path.relpath(full, jni).replace(os.sep, "/")
                add_file(mapping, f"lib/{rel}", full)

    # Later roots override earlier ones, matching modernX64 asset srcDirs.
    asset_roots = [
        os.path.join(path, "app", "src", "modern", "assets"),
        os.path.join(path, "app", "src", "modernX64", "assets"),
        os.path.join(path, "app", "src", "main", "assets"),
        os.path.join(path, "app", "build", "generated", "stubTrampoline"),
    ]
    for asset_root in asset_roots:
        if not os.path.isdir(asset_root):
            continue
        for dirpath, _, files in os.walk(asset_root):
            for fname in files:
                full = os.path.join(dirpath, fname)
                rel = os.path.relpath(full, asset_root).replace(os.sep, "/")
                apk_name = f"assets/{rel}"
                if is_payload(apk_name):
                    add_file(mapping, apk_name, full)
    emit(mapping)

if os.path.isfile(target) and target.endswith(".apk"):
    inventory_apk(target)
elif os.path.isdir(target):
    inventory_tree(target)
else:
    sys.stderr.write(f"not an APK or directory: {target}\n")
    sys.exit(2)
PY
}

is_apk() {
    [[ -f "$1" && "$1" == *.apk ]]
}

is_tree() {
    [[ -d "$1" ]]
}

# Maven / AGP JNI that modernX64 packages from dependencies, not from jniLibs.
is_agp_jni() {
    local base="$1"
    case "$base" in
        libandroidx.graphics.path.so|libarchive-jni.so|libdatastore_shared_counter.so|libc++_shared.so)
            return 0
            ;;
        libzstd-jni*.so)
            return 0
            ;;
    esac
    return 1
}

# Generated at assemble time; a source tree will not have it until stubTrampolineDex runs.
is_generated_payload() {
    [[ "$1" == "assets/stub/trampoline.dex" ]]
}

host_asset_const() {
    local name="$1"
    local kt="$ROOT/app/src/main/java/app/gamenative/utils/HostBionicLibs.kt"
    python3 - "$kt" "$name" <<'PY'
import re, sys
text = open(sys.argv[1], encoding="utf-8").read()
name = sys.argv[2]
match = re.search(rf'const val {name} = "([^"]+)"', text)
if not match:
    sys.stderr.write(f"could not parse {name} from HostBionicLibs.kt\n")
    sys.exit(2)
print(match.group(1))
PY
}

critical_names() {
    local vulkan bionic pulse
    vulkan="$(host_asset_const VULKAN_ASSET)"
    bionic="$(host_asset_const BIONIC_LIBS_ASSET)"
    pulse="$(host_asset_const PULSE_ASSET_X86_64)"
    cat <<EOF
lib/${FLAVOR_ABI}/libvulkan_renderer.so
lib/${FLAVOR_ABI}/liblsfg-vk-layer.so
lib/${FLAVOR_ABI}/libgndownload.so
lib/${FLAVOR_ABI}/libwinlator.so
lib/${FLAVOR_ABI}/libexec-redirect.so
lib/${FLAVOR_ABI}/libproot-linux.so
lib/${FLAVOR_ABI}/libandroid-sysvshm.so
lib/${FLAVOR_ABI}/libandroid-shmem.so
lib/${FLAVOR_ABI}/libahbimage.so
assets/${vulkan}
assets/${bionic}
assets/${pulse}
assets/lsfg_vk/android_x86_64/VkLayer_LS_frame_generation.json
EOF
}

load_allow_missing() {
    local file="$1"
    [[ -f "$file" ]] || return 0
    python3 - "$file" <<'PY'
import sys
for raw in open(sys.argv[1], encoding="utf-8"):
    line = raw.split("#", 1)[0].strip()
    if line:
        print(line)
PY
}

allowed() {
    local name="$1"
    local item
    for item in "${ALLOW_LIST[@]+"${ALLOW_LIST[@]}"}"; do
        if [[ "$item" == "$name" ]]; then
            return 0
        fi
        # Prefix match when the allow entry ends with /
        if [[ "$item" == */ && "$name" == "$item"* ]]; then
            return 0
        fi
    done
    return 1
}

default_baseline() {
    local local_apk="$ROOT/app/build/outputs/apk/modernX64/release/app-modernX64-release.apk"
    if [[ -n "${GAMENATIVE_BASELINE_APK:-}" && -f "$GAMENATIVE_BASELINE_APK" ]]; then
        echo "$GAMENATIVE_BASELINE_APK"
        return
    fi
    if [[ -f "$local_apk" ]]; then
        echo "$local_apk"
        return
    fi
    return 1
}

run_self_test() {
    local tmp fail=0
    tmp="$(mktemp -d)"
    trap 'rm -rf "$tmp"' RETURN

    python3 - "$tmp" <<'PY'
import os, zipfile, sys
tmp = sys.argv[1]

def write_apk(path, entries):
    with zipfile.ZipFile(path, "w") as zf:
        for name, data in entries.items():
            zf.writestr(name, data)

write_apk(os.path.join(tmp, "base.apk"), {
    "lib/x86_64/libvulkan_renderer.so": b"renderer-v1",
    "lib/x86_64/liblsfg-vk-layer.so": b"lsfg-layer",
    "lib/x86_64/libgndownload.so": b"download",
    "lib/x86_64/libwinlator.so": b"winlator",
    "lib/x86_64/libexec-redirect.so": b"exec",
    "lib/x86_64/libproot-linux.so": b"proot",
    "lib/x86_64/libandroid-sysvshm.so": b"shm",
    "lib/x86_64/libandroid-shmem.so": b"shmem",
    "lib/x86_64/libahbimage.so": b"ahb",
    "lib/x86_64/libzstd-jni-1.5.7-5.so": b"maven",
    "assets/vulkan-x86_64-20261110.tzst": b"vk",
    "assets/bionic-libs-x86_64-20261110.tzst": b"bionic",
    "assets/pulseaudio-gamenative-x86_64-20260827.tzst": b"pulse",
    "assets/lsfg_vk/android_x86_64/VkLayer_LS_frame_generation.json": b"{}",
    "assets/old-payload.tzst": b"old",
    "classes.dex": b"not-a-payload",
})
write_apk(os.path.join(tmp, "same.apk"), {
    "lib/x86_64/libvulkan_renderer.so": b"renderer-v1",
    "lib/x86_64/liblsfg-vk-layer.so": b"lsfg-layer",
    "lib/x86_64/libgndownload.so": b"download",
    "lib/x86_64/libwinlator.so": b"winlator",
    "lib/x86_64/libexec-redirect.so": b"exec",
    "lib/x86_64/libproot-linux.so": b"proot",
    "lib/x86_64/libandroid-sysvshm.so": b"shm",
    "lib/x86_64/libandroid-shmem.so": b"shmem",
    "lib/x86_64/libahbimage.so": b"ahb",
    "lib/x86_64/libzstd-jni-1.5.7-5.so": b"maven",
    "assets/vulkan-x86_64-20261110.tzst": b"vk",
    "assets/bionic-libs-x86_64-20261110.tzst": b"bionic",
    "assets/pulseaudio-gamenative-x86_64-20260827.tzst": b"pulse",
    "assets/lsfg_vk/android_x86_64/VkLayer_LS_frame_generation.json": b"{}",
    "assets/old-payload.tzst": b"old",
})
write_apk(os.path.join(tmp, "changed.apk"), {
    "lib/x86_64/libvulkan_renderer.so": b"renderer-v2-bigger",
    "lib/x86_64/liblsfg-vk-layer.so": b"lsfg-layer",
    "lib/x86_64/libgndownload.so": b"download",
    "lib/x86_64/libwinlator.so": b"winlator",
    "lib/x86_64/libexec-redirect.so": b"exec",
    "lib/x86_64/libproot-linux.so": b"proot",
    "lib/x86_64/libandroid-sysvshm.so": b"shm",
    "lib/x86_64/libandroid-shmem.so": b"shmem",
    "lib/x86_64/libahbimage.so": b"ahb",
    "lib/x86_64/libzstd-jni-1.5.7-5.so": b"maven",
    "assets/vulkan-x86_64-20261110.tzst": b"vk",
    "assets/bionic-libs-x86_64-20261110.tzst": b"bionic",
    "assets/pulseaudio-gamenative-x86_64-20260827.tzst": b"pulse",
    "assets/lsfg_vk/android_x86_64/VkLayer_LS_frame_generation.json": b"{}",
    "assets/new-payload.tzst": b"new",
})
write_apk(os.path.join(tmp, "missing-critical.apk"), {
    "lib/x86_64/liblsfg-vk-layer.so": b"lsfg-layer",
    "assets/old-payload.tzst": b"old",
})

tree = os.path.join(tmp, "tree")
jni = os.path.join(tree, "app", "src", "modernX64", "jniLibs", "x86_64")
assets = os.path.join(tree, "app", "src", "modernX64", "assets")
lsfg = os.path.join(tree, "app", "src", "main", "assets", "lsfg_vk", "android_x86_64")
os.makedirs(jni)
os.makedirs(assets)
os.makedirs(lsfg)
open(os.path.join(jni, "libvulkan_renderer.so"), "wb").write(b"renderer-v1")
open(os.path.join(jni, "liblsfg-vk-layer.so"), "wb").write(b"lsfg-layer")
open(os.path.join(jni, "libgndownload.so"), "wb").write(b"download")
open(os.path.join(jni, "libwinlator.so"), "wb").write(b"winlator")
open(os.path.join(jni, "libexec-redirect.so"), "wb").write(b"exec")
open(os.path.join(jni, "libproot-linux.so"), "wb").write(b"proot")
open(os.path.join(jni, "libandroid-sysvshm.so"), "wb").write(b"shm")
open(os.path.join(jni, "libandroid-shmem.so"), "wb").write(b"shmem")
open(os.path.join(jni, "libahbimage.so"), "wb").write(b"ahb")
open(os.path.join(assets, "vulkan-x86_64-20261110.tzst"), "wb").write(b"vk")
open(os.path.join(assets, "bionic-libs-x86_64-20261110.tzst"), "wb").write(b"bionic")
open(os.path.join(assets, "pulseaudio-gamenative-x86_64-20260827.tzst"), "wb").write(b"pulse")
open(os.path.join(lsfg, "VkLayer_LS_frame_generation.json"), "wb").write(b"{}")
open(os.path.join(assets, "old-payload.tzst"), "wb").write(b"old")
# HostBionicLibs.kt is required for critical names; copy from the real repo via caller.
PY
    mkdir -p "$tmp/tree/app/src/main/java/app/gamenative/utils"
    cp "$ROOT/app/src/main/java/app/gamenative/utils/HostBionicLibs.kt" \
        "$tmp/tree/app/src/main/java/app/gamenative/utils/HostBionicLibs.kt"

    echo "self-test: identical APKs"
    if ! "$ROOT/scripts/check-apk-binaries.sh" --baseline "$tmp/base.apk" --current "$tmp/same.apk" >/dev/null; then
        echo "FAIL: identical APKs should pass" >&2
        fail=1
    fi

    echo "self-test: missing payload fails"
    if "$ROOT/scripts/check-apk-binaries.sh" --baseline "$tmp/base.apk" --current "$tmp/changed.apk" >/dev/null; then
        echo "FAIL: missing old-payload.tzst should fail" >&2
        fail=1
    fi

    echo "self-test: allow-missing documents an intentional drop"
    printf '%s\n' "assets/old-payload.tzst" > "$tmp/allow"
    if ! "$ROOT/scripts/check-apk-binaries.sh" --baseline "$tmp/base.apk" --current "$tmp/changed.apk" --allow-missing "$tmp/allow" >/dev/null; then
        echo "FAIL: allow-missing should pass the documented drop" >&2
        fail=1
    fi

    echo "self-test: missing critical lib fails even with allow-missing"
    if "$ROOT/scripts/check-apk-binaries.sh" --baseline "$tmp/base.apk" --current "$tmp/missing-critical.apk" --allow-missing "$tmp/allow" >/dev/null; then
        echo "FAIL: missing libvulkan_renderer.so should fail" >&2
        fail=1
    fi

    echo "self-test: APK baseline vs source tree"
    # The fixture tree is incomplete versus HostBionicLibs only if files were not written.
    # Compare using the fixture tree as --current by pointing ROOT via a copied script? The
    # script always reads HostBionicLibs from the real repo, and inventories --current tree
    # paths under that tree argument. Critical names still come from the real repo, which
    # matches the fixture asset names.
    if ! "$ROOT/scripts/check-apk-binaries.sh" --baseline "$tmp/base.apk" --current "$tmp/tree" >/dev/null; then
        echo "FAIL: matching source tree should pass against the baseline APK" >&2
        fail=1
    fi

    if [[ "$fail" -ne 0 ]]; then
        echo "self-test failed" >&2
        exit 1
    fi
    echo "self-test passed"
}

if [[ "$SELF_TEST" -eq 1 ]]; then
    run_self_test
    exit 0
fi

if [[ -n "$LIST_ONLY" ]]; then
    inventory "$LIST_ONLY"
    exit 0
fi

if [[ -z "$CURRENT" ]]; then
    CURRENT="$ROOT"
fi
if [[ -z "$BASELINE" ]]; then
    if ! BASELINE="$(default_baseline)"; then
        die "no baseline APK found. Pass --baseline, set GAMENATIVE_BASELINE_APK, or keep the last modernX64 release APK at app/build/outputs/apk/modernX64/release/app-modernX64-release.apk"
    fi
fi

[[ -e "$BASELINE" ]] || die "baseline not found: $BASELINE"
[[ -e "$CURRENT" ]] || die "current not found: $CURRENT"

ALLOW_LIST=()
while IFS= read -r line; do
    [[ -n "$line" ]] && ALLOW_LIST+=("$line")
done < <(load_allow_missing "$ALLOW_MISSING")

BASE_INV="$(mktemp)"
CUR_INV="$(mktemp)"
trap 'rm -f "$BASE_INV" "$CUR_INV"' EXIT
inventory "$BASELINE" > "$BASE_INV"
inventory "$CURRENT" > "$CUR_INV"

CURRENT_IS_TREE=0
if is_tree "$CURRENT" && ! is_apk "$CURRENT"; then
    CURRENT_IS_TREE=1
fi

declare -A BASE_SIZE=()
declare -A CUR_SIZE=()
while IFS=$'\t' read -r name size; do
    [[ -n "$name" ]] || continue
    BASE_SIZE["$name"]="$size"
done < "$BASE_INV"
while IFS=$'\t' read -r name size; do
    [[ -n "$name" ]] || continue
    CUR_SIZE["$name"]="$size"
done < "$CUR_INV"

skip_for_tree_compare() {
    local name="$1"
    local base="${name##*/}"
    if [[ "$CURRENT_IS_TREE" -eq 1 ]]; then
        if is_generated_payload "$name"; then
            return 0
        fi
        if [[ "$name" == lib/* ]] && is_agp_jni "$base"; then
            return 0
        fi
    fi
    return 1
}

missing=()
added=()
changed=()
allowed_missing=()

for name in "${!BASE_SIZE[@]}"; do
    if skip_for_tree_compare "$name"; then
        continue
    fi
    if [[ -z "${CUR_SIZE[$name]+x}" ]]; then
        if allowed "$name"; then
            allowed_missing+=("$name")
        else
            missing+=("$name")
        fi
    elif [[ "${BASE_SIZE[$name]}" != "${CUR_SIZE[$name]}" ]]; then
        changed+=("$name")
    fi
done

for name in "${!CUR_SIZE[@]}"; do
    if skip_for_tree_compare "$name"; then
        continue
    fi
    if [[ -z "${BASE_SIZE[$name]+x}" ]]; then
        added+=("$name")
    fi
done

critical_missing=()
while IFS= read -r name; do
    [[ -n "$name" ]] || continue
    if [[ -z "${CUR_SIZE[$name]+x}" ]]; then
        critical_missing+=("$name")
    fi
done < <(critical_names)

# HostBionic / linux-services helpers live on the OS image, not in the APK.
hostns_note="not packaged (expected: linux-services / HostBionic host binaries live on the OS image)"
for name in "${!CUR_SIZE[@]}"; do
    case "$name" in
        *hostns*|*gamenative-hostns*|*linux-services*)
            hostns_note="found $name"
            break
            ;;
    esac
done

sort_print() {
    if [[ $# -eq 0 ]]; then
        return
    fi
    printf '%s\n' "$@" | LC_ALL=C sort
}

echo "baseline: $BASELINE"
echo "current:  $CURRENT"
echo "baseline payloads: ${#BASE_SIZE[@]}"
echo "current payloads:  ${#CUR_SIZE[@]}"
echo
echo "missing (${#missing[@]}):"
if [[ ${#missing[@]} -gt 0 ]]; then
    while IFS= read -r name; do
        echo "  - $name  (${BASE_SIZE[$name]} bytes in baseline)"
    done < <(sort_print "${missing[@]}")
fi
echo "intentionally removed (${#allowed_missing[@]}):"
if [[ ${#allowed_missing[@]} -gt 0 ]]; then
    while IFS= read -r name; do
        echo "  ~ $name"
    done < <(sort_print "${allowed_missing[@]}")
fi
echo "added (${#added[@]}):"
if [[ ${#added[@]} -gt 0 ]]; then
    while IFS= read -r name; do
        echo "  + $name  (${CUR_SIZE[$name]} bytes)"
    done < <(sort_print "${added[@]}")
fi
echo "size-changed (${#changed[@]}):"
if [[ ${#changed[@]} -gt 0 ]]; then
    while IFS= read -r name; do
        echo "  * $name  ${BASE_SIZE[$name]} -> ${CUR_SIZE[$name]}"
    done < <(sort_print "${changed[@]}")
fi
echo
echo "x64-critical missing (${#critical_missing[@]}):"
if [[ ${#critical_missing[@]} -gt 0 ]]; then
    while IFS= read -r name; do
        echo "  ! $name"
    done < <(sort_print "${critical_missing[@]}")
fi
echo "linux-services / HostBionic host bins: $hostns_note"

fail=0
if [[ ${#missing[@]} -gt 0 ]]; then
    echo
    echo "FAIL: baseline payloads missing from current. Restore them, or document an intentional removal in $ALLOW_MISSING"
    fail=1
fi
if [[ ${#critical_missing[@]} -gt 0 ]]; then
    echo
    echo "FAIL: x64-critical payloads missing from current"
    fail=1
fi
if [[ "$fail" -eq 0 ]]; then
    echo
    echo "OK: no required payloads missing"
fi
exit "$fail"
