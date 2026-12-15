# VibeStudio IDE - Agent Instructions (AGENTS.md)


## Project Map & Docs

- `README.md` - project overview for humans.
- `CODE_QUALITY.md` - code quality guidelines and natural language naming rules.
- `docs/DEVELOPMENT_TERMUX.md` - build/test/run via Termux (`./build.sh`, `./test.sh`, `./test-shizuku.sh`).
- `docs/PROOT_FOR_SDK_29.md` - why targetSdk is 36 (Play) and the proot + Debian runtime design (read before touching targetSdk or the Linux runtime).
- `CHANGELOG.md` - release notes (release procedure: `.github/skills/vibestudio-upgrade/SKILL.md`).
- `app/src/main/assets/ai/*.md` - runtime prompts bundled into the app (NOT agent docs; do not move).

---

This document outlines the strict architectural principles, code rules, and design patterns established for VibeStudio IDE. All future sessions, developers, and AI agents MUST adhere to these guidelines to ensure clean plugin isolation, decoupling, concurrency safety, and maintainability.

---

## 🧹 The Anti-Slop Rule (Bugfixes & Code Hygiene)

1. **Bugfixes Must Prefer Code Net Removal**: When fixing bugs or refactoring existing logic, agents must strive to remove obsolete abstractions, caches, indirection layers, and redundant checks rather than stacking new conditionals or workaround flags on top ("code slop").
2. **Justification & Developer Permission for Net Additions during Bugfixes**:
   - For **New Features**: Code net additions are fully expected and justified.
   - For **Bugfixes**: The fix should ideally result in a net deletion of code (`deletions > additions`).
   - If a bugfix **must add more code than it removes** (`additions >= deletions`), the agent **MUST STOP and ask developer permission with a clear justification** before committing, compiling, or applying changes.
3. **Simplicity Over Workarounds**: Always choose architectural simplification and statelessness over state management hacks when resolving synchronization or stale data bugs.

---

## ⚡ Pragmatic Engineering & Locality of Behavior

> **Core Philosophy:** Dogmatic "Clean Code" rules (such as "keep methods under 20 lines", "keep classes tiny", or "never duplicate code / DRY at all costs") lead to architectural fragmentation—splitting single operations into dozens of tiny classes, interfaces, and factories. Real elegance is **Locality of Behavior**: being able to read, debug, and understand what the system does without leaving the screen.

1. **The Funnel Pattern Beats Micro-Classes**: A great class or module has narrow, clean entry points and ONE deep, cohesive execution engine. If that engine needs 500 lines to execute a complex domain pipeline, keep those 500 lines together in one place behind a clean boundary instead of spraying them across shallow classes.
2. **Clean Outline Over Method Fragmentation**: A class's public outline must declare **WHAT** it does (domain concepts), not **HOW** it does it (internal string splitting or regex details). Exposing private helpers as public or creating shallow helper classes litters the outline. Keep internal parsing and formatting methods `private` (or `private static`).
3. **Respect the Timeline & Locality of Behavior (Temporal Locality)**: Code that executes together in time ($T_0 \rightarrow T_1 \rightarrow T_2$) must live together in space. Stepping through code (`F10`) in a debugger should move smoothly down the screen like reading a book, without snapping your viewport across files or up and down like a pinball machine.
4. **Stop Turning Verbs Into Classes**: If a class holds no state and only exists to wrap a single function (e.g. `GitTerminalParser` or `ToolCallParser`), it is not an object—it is a function wearing a class trench coat. Delete micro-parser classes and funnel execution into the domain manager.
5. **Optimize for Deleteability, Not Reusability**: Write code that is easy to remove. When a feature is deprecated, you should be able to delete one method or file without causing a domino collapse across 12 packages and 40 mock tests. Prefer pragmatic local duplication over tight coupling to shared, overly abstract helpers.
6. **Funnel Single-Use Helper Methods**: Functions or private helper methods that are invoked in only one place MUST be funneled directly into their caller implementation. Creating a single-use wrapper method adds useless indirection, clutters the class outline, and forces developers to jump around the file to read a single workflow. Keep the code inline where it runs unless it is reused in multiple call sites.

---

## 🏛️ Key Architectural Principles

### 1. Clean Plugin Architecture & Decentralization
- **Base as Loader/Framework**: Core application classes (`ChatSession`, `ToolExecutionManager`, `TabManager`, `MainActivity`) act strictly as a plugin framework/loader.
- **No Skill Hardcoding in Base**: Core engine components MUST NEVER contain skill names (`terminal`, `browser`, `file`, `editor`), specific tool names (`execute_command`, `browser_navigate`, `editor_open`), or skill-specific formatting logic.
- **Server Self-Containment**: Each MCP server (`TerminalMcpServer`, `BrowserMcpServer`, `FileMcpServer`, `EditorMcpServer`) is fully self-contained. Pre-execution state preparation (`prepareToolCall`), tool call display formatting, post-processing, and view creation are delegated directly to the respective server implementation.

---

## 🔒 Layer Separation & Upward Dependency Protection

- **Lower-Level Classes Are Tool-Agnostic**: Lower-level infrastructure classes (e.g. `TerminalSessionManager`, `CdpLocalClient`, `PathResolver`) MUST NEVER depend on, import, or invoke higher-level domain managers (`GitManager`, `ChatSession`).
  - *Example Violation*: `TerminalSessionManager` calling `GitManager.cleanTerminalOutput` is an upward dependency bug. If the system was used for SVN or custom terminal tools, this would break.
  - *Correct Pattern*: `TerminalSessionManager` returns raw captured output. `GitManager` (the higher-level domain manager) calls `TerminalSessionManager.runCommandOnSessionSync(...)` and applies its own `cleanTerminalOutput` or `cleanRawFileOutput`.

---

## 🌐 Domain-Driven APIs Over Raw Shell Commands in UI

- **UI Classes Consume Domain APIs**: UI components (`GitStatusView`, fragments, dialogs) MUST NEVER construct or execute raw shell strings (`"branch -a --format=..."`, `"commit -m '...'"`).
- **Domain Managers Hold Command Details**: Domain managers (`GitManager`) must expose clean, high-level, domain-driven methods (`fetchBranches`, `checkoutBranch`, `stageFile`, `unstageFile`, `commit`, `revertFile`) that encapsulate shell formatting and POSIX quote escaping (`quotePath`) internally.

---

## 🚦 Concurrency, Deadlocks & Non-Blocking Process Execution

### 1. Lock Inversion & Monitor Deadlock Prevention
- **Avoid Nested Object Monitors**: NEVER hold a lock on one monitor (`session`) while calling a `synchronized` method on another monitor (`this` / manager) when the manager also acquires locks on `session`.
- **Dedicated Private Lock Objects**: Serialize execution loops using a dedicated private lock (`private final Object mCommandLock = new Object();`).
- **Non-Synchronized State Reads**: Read-only state/transcript inspectors (`getSessionOutput`) must remain non-synchronized on `this` so background execution threads and UI refresh threads never enter opposing lock acquisition sequences.

### 2. Asynchronous Stream Draining & Process Deadlines
- **No Blocking Output Reads on Calling Thread**: NEVER perform a blocking `reader.read()` loop on a child process's stdout/stderr on the calling thread while holding a manager monitor or relying on a trailing `process.waitFor(timeoutMs)`. Stalled network operations or unprompted credentials keep stdout open indefinitely, causing `reader.read()` to block forever.
- **Background Drain Thread**: Drain process output asynchronously on a dedicated background reader thread while enforcing deadlines on the main thread via `process.waitFor(effectiveTimeout, TimeUnit.MILLISECONDS)`.
- **Forceful Termination on Timeout**: If a process exceeds its deadline, forcefully kill it (`process.destroyForcibly()`), interrupt the reader thread, log the timeout warning, and return `null`.

---

## 🗂️ Self-Contained Enum Types & Declarative Tab Dispatch

- **Declarative Tab Types**: Enum types representing tab concepts (`TabType`) must hold their own default titles, icons, AND Fragment class bindings (`Class<? extends Fragment>`).
  - *Example*: `BROWSER("Browser", "🌐", BrowserFragment.class)`
- **Standardized Reflection Instantiation**: `TabType.createDefaultFragment()` instantiates fragments uniformly via `fragmentClass.getDeclaredConstructor().newInstance()`.
- **Caller Simplicity**: Callers simply invoke `mTabManager.openTab(TabType.BROWSER)` or `mTabManager.openTab(TabType.FILES)` without specifying raw emojis, default titles, or fragment factories.

---

## 📄 Byte-Level Protocol Integrity & Exact Content Preservation

- **Terminal Output Cleaning vs Raw File Retrieval**: Distinguish between **terminal status cleaning** (`cleanTerminalOutput`, trimming prompt padding/whitespace) and **raw file content retrieval** (`cleanRawFileOutput`, e.g. `git show HEAD:<path>`).
- **Preserve Trailing Newlines**: Raw file content retrieval MUST preserve exact original file bytes including trailing newlines (`\n`) and whitespace, ensuring "Revert All" and diff operations restore 100% byte-for-byte identical files.
- **Complete HTTP & WebSocket Length Parsing**: Network socket readers (`CdpLocalClient`) MUST parse `Content-Length` headers for HTTP responses (>8KB) and decode 64-bit extended payload lengths (`payloadLen == 127`) for WebSocket frames (>65,535 bytes) to prevent JSON truncation and stream misalignment.

---

## 📂 Consistent Path Resolution & Workspace Boundary Enforcement

- **Shared PathResolver Utility**: All file path parameters across MCP servers MUST be resolved through `PathResolver.resolveFile(pathArg, context)`.
- **Scoped Workspace Resolution**: Relative paths and omitted/dot directory paths (`"."` in `file_list_directory`) MUST be populated with `workspacePath` before boundary checking and execution, ensuring commands resolve within the active project workspace rather than falling back to `$HOME`.
- **Non-Bypassable Boundary Guard**: `WorkspaceBoundaryGuard.getToolTargetPaths` must always return non-empty target paths for file operations so boundary validation (`isWithinWorkspace`) is strictly enforced.

---

## 📐 Verification & Build Standards

- **Clean Builds**: Always verify code changes by executing `./build.sh` and ensuring `bin/VibeStudio.apk` compiles cleanly without errors.

---

## 🧪 Self-Hosted Testing (VibeStudio inside VibeStudio)

To build and test VibeStudio from inside another VibeStudio instance, build a dev variant with a different package id so both install side by side. No source patching is needed:

```
APP_ID=com.vibestudio.dev ./build.sh        # build
./gradlew assembleDebug -PappId=com.vibestudio.dev   # Gradle build
```

- Default (no `APP_ID`/`appId`) is unchanged: `com.vibestudio.app`. CI is unaffected.
- `APP_ID` must have the **same length** as `com.vibestudio.app` .
- Java packages/`namespace` stay `com.vibestudio.app`; `build.sh` uses `--rename-manifest-package` + `--custom-package`. FileProvider authority is `${applicationId}.fileprovider`.
- Runtime paths derive from `getPackageName()` (Java) / `$APP_PKG` (bootstrap script); never hardcode the package id.
- `build_test_apk.sh` and `test-shizuku.sh` also honor `APP_ID`.
- Verify: `aapt dump badging bin/VibeStudio.apk | head -1`.
- Logs: `/tmp` is not writable inside the IDE; write to `$HOME`. `build.sh` sets `ANDROID_DATA`/`ANDROID_ROOT` so the legacy `aapt` fallback works when `aapt2` is broken.

---

## 🤖 Android Tooling Workflow (Automator)

Full details: `docs/DEVELOPMENT_TERMUX.md` section "Android Tooling Workflow". Summary:

1. `android_status` first; check the allowlist and driver mode.
2. Build the dev variant: `APP_ID=com.vibestudio.dev ./build.sh`. Never test against `com.vibestudio.app` (the IDE you run in).
3. Install with `android_install_apk` (PackageInstaller via Automator, no Shizuku required), then `android_launch_app com.vibestudio.dev` (floating window by default) so the chat stays visible; test from there. After any UI change, do this yourself without asking the user (plain `./build.sh` is the release id and would target your own instance).
4. Test: prefer `android_dump_ui_tree` + `android_tap_node`; take `android_screenshot` only when the tree lacks info. Ids are valid per dump only.
5. Diagnose: `android_logcat` for the tested app's logs; `android_force_stop` to close it before a clean relaunch.
6. Fix the code, rebuild, reinstall, force-stop, relaunch and re-verify. Repeat until the behavior is correct.
7. Do not loop re-reading the same files or stale terminal buffers; if the result is unchanged, change approach.

---

## 📦 Debian Rootfs & Android Bootstrap Maintenance Rules

1. **Never ship cached APT package lists inside `.rfs` archives**: `bookworm-security` `InRelease` expires ~7 days after signing. `tools/build-rootfs.sh` MUST run `apt-get clean` and clear `/var/lib/apt/lists/*` (preserving `/var/lib/apt/lists/partial`) before packing `.rfs`. CI verification runs `apt-get update` only inside its temporary `v/` dir.
2. **Use HTTPS for all Debian and third-party APT repositories**: `ca-certificates` must be installed before configuring sources, and all URLs in `/etc/apt/sources.list` and `/etc/apt/sources.list.d/*.list` must use `https://`.
3. **Do not hardcode default `SNAPSHOT` timestamps**: Empty `SNAPSHOT` must pull from live mirrors. Never disable `Acquire::Check-Valid-Until` globally in `/etc/apt/apt.conf.d/`.
4. **Android Runtime / Migration Pre-Flight Cleanup**: Clear stale `<rootfs>/var/lib/apt/lists/` entries (excluding `partial` and `lock`) after rootfs extraction and before running migrations.
