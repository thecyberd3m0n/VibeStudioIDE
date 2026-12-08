"""E2E tests verifying clean Debian rootfs onboarding install on Pixel 8a (arm64) and Pixel Fold emulator (x86_64)."""

from __future__ import annotations

import time
from typing import Any

from android_e2e import AdbDevice, LogcatWatcher, SkipTest, e2e_test, inspect_top_activity


def _run_onboarding_install(dev: AdbDevice, cfg: dict[str, Any], timeout_s: float = 180.0) -> dict[str, Any]:
    app_id = cfg["app_id"]
    launch_activity = cfg.get("launch_activity", ".activity.OnboardingActivity")

    dev.shell("pm", "clear", app_id)
    time.sleep(0.5)

    with LogcatWatcher(dev, app_id=app_id, extra_fatal_patterns=tuple(cfg.get("crash_patterns", []))) as log:
        dev.start_activity(f"{app_id}/{launch_activity}", wait=True)
        dev.wait_for_node(timeout=15.0, short_id="btn_next")
        dev.tap_node(timeout=10.0, short_id="btn_next")

        deadline = time.monotonic() + timeout_s
        last_status = ""
        last_log = ""
        installed = False
        while time.monotonic() < deadline:
            status_nodes = dev.find_nodes(short_id="status_message")
            log_nodes = dev.find_nodes(short_id="install_log_text")
            if status_nodes:
                last_status = status_nodes[0].text or ""
            if log_nodes:
                last_log = log_nodes[0].text or ""

            if "installed!" in last_status.lower():
                installed = True
                break
            if "installation error" in last_status.lower():
                raise AssertionError(f"Onboarding failed: {last_status}\n--- install log ---\n{last_log}")
            time.sleep(2.0)

        assert installed, (
            f"Timed out waiting for Debian install ({timeout_s}s). status={last_status!r}\n"
            f"--- install log ---\n{last_log}"
        )

        # Advance to Step 3 (Git) then tap Later to enter MainActivity
        dev.tap_node(timeout=10.0, short_id="btn_next")
        time.sleep(1.0)
        dev.tap_node(timeout=10.0, short_id="btn_back")
        time.sleep(2.0)
        top, _ = inspect_top_activity(dev, app_id)
        fatals = log.find_fatal_errors()

    assert not fatals, f"Fatal errors during onboarding: {fatals[:5]}"
    assert "MainActivity" in top, f"Expected MainActivity after onboarding, got: {top}"
    return {
        "status": last_status,
        "top_activity": top,
        "log_tail": last_log.splitlines()[-8:],
    }


@e2e_test("VS-02-pixel", "Clean onboarding installs Debian rootfs on Pixel 8a (arm64)", tags=("onboarding", "pixel", "arm64"))
def test_onboarding_pixel8a(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    return _run_onboarding_install(devices["pixel"], cfg)


@e2e_test("VS-02-emulator", "Clean onboarding installs Debian rootfs on Pixel Fold emulator (x86_64)", tags=("onboarding", "emulator", "x86_64"))
def test_onboarding_emulator(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    if "emulator" not in devices:
        raise SkipTest("emulator role is not connected")
    return _run_onboarding_install(devices["emulator"], cfg)
