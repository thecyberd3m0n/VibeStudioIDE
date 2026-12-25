"""End-to-end test verifying LanguageServerManager (LSP4J + ProotProcessManager) and Editor outline on Pixel 8a."""

from __future__ import annotations

import base64
from pathlib import Path
import shlex
import struct
import time
import zlib
from typing import Any

from android_e2e import (
    AdbDevice,
    LogcatWatcher,
    SkipTest,
    e2e_test,
    inspect_top_activity,
)


def _count_red_pixels_in_png_rect(png_path: str, left: int, top: int, right: int, bottom: int) -> int:
    """Counts red underline pixels (vibe_error_red #F87171) inside a PNG rectangle using stdlib only."""
    with open(png_path, "rb") as f:
        data = f.read()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", f"Not a valid PNG: {png_path}"
    pos = 8
    width = height = 0
    color_type = 6
    idat = bytearray()
    while pos < len(data):
        length, ctype = struct.unpack(">I4s", data[pos : pos + 8])
        chunk = data[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type = struct.unpack(">IIBB", chunk[:10])
            assert bit_depth == 8, f"Unsupported PNG bit depth {bit_depth}"
        elif ctype == b"IDAT":
            idat.extend(chunk)
        elif ctype == b"IEND":
            break
    bpp = 4 if color_type == 6 else 3
    stride = width * bpp
    raw = zlib.decompress(bytes(idat))
    prev = bytearray(stride)
    red_count = 0
    x0, x1 = max(0, left), min(width, right)
    y0, y1 = max(0, top), min(height, bottom)
    idx = 0
    for y in range(height):
        flt = raw[idx]
        idx += 1
        row = bytearray(raw[idx : idx + stride])
        idx += stride
        if flt == 1:
            for i in range(bpp, stride):
                row[i] = (row[i] + row[i - bpp]) & 0xFF
        elif flt == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif flt == 3:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                row[i] = (row[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif flt == 4:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                row[i] = (row[i] + pr) & 0xFF
        if y0 <= y < y1:
            for x in range(x0, x1):
                off = x * bpp
                r, g, b = row[off], row[off + 1], row[off + 2]
                if r >= 180 and (r - g) >= 55 and (r - b) >= 55:
                    red_count += 1
        prev = row
    return red_count


def _cold_launch(dev: AdbDevice, cfg: dict[str, Any], settle_s: float = 2.5) -> str:
    app_id = cfg["app_id"]
    launch_activity = cfg.get("launch_activity", ".activity.OnboardingActivity")
    dev.force_stop(app_id)
    time.sleep(0.4)
    dev.start_activity(f"{app_id}/{launch_activity}", wait=True)
    time.sleep(settle_s)
    top, _ = inspect_top_activity(dev, app_id)
    return top


def _write_guest_file(dev: AdbDevice, app_id: str, rel_under_home: str, content: str) -> None:
    full_rel = f"files/debian-fs/home/dev/{rel_under_home}"
    parent_rel = full_rel.rsplit("/", 1)[0]
    b64 = base64.b64encode(content.encode("utf-8")).decode("ascii")
    cmd = f"mkdir -p {shlex.quote(parent_rel)} && echo {b64} | base64 -d > {shlex.quote(full_rel)}"
    proc = dev.run("shell", f"run-as {shlex.quote(app_id)} sh -c {shlex.quote(cmd)}", timeout=15.0)
    if proc.returncode != 0:
        raise AssertionError(f"Failed to seed {full_rel}: {proc.stderr or proc.stdout}")


def _wait_for_ui(dev: AdbDevice, desc: str, predicate, timeout_s: float = 30.0):
    deadline = time.monotonic() + timeout_s
    last_nodes = []
    while time.monotonic() < deadline:
        last_nodes = dev.ui_dump(retries=1, dump_timeout=8.0)
        res = predicate(last_nodes)
        if res:
            return res
        time.sleep(1.2)
    sample = [(n.short_id, n.text, n.content_desc) for n in last_nodes if n.text or n.short_id or n.content_desc][:45]
    raise AssertionError(f"Timed out waiting for {desc}. Visible nodes: {sample}")


def _open_file_from_files_tab(dev: AdbDevice, folder_name: str, file_name: str) -> None:
    if not dev.find_nodes(short_id="btn_launch_files"):
        dev.tap_node(timeout=8.0, short_id="btn_launcher_container")
        dev.wait_for_node(timeout=8.0, short_id="btn_launch_files")
    dev.tap_node(timeout=10.0, short_id="btn_launch_files")
    time.sleep(1.5)

    # Navigate up to /home/dev if needed until folder_name is visible (or find directly)
    for _ in range(4):
        nodes = dev.ui_dump(retries=1, dump_timeout=8.0)
        folder_node = next((n for n in nodes if (n.text or "").strip() == folder_name), None)
        if folder_node:
            dev.tap(*folder_node.center)
            time.sleep(1.2)
            break
        up_node = next(
            (n for n in nodes if n.short_id in ("btn_up", "btn_parent", "btn_files_up") or (n.text or "").strip() == ".."),
            None,
        )
        if up_node:
            dev.tap(*up_node.center)
            time.sleep(1.0)
        else:
            break

    file_node = _wait_for_ui(
        dev,
        f"file '{file_name}' in '{folder_name}'",
        lambda nodes: next((n for n in nodes if (n.text or "").strip() == file_name), None),
        timeout_s=15.0,
    )
    dev.tap(*file_node.center)
    dev.wait_for_node(timeout=12.0, short_id="code_editor")


def _count_active_lsp_processes(dev: AdbDevice, app_id: str) -> list[str]:
    proc = dev.run("shell", f"run-as {shlex.quote(app_id)} ps -ef", timeout=15.0)
    lines = []
    for line in (proc.stdout or "").splitlines():
        if any(tok in line for tok in ("pylsp", "vscode-html-language-server", "typescript-language-server", "clangd")):
            lines.append(line.strip())
    return lines


def _run_language_servers_e2e(dev: AdbDevice, cfg: dict[str, Any]) -> dict[str, Any]:
    app_id = cfg["app_id"]
    crash_patterns = tuple(cfg.get("crash_patterns", []))
    py_repo = "e2e_lsp_py"
    web_repo = "e2e_lsp_web"

    # Clean & seed test files across two separate repos
    dev.run(
        "shell",
        f"run-as {shlex.quote(app_id)} rm -rf files/debian-fs/home/dev/{py_repo} files/debian-fs/home/dev/{web_repo}",
        timeout=15.0,
    )
    _write_guest_file(
        dev,
        app_id,
        f"{py_repo}/helper.py",
        "def scale_value(x: int) -> int:\n    return x * 2\n",
    )
    _write_guest_file(
        dev,
        app_id,
        f"{py_repo}/calc.py",
        "from helper import scale_value\n\n"
        "class Calculator:\n"
        "    def add(self, a, b):\n"
        "        return a + b\n\n"
        "    def multiply(self, a, b):\n"
        "        return scale_value(a * b)\n\n"
        "def compute_total(items):\n"
        "    calc = Calculator()\n"
        "    return sum(items)\n",
    )
    _write_guest_file(
        dev,
        app_id,
        f"{py_repo}/broken.py",
        "def broken(:\n"
        "    return unknown_var\n",
    )
    _write_guest_file(
        dev,
        app_id,
        f"{web_repo}/index.html",
        "<!DOCTYPE html>\n"
        "<html>\n"
        "  <head><title>E2E Page</title></head>\n"
        "  <body>\n"
        "    <header id=\"hero\"><h1>Welcome</h1></header>\n"
        "    <main><section id=\"content\"><p>Body</p></section></main>\n"
        "  </body>\n"
        "</html>\n",
    )

    py_installed_on_demand = False
    html_installed_on_demand = False
    red_underline_pixels = 0

    with LogcatWatcher(dev, app_id=app_id, extra_fatal_patterns=crash_patterns) as log:
        top = _cold_launch(dev, cfg, settle_s=2.5)
        if "MainActivity" not in top or app_id not in top:
            raise SkipTest(f"Device did not reach MainActivity (top={top}); onboarding must succeed first.")

        # 1. Open Python file -> install pylsp on demand if needed -> verify real outline symbols
        _open_file_from_files_tab(dev, py_repo, "calc.py")
        time.sleep(2.5)

        nodes = dev.ui_dump(retries=1, dump_timeout=8.0)
        install_btn = next((n for n in nodes if n.short_id == "omni_bar_action" and "Install" in (n.text or "")), None)
        if install_btn:
            py_installed_on_demand = True
            dev.tap(*install_btn.center)
            _wait_for_ui(
                dev,
                "Python LSP install completion",
                lambda ns: not any(n.short_id == "omni_bar_action" and "Install" in (n.text or "") for n in ns)
                and not any(n.short_id == "omni_bar_input" and "Installing" in (n.text or "") for n in ns),
                timeout_s=180.0,
            )

        # Expand OmniBar and wait for real pylsp symbols (count >= 4)
        dev.tap_node(timeout=10.0, short_id="omni_bar_pill")
        py_symbols = _wait_for_ui(
            dev,
            "Python outline symbols (Calculator, add) with count >= 4",
            lambda ns: (
                {n.text.strip() for n in ns if n.short_id == "list_card_title" and n.text}
                if {"Calculator", "add"}.issubset(
                    {n.text.strip() for n in ns if n.short_id == "list_card_title" and n.text}
                )
                and any(n.short_id == "omni_dropdown_count" and (n.text or "").isdigit() and int(n.text) >= 4 for n in ns)
                else None
            ),
            timeout_s=35.0,
        )

        # Filter by 'compute_total' and tap it to jump-to-symbol & focus code_editor
        dev.input_text("compute_total")
        fn_node = _wait_for_ui(
            dev,
            "filtered 'compute_total' symbol card",
            lambda ns: next(
                (n for n in ns if n.short_id == "list_card_title" and (n.text or "").strip() == "compute_total"),
                None,
            ),
            timeout_s=10.0,
        )
        dev.tap(*fn_node.center)
        time.sleep(0.8)
        assert not dev.find_nodes(short_id="omni_dropdown_sheet"), "Dropdown should collapse after jumping to symbol"

        # 2. Test Sora Editor LSP Autocompletion inside compute_total:
        # Move down to '    calc = Calculator()', go to EOL, Enter, type 'calc', pause, then '.'
        dev.keyevent("KEYCODE_DPAD_DOWN")
        time.sleep(0.15)
        dev.keyevent("KEYCODE_MOVE_END")
        time.sleep(0.15)
        dev.keyevent("KEYCODE_ENTER")
        time.sleep(0.25)
        dev.input_text("calc")
        time.sleep(0.4)
        dev.input_text(".")
        # Allow pylsp Jedi completion to populate Sora's non-focusable EditorAutoCompletion popup
        time.sleep(2.2)
        dev.screenshot(Path("/tmp/e2e_lsp_completion.png"))

        # Navigate down twice in EditorAutoCompletion (add -> multiply) and commit via TAB!
        dev.keyevent("KEYCODE_DPAD_DOWN")
        time.sleep(0.15)
        dev.keyevent("KEYCODE_DPAD_DOWN")
        time.sleep(0.15)
        dev.keyevent("KEYCODE_TAB")
        time.sleep(0.8)

        editor_after_comp = dev.wait_for_node(timeout=10.0, short_id="code_editor")
        assert "calc.multiply" in (editor_after_comp.text or ""), (
            f"Expected LSP autocompletion to commit 'calc.multiply' into Sora editor, got:\n{editor_after_comp.text}"
        )

        # 3. Open broken.py -> verify pylsp/pyflakes publishes SyntaxError & Sora renders red error underline!
        _open_file_from_files_tab(dev, py_repo, "broken.py")
        time.sleep(3.5)

        broken_editor = dev.wait_for_node(timeout=10.0, short_id="code_editor")
        l, t, r, b = broken_editor.bounds
        dev.screenshot(Path("/tmp/e2e_lsp_diagnostics.png"))
        # Line 1 ('def broken(:') occupies the top ~90px of code_editor; verify red error underline (#F87171) pixels!
        red_underline_pixels = _count_red_pixels_in_png_rect(
            "/tmp/e2e_lsp_diagnostics.png", l + 60, t, min(r, l + 500), min(b, t + 110)
        )
        assert red_underline_pixels >= 12, (
            f"Expected red error underline (#F87171) pixels under broken.py syntax error, found only {red_underline_pixels}"
        )

        # 4. Open web file (index.html) -> verify HTML outline & strict single-process switch (pylsp stopped)
        _open_file_from_files_tab(dev, web_repo, "index.html")
        time.sleep(2.5)

        nodes = dev.ui_dump(retries=1, dump_timeout=8.0)
        html_install_btn = next((n for n in nodes if n.short_id == "omni_bar_action" and "Install" in (n.text or "")), None)
        if html_install_btn:
            html_installed_on_demand = True
            dev.tap(*html_install_btn.center)
            _wait_for_ui(
                dev,
                "HTML LSP (nodejs + vscode-langservers-extracted) install completion",
                lambda ns: not any(n.short_id == "omni_bar_action" and "Install" in (n.text or "") for n in ns)
                and not any(n.short_id == "omni_bar_input" and "Installing" in (n.text or "") for n in ns),
                timeout_s=240.0,
            )

        dev.tap_node(timeout=10.0, short_id="omni_bar_pill")
        html_symbols = _wait_for_ui(
            dev,
            "HTML outline symbols (html, head/body)",
            lambda ns: (
                {n.text.strip() for n in ns if n.short_id == "list_card_title" and n.text}
                if any("html" in (n.text or "").lower() for n in ns if n.short_id == "list_card_title")
                and any(n.short_id == "omni_dropdown_count" and (n.text or "").isdigit() and int(n.text) >= 3 for n in ns)
                else None
            ),
            timeout_s=35.0,
        )

        # Verify strictly <= 1 active LSP process (pylsp was shut down when HTML server started)
        active_lsp = _count_active_lsp_processes(dev, app_id)
        pylsp_still_running = [l for l in active_lsp if "pylsp" in l]
        assert not pylsp_still_running, f"Expected pylsp to be stopped after switching to HTML, found: {active_lsp}"

        # Collapse IME + OmniBar dropdown before opening Launcher -> Settings -> Log Viewer
        for _ in range(2):
            if any(n.short_id == "omni_dropdown_list_container" for n in dev.ui_dump(retries=1, dump_timeout=8.0)):
                dev.keyevent("KEYCODE_BACK")
                time.sleep(0.5)
        dev.tap_node(timeout=8.0, short_id="btn_launcher_container")
        dev.tap_node(timeout=10.0, short_id="btn_launch_settings")
        dev.tap_node(timeout=10.0, short_id="btn_settings_logs")
        lsp_log_card = _wait_for_ui(
            dev,
            "Language Server card in Log Viewer",
            lambda ns: next((n for n in ns if "Language Server" in (n.text or "")), None),
            timeout_s=15.0,
        )
        dev.tap(*lsp_log_card.center)
        _wait_for_ui(
            dev,
            "Diagnostics entry for broken.py in Language Server log viewer",
            lambda ns: any("Diagnostics" in (n.text or "") and "broken.py" in (n.text or "") for n in ns),
            timeout_s=15.0,
        )

        fatals = [f for f in log.find_fatal_errors() if "UiAutomation" not in f]
        assert not fatals, f"Fatal logcat errors during LSP E2E: {fatals[:5]}"

    # Cleanup seeded test folders
    dev.run(
        "shell",
        f"run-as {shlex.quote(app_id)} rm -rf files/debian-fs/home/dev/{py_repo} files/debian-fs/home/dev/{web_repo}",
        timeout=15.0,
    )

    return {
        "py_installed_on_demand": py_installed_on_demand,
        "py_symbols": sorted(py_symbols),
        "lsp_completion_committed": "calc.multiply",
        "red_underline_pixels_on_broken_py": red_underline_pixels,
        "html_installed_on_demand": html_installed_on_demand,
        "html_symbols": sorted(html_symbols),
        "active_lsp_processes": active_lsp,
    }


@e2e_test(
    "VS-08-lsp-pixel",
    "Language servers: Python outline, Sora LSP autocompletion, red error underlines, HTML switch & Log Viewer",
    tags=("lsp", "pixel", "arm64"),
)
def test_language_servers_pixel(devices: dict[str, AdbDevice], cfg: dict[str, Any]) -> dict[str, Any]:
    return _run_language_servers_e2e(devices["pixel"], cfg)
