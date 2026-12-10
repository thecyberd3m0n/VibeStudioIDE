#!/bin/bash
# Build dependencies for macOS (Android Studio / Gradle).
# Termux equivalent: install_dependencies_termux.sh
set -e

if [ "$(uname -s)" != "Darwin" ]; then
    echo "ERROR: This script is for macOS only." >&2
    exit 1
fi

for p in /opt/homebrew/bin /usr/local/bin; do
    [ -d "$p" ] && case ":$PATH:" in *":$p:"*) ;; *) PATH="$p:$PATH" ;; esac
done
export PATH

pkgs=""
command -v curl >/dev/null 2>&1 || pkgs="$pkgs curl"
command -v dpkg-deb >/dev/null 2>&1 || pkgs="$pkgs dpkg"
if ! command -v sha256sum >/dev/null 2>&1 && ! command -v shasum >/dev/null 2>&1; then
    pkgs="$pkgs coreutils"
fi
py="$(command -v python3 2>/dev/null || true)"
if [ -z "$py" ] || { [ "$py" = "/usr/bin/python3" ] && ! xcode-select -p >/dev/null 2>&1; }; then
    pkgs="$pkgs python"
fi

if [ -n "$pkgs" ]; then
    if ! command -v brew >/dev/null 2>&1; then
        echo "ERROR: Homebrew is required to install:$pkgs" >&2
        echo "Install Homebrew from https://brew.sh and re-run this script:" >&2
        echo '  /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)"' >&2
        exit 1
    fi
    echo "=== Installing macOS build dependencies:$pkgs ==="
    brew install $pkgs
else
    echo "=== All macOS build dependencies are already installed ==="
fi

echo "=== macOS Build Dependencies Ready ==="
echo "If Android Studio is already open, restart it so Gradle picks up Homebrew binaries."
echo "Build with: ./gradlew :app:assembleDebug (or open in Android Studio)"
