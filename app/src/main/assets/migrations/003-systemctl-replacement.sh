#!/bin/bash
# Migration 003: install docker-systemctl-replacement (systemctl and journalctl)
# Makes systemctl and journalctl transparently parse unit files and manage services in PRoot.
# Runs as (fake) root inside the Debian rootfs. Idempotent.
set -eu

BASE_URL="https://raw.githubusercontent.com/gdraheim/docker-systemctl-replacement/master/files/docker"

# 1. Install systemctl replacement if not already active
SYSTEMCTL_TARGET="/usr/bin/systemctl"
if ! grep -q "docker-systemctl-replacement" "$SYSTEMCTL_TARGET" 2>/dev/null; then
  if [ -f "$SYSTEMCTL_TARGET" ] && [ ! -f "${SYSTEMCTL_TARGET}.orig" ]; then
    mv "$SYSTEMCTL_TARGET" "${SYSTEMCTL_TARGET}.orig"
  fi
  if command -v wget >/dev/null 2>&1; then
    wget -qO "$SYSTEMCTL_TARGET" "$BASE_URL/systemctl3.py"
  elif command -v curl >/dev/null 2>&1; then
    curl -fsSL "$BASE_URL/systemctl3.py" -o "$SYSTEMCTL_TARGET"
  fi
  chmod 755 "$SYSTEMCTL_TARGET"
fi

# 2. Install journalctl replacement if not already active
JOURNALCTL_TARGET="/usr/bin/journalctl"
if ! grep -q "docker-systemctl-replacement" "$JOURNALCTL_TARGET" 2>/dev/null; then
  if [ -f "$JOURNALCTL_TARGET" ] && [ ! -f "${JOURNALCTL_TARGET}.orig" ]; then
    mv "$JOURNALCTL_TARGET" "${JOURNALCTL_TARGET}.orig"
  fi
  if command -v wget >/dev/null 2>&1; then
    wget -qO "$JOURNALCTL_TARGET" "$BASE_URL/journalctl3.py"
  elif command -v curl >/dev/null 2>&1; then
    curl -fsSL "$BASE_URL/journalctl3.py" -o "$JOURNALCTL_TARGET"
  fi
  chmod 755 "$JOURNALCTL_TARGET"
fi

echo "[migration 003] done"
