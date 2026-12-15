#!/bin/bash
# Migration 002: switch Debian APT sources to HTTPS and clear any stale cached APT lists
# so fresh installs and upgrades never hit expired bookworm-security InRelease files.
# Runs as (fake) root inside the Debian rootfs. Idempotent.
set -eu

# 1. Rewrite plain http:// Debian mirrors to https:// (ca-certificates is preinstalled).
if [ -f /etc/apt/sources.list ]; then
  sed -i -E 's#http://(deb|security)\.debian\.org#https://\1.debian.org#g' /etc/apt/sources.list
fi
if [ -d /etc/apt/sources.list.d ]; then
  find /etc/apt/sources.list.d -maxdepth 1 -type f -name '*.list' \
    -exec sed -i -E 's#http://(deb|security)\.debian\.org#https://\1.debian.org#g' {} +
fi

# 2. Drop cached APT list files (preserving partial/ and lock) so `apt update` always fetches fresh InRelease.
if [ -d /var/lib/apt/lists ]; then
  find /var/lib/apt/lists -mindepth 1 -maxdepth 1 ! -name partial ! -name lock -exec rm -rf {} +
  mkdir -p /var/lib/apt/lists/partial
fi

# 3. Refresh APT package lists over HTTPS; fail migration/onboarding if exit code is non-zero.
sudo apt-get update

echo "[migration 002] done"
