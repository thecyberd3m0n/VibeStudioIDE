#!/usr/bin/env bash
# Fetches the CI-built Debian rootfs from GitHub (rootfs-v* release or latest debian-rootfs.yml artifact)
# and stages debian-rootfs-<arch>.rfs + .sha256 into <dest> (default: app/src/debug/assets).
# Usage: bash tools/fetch-rootfs.sh [dest] [arm64|amd64|all]
set -euo pipefail

DEST="${1:-app/src/debug/assets}"
ARCH_ARG="${2:-all}"
REPO="${ROOTFS_REPO:-thecyberd3m0n/VibeStudioIDE}"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/vibestudio-rootfs"

verify_asset() { # dir, asset
    [ -f "$1/$2" ] && [ -f "$1/$2.sha256" ] && (cd "$1" && sha256sum -c "$2.sha256" >/dev/null 2>&1)
}

fetch_arch() {
    local arch="$1"
    local asset="debian-rootfs-$arch.rfs"

    if verify_asset "$DEST" "$asset"; then
        echo "Debian rootfs ($arch) already staged in $DEST"
        return 0
    fi

    mkdir -p "$DEST" "$CACHE"

    if ! verify_asset "$CACHE" "$asset"; then
        local W
        W="$(mktemp -d)"
        trap "rm -rf '$W'" RETURN

        # Prefer a published rootfs-v* GitHub release (works without gh auth), else fall back to latest CI artifact.
        local release_urls=""
        if command -v curl >/dev/null 2>&1; then
            release_urls="$(curl -fsSL "https://api.github.com/repos/$REPO/releases?per_page=20" 2>/dev/null \
                | python3 -c '
import json, sys
arch = sys.argv[1]
wanted = {f"debian-rootfs-{arch}.rfs", f"debian-rootfs-{arch}.rfs.sha256"}
if arch == "arm64":
    wanted |= {"debian-rootfs.rfs", "debian-rootfs.rfs.sha256", "debian-bookworm-arm64.tar.zst", "debian-bookworm-arm64.tar.zst.sha256"}
for r in json.load(sys.stdin):
    if r.get("tag_name", "").startswith("rootfs-v"):
        for a in r.get("assets", []):
            if a["name"] in wanted:
                print(a["name"], a["browser_download_url"])
        break
' "$arch" 2>/dev/null || true)"
        fi

        if [ -n "$release_urls" ]; then
            echo "Downloading Debian rootfs ($arch) from GitHub release..." >&2
            while read -r name url; do
                [ -n "$name" ] && curl -fsSL "$url" -o "$W/$name"
            done <<< "$release_urls"
        elif command -v gh >/dev/null 2>&1; then
            local run_id
            run_id="$(gh run list --repo "$REPO" --workflow debian-rootfs.yml --status success --limit 1 --json databaseId -q '.[0].databaseId')"
            [ -n "$run_id" ] || { echo "No successful debian-rootfs.yml CI run found in $REPO" >&2; return 1; }
            echo "Downloading Debian rootfs ($arch) artifact from GitHub Actions run $run_id..." >&2
            if ! gh run download "$run_id" --repo "$REPO" -n "debian-rootfs-$arch" -D "$W" 2>/dev/null; then
                if [ "$arch" = "arm64" ]; then
                    gh run download "$run_id" --repo "$REPO" -n "debian-rootfs" -D "$W"
                else
                    echo "ERROR: Artifact debian-rootfs-$arch not found in GitHub Actions run $run_id (push/run debian-rootfs.yml for $arch)." >&2
                    return 1
                fi
            fi
        else
            echo "ERROR: No rootfs-v* release found for $arch and 'gh' CLI is unavailable." >&2
            return 1
        fi

        if [ -f "$W/$asset" ] && [ -f "$W/$asset.sha256" ]; then
            (cd "$W" && sha256sum -c "$asset.sha256")
            mv "$W/$asset" "$CACHE/$asset"
            mv "$W/$asset.sha256" "$CACHE/$asset.sha256"
        elif [ "$arch" = "arm64" ] && [ -f "$W/debian-rootfs.rfs" ] && [ -f "$W/debian-rootfs.rfs.sha256" ]; then
            (cd "$W" && sha256sum -c debian-rootfs.rfs.sha256)
            mv "$W/debian-rootfs.rfs" "$CACHE/$asset"
            (cd "$CACHE" && sha256sum "$asset" > "$asset.sha256")
        elif [ "$arch" = "arm64" ] && [ -f "$W/debian-bookworm-arm64.tar.zst" ] && [ -f "$W/debian-bookworm-arm64.tar.zst.sha256" ]; then
            (cd "$W" && sha256sum -c debian-bookworm-arm64.tar.zst.sha256)
            echo "Converting legacy .tar.zst CI artifact to gzip $asset..." >&2
            zstd -dc --long=27 "$W/debian-bookworm-arm64.tar.zst" | gzip -6 > "$W/$asset"
            (cd "$W" && sha256sum "$asset" > "$asset.sha256")
            mv "$W/$asset" "$CACHE/$asset"
            mv "$W/$asset.sha256" "$CACHE/$asset.sha256"
        else
            echo "ERROR: Downloaded rootfs artifact for $arch did not contain $asset" >&2
            return 1
        fi
    fi

    cp -f "$CACHE/$asset" "$DEST/$asset"
    cp -f "$CACHE/$asset.sha256" "$DEST/$asset.sha256"
    echo "Debian rootfs ($arch) staged in $DEST"
}

case "$ARCH_ARG" in
    arm64|aarch64|arm64-v8a)
        rm -f "$DEST"/debian-rootfs-amd64.rfs "$DEST"/debian-rootfs-amd64.rfs.sha256
        fetch_arch arm64
        ;;
    amd64|x86_64)
        rm -f "$DEST"/debian-rootfs-arm64.rfs "$DEST"/debian-rootfs-arm64.rfs.sha256
        fetch_arch amd64
        ;;
    all)
        fetch_arch arm64
        fetch_arch amd64
        ;;
    *) echo "Usage: $0 [dest] [arm64|amd64|all]" >&2; exit 1 ;;
esac
