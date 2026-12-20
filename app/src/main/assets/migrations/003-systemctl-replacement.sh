#!/bin/bash
# Migration 003: install docker-systemctl-replacement (systemctl and journalctl), systemd & dbus
# Uses dpkg-divert so package updates (e.g. apt install systemd) do not overwrite replacements.
# Runs as (fake) root inside the Debian rootfs. Idempotent.
set -eu

BASE_URL="https://raw.githubusercontent.com/gdraheim/docker-systemctl-replacement/master/files/docker"

# 1. Ensure systemd and dbus are present and runtime directories exist
if ! dpkg -s systemd >/dev/null 2>&1 || ! command -v dbus-daemon >/dev/null 2>&1; then
  apt-get update && apt-get install -y systemd systemd-sysv dbus || true
fi
mkdir -p /run/dbus /var/run/dbus /var/log

# 2. Divert systemctl and journalctl binaries so dpkg doesn't overwrite them
if ! dpkg-divert --list /usr/bin/systemctl | grep -q "local diversion"; then
  dpkg-divert --local --rename --add /usr/bin/systemctl || true
fi
if ! dpkg-divert --list /bin/systemctl | grep -q "local diversion"; then
  dpkg-divert --local --rename --add /bin/systemctl || true
fi

if ! dpkg-divert --list /usr/bin/journalctl | grep -q "local diversion"; then
  dpkg-divert --local --rename --add /usr/bin/journalctl || true
fi
if ! dpkg-divert --list /bin/journalctl | grep -q "local diversion"; then
  dpkg-divert --local --rename --add /bin/journalctl || true
fi

# 3. Install systemctl replacement
SYSTEMCTL_TARGET="/usr/bin/systemctl"
if command -v wget >/dev/null 2>&1; then
  wget -qO "$SYSTEMCTL_TARGET" "$BASE_URL/systemctl3.py"
elif command -v curl >/dev/null 2>&1; then
  curl -fsSL "$BASE_URL/systemctl3.py" -o "$SYSTEMCTL_TARGET"
fi
chmod 755 "$SYSTEMCTL_TARGET"

# 4. Install journalctl replacement
JOURNALCTL_TARGET="/usr/bin/journalctl"
if command -v wget >/dev/null 2>&1; then
  wget -qO "$JOURNALCTL_TARGET" "$BASE_URL/journalctl3.py"
elif command -v curl >/dev/null 2>&1; then
  curl -fsSL "$JOURNALCTL_TARGET" -o "$JOURNALCTL_TARGET"
fi
chmod 755 "$JOURNALCTL_TARGET"

echo "[migration 003] done"
