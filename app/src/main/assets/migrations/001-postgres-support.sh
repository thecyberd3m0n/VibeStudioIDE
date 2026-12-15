#!/bin/bash
# Migration 001: prevent package postinst scripts from hanging on missing systemd/init (e.g. postgresql, dbus).
# SysV IPC (--sysvipc via memfd) and virtual file ownership (PROOT_OWNER_DB) are handled natively by patched proot.
# Runs as (fake) root inside the Debian rootfs. Idempotent.
set -eu

# 1. Never let dpkg postinst scripts try to start/restart daemons via missing systemd/init.
printf '#!/bin/sh\nexit 101\n' > /usr/sbin/policy-rc.d
chmod 755 /usr/sbin/policy-rc.d

# 2. Seed /home/dev into proot-owners.db if upgrading from an older VibeStudio without owner_db.
if [ -d /home/dev ] && id dev >/dev/null 2>&1 && [ "$(stat -c %u /home/dev)" != "$(id -u dev)" ]; then
  chown -R dev:dev /home/dev
fi

# 3. Clean up legacy LD_PRELOAD shm shim if present from earlier dev builds.
if [ -f /etc/ld.so.preload ] && grep -qx /usr/local/lib/libvibe-shm.so /etc/ld.so.preload 2>/dev/null; then
  grep -vx /usr/local/lib/libvibe-shm.so /etc/ld.so.preload > /etc/ld.so.preload.tmp || true
  if [ -s /etc/ld.so.preload.tmp ]; then
    mv /etc/ld.so.preload.tmp /etc/ld.so.preload
  else
    rm -f /etc/ld.so.preload /etc/ld.so.preload.tmp
  fi
fi
rm -f /usr/local/lib/libvibe-shm.so

echo "[migration 001] done"
