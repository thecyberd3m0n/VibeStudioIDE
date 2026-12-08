"""Workspace, TerminalService FGS, and lifecycle E2E tests on Pixel 8a and Pixel Fold emulator."""

from __future__ import annotations

import base64
import shlex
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


def _run_sudo_apt_test(dev: AdbDevice, cfg: dict[str, Any]) -> dict[str, Any]:
    app_id = cfg["app_id"]
    crash_patterns = tuple(cfg.get("crash_patterns", []))
    result_rel = "files/debian-fs/home/dev/.sudo_apt_e2e_result.txt"

    dev.run("shell", f"run-as {shlex.quote(app_id)} rm -f {shlex.quote(result_rel)}", timeout=15.0)

    with LogcatWatcher(dev, app_id=app_id, extra_fatal_patterns=crash_patterns) as log:
        top = _cold_launch(dev, cfg, settle_s=2.5)
        if "MainActivity" not in top or app_id not in top:
            raise SkipTest(f"Device did not reach MainActivity (top={top}); onboarding must succeed first.")

        if not dev.find_nodes(short_id="btn_launch_terminal"):
            dev.tap_node(timeout=8.0, short_id="btn_launcher_container")
            dev.wait_for_node(timeout=8.0, short_id="btn_launch_terminal")

        dev.tap_node(timeout=10.0, short_id="btn_launch_terminal")
        term_node = dev.wait_for_node(timeout=15.0, short_id="terminal_view")
        dev.tap(*term_node.center)
        time.sleep(2.5)

        script = "\n".join(
            [
                'OUT=/home/dev/.sudo_apt_e2e_result.txt',
                'TMP=/home/dev/.sudo_apt_e2e_result.tmp',
                'rm -f "$OUT" "$TMP"',
                'echo "DEV_UID=$(id -u)" > "$TMP"',
                'echo "SUDO_UID=$(sudo id -u 2>&1)" >> "$TMP"',
                'apt-get install -y gh >/dev/null 2>&1; echo "NO_SUDO_RC=$?" >> "$TMP"',
                'sudo apt-get update >/dev/null 2>&1 && sudo apt-get install -y gh >/dev/null 2>&1; echo "SUDO_APT_RC=$?" >> "$TMP"',
                'echo "GH_VER=$(gh --version 2>&1 | head -n 1)" >> "$TMP"',
                'echo "DONE=1" >> "$TMP"',
                'mv "$TMP" "$OUT"',
            ]
        )
        encoded = base64.b64encode(script.encode("utf-8")).decode("ascii")
        dev.input_text(f"echo {encoded} | base64 -d | bash")
        time.sleep(0.4)
        dev.keyevent("KEYCODE_ENTER")

        deadline = time.monotonic() + 120.0
        result_text = ""
        while time.monotonic() < deadline:
            proc = dev.run("shell", f"run-as {shlex.quote(app_id)} cat {shlex.quote(result_rel)}", timeout=15.0)
            if proc.returncode == 0 and "DONE=1" in proc.stdout:
                result_text = proc.stdout.strip()
                break
            time.sleep(2.0)

        fatals = log.find_fatal_errors()

    assert not fatals, f"Fatal errors during sudo apt test: {fatals[:5]}"
    assert result_text, "Timed out waiting for sudo apt E2E command to complete in Terminal"
    kv = dict(line.split("=", 1) for line in result_text.splitlines() if "=" in line)
    assert kv.get("DEV_UID") == "1000", f"Expected dev UID 1000, got: {kv}"
    assert kv.get("SUDO_UID") == "0", f"Expected sudo UID 0, got: {kv}"
    assert kv.get("NO_SUDO_RC") != "0", f"Expected apt-get without sudo to fail as dev, got: {kv}"
    assert kv.get("SUDO_APT_RC") == "0", f"Expected sudo apt-get install -y gh to succeed, got: {kv}"
    assert (kv.get("GH_VER") or "").startswith("gh version "), f"Expected gh --version output, got: {kv}"
    return kv


@e2e_test("VS-06-sudo-apt-pixel", "dev user elevates via passwordless sudo and installs gh via apt on Pixel 8a", tags=("sudo", "terminal", "pixel", "arm64"))
def test_sudo_apt_pixel(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    return _run_sudo_apt_test(devices["pixel"], cfg)
