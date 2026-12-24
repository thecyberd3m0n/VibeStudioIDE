package com.vibestudio.app.fragments;

import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.R;
import com.vibestudio.app.editor.TextMateManager;
import com.vibestudio.app.util.FontUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

import io.github.rosemoe.sora.event.ScrollEvent;
import io.github.rosemoe.sora.widget.CodeEditor;

/**
 * Shared shell of the editor-like tabs: top bar, code editor, and a transparent overlay container that
 * subclasses fill with views positioned on top of editor rows (diff hunks, conflict checkboxes).
 */
public abstract class BaseEditorFragment extends Fragment {

    protected CodeEditor mCodeEditor;
    protected TextView mTvFilePath;
    protected Button mBtnSave;
    protected ImageButton mBtnUndo;
    protected ImageButton mBtnMore;
    protected FrameLayout mFlOverlayContainer;
    protected FrameLayout mFlEditorContentWrapper;
    protected View mOmniBarView;
    protected View mEditorPathBar;
    protected View mEditorPathDivider;
    protected TextView mTvEditorContentPath;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_editor, container, false);
        mCodeEditor = view.findViewById(R.id.code_editor);
        mTvFilePath = view.findViewById(R.id.tv_file_path);
        mBtnSave = view.findViewById(R.id.btn_save);
        mBtnUndo = view.findViewById(R.id.btn_undo);
        mBtnMore = view.findViewById(R.id.btn_more);
        mFlOverlayContainer = view.findViewById(R.id.overlay_hunks_container);
        mFlEditorContentWrapper = view.findViewById(R.id.editor_content_wrapper);
        mOmniBarView = view.findViewById(R.id.editor_omni_bar);
        mEditorPathBar = view.findViewById(R.id.editor_path_bar);
        mEditorPathDivider = view.findViewById(R.id.editor_path_divider);
        mTvEditorContentPath = view.findViewById(R.id.tv_editor_content_path);
        setOmniBarContainerVisible(false);

        if (mBtnMore != null) {
            mBtnMore.setOnClickListener(this::onMoreClicked);
        }
        if (mBtnSave != null) {
            mBtnSave.setOnClickListener(v -> onPrimaryActionClicked());
        }

        if (mCodeEditor != null) {
            mCodeEditor.setColorScheme(TextMateManager.getInstance().createEditorColorScheme(getContext()));

            Typeface monoTypeface = FontUtils.getMonospaceTypeface(getContext());
            mCodeEditor.setTypefaceText(monoTypeface);
            mCodeEditor.setTypefaceLineNumber(monoTypeface);
            mCodeEditor.setWordwrap(true);
        }

        onEditorViewCreated();
        return view;
    }

    /** Called once the views are bound and the editor is themed; subclasses load their content here. */
    protected abstract void onEditorViewCreated();

    /** Shows or hides the contextual OmniBar inside the editor topbar (hidden by default). */
    protected void setOmniBarContainerVisible(boolean visible) {
        if (mOmniBarView != null) {
            mOmniBarView.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (mTvFilePath != null) {
            mTvFilePath.setVisibility(visible ? View.GONE : View.VISIBLE);
        }
        if (mEditorPathBar != null) {
            mEditorPathBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (mEditorPathDivider != null) {
            mEditorPathDivider.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    /** The top bar button that is "Save" in the file editor and "Resolve" in the conflict editor; hidden for diffs. */
    protected void onPrimaryActionClicked() {}

    protected abstract void onMoreClicked(View anchor);

    /** Re-aligns overlay views with the editor rows (called on scroll, layout and text changes). */
    protected void updateOverlayPositions() {}

    protected void setupOverlaySync() {
        if (mCodeEditor == null) return;

        mCodeEditor.subscribeEvent(ScrollEvent.class, (event, unsubscribe) -> updateOverlayPositions());
        mCodeEditor.getViewTreeObserver().addOnScrollChangedListener(this::updateOverlayPositions);
        mCodeEditor.getViewTreeObserver().addOnPreDrawListener(() -> {
            if (mCodeEditor != null) {
                updateOverlayPositions();
            }
            return true;
        });
    }

    public FrameLayout getOverlayContainer() {
        return mFlOverlayContainer;
    }

    /** Returns top Y coordinate of line (0-based text line index) in overlay container coordinate space. */
    protected int getLineTopY(int line) {
        if (mCodeEditor == null) return 0;
        int rowHeight = mCodeEditor.getRowHeight();
        if (rowHeight <= 0) rowHeight = dpToPx(20);
        if (mCodeEditor.getLayout() != null && mCodeEditor.getText() != null && line >= 0 && line < mCodeEditor.getText().getLineCount()) {
            return (int) (mCodeEditor.getCharOffsetY(line, 0) - rowHeight);
        }
        return mCodeEditor.getRowTop(line) - mCodeEditor.getOffsetY();
    }

    /** Returns total height in pixels of a range of text lines starting at firstLine with lineCount. */
    protected int getLineRangeHeight(int firstLine, int lineCount) {
        if (mCodeEditor == null || lineCount <= 0) return dpToPx(20);
        int rowHeight = mCodeEditor.getRowHeight();
        if (rowHeight <= 0) rowHeight = dpToPx(20);
        if (mCodeEditor.getLayout() != null && mCodeEditor.getText() != null) {
            int totalRows = 0;
            int totalLines = mCodeEditor.getText().getLineCount();
            for (int i = firstLine; i < firstLine + lineCount && i < totalLines; i++) {
                if (i >= 0) {
                    totalRows += mCodeEditor.getLayout().getRowCountForLine(i);
                }
            }
            return Math.max(1, totalRows) * rowHeight;
        }
        return Math.max(1, lineCount) * rowHeight;
    }

    protected int dpToPx(int dp) {
        if (getContext() == null) return dp;
        float density = getContext().getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
    }

    protected void runOnMainThread(Runnable runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run();
        } else if (getActivity() != null) {
            getActivity().runOnUiThread(runnable);
        }
    }

    public static List<String> readLinesFromFile(String filePath) {
        List<String> lines = new ArrayList<>();
        if (filePath == null) return lines;
        File file = new File(filePath);
        if (!file.exists()) return lines;

        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.endsWith("\r")) {
                    line = line.substring(0, line.length() - 1);
                }
                lines.add(line);
            }
        } catch (IOException e) {
            Log.e("BaseEditorFragment", "Error reading lines from file: " + filePath, e);
        }
        return lines;
    }

    public static boolean checkTrailingNewline(File file) {
        if (file == null || !file.exists() || !file.isFile() || file.length() == 0) return false;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(file.length() - 1);
            byte b = raf.readByte();
            return b == '\n';
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (hidden) {
            if (mCodeEditor != null) {
                mCodeEditor.clearFocus();
            }
            if (getActivity() != null) {
                View focus = getActivity().getCurrentFocus();
                if (focus != null) {
                    focus.clearFocus();
                }
            }
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        if (mCodeEditor != null) {
            mCodeEditor.clearFocus();
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        mCodeEditor = null;
        mTvFilePath = null;
        mBtnSave = null;
        mBtnUndo = null;
        mBtnMore = null;
        mFlOverlayContainer = null;
        mFlEditorContentWrapper = null;
        mOmniBarView = null;
        mEditorPathBar = null;
        mEditorPathDivider = null;
        mTvEditorContentPath = null;
    }
}
