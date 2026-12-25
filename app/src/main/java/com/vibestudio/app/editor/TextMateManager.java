package com.vibestudio.app.editor;

import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import io.github.rosemoe.sora.lang.EmptyLanguage;
import io.github.rosemoe.sora.lang.completion.CompletionCancelledException;
import io.github.rosemoe.sora.lang.completion.CompletionHelper;
import io.github.rosemoe.sora.lang.completion.CompletionItemKind;
import io.github.rosemoe.sora.lang.completion.CompletionPublisher;
import io.github.rosemoe.sora.lang.completion.SimpleCompletionItem;
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme;
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage;
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry;
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry;
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry;
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel;
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.Content;
import io.github.rosemoe.sora.text.ContentReference;
import io.github.rosemoe.sora.util.MyCharacter;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula;

import org.eclipse.lsp4j.InsertReplaceEdit;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.tm4e.core.grammar.IGrammar;
import org.eclipse.tm4e.core.registry.IThemeSource;
import org.eclipse.tm4e.languageconfiguration.internal.model.LanguageConfiguration;

import com.vibestudio.app.R;
import com.vibestudio.app.lsp.LanguageServerManager;
import com.vibestudio.app.service.LogViewerService;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public class TextMateManager {
    private static final String TAG = "TextMateManager";
    private static TextMateManager instance;
    private boolean isInitialized = false;
    private final Map<String, String> extensionToScopeMap = new HashMap<>();
    private final Map<String, String> exactFileNameToScopeMap = new HashMap<>();

    private TextMateManager() {
        initMaps();
    }

    public static synchronized TextMateManager getInstance() {
        if (instance == null) {
            instance = new TextMateManager();
        }
        return instance;
    }

    private void initMaps() {
        // Java
        extensionToScopeMap.put("java", "source.java");

        // JavaScript / TypeScript / React / Dart
        extensionToScopeMap.put("js", "source.js");
        extensionToScopeMap.put("mjs", "source.js");
        extensionToScopeMap.put("cjs", "source.js");
        extensionToScopeMap.put("jsx", "source.js");
        extensionToScopeMap.put("ts", "source.ts");
        extensionToScopeMap.put("mts", "source.ts");
        extensionToScopeMap.put("cts", "source.ts");
        extensionToScopeMap.put("tsx", "source.tsx");
        extensionToScopeMap.put("dart", "source.dart");

        // Python
        extensionToScopeMap.put("py", "source.python");
        extensionToScopeMap.put("pyw", "source.python");
        extensionToScopeMap.put("pyi", "source.python");

        // C / C++
        extensionToScopeMap.put("c", "source.c");
        extensionToScopeMap.put("h", "source.c");
        extensionToScopeMap.put("cpp", "source.cpp");
        extensionToScopeMap.put("hpp", "source.cpp");
        extensionToScopeMap.put("cc", "source.cpp");
        extensionToScopeMap.put("cxx", "source.cpp");
        extensionToScopeMap.put("hh", "source.cpp");
        extensionToScopeMap.put("hxx", "source.cpp");

        // C#
        extensionToScopeMap.put("cs", "source.cs");

        // Go
        extensionToScopeMap.put("go", "source.go");

        // Rust
        extensionToScopeMap.put("rs", "source.rust");

        // Kotlin
        extensionToScopeMap.put("kt", "source.kotlin");
        extensionToScopeMap.put("kts", "source.kotlin");

        // PHP
        extensionToScopeMap.put("php", "source.php");

        // Ruby
        extensionToScopeMap.put("rb", "source.ruby");

        // Swift
        extensionToScopeMap.put("swift", "source.swift");

        // Web / Styling
        extensionToScopeMap.put("html", "text.html.basic");
        extensionToScopeMap.put("htm", "text.html.basic");
        extensionToScopeMap.put("css", "source.css");
        extensionToScopeMap.put("less", "source.css");
        extensionToScopeMap.put("scss", "source.css.scss");
        extensionToScopeMap.put("sass", "source.css.scss");

        // Data / Markup / Config
        extensionToScopeMap.put("json", "source.json");
        extensionToScopeMap.put("jsonc", "source.json");
        extensionToScopeMap.put("yaml", "source.yaml");
        extensionToScopeMap.put("yml", "source.yaml");
        extensionToScopeMap.put("xml", "text.xml");
        extensionToScopeMap.put("xsd", "text.xml");
        extensionToScopeMap.put("svg", "text.xml");
        extensionToScopeMap.put("md", "text.html.markdown");
        extensionToScopeMap.put("markdown", "text.html.markdown");
        extensionToScopeMap.put("sh", "source.shell");
        extensionToScopeMap.put("bash", "source.shell");
        extensionToScopeMap.put("zsh", "source.shell");
        extensionToScopeMap.put("sql", "source.sql");
        extensionToScopeMap.put("diff", "source.diff");
        extensionToScopeMap.put("patch", "source.diff");

        // Common exact filenames & dotfiles
        exactFileNameToScopeMap.put("dockerfile", "source.shell");
        exactFileNameToScopeMap.put("makefile", "source.shell");
        exactFileNameToScopeMap.put(".gitignore", "source.shell");
        exactFileNameToScopeMap.put(".gitattributes", "source.shell");
        exactFileNameToScopeMap.put(".env", "source.shell");
        exactFileNameToScopeMap.put(".bashrc", "source.shell");
        exactFileNameToScopeMap.put(".zshrc", "source.shell");
        exactFileNameToScopeMap.put(".profile", "source.shell");
        exactFileNameToScopeMap.put(".eslintrc", "source.json");
        exactFileNameToScopeMap.put(".prettierrc", "source.json");
        exactFileNameToScopeMap.put(".babelrc", "source.json");
        exactFileNameToScopeMap.put("package.json", "source.json");
        exactFileNameToScopeMap.put("tsconfig.json", "source.json");
        exactFileNameToScopeMap.put("angular.json", "source.json");
        exactFileNameToScopeMap.put(".angular-config.json", "source.json");
    }

    public synchronized void ensureInitialized(Context context) {
        if (isInitialized) return;

        try {
            LogViewerService.getInstance().i(TAG, "[TM-INIT] Starting TextMate initialization...");
            Context appContext = context.getApplicationContext();
            FileProviderRegistry.getInstance().addFileProvider(new AssetsFileResolver(appContext.getAssets()));

            InputStream themeStream = appContext.getAssets().open("textmate/themes/vibestudio.json");
            IThemeSource themeSource = IThemeSource.fromInputStream(themeStream, "vibestudio.json", StandardCharsets.UTF_8);
            ThemeModel themeModel = new ThemeModel(themeSource, "vibestudio");
            themeModel.setDark(true);

            ThemeRegistry themeRegistry = ThemeRegistry.getInstance();
            themeRegistry.loadTheme(themeModel);
            themeRegistry.setTheme("vibestudio");

            ThemeModel currentTheme = themeRegistry.getCurrentThemeModel();
            LogViewerService.getInstance().i(TAG, "[TM-INIT] Loaded ThemeModel: " + (currentTheme != null ? currentTheme.getName() : "NULL"));

            if (currentTheme != null) {
                GrammarRegistry.getInstance().setTheme(currentTheme);
            }

            List<IGrammar> grammars = GrammarRegistry.getInstance().loadGrammars("textmate/languages.json");
            LogViewerService.getInstance().i(TAG, "[TM-INIT] Loaded " + (grammars != null ? grammars.size() : 0) + " grammars from languages.json");

            isInitialized = true;
            LogViewerService.getInstance().i(TAG, "[TM-INIT] TextMate syntax highlighting initialized successfully!");
        } catch (Throwable t) {
            Log.e(TAG, "[TM-INIT-ERROR] Failed to initialize TextMate", t);
            LogViewerService.getInstance().e(TAG, "[TM-INIT-ERROR] Failed to initialize TextMate: " + t.getMessage(), t);
        }
    }

    public void applyLanguageAndTheme(Context context, CodeEditor editor, String filePath) {
        if (context == null || editor == null) {
            LogViewerService.getInstance().w(TAG, "[TM-APPLY] context or editor is null!");
            return;
        }

        LogViewerService.getInstance().i(TAG, "[TM-APPLY] Request to apply for filePath: " + filePath);

        try {
            ensureInitialized(context);

            if (isInitialized) {
                ThemeModel currentTheme = ThemeRegistry.getInstance().getCurrentThemeModel();
                if (currentTheme != null) {
                    TextMateColorScheme colorScheme = TextMateColorScheme.create(ThemeRegistry.getInstance(), currentTheme);
                    editor.setColorScheme(colorScheme);
                    applyEditorChromeColors(context, colorScheme);
                    LogViewerService.getInstance().i(TAG, "[TM-APPLY] Set TextMateColorScheme successfully");
                } else {
                    LogViewerService.getInstance().w(TAG, "[TM-APPLY] ThemeModel is null, fallback to default editor scheme");
                    editor.setColorScheme(createEditorColorScheme(context));
                }
            } else {
                LogViewerService.getInstance().w(TAG, "[TM-APPLY] Not initialized, fallback to default editor scheme");
                editor.setColorScheme(createEditorColorScheme(context));
            }
        } catch (Throwable t) {
            Log.e(TAG, "[TM-APPLY-ERROR] Error setting color scheme", t);
            LogViewerService.getInstance().e(TAG, "[TM-APPLY-ERROR] Error setting color scheme: " + t.getMessage(), t);
            try {
                editor.setColorScheme(createEditorColorScheme(context));
            } catch (Throwable ignored) {}
        }

        String scopeName = getScopeForFile(filePath);
        LogViewerService.getInstance().i(TAG, "[TM-APPLY] Extracted scopeName: " + scopeName + " for filePath: " + filePath);

        if (scopeName != null && isInitialized) {
            try {
                GrammarRegistry grammarRegistry = GrammarRegistry.getInstance();
                ThemeRegistry themeRegistry = ThemeRegistry.getInstance();
                IGrammar foundGrammar = grammarRegistry.findGrammar(scopeName);
                LogViewerService.getInstance().i(TAG, "[TM-APPLY] findGrammar('" + scopeName + "') result: " + (foundGrammar != null ? foundGrammar.getName() : "NULL"));

                TextMateLanguage language;
                if (foundGrammar != null && filePath != null && LanguageServerManager.getInstance().supports(filePath)) {
                    LanguageConfiguration langCfg = grammarRegistry.findLanguageConfiguration(foundGrammar.getScopeName());
                    language = new LspTextMateLanguage(foundGrammar, langCfg, grammarRegistry, themeRegistry, filePath);
                } else {
                    language = TextMateLanguage.create(scopeName, grammarRegistry, themeRegistry, true);
                }
                editor.setEditorLanguage(language);
                LogViewerService.getInstance().i(TAG, "[TM-APPLY] Applied TextMateLanguage for scope: " + scopeName);
                return;
            } catch (Throwable t) {
                Log.e(TAG, "[TM-APPLY-ERROR] Failed to create TextMate language for scope: " + scopeName, t);
                LogViewerService.getInstance().e(TAG, "[TM-APPLY-ERROR] Failed for scope: " + scopeName + " - " + t.getMessage(), t);
            }
        } else {
            LogViewerService.getInstance().w(TAG, "[TM-APPLY] scopeName is null or not initialized (scope=" + scopeName + ", init=" + isInitialized + ")");
        }

        try {
            editor.setEditorLanguage(new EmptyLanguage());
            LogViewerService.getInstance().i(TAG, "[TM-APPLY] Set EmptyLanguage fallback");
        } catch (Throwable ignored) {}
    }

    public String getScopeForFile(String filePath) {
        if (filePath == null || filePath.isEmpty()) return null;

        String fileName = new File(filePath).getName().toLowerCase();

        // 1. Check exact match first
        if (exactFileNameToScopeMap.containsKey(fileName)) {
            return exactFileNameToScopeMap.get(fileName);
        }

        // 2. Extract last extension after dot
        int lastDot = fileName.lastIndexOf('.');
        if (lastDot >= 0 && lastDot < fileName.length() - 1) {
            String ext = fileName.substring(lastDot + 1);
            String scope = extensionToScopeMap.get(ext);
            if (scope != null) return scope;
        }

        // 3. Fallback for hidden files / dotfiles without recognized extension (e.g. .bashrc, .eslintrc)
        if (fileName.startsWith(".")) {
            String stripDot = fileName.substring(1);
            if (extensionToScopeMap.containsKey(stripDot)) {
                return extensionToScopeMap.get(stripDot);
            }
            if (stripDot.endsWith("rc")) {
                String rcName = stripDot.substring(0, stripDot.length() - 2);
                if ("bash".equals(rcName) || "zsh".equals(rcName) || "sh".equals(rcName)) {
                    return "source.shell";
                }
                if ("eslint".equals(rcName) || "prettier".equals(rcName) || "babel".equals(rcName)) {
                    return "source.json";
                }
            }
        }

        return null;
    }

    public EditorColorScheme createEditorColorScheme(Context context) {
        SchemeDarcula scheme = new SchemeDarcula();
        if (context == null) return scheme;

        applyEditorChromeColors(context, scheme);
        int accentTeal = context.getColor(R.color.vibe_accent_teal);
        int purpleSoft = context.getColor(R.color.vibe_accent_purple_soft);

        scheme.setColor(EditorColorScheme.KEYWORD, context.getColor(R.color.vibe_accent_purple));
        scheme.setColor(EditorColorScheme.LITERAL, accentTeal);
        scheme.setColor(EditorColorScheme.FUNCTION_NAME, context.getColor(R.color.vibe_warn_amber));
        scheme.setColor(EditorColorScheme.ANNOTATION, context.getColor(R.color.vibe_accent_teal_muted));
        scheme.setColor(EditorColorScheme.IDENTIFIER_NAME, context.getColor(R.color.vibe_text_primary));
        scheme.setColor(EditorColorScheme.IDENTIFIER_VAR, purpleSoft);
        scheme.setColor(EditorColorScheme.OPERATOR, context.getColor(R.color.vibe_text_muted));
        scheme.setColor(EditorColorScheme.COMMENT, context.getColor(R.color.vibe_editor_comment));
        scheme.setColor(EditorColorScheme.HTML_TAG, context.getColor(R.color.vibe_error_red));
        scheme.setColor(EditorColorScheme.ATTRIBUTE_NAME, purpleSoft);
        scheme.setColor(EditorColorScheme.ATTRIBUTE_VALUE, accentTeal);
        return scheme;
    }

    private void applyEditorChromeColors(Context context, EditorColorScheme scheme) {
        if (context == null || scheme == null) return;

        int bgCanvas = context.getColor(R.color.vibe_bg_canvas);
        int bgSurface = context.getColor(R.color.vibe_bg_surface);
        int bgElevated = context.getColor(R.color.vibe_bg_elevated);
        int border = context.getColor(R.color.vibe_border);
        int borderSubtle = context.getColor(R.color.vibe_border_subtle);
        int textPrimary = context.getColor(R.color.vibe_text_primary);
        int textMuted = context.getColor(R.color.vibe_text_muted);
        int accentTeal = context.getColor(R.color.vibe_accent_teal);
        int tealSurface = context.getColor(R.color.vibe_accent_teal_surface);
        int tealBorder = context.getColor(R.color.vibe_accent_teal_border);
        int guideActive = context.getColor(R.color.vibe_editor_guide_active);

        scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, bgCanvas);
        scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, bgSurface);
        scheme.setColor(EditorColorScheme.LINE_DIVIDER, border);
        scheme.setColor(EditorColorScheme.LINE_NUMBER, context.getColor(R.color.vibe_editor_line_number));
        scheme.setColor(EditorColorScheme.LINE_NUMBER_CURRENT, accentTeal);
        scheme.setColor(EditorColorScheme.LINE_NUMBER_PANEL, bgElevated);
        scheme.setColor(EditorColorScheme.LINE_NUMBER_PANEL_TEXT, accentTeal);
        scheme.setColor(EditorColorScheme.TEXT_NORMAL, textPrimary);
        scheme.setColor(EditorColorScheme.CURRENT_LINE, context.getColor(R.color.vibe_editor_current_line));
        scheme.setColor(EditorColorScheme.SELECTED_TEXT_BACKGROUND, context.getColor(R.color.vibe_editor_selection));
        scheme.setColor(EditorColorScheme.SELECTION_HANDLE, accentTeal);
        scheme.setColor(EditorColorScheme.SELECTION_INSERT, accentTeal);
        scheme.setColor(EditorColorScheme.MATCHED_TEXT_BACKGROUND, tealBorder);
        scheme.setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_FOREGROUND, accentTeal);
        scheme.setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_BACKGROUND, context.getColor(R.color.vibe_editor_delimiter_bg));
        scheme.setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_BORDER, tealBorder);
        scheme.setColor(EditorColorScheme.BLOCK_LINE, border);
        scheme.setColor(EditorColorScheme.BLOCK_LINE_CURRENT, guideActive);
        scheme.setColor(EditorColorScheme.SIDE_BLOCK_LINE, guideActive);
        scheme.setColor(EditorColorScheme.NON_PRINTABLE_CHAR, context.getColor(R.color.vibe_editor_whitespace));
        scheme.setColor(EditorColorScheme.SCROLL_BAR_TRACK, Color.TRANSPARENT);
        scheme.setColor(EditorColorScheme.SCROLL_BAR_THUMB, borderSubtle);
        scheme.setColor(EditorColorScheme.SCROLL_BAR_THUMB_PRESSED, accentTeal);
        scheme.setColor(EditorColorScheme.TEXT_ACTION_WINDOW_BACKGROUND, bgElevated);
        scheme.setColor(EditorColorScheme.TEXT_ACTION_WINDOW_ICON_COLOR, textPrimary);
        scheme.setColor(EditorColorScheme.COMPLETION_WND_BACKGROUND, bgElevated);
        scheme.setColor(EditorColorScheme.COMPLETION_WND_CORNER, borderSubtle);
        scheme.setColor(EditorColorScheme.COMPLETION_WND_ITEM_CURRENT, tealSurface);
        scheme.setColor(EditorColorScheme.COMPLETION_WND_TEXT_PRIMARY, textPrimary);
        scheme.setColor(EditorColorScheme.COMPLETION_WND_TEXT_SECONDARY, textMuted);
        scheme.setColor(EditorColorScheme.COMPLETION_WND_TEXT_MATCHED, accentTeal);
        scheme.setColor(EditorColorScheme.HOVER_BACKGROUND, bgElevated);
        scheme.setColor(EditorColorScheme.HOVER_BORDER, borderSubtle);
        scheme.setColor(EditorColorScheme.HOVER_TEXT_NORMAL, textPrimary);
        scheme.setColor(EditorColorScheme.HOVER_TEXT_HIGHLIGHTED, accentTeal);
        scheme.setColor(EditorColorScheme.SIGNATURE_BACKGROUND, bgElevated);
        scheme.setColor(EditorColorScheme.SIGNATURE_BORDER, borderSubtle);
        scheme.setColor(EditorColorScheme.SIGNATURE_TEXT_NORMAL, textPrimary);
        scheme.setColor(EditorColorScheme.SIGNATURE_TEXT_HIGHLIGHTED_PARAMETER, accentTeal);
        scheme.setColor(EditorColorScheme.DIAGNOSTIC_TOOLTIP_BACKGROUND, bgElevated);
        scheme.setColor(EditorColorScheme.DIAGNOSTIC_TOOLTIP_BRIEF_MSG, textPrimary);
        scheme.setColor(EditorColorScheme.DIAGNOSTIC_TOOLTIP_DETAILED_MSG, textMuted);
        scheme.setColor(EditorColorScheme.DIAGNOSTIC_TOOLTIP_ACTION, accentTeal);
        scheme.setColor(EditorColorScheme.PROBLEM_ERROR, context.getColor(R.color.vibe_error_red));
        scheme.setColor(EditorColorScheme.PROBLEM_WARNING, context.getColor(R.color.vibe_warn_amber));
        scheme.setColor(EditorColorScheme.PROBLEM_TYPO, accentTeal);
    }

    /**
     * TextMateLanguage extension that queries {@link LanguageServerManager#completeSync} first and
     * falls back to local TextMate identifier completion when no LSP server is active.
     */
    static final class LspTextMateLanguage extends TextMateLanguage {
        private static final int MAX_LSP_COMPLETION_ITEMS = 60;
        private static final Pattern SNIPPET_PLACEHOLDER = Pattern.compile("\\$\\{\\d+:([^}]*)\\}");
        private static final Pattern SNIPPET_TABSTOP = Pattern.compile("\\$\\d+");

        @NonNull private final String mFilePath;

        LspTextMateLanguage(@NonNull IGrammar grammar,
                            @Nullable LanguageConfiguration languageConfiguration,
                            @NonNull GrammarRegistry grammarRegistry,
                            @NonNull ThemeRegistry themeRegistry,
                            @NonNull String filePath) {
            super(grammar, languageConfiguration, grammarRegistry, themeRegistry, true);
            mFilePath = filePath;
        }

        @Override
        public void requireAutoComplete(@NonNull ContentReference content,
                                        @NonNull CharPosition position,
                                        @NonNull CompletionPublisher publisher,
                                        @NonNull Bundle extraArguments) {
            if (!isAutoCompleteEnabled()) {
                return;
            }
            String prefix = CompletionHelper.computePrefix(content, position, MyCharacter::isJavaIdentifierPart);
            boolean isTrigger = prefix.isEmpty() && position.column > 0
                    && LanguageServerManager.getInstance().isCompletionTriggerChar(
                            content.charAt(position.line, position.column - 1));
            if (prefix.isEmpty() && !isTrigger) {
                return;
            }

            List<org.eclipse.lsp4j.CompletionItem> lspItems = LanguageServerManager.getInstance().completeSync(
                    mFilePath, content.getReference().toString(), position.line, position.column);
            if (CompletionHelper.checkCancelled()) {
                throw new CompletionCancelledException();
            }

            String lowerPrefix = prefix.toLowerCase(Locale.ROOT);
            List<org.eclipse.lsp4j.CompletionItem> matched = new ArrayList<>();
            for (org.eclipse.lsp4j.CompletionItem item : lspItems) {
                if (item == null || item.getLabel() == null || item.getLabel().isEmpty()) continue;
                if (!lowerPrefix.isEmpty()) {
                    String filterKey = (item.getFilterText() != null && !item.getFilterText().isEmpty())
                            ? item.getFilterText() : item.getLabel();
                    if (!filterKey.toLowerCase(Locale.ROOT).contains(lowerPrefix)) {
                        continue;
                    }
                }
                matched.add(item);
            }

            if (!matched.isEmpty()) {
                matched.sort(Comparator
                        .comparingInt((org.eclipse.lsp4j.CompletionItem it) -> {
                            if (lowerPrefix.isEmpty()) return 0;
                            String key = (it.getFilterText() != null && !it.getFilterText().isEmpty())
                                    ? it.getFilterText() : it.getLabel();
                            return key.toLowerCase(Locale.ROOT).startsWith(lowerPrefix) ? 0 : 1;
                        })
                        .thenComparing(it -> (it.getSortText() != null && !it.getSortText().isEmpty())
                                ? it.getSortText() : it.getLabel(), String.CASE_INSENSITIVE_ORDER));

                int count = 0;
                for (org.eclipse.lsp4j.CompletionItem item : matched) {
                    if (CompletionHelper.checkCancelled()) {
                        throw new CompletionCancelledException();
                    }
                    if (count >= MAX_LSP_COMPLETION_ITEMS) {
                        break;
                    }
                    String label = item.getLabel();
                    String commitText = (item.getInsertText() != null && !item.getInsertText().isEmpty())
                            ? item.getInsertText() : label;
                    int replaceLen = prefix.length();

                    Range primaryRange = null;
                    Either<TextEdit, InsertReplaceEdit> edit = item.getTextEdit();
                    if (edit != null) {
                        Range r = edit.isLeft() && edit.getLeft() != null ? edit.getLeft().getRange()
                                : (edit.isRight() && edit.getRight() != null
                                        ? (edit.getRight().getReplace() != null ? edit.getRight().getReplace() : edit.getRight().getInsert())
                                        : null);
                        String newText = edit.isLeft() && edit.getLeft() != null ? edit.getLeft().getNewText()
                                : (edit.isRight() && edit.getRight() != null ? edit.getRight().getNewText() : null);
                        if (r != null && r.getStart() != null && r.getEnd() != null && newText != null) {
                            primaryRange = r;
                            commitText = newText;
                            if (r.getStart().getLine() == position.line && r.getStart().getCharacter() <= position.column) {
                                replaceLen = Math.max(0, position.column - r.getStart().getCharacter());
                            }
                        }
                    }

                    // Strip snippet tabstops only for explicit Snippet completions; preserve PlainText literals like $1.
                    if (item.getInsertTextFormat() == InsertTextFormat.Snippet && commitText.indexOf('$') >= 0) {
                        commitText = SNIPPET_PLACEHOLDER.matcher(commitText).replaceAll("$1");
                        commitText = SNIPPET_TABSTOP.matcher(commitText).replaceAll("");
                    }

                    String desc = (item.getDetail() != null && !item.getDetail().trim().isEmpty())
                            ? item.getDetail().trim()
                            : (item.getKind() != null ? item.getKind().name() : null);
                    List<TextEdit> additionalEdits = item.getAdditionalTextEdits();
                    boolean needsRangeApply = primaryRange != null || (additionalEdits != null && !additionalEdits.isEmpty());
                    final Range finalPrimaryRange = primaryRange;
                    final String finalCommitText = commitText;
                    SimpleCompletionItem soraItem = !needsRangeApply
                            ? new SimpleCompletionItem(label, desc, replaceLen, commitText)
                            : new SimpleCompletionItem(label, desc, replaceLen, commitText) {
                                @Override
                                public void performCompletion(@NonNull CodeEditor editor, @NonNull Content text, int line, int column) {
                                    List<TextEdit> edits = new ArrayList<>();
                                    if (finalPrimaryRange != null) {
                                        Position s = finalPrimaryRange.getStart();
                                        Position e = finalPrimaryRange.getEnd();
                                        int endCol = e.getCharacter();
                                        if (line == position.line && column > position.column && e.getLine() == position.line) {
                                            endCol += (column - position.column);
                                        }
                                        edits.add(new TextEdit(new Range(s, new Position(e.getLine(), endCol)), finalCommitText));
                                    } else {
                                        edits.add(new TextEdit(
                                                new Range(new Position(line, Math.max(0, column - prefixLength)), new Position(line, column)),
                                                finalCommitText));
                                    }
                                    if (additionalEdits != null) {
                                        for (TextEdit extra : additionalEdits) {
                                            if (extra != null && extra.getRange() != null
                                                    && extra.getRange().getStart() != null && extra.getRange().getEnd() != null
                                                    && extra.getNewText() != null) {
                                                edits.add(extra);
                                            }
                                        }
                                    }
                                    // Apply in reverse document order so earlier offsets stay valid.
                                    edits.sort((a, b) -> {
                                        int c = Integer.compare(b.getRange().getStart().getLine(), a.getRange().getStart().getLine());
                                        return c != 0 ? c : Integer.compare(b.getRange().getStart().getCharacter(), a.getRange().getStart().getCharacter());
                                    });
                                    text.beginBatchEdit();
                                    try {
                                        for (TextEdit te : edits) {
                                            int maxLine = Math.max(0, text.getLineCount() - 1);
                                            int sl = Math.max(0, Math.min(te.getRange().getStart().getLine(), maxLine));
                                            int sc = Math.max(0, Math.min(te.getRange().getStart().getCharacter(), text.getColumnCount(sl)));
                                            int el = Math.max(0, Math.min(te.getRange().getEnd().getLine(), maxLine));
                                            int ec = Math.max(0, Math.min(te.getRange().getEnd().getCharacter(), text.getColumnCount(el)));
                                            text.replace(sl, sc, el, ec, te.getNewText());
                                        }
                                    } finally {
                                        text.endBatchEdit();
                                    }
                                }
                            };
                    CompletionItemKind soraKind = CompletionItemKind.Identifier;
                    if (item.getKind() != null) {
                        try {
                            soraKind = CompletionItemKind.valueOf(item.getKind().name());
                        } catch (IllegalArgumentException ignored) {
                            soraKind = CompletionItemKind.Text;
                        }
                    }
                    soraItem.kind(soraKind);
                    publisher.addItem(soraItem);
                    count++;
                }
                if (count > 0) {
                    return;
                }
            }

            if (!prefix.isEmpty()) {
                super.requireAutoComplete(content, position, publisher, extraArguments);
            }
        }
    }
}
