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
Verified against Maven Central POMs:

| Library | License |
|---|---|
| io.modelcontextprotocol.sdk:mcp 2.0.0 | MIT |
| io.github.rosemoe:editor, language-textmate 0.24.6 | LGPL-2.1 (dynamic use as a library; compatible with GPL-3.0 via LGPL-2.1 section 3) |
| io.noties.markwon:* 4.6.2 | Apache-2.0 |
| org.yaml:snakeyaml 1.33 | Apache-2.0 |
| com.j256.ormlite:ormlite-android, ormlite-core 6.1 | ISC |
| com.google.code.gson:gson 2.11.0 | Apache-2.0 |

Other transitive dependencies (androidx.*, kotlin, kotlinx, okhttp/okio, gson, jackson, reactor, commonmark, joni/jcodings, slf4j): Apache-2.0 / MIT / BSD, GPL-3.0 compatible (not individually re-verified).
The JitPack repository is declared in build.gradle but no dependency is currently resolved from it (candidate for removal).

## Runtime bootstrap (downloaded, not in the APK sources)
Packages from the vibestudio-packages fork of termux-packages; individual package licenses (GPL, etc.) apply, sources available in the fork.
