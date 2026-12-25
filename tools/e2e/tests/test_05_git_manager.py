"""End-to-end tests verifying GitManager (via ProotProcessManager) and Log Viewer on Pixel 8a."""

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


def _type_cmd(dev: AdbDevice, cmd: str, settle_s: float = 0.4) -> None:
    dev.input_text(cmd)
    time.sleep(settle_s)
    dev.keyevent("KEYCODE_ENTER")


def _wait_for_file(dev: AdbDevice, app_id: str, rel_path: str, timeout_s: float) -> str:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        proc = dev.run("shell", f"run-as {shlex.quote(app_id)} cat {shlex.quote(rel_path)}", timeout=15.0)
        if proc.returncode == 0 and proc.stdout.strip():
            return proc.stdout
        time.sleep(1.5)
    return ""


def _wait_for_text(dev: AdbDevice, predicate_desc: str, check_fn, timeout_s: float = 20.0):
    deadline = time.monotonic() + timeout_s
    last_nodes = []
    while time.monotonic() < deadline:
        last_nodes = dev.ui_dump(retries=1, dump_timeout=8.0)
        res = check_fn(last_nodes)
        if res:
            return res
        time.sleep(1.0)
    sample = [(n.short_id, n.text, n.content_desc) for n in last_nodes if n.text or n.short_id or n.content_desc][:40]
    raise AssertionError(f"Timed out waiting for {predicate_desc}. Visible nodes: {sample}")


def _run_git_manager_e2e(dev: AdbDevice, cfg: dict[str, Any]) -> dict[str, Any]:
    app_id = cfg["app_id"]
    crash_patterns = tuple(cfg.get("crash_patterns", []))
    repo_name = "e2e_git_repo"
    repo_rel = f"files/debian-fs/home/dev/{repo_name}"

    # Clean up any leftover repo from previous runs
    dev.run("shell", f"run-as {shlex.quote(app_id)} rm -rf {shlex.quote(repo_rel)}", timeout=15.0)

    expected_committed_hello = "line1\n  modified line2\nline3\n"

    with LogcatWatcher(dev, app_id=app_id, extra_fatal_patterns=crash_patterns) as log:
        top = _cold_launch(dev, cfg, settle_s=2.5)
        if "MainActivity" not in top or app_id not in top:
            raise SkipTest(f"Device did not reach MainActivity (top={top}); onboarding must succeed first.")

        # 1. Initialize a clean git repo inside ~/e2e_git_repo using Terminal tab
        if not dev.find_nodes(short_id="btn_launch_terminal"):
            dev.tap_node(timeout=8.0, short_id="btn_launcher_container")
            dev.wait_for_node(timeout=8.0, short_id="btn_launch_terminal")
        dev.tap_node(timeout=10.0, short_id="btn_launch_terminal")
        term_node = dev.wait_for_node(timeout=15.0, short_id="terminal_view")
        dev.tap(*term_node.center)
        time.sleep(2.5)

        setup_script = (
            f"mkdir -p ~/{repo_name} && cd ~/{repo_name} && "
            "git init -b main && "
            "git config user.name 'E2E Tester' && "
            "git config user.email 'e2e@vibestudio.app' && "
            "printf 'line1\\n  indented line2\\n' > hello.txt && "
            "git add hello.txt && git commit -m 'Initial commit' && "
            "printf 'line1\\n  modified line2\\nline3\\n' > hello.txt && "
            "printf 'untracked note\\n' > notes.txt && "
            "echo READY > .e2e_ready\n"
        )
        setup_b64 = base64.b64encode(setup_script.encode("utf-8")).decode("ascii")
        write_proc = dev.run(
            "shell",
            f"run-as {shlex.quote(app_id)} sh -c {shlex.quote(f'echo {setup_b64} | base64 -d > files/debian-fs/home/dev/.e2e_git_setup.sh')}",
            timeout=15.0,
        )
        assert write_proc.returncode == 0, f"Failed writing setup script: {write_proc.stderr}"
        _type_cmd(dev, "bash ~/.e2e_git_setup.sh")
        ready = _wait_for_file(dev, app_id, f"{repo_rel}/.e2e_ready", timeout_s=30.0)
        assert "READY" in ready, f"Timed out waiting for git test repo setup; got: {ready!r}"
        dev.run("shell", f"run-as {shlex.quote(app_id)} rm -f {shlex.quote(repo_rel + '/.e2e_ready')} files/debian-fs/home/dev/.e2e_git_setup.sh", timeout=15.0)

        # 2. Cold relaunch so Terminal is NOT open, then open Files -> e2e_git_repo -> Git Status
        #    (verifies GitManager starts TerminalService FGS on its own without opening Terminal).
        top = _cold_launch(dev, cfg, settle_s=2.5)
        assert "MainActivity" in top, f"Expected MainActivity on relaunch, got: {top}"
        if not dev.find_nodes(short_id="btn_launch_files"):
            dev.tap_node(timeout=8.0, short_id="btn_launcher_container")
        dev.tap_node(timeout=10.0, short_id="btn_launch_files")
        dev.wait_for_node(timeout=10.0, short_id="tv_current_path")

        repo_node = _wait_for_text(
            dev,
            f"directory {repo_name} in Files tab",
            lambda nodes: next((n for n in nodes if (n.text or "").strip() == repo_name), None),
            timeout_s=15.0,
        )
        dev.tap(*repo_node.center)

        git_toggle = dev.wait_for_node(timeout=15.0, short_id="btn_git_changes_toggle")
        dev.tap(*git_toggle.center)

        # 3. Verify refreshRepositoryState + getLastCommit in GitStatusView
        branch_text = _wait_for_text(
            dev,
            "tv_current_branch == main",
            lambda nodes: next((n.text for n in nodes if n.short_id == "tv_current_branch" and (n.text or "").strip() == "main"), None),
            timeout_s=20.0,
        )
        commit_subject = _wait_for_text(
            dev,
            "tv_commit_subject == Initial commit",
            lambda nodes: next((n.text for n in nodes if n.short_id == "tv_commit_subject" and "Initial commit" in (n.text or "")), None),
            timeout_s=15.0,
        )
        hello_node = _wait_for_text(
            dev,
            "hello.txt in GitStatusView",
            lambda nodes: next((n for n in nodes if (n.text or "").strip() == "hello.txt"), None),
            timeout_s=15.0,
        )
        _wait_for_text(
            dev,
            "notes.txt in GitStatusView",
            lambda nodes: next((n for n in nodes if (n.text or "").strip() == "notes.txt"), None),
            timeout_s=15.0,
        )

        # 4. Tap hello.txt to exercise getFileAtHead (raw byte-exact stdout) & DiffEditorFragment
        dev.tap(*hello_node.center)
        time.sleep(3.0)
        # Return from Diff tab back to Files/GitStatusView tab
        dev.keyevent("KEYCODE_BACK")
        dev.wait_for_node(timeout=15.0, short_id="et_commit_message")

        # 5. Rapidly tap individual "+" stage buttons back-to-back to verify repo-lane serialization
        #    avoids .git/index.lock races, then verify both files end up under STAGED CHANGES (2).
        plus_buttons = _wait_for_text(
            dev,
            "two per-file stage (+) buttons",
            lambda nodes: [n for n in nodes if (n.text or "").strip() == "+" and (n.content_desc or "") != "Stage all changes"]
            if len([n for n in nodes if (n.text or "").strip() == "+" and (n.content_desc or "") != "Stage all changes"]) >= 2
            else None,
            timeout_s=15.0,
        )
        dev.tap(*plus_buttons[0].center)
        dev.tap(*plus_buttons[1].center)
        _wait_for_text(
            dev,
            "STAGED CHANGES (2) section",
            lambda nodes: next((n for n in nodes if "STAGED CHANGES (2)" in (n.text or "")), None),
            timeout_s=20.0,
        )

        # Verify TerminalService FGS was started by GitManager without opening Terminal
        svc = inspect_service(dev, app_id, "com.vibestudio.app.service.TerminalService")
        assert svc.is_running, f"Expected TerminalService running after Git commands without Terminal: {svc}"

        et_msg = dev.wait_for_node(timeout=10.0, short_id="et_commit_message")
        dev.tap(*et_msg.center)
        time.sleep(0.5)
        dev.input_text("E2E_Proot_commit")
        time.sleep(0.5)
        dev.keyevent("KEYCODE_BACK")  # hide keyboard if covering button
        time.sleep(0.5)
        dev.tap_node(timeout=10.0, short_id="btn_git_action")

        new_subject = _wait_for_text(
            dev,
            "tv_commit_subject == E2E_Proot_commit",
            lambda nodes: next((n.text for n in nodes if n.short_id == "tv_commit_subject" and "E2E_Proot_commit" in (n.text or "")), None),
            timeout_s=20.0,
        )

        # 6. Verify commit history (getCommitLog) and commit files (getCommitFiles)
        dev.tap_node(timeout=10.0, short_id="btn_commit_history")
        history_commit = _wait_for_text(
            dev,
            "E2E_Proot_commit in commit history",
            lambda nodes: next((n for n in nodes if "E2E_Proot_commit" in (n.text or "") and n.short_id != "tv_commit_subject"), None),
            timeout_s=20.0,
        )
        dev.tap(*history_commit.center)
        _wait_for_text(
            dev,
            "hello.txt in commit files",
            lambda nodes: next((n for n in nodes if (n.text or "").strip() == "hello.txt"), None),
            timeout_s=20.0,
        )
        # Navigate back twice: commit files -> history -> changes
        dev.tap_node(timeout=10.0, short_id="btn_git_back")
        time.sleep(0.8)
        dev.tap_node(timeout=10.0, short_id="btn_git_back")
        dev.wait_for_node(timeout=10.0, short_id="et_commit_message")

        # 7. Verify fetchBranches via actual branch dialog title and current branch row
        dev.tap_node(timeout=10.0, short_id="ll_branch_selector")
        _wait_for_text(
            dev,
            "branch dialog row '✓ main (current)'",
            lambda nodes: next((n for n in nodes if (n.text or "").strip() == "✓ main (current)"), None),
            timeout_s=15.0,
        )
        dev.keyevent("KEYCODE_BACK")
        time.sleep(0.8)

        # 8. Modify hello.txt on disk, refresh, and revert via GitManager.revertFile -> verify exact bytes
        dirty_b64 = base64.b64encode(b"dirty change\n").decode("ascii")
        dev.run(
            "shell",
            f"run-as {shlex.quote(app_id)} sh -c {shlex.quote(f'echo {dirty_b64} | base64 -d > {repo_rel}/hello.txt')}",
            timeout=15.0,
        )
        dev.tap_node(timeout=10.0, short_id="btn_git_refresh")
        revert_btn = _wait_for_text(
            dev,
            "Revert file changes button",
            lambda nodes: next((n for n in nodes if (n.content_desc or "") == "Revert file changes"), None),
            timeout_s=20.0,
        )
        dev.tap(*revert_btn.center)
        confirm_revert = _wait_for_text(
            dev,
            "Revert confirmation button",
            lambda nodes: next((n for n in nodes if (n.text or "").strip() == "Revert"), None),
            timeout_s=10.0,
        )
        dev.tap(*confirm_revert.center)

        # Wait for revert to restore exact committed content (preserving indent and trailing newline)
        deadline = time.monotonic() + 20.0
        restored = ""
        while time.monotonic() < deadline:
            proc = dev.run("shell", f"run-as {shlex.quote(app_id)} cat {shlex.quote(repo_rel + '/hello.txt')}", timeout=15.0)
            restored = proc.stdout
            if restored == expected_committed_hello:
                break
            time.sleep(1.0)
        assert restored == expected_committed_hello, (
            f"Expected revertFile to restore exact bytes {expected_committed_hello!r}, got {restored!r}"
        )

        # 9. Verify Log Viewer displays unified "Git Process Manager" channel with logged commands
        dev.tap_node(timeout=8.0, short_id="btn_launcher_container")
        dev.tap_node(timeout=10.0, short_id="btn_launch_settings")
        dev.tap_node(timeout=10.0, short_id="btn_settings_logs")
        git_card = _wait_for_text(
            dev,
            "Git Process Manager card in Log Viewer",
            lambda nodes: next((n for n in nodes if "Git Process Manager" in (n.text or "")), None),
            timeout_s=15.0,
        )
        dev.tap(*git_card.center)
        log_detail = _wait_for_text(
            dev,
            "CMD/EXIT log entries in Git Process Manager channel",
            lambda nodes: [n.text for n in nodes if n.text and ("CMD " in n.text or "EXIT " in n.text)],
            timeout_s=15.0,
        )

        fatals = [f for f in log.find_fatal_errors() if "UiAutomation" not in f]

    # Cleanup test repo
    dev.run("shell", f"run-as {shlex.quote(app_id)} rm -rf {shlex.quote(repo_rel)}", timeout=15.0)

    assert not fatals, f"Fatal errors during GitManager E2E: {fatals[:5]}"
    return {
        "branch": branch_text,
        "initial_commit": commit_subject,
        "new_commit": new_subject,
        "reverted_exact_match": restored == expected_committed_hello,
        "git_log_lines_visible": len(log_detail),
    }


@e2e_test("VS-07-git-pixel", "GitManager works end-to-end via ProotProcessManager on Pixel 8a (arm64)", tags=("git", "pixel", "arm64"))
def test_git_manager_pixel(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    return _run_git_manager_e2e(devices["pixel"], cfg)
