package com.vibestudio.app.fragments;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MenuItem;
import android.view.View;
import android.widget.PopupMenu;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.vibestudio.app.R;
import com.vibestudio.app.editor.CodeOutlineProvider;
import com.vibestudio.app.editor.CodeOutlineRegistry;
import com.vibestudio.app.editor.TextMateManager;
import com.vibestudio.app.lsp.LanguageServerManager;
import com.vibestudio.app.lsp.LanguageServerSpec;
import com.vibestudio.app.proot.ProotProcessManager;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.tab.TabItem;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.ux.CardListUiState;
import com.vibestudio.app.ux.OmniBarComponent;
import com.vibestudio.app.ux.OmniBarUiState;
import com.vibestudio.app.ux.StatusBadgeView;

import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.Range;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import io.github.rosemoe.sora.event.ContentChangeEvent;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer;
import io.github.rosemoe.sora.text.Content;

/** Plain text file editor with a Save button. */
public class EditorFragment extends BaseEditorFragment {

    private static final String TAG = "EditorFragment";
    private static final String ARG_FILE_PATH = "file_path";
    private static final String OUTLINE_ID_PREFIX = "sym:";
    private static final String ACTION_INSTALL_LSP = "lsp:install";
    private static final long OUTLINE_DEBOUNCE_MS = 350L;

    private String mFilePath;

    private String mSavedContent = "";
    private boolean mIsLoading = false;
    private boolean mIsSaving = false;
    private boolean mIsModified = false;
    private boolean mHasTrailingNewline = false;

    @Nullable private OmniBarComponent mOmniBar;
    private List<CodeOutlineProvider.Symbol> mOutlineSymbols = Collections.emptyList();
    private String mOmniQuery = "";
    @Nullable private CodeOutlineProvider.Symbol mFirstOmniSymbol;
    private int mOutlineRequestSeq = 0;

    private final Handler mOutlineDebounceHandler = new Handler(Looper.getMainLooper());
    private final Runnable mDebouncedOutlineRefresh = () -> {
        if (mCodeEditor != null && !mIsLoading && !mIsSaving) {
            refreshOutlineFromContent(mCodeEditor.getText().toString());
        }
    };
    @Nullable private LanguageServerManager.StatusSnapshot mLspStatus;
    private final LanguageServerManager.StatusListener mLspStatusListener = status -> {
        mLspStatus = status;
        renderOutlineOmniBar();
    };
    private final LanguageServerManager.DiagnosticsListener mLspDiagnosticsListener = (filePath, diagnostics) -> {
        Context ctx = getContext();
        if (ctx == null || mFilePath == null || mFilePath.isEmpty()) return;
        String currentHostPath = ProotProcessManager.toHostPath(ctx, mFilePath);
        if (currentHostPath.equals(ProotProcessManager.toHostPath(ctx, filePath))) {
            applyLspDiagnostics(diagnostics);
        }
    };

    public static EditorFragment newInstance() {
        return new EditorFragment();
    }

    public static EditorFragment newInstance(String filePath) {
        EditorFragment fragment = new EditorFragment();
        fragment.mFilePath = filePath;
        Bundle args = new Bundle();
        args.putString(ARG_FILE_PATH, filePath);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            mFilePath = getArguments().getString(ARG_FILE_PATH);
        }
    }

    @Override
    protected void onEditorViewCreated() {
        updateFilePathUI();
        updateSaveButtonState(false);
        if (mBtnUndo != null) mBtnUndo.setVisibility(View.GONE);

        setOmniBarContainerVisible(true);
        if (mOmniBarView != null && mFlEditorContentWrapper != null) {
            mOmniBar = new OmniBarComponent(mOmniBarView, mFlEditorContentWrapper, new OmniBarComponent.Listener() {
                @Override
                public void onQueryChanged(String query) {
                    mOmniQuery = query != null ? query : "";
                    renderOutlineOmniBar();
                }

                @Override
                public void onItemSelected(String itemId) {
                    handleOutlineSelection(itemId);
                }

                @Override
                public void onQuerySubmitted(String query) {
                    mOmniQuery = query != null ? query : "";
                    renderOutlineOmniBar();
                    if (mFirstOmniSymbol != null) {
                        jumpToPosition(mFirstOmniSymbol.line, mFirstOmniSymbol.column);
                    }
                }

                @Override
                public boolean onActionClicked() {
                    return tryInstallMissingLanguageServer();
                }
            });
        }

        mLspStatus = LanguageServerManager.getInstance().getStatus();
        LanguageServerManager.getInstance().addStatusListener(mLspStatusListener);
        LanguageServerManager.getInstance().addDiagnosticsListener(mLspDiagnosticsListener);

        if (mCodeEditor != null) {
            mCodeEditor.setText("");
            mCodeEditor.setTextSize(14f);

            if (mFilePath != null && !mFilePath.isEmpty()) {
                loadFileContent(mFilePath);
            } else {
                refreshOutlineFromContent("");
            }

            mCodeEditor.subscribeEvent(ContentChangeEvent.class, (event, unsubscribe) -> {
                if (!mIsLoading && !mIsSaving && mCodeEditor != null) {
                    String current = mCodeEditor.getText().toString();
                    boolean modified = (mFilePath != null && !mFilePath.isEmpty())
                            ? !current.equals(mSavedContent)
                            : !current.isEmpty();
                    runOnMainThread(() -> {
                        updateSaveButtonState(modified);
                        mOutlineDebounceHandler.removeCallbacks(mDebouncedOutlineRefresh);
                        mOutlineDebounceHandler.postDelayed(mDebouncedOutlineRefresh, OUTLINE_DEBOUNCE_MS);
                    });
                }
            });
        } else {
            refreshOutlineFromContent("");
        }
    }

    @Override
    protected void onPrimaryActionClicked() {
        performSave();
    }

    private void updateFilePathUI() {
        String label = (mFilePath != null && !mFilePath.isEmpty()) ? mFilePath : "No file open";
        if (mTvFilePath != null) {
            mTvFilePath.setText(label);
        }
        if (mTvEditorContentPath != null) {
            mTvEditorContentPath.setText(label);
        }
    }

    private void updateSaveButtonState(boolean modified) {
        mIsModified = modified;
        if (mBtnSave != null) {
            mBtnSave.setEnabled(modified);
            mBtnSave.setAlpha(modified ? 1.0f : 0.4f);
        }
        updateTabTitleWithStar(modified);
    }

    private void updateTabTitleWithStar(boolean modified) {
        TabItem tab = TabManager.getInstance().findTabByFragment(this);
        if (tab == null) return;

        String baseTitle = getBaseTitle(tab);
        String targetTitle = modified ? baseTitle + " *" : baseTitle;

        if (!targetTitle.equals(tab.getTitle())) {
            TabManager.getInstance().updateTabTitle(tab, targetTitle);
        }
    }

    private String getBaseTitle(TabItem tab) {
        if (mFilePath != null && !mFilePath.isEmpty()) {
            return new File(mFilePath).getName();
        }
        String currentTitle = tab.getTitle();
        if (currentTitle != null && currentTitle.endsWith(" *")) {
            return currentTitle.substring(0, currentTitle.length() - 2);
        }
        return currentTitle != null ? currentTitle : "Editor";
    }

    public void performSave() {
        if (mFilePath != null && !mFilePath.isEmpty() && mCodeEditor != null) {
            String currentContent = mCodeEditor.getText().toString();
            saveFileContent(mFilePath, currentContent);
            if (getContext() != null) {
                String fileName = new File(mFilePath).getName();
                Toast.makeText(getContext(), "Saved " + fileName, Toast.LENGTH_SHORT).show();
            }
        }
    }

    public void loadFileContent(String filePath) {
        this.mFilePath = filePath;
        updateFilePathUI();
        if (mCodeEditor != null && getContext() != null) {
            TextMateManager.getInstance().applyLanguageAndTheme(getContext(), mCodeEditor, mFilePath);
        }

        File file = new File(filePath);
        mHasTrailingNewline = checkTrailingNewline(file);

        if (!file.exists()) {
            LogViewerService.getInstance().w(TAG, "File does not exist: " + filePath);
            mSavedContent = "";
            if (mCodeEditor != null) {
                mCodeEditor.setText("");
            }
            updateSaveButtonState(false);
            refreshOutlineFromContent("");
            return;
        }

        mIsLoading = true;
        StringBuilder content = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            boolean first = true;
            while ((line = reader.readLine()) != null) {
                if (!first) {
                    content.append("\n");
                }
                content.append(line);
                first = false;
            }
            mSavedContent = content.toString();
            if (mCodeEditor != null) {
                mCodeEditor.setText(mSavedContent);
                applyLspDiagnostics(LanguageServerManager.getInstance().getDiagnosticsForFile(mFilePath));
            }
            updateSaveButtonState(false);
            refreshOutlineFromContent(mSavedContent);
        } catch (IOException e) {
            Log.e(TAG, "Error reading file: " + filePath, e);
            LogViewerService.getInstance().e(TAG, "Failed to load file: " + filePath + " - " + e.getMessage());
        } finally {
            mIsLoading = false;
        }
    }

    public void saveFileContent(String filePath, String content) {
        mIsSaving = true;
        File file = new File(filePath);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        if (mHasTrailingNewline && !content.isEmpty() && !content.endsWith("\n")) {
            content = content + "\n";
        }

        boolean saved = false;
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(file))) {
            writer.write(content);
            saved = true;
        } catch (IOException e) {
            Log.e(TAG, "Error writing file: " + filePath, e);
            LogViewerService.getInstance().e(TAG, "Failed to save file: " + filePath + " - " + e.getMessage());
        } finally {
            mIsSaving = false;
        }
        if (saved) {
            mSavedContent = content;
            updateSaveButtonState(false);
            LanguageServerManager.getInstance().notifyDocumentSaved(filePath, content);
        }
    }

    public String getFilePath() {
        return mFilePath;
    }

    public boolean isModified() {
        return mIsModified;
    }

    @Override
    protected void onMoreClicked(View anchor) {
        showContextMenu(anchor);
    }

    private void showContextMenu(View anchor) {
        if (getContext() == null) return;
        Context themedContext = new android.view.ContextThemeWrapper(getContext(), android.R.style.Theme_DeviceDefault_Settings);
        PopupMenu popup = new PopupMenu(themedContext, anchor);

        popup.getMenu().add("Save");
        popup.getMenu().add("Reload File");

        boolean isWordWrap = mCodeEditor != null && mCodeEditor.isWordwrap();
        MenuItem wordWrapItem = popup.getMenu().add(0, 101, 0, "Word Wrap");
        wordWrapItem.setCheckable(true);
        wordWrapItem.setChecked(isWordWrap);

        popup.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 101) {
                boolean newState = !item.isChecked();
                item.setChecked(newState);
                if (mCodeEditor != null) {
                    mCodeEditor.setWordwrap(newState);
                    mCodeEditor.post(this::updateOverlayPositions);
                }
                return true;
            }
            String title = item.getTitle().toString();
            if ("Save".equals(title)) {
                performSave();
                return true;
            } else if ("Reload File".equals(title)) {
                if (mFilePath != null && !mFilePath.isEmpty()) {
                    loadFileContent(mFilePath);
                    Toast.makeText(getContext(), "File reloaded", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
            return false;
        });
        popup.show();
    }

    private void refreshOutlineFromContent(@Nullable String content) {
        mOutlineDebounceHandler.removeCallbacks(mDebouncedOutlineRefresh);
        if (isHidden()) {
            return;
        }
        final int requestSeq = ++mOutlineRequestSeq;
        if (mFilePath == null || mFilePath.isEmpty()) {
            mOutlineSymbols = Collections.emptyList();
            renderOutlineOmniBar();
            return;
        }
        String safeContent = content != null ? content : "";
        CodeOutlineRegistry.loadOutline(mFilePath, safeContent, symbols -> runOnMainThread(() -> {
            if (requestSeq != mOutlineRequestSeq || mOmniBar == null) return;
            mOutlineSymbols = new ArrayList<>(symbols);
            renderOutlineOmniBar();
        }));
    }

    private boolean tryInstallMissingLanguageServer() {
        LanguageServerManager.StatusSnapshot status = mLspStatus;
        if (mFilePath == null || mFilePath.isEmpty()
                || CodeOutlineRegistry.findProvider(mFilePath) != LanguageServerManager.getInstance()
                || status == null || status.state != LanguageServerManager.ServerState.NOT_INSTALLED
                || status.spec == null || status.spec.languageIdForFile(mFilePath) == null
                || status.spec.installCommand == null || status.spec.installCommand.isEmpty()) {
            return false;
        }
        LanguageServerSpec spec = status.spec;
        if (mOmniBar != null) {
            mOmniBar.collapse();
        }
        LanguageServerManager.getInstance().installServer(spec, (success, message) -> {
            Context ctx = getContext();
            if (ctx != null) {
                Toast.makeText(ctx,
                        success ? ("Installed " + spec.displayName) : ("Failed to install " + spec.displayName),
                        Toast.LENGTH_SHORT).show();
            }
            if (success && mCodeEditor != null && mFilePath != null && spec.languageIdForFile(mFilePath) != null) {
                refreshOutlineFromContent(mCodeEditor.getText().toString());
            }
        });
        return true;
    }

    private void renderOutlineOmniBar() {
        if (mOmniBar == null || getContext() == null) return;
        Context ctx = getContext();
        String trimmed = mOmniQuery != null ? mOmniQuery.trim() : "";
        String needle = trimmed.toLowerCase(Locale.ROOT);
        boolean isSearching = !needle.isEmpty();

        List<CardListUiState.Item> items = new ArrayList<>();
        mFirstOmniSymbol = null;

        for (int i = 0; i < mOutlineSymbols.size(); i++) {
            CodeOutlineProvider.Symbol symbol = mOutlineSymbols.get(i);
            if (isSearching) {
                boolean matchesName = symbol.name.toLowerCase(Locale.ROOT).contains(needle);
                boolean matchesKind = symbol.kind.name().toLowerCase(Locale.ROOT).contains(needle);
                boolean matchesContainer = symbol.containerName != null
                        && symbol.containerName.toLowerCase(Locale.ROOT).contains(needle);
                boolean matchesLine = String.valueOf(symbol.line + 1).equals(needle);
                if (!matchesName && !matchesKind && !matchesContainer && !matchesLine) {
                    continue;
                }
            }
            if (mFirstOmniSymbol == null) {
                mFirstOmniSymbol = symbol;
            }
            items.add(toOutlineCardItem(i, symbol));
        }

        String placeholder = ctx.getString(R.string.editor_omni_placeholder);
        String emptyMessage = ctx.getString(R.string.editor_omni_empty);
        String actionLabel = null;

        LanguageServerManager.StatusSnapshot lspStatus = (mFilePath != null && !mFilePath.isEmpty()
                && CodeOutlineRegistry.findProvider(mFilePath) == LanguageServerManager.getInstance()
                && mLspStatus != null && mLspStatus.spec != null
                && mLspStatus.spec.languageIdForFile(mFilePath) != null)
                ? mLspStatus : null;
        if (lspStatus != null && mOutlineSymbols.isEmpty()) {
            String serverName = lspStatus.spec.displayName;
            switch (lspStatus.state) {
                case STARTING:
                    placeholder = ctx.getString(R.string.editor_omni_lsp_starting, serverName);
                    emptyMessage = placeholder;
                    break;
                case INSTALLING:
                    placeholder = ctx.getString(R.string.editor_omni_lsp_installing, serverName);
                    emptyMessage = ctx.getString(R.string.editor_omni_lsp_installing_empty, serverName);
                    break;
                case NOT_INSTALLED:
                    placeholder = ctx.getString(R.string.editor_omni_lsp_not_installed_placeholder, serverName);
                    if (lspStatus.spec.installCommand != null && !lspStatus.spec.installCommand.isEmpty()) {
                        actionLabel = ctx.getString(R.string.editor_omni_lsp_install_action);
                        emptyMessage = ctx.getString(R.string.editor_omni_lsp_not_installed_empty, serverName);
                        if (!isSearching) {
                            items.add(new CardListUiState.Item(
                                    ACTION_INSTALL_LSP,
                                    ctx.getString(R.string.editor_omni_lsp_install_title, serverName),
                                    ctx.getString(R.string.editor_omni_lsp_install_subtitle),
                                    false,
                                    CardListUiState.IconTone.ACCENT,
                                    null,
                                    "+",
                                    false,
                                    ctx.getString(R.string.editor_omni_lsp_install_badge),
                                    StatusBadgeView.Tone.ACCENT));
                        }
                    } else {
                        emptyMessage = ctx.getString(R.string.editor_omni_lsp_not_installed_manual, serverName);
                    }
                    break;
                case ERROR:
                    if (lspStatus.message != null && !lspStatus.message.isEmpty()) {
                        emptyMessage = lspStatus.message;
                    }
                    break;
                default:
                    break;
            }
        }

        mOmniBar.render(OmniBarUiState.builder()
                .visible(true)
                .inputMode(OmniBarUiState.InputMode.SEARCH)
                .placeholder(placeholder)
                .displayText("")
                .leadingIconResId(R.drawable.ic_code_outline)
                .actionLabel(actionLabel)
                .sectionTitle(ctx.getString(isSearching
                        ? R.string.editor_omni_section_results
                        : R.string.editor_omni_section_outline))
                .emptyMessage(emptyMessage)
                .results(items)
                .build());
    }

    private CardListUiState.Item toOutlineCardItem(int index, @NonNull CodeOutlineProvider.Symbol symbol) {
        CardListUiState.IconTone iconTone;
        StatusBadgeView.Tone badgeTone;
        String glyph;
        switch (symbol.kind) {
            case CLASS:
            case MODULE:
            case NAMESPACE:
                iconTone = CardListUiState.IconTone.ACCENT;
                badgeTone = StatusBadgeView.Tone.ACCENT;
                glyph = "C";
                break;
            case INTERFACE:
                iconTone = CardListUiState.IconTone.ACCENT;
                badgeTone = StatusBadgeView.Tone.ACCENT;
                glyph = "I";
                break;
            case ENUM:
            case STRUCT:
                iconTone = CardListUiState.IconTone.ACCENT;
                badgeTone = StatusBadgeView.Tone.ACCENT;
                glyph = symbol.kind.name().substring(0, 1);
                break;
            case FUNCTION:
            case METHOD:
                iconTone = CardListUiState.IconTone.SECONDARY;
                badgeTone = StatusBadgeView.Tone.NEUTRAL_PRIMARY;
                glyph = "ƒ";
                break;
            case SECTION:
                iconTone = CardListUiState.IconTone.ACCENT;
                badgeTone = StatusBadgeView.Tone.ACCENT;
                glyph = "#";
                break;
            case PROPERTY:
            case FIELD:
            case CONSTANT:
            case KEY:
                iconTone = CardListUiState.IconTone.NEUTRAL;
                badgeTone = StatusBadgeView.Tone.NEUTRAL;
                glyph = symbol.kind.name().substring(0, 1);
                break;
            default:
                iconTone = CardListUiState.IconTone.NEUTRAL;
                badgeTone = StatusBadgeView.Tone.NEUTRAL;
                glyph = "•";
                break;
        }
        StringBuilder subtitle = new StringBuilder("Line ").append(symbol.line + 1);
        if (symbol.containerName != null && !symbol.containerName.isEmpty()) {
            subtitle.append(" • ").append(symbol.containerName);
        }
        if (symbol.detail != null && !symbol.detail.isEmpty() && !symbol.detail.equals(symbol.name)) {
            subtitle.append(" • ").append(symbol.detail);
        }
        return new CardListUiState.Item(
                OUTLINE_ID_PREFIX + index,
                symbol.name,
                subtitle.toString(),
                false,
                iconTone,
                null,
                glyph,
                false,
                symbol.kind.name(),
                badgeTone);
    }

    private void handleOutlineSelection(@Nullable String itemId) {
        if (itemId == null) return;
        if (ACTION_INSTALL_LSP.equals(itemId)) {
            tryInstallMissingLanguageServer();
            return;
        }
        if (!itemId.startsWith(OUTLINE_ID_PREFIX)) return;
        try {
            int index = Integer.parseInt(itemId.substring(OUTLINE_ID_PREFIX.length()));
            if (index >= 0 && index < mOutlineSymbols.size()) {
                CodeOutlineProvider.Symbol symbol = mOutlineSymbols.get(index);
                jumpToPosition(symbol.line, symbol.column);
            }
        } catch (NumberFormatException ignored) {
        }
    }

    private void jumpToPosition(int lineIndex, int columnIndex) {
        if (mCodeEditor == null) return;
        int lineCount = mCodeEditor.getText().getLineCount();
        if (lineCount <= 0) return;
        int clampedLine = Math.max(0, Math.min(lineIndex, lineCount - 1));
        int maxCol = mCodeEditor.getText().getColumnCount(clampedLine);
        int clampedCol = Math.max(0, Math.min(columnIndex, maxCol));
        mCodeEditor.setSelection(clampedLine, clampedCol);
        mCodeEditor.ensurePositionVisible(clampedLine, clampedCol);
        mCodeEditor.requestFocus();
    }

    private void applyLspDiagnostics(@NonNull List<Diagnostic> diagnostics) {
        if (mCodeEditor == null) return;
        if (diagnostics.isEmpty()) {
            mCodeEditor.setDiagnostics(null);
            return;
        }
        Content text = mCodeEditor.getText();
        int lineCount = text.getLineCount();
        int textLen = text.length();
        if (lineCount <= 0 || textLen <= 0) {
            mCodeEditor.setDiagnostics(null);
            return;
        }

        List<DiagnosticRegion> regions = new ArrayList<>(diagnostics.size());
        for (int i = 0; i < diagnostics.size(); i++) {
            Diagnostic diag = diagnostics.get(i);
            if (diag == null || diag.getRange() == null) continue;
            Range range = diag.getRange();
            if (range.getStart() == null || range.getEnd() == null) continue;

            int startLine = Math.max(0, Math.min(range.getStart().getLine(), lineCount - 1));
            int startLineCols = text.getColumnCount(startLine);
            int startCol = Math.max(0, Math.min(range.getStart().getCharacter(), startLineCols));
            int endLine = Math.max(startLine, Math.min(range.getEnd().getLine(), lineCount - 1));
            int endLineCols = text.getColumnCount(endLine);
            int endCol = Math.max(0, Math.min(range.getEnd().getCharacter(), endLineCols));

            int startIdx = text.getCharIndex(startLine, startCol);
            int endIdx = text.getCharIndex(endLine, endCol);
            // Expand zero-width / EOL syntax-error ranges so Sora always draws a visible wavy underline.
            if (endIdx <= startIdx) {
                if (startCol < startLineCols) {
                    endIdx = text.getCharIndex(startLine, startLineCols);
                } else if (startLineCols > 0) {
                    startIdx = Math.max(0, startIdx - 1);
                    endIdx = Math.min(textLen, startIdx + 1);
                } else {
                    endIdx = Math.min(textLen, startIdx + 1);
                }
            }
            if (endIdx <= startIdx) continue;

            short severity;
            DiagnosticSeverity lspSev = diag.getSeverity();
            if (lspSev == null || lspSev == DiagnosticSeverity.Error) {
                severity = DiagnosticRegion.SEVERITY_ERROR;
            } else if (lspSev == DiagnosticSeverity.Warning) {
                severity = DiagnosticRegion.SEVERITY_WARNING;
            } else {
                severity = DiagnosticRegion.SEVERITY_TYPO;
            }

            String rawMsg = null;
            if (diag.getMessage() != null) {
                rawMsg = diag.getMessage().isLeft()
                        ? diag.getMessage().getLeft()
                        : (diag.getMessage().getRight() != null ? diag.getMessage().getRight().getValue() : null);
            }
            String brief = (rawMsg != null && !rawMsg.trim().isEmpty())
                    ? rawMsg.trim()
                    : "Code issue";
            StringBuilder detailBuf = new StringBuilder();
            if (diag.getSource() != null && !diag.getSource().isEmpty()) {
                detailBuf.append(diag.getSource());
            }
            if (diag.getCode() != null) {
                String codeStr = diag.getCode().isLeft()
                        ? diag.getCode().getLeft()
                        : (diag.getCode().getRight() != null ? String.valueOf(diag.getCode().getRight()) : null);
                if (codeStr != null && !codeStr.isEmpty()) {
                    if (detailBuf.length() > 0) detailBuf.append(" ");
                    detailBuf.append("(").append(codeStr).append(")");
                }
            }
            String detailed = detailBuf.length() > 0 ? detailBuf.toString() : null;
            regions.add(new DiagnosticRegion(startIdx, endIdx, severity, i,
                    new DiagnosticDetail(brief, detailed, null, null)));
        }

        if (regions.isEmpty()) {
            mCodeEditor.setDiagnostics(null);
            return;
        }
        DiagnosticsContainer container = new DiagnosticsContainer();
        container.addDiagnostics(regions);
        mCodeEditor.setDiagnostics(container);
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (hidden) {
            if (mOmniBar != null) {
                mOmniBar.collapse();
            }
        } else if (mCodeEditor != null && mFilePath != null && !mFilePath.isEmpty()) {
            applyLspDiagnostics(LanguageServerManager.getInstance().getDiagnosticsForFile(mFilePath));
            refreshOutlineFromContent(mCodeEditor.getText().toString());
        }
    }

    @Override
    public void onDestroyView() {
        mOutlineRequestSeq++;
        mOutlineDebounceHandler.removeCallbacks(mDebouncedOutlineRefresh);
        LanguageServerManager.getInstance().removeStatusListener(mLspStatusListener);
        LanguageServerManager.getInstance().removeDiagnosticsListener(mLspDiagnosticsListener);
        if (mFilePath != null && !mFilePath.isEmpty()) {
            LanguageServerManager.getInstance().notifyDocumentClosed(mFilePath);
        }
        if (mOmniBar != null) {
            mOmniBar.detach();
            mOmniBar = null;
        }
        super.onDestroyView();
    }
}
