#!/bin/bash
# Migration 005: start the system D-Bus daemon for PRoot sessions.
set -eu

if [ -x /usr/local/sbin/vibestudio-start-dbus ]; then
  /usr/local/sbin/vibestudio-start-dbus
else
  mkdir -p /run/dbus /var/run/dbus
  if [ ! -S /run/dbus/system_bus_socket ]; then
    dbus-daemon --system --fork --nopidfile </dev/null >/dev/null 2>&1
  fi
fi

echo "[migration 005] system D-Bus started"
