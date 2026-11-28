#!/bin/bash
# Fetches pinned bootstrap + proot (see libtermux-android/bootstrap-checksums.properties),
# verifies SHA-256 and places libbash/libapt/libdpkg/libtar/libproot.so into app/src/main/jniLibs/arm64-v8a.
# Only aarch64 is published for now.
set -e
PROPS="libtermux-android/bootstrap-checksums.properties"
ARCH=aarch64; ABI=arm64-v8a
OUT="app/src/main/jniLibs/$ABI"
CACHE="${TMPDIR:-/tmp}/vibestudio-bootstrap-cache"
mkdir -p "$OUT" "$CACHE"

prop() { grep -E "^$1=" "$PROPS" | head -n1 | cut -d= -f2-; }
fetch() { # kind -> prints file path
    local kind=$1 url sha f
    url=$(prop "$kind.$ARCH.url"); sha=$(prop "$kind.$ARCH.sha256")
    [ -n "$url" ] && [ -n "$sha" ] || { echo "No pinned $kind for $ARCH in $PROPS" >&2; exit 1; }
    f="$CACHE/$(basename "$url" | sed 's/%2B/+/g')"
    [ -f "$f" ] || { echo "Downloading $url" >&2; curl -fsSL "$url" -o "$f"; }
    if [ "$(sha256sum "$f" | cut -d' ' -f1)" != "$sha" ]; then
        rm -f "$f"; echo "SHA-256 mismatch for $url" >&2; exit 1
    fi
    echo "$f"
}

ZIP=$(fetch bootstrap); DEB=$(fetch proot)
W=$(mktemp -d -p "${TMPDIR:-/tmp}"); trap 'rm -rf "$W"' EXIT
for b in bash apt dpkg tar; do
    unzip -q -o -j "$ZIP" "bin/$b" -d "$W"
    cp "$W/$b" "$OUT/lib$b.so"; chmod 755 "$OUT/lib$b.so"
done
dpkg-deb -x "$DEB" "$W/proot"
cp "$W/proot/data/data/com.termux/files/usr/bin/proot" "$OUT/libproot.so"; chmod 755 "$OUT/libproot.so"
echo "Bootstrap binaries placed in $OUT"
