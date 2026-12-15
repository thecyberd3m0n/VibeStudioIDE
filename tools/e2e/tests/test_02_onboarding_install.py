"""E2E tests verifying clean Debian rootfs onboarding install on Pixel 8a (arm64) and Pixel Fold emulator (x86_64)."""

from __future__ import annotations

import time
from typing import Any

from android_e2e import AdbDevice, LogcatWatcher, SkipTest, e2e_test, inspect_top_activity


def _run_onboarding_install(dev: AdbDevice, cfg: dict[str, Any], timeout_s: float = 420.0) -> dict[str, Any]:
    app_id = cfg["app_id"]
    launch_activity = cfg.get("launch_activity", "com.vibestudio.app.activity.OnboardingActivity")

    dev.shell("pm", "clear", app_id)
    dev.run("shell", f"pm grant {app_id} android.permission.POST_NOTIFICATIONS", timeout=15.0)
    time.sleep(0.5)

    with LogcatWatcher(dev, app_id=app_id, extra_fatal_patterns=tuple(cfg.get("crash_patterns", []))) as log:
        dev.start_activity(f"{app_id}/{launch_activity}", wait=True)
        dev.tap_node(timeout=15.0, short_id="vibe_checkbox_box")
        dev.tap_node(timeout=10.0, short_id="btn_install_debian")

        deadline = time.monotonic() + timeout_s
        last_status, last_badge, last_log, installed = "", "", "", False
        while time.monotonic() < deadline:
            by_id = {n.short_id: (n.text or "") for n in dev.ui_dump(retries=1, dump_timeout=8.0) if n.short_id}
            last_status = by_id.get("status_message", last_status)
            last_badge = by_id.get("status_badge_text", last_badge)
            last_log = by_id.get("install_log_text", last_log)

            if last_badge.strip().upper() == "ERROR" or "error" in last_status.lower() or "[error]" in last_log.lower():
                raise AssertionError(f"Onboarding failed: [{last_badge}] {last_status}\n--- install log ---\n{last_log}")
            if last_badge.strip().upper() == "COMPLETED" or "installed!" in last_status.lower():
                installed = True
                break
            time.sleep(4.0)

        assert installed, f"Timed out waiting for Debian install ({timeout_s}s). badge={last_badge!r} status={last_status!r}\n--- install log ---\n{last_log}"

        # Advance Step 2 -> Step 3 (Git & SSH) -> Skip for now -> MainActivity
        dev.tap_node(timeout=10.0, short_id="btn_step2_action")
        time.sleep(1.0)
        dev.tap_node(timeout=10.0, short_id="btn_skip_step3")
        time.sleep(2.0)
        top, _ = inspect_top_activity(dev, app_id)
        fatals = [f for f in log.find_fatal_errors() if "UiAutomation" not in f]

    assert not fatals, f"Fatal errors during onboarding: {fatals[:5]}"
    assert "MainActivity" in top, f"Expected MainActivity after onboarding, got: {top}"
    return {"status": last_status, "top_activity": top, "log_tail": last_log.splitlines()[-8:]}


@e2e_test("VS-02-pixel", "Clean onboarding installs Debian rootfs on Pixel 8a (arm64)", tags=("onboarding", "pixel", "arm64"))
def test_onboarding_pixel8a(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    return _run_onboarding_install(devices["pixel"], cfg)


@e2e_test("VS-02-emulator", "Clean onboarding installs Debian rootfs on Pixel Fold emulator (x86_64)", tags=("onboarding", "emulator", "x86_64"))
def test_onboarding_emulator(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    if "emulator" not in devices:
        raise SkipTest("emulator role is not connected")
    return _run_onboarding_install(devices["emulator"], cfg)
