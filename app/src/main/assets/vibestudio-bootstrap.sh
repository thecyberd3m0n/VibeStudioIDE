#!/bin/bash
# VibeStudio onboarding: runs as root inside the Debian rootfs (proot) after the rootfs is extracted.
# Idempotent: safe to re-run.
set -ex

echo "[vibestudio-bootstrap] Starting environment setup..."
export DEBIAN_FRONTEND=noninteractive
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
A='-o APT::Sandbox::User=root -o Debug::NoLocking=1'

echo "[vibestudio-bootstrap] Installing packages..."
apt-get $A update
apt-get $A install -y git openssh-client ca-certificates sudo curl gnupg
git --version
ssh -V

# Vendor repos so devtools install with plain apt (apt install nodejs temurin-21-jdk dotnet-sdk-10.0).
# Only the repo lists are added here, nothing is installed. A failure to reach a vendor must not break onboarding.
echo "[vibestudio-bootstrap] Adding developer tool repositories..."
install -d -m 0755 /etc/apt/keyrings
add_repo() { # name, key-url, apt-line
    curl -fsSL "$2" | gpg --dearmor --yes -o "/etc/apt/keyrings/$1.gpg" \
        && echo "deb [signed-by=/etc/apt/keyrings/$1.gpg] $3" > "/etc/apt/sources.list.d/$1.list" \
        || echo "[vibestudio-bootstrap] WARNING: could not add repo $1"
}
add_repo nodesource https://deb.nodesource.com/gpgkey/nodesource-repo.gpg.key "https://deb.nodesource.com/node_22.x nodistro main"
add_repo adoptium https://packages.adoptium.net/artifactory/api/gpg/key/public "https://packages.adoptium.net/artifactory/deb bookworm main"
add_repo microsoft https://packages.microsoft.com/keys/microsoft.asc "https://packages.microsoft.com/debian/12/prod bookworm main"
apt-get $A update || true

# The rootfs snapshot ages; bring all packages up to date. Non-fatal so a flaky mirror can't block onboarding.
echo "[vibestudio-bootstrap] Upgrading installed packages..."
apt-get $A upgrade -y -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold \
    || echo "[vibestudio-bootstrap] WARNING: apt upgrade failed, continuing"
apt-get clean



echo "[vibestudio-bootstrap] Creating non-root user 'dev' with passwordless sudo..."
id dev >/dev/null 2>&1 || useradd -m -s /bin/bash dev
usermod -aG sudo dev
passwd -d dev
mkdir -p /etc/sudoers.d
echo 'dev ALL=(ALL:ALL) NOPASSWD: ALL' > /etc/sudoers.d/dev
chmod 0440 /etc/sudoers.d/dev
id dev

echo "[vibestudio-bootstrap] Environment setup completed!"