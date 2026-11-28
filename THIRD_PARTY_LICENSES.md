# Third-party components (DRAFT - licenses to be verified before F-Droid submission)

Licenses below are from memory/upstream headers, NOT yet verified automatically.

## Assets (app/src/main/assets)
| Component | Source | License (expected) |
|---|---|---|
| fonts/jetbrains_mono.ttf | JetBrains Mono | SIL OFL 1.1 (verify) |
| textmate/c grammar | jeff-hykin/better-c-syntax | MIT (verify) |
| textmate/java grammar | redhat-developer/vscode-java | MIT (verify) |
| textmate/python grammar | MagicStack/MagicPython | MIT (verify) |
| textmate/php grammar | KapitanOczywisty/language-php | verify |
| textmate/sql grammar | microsoft/vscode-mssql | MIT (verify) |
| other textmate grammars (cpp, csharp, css, dart, diff, go, html, javascript, json, markdown, ruby, rust, scss, shell, swift, tsx, typescript, xml, yaml, kotlin) | origin not recorded (mostly VS Code / TextMate bundles) | verify each |
| textmate/themes/darcula.json | origin unknown | verify |
| git-icon.svg, refresh_icon.svg, undo.svg | origin unknown | verify |

## Libraries (Maven, see pom.xml / app/build.gradle)
androidx.*, kotlin, kotlinx, okhttp/okio, gson, jackson, snakeyaml, reactor, MCP SDK, rosemoe editor, markwon, commonmark, joni/jcodings, slf4j - expected Apache-2.0 / MIT / BSD (all GPL-3.0 compatible). Verify with a license report plugin.

## Runtime bootstrap (downloaded, not in the APK sources)
Packages from the vibestudio-packages fork of termux-packages; individual package licenses (GPL, etc.) apply, sources available in the fork.
