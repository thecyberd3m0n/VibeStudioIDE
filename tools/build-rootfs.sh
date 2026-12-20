#!/usr/bin/env bash
# Builds the Debian bookworm rootfs (arm64 or amd64) used with the bundled libproot.so.
# Usage: sudo ARCH=arm64 tools/build-rootfs.sh <outdir>   (needs debootstrap; run natively or with qemu-user)
set -euo pipefail
OUT="${1:?outdir}"; ARCH="${ARCH:-arm64}"; SUITE="${SUITE:-bookworm}"; REV="${ROOTFS_REV:-1}"
SNAP="${SNAPSHOT:-}"   # e.g. 20250101T000000Z -> reproducible snapshot.debian.org mirror
MIRROR="https://deb.debian.org/debian"; [ -n "$SNAP" ] && MIRROR="https://snapshot.debian.org/archive/debian/$SNAP/"
# IDE-required tools (GitManager drives `git` over a PTY; Settings runs `ssh-keygen`; ssh for remotes)
IDE_PKGS="git,openssh-client,ca-certificates,bash,coreutils,findutils,grep,sed,diffutils,patch,procps,curl,less"
# Base "Linux distro" experience only. Languages, JDK, compilers, build tools etc. are NOT bundled:
# they stay one `apt install` away (HTTPS sources + GPG keys are shipped).
DISTRO_PKGS="python3,python3-pip,python3-venv,apt,dpkg,sudo,locales,bash-completion,man-db,nano,vim-tiny,wget,file,gawk,tar,gzip,xz-utils,zstd,unzip,zip,iproute2,iputils-ping,less,slirp4netns,rootlesskit,passt,dbus,systemd,systemd-sysv"
PKGS="$IDE_PKGS,$DISTRO_PKGS"
R="$(mktemp -d)"; mkdir -p "$OUT"
debootstrap --arch="$ARCH" --variant=minbase --include="$PKGS" "$SUITE" "$R" "$MIRROR"

# Standard HTTPS Debian sources (also when built from a snapshot mirror) so proxies/carriers cannot serve stale InRelease files.
cat > "$R/etc/apt/sources.list" <<SRC
deb https://deb.debian.org/debian $SUITE main contrib non-free-firmware
deb https://deb.debian.org/debian $SUITE-updates main contrib non-free-firmware
deb https://security.debian.org/debian-security $SUITE-security main contrib non-free-firmware
SRC

# Prevent init script invocations during chroot/proot apt installs
cat > "$R/usr/sbin/policy-rc.d" <<'EOF'
#!/bin/sh
exit 101
EOF
chmod 0755 "$R/usr/sbin/policy-rc.d"

mkdir -p "$R/run/dbus" "$R/var/run/dbus" "$R/var/log"

# PRoot does not provide systemd as PID 1. Start the system D-Bus daemon directly when the
# Debian environment is initialized instead of relying on systemd service notifications.
install -d -m 0755 "$R/usr/local/sbin"
cat > "$R/usr/local/sbin/vibestudio-start-dbus" <<'EOF'
#!/bin/sh
set -eu

SOCKET=/run/dbus/system_bus_socket
if [ -S "$SOCKET" ]; then
  exit 0
fi

mkdir -p /run/dbus /var/run/dbus
rm -f "$SOCKET"
dbus-daemon --system --fork --nopidfile </dev/null >/dev/null 2>&1

for i in 1 2 3 4 5 6 7 8 9 10; do
  [ -S "$SOCKET" ] && exit 0
  sleep 0.1
done

echo "D-Bus system socket did not appear: $SOCKET" >&2
exit 1
EOF
chmod 0755 "$R/usr/local/sbin/vibestudio-start-dbus"
cat > "$R/etc/profile.d/vibestudio-dbus.sh" <<'EOF'
if [ -z "${VIBESTUDIO_DBUS_STARTED:-}" ] && [ ! -S /run/dbus/system_bus_socket ]; then
  export VIBESTUDIO_DBUS_STARTED=1
  if [ "$(id -u)" -eq 0 ]; then
    /usr/local/sbin/vibestudio-start-dbus >/dev/null 2>&1 || true
  elif command -v sudo >/dev/null 2>&1; then
    sudo /usr/local/sbin/vibestudio-start-dbus >/dev/null 2>&1 || true
  fi
fi
EOF
chmod 0644 "$R/etc/profile.d/vibestudio-dbus.sh"

# Developer tool repos (NodeSource Node 22, Adoptium Temurin, Microsoft dotnet). Keys are fetched HERE, on the CI host,
# and baked into the image, so the app never downloads or runs anything at onboarding. Failure here fails the build.
# Then `apt update && apt install nodejs temurin-21-jdk dotnet-sdk-10.0` works right away on the device.
install -d -m 0755 "$R/etc/apt/keyrings" "$R/etc/apt/sources.list.d"
add_repo() { # name, key-url, apt-line
  curl -fsSL --retry 3 "$2" | gpg --dearmor --yes -o "$R/etc/apt/keyrings/$1.gpg"
  chmod 0644 "$R/etc/apt/keyrings/$1.gpg"
  echo "deb [arch=$ARCH signed-by=/etc/apt/keyrings/$1.gpg] $3" > "$R/etc/apt/sources.list.d/$1.list"
}
add_repo nodesource https://deb.nodesource.com/gpgkey/nodesource-repo.gpg.key "https://deb.nodesource.com/node_22.x nodistro main"
add_repo adoptium https://packages.adoptium.net/artifactory/api/gpg/key/public "https://packages.adoptium.net/artifactory/deb $SUITE main"
add_repo microsoft https://packages.microsoft.com/keys/microsoft.asc "https://packages.microsoft.com/debian/12/prod $SUITE main"

# Bake systemctl and journalctl replacements into the rootfs image for PRoot service compatibility
# Use dpkg-divert inside chroot so future apt installs (e.g. apt install systemd) do not overwrite them
BASE_URL="https://raw.githubusercontent.com/gdraheim/docker-systemctl-replacement/master/files/docker"
chroot "$R" dpkg-divert --local --rename --add /usr/bin/systemctl || true
chroot "$R" dpkg-divert --local --rename --add /bin/systemctl || true
chroot "$R" dpkg-divert --local --rename --add /usr/bin/journalctl || true
chroot "$R" dpkg-divert --local --rename --add /bin/journalctl || true

curl -fsSL --retry 3 "$BASE_URL/systemctl3.py" -o "$R/usr/bin/systemctl"
chmod 0755 "$R/usr/bin/systemctl"

curl -fsSL --retry 3 "$BASE_URL/journalctl3.py" -o "$R/usr/bin/journalctl"
chmod 0755 "$R/usr/bin/journalctl"

# Validate all configured HTTPS repos & keys during build, then wipe cached APT lists before packing
# (bookworm-security InRelease expires ~7 days after signing and must never be shipped inside .rfs).
chroot "$R" apt-get update
chroot "$R" dpkg-query -W -f='${Package} ${Version}\n' > "$OUT/MANIFEST-$ARCH.txt"
chroot "$R" apt-get clean
find "$R/var/lib/apt/lists" -mindepth 1 -maxdepth 1 ! -name partial -exec rm -rf {} +
mkdir -p "$R/var/lib/apt/lists/partial"
rm -rf "$R"/var/cache/apt/archives/*.deb "$R"/var/cache/apt/*.bin "$R"/var/log/*
rm -rf "$R"/dev/* "$R"/proc/* "$R"/sys/*
echo "nameserver 1.1.1.1" > "$R/etc/resolv.conf"
echo "$REV-$SUITE-$ARCH-$(date -u +%Y%m%d)" > "$R/.rootfs_version"

NAME="debian-rootfs-$ARCH.rfs"
tar --numeric-owner --xattrs --one-file-system -C "$R" -cf - . | gzip -9 > "$OUT/$NAME"
( cd "$OUT" && sha256sum "$NAME" > "$NAME.sha256" )
cp "$R/.rootfs_version" "$OUT/rootfs_version-$ARCH.txt"
rm -rf "$R"; ls -lh "$OUT"
