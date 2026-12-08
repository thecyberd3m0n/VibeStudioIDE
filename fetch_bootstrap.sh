#!/bin/bash
# Fetches pinned Termux .debs (proot, talloc, android-shmem) and places them as jniLibs/<abi>/lib*.so.
# Usage: ./fetch_bootstrap.sh [aarch64|x86_64|all] (default: aarch64 for standalone build.sh; Gradle passes all)
set -e
PROPS="bootstrap-checksums.properties"
CACHE="${TMPDIR:-/tmp}/vibestudio-bootstrap-cache"
mkdir -p "$CACHE"
U=data/data/com.termux/files/usr

prop() { grep -E "^$1=" "$PROPS" | head -n1 | cut -d= -f2-; }

fetch_arch() {
    local ARCH=$1 ABI=$2
    local OUT="app/src/main/jniLibs/$ABI"
    mkdir -p "$OUT"
    local W
    W=$(mktemp -d -p "${TMPDIR:-/tmp}")
    trap "rm -rf '$W'" RETURN

    for name in proot talloc shmem; do
        local url sha f
        url=$(prop "$name.$ARCH.url"); sha=$(prop "$name.$ARCH.sha256")
        [ -n "$url" ] && [ -n "$sha" ] || { echo "No pinned $name for $ARCH in $PROPS" >&2; exit 1; }
        f="$CACHE/$(basename "$url")"
        [ -f "$f" ] || { echo "Downloading $url" >&2; curl -fsSL "$url" -o "$f"; }
        if [ "$(sha256sum "$f" | cut -d' ' -f1)" != "$sha" ]; then
            rm -f "$f"; echo "SHA-256 mismatch for $url" >&2; exit 1
        fi
        dpkg-deb -x "$f" "$W/$name"
    done

    cp "$W/proot/$U/bin/proot" "$OUT/libproot.so"
    cp "$W/proot/$U/libexec/proot/loader" "$OUT/libprootloader.so"
    cp "$(readlink -f "$W/talloc/$U/lib/libtalloc.so.2")" "$OUT/libtalloc.so"
    cp "$(readlink -f "$W/shmem/$U/lib/libandroid-shmem.so")" "$OUT/libandroid-shmem.so"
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
