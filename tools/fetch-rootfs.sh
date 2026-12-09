#!/usr/bin/env bash
# Fetches the latest CI-built Debian rootfs from public GitHub Releases (rootfs-v*) in guest mode
# (no gh CLI or authentication required) and stages debian-rootfs-<arch>.rfs + .sha256 into <dest>.
# Usage: bash tools/fetch-rootfs.sh [dest] [arm64|amd64|all]
set -euo pipefail

# Android Studio on macOS often runs Gradle with a minimal PATH that omits Homebrew.
for p in /usr/local/bin /opt/homebrew/bin; do
    [ -d "$p" ] && case ":$PATH:" in *":$p:"*) ;; *) PATH="$p:$PATH" ;; esac
done
export PATH

check_deps() {
    local os missing="" brew_pkgs="" apt_pkgs=""
    os="$(uname -s)"
    if ! command -v curl >/dev/null 2>&1; then
        missing="$missing curl"; brew_pkgs="$brew_pkgs curl"; apt_pkgs="$apt_pkgs curl"
    fi
    if ! command -v sha256sum >/dev/null 2>&1 && ! command -v shasum >/dev/null 2>&1; then
        missing="$missing sha256sum"; brew_pkgs="$brew_pkgs coreutils"; apt_pkgs="$apt_pkgs coreutils"
    fi
    if [ -n "$missing" ]; then
        echo "ERROR: Missing required build dependencies:$missing" >&2
        if [ "$os" = "Darwin" ]; then
            echo "Install them on macOS with Homebrew:" >&2
            echo "  brew install$brew_pkgs" >&2
        else
            echo "Install them with your package manager, e.g.:" >&2
            echo "  sudo apt-get install$apt_pkgs" >&2
        fi
        exit 1
    fi
}

check_deps

DEST="${1:-app/src/debug/assets}"
ARCH_ARG="${2:-all}"
REPO="${ROOTFS_REPO:-thecyberd3m0n/VibeStudioIDE}"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/vibestudio-rootfs"
TMP_BASE="${TMPDIR:-/tmp}"
TMP_BASE="${TMP_BASE%/}"

sha256_check() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum -c "$1"
    else
        shasum -a 256 -c "$1"
    fi
}

sort_rootfs_tags() {
    # Portable version sort (macOS BSD sort lacks GNU -V).
    awk -F'rootfs-v' 'NF >= 2 { split($2, a, "."); printf "%09d.%09d.%09d\t%s\n", a[1]+0, a[2]+0, a[3]+0, $0 }' \
        | LC_ALL=C sort -r | cut -f2-
}

verify_asset() { # dir, asset
    [ -f "$1/$2" ] && [ -f "$1/$2.sha256" ] && (cd "$1" && sha256_check "$2.sha256" >/dev/null 2>&1)
}

has_usable_git() {
    local git_bin
    git_bin="$(command -v git 2>/dev/null || true)"
    [ -n "$git_bin" ] || return 1
    if [ "$(uname -s)" = "Darwin" ] && [ "$git_bin" = "/usr/bin/git" ] && ! xcode-select -p >/dev/null 2>&1; then
        return 1
    fi
    return 0
}

list_rootfs_tags() {
    if [ -n "${ROOTFS_TAG:-}" ]; then
        printf '%s\n' "$ROOTFS_TAG"
        return 0
    fi
    # Prefer git ls-remote (guest mode, no GitHub REST API rate limit, works past 100 app releases).
    local tags=""
    if has_usable_git; then
        tags="$(git ls-remote --tags --refs "https://github.com/$REPO.git" "rootfs-v*" 2>/dev/null \
            | awk -F/ '{print $NF}' | sort_rootfs_tags || true)"
    fi
    if [ -z "$tags" ]; then
        tags="$(curl -fsSL "https://api.github.com/repos/$REPO/releases?per_page=100" 2>/dev/null \
            | grep -oE '"tag_name"[[:space:]]*:[[:space:]]*"rootfs-v[^"]*"' \
            | sed -E 's/.*"([^"]+)"$/\1/' | sort_rootfs_tags || true)"
    fi
    printf '%s\n' "$tags"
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
        local W tag="" base_url=""
        W="$(mktemp -d "$TMP_BASE/vibestudio-rootfs.XXXXXX")"
        trap "rm -rf '$W'" RETURN

        while IFS= read -r cand; do
            [ -n "$cand" ] || continue
            base_url="https://github.com/$REPO/releases/download/$cand"
            if curl -fsSL "$base_url/$asset.sha256" -o "$W/$asset.sha256" 2>/dev/null; then
                tag="$cand"
                break
            fi
        done <<< "$(list_rootfs_tags)"

        if [ -z "$tag" ]; then
            echo "ERROR: No published rootfs-v* GitHub release found containing $asset in $REPO" >&2
            return 1
        fi

        echo "Downloading Debian rootfs ($arch) from $REPO release $tag..." >&2
        curl -fsSL --retry 3 "$base_url/$asset" -o "$W/$asset"
        (cd "$W" && sha256_check "$asset.sha256")
        mv "$W/$asset" "$CACHE/$asset"
        mv "$W/$asset.sha256" "$CACHE/$asset.sha256"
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
