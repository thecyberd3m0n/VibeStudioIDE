"""Workspace, TerminalService FGS, and lifecycle E2E tests on Pixel 8a and Pixel Fold emulator."""

from __future__ import annotations

import re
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

        svc = inspect_service(dev, app_id, "com.vibestudio.app.service.TerminalService")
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


def _type_cmd(dev: AdbDevice, cmd: str, settle_s: float = 0.4) -> None:
    dev.input_text(cmd)
    time.sleep(settle_s)
    dev.keyevent("KEYCODE_ENTER")


def _wait_for_file(dev: AdbDevice, app_id: str, rel_path: str, timeout_s: float) -> str:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        proc = dev.run("shell", f"run-as {shlex.quote(app_id)} cat {shlex.quote(rel_path)}", timeout=15.0)
        if proc.returncode == 0 and proc.stdout.strip():
            return proc.stdout.strip()
        time.sleep(2.0)
    return ""


def _run_sudo_apt_test(dev: AdbDevice, cfg: dict[str, Any]) -> dict[str, Any]:
    app_id = cfg["app_id"]
    crash_patterns = tuple(cfg.get("crash_patterns", []))
    home_rel = "files/debian-fs/home/dev"
    markers = [".e2e_user", ".e2e_uid", ".e2e_sudo_uid", ".e2e_no_sudo_rc", ".e2e_updated", ".e2e_mvn_ver"]
    rm_args = " ".join(shlex.quote(f"{home_rel}/{m}") for m in markers)
    dev.run("shell", f"run-as {shlex.quote(app_id)} rm -f {rm_args}", timeout=15.0)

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
        time.sleep(3.0)

        # 1. Verify default shell is non-root dev (uid 1000) and sudo elevates to uid 0
        _type_cmd(dev, "whoami > .e2e_user && id -u > .e2e_uid && sudo id -u > .e2e_sudo_uid")
        sudo_uid = _wait_for_file(dev, app_id, f"{home_rel}/.e2e_sudo_uid", timeout_s=30.0)
        dev_user = _wait_for_file(dev, app_id, f"{home_rel}/.e2e_user", timeout_s=10.0)
        dev_uid = _wait_for_file(dev, app_id, f"{home_rel}/.e2e_uid", timeout_s=10.0)

        assert dev_user == "dev", f"Expected default shell user 'dev', got: {dev_user!r}"
        assert dev_uid == "1000", f"Expected dev UID 1000, got: {dev_uid!r}"
        assert sudo_uid == "0", f"Expected sudo UID 0, got: {sudo_uid!r}"

        # 2. Verify non-root dev is rejected by dpkg without sudo (lowered permissions)
        _type_cmd(dev, "dpkg --configure -a 2> .e2e_no_sudo_rc")
        no_sudo_err = _wait_for_file(dev, app_id, f"{home_rel}/.e2e_no_sudo_rc", timeout_s=20.0)
        assert "superuser privilege" in no_sudo_err or "Permission denied" in no_sudo_err, (
            f"Expected dpkg without sudo to be denied as dev, got: {no_sudo_err!r}"
        )

        # 3. Update apt indices and naturally run `sudo apt install maven`, confirming [Y/n]
        _type_cmd(dev, "sudo apt update && echo ok > .e2e_updated")
        updated = _wait_for_file(dev, app_id, f"{home_rel}/.e2e_updated", timeout_s=90.0)
        assert updated == "ok", "Timed out waiting for sudo apt update"

        _type_cmd(dev, "sudo apt install maven")
        time.sleep(10.0)
        _type_cmd(dev, "y")

        # Wait until dpkg marks maven as `install ok installed` (fail fast if apt logs an error)
        deadline = time.monotonic() + 360.0
        mvn_installed = False
        while time.monotonic() < deadline:
            chk = dev.run(
                "shell",
                f"run-as {shlex.quote(app_id)} grep -A1 '^Package: maven$' files/debian-fs/var/lib/dpkg/status",
                timeout=15.0,
            )
            if chk.returncode == 0 and "install ok installed" in chk.stdout:
                mvn_installed = True
                break
            hist = dev.run(
                "shell",
                f"run-as {shlex.quote(app_id)} cat files/debian-fs/var/log/apt/history.log",
                timeout=15.0,
            )
            if hist.returncode == 0 and "Error:" in hist.stdout:
                term = dev.run(
                    "shell",
                    f"run-as {shlex.quote(app_id)} tail -n 40 files/debian-fs/var/log/apt/term.log",
                    timeout=15.0,
                )
                raise AssertionError(f"`sudo apt install maven` failed:\n{term.stdout}")
            time.sleep(5.0)

        assert mvn_installed, "Timed out waiting for `sudo apt install maven` to finish installing maven"
        time.sleep(2.0)
        _type_cmd(dev, "mvn --version > .e2e_mvn_ver")
        mvn_ver = _wait_for_file(dev, app_id, f"{home_rel}/.e2e_mvn_ver", timeout_s=30.0)
        mvn_ready = bool(mvn_ver)

        fatals = log.find_fatal_errors()

    assert not fatals, f"Fatal errors during sudo apt test: {fatals[:5]}"
    assert mvn_ready, "Timed out waiting for `sudo apt install maven` to finish and `mvn --version` to succeed"
    first_line = re.sub(r"\x1b\[[0-9;]*m", "", mvn_ver.splitlines()[0]).strip()
    assert first_line.startswith("Apache Maven "), f"Expected Apache Maven version output, got: {mvn_ver!r}"
    return {
        "USER": dev_user,
        "DEV_UID": dev_uid,
        "SUDO_UID": sudo_uid,
        "NO_SUDO_ERR": no_sudo_err.splitlines()[0],
        "MVN_VER": first_line,
    }


@e2e_test("VS-06-sudo-apt-pixel", "dev user elevates via passwordless sudo and runs `sudo apt install maven` on Pixel 8a", tags=("sudo", "terminal", "pixel", "arm64"))
def test_sudo_apt_pixel(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    return _run_sudo_apt_test(devices["pixel"], cfg)
