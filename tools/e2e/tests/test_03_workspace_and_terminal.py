"""Workspace, TerminalService FGS, and lifecycle E2E tests on Pixel 8a and Pixel Fold emulator."""

from __future__ import annotations

import time
from typing import Any

from android_e2e import (
    AdbDevice,
    LogcatWatcher,
    SkipTest,
    e2e_test,
    inspect_process,
    inspect_service,
    inspect_top_activity,
)


def _cold_launch(dev: AdbDevice, cfg: dict[str, Any], settle_s: float = 2.5) -> str:
    app_id = cfg["app_id"]
    launch_activity = cfg.get("launch_activity", ".activity.OnboardingActivity")
    dev.force_stop(app_id)
    time.sleep(0.4)
    dev.start_activity(f"{app_id}/{launch_activity}", wait=True)
    time.sleep(settle_s)
    top, _ = inspect_top_activity(dev, app_id)
    return top


def _run_terminal_tab_test(dev: AdbDevice, cfg: dict[str, Any]) -> dict[str, Any]:
    app_id = cfg["app_id"]
    crash_patterns = tuple(cfg.get("crash_patterns", []))

    with LogcatWatcher(dev, app_id=app_id, extra_fatal_patterns=crash_patterns) as log:
        top = _cold_launch(dev, cfg, settle_s=2.5)
        if "MainActivity" not in top or app_id not in top:
            raise SkipTest(f"Device did not reach MainActivity (top={top}); onboarding must succeed first.")

        if not dev.find_nodes(short_id="btn_launch_terminal"):
            dev.tap_node(timeout=8.0, short_id="btn_launcher_container")
            dev.wait_for_node(timeout=8.0, short_id="btn_launch_terminal")

        dev.tap_node(timeout=10.0, short_id="btn_launch_terminal")
        dev.wait_for_node(timeout=10.0, short_id="terminal_view")
        time.sleep(2.0)

        svc = inspect_service(dev, app_id, ".service.TerminalService")
        fatals = log.find_fatal_errors()

    assert not fatals, f"Fatal errors opening terminal tab: {fatals[:5]}"
    assert svc.is_running, f"Expected TerminalService to be running after opening terminal tab: {svc}"
    return {
        "terminal_service_running": svc.is_running,
        "terminal_service_foreground": svc.is_foreground,
        "terminal_service_fgs_types": sorted(svc.fgs_type_names),
    }


def _run_background_resume_test(dev: AdbDevice, cfg: dict[str, Any]) -> dict[str, Any]:
    app_id = cfg["app_id"]
    crash_patterns = tuple(cfg.get("crash_patterns", []))

    with LogcatWatcher(dev, app_id=app_id, extra_fatal_patterns=crash_patterns) as log:
        before_top = _cold_launch(dev, cfg, settle_s=2.0)
        before_proc = inspect_process(dev, app_id)

        dev.keyevent("KEYCODE_HOME")
        time.sleep(1.5)
        home_top, _ = inspect_top_activity(dev, app_id)
        assert app_id not in home_top, f"Expected app to leave foreground after HOME, got {home_top}"

        dev.launch_app(app_id)
        time.sleep(2.0)
        after_top, _ = inspect_top_activity(dev, app_id)
        after_proc = inspect_process(dev, app_id)
        fatals = log.find_fatal_errors()

    assert not fatals, f"Fatal errors during background/resume: {fatals[:5]}"
    assert app_id in after_top, f"Expected {app_id} back in foreground, got {after_top}"
    assert after_proc.pids, f"{app_id} process died during background/resume"
    return {
        "before_top": before_top,
        "after_top": after_top,
        "same_pid": before_proc.pids == after_proc.pids,
        "pss_kb": after_proc.total_pss_kb,
    }


@e2e_test("VS-03-pixel", "Launcher opens Terminal tab and starts TerminalService FGS on Pixel 8a", tags=("terminal", "pixel", "arm64"))
def test_terminal_pixel(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    return _run_terminal_tab_test(devices["pixel"], cfg)


@e2e_test("VS-03-emulator", "Launcher opens Terminal tab and starts TerminalService FGS on Pixel Fold emulator", tags=("terminal", "emulator", "x86_64"))
def test_terminal_emulator(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    if "emulator" not in devices:
        raise SkipTest("emulator role is not connected")
    return _run_terminal_tab_test(devices["emulator"], cfg)


@e2e_test("VS-04-pixel", "Background and resume preserves VibeStudio without crash on Pixel 8a", tags=("lifecycle", "pixel", "arm64"))
def test_background_resume_pixel(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    return _run_background_resume_test(devices["pixel"], cfg)


@e2e_test("VS-04-emulator", "Background and resume preserves VibeStudio without crash on Pixel Fold emulator", tags=("lifecycle", "emulator", "x86_64"))
def test_background_resume_emulator(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    if "emulator" not in devices:
        raise SkipTest("emulator role is not connected")
    return _run_background_resume_test(devices["emulator"], cfg)
