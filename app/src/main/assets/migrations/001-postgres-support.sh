#!/bin/bash
# Migration 001: make `apt install postgresql` work under proot (no SysV IPC, no real root, no init system).
# Runs as (fake) root inside the Debian rootfs. Idempotent. Sources live in /opt/vibestudio/migrations.
set -eu
DIR="$(cd "$(dirname "$0")" && pwd)"

# 1. Never let postinst scripts hang on missing init/systemd (dbus, postgresql, ...).
printf '#!/bin/sh\nexit 101\n' > /usr/sbin/policy-rc.d
chmod 755 /usr/sbin/policy-rc.d

# 2. SysV shared memory shim (kernel has no SysV IPC; Postgres' initdb/postmaster need shmget).
if [ ! -f /usr/local/lib/libvibe-shm.so ]; then
  if ! command -v gcc >/dev/null; then
    apt-get update -qq || true
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends gcc libc6-dev
    VIBE_REMOVE_GCC=1
  fi
  gcc -O2 -fPIC -shared -o /usr/local/lib/libvibe-shm.so "$DIR/vibe-shm.c"
  [ "${VIBE_REMOVE_GCC:-0}" = 1 ] && DEBIAN_FRONTEND=noninteractive apt-get purge -y gcc libc6-dev >/dev/null 2>&1 || true
fi
chmod 755 /usr/local/lib/libvibe-shm.so
grep -qx /usr/local/lib/libvibe-shm.so /etc/ld.so.preload 2>/dev/null || echo /usr/local/lib/libvibe-shm.so >> /etc/ld.so.preload

# 3. Postgres runs as the app uid (chown to another uid does not stick under proot).
if id postgres >/dev/null 2>&1; then usermod -o -u "$(id -u dev)" postgres || true; fi

# 4. Cluster defaults: no SSL (snakeoil key perms are not enforceable under proot), small memory footprint.
install -d /etc/postgresql-common
if [ -f /etc/postgresql-common/createcluster.conf ] && ! grep -q vibestudio /etc/postgresql-common/createcluster.conf; then
  echo "# vibestudio: see /etc/postgresql/*/*/conf.d/vibe.conf" >> /etc/postgresql-common/createcluster.conf
fi
for c in /etc/postgresql/*/*; do
  [ -d "$c" ] || continue
  mkdir -p "$c/conf.d"
  printf 'ssl = off\nshared_buffers = 64MB\n' > "$c/conf.d/vibe.conf"
done
echo "[migration 001] done"
