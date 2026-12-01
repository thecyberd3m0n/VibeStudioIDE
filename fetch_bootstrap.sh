#!/bin/bash
# Fetches pinned Termux .debs (proot, talloc, android-shmem) and places them as jniLibs/arm64-v8a/lib*.so
set -e
PROPS="bootstrap-checksums.properties"
ARCH=aarch64; ABI=arm64-v8a
OUT="app/src/main/jniLibs/$ABI"
CACHE="${TMPDIR:-/tmp}/vibestudio-bootstrap-cache"
mkdir -p "$OUT" "$CACHE"
U=data/data/com.termux/files/usr

prop() { grep -E "^$1=" "$PROPS" | head -n1 | cut -d= -f2-; }
fetch_extract() { # name -> extracts the deb into $W/<name>
    local name=$1 url sha f
    url=$(prop "$name.$ARCH.url"); sha=$(prop "$name.$ARCH.sha256")
    [ -n "$url" ] && [ -n "$sha" ] || { echo "No pinned $name for $ARCH in $PROPS" >&2; exit 1; }
    f="$CACHE/$(basename "$url")"
    [ -f "$f" ] || { echo "Downloading $url" >&2; curl -fsSL "$url" -o "$f"; }
    if [ "$(sha256sum "$f" | cut -d' ' -f1)" != "$sha" ]; then
        rm -f "$f"; echo "SHA-256 mismatch for $url" >&2; exit 1
    fi
    dpkg-deb -x "$f" "$W/$name"
}

W=$(mktemp -d -p "${TMPDIR:-/tmp}"); trap 'rm -rf "$W"' EXIT
for n in proot talloc shmem; do fetch_extract $n; done
cp "$W/proot/$U/bin/proot" "$OUT/libproot.so"
cp "$W/proot/$U/libexec/proot/loader" "$OUT/libprootloader.so"
cp "$(readlink -f "$W/talloc/$U/lib/libtalloc.so.2")" "$OUT/libtalloc.so"
cp "$(readlink -f "$W/shmem/$U/lib/libandroid-shmem.so")" "$OUT/libandroid-shmem.so"
chmod 755 "$OUT"/lib{proot,prootloader,talloc,android-shmem}.so
echo "proot binaries placed in $OUT"
