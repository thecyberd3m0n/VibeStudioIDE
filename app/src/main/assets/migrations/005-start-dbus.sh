#!/bin/bash
# Migration 005: install the system D-Bus shell startup hook for PRoot sessions.
set -eu

mkdir -p /etc/profile.d
cat > /etc/profile.d/vibestudio-dbus.sh <<'EOF'
if [ -z "${VIBESTUDIO_DBUS_STARTED:-}" ] && [ ! -S /run/dbus/system_bus_socket ]; then
  export VIBESTUDIO_DBUS_STARTED=1
  if [ "$(id -u)" -eq 0 ]; then
    /usr/local/sbin/vibestudio-start-dbus >/dev/null 2>&1 || true
  elif command -v sudo >/dev/null 2>&1; then
    sudo /usr/local/sbin/vibestudio-start-dbus >/dev/null 2>&1 || true
  fi
fi
EOF
chmod 0644 /etc/profile.d/vibestudio-dbus.sh

echo "[migration 005] system D-Bus shell hook installed"
