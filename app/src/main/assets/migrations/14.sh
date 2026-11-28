#!/system/bin/sh
# Migration 14 (0.3.0 -> signed apt repo). Idempotent. Does not touch $HOME or installed data.
# Env provided by EnvironmentInstaller.runAssetScript: PREFIX, HOME, PATH, LD_LIBRARY_PATH, LD_PRELOAD, TMPDIR, APT_CONFIG, DPKG_ADMINDIR.
# The app installs $PREFIX/etc/apt/keyrings/vibestudio-packages.gpg before running this script.
set -e
echo "[migration 14] Switching apt repo to signed-by"

KEY="$PREFIX/etc/apt/keyrings/vibestudio-packages.gpg"
if [ ! -s "$KEY" ]; then
    echo "[migration 14] ERROR: missing repository signing key"
    exit 1
fi

mkdir -p "$PREFIX/etc/apt" "$PREFIX/etc/vibestudio"
# Keep a backup of the old sources so a failed run can be inspected.
[ -f "$PREFIX/etc/apt/sources.list" ] && cp "$PREFIX/etc/apt/sources.list" "$PREFIX/etc/vibestudio/sources.list.pre-14" || true

printf 'deb [signed-by=%s/etc/apt/keyrings/vibestudio-packages.gpg] https://pub-88d4652a5f2b459b95722d5376b49dfa.r2.dev/apt/termux-main/ stable main\n' "$PREFIX" > "$PREFIX/etc/apt/sources.list"
rm -f "$PREFIX"/etc/apt/sources.list.d/*.list 2>/dev/null || true

echo "[migration 14] apt-get update (signature is now verified)"
"$PREFIX/bin/apt-get" update -y

# Finish packages left half-configured by earlier runs (e.g. coreutils).
echo "[migration 14] dpkg --configure -a"
"$PREFIX/bin/dpkg" --configure -a || echo "[migration 14] warning: dpkg --configure -a reported errors"

echo "[migration 14] done"
