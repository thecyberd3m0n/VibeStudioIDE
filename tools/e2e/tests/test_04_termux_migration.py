"""E2E test verifying in-place migration from legacy Termux v0.3.2 to Debian rootfs on Pixel 8a (arm64 only)."""

from __future__ import annotations

import base64
import os
import shlex
import shutil
import subprocess
import time
import urllib.request
from pathlib import Path
from typing import Any

from android_e2e import (
    AdbDevice,
    LogcatWatcher,
    SkipTest,
    e2e_test,
    inspect_service,
    inspect_top_activity,
)

V032_APK_URL = "https://github.com/thecyberd3m0n/VibeStudioIDE/releases/download/v0.3.2/VibeStudio-0.3.2-aarch64.apk"
CACHE_DIR = Path.home() / ".cache" / "vibestudio-e2e"
V032_RAW_APK = CACHE_DIR / "VibeStudio-0.3.2-aarch64.apk"
V032_DEBUG_APK = CACHE_DIR / "VibeStudio-0.3.2-aarch64-debugsigned.apk"
DEBUG_KEYSTORE = Path.home() / ".android" / "debug.keystore"


def _find_apksigner() -> Path:
    found = shutil.which("apksigner")
    if found:
        return Path(found)
    sdk_roots = [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        str(Path.home() / "Android" / "Sdk"),
    ]
    for root in sdk_roots:
        if not root:
            continue
        bt_dir = Path(root) / "build-tools"
        if not bt_dir.is_dir():
            continue
        versions = sorted(bt_dir.iterdir(), reverse=True)
        for ver_dir in versions:
            cand = ver_dir / "apksigner"
            if cand.is_file():
                return cand
    raise FileNotFoundError("Could not locate 'apksigner' in PATH or Android SDK build-tools.")


def _ensure_v032_debugsigned_apk() -> Path:
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    if not V032_RAW_APK.is_file() or V032_RAW_APK.stat().st_size == 0:
        part = V032_RAW_APK.with_suffix(".apk.part")
        req = urllib.request.Request(V032_APK_URL, headers={"User-Agent": "VibeStudio-E2E/1.0"})
        with urllib.request.urlopen(req, timeout=120) as resp, part.open("wb") as out:
            shutil.copyfileobj(resp, out)
        part.replace(V032_RAW_APK)

    if not DEBUG_KEYSTORE.is_file():
        raise FileNotFoundError(f"Android debug keystore not found at {DEBUG_KEYSTORE}")

    need_sign = (
        not V032_DEBUG_APK.is_file()
        or V032_DEBUG_APK.stat().st_size == 0
        or V032_DEBUG_APK.stat().st_mtime < V032_RAW_APK.stat().st_mtime
        or V032_DEBUG_APK.stat().st_mtime < DEBUG_KEYSTORE.stat().st_mtime
    )
    if need_sign:
        apksigner = _find_apksigner()
        tmp_out = V032_DEBUG_APK.with_suffix(".apk.tmp")
        proc = subprocess.run(
            [
                str(apksigner),
                "sign",
                "--ks",
                str(DEBUG_KEYSTORE),
                "--ks-key-alias",
                "androiddebugkey",
                "--ks-pass",
                "pass:android",
                "--key-pass",
                "pass:android",
                "--out",
                str(tmp_out),
                str(V032_RAW_APK),
            ],
            capture_output=True,
            text=True,
            timeout=120,
        )
        if proc.returncode != 0:
            raise RuntimeError(f"apksigner sign failed: {proc.stdout}\n{proc.stderr}")
        verify = subprocess.run(
            [str(apksigner), "verify", str(tmp_out)],
            capture_output=True,
            text=True,
            timeout=60,
        )
        if verify.returncode != 0:
            raise RuntimeError(f"apksigner verify failed: {verify.stdout}\n{verify.stderr}")
        tmp_out.replace(V032_DEBUG_APK)
    return V032_DEBUG_APK


def _resolve_target_apk(cfg: dict[str, Any]) -> Path:
    e2e_root = Path(__file__).resolve().parents[1]
    raw = cfg.get("apk_path", "../../app/build/outputs/apk/debug/app-debug.apk")
    apk = (e2e_root / raw).resolve()
    if not apk.is_file():
        raise FileNotFoundError(f"Target debug APK not found: {apk}. Build :app:assembleDebug first.")
    return apk


def _complete_onboarding(dev: AdbDevice, app_id: str, launch_activity: str, timeout_s: float) -> tuple[str, str]:
    dev.start_activity(f"{app_id}/{launch_activity}", wait=True)
    dev.wait_for_node(timeout=20.0, short_id="btn_next")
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
        f"Timed out waiting for onboarding install ({timeout_s}s). status={last_status!r}\n"
        f"--- install log ---\n{last_log}"
    )

    # Step 2 -> Step 3 (Git) -> "Later" -> MainActivity
    dev.tap_node(timeout=10.0, short_id="btn_next")
    time.sleep(1.0)
    dev.tap_node(timeout=10.0, short_id="btn_back")
    time.sleep(2.0)
    top, _ = inspect_top_activity(dev, app_id)
    assert "MainActivity" in top, f"Expected MainActivity after onboarding, got: {top}"
    return last_status, last_log


def _open_launcher_item(dev: AdbDevice, button_id: str) -> None:
    if not dev.find_nodes(short_id=button_id):
        dev.tap_node(timeout=10.0, short_id="btn_launcher_container")
        dev.wait_for_node(timeout=10.0, short_id=button_id)
    dev.tap_node(timeout=10.0, short_id=button_id)


def _run_shell_in_terminal_ui(dev: AdbDevice, script: str, settle_s: float = 3.0) -> None:
    term_node = dev.wait_for_node(timeout=15.0, short_id="terminal_view")
    dev.tap(*term_node.center)
    time.sleep(2.0)
    encoded = base64.b64encode(script.encode("utf-8")).decode("ascii")
    # Base64 avoids Android `input text` escaping issues with quotes/spaces/newlines.
    dev.input_text(f"echo {encoded} | base64 -d | sh")
    time.sleep(0.4)
    dev.keyevent("KEYCODE_ENTER")
    time.sleep(settle_s)


def _run_as(dev: AdbDevice, app_id: str, sh_cmd: str) -> subprocess.CompletedProcess[str]:
    return dev.run("shell", f"run-as {shlex.quote(app_id)} sh -c {shlex.quote(sh_cmd)}", timeout=20.0)


@e2e_test(
    "VS-05-migration-pixel",
    "In-place upgrade from Termux v0.3.2 moves user home files into Debian /home/dev on Pixel 8a (arm64)",
    tags=("migration", "pixel", "arm64"),
)
def test_termux_to_debian_migration_pixel8a(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    dev = devices["pixel"]
    abi = dev.getprop("ro.product.cpu.abi")
    if not abi.startswith("arm64"):
        raise SkipTest(f"v0.3.2 migration test is arm64-only (device ABI={abi!r})")

    app_id = cfg["app_id"]
    launch_activity = cfg.get("launch_activity", ".activity.OnboardingActivity")
    crash_patterns = tuple(cfg.get("crash_patterns", []))
    target_apk = _resolve_target_apk(cfg)
    v032_apk = _ensure_v032_debugsigned_apk()

    # 1. Clean install of debug-resigned v0.3.2 (Termux build)
    dev.force_stop(app_id)
    dev.run("uninstall", app_id, timeout=60.0)
    time.sleep(0.5)
    dev.install_apk(v032_apk, replace=False, allow_test=True, reinstall_on_incompatible=False)

    # 2. Complete v0.3.2 Termux onboarding
    with LogcatWatcher(dev, app_id=app_id, extra_fatal_patterns=crash_patterns) as v032_log:
        v032_status, _ = _complete_onboarding(dev, app_id, launch_activity, timeout_s=240.0)

        # 3. Create realistic user files in v0.3.2 $HOME via Terminal tab
        _open_launcher_item(dev, "btn_launch_terminal")
        seed_script = "\n".join(
            [
                "set -e",
                'printf "vibestudio-termux-migration-ok-42\\n" > "$HOME/migration_marker.txt"',
                'mkdir -p "$HOME/my_project/src"',
                'printf "print(\'hello from migrated project\')\\n" > "$HOME/my_project/src/hello.py"',
                'printf "export VIBE_MIGRATED=yes\\n" > "$HOME/.custom_dotfile"',
                'mkdir -p "$HOME/notes dir"',
                'printf "# Todo\\n- keep spaces intact\\n" > "$HOME/notes dir/todo.md"',
                'ln -sf migration_marker.txt "$HOME/marker_link.txt"',
                "sync",
            ]
        )
        _run_shell_in_terminal_ui(dev, seed_script, settle_s=3.5)

        # Confirm files exist in v0.3.2 Files tab before upgrading
        _open_launcher_item(dev, "btn_launch_files")
        dev.wait_for_node(timeout=15.0, text_contains="migration_marker.txt")
        dev.wait_for_node(timeout=10.0, text_contains="my_project")
        v032_fatals = v032_log.find_fatal_errors()

    assert not v032_fatals, f"Fatal errors while seeding v0.3.2: {v032_fatals[:5]}"

    # 4. In-place upgrade to new Debian debug APK (NO uninstall, NO pm clear!)
    dev.force_stop(app_id)
    time.sleep(0.5)
    dev.install_apk(target_apk, replace=True, allow_test=True, reinstall_on_incompatible=False)

    # Verify pre-migration Termux files survived the in-place APK upgrade
    pre_check = _run_as(
        dev,
        app_id,
        'test -f files/home/migration_marker.txt && test -d files/usr && echo "PRE_OK"',
    )
    assert "PRE_OK" in pre_check.stdout, (
        f"Expected legacy Termux files/home & files/usr to exist immediately after in-place upgrade, "
        f"got rc={pre_check.returncode} out={pre_check.stdout!r} err={pre_check.stderr!r}"
    )

    # 5. Launch upgraded app -> must trigger Debian onboarding and migrate legacy home
    with LogcatWatcher(dev, app_id=app_id, extra_fatal_patterns=crash_patterns) as mig_log:
        debian_status, debian_install_log = _complete_onboarding(dev, app_id, launch_activity, timeout_s=180.0)

        # 6. Strict filesystem verification via run-as (now debuggable!)
        old_home_gone = _run_as(dev, app_id, '[ ! -e files/home ] && echo "NO_OLD_HOME"')
        assert "NO_OLD_HOME" in old_home_gone.stdout, (
            f"Legacy files/home must be physically moved and deleted! "
            f"ls files/home: {_run_as(dev, app_id, 'ls -la files/home').stdout!r}"
        )

        old_usr_gone = _run_as(dev, app_id, '[ ! -e files/usr ] && [ ! -L files/h ] && [ ! -L files/u ] && [ ! -L h ] && [ ! -L u ] && [ ! -e files/.bootstrap_ok ] && echo "NO_OLD_USR"')
        assert "NO_OLD_USR" in old_usr_gone.stdout, (
            f"Legacy files/usr and Termux symlinks must be removed after Debian install! "
            f"ls files: {_run_as(dev, app_id, 'ls -la files').stdout!r}"
        )

        expected_files = {
            "files/debian-fs/home/dev/migration_marker.txt": "vibestudio-termux-migration-ok-42",
            "files/debian-fs/home/dev/my_project/src/hello.py": "print('hello from migrated project')",
            "files/debian-fs/home/dev/.custom_dotfile": "export VIBE_MIGRATED=yes",
            "files/debian-fs/home/dev/notes dir/todo.md": "# Todo\n- keep spaces intact",
        }
        for rel_path, expected_content in expected_files.items():
            res = _run_as(dev, app_id, f'cat "{rel_path}"')
            assert res.returncode == 0, f"Missing migrated file {rel_path}: {res.stderr!r}"
            assert res.stdout.strip() == expected_content, (
                f"Content mismatch for {rel_path}: expected {expected_content!r}, got {res.stdout.strip()!r}"
            )

        symlink_res = _run_as(dev, app_id, 'readlink "files/debian-fs/home/dev/marker_link.txt"')
        assert symlink_res.returncode == 0 and symlink_res.stdout.strip() == "migration_marker.txt", (
            f"Expected preserved symlink marker_link.txt -> migration_marker.txt, "
            f"got rc={symlink_res.returncode} out={symlink_res.stdout!r}"
        )

        home_listing = _run_as(dev, app_id, "ls -la files/debian-fs/home/dev").stdout.strip()

        # 7. Verify migrated files are visible in the upgraded Files tab
        _open_launcher_item(dev, "btn_launch_files")
        dev.wait_for_node(timeout=15.0, text_contains="migration_marker.txt")
        dev.wait_for_node(timeout=10.0, text_contains="my_project")

        # 8. Verify live Debian terminal starts in /home/dev and can read migrated files
        _open_launcher_item(dev, "btn_launch_terminal")
        verify_script = "\n".join(
            [
                "{",
                '  echo "PWD=$(pwd)"',
                '  echo "HOME=$HOME"',
                '  echo "MARKER=$(cat /home/dev/migration_marker.txt)"',
                '  echo "LINK=$(cat /home/dev/marker_link.txt)"',
                '} > /home/dev/.debian_e2e_check.txt',
                "sync",
            ]
        )
        _run_shell_in_terminal_ui(dev, verify_script, settle_s=4.0)

        svc = inspect_service(dev, app_id, ".service.TerminalService")
        term_check = _run_as(dev, app_id, "cat files/debian-fs/home/dev/.debian_e2e_check.txt")
        mig_fatals = mig_log.find_fatal_errors()

    assert not mig_fatals, f"Fatal errors during/after migration: {mig_fatals[:5]}"
    assert svc.is_running, f"Expected TerminalService running after opening Debian terminal: {svc}"
    assert "moving legacy home" in debian_install_log.lower(), (
        f"Expected migration log in install_log_text, got:\n{debian_install_log}"
    )
    assert "PWD=/home/dev" in term_check.stdout, f"Unexpected Debian terminal PWD check: {term_check.stdout!r}"
    assert "HOME=/home/dev" in term_check.stdout, f"Unexpected Debian terminal HOME check: {term_check.stdout!r}"
    assert "MARKER=vibestudio-termux-migration-ok-42" in term_check.stdout, (
        f"Debian terminal could not read migrated marker: {term_check.stdout!r}"
    )
    assert "LINK=vibestudio-termux-migration-ok-42" in term_check.stdout, (
        f"Debian terminal could not follow migrated symlink: {term_check.stdout!r}"
    )

    return {
        "abi": abi,
        "v032_status": v032_status,
        "debian_status": debian_status,
        "legacy_home_removed": True,
        "legacy_usr_removed": True,
        "debian_terminal_check": term_check.stdout.strip().splitlines(),
        "migrated_home_listing": home_listing.splitlines(),
    }
