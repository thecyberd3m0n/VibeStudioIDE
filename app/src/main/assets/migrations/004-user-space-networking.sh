#!/bin/bash
# Migration 004: preinstall slirp4netns, rootlesskit, and passt for user-space networking
# Runs as (fake) root inside the Debian rootfs. Idempotent.
set -eu

if ! command -v slirp4netns >/dev/null 2>&1; then
  apt-get update && apt-get install -y slirp4netns rootlesskit passt
fi

echo "[migration 004] done"
