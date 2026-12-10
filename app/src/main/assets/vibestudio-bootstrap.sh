#!/bin/bash
# VibeStudio onboarding: runs as root inside the Debian rootfs (proot) after the bundled rootfs is extracted.
# Fully offline: no apt, no curl, no downloaded code. Everything needed is already in the rootfs image.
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

echo "[vibestudio-bootstrap] Environment setup completed!"
