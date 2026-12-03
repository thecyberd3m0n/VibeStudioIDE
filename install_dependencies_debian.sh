#!/bin/bash
# Build dependencies for the Debian (proot) runtime. Termux equivalent: install_dependencies_termux.sh
set -e
[ "$(id -u)" = 0 ] || SUDO=sudo

echo "=== Installing Debian build dependencies ==="
$SUDO apt-get update
$SUDO env DEBIAN_FRONTEND=noninteractive apt-get install -y \
  openjdk-17-jdk-headless aapt apksigner zipalign zip unzip maven python3 libxml2-utils \
  curl ca-certificates clang-19 lld-19

# Debian has no d8 package: wrap R8's D8 from Google's Maven repo.
D8_DIR="$HOME/.local/share/d8"
if [ ! -f "$D8_DIR/r8.jar" ]; then
  mkdir -p "$D8_DIR"
  curl -fsSL -o "$D8_DIR/r8.jar" https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.5.35/r8-8.5.35.jar
fi
printf '#!/bin/sh\nexec java -cp "%s/r8.jar" com.android.tools.r8.D8 "$@"\n' "$D8_DIR" | $SUDO tee /usr/local/bin/d8 >/dev/null
$SUDO chmod +x /usr/local/bin/d8

# Bionic headers (android/log.h etc.) for building libtermux.so; Termux's ndk-sysroot .deb is used for them.
NDK_DIR="$HOME/.local/share/ndk"
if [ ! -d "$NDK_DIR/data" ]; then
  mkdir -p "$NDK_DIR"
  curl -fsSL -o "$NDK_DIR/sysroot.deb" https://packages.termux.dev/apt/termux-main/pool/main/n/ndk-sysroot/ndk-sysroot_30_aarch64.deb
  dpkg-deb -x "$NDK_DIR/sysroot.deb" "$NDK_DIR"
  rm -f "$NDK_DIR/sysroot.deb"
fi

echo "=== Debian Build Dependencies Installed Successfully ==="
echo "Build with: ./build_debian.sh"
