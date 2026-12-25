#!/bin/bash
# Migration 004: user-space networking runtime directories
# Note: CI rootfs build (tools/build-rootfs.sh) pre-installs slirp4netns, rootlesskit, and passt directly into the rootfs.
set -eu

mkdir -p /run/user/1000

echo "[migration 004] done"
