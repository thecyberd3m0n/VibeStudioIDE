#!/bin/bash
# VibeStudio onboarding: runs as root inside the Debian rootfs (proot) after the bundled rootfs is extracted.
# Offline base setup (APT HTTPS sources + `sudo apt-get update` run once in migration 002 during install/upgrade).
# Idempotent: safe to re-run.
set -ex

echo "[vibestudio-bootstrap] Verifying bundled tools..."
git --version
ssh -V

echo "[vibestudio-bootstrap] Creating non-root user 'dev' with passwordless sudo..."
id dev >/dev/null 2>&1 || useradd -m -s /bin/bash dev
usermod -aG sudo dev
passwd -d dev
mkdir -p /etc/sudoers.d
echo 'dev ALL=(ALL:ALL) NOPASSWD: ALL' > /etc/sudoers.d/dev
chmod 0440 /etc/sudoers.d/dev
chmod 4755 /usr/bin/sudo
mkdir -p /etc/apt/apt.conf.d
echo 'DPkg::Post-Invoke { "chmod 4755 /usr/bin/sudo 2>/dev/null || true"; };' > /etc/apt/apt.conf.d/99vibestudio-sudo
id dev

echo "[vibestudio-bootstrap] Starting system D-Bus..."
if [ -x /usr/local/sbin/vibestudio-start-dbus ]; then
  /usr/local/sbin/vibestudio-start-dbus
else
  mkdir -p /run/dbus /var/run/dbus
  if [ ! -S /run/dbus/system_bus_socket ]; then
    dbus-daemon --system --fork --nopidfile </dev/null >/dev/null 2>&1
  fi
fi

echo "[vibestudio-bootstrap] Environment setup completed!"
