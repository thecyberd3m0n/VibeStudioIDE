package com.vibestudio.app.lsp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Declarative specification and built-in registry of supported Language Server Protocol (LSP)
 * servers running inside the Debian proot environment.
 */
public final class LanguageServerSpec {

    @NonNull public final String id;
    @NonNull public final String displayName;
    @NonNull public final String binaryName;
    @NonNull public final String[] command;
    @NonNull public final Map<String, String> extensionToLanguageId;
    @NonNull public final Map<String, String> exactFileNameToLanguageId;
    @NonNull public final String[] projectMarkers;
    @Nullable public final String installCommand;
    @Nullable public final String initializationOptionsJson;

    public LanguageServerSpec(@NonNull String id,
                              @NonNull String displayName,
                              @NonNull String binaryName,
                              @NonNull String[] command,
                              @NonNull Map<String, String> extensionToLanguageId,
                              @NonNull Map<String, String> exactFileNameToLanguageId,
                              @NonNull String[] projectMarkers,
                              @Nullable String installCommand,
                              @Nullable String initializationOptionsJson) {
        this.id = id;
        this.displayName = displayName;
        this.binaryName = binaryName;
        this.command = command.clone();
        this.extensionToLanguageId = Collections.unmodifiableMap(new HashMap<>(extensionToLanguageId));
        this.exactFileNameToLanguageId = Collections.unmodifiableMap(new HashMap<>(exactFileNameToLanguageId));
        this.projectMarkers = projectMarkers.clone();
        this.installCommand = installCommand;
        this.initializationOptionsJson = initializationOptionsJson;
    }

    /** Returns the LSP {@code languageId} for {@code filePath}, or {@code null} if unsupported. */
    @Nullable
    public String languageIdForFile(@Nullable String filePath) {
        if (filePath == null || filePath.isEmpty()) return null;
        String fileName = new File(filePath).getName().toLowerCase(Locale.ROOT);
        String exact = exactFileNameToLanguageId.get(fileName);
        if (exact != null) return exact;
        int dot = fileName.lastIndexOf('.');
        if (dot > 0 && dot < fileName.length() - 1) {
            return extensionToLanguageId.get(fileName.substring(dot + 1));
        }
        return null;
    }

    // --- Built-In Declarative Registry ---

    private static final List<LanguageServerSpec> ALL = Collections.unmodifiableList(Arrays.asList(

            new LanguageServerSpec(
                    "python",
                    "Python (pylsp)",
                    "pylsp",
                    new String[]{"pylsp"},
                    mapOf("py", "python", "pyw", "python", "pyi", "python"),
                    Collections.emptyMap(),
                    new String[]{"pyproject.toml", "setup.py", "setup.cfg", "requirements.txt"},
                    "sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y python3-pylsp python3-pyflakes",
                    null),

            new LanguageServerSpec(
                    "typescript",
                    "TypeScript / JavaScript",
                    "typescript-language-server",
                    new String[]{"typescript-language-server", "--stdio"},
                    mapOf("ts", "typescript", "mts", "typescript", "cts", "typescript",
                            "tsx", "typescriptreact",
                            "js", "javascript", "mjs", "javascript", "cjs", "javascript",
                            "jsx", "javascriptreact"),
                    Collections.emptyMap(),
                    new String[]{"tsconfig.json", "jsconfig.json", "package.json"},
                    "(command -v node >/dev/null 2>&1 || (sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs)) && sudo npm install -g typescript typescript-language-server",
                    "{\"maxTsServerMemory\":512,\"preferences\":{\"includePackageJsonAutoImports\":\"off\"}}"),

            new LanguageServerSpec(
                    "html",
                    "HTML",
                    "vscode-html-language-server",
                    new String[]{"vscode-html-language-server", "--stdio"},
                    mapOf("html", "html", "htm", "html"),
                    Collections.emptyMap(),
                    new String[0],
                    "(command -v node >/dev/null 2>&1 || (sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs)) && sudo npm install -g vscode-langservers-extracted",
                    "{\"provideFormatter\":false,\"embeddedLanguages\":{\"css\":true,\"javascript\":true}}"),

            new LanguageServerSpec(
                    "css",
                    "CSS / SCSS",
                    "vscode-css-language-server",
                    new String[]{"vscode-css-language-server", "--stdio"},
                    mapOf("css", "css", "scss", "scss", "less", "less"),
                    Collections.emptyMap(),
                    new String[0],
                    "(command -v node >/dev/null 2>&1 || (sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs)) && sudo npm install -g vscode-langservers-extracted",
                    "{\"provideFormatter\":false}"),

            new LanguageServerSpec(
                    "json",
                    "JSON",
                    "vscode-json-language-server",
                    new String[]{"vscode-json-language-server", "--stdio"},
                    mapOf("json", "json", "jsonc", "jsonc"),
                    mapOf(".eslintrc", "json", ".prettierrc", "json", ".babelrc", "json"),
                    new String[0],
                    "(command -v node >/dev/null 2>&1 || (sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs)) && sudo npm install -g vscode-langservers-extracted",
                    "{\"provideFormatter\":false}"),

            // On-demand language servers (installed when user accepts proposal)
            new LanguageServerSpec(
                    "c-cpp",
                    "C / C++ (clangd)",
                    "clangd",
                    new String[]{"clangd", "--background-index=false", "--limit-results=100"},
                    mapOf("c", "c", "h", "c",
                            "cpp", "cpp", "cc", "cpp", "cxx", "cpp", "hpp", "cpp", "hh", "cpp", "hxx", "cpp"),
                    Collections.emptyMap(),
                    new String[]{"compile_commands.json", "CMakeLists.txt", "Makefile"},
                    "sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y clangd",
                    null),

            new LanguageServerSpec(
                    "bash",
                    "Shell (bash-language-server)",
                    "bash-language-server",
                    new String[]{"bash-language-server", "start"},
                    mapOf("sh", "shellscript", "bash", "shellscript", "zsh", "shellscript"),
                    mapOf(".bashrc", "shellscript", ".zshrc", "shellscript", ".profile", "shellscript"),
                    new String[0],
                    "(command -v node >/dev/null 2>&1 || (sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs)) && sudo npm install -g bash-language-server",
                    null),

            new LanguageServerSpec(
                    "yaml",
                    "YAML",
                    "yaml-language-server",
                    new String[]{"yaml-language-server", "--stdio"},
                    mapOf("yaml", "yaml", "yml", "yaml"),
                    Collections.emptyMap(),
                    new String[0],
                    "(command -v node >/dev/null 2>&1 || (sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs)) && sudo npm install -g yaml-language-server",
                    null),

            new LanguageServerSpec(
                    "go",
                    "Go (gopls)",
                    "gopls",
                    new String[]{"gopls"},
                    mapOf("go", "go"),
                    Collections.emptyMap(),
                    new String[]{"go.mod"},
                    "(command -v go >/dev/null 2>&1 || (sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y golang-go)) && go install golang.org/x/tools/gopls@latest",
                    null),

            new LanguageServerSpec(
                    "rust",
                    "Rust (rust-analyzer)",
                    "rust-analyzer",
                    new String[]{"rust-analyzer"},
                    mapOf("rs", "rust"),
                    Collections.emptyMap(),
                    new String[]{"Cargo.toml"},
                    "rustup component add rust-analyzer",
                    null),

            new LanguageServerSpec(
                    "php",
                    "PHP (intelephense)",
                    "intelephense",
                    new String[]{"intelephense", "--stdio"},
                    mapOf("php", "php"),
                    Collections.emptyMap(),
                    new String[]{"composer.json"},
                    "(command -v node >/dev/null 2>&1 || (sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs)) && sudo npm install -g intelephense",
                    null),

            new LanguageServerSpec(
                    "java",
                    "Java (jdtls)",
                    "jdtls",
                    new String[]{"jdtls"},
                    mapOf("java", "java"),
                    Collections.emptyMap(),
                    new String[]{"pom.xml", "build.gradle", "build.gradle.kts", "settings.gradle"},
                    null,
                    null),

            new LanguageServerSpec(
                    "kotlin",
                    "Kotlin",
                    "kotlin-language-server",
                    new String[]{"kotlin-language-server"},
                    mapOf("kt", "kotlin", "kts", "kotlin"),
                    Collections.emptyMap(),
                    new String[]{"build.gradle.kts", "build.gradle", "settings.gradle.kts"},
                    null,
                    null)
    ));

    @Nullable
    public static LanguageServerSpec forFilePath(@Nullable String filePath) {
        if (filePath == null || filePath.isEmpty()) return null;
        for (LanguageServerSpec spec : ALL) {
            if (spec.languageIdForFile(filePath) != null) {
                return spec;
            }
        }
        return null;
    }

    private static Map<String, String> mapOf(String... pairs) {
        Map<String, String> map = new HashMap<>(pairs.length / 2);
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }
}
