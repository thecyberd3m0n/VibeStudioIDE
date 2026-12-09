#!/bin/bash
# Fetches pinned Termux .debs (proot, talloc, android-shmem) and places them as jniLibs/<abi>/lib*.so.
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
    if ! command -v curl >/dev/null 2>&1; then
        missing="$missing curl"; brew_pkgs="$brew_pkgs curl"; apt_pkgs="$apt_pkgs curl"
    fi
    if ! command -v dpkg-deb >/dev/null 2>&1; then
        missing="$missing dpkg-deb"; brew_pkgs="$brew_pkgs dpkg"; apt_pkgs="$apt_pkgs dpkg"
    fi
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

fetch_arch() {
    local ARCH=$1 ABI=$2
    local OUT="app/src/main/jniLibs/$ABI"
    mkdir -p "$OUT"
    local W
    W=$(mktemp -d "$TMP_BASE/vibestudio-bootstrap.XXXXXX")
    trap "rm -rf '$W'" RETURN

    for name in proot talloc shmem; do
        local url sha f
        url=$(prop "$name.$ARCH.url"); sha=$(prop "$name.$ARCH.sha256")
        [ -n "$url" ] && [ -n "$sha" ] || { echo "No pinned $name for $ARCH in $PROPS" >&2; exit 1; }
        f="$CACHE/$(basename "$url")"
        [ -f "$f" ] || { echo "Downloading $url" >&2; curl -fsSL "$url" -o "$f"; }
        if [ "$(sha256_file "$f")" != "$sha" ]; then
            rm -f "$f"; echo "SHA-256 mismatch for $url" >&2; exit 1
        fi
        dpkg-deb -x "$f" "$W/$name"
    done

    cp -L "$W/proot/$U/bin/proot" "$OUT/libproot.so"
    cp -L "$W/proot/$U/libexec/proot/loader" "$OUT/libprootloader.so"
    cp -L "$W/talloc/$U/lib/libtalloc.so.2" "$OUT/libtalloc.so"
    cp -L "$W/shmem/$U/lib/libandroid-shmem.so" "$OUT/libandroid-shmem.so"
    # Rewrite Termux RUNPATH to $ORIGIN and libtalloc.so.2 to libtalloc.so in-place (same byte length,
    # NUL-padded) so Android's linker finds co-located libs without LD_LIBRARY_PATH hacks.
    python3 - "$OUT/libproot.so" "$OUT/libtalloc.so" "$OUT/libandroid-shmem.so" <<'PY'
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
    chmod 755 "$OUT"/lib{proot,prootloader,talloc,android-shmem}.so
    echo "proot binaries placed in $OUT"
}

case "${1:-aarch64}" in
    aarch64|arm64-v8a) fetch_arch aarch64 arm64-v8a ;;
    x86_64)            fetch_arch x86_64  x86_64 ;;
    all)               fetch_arch aarch64 arm64-v8a; fetch_arch x86_64 x86_64 ;;
    *) echo "Usage: $0 [aarch64|x86_64|all]" >&2; exit 1 ;;
esac
