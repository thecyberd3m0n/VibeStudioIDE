#!/bin/bash
# Migration 003: systemctl & journalctl runtime verification
# Note: CI rootfs build (tools/build-rootfs.sh) bakes systemctl, journalctl, systemd, and dbus directly into the image.
set -eu

mkdir -p /run/dbus /var/run/dbus /var/log

if [ ! -f /usr/bin/systemctl ]; then
  BASE_URL="https://raw.githubusercontent.com/gdraheim/docker-systemctl-replacement/master/files/docker"
  curl -fsSL "$BASE_URL/systemctl3.py" -o /usr/bin/systemctl && chmod 755 /usr/bin/systemctl
fi

if [ ! -f /usr/bin/journalctl ]; then
  BASE_URL="https://raw.githubusercontent.com/gdraheim/docker-systemctl-replacement/master/files/docker"
  curl -fsSL "$BASE_URL/journalctl3.py" -o /usr/bin/journalctl && chmod 755 /usr/bin/journalctl
fi

echo "[migration 003] done"
