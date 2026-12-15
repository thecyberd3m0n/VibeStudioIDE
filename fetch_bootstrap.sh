#!/bin/bash
# Fetches pinned Termux libtalloc and builds patched termux/proot (+ loader) into jniLibs/<abi>/lib*.so.
# Usage: ./fetch_bootstrap.sh [aarch64|x86_64|all] (default: aarch64 for standalone build.sh; Gradle passes all)
set -e

# Android Studio on macOS often runs Gradle with a minimal PATH that omits Homebrew.
for p in /usr/local/bin /opt/homebrew/bin; do
    [ -d "$p" ] && case ":$PATH:" in *":$p:"*) ;; *) PATH="$p:$PATH" ;; esac
done
export PATH

check_deps() {
    local os missing="" brew_pkgs="" apt_pkgs="" py
    os="$(uname -s)"
    for cmd in curl dpkg-deb tar patch make; do
        if ! command -v "$cmd" >/dev/null 2>&1; then
            missing="$missing $cmd"
            case "$cmd" in
                dpkg-deb) brew_pkgs="$brew_pkgs dpkg"; apt_pkgs="$apt_pkgs dpkg" ;;
                *)        brew_pkgs="$brew_pkgs $cmd"; apt_pkgs="$apt_pkgs $cmd" ;;
            esac
        fi
    done
    if ! command -v sha256sum >/dev/null 2>&1 && ! command -v shasum >/dev/null 2>&1; then
        missing="$missing sha256sum"; brew_pkgs="$brew_pkgs coreutils"; apt_pkgs="$apt_pkgs coreutils"
    fi
    py="$(command -v python3 2>/dev/null || true)"
    if [ -z "$py" ] || { [ "$os" = "Darwin" ] && [ "$py" = "/usr/bin/python3" ] && ! xcode-select -p >/dev/null 2>&1; }; then
        missing="$missing python3"; brew_pkgs="$brew_pkgs python"; apt_pkgs="$apt_pkgs python3"
    fi
    if [ -n "$missing" ]; then
        echo "ERROR: Missing required build dependencies:$missing" >&2
        if [ "$os" = "Darwin" ]; then
            echo "Install them on macOS with Homebrew:" >&2
            echo "  brew install$brew_pkgs" >&2
            echo "If already installed via Homebrew, restart Android Studio so it picks up /opt/homebrew/bin (or /usr/local/bin)." >&2
        else
            echo "Install them with your package manager, e.g.:" >&2
            echo "  sudo apt-get install$apt_pkgs" >&2
        fi
        exit 1
    fi
}

check_deps

PROPS="bootstrap-checksums.properties"
PATCH_DIR="tools/proot-patches"
TMP_BASE="${TMPDIR:-/tmp}"
TMP_BASE="${TMP_BASE%/}"
CACHE="$TMP_BASE/vibestudio-bootstrap-cache"
mkdir -p "$CACHE"
U=data/data/com.termux/files/usr

prop() { grep -E "^$1=" "$PROPS" | head -n1 | cut -d= -f2-; }

sha256_file() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        shasum -a 256 "$1" | awk '{print $1}'
    fi
}

fetch_pinned() {
    local key=$1 url sha f
    url=$(prop "$key.url"); sha=$(prop "$key.sha256")
    [ -n "$url" ] && [ -n "$sha" ] || { echo "No pinned $key in $PROPS" >&2; exit 1; }
    f="$CACHE/$(basename "$url")"
    [ -f "$f" ] || { echo "Downloading $url" >&2; curl -fsSL "$url" -o "$f"; }
    if [ "$(sha256_file "$f")" != "$sha" ]; then
        rm -f "$f"; echo "SHA-256 mismatch for $url" >&2; exit 1
    fi
    printf '%s\n' "$f"
}

find_ndk_bin() {
    local ndk="" sdk="" ver=""
    ver=$(grep -E 'ndkVersion[[:space:]]+"[^"]+"' app/build.gradle 2>/dev/null | head -n1 | cut -d'"' -f2 || true)
    for cand in "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_ROOT:-}"; do
        [ -n "$cand" ] && [ -d "$cand/toolchains/llvm/prebuilt" ] && { ndk="$cand"; break; }
    done
    if [ -z "$ndk" ]; then
        if [ -f local.properties ]; then
            sdk=$(grep -E '^sdk\.dir=' local.properties | head -n1 | cut -d= -f2- | sed 's/\\//g' || true)
        fi
        for s in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$sdk" "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do
            [ -n "$s" ] && [ -d "$s/ndk" ] || continue
            if [ -n "$ver" ] && [ -d "$s/ndk/$ver/toolchains/llvm/prebuilt" ]; then
                ndk="$s/ndk/$ver"; break
            fi
            cand=$(ls -d "$s/ndk/"* 2>/dev/null | sort -V | tail -n1 || true)
            if [ -n "$cand" ] && [ -d "$cand/toolchains/llvm/prebuilt" ]; then
                ndk="$cand"; break
            fi
        done
    fi
    [ -n "$ndk" ] || return 1
    local host_tag
    case "$(uname -s)" in
        Darwin) host_tag="darwin-x86_64" ;;
        *)      host_tag="linux-x86_64" ;;
    esac
    [ -d "$ndk/toolchains/llvm/prebuilt/$host_tag/bin" ] || return 1
    printf '%s\n' "$ndk/toolchains/llvm/prebuilt/$host_tag/bin"
}

PROOT_TAR=$(fetch_pinned "proot.src")
NDK_BIN=$(find_ndk_bin || true)
JOBS=$(nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo 4)

build_arch() {
    local ARCH=$1 ABI=$2 TRIPLE=$3
    local OUT="$PWD/app/src/main/jniLibs/$ABI"
    mkdir -p "$OUT"
    local W
    W=$(mktemp -d "$TMP_BASE/vibestudio-bootstrap.XXXXXX")
    trap "rm -rf '$W'" RETURN

    local talloc_deb
    talloc_deb=$(fetch_pinned "talloc.$ARCH")
    dpkg-deb -x "$talloc_deb" "$W/talloc"

    cp -L "$W/talloc/$U/lib/libtalloc.so.2" "$OUT/libtalloc.so"
    # Rewrite Termux RUNPATH to $ORIGIN and SONAME libtalloc.so.2 to libtalloc.so in-place.
    python3 - "$OUT/libtalloc.so" <<'PY'
import sys
for path in sys.argv[1:]:
    data = bytearray(open(path, "rb").read())
    for old, new in ((b"/data/data/com.termux/files/usr/lib\0", b"$ORIGIN\0"), (b"libtalloc.so.2\0", b"libtalloc.so\0")):
        repl = new.ljust(len(old), b"\0")
        i = 0
        while (i := data.find(old, i)) != -1:
            data[i:i + len(old)] = repl
            i += len(old)
    open(path, "wb").write(data)
PY

    mkdir -p "$W/proot"
    tar -xzf "$PROOT_TAR" -C "$W/proot" --strip-components=1
    if [ -d "$PATCH_DIR" ]; then
        for p in "$PATCH_DIR"/*.patch; do
            [ -f "$p" ] || continue
            patch -d "$W/proot" -p1 -l -s < "$p"
        done
    fi

    local CC_BIN STRIP_BIN OBJCOPY_BIN OBJDUMP_BIN
    if [ -n "$NDK_BIN" ]; then
        CC_BIN="$NDK_BIN/${TRIPLE}26-clang"
        STRIP_BIN="$NDK_BIN/llvm-strip"
        OBJCOPY_BIN="$NDK_BIN/llvm-objcopy"
        OBJDUMP_BIN="$NDK_BIN/llvm-objdump"
    elif [ "$(uname -o 2>/dev/null || true)" = "Android" ] && [ "$(uname -m)" = "$ARCH" ] && command -v clang >/dev/null 2>&1; then
        CC_BIN="$(command -v clang)"
        STRIP_BIN="$(command -v llvm-strip || command -v strip)"
        OBJCOPY_BIN="$(command -v llvm-objcopy || command -v objcopy)"
        OBJDUMP_BIN="$(command -v llvm-objdump || command -v objdump)"
    else
        echo "ERROR: Android NDK not found (set ANDROID_NDK_HOME or ANDROID_HOME with NDK installed)." >&2
        exit 1
    fi

    echo "Building patched proot ($ABI)..." >&2
    make -C "$W/proot/src" -f GNUmakefile -j"$JOBS" \
        CC="$CC_BIN" \
        STRIP="$STRIP_BIN" \
        OBJCOPY="$OBJCOPY_BIN" \
        OBJDUMP="$OBJDUMP_BIN" \
        PROOT_UNBUNDLE_LOADER=/usr/libexec/proot \
        HAS_LOADER_32BIT= \
        CPPFLAGS="-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -I. -I$W/talloc/$U/include" \
        CFLAGS="-Wall -Wextra -O2 -DPROOT_UNBUNDLE_LOADER=\\\"/usr/libexec/proot\\\"" \
        LDFLAGS="-L$OUT -ltalloc -Wl,-rpath,'\$\$ORIGIN' -Wl,-z,noexecstack -Wl,-z,max-page-size=16384" \
        proot loader/loader >/dev/null

    "$STRIP_BIN" --strip-unneeded "$W/proot/src/proot"
    cp "$W/proot/src/proot" "$OUT/libproot.so"
    cp "$W/proot/src/loader/loader" "$OUT/libprootloader.so"
    rm -f "$OUT/libandroid-shmem.so"
    chmod 755 "$OUT"/lib{proot,prootloader,talloc}.so
    echo "Patched proot binaries placed in $OUT"
}

case "${1:-aarch64}" in
    aarch64|arm64-v8a) build_arch aarch64 arm64-v8a aarch64-linux-android ;;
    x86_64)            build_arch x86_64  x86_64    x86_64-linux-android ;;
    all)               build_arch aarch64 arm64-v8a aarch64-linux-android; build_arch x86_64 x86_64 x86_64-linux-android ;;
    *) echo "Usage: $0 [aarch64|x86_64|all]" >&2; exit 1 ;;
esac
