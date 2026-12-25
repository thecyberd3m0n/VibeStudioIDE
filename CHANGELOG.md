# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.4.18]
### Fixed
- **TypeScript Language Server Installation**: Pinned `typescript@6` and `typescript-language-server@6` in `LanguageServerSpec` so on-demand installation provides `lib/tsserver.js` instead of pulling `typescript@7` (which breaks `typescript-language-server` initialization).

## [0.4.17]
### Added
- **Language Server Protocol (LSP) Integration**: Added `LanguageServerManager` and a declarative `LanguageServerSpec` registry (powered by Eclipse LSP4J) supporting Python, TypeScript/JavaScript, HTML, CSS/SCSS, JSON, C/C++, Shell, YAML, Go, Rust, PHP, Java, and Kotlin, bringing LSP-backed code outline symbols, auto-completion, live diagnostics, and on-demand language server installation prompts directly into `EditorFragment` and `TextMateManager`.
- **Unified `ProotProcessManager` Engine**: Introduced `ProotProcessManager` for non-PTY Linux subprocesses and long-lived stdio daemons running inside the Debian proot environment, with shared environment setup, host/guest path and URI translation, non-blocking stream draining, and strict timeout enforcement.
- **Unified Process Log Channels**: Added `ProcessLogChannel` and updated `SessionLogger` / `LogViewerService` / `LogViewerFragment` so interactive PTYs, one-shot proot commands, and LSP daemons share a unified live log stream.
- **LSP, Proot & Git Test Coverage**: Added JVM/Robolectric unit tests (`LanguageServerManagerTest`, `ProotProcessManagerTest`, `SessionLoggerTest`, `EditorOmniBarTest`) and E2E test suites for Git Manager and Language Servers (`test_05_git_manager.py`, `test_06_language_servers.py`).

### Changed
- **Direct Proot Execution for Git & Environment Operations**: Migrated `GitManager` and non-interactive `EnvironmentInstaller` / `TerminalSessionManager` flows onto `ProotProcessManager`, removing PTY scraping overhead and improving reliability.

## [0.4.16]
### Added
- **Contextual OmniBar & Quick Search**: Added a reusable `OmniBarComponent` (`OmniBarUiState`) with interactive dropdown suggestions across File Manager (recursive workspace file/folder search with canonical root boundary validation), Browser (URL/search bar with history & quick links and Google search fallback), Chat Sessions (conversation search & quick jump), and Code Editor (symbol quick jump).
- **Editor Code Outline Registry**: Added `CodeOutlineProvider` and `CodeOutlineRegistry` to let language interpreters and code tools supply structured outline symbols to `EditorFragment`'s contextual navigation bar.
- **Reusable `CardListComponent` & Unit Tests**: Added `CardListComponent` (`CardListUiState`) for unified list cards across screens, along with JVM/Robolectric unit tests for `FilesFragment`, `EditorFragment` OmniBar, `BrowserFragment`, and `ChatSessionsFragment`.

### Changed
- **Redesigned File Manager & Chat Sessions UI**: Refreshed `FilesFragment`, `ChatSessionsFragment`, `BrowserFragment`, and `EditorFragment` layouts to use the unified dark card design (`CardListComponent`) and contextual `OmniBarComponent`.

## [0.4.15]
### Added
- **User Data Backup & Import**: Added export and import of Debian `/home/dev` files and chat history (including attachments) as standard `.tar.gz` archives via Android SAF in Settings (`UserDataBackupManager`, `BackupSettingsFragment`), while excluding `~/.ssh`, API keys, and app settings and guarding against path traversal and symlink escapes.

### Fixed
- **File Sharing to VibeStudio**: Removed duplicate `ACTION_SEND`/`ACTION_SEND_MULTIPLE` intent filters from `MainActivity` so only a single VibeStudio share target appears, switched `MainActivity` to `singleTask` with sanitized forwarded intent flags (preserving `FLAG_GRANT_READ_URI_PERMISSION`) so sharing into a running app opens `FilesFragment` with the destination selector instead of an empty duplicate task, and displayed an error dialog while ignoring share/view intents if the Linux environment is not installed yet.

## [0.4.14]
### Added
- **Persistent Chat History & Sessions List**: Added SQLite-backed chat session persistence (`ChatHistoryStore`, `ChatSessionRecord`) and a new `ChatSessionsFragment` view to browse, create, resume, open in a new tab, and delete past chat sessions, restoring messages, loaded MCP skills, and workspace changesets across restarts.
- **Reusable `StatusBadgeView` Component**: Modularized status pills into a shared `StatusBadgeView` widget used across Chat, Chat Sessions, Models, Onboarding, and Migration screens.
- **Chat History & Sessions Unit Tests**: Added JVM/Robolectric unit tests for `ChatHistoryStore`, `ChatSessionsFragment`, and `NativeHistory`.

### Changed
- **ORMLite Database Layer**: Migrated `DatabaseHelper` and chat history entities to ORMLite (`ormlite-android:6.1`) with singleton database access and ProGuard/R8 keep rules.

### Fixed
- **Native Tool-Call Turn Grouping**: Fixed `NativeHistory` tool-call grouping when non-tool messages appear alongside linked tool calls within the same turn.

## [0.4.13]
### Added
- **Unit Tests in CI & Installer Verification**: Added JVM/Robolectric unit test gating to feature branches and PRs (`ci.yml`, `branch-debug-apk.yml`), along with `EnvironmentInstaller` unit and end-to-end instrumentation tests and an Android Studio `unitTest` run configuration.

### Changed
- **Editor & Terminal Restyle**: Introduced the custom `vibestudio.json` TextMate theme and restyled the code editor, diff/conflict editors, terminal color scheme, and extra-keys bar to match the VibeStudio dark palette.

### Fixed
- **Fail-Fast Play Asset Delivery Errors**: Updated `EnvironmentInstaller` to immediately surface Play Asset Delivery failures, cancellations, and Wi-Fi/confirmation states instead of waiting 15 minutes or falling back to a stale rootfs tag.
- **GitManager & Workspace Simplification**: Simplified `GitManager`, `GitStatusView`, and `FilesFragment` synchronization and state handling.
- **Empty Reply with Native Tool Calls**: Fixed `ChatSession` rejecting valid model responses that contain native tool calls with empty text content.

## [0.4.12]
### Fixed
- **Clean Interactive Shell Prompt**: Restricted `PROMPT_COMMAND` exit-code tracking hook to managed and MCP terminal sessions so interactive user terminals open with a clean shell prompt.

## [0.4.11]
### Added
- **MCP Sleep Tool**: Added dedicated `sleep` tool support to the MCP execution engine for delayed execution workflows.
- **Per-Branch Debug APK Artifacts**: Added `branch-debug-apk` CI workflow to generate automatic per-branch debug test APK artifacts.

### Changed
- **Models & Settings UI Redesign**: Redesigned the Models screen with provider cards and model selection lists, updated Settings UI, unified color palette, and added disconnected status indication in Chat.
- **Early Shell Return in `terminal_wait`**: Updated `terminal_wait` tool to detect shell prompt restoration and return early with exit status or tail logs, eliminating idle wait timeouts.

### Fixed
- **R8 SnakeYAML Crash in Scoped Chat**: Resolved `ExceptionInInitializerError` and `NullPointerException` caused by R8 obfuscation of SnakeYAML classes during scoped chat initialization.
- **Termux `libtalloc` 2.6.0 Dependency Update**: Updated `bootstrap-checksums.properties` URLs and SHA-256 hashes to `libtalloc` 2.6.0 following upstream Termux package repository mirror updates.

## [0.4.9]
### Changed
- **Foreground Service Type (`specialUse`)**: Switched `TerminalService` from `FOREGROUND_SERVICE_DATA_SYNC` to `FOREGROUND_SERVICE_SPECIAL_USE` (with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` declaration and API 34+ `startForeground` guard) to support long-running Debian terminal sessions and dev servers without the Android 15+ 6-hour `dataSync` timeout.
- **Permission & Dependency Hygiene**: Removed unused `WRITE_EXTERNAL_STORAGE` and `READ_EXTERNAL_STORAGE` permissions from `AndroidManifest.xml`, removed the failing public Downloads crash log write in `CrashHandler` and unused `<external-path>` in `file_paths.xml`, and dropped the unused `io.modelcontextprotocol.sdk:mcp` Gradle dependency.

### Fixed
- **Singular Foreground PTY Subsystem & Clean Exit**: Made `TerminalService` singular and lazily triggered once by `TerminalSessionManager.createSession()`, preventing the foreground service and notification from restarting whenever the app is reopened or new terminal sessions are opened, and updated the notification **Exit** action to also close open app tasks and exit cleanly.
- **Unconditional Play Asset Pack Cleanup**: Updated `EnvironmentInstaller.releaseRootfsPack()` to unconditionally call `AssetPackManager.removePack("debian_rootfs")` so stale Play Asset Delivery packs are reliably cleared.

## [0.4.8]
### Changed
- **Release R8 Optimization & Resource Shrinking**: Enabled `minifyEnabled true` and `shrinkResources true` for release builds using `proguard-android-optimize.txt` (with targeted WorkManager/Room keep rules in `app/proguard-rules.pro`), raising DEX obfuscation to ~94% and shrinking the base `classes.dex` to ~2.3 MB.
- **Redesigned `MigrationActivity` UI**: Updated the migration screen to reuse the onboarding `VibeTerminalLogView` and status badge styling.
- **About Screen Origin Label**: Updated the About screen origin label to `Originated in EU/Poland`.

### Fixed
- **Oversized Play Store App Updates (~170 MB)**: Added `EnvironmentInstaller.releaseRootfsPack()` to call `AssetPackManager.removePack("debian_rootfs")` and clear `rootfs-cache` after rootfs extraction (and on launch for existing installs), freeing ~165 MB on disk and keeping subsequent Play Store app updates down to the base module (~3–4 MB).

## [0.4.7]
### Added
- **Redesigned Agentic Chat UI**: Refreshed `ChatFragment` with the dark card layout (`fragment_chat.xml`), grouped tool activity timeline (`ToolActivityGroupView`), collapsible reasoning cards, updated changeset/send/stop/undo controls, and custom vector tool icons.
- **Rootfs Migration Framework (`MigrationActivity`)**: Added ordered, idempotent rootfs migrations (`assets/migrations/NNN-*.sh`) tracked via `rootfs_migration` so existing installs automatically receive Linux subsystem fixes on app upgrade without wiping `/home/dev`.
- **Native Linux `proot` Emulation for PostgreSQL & Daemons**: Compiled patched `libproot.so` (`arm64-v8a` and `x86_64`) with persistent file ownership (`PROOT_OWNER_DB`), real supplementary group emulation (`setgroups`/`getgroups`), and `memfd_create`-backed SysV IPC (`--sysvipc`), alongside `001-postgres-support.sh` (`/usr/sbin/policy-rc.d`) so `sudo apt install postgresql`, `sudo service postgresql start`, and `sudo -u postgres psql` work out of the box with default SSL and peer authentication.
- **Store Listing Feature Graphic**: Added `featureGraphic.png` to Fastlane Android metadata (`en-US`).

### Changed
- **Clean HTTPS Debian Rootfs Builds**: Updated `tools/build-rootfs.sh` and the rootfs CI workflow to use `https://` mirrors for all Debian repositories and strip cached `/var/lib/apt/lists/*` files before packing `.rfs` archives.

### Fixed
- **Expired `bookworm-security` `InRelease` APT Error on Fresh Installs & Upgrades**: Cleared stale `/var/lib/apt/lists/*` in `EnvironmentInstaller` before bootstrap/migrations and added `002-apt-https-sources.sh` to switch Debian APT sources to `https://` and run `sudo apt-get update` once per install/upgrade (failing onboarding cleanly if APT update returns non-zero).
- **Agentic Chat Progress Bar**: Fixed progress indicator visibility and state synchronization in `ChatFragment`.

## [0.4.6]
### Added
- **Reusable UI Design System Components**: Introduced `VibeButton` (primary teal CTA with icon & disabled state) and `VibeCheckBox` (`small` variant) in `com.vibestudio.app.ui`, along with shared brand header (`view_brand_header.xml`), Debian footer (`view_debian_footer.xml`), card surfaces, icon tiles, and crisp vector iconography.
- **Redesigned 3-Step Onboarding Flow**: Rebuilt Onboarding Step 1 (Workspace Setup hero card + Terms of Service acknowledgment gating Install Debian), Step 2 (Installing Debian status pill + `Linux PTY` live timestamped log viewer with copy-to-clipboard and Continue/Retry CTA), and Step 3 (Git Author & Ed25519 SSH Key enrollment cards with monospace previews and Skip/Finish actions).
- **Redesigned Workspace Launcher**: Refreshed `LauncherFragment` (`Your workspace.`) with the new dark canvas (`#0B0C0F`), teal workspace cards (File Manager, Assistant Chat, Browser, Terminal), `SYSTEM` divider, and purple system cards (Settings, About).

### Changed
- **String Resource Externalization**: Externalized all Onboarding and Workspace Launcher user-facing copy into `res/values/strings.xml`, and removed obsolete legacy stepper and `EnvProgressView` layouts.

### Fixed
- **Android 15/16 Background Service Startup Crash (`BackgroundServiceStartNotAllowedException`)**: Converted `McpService` from an eagerly started Android `Service` in `VibeApplication.onCreate()` into a lazy in-process singleton initialized on the first user message in `ChatSession`.

## [0.4.5]
### Fixed
- **Google Play App Bundle Split (`-PwithRootfs`)**: Added `-PwithRootfs` parameter to release workflow `bundleGplayRelease` task so `debian_rootfs` is separated into the `fast-follow` asset pack, reducing base APK initial download size on Play Store to ~15 MB.

## [0.4.4]
### Changed
- **Play Asset Delivery Fast-Follow Optimization**: Converted `debian_rootfs` asset pack delivery mode to `fast-follow`, reducing initial Play Store download size from ~165 MB to ~15 MB.
- **Environment Installer Asset Pack Resolution**: Updated `EnvironmentInstaller` to resolve and wait for `fast-follow` Play Asset Delivery rootfs downloads dynamically with live status reporting.

## [0.4.3]
### Changed
- **Google Play Application ID**: Set `applicationId` to `com.vibestudioide.app` in preparation for Google Play Store testing tracks and release.

## [0.4.3]
### Changed
- **Google Play Automated API Publishing**: Configured GitHub Actions release workflow with `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON` secret for direct automated deployment to Google Play Internal Testing.

## [0.4.2]
### Fixed
- **Debian Linux Subsystem Notification & Foreground Service**: Added `POST_NOTIFICATIONS` runtime permission and API 34+ `ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC` parameters so foreground service notifications remain active and restore cleanly across app re-entry.
- **CI Google Play Deployment Action**: Updated Release workflow to use `r0adkll/upload-google-play@v1` for automated Google Play Store deployment.

### Changed
- **Notification Branding**: Updated notification title and channel to "VibeStudio IDE — Debian Linux Subsystem" for accurate subsystem status reporting.

## [0.4.0]
### Added
- **Git Source Control Revert All**: Added a "Revert All" button in the "CHANGES" section of Source Control to revert all unstaged changes at once.
- **Terminal Extra Keys Panel**: Added an extra-keys panel in the Terminal fragment for soft keyboard navigation.
- **Product Flavors Configuration**: Configured `dev` vs `gplay` product flavors for application ID differentiation.

### Fixed
- **Chat Message Interjection**: Preserved keyboard focus when populating chat views during message interjections.
- **Two-Finger Swipe Animation**: Fixed tab-switching animation glitches and included Launcher in the swipe context.

### Changed
- **About Context**: Updated application about info to organization details.
- **Editor Diff View Sync**: Synchronized the word wrap toggle feature between Editor and Diff views.

## [0.3.6]
### Changed
- **Google Play Application ID**: Set `applicationId` to `com.vibestudioide.app` in preparation for Google Play Store testing tracks and release.

## [0.3.5]
### Fixed
- **Debian `sudo` Elevation for `dev` User**: Preserved `setuid`/`setgid` permission bits during Debian rootfs extraction and terminal session startup, set `4755` on `/usr/bin/sudo` during bootstrap, and added `/etc/apt/apt.conf.d/99vibestudio-sudo` (`DPkg::Post-Invoke`) so `sudo` continues working reliably across `apt`/`dpkg` package upgrades while keeping the default shell running as non-root `dev`.
- **Rootfs & Bootstrap Fetch on macOS / Guest Builds**: Updated `fetch_bootstrap.sh` and `tools/fetch-rootfs.sh` to fix Android Studio builds on macOS and fetch the latest `rootfs-v*` release directly without requiring the `gh` CLI.

### Changed
- **Rootfs Release CI & E2E Coverage**: Published `arm64` and `amd64` Debian rootfs releases atomically from `main`/tags, and added natural `sudo apt install maven` E2E verification (`VS-06-sudo-apt-pixel`).

## [0.3.4]
### Added
- **Multi-Architecture Releases (`x86_64` + `aarch64`)**: GitHub Releases now build, verify, and publish signed `x86_64` APKs (`VibeStudio-0.3.4-x86_64.apk` with bundled `debian-rootfs-amd64.rfs`) alongside `aarch64` APKs for x86_64 emulators, Waydroid, Chromebooks, and Windows Subsystem for Android.

## [0.3.3]
### Added
- **Offline Bundled Debian Rootfs**: Bundled SHA-256-verified Debian rootfs images directly into APK assets (with Play Asset Delivery `:debian_rootfs` asset pack support for AAB builds) and per-architecture (`arm64` / `amd64`) CI image publishing with NodeSource, Adoptium, and Microsoft apt repositories pre-configured.
- **Automatic Termux-to-Debian Migration**: Upgrading in-place from legacy Termux releases (`v0.3.2` and earlier) automatically runs Debian setup, physically moves existing user files from `files/home` into `/home/dev` (`files/debian-fs/home/dev`), and cleans up legacy Termux `files/usr` and symlinks (`h`, `u`, `.bootstrap_ok`).
- **Multi-Device E2E Suite**: Added ADB-driven E2E tests (`tools/e2e/`) covering startup, Debian onboarding, `TerminalService` foreground lifecycle, and in-place Termux-to-Debian migration on ARM64.

### Changed
- **Pure Debian Linux Runtime (`targetSdk 36`)**: Replaced the legacy Termux bootstrap (`bash`/`apt`/`dpkg`), `EnvironmentUpgrader`, migration scripts, and `libtermux-android` submodule/Kotlin library with a pure Debian rootfs running under `proot`, targeting Android SDK 36.
- **Unified Debian Home Directory**: Terminal sessions, File Explorer, Git integration, and MCP path resolution now use `/home/dev` (`files/debian-fs/home/dev`) consistently.
- **Release Packaging**: Release APKs (`aarch64`) bundle the verified `debian-rootfs-arm64.rfs` payload and verify its presence before publishing.

## [0.3.2]
### Added
- Settings → About tab (also linked from Home): app version, architecture, author info and a "Report an issue" link to GitHub Issues.
### Changed
- Launcher header redesigned to match the website logo (Poppins wordmark, larger centered rocket).
- `build.sh` compiles `libtermux.so` with clang (no libc++ runtime dependency) and supports `KEYSTORE=` to choose the signing key.

## [0.3.1]
### Added
- F-Droid preparation: fastlane metadata (en-US), CI workflow that runs `fdroid lint` and `fdroid build`.
### Changed
- Bootstrap and proot are fetched from pinned `vibestudio-packages` releases and verified with SHA-256.
- `libtermux.so` is built from source (arm64 only); prebuilt binaries and `debug.keystore` removed from git.
- Apt repository is GPG-signed and used with `signed-by`.
- Added GPL-3.0 `LICENSE` and a draft `THIRD_PARTY_LICENSES.md`.

## [0.3.0]

### Added
- **Android Automator Integration**: Native Android app control through the optional VibeStudioAutomator companion (AIDL toolkit): launch, tap, type, UI tree dump, screenshots, logcat, force-stop, and APK install streamed via `ParcelFileDescriptor`/PackageInstaller. `android_launch_app` opens a floating window by default (`standard_window` flag and `quarter` param available).
- **Self-Hosted Dev Build**: `VibeStudioDev` variant (`APP_ID=com.vibestudio.dev ./build.sh`) so VibeStudio can be built and tested from inside VibeStudio, with distinct APK output filenames for standard and dev builds. Documented the Android Tooling Workflow in `AGENTS.md` and `docs/DEVELOPMENT_TERMUX.md`.
- **Image Attachments in Chat**: Images can be attached to chat messages; screenshots from browser and Automator tools are delivered to the model as image attachments and shown in chat as a thumbnail chip (tap to open) via a dedicated `TOOL_IMAGE` message.
- **Tab Strip Overflow**: Taskbar overflow button with upward popup, hidden-tab count indicator, tabs shown at >=50% fit, and tab titles truncated to 15 characters.
- **Single-Instance Tabs**: Files and Settings tabs are now single-instance.

### Changed
- **Terminal Tool**: Improved terminal tool; snapshots trim trailing empty lines; `terminal_wait` has a hard 30s cap and reports timeout, pattern match, or session end; agents are told to use `$TMPDIR` for temporary files.
- **Tool Error Handling**: Failed tool results are marked in history and an error rule was added to the agent loop prompt.
- **AI Request Resilience**: Timed-out AI requests are retried up to 3 times, then the context is compressed and the conversation continues.
- **Browser Screenshots**: Compressed to JPEG (~64KB) and returned as `image_base64`.
- **Taskbar**: Refactored the taskbar into a reusable UX component.
- **Prompts & Docs**: Prompt optimization, `android_tool.md` is dump-first with screenshots used sparingly, browser prompt documents the 403 user-agent workaround, and agent learnings doc added.

### Fixed
- **Browser Navigation**: Navigate via `loadUrl` on the main handler so the UI no longer blocks on the CDP socket.
- **Build Script**: `build.sh` no longer wipes existing APKs in `bin/`.


## [0.2.0]

### Added
- **Chat Input Character Limit & Counter**: Introduced single message character limit (`10,000` chars benchmark matching VS Code) and a real-time character counter label below the input area with status color indicators.

### Changed
- **Git Sync Improvements**: Increased default Git async operation timeout from 10s to 60s in `GitManager` and added visual state indicators (`"Syncing..."` / disabled button) in `GitStatusView`.

### Removed
- **`planned_delay_ms` Cleanup**: Removed `planned_delay_ms` parameter across tools, providers, MCP servers, and prompt specifications.

## [0.1.6]

### Added
- **Custom Agents Support**: The chat can now discover and use custom agents (`AgentScanner`, `AgentToolPolicy`) with per-agent tool restrictions.
- **Instructions Loader**: Workspace instruction files are now loaded and applied to chat sessions (`InstructionsLoader`).
- **Markdown Frontmatter Parsing**: Skills and agents share a new `FrontmatterParser` for their markdown definitions.

### Changed
- **Skill Scanner**: Reworked `SkillScanner` on top of the shared frontmatter parser.
- **MCP Client**: `McpClientManager` extended to support agent-scoped tool access.

## [0.1.5]

### Changed
- **Permanent Release Signing Key**: Releases are now built by GitHub Actions and signed with a dedicated, permanent release keystore (certificate SHA-256 `48:47:89:0A:30:B0:EC:FA:1C:AE:94:1C:FD:10:2D:EC:DB:5B:7D:00:63:50:79:D6:C4:DC:51:F7:BD:CC:8F:B2`). Earlier releases were signed with a throwaway debug key, so upgrading from 0.1.4 or older requires uninstalling the old build once. All future releases will update in place.
- **CI Pipeline**: Added GitHub Actions workflows — debug build on every push/PR to `main`, and a tag-triggered (`v*`) release workflow that publishes a signed APK with SHA-256 checksum and changelog notes.

### Fixed
- **Gradle Release Build**: Fixed `assembleRelease` failing on a missing `consumer-rules.pro` in the bundled `terminal-view` module and on the `ExpiredTargetSdkVersion` lint error (`targetSdk 28` is intentional).

## [0.1.4]

### Fixed
- **Editor Text Coloring & Multidex Packaging**: Packaging all generated `classes*.dex` files into APK to prevent missing classes (TextMate syntax highlighting) and fixed editor text coloring in standalone builds.

## [0.1.3]

### Added
- **Git Commit History View**: Added commit history list and details view with avatar support for inspecting past commits and changed files.
- **Git Stage All / Unstage All & Stash**: Added quick actions to stage or unstage all changes, as well as stash and unstash working directory changes.
- **Log Viewer Text Selection**: Enhanced `LogViewerFragment` with custom selection controller and touch listener for selecting and copying log lines.

### Fixed
- **Git Checkout Strategy**: Improved branch checkout and checkout error handling in `GitManager`.

## [0.1.2]

### Added
- **Interactive Conflict Editor**: Added `ConflictEditorFragment` and `ConflictParser` for visual three-way merge conflict resolution directly in the editor.
- **Dedicated Diff Editor Fragment**: Extracted diff view logic into `DiffEditorFragment` with hunk accept/revert controls and overlay rendering.
- **Session Logging Infrastructure**: Added `SessionLogger` and `LogViewerService` for streaming, filtering, and capturing terminal process I/O and app logs.

### Fixed
- **Terminal Execution & Output Parsing**: Added terminal I/O taps and improved marker extraction (`extractBetweenMarkers`) in `TerminalSessionManager` to safely parse stdout without prompt echoes or leaks.
- **Git State & Onboarding Reliability**: Streamlined Git operations, ahead/behind status detection, and error handling during initial onboarding and branch switches.
- **Editor & UI Layout Improvements**: Refactored `EditorFragment` into `BaseEditorFragment`, improved file list layout in `FilesFragment`, and adjusted onboarding setup flows.

## [0.1.1]

### Added
- **Git & Version Control Onboarding**: Integrated a Version Control setup step into `OnboardingActivity` (Step 4) allowing developers to configure Git author name/email and generate or copy SSH public keys.
- **Git Settings Sub-Tab**: Added a dedicated Git configuration sub-tab inside `SettingsFragment` (`GitSettingsFragment`) for post-onboarding Git identity and SSH key management.
- **Editor Word Wrap**: Added toggleable word wrapping support for file viewing and editing in `EditorFragment`.

### Fixed
- **Stateless Git Execution**: Refactored `GitManager` to operate statelessly and clear stale repository status when navigating away or switching directory contexts.
- **MCP Session ID Resolution**: Fixed session ID tracking for browser tabs and MCP tools in `ToolSessionManager` and `BrowserMcpServer`.
- **Notification Priority & Icons**: Restored proper notification icons and set default channel importance and priority for background terminal services.
- **Code Hygiene Guidelines**: Added the Anti-Slop Rule to `AGENTS.md` enforcing net code deletion preference for bugfixes.

## [0.1.0]

### Added
- **Terminal Foreground Service & WakeLock**: Bound active terminal sessions to `TerminalService` foreground service holding a `PARTIAL_WAKE_LOCK` to prevent background process/server suspension when switching apps. Added an **Exit** notification action to terminate active sessions and stop the service.
- **Built-in Git Manager & Status Panel**: Complete Git integration (`GitManager`, `GitStatusView`) in `FilesFragment` featuring real-time status inspection, branch dropdown selector, branch switching/creation, staging/unstaging, stashing, commits, and line addition/deletion counters (+N/-N). Includes a smooth swipe gesture panel with responsive 150ms snap animations.
- **In-Editor Diff Overlay & Hunk Operations**: Interactive diff viewer in `EditorFragment` with declarable hunk options, line-by-line highlight rendering, and Accept/Revert controls for individual hunks or entire files. Added TextMate diff grammar syntax highlighting.
- **Workspace Scoping & Safety Changeset Tracker**: Introduced `WorkspaceBoundaryGuard` for workspace scoping and `WorkspaceChangesetTracker` for real-time tracking of file creations, modifications, and deletions with one-click Keep/Undo rollback bar in the chat UI.
- **Chrome DevTools Protocol (CDP) & Browser Engine**: Implemented `CdpLocalClient` for persistent WebSocket CDP connections, supporting native DOM file upload inputs and interactive browser control.
- **Workspace Skills Scanner & Actions**: Added `SkillScanner` to discover workspace skills dynamically and added "Open Scoped Chat" file action.
- **Log Viewer & Filtering**: Enhanced `LogViewerFragment` with real-time log streaming, log level filtering, search, and export capabilities.

### Fixed
- **Git Execution & Parser Sanitization**: Resolved compound shell subcommand syntax errors in `GitManager` and sanitized terminal stdout line echoes to prevent parser corruption.
- **Diff Hunk Recursion**: Fixed a recursive overlay update loop (`StackOverflowError`) during post-revert hunk updates by decoupling diff revert listeners.
- **Chat UI Theme Tinting**: Fixed changeset bar button background tinting issues by utilizing clickable `TextView` elements.

## [0.0.4]

### Added
- **Command Execution Differentiation**: Split terminal command execution into `execute_command` (synchronous, instant return) and `execute_command_async` (asynchronous background execution for long-running processes or dev servers).
- **Tool Prioritization Tier Hierarchy**: Categorized tools into Tier 1 (lightweight tools: `file`, `editor`) and Tier 2 (heavyweight tools: `terminal`, `browser`) to optimize tool selection and context window usage.
- **Lazy & Batch Skill Schema Loading**: Added dynamic skill catalog sorting (`is_loaded` state) and batch skill schema loading via `get_skill_schema` meta-tool.
- **Shared Path Resolver**: Introduced `PathResolver` utility for consistent path resolution (`~`, relative to workspace home, absolute) across all file and editor tools.
- **Robolectric Unit Tests**: Added `TestMCPServerTest` to test custom MCP server registration, tool execution, and LLM provider integration.
- **Architectural Guidelines**: Created `AGENTS.md` documenting plugin architecture, self-containment, and zero-delay execution rules.

### Changed
- **System Instructions & Tool Prompts**: Updated system instructions (`system_instruction.md`) and skill guidelines (`terminal_tool.md`) to reflect priority tiers, zero-delay rules, and `execute_command` vs `execute_command_async` execution modes.

### Fixed / Refactored
- **MCP Plugin Architecture**: Fully decoupled MCP servers (`TerminalMcpServer`, `BrowserMcpServer`, `FileMcpServer`, `EditorMcpServer`) from core chat engine components (`ChatSession`, `ToolExecutionManager`, `ToolMessageFactory`).
- **Clean Chat UI & Output Suppression**: Suppressed raw bloated MCP tool execution outputs and redundant UI notifications across all tool views (`TerminalToolMessage`, `BrowserToolMessage`, `CustomStatusToolMessage`) to keep the chat interface clean.
- **Custom Status View Rendering**: Blocked arbitrary plain text and cleaned up `CustomStatusToolMessage` rendering for meta-tools and skill loading states.
