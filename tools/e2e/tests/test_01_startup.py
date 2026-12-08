"""Cold launch E2E tests for VibeStudio IDE on Pixel 8a (physical) and Pixel Fold (emulator)."""

from __future__ import annotations

from android_e2e import make_cold_launch_test

TESTS = [
    make_cold_launch_test(
        "VS-01-pixel",
        "VibeStudio IDE starts cleanly without crashing on Pixel 8a (arm64)",
        role="pixel",
        tags=("smoke", "pixel", "arm64"),
    ),
    make_cold_launch_test(
        "VS-01-emulator",
        "VibeStudio IDE starts cleanly without crashing on Pixel Fold emulator (x86_64)",
        role="emulator",
        tags=("smoke", "emulator", "x86_64"),
    ),
]
