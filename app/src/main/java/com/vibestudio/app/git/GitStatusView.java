package com.vibestudio.app.git;

import com.vibestudio.app.git.callbacks.GitCallback;
import com.vibestudio.app.git.callbacks.GitStateChangeListener;
import com.vibestudio.app.git.callbacks.OnCloseListener;
import com.vibestudio.app.git.callbacks.OnStatusUpdatedListener;
import com.vibestudio.app.git.models.GitFileStatus;
import com.vibestudio.app.git.models.GitRepositoryState;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.FileObserver;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.app.AlertDialog;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.core.graphics.drawable.RoundedBitmapDrawable;
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory;

import com.vibestudio.app.R;

import java.io.File;
import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;

import com.vibestudio.app.activity.MainActivity;
import com.vibestudio.app.fragments.ConflictEditorFragment;
import com.vibestudio.app.fragments.DiffEditorFragment;
import com.vibestudio.app.fragments.EditorFragment;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.tab.TabType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

public class GitStatusView extends LinearLayout implements GitStateChangeListener {

    private static final String TAG = "GitStatusView";

    private File mRepoDir;
    private OnCloseListener mCloseListener;
    private GitRepositoryState mLastState;
    private boolean mIsSyncing = false;
    private FileObserver mGitDirObserver;
    private final Runnable mRefreshRunnable = this::refreshStatus;

    private TextView mTvBranchName;
    private View mLlBranchSelector;
    private EditText mEtCommitMessage;
    private Button mBtnAction;
    private View mBtnGitStatus;
    private View mBtnClose;
    private LinearLayout mLlContainer;
    private View mCommitHistoryBar;
    private ImageView mIvCommitAvatar;
    private TextView mTvCommitSubject;
    private TextView mTvCommitMeta;
    private int mLastCommitRequest;
    private View mBtnBack;
    private TextView mTvTitle;
    private View mChangesPane;
    private RecyclerView mRvHistory;
    private View mBtnCommitHistory;
    private final CommitHistoryAdapter mHistoryAdapter = new CommitHistoryAdapter();
    private View mCommitPane;
    private LinearLayout mLlCommitFiles;
    private String mHistoryRef;
    private int mCommitGeneration;
    private final List<Page> mPages = new ArrayList<>(Arrays.asList(new Page(PAGE_CHANGES, null, null, null)));
    private boolean mHistoryLoading;
    private boolean mHistoryHasMore;
    private int mHistoryGeneration;
    private String mHistoryHead;
    private static final int HISTORY_PAGE_SIZE = 50;
    private static final int PAGE_CHANGES = 0;
    private static final int PAGE_HISTORY = 1;
    private static final int PAGE_COMMIT = 2;

    /** One entry of the navigation stack: the changes list, a branch's history, or one commit's changes. */
    private static final class Page {
        final int type;
        /** Git ref of the history; null for the current branch. */
        final String ref;
        /** Upper-case branch name for history titles. */
        final String label;
        final String hash;

        Page(int type, String ref, String label, String hash) {
            this.type = type;
            this.ref = ref;
            this.label = label;
            this.hash = hash;
        }
    }

    private OnStatusUpdatedListener mStatusUpdatedListener;

    public void setOnStatusUpdatedListener(OnStatusUpdatedListener listener) {
        this.mStatusUpdatedListener = listener;
    }

    public GitStatusView(@NonNull Context context) {
        super(context);
        init(context);
    }

    public GitStatusView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    private void init(Context context) {
        setOrientation(VERTICAL);
        LayoutInflater.from(context).inflate(R.layout.fragment_git_status, this, true);

        mLlBranchSelector = findViewById(R.id.ll_branch_selector);
        mTvBranchName = findViewById(R.id.tv_current_branch);
        mEtCommitMessage = findViewById(R.id.et_commit_message);
        mBtnAction = findViewById(R.id.btn_git_action);
        mBtnGitStatus = findViewById(R.id.btn_git_refresh);
        mBtnClose = findViewById(R.id.btn_git_close);
        mLlContainer = findViewById(R.id.ll_git_items_container);
        mCommitHistoryBar = findViewById(R.id.ll_commit_history_bar);
        mIvCommitAvatar = findViewById(R.id.iv_commit_avatar);
        mTvCommitSubject = findViewById(R.id.tv_commit_subject);
        mTvCommitMeta = findViewById(R.id.tv_commit_meta);
        mBtnBack = findViewById(R.id.btn_git_back);
        mTvTitle = findViewById(R.id.tv_git_title);
        mChangesPane = findViewById(R.id.ll_changes_pane);
        mRvHistory = findViewById(R.id.rv_commit_history);
        mBtnCommitHistory = findViewById(R.id.btn_commit_history);

        if (mRvHistory != null) {
            LinearLayoutManager layoutManager = new LinearLayoutManager(context);
            mRvHistory.setLayoutManager(layoutManager);
            mRvHistory.setAdapter(mHistoryAdapter);
            mRvHistory.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                    if (dy > 0 && layoutManager.findLastVisibleItemPosition() >= mHistoryAdapter.getItemCount() - 5) {
                        loadHistoryPage(false);
                    }
                }
            });
        }
        mCommitPane = findViewById(R.id.sv_commit_files);
        mLlCommitFiles = findViewById(R.id.ll_commit_files);
        mHistoryAdapter.setOnCommitClickListener(commit ->
                navigateTo(new Page(PAGE_COMMIT, null, null, commit.hash), false));
        if (mBtnCommitHistory != null) mBtnCommitHistory.setOnClickListener(v -> openHistory(null, null));
        if (mBtnBack != null) mBtnBack.setOnClickListener(v -> goBack());
        applyPage(currentPage(), false);

        if (mLlBranchSelector != null) {
            mLlBranchSelector.setOnClickListener(v -> showBranchSelectionDialog());
        }

        if (mBtnGitStatus != null) {
            mBtnGitStatus.setOnClickListener(v -> {
                if (mLastState != null && mLastState.needsSync()) {
                    syncChanges();
                } else {
                    refreshStatus();
                }
            });
        }

        if (mBtnClose != null) {
            mBtnClose.setOnClickListener(v -> {
                if (mCloseListener != null) {
                    mCloseListener.onClose();
                }
            });
        }

        View titleBar = findViewById(R.id.tv_git_title);
        if (titleBar != null && titleBar.getParent() instanceof View) {
            View headerBar = (View) titleBar.getParent();
            final float[] startY = new float[1];
            final float[] initialTransY = new float[1];
            final boolean[] isDragging = new boolean[1];

            headerBar.setOnTouchListener((v, event) -> {
                View target = (getParent() instanceof View) ? (View) getParent() : this;
                int height = target.getHeight();
                if (height <= 0 && target.getParent() instanceof View) {
                    height = ((View) target.getParent()).getHeight();
                }
                if (height <= 0) height = target.getMeasuredHeight();
                if (height <= 0) height = 1000;

                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startY[0] = event.getRawY();
                        setTranslationY(0);
                        initialTransY[0] = target.getTranslationY();
                        isDragging[0] = false;
                        return true;

                    case MotionEvent.ACTION_MOVE:
                        float dy = event.getRawY() - startY[0];
                        if (Math.abs(dy) > 10) {
                            isDragging[0] = true;
                        }
                        float targetTrans = initialTransY[0] + dy;
                        if (targetTrans < 0) targetTrans = 0;
                        if (targetTrans > height) targetTrans = height;
                        target.setTranslationY(targetTrans);
                        return true;

                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float totalDy = event.getRawY() - startY[0];
                        if (!isDragging[0] && Math.abs(totalDy) < 15) {
                            v.performClick();
                            return true;
                        }
                        float threshold = Math.max(30f, height * 0.15f);
                        if (totalDy > threshold) {
                            if (mCloseListener != null) {
                                mCloseListener.onClose();
                            } else {
                                target.animate().translationY(height).setDuration(200).start();
                            }
                        } else {
                            target.animate().translationY(0).setDuration(200).start();
                        }
                        return true;
                }
                return false;
            });
        }

        if (mBtnAction != null) {
            mBtnAction.setOnClickListener(v -> handleActionButtonClick());
        }

        View btnMore = findViewById(R.id.btn_git_more);
        if (btnMore != null) {
            btnMore.setOnClickListener(v -> {
                PopupMenu menu = new PopupMenu(
                        new ContextThemeWrapper(getContext(), android.R.style.Theme_DeviceDefault), v);
                menu.getMenu().add(0, 1, 0, "Stash Changes...");
                menu.getMenu().add(0, 2, 1, "Unstash Changes...");
                menu.getMenu().add(0, 3, 2, "Cherry-Pick Commit(s)...");
                menu.setOnMenuItemClickListener(item -> {
                    switch (item.getItemId()) {
                        case 1: showStashDialog(); break;
                        case 2: showUnstashDialog(); break;
                        default: showCherryPickDialog(); break;
                    }
                    return true;
                });
                menu.show();
            });
        }

        if (mEtCommitMessage != null) {
            mEtCommitMessage.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    updateButtonStates();
                }
                @Override public void afterTextChanged(Editable s) {}
            });
        }

        updateButtonStates();
    }

    @Override
    public void onGitStateChanged(GitRepositoryState state) {
        if (mRepoDir != null && state != null && state.repoRoot != null &&
            mRepoDir.getAbsolutePath().equals(state.repoRoot.getAbsolutePath())) {
            renderState(state);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        GitManager.getInstance().addStateChangeListener(this);
        watchGitDir();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        GitManager.getInstance().removeStateChangeListener(this);
        if (mGitDirObserver != null) mGitDirObserver.stopWatching();
        removeCallbacks(mRefreshRunnable);
    }

    /** Refreshes when HEAD, the index or a merge/rebase/cherry-pick marker changes, whoever ran the git command. */
    private void watchGitDir() {
        if (mGitDirObserver != null) mGitDirObserver.stopWatching();
        if (mRepoDir == null || !isAttachedToWindow()) return;
        mGitDirObserver = new FileObserver(new File(mRepoDir, ".git").getAbsolutePath(),
                FileObserver.CREATE | FileObserver.DELETE | FileObserver.MOVED_TO | FileObserver.MOVED_FROM | FileObserver.CLOSE_WRITE) {
            @Override
            public void onEvent(int event, String path) {
                if (path == null) return;
                removeCallbacks(mRefreshRunnable);
                postDelayed(mRefreshRunnable, 300);
            }
        };
        mGitDirObserver.startWatching();
    }

        public GitRepositoryState getLastState() {
        return mLastState;
    }

    public void setRepoDir(File repoDir) {
        if (repoDir == null) return;
        if (this.mRepoDir == null || !this.mRepoDir.getAbsolutePath().equals(repoDir.getAbsolutePath())) {
            this.mRepoDir = repoDir;
            watchGitDir();
            renderState(null);
            refreshStatus();
        }
    }

    public void setOnCloseListener(OnCloseListener listener) {
        this.mCloseListener = listener;
    }

    public void refreshStatus() {
        if (mRepoDir == null || getContext() == null) return;
        GitManager.getInstance().refreshRepositoryState(getContext(), mRepoDir, this::renderState);
    }

    public void renderState(GitRepositoryState state) {
        mLastState = state;
        post(() -> {
            if (mLlContainer == null) return;
            mLlContainer.removeAllViews();

            if (mTvBranchName != null) {
                String bName = (state != null && state.branchName != null && !state.branchName.isEmpty()) ? state.branchName : "HEAD";
                mTvBranchName.setText(bName);
            }
            if (mLlBranchSelector != null) {
                mLlBranchSelector.setAlpha(state != null && state.hasOperationInProgress() ? 0.4f : 1f);
            }

            int ahead = (state != null) ? state.ahead : 0;
            int behind = (state != null) ? state.behind : 0;
            String syncCountText = "↑" + ahead + " ↓" + behind;

            if (mBtnGitStatus instanceof TextView) {
                ((TextView) mBtnGitStatus).setText(syncCountText);
            }

            updateButtonStates();
            refreshCommitHistoryBar();

            if (state == null) {
                TextView tvErr = new TextView(getContext());
                tvErr.setText("Failed to get git status.");
                tvErr.setTextColor(Color.parseColor("#CF6679"));
                tvErr.setPadding(32, 32, 32, 32);
                mLlContainer.addView(tvErr);
                return;
            }

            renderOperationBanner(state);
            renderConflictSection(state);
            renderSection("STAGED CHANGES", state.stagedFiles, true);
            renderSection("CHANGES", state.unstagedFiles, false);

            if (mStatusUpdatedListener != null) {
                mStatusUpdatedListener.onStatusUpdated();
            }
        });
    }

    private void refreshCommitHistoryBar() {
        if (mCommitHistoryBar == null || mRepoDir == null || getContext() == null) return;
        final int request = ++mLastCommitRequest;
        GitManager.getInstance().getLastCommit(getContext(), mRepoDir, commit -> {
            if (request != mLastCommitRequest || mCommitHistoryBar == null) return;
            if (commit == null) {
                mCommitHistoryBar.setVisibility(View.GONE);
                resetToChanges();
                return;
            }
            mCommitHistoryBar.setVisibility(View.VISIBLE);
            mHistoryAdapter.setRemoteUrl(commit.remoteUrl);
            Page page = currentPage();
            if (page.type == PAGE_HISTORY && page.ref == null && !commit.hash.equals(mHistoryHead)) loadHistoryPage(true);
            mTvCommitSubject.setText(commit.subject);
            mTvCommitMeta.setText(commit.author + " · " + commit.shortHash + " · " + commit.relativeTime);
            setInitialsAvatar(commit.author);
            AvatarLoader.load(commit.email, commit.remoteUrl, commit.hash, bitmap -> {
                if (request != mLastCommitRequest || bitmap == null) return;
                RoundedBitmapDrawable avatar = RoundedBitmapDrawableFactory.create(getResources(), bitmap);
                avatar.setCircular(true);
                mIvCommitAvatar.setImageDrawable(avatar);
            });
        });
    }

    private void setInitialsAvatar(String author) {
        mIvCommitAvatar.setImageBitmap(AvatarLoader.initialsBitmap(author, dpToPx(28)));
    }

    private Page currentPage() {
        return mPages.get(mPages.size() - 1);
    }

    private View paneFor(Page page) {
        switch (page.type) {
            case PAGE_HISTORY: return mRvHistory;
            case PAGE_COMMIT: return mCommitPane;
            default: return mChangesPane;
        }
    }

    private String titleFor(Page page) {
        switch (page.type) {
            case PAGE_HISTORY: return (page.ref == null ? "CURRENT" : page.label) + " / HISTORY";
            case PAGE_COMMIT: return "CHANGES / " + page.hash.substring(0, Math.min(7, page.hash.length())).toUpperCase();
            default: return "CHANGES / CURRENT";
        }
    }

    /** Opens a branch's history on top of the changes view; a null ref is the current branch. */
    private void openHistory(String ref, String label) {
        if (mRvHistory == null || mChangesPane == null) return;
        Page top = currentPage();
        boolean sameHistory = top.type == PAGE_HISTORY && Objects.equals(top.ref, ref);
        if (sameHistory) return;
        navigateTo(new Page(PAGE_HISTORY, ref, label, null), true);
    }

    /** @param fromRoot true to drop everything above the changes view first, instead of stacking on the current page */
    private void navigateTo(Page page, boolean fromRoot) {
        View from = paneFor(currentPage());
        if (fromRoot) {
            while (mPages.size() > 1) mPages.remove(mPages.size() - 1);
        }
        mPages.add(page);
        applyPage(page, true);
        View to = paneFor(page);
        if (from != to) slidePanes(from, to, true);
    }

    private void goBack() {
        if (mPages.size() <= 1) return;
        View from = paneFor(currentPage());
        mPages.remove(mPages.size() - 1);
        Page page = currentPage();
        applyPage(page, false);
        slidePanes(from, paneFor(page), false);
    }

    private void resetToChanges() {
        if (mPages.size() <= 1) return;
        View from = paneFor(currentPage());
        while (mPages.size() > 1) mPages.remove(mPages.size() - 1);
        applyPage(currentPage(), false);
        slidePanes(from, mChangesPane, false);
    }

    /** Updates the header for a page; {@code load} fetches its data (going back keeps what was already loaded). */
    private void applyPage(Page page, boolean load) {
        if (mTvTitle != null) mTvTitle.setText(titleFor(page));
        if (mBtnBack != null) mBtnBack.setVisibility(mPages.size() > 1 ? View.VISIBLE : View.GONE);
        if (!load) return;
        if (page.type == PAGE_HISTORY) {
            mHistoryRef = page.ref;
            loadHistoryPage(true);
        } else if (page.type == PAGE_COMMIT) {
            loadCommitFiles(page.hash);
        }
    }

    /** Moves {@code outgoing} off screen and {@code incoming} in; forward navigation pushes from the right. */
    private void slidePanes(View outgoing, View incoming, boolean forward) {
        if (outgoing == null || incoming == null || outgoing == incoming) return;
        int width = ((View) outgoing.getParent()).getWidth();
        if (width == 0) {
            outgoing.setVisibility(View.GONE);
            incoming.setVisibility(View.VISIBLE);
            return;
        }
        float sign = forward ? 1f : -1f;
        incoming.animate().cancel();
        outgoing.animate().cancel();
        incoming.setTranslationX(sign * width);
        incoming.setVisibility(View.VISIBLE);
        incoming.animate().translationX(0).setDuration(220).start();
        outgoing.animate().translationX(-sign * width).setDuration(220).withEndAction(() -> {
            outgoing.setVisibility(View.GONE);
            outgoing.setTranslationX(0);
        }).start();
    }

    private void loadHistoryPage(boolean reset) {
        if (mRepoDir == null || getContext() == null) return;
        if (reset) {
            mHistoryGeneration++;
            mHistoryLoading = false;
            mHistoryHasMore = true;
            mHistoryAdapter.clear();
        } else if (mHistoryLoading || !mHistoryHasMore) {
            return;
        }
        mHistoryLoading = true;
        final int generation = mHistoryGeneration;
        GitManager.getInstance().getCommitLog(getContext(), mRepoDir, mHistoryRef, mHistoryAdapter.getItemCount(), HISTORY_PAGE_SIZE,
                (success, commits) -> {
                    if (generation != mHistoryGeneration) return;
                    mHistoryLoading = false;
                    if (!success) {
                        mHistoryHasMore = false;
                        Toast.makeText(getContext(), "Failed to load history", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (reset && !commits.isEmpty()) mHistoryHead = commits.get(0).hash;
                    mHistoryHasMore = commits.size() >= HISTORY_PAGE_SIZE;
                    mHistoryAdapter.append(commits);
                });
    }

    private void loadCommitFiles(String hash) {
        if (mRepoDir == null || getContext() == null || mLlCommitFiles == null) return;
        final int generation = ++mCommitGeneration;
        mLlCommitFiles.removeAllViews();
        GitManager.getInstance().getCommitFiles(getContext(), mRepoDir, hash, (success, files) -> {
            if (generation != mCommitGeneration) return;
            if (!success) {
                Toast.makeText(getContext(), "Failed to load commit changes", Toast.LENGTH_SHORT).show();
                return;
            }
            renderCommitFiles(hash, files);
        });
    }

    private void renderCommitFiles(String hash, List<GitFileStatus> files) {
        mLlCommitFiles.removeAllViews();
        TextView sectionTitle = new TextView(getContext());
        sectionTitle.setText("CHANGES (" + files.size() + ")");
        sectionTitle.setTextColor(Color.parseColor("#A0A0B0"));
        sectionTitle.setTextSize(11);
        sectionTitle.setTypeface(null, Typeface.BOLD);
        sectionTitle.setPadding(dpToPx(16), dpToPx(12), dpToPx(16), dpToPx(4));
        mLlCommitFiles.addView(sectionTitle);

        for (GitFileStatus file : files) {
            LinearLayout row = createFileRow(file);
            row.setOnClickListener(v -> openCommitFileDiff(hash, file));
            mLlCommitFiles.addView(row);
        }
    }

    /** Diffs a file between the commit's first parent and the commit itself. */
    private void openCommitFileDiff(String hash, GitFileStatus file) {
        if (mRepoDir == null || getContext() == null || file.filePath == null) return;
        String name = new File(file.filePath).getName();
        File before;
        File after;
        try {
            before = File.createTempFile("git_parent_", "_" + name, getContext().getCacheDir());
            after = File.createTempFile("git_commit_", "_" + name, getContext().getCacheDir());
        } catch (IOException e) {
            Toast.makeText(getContext(), "Cannot open diff: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            return;
        }
        before.deleteOnExit();
        after.deleteOnExit();
        boolean added = "A".equals(file.status);
        boolean deleted = "D".equals(file.status);
        fetchRevision(hash + "^", file.filePath, added, beforeText -> writeText(before, beforeText,
                () -> fetchRevision(hash, file.filePath, deleted, afterText -> writeText(after, afterText,
                        () -> openDiffView(before.getAbsolutePath(), after.getAbsolutePath(),
                        DiffEditorFragment.Mode.HISTORICAL,
                        "Diff: " + name + " @ " + hash.substring(0, Math.min(7, hash.length())))))));
    }

    private interface TextConsumer {
        void accept(String text);
    }

    /** Delivers the file content at a revision on the main thread; empty when skipped or missing there. */
    private void fetchRevision(String rev, String path, boolean skip, TextConsumer consumer) {
        if (skip) {
            consumer.accept("");
            return;
        }
        GitManager.getInstance().getFileAtRevision(getContext(), mRepoDir, rev, path,
                (success, output) -> post(() -> consumer.accept(success && output != null ? output : "")));
    }

    private void writeText(File file, String text, Runnable next) {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(file))) {
            writer.write(text);
        } catch (IOException ignored) {}
        next.run();
    }

    /** Branch switching and cherry-picking make no sense while a merge, rebase or cherry-pick is stopped midway. */
    private boolean blockedByOperation() {
        if (mLastState == null || !mLastState.hasOperationInProgress()) return false;
        Toast.makeText(getContext(), "Finish or abort the " + mLastState.operationInProgress + " first", Toast.LENGTH_SHORT).show();
        return true;
    }

    private void showBranchSelectionDialog() {
        if (mRepoDir == null || getContext() == null) return;
        if (blockedByOperation()) return;

        Toast.makeText(getContext(), "Fetching branches...", Toast.LENGTH_SHORT).show();

        GitManager.getInstance().fetchBranches(getContext(), mRepoDir, (success, rawBranches) -> {
            post(() -> {
                if (!success || rawBranches == null) {
                    Toast.makeText(getContext(), "Failed to list branches.", Toast.LENGTH_SHORT).show();
                    return;
                }

                String currentBranch = (mLastState != null && mLastState.branchName != null) ? mLastState.branchName : "";

                LinearLayout dialogLayout = new LinearLayout(getContext());
                dialogLayout.setOrientation(LinearLayout.VERTICAL);
                dialogLayout.setPadding(dpToPx(16), dpToPx(8), dpToPx(16), dpToPx(8));

                EditText searchBox = new EditText(getContext());
                searchBox.setHint("Search branches...");
                searchBox.setTextSize(13);
                searchBox.setBackgroundColor(Color.parseColor("#22222E"));
                searchBox.setTextColor(Color.WHITE);
                searchBox.setHintTextColor(Color.parseColor("#606070"));
                searchBox.setPadding(dpToPx(12), dpToPx(8), dpToPx(12), dpToPx(8));
                dialogLayout.addView(searchBox);

                ListView listView = new ListView(getContext());
                listView.setLayoutParams(new LayoutParams(
                        LayoutParams.MATCH_PARENT, dpToPx(320)));

                List<String> displayItems = new ArrayList<>();
                List<String> branchValues = new ArrayList<>();

                Runnable updateList = () -> {
                    String filter = searchBox.getText().toString().trim().toLowerCase();
                    displayItems.clear();
                    branchValues.clear();

                    if (filter.isEmpty()) {
                        displayItems.add("+ Create New Branch...");
                        branchValues.add("__CREATE_NEW__");
                    }

                    for (String b : rawBranches) {
                        if (filter.isEmpty() || b.toLowerCase().contains(filter)) {
                            if (b.equals(currentBranch)) {
                                displayItems.add("✓ " + b + " (current)");
                            } else {
                                displayItems.add(b);
                            }
                            branchValues.add(b);
                        }
                    }
                };

                updateList.run();

                ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                        getContext(), android.R.layout.simple_list_item_1, displayItems) {
                    @NonNull
                    @Override
                    public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                        TextView tv = (TextView) super.getView(position, convertView, parent);
                        tv.setTextColor(Color.parseColor("#E0E0E0"));
                        tv.setTextSize(13);
                        tv.setPadding(dpToPx(12), dpToPx(10), dpToPx(12), dpToPx(10));
                        return tv;
                    }
                };

                listView.setAdapter(adapter);
                dialogLayout.addView(listView);

                searchBox.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                        updateList.run();
                        adapter.notifyDataSetChanged();
                    }
                    @Override public void afterTextChanged(Editable s) {}
                });

                AlertDialog dialog = new AlertDialog.Builder(getContext())
                        .setTitle("Git Branches (" + rawBranches.size() + ")")
                        .setView(dialogLayout)
                        .setNegativeButton("Cancel", null)
                        .create();

                listView.setOnItemClickListener((parent, view, position, id) -> {
                    dialog.dismiss();
                    String selectedVal = branchValues.get(position);
                    if ("__CREATE_NEW__".equals(selectedVal)) {
                        showCreateBranchDialog();
                    } else {
                        showBranchActionMenu(selectedVal, currentBranch);
                    }
                });

                dialog.show();
            });
        });
    }

    private void deleteBranch(String name, boolean force) {
        GitManager.getInstance().deleteBranch(getContext(), mRepoDir, name, force, (success, output) -> post(() -> {
            if (success) {
                Toast.makeText(getContext(), "Deleted branch " + name, Toast.LENGTH_SHORT).show();
            } else if (!force && output != null && output.contains("not fully merged")) {
                new AlertDialog.Builder(getContext())
                        .setTitle("Force delete " + name + "?")
                        .setMessage("This branch has commits that are not merged anywhere. They will be hard to recover.")
                        .setPositiveButton("Force delete", (dialog, which) -> deleteBranch(name, true))
                        .setNegativeButton("Cancel", null)
                        .show();
            } else {
                Toast.makeText(getContext(), "Action failed: " + output, Toast.LENGTH_LONG).show();
            }
        }));
    }

    private void showCreateBranchDialog() {
        if (mRepoDir == null || getContext() == null) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
        builder.setTitle("Create New Branch");

        final EditText input = new EditText(getContext());
        input.setHint("Branch name");
        input.setPadding(32, 24, 32, 24);
        builder.setView(input);

        builder.setPositiveButton("Create & Checkout", (dialog, which) -> {
            String newBranch = input.getText().toString().trim();
            if (!newBranch.isEmpty()) {
                GitManager.getInstance().createAndCheckoutBranch(getContext(), mRepoDir, newBranch,
                        handleGitResult("Created and switched to " + newBranch, this::showCreateBranchDialog));
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    /** @param branchRef a local branch name, or "remote/<remote>/<branch>" for a remote-tracking branch */
    private void showBranchActionMenu(String branchRef, String currentBranch) {
        if (mRepoDir == null || getContext() == null) return;

        boolean isRemote = branchRef.startsWith("remote/");
        String targetBranch = isRemote ? branchRef.substring("remote/".length()) : branchRef;
        boolean isCurrent = targetBranch.equals(currentBranch);

        List<String> actions = new ArrayList<>(Arrays.asList(
                "View History",
                "Checkout",
                "Merge to Current (" + currentBranch + ")",
                "Rebase Current onto " + targetBranch));
        if (!isRemote && !isCurrent) actions.add("Delete Branch");

        new AlertDialog.Builder(getContext())
                .setTitle("Branch: " + targetBranch)
                .setItems(actions.toArray(new String[0]), (dialog, which) -> {
                    switch (which) {
                        case 0: // View History
                            openHistory(isCurrent ? null : targetBranch, targetBranch.toUpperCase());
                            break;

                        case 1: // Checkout
                            if (isCurrent) {
                                Toast.makeText(getContext(), "Already on " + targetBranch, Toast.LENGTH_SHORT).show();
                            } else {
                                String localName = isRemote ? targetBranch.substring(targetBranch.indexOf('/') + 1) : targetBranch;
                                GitCallback result = handleGitResult("Switched to branch " + localName,
                                        () -> showBranchActionMenu(branchRef, currentBranch));
                                if (isRemote) {
                                    GitManager.getInstance().checkoutRemoteBranch(getContext(), mRepoDir, targetBranch, result);
                                } else {
                                    GitManager.getInstance().checkoutBranch(getContext(), mRepoDir, targetBranch, result);
                                }
                            }
                            break;

                        case 2: // Merge
                            if (isCurrent) {
                                Toast.makeText(getContext(), "Cannot merge branch into itself", Toast.LENGTH_SHORT).show();
                            } else {
                                GitManager.getInstance().mergeBranch(getContext(), mRepoDir, targetBranch,
                                        handleGitResult("Merged " + targetBranch + " into " + currentBranch, () -> showBranchActionMenu(branchRef, currentBranch)));
                            }
                            break;

                        case 3: // Rebase
                            if (isCurrent) {
                                Toast.makeText(getContext(), "Cannot rebase branch onto itself", Toast.LENGTH_SHORT).show();
                            } else {
                                GitManager.getInstance().rebaseBranch(getContext(), mRepoDir, targetBranch,
                                        handleGitResult("Rebased onto " + targetBranch, () -> showBranchActionMenu(branchRef, currentBranch)));
                            }
                            break;

                        case 4: // Delete (only offered for a local branch that is not checked out)
                            confirm("Delete branch " + targetBranch + "?",
                                    "The branch will be removed. Git only allows this if it is fully merged.", "Delete",
                                    () -> deleteBranch(targetBranch, false));
                            break;
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showStashDialog() {
        if (mRepoDir == null || getContext() == null || blockedByOperation()) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
        builder.setTitle("Stash Changes");

        final EditText input = new EditText(getContext());
        input.setHint("Stash name (optional)");
        input.setPadding(32, 24, 32, 24);
        builder.setView(input);

        builder.setPositiveButton("Stash", (dialog, which) -> {
            String name = input.getText().toString().trim();
            GitManager.getInstance().stashPush(getContext(), mRepoDir, name, (success, output) -> {
                boolean nothingToStash = success && output != null && output.contains("No local changes to save");
                if (nothingToStash) {
                    post(() -> Toast.makeText(getContext(), "No local changes to stash", Toast.LENGTH_SHORT).show());
                } else {
                    handleGitResult("Changes stashed", this::showStashDialog).onResult(success, output);
                }
            });
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    private void showUnstashDialog() {
        if (mRepoDir == null || getContext() == null || blockedByOperation()) return;

        GitManager.getInstance().stashList(getContext(), mRepoDir, (success, output) -> post(() -> {
            List<String> refs = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            if (success && output != null) {
                for (String line : output.split("\n")) {
                    String trimmed = line.trim();
                    if (trimmed.matches("^stash@\\{\\d+\\}:.*")) {
                        int colon = trimmed.indexOf(':');
                        refs.add(trimmed.substring(0, colon));
                        labels.add(trimmed);
                    }
                }
            }
            if (refs.isEmpty()) {
                Toast.makeText(getContext(), success ? "No stashes found" : "Action failed: " + output, Toast.LENGTH_SHORT).show();
                return;
            }
            new AlertDialog.Builder(getContext())
                    .setTitle("Unstash Changes (" + refs.size() + ")")
                    .setItems(labels.toArray(new String[0]), (dialog, which) -> showStashActionMenu(refs.get(which), labels.get(which)))
                    .setNegativeButton("Cancel", null)
                    .show();
        }));
    }

    private void showStashActionMenu(String stashRef, String label) {
        String[] actions = {"Pop (apply and remove)", "Apply (keep stash)", "Drop (delete stash)"};
        new AlertDialog.Builder(getContext())
                .setTitle(label)
                .setItems(actions, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            GitManager.getInstance().stashAction(getContext(), mRepoDir, "pop", stashRef,
                                    handleGitResult("Stash applied and removed", this::showUnstashDialog));
                            break;
                        case 1:
                            GitManager.getInstance().stashAction(getContext(), mRepoDir, "apply", stashRef,
                                    handleGitResult("Stash applied", this::showUnstashDialog));
                            break;
                        case 2:
                            confirm("Drop " + stashRef + "?", "The stashed changes will be deleted.", "Drop",
                                    () -> GitManager.getInstance().stashAction(getContext(), mRepoDir, "drop", stashRef,
                                            handleGitResult("Stash dropped", this::showUnstashDialog)));
                            break;
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showCherryPickDialog() {
        if (mRepoDir == null || getContext() == null || blockedByOperation()) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
        builder.setTitle("Cherry-Pick Commit");

        final EditText input = new EditText(getContext());
        input.setHint("Commit SHA or range (A..B)");
        input.setPadding(32, 24, 32, 24);
        builder.setView(input);

        builder.setPositiveButton("Cherry-Pick", (dialog, which) -> {
            String hash = input.getText().toString().trim();
            if (!hash.isEmpty()) {
                GitManager.getInstance().cherryPickCommit(getContext(), mRepoDir, hash,
                        handleGitResult("Cherry-picked commit " + hash, this::showCherryPickDialog));
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    private GitCallback handleGitResult(String successMsg, Runnable retryAction) {
        return (success, output) -> post(() -> {
            if (success) {
                Toast.makeText(getContext(), successMsg, Toast.LENGTH_SHORT).show();
            } else if (GitManager.isMergeConflictOutput(output)) {
                Toast.makeText(getContext(), "Conflicts found. Resolve them, then continue or abort.", Toast.LENGTH_LONG).show();
            } else if (GitManager.isAuthorIdentityError(output)) {
                showGitCredentialsDialog(retryAction);
            } else {
                Toast.makeText(getContext(), "Action failed: " + output, Toast.LENGTH_LONG).show();
            }
            refreshStatus();
        });
    }

    private void renderOperationBanner(GitRepositoryState state) {
        if (!state.hasOperationInProgress()) return;
        String operation = state.operationInProgress;
        boolean conflicts = state.hasConflicts();

        LinearLayout banner = new LinearLayout(getContext());
        banner.setOrientation(VERTICAL);
        banner.setBackgroundColor(Color.parseColor(conflicts ? "#3B2326" : "#2B2A1E"));
        banner.setPadding(dpToPx(16), dpToPx(12), dpToPx(16), dpToPx(12));

        TextView title = new TextView(getContext());
        title.setText((conflicts ? "⚠ " : "") + capitalize(operation) + " in progress"
                + (conflicts ? " - " + state.conflictedFiles.size() + " conflicted file(s)" : " - no conflicts left"));
        title.setTextColor(Color.parseColor(conflicts ? "#F14C4C" : "#E2C08D"));
        title.setTextSize(13);
        title.setTypeface(null, Typeface.BOLD);
        banner.addView(title);

        TextView hint = new TextView(getContext());
        hint.setText(conflicts
                ? "Tap a file to choose ours or theirs for each conflict, then press Resolve."
                : "All conflicts are staged. Continue to finish the " + operation + ".");
        hint.setTextColor(Color.parseColor("#C0C0D0"));
        hint.setTextSize(12);
        hint.setPadding(0, dpToPx(4), 0, dpToPx(8));
        banner.addView(hint);

        LinearLayout buttons = new LinearLayout(getContext());
        buttons.setOrientation(HORIZONTAL);

        Button btnAbort = new Button(getContext());
        btnAbort.setText("Abort " + operation);
        btnAbort.setTextSize(12);
        btnAbort.setOnClickListener(v -> confirm("Abort " + operation,
                "This discards the " + operation + " and restores the state from before it started.", "Abort",
                () -> GitManager.getInstance().abortOperation(getContext(), mRepoDir, operation,
                        handleGitResult(capitalize(operation) + " aborted", null))));
        buttons.addView(btnAbort, new LayoutParams(0, dpToPx(40), 1f));

        // Skipping is what resolves a commit that became empty or that you no longer want; merges have no such step.
        if (!"merge".equals(operation)) {
            Button btnSkip = new Button(getContext());
            btnSkip.setText("Skip");
            btnSkip.setTextSize(12);
            btnSkip.setOnClickListener(v -> confirm("Skip this commit?",
                    "The commit being applied is dropped from the " + operation + ", along with any conflict fixes made for it.", "Skip",
                    () -> GitManager.getInstance().skipOperation(getContext(), mRepoDir, operation,
                            handleGitResult("Skipped commit", null))));
            LayoutParams skipParams = new LayoutParams(0, dpToPx(40), 1f);
            skipParams.setMarginStart(dpToPx(8));
            buttons.addView(btnSkip, skipParams);
        }

        Button btnContinue = new Button(getContext());
        btnContinue.setText("Continue");
        btnContinue.setTextSize(12);
        btnContinue.setEnabled(!conflicts);
        btnContinue.setOnClickListener(v -> continueOperation(operation));
        LayoutParams continueParams = new LayoutParams(0, dpToPx(40), 1f);
        continueParams.setMarginStart(dpToPx(8));
        buttons.addView(btnContinue, continueParams);

        banner.addView(buttons);
        mLlContainer.addView(banner);
    }

    private void renderConflictSection(GitRepositoryState state) {
        if (!state.hasConflicts()) return;

        TextView sectionTitle = new TextView(getContext());
        sectionTitle.setText("MERGE CONFLICTS (" + state.conflictedFiles.size() + ")");
        sectionTitle.setTextColor(Color.parseColor("#F14C4C"));
        sectionTitle.setTextSize(11);
        sectionTitle.setTypeface(null, Typeface.BOLD);
        sectionTitle.setPadding(dpToPx(16), dpToPx(12), dpToPx(16), dpToPx(4));
        mLlContainer.addView(sectionTitle);

        for (GitFileStatus file : state.conflictedFiles) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dpToPx(16), dpToPx(8), dpToPx(16), dpToPx(8));

            TextView tvStatus = new TextView(getContext());
            tvStatus.setText(file.status);
            tvStatus.setTextSize(12);
            tvStatus.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            tvStatus.setTextColor(Color.parseColor("#F14C4C"));
            row.addView(tvStatus, new LayoutParams(dpToPx(28), WRAP_CONTENT));

            TextView tvPath = new TextView(getContext());
            tvPath.setText(file.filePath);
            tvPath.setTextColor(Color.parseColor("#E0E0E0"));
            tvPath.setTextSize(13);
            tvPath.setSingleLine(true);
            tvPath.setEllipsize(TextUtils.TruncateAt.END);
            LayoutParams pathParams = new LayoutParams(0, WRAP_CONTENT, 1.0f);
            pathParams.setMarginStart(dpToPx(12));
            row.addView(tvPath, pathParams);

            TextView btnResolve = new TextView(getContext());
            btnResolve.setText("Resolve ›");
            btnResolve.setTextColor(Color.parseColor("#82AAFF"));
            btnResolve.setTextSize(12);
            btnResolve.setTypeface(null, Typeface.BOLD);
            btnResolve.setPadding(dpToPx(12), dpToPx(8), dpToPx(12), dpToPx(8));
            row.addView(btnResolve);

            row.setOnClickListener(v -> {
                File full = new File(mRepoDir, file.filePath);
                // Delete/modify conflicts have no markers to resolve; those open as a plain file.
                boolean hasMarkers = false;
                if (full.isFile() && full.length() < 2L * 1024 * 1024) {
                    try {
                        hasMarkers = ConflictParser.hasConflictMarkers(
                                new String(Files.readAllBytes(full.toPath()), StandardCharsets.UTF_8));
                    } catch (IOException ignored) {}
                }
                if (!hasMarkers) {
                    openFileInEditor(full.getAbsolutePath());
                } else if (getContext() instanceof MainActivity) {
                    ((MainActivity) getContext()).openConflictInEditor(mRepoDir, file.filePath);
                } else {
                    TabManager.getInstance().openTab(TabType.EDITOR, "Conflict: " + full.getName(),
                            ConflictEditorFragment.newInstance(mRepoDir, file.filePath));
                }
            });
            mLlContainer.addView(row);
        }
    }

    private void confirm(String title, String message, String positiveLabel, Runnable action) {
        new AlertDialog.Builder(getContext())
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(positiveLabel, (dialog, which) -> action.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void continueOperation(String operation) {
        if (mRepoDir == null || getContext() == null) return;
        GitManager.getInstance().continueOperation(getContext(), mRepoDir, operation,
                handleGitResult(capitalize(operation) + " completed", () -> continueOperation(operation)));
    }

    private static String capitalize(String s) {
        return s == null || s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private void updateButtonStates() {
        boolean hasStaged = mLastState != null && mLastState.hasStagedChanges();
        boolean hasChanges = mLastState != null && mLastState.hasChanges();
        boolean hasCommitMessage = mEtCommitMessage != null && !mEtCommitMessage.getText().toString().trim().isEmpty();
        boolean needsSync = mLastState != null && mLastState.needsSync();

        // Sync makes no sense while an operation is stopped midway, even when nothing is left to resolve.
        String blockedText = null;
        if (mLastState != null && mLastState.hasConflicts()) {
            blockedText = "Resolve " + mLastState.conflictedFiles.size() + " conflict(s) first";
        } else if (mLastState != null && mLastState.hasOperationInProgress() && !hasChanges) {
            blockedText = capitalize(mLastState.operationInProgress) + " in progress";
        }

        if (mBtnAction != null && mIsSyncing) {
            mBtnAction.setText("Syncing...");
            mBtnAction.setBackgroundColor(Color.parseColor("#3A3A4A"));
            mBtnAction.setEnabled(false);
            mBtnAction.setAlpha(0.5f);
        } else if (mBtnAction != null && blockedText != null) {
            mBtnAction.setText(blockedText);
            mBtnAction.setBackgroundColor(Color.parseColor("#3A3A4A"));
            mBtnAction.setEnabled(false);
            mBtnAction.setAlpha(0.5f);
        } else if (mBtnAction != null) {
            if (!hasChanges) {
                String syncText = "Sync Changes";
                if (mLastState != null && (mLastState.ahead > 0 || mLastState.behind > 0)) {
                    StringBuilder sb = new StringBuilder("Sync Changes (");
                    if (mLastState.ahead > 0) sb.append("↑").append(mLastState.ahead);
                    if (mLastState.behind > 0) {
                        if (mLastState.ahead > 0) sb.append(" ");
                        sb.append("↓").append(mLastState.behind);
                    }
                    sb.append(")");
                    syncText = sb.toString();
                }
                mBtnAction.setText(syncText);
                if (needsSync) {
                    mBtnAction.setBackgroundColor(Color.parseColor("#0E639C"));
                    mBtnAction.setEnabled(true);
                    mBtnAction.setAlpha(1.0f);
                } else {
                    mBtnAction.setBackgroundColor(Color.parseColor("#3A3A4A"));
                    mBtnAction.setEnabled(false);
                    mBtnAction.setAlpha(0.5f);
                }
            } else {
                mBtnAction.setText("Commit");
                boolean canCommit = hasStaged && hasCommitMessage;
                if (canCommit) {
                    mBtnAction.setBackgroundColor(Color.parseColor("#0E639C"));
                    mBtnAction.setEnabled(true);
                    mBtnAction.setAlpha(1.0f);
                } else {
                    mBtnAction.setBackgroundColor(Color.parseColor("#3A3A4A"));
                    mBtnAction.setEnabled(false);
                    mBtnAction.setAlpha(0.5f);
                }
            }
        }
    }

    private void handleActionButtonClick() {
        boolean hasStaged = mLastState != null && mLastState.hasStagedChanges();
        boolean hasCommitMessage = mEtCommitMessage != null && !mEtCommitMessage.getText().toString().trim().isEmpty();
        boolean needsSync = mLastState != null && mLastState.needsSync();

        if (hasStaged && hasCommitMessage) {
            executeCommit();
        } else if (needsSync) {
            syncChanges();
        }
    }

    /** A changed-file row (status, path, +/- counts) without click handling or buttons. */
    private LinearLayout createFileRow(GitFileStatus file) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dpToPx(16), dpToPx(8), dpToPx(16), dpToPx(8));

        TypedValue outValueRow = new TypedValue();
        if (getContext() != null && getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, outValueRow, true)) {
            row.setBackgroundResource(outValueRow.resourceId);
        }

        TextView tvStatus = new TextView(getContext());
        tvStatus.setText(file.status);
        tvStatus.setTextSize(12);
        tvStatus.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvStatus.setGravity(Gravity.CENTER);

        int statusColor = Color.parseColor("#CCCCCC");
        if (file.status.contains("M")) statusColor = Color.parseColor("#E2C08D");
        else if (file.status.contains("A") || file.status.contains("?")) statusColor = Color.parseColor("#73C991");
        else if (file.status.contains("D")) statusColor = Color.parseColor("#F14C4C");
        tvStatus.setTextColor(statusColor);

        LayoutParams statusParams = new LayoutParams(dpToPx(24), WRAP_CONTENT);
        row.addView(tvStatus, statusParams);

        TextView tvPath = new TextView(getContext());
        tvPath.setText(file.filePath);
        tvPath.setTextColor(Color.parseColor("#E0E0E0"));
        tvPath.setTextSize(13);
        tvPath.setSingleLine(true);
        tvPath.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams pathParams = new LayoutParams(0, WRAP_CONTENT, 1.0f);
        pathParams.setMarginStart(dpToPx(12));
        row.addView(tvPath, pathParams);

        if (file.additions > 0 || file.deletions > 0) {
            TextView tvDiff = new TextView(getContext());
            String diffStr = "+" + file.additions + " -" + file.deletions;
            tvDiff.setText(diffStr);
            tvDiff.setTextSize(11);
            tvDiff.setTextColor(Color.parseColor("#808090"));
            tvDiff.setPadding(0, 0, dpToPx(8), 0);
            row.addView(tvDiff);
        }

        return row;
    }

    private void renderSection(String title, List<GitFileStatus> files, boolean isStaged) {
        if (files == null || files.isEmpty()) return;

        TextView sectionTitle = new TextView(getContext());
        sectionTitle.setText(title + " (" + files.size() + ")");
        sectionTitle.setTextColor(Color.parseColor("#A0A0B0"));
        sectionTitle.setTextSize(11);
        sectionTitle.setTypeface(null, Typeface.BOLD);
        LinearLayout header = new LinearLayout(getContext());
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dpToPx(16), dpToPx(12), dpToPx(16), dpToPx(4));
        header.addView(sectionTitle, new LayoutParams(0, WRAP_CONTENT, 1.0f));

        TextView btnAll = new TextView(getContext());
        btnAll.setText(isStaged ? "−" : "+");
        btnAll.setTextColor(Color.parseColor("#82AAFF"));
        btnAll.setTextSize(18);
        btnAll.setTypeface(null, Typeface.BOLD);
        btnAll.setPadding(16, 0, 16, 0);
        btnAll.setClickable(true);
        btnAll.setFocusable(true);
        btnAll.setContentDescription(isStaged ? "Unstage all changes" : "Stage all changes");
        TypedValue outValueHeaderBtn = new TypedValue();
        if (getContext() != null && getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValueHeaderBtn, true)) {
            btnAll.setBackgroundResource(outValueHeaderBtn.resourceId);
        }
        btnAll.setOnClickListener(v -> {
            if (isStaged) {
                GitManager.getInstance().unstageAll(getContext(), mRepoDir, (success, output) -> refreshStatus());
            } else {
                GitManager.getInstance().stageAll(getContext(), mRepoDir, (success, output) -> refreshStatus());
            }
        });
        if (!isStaged) {
            ImageButton btnRevertAll = new ImageButton(getContext());
            btnRevertAll.setImageResource(R.drawable.ic_undo);
            btnRevertAll.setColorFilter(Color.parseColor("#CF6679"));
            btnRevertAll.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
            TypedValue outValueHeaderRevert = new TypedValue();
            if (getContext() != null && getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValueHeaderRevert, true)) {
                btnRevertAll.setBackgroundResource(outValueHeaderRevert.resourceId);
            } else {
                btnRevertAll.setBackgroundResource(android.R.color.transparent);
            }
            btnRevertAll.setPadding(dpToPx(4), dpToPx(4), dpToPx(4), dpToPx(4));
            int iconSize = dpToPx(28);
            LayoutParams revertParams = new LayoutParams(iconSize, iconSize);
            revertParams.setMarginEnd(dpToPx(8));
            btnRevertAll.setLayoutParams(revertParams);
            btnRevertAll.setContentDescription("Revert all changes");
            btnRevertAll.setOnClickListener(v -> showRevertAllDialog());
            header.addView(btnRevertAll);
        }
        header.addView(btnAll);
        mLlContainer.addView(header);

        for (GitFileStatus file : files) {
            LinearLayout row = createFileRow(file);

            row.setOnClickListener(v -> {
                if (mRepoDir == null || file.filePath == null) return;
                File fullFile = new File(mRepoDir, file.filePath);
                if ("A".equals(file.status) || "??".equals(file.status) || "?".equals(file.status)) {
                    try {
                        File emptyTemp = File.createTempFile("git_empty_", "_" + fullFile.getName(), getContext().getCacheDir());
                        emptyTemp.deleteOnExit();
                        openDiffView(emptyTemp.getAbsolutePath(), fullFile.getAbsolutePath());
                    } catch (IOException e) {
                        openFileInEditor(fullFile.getAbsolutePath());
                    }
                } else if ("D".equals(file.status)) {
                    try {
                        File tempHeadFile = File.createTempFile("git_head_", "_" + fullFile.getName(), getContext().getCacheDir());
                        tempHeadFile.deleteOnExit();
                        File emptyTemp = File.createTempFile("git_empty_", "_" + fullFile.getName(), getContext().getCacheDir());
                        emptyTemp.deleteOnExit();
                        GitManager.getInstance().getFileAtHead(getContext(), mRepoDir, file.filePath, (success, output) -> {
                            post(() -> {
                                try (BufferedWriter writer = new BufferedWriter(new FileWriter(tempHeadFile))) {
                                    writer.write(success && output != null ? output : "");
                                } catch (IOException ignored) {}
                                openDiffView(tempHeadFile.getAbsolutePath(), emptyTemp.getAbsolutePath());
                            });
                        });
                    } catch (IOException e) {
                        openFileInEditor(fullFile.getAbsolutePath());
                    }
                } else {
                    try {
                        File tempHeadFile = File.createTempFile("git_head_", "_" + fullFile.getName(), getContext().getCacheDir());
                        tempHeadFile.deleteOnExit();
                        GitManager.getInstance().getFileAtHead(getContext(), mRepoDir, file.filePath, (success, output) -> {
                            post(() -> {
                                final String baseContent = (success && output != null) ? output : "";
                                try (BufferedWriter writer = new BufferedWriter(new FileWriter(tempHeadFile))) {
                                    writer.write(baseContent);
                                } catch (IOException ignored) {}
                                openDiffView(tempHeadFile.getAbsolutePath(), fullFile.getAbsolutePath());
                            });
                        });
                    } catch (IOException e) {
                        openFileInEditor(fullFile.getAbsolutePath());
                    }
                }
            });

            TypedValue outValueBtn = new TypedValue();
            int borderlessId = 0;
            if (getContext() != null && getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValueBtn, true)) {
                borderlessId = outValueBtn.resourceId;
            }

            TextView btnStageUnstage = new TextView(getContext());
            btnStageUnstage.setText(isStaged ? "−" : "+");
            btnStageUnstage.setTextColor(Color.parseColor("#82AAFF"));
            btnStageUnstage.setTextSize(18);
            btnStageUnstage.setTypeface(null, Typeface.BOLD);
            btnStageUnstage.setPadding(16, 8, 16, 8);
            btnStageUnstage.setClickable(true);
            btnStageUnstage.setFocusable(true);
            if (borderlessId != 0) btnStageUnstage.setBackgroundResource(borderlessId);
            btnStageUnstage.setOnClickListener(v -> {
                if (isStaged) {
                    GitManager.getInstance().unstageFile(getContext(), mRepoDir, file.filePath, (success, output) -> refreshStatus());
                } else {
                    GitManager.getInstance().stageFile(getContext(), mRepoDir, file.filePath, (success, output) -> refreshStatus());
                }
            });
            row.addView(btnStageUnstage);

            ImageButton btnRevertFile = new ImageButton(getContext());
            btnRevertFile.setImageResource(R.drawable.ic_undo);
            btnRevertFile.setColorFilter(Color.parseColor("#CF6679"));
            btnRevertFile.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
            if (borderlessId != 0) btnRevertFile.setBackgroundResource(borderlessId);
            else btnRevertFile.setBackgroundResource(android.R.color.transparent);
            btnRevertFile.setPadding(dpToPx(4), dpToPx(4), dpToPx(4), dpToPx(4));

            int iconSize = dpToPx(28);
            LayoutParams revertParams = new LayoutParams(iconSize, iconSize);
            revertParams.setMarginStart(dpToPx(16));
            btnRevertFile.setLayoutParams(revertParams);
            btnRevertFile.setContentDescription("Revert file changes");
            btnRevertFile.setOnClickListener(v -> showRevertFileDialog(file));
            row.addView(btnRevertFile);

            mLlContainer.addView(row);
        }
    }

    /** Uncommitted changes: only revert is offered. */
    private void openDiffView(String file1, String file2) {
        openDiffView(file1, file2, DiffEditorFragment.Mode.GIT_CURRENT, null);
    }

    private void openDiffView(String file1, String file2, DiffEditorFragment.Mode mode, String title) {
        if (getContext() instanceof MainActivity) {
            ((MainActivity) getContext()).openDiffInEditor(file1, file2, mode, title);
        } else {
            DiffEditorFragment frag = DiffEditorFragment.newInstance(file1, file2, mode, title);
            frag.setOnDiffRevertListener(new DiffEditorFragment.OnDiffRevertListener() {
                @Override
                public boolean onAcceptHunk(DiffEditorFragment fragment, DiffEditorFragment.DiffHunk hunk, String f1, String f2) {
                    boolean ok = fragment.defaultApplyHunkAccept(hunk);
                    if (mRepoDir != null && getContext() != null) {
                        GitManager.getInstance().refreshRepositoryState(getContext().getApplicationContext(), mRepoDir, null);
                    }
                    return true;
                }

                @Override
                public boolean onRevertHunk(DiffEditorFragment fragment, DiffEditorFragment.DiffHunk hunk, String f1, String f2) {
                    boolean ok = fragment.defaultApplyHunkRevert(hunk);
                    if (mRepoDir != null && getContext() != null) {
                        GitManager.getInstance().refreshRepositoryState(getContext().getApplicationContext(), mRepoDir, null);
                    }
                    return true;
                }

                @Override
                public boolean onRevertAll(DiffEditorFragment fragment, String f1, String f2) {
                    boolean ok = fragment.defaultApplyRevertAll();
                    if (mRepoDir != null && getContext() != null) {
                        GitManager.getInstance().refreshRepositoryState(getContext().getApplicationContext(), mRepoDir, null);
                    }
                    return true;
                }
            });
            String tabTitle = title != null ? title : "Diff: " + new File(file1).getName() + " ↔ " + new File(file2).getName();
            TabManager.getInstance().openTab(TabType.EDITOR, tabTitle, frag);
        }
    }

    private void openFileInEditor(String path) {
        if (getContext() instanceof MainActivity) {
            ((MainActivity) getContext()).openFileInEditor(path);
        } else {
            EditorFragment frag = EditorFragment.newInstance(path);
            TabManager.getInstance().openTab(TabType.EDITOR, new File(path).getName(), frag);
        }
    }

    private void executeCommit() {
        if (mEtCommitMessage == null) return;
        String msg = mEtCommitMessage.getText().toString().trim();
        if (msg.isEmpty()) {
            Toast.makeText(getContext(), "Please enter a commit message", Toast.LENGTH_SHORT).show();
            return;
        }

        GitManager.getInstance().commit(getContext(), mRepoDir, msg, (success, output) -> post(() -> {
            if (success) {
                Toast.makeText(getContext(), "Commit successful", Toast.LENGTH_SHORT).show();
                if (mEtCommitMessage != null) {
                    mEtCommitMessage.setText("");
                }
            } else if (GitManager.isAuthorIdentityError(output)) {
                showGitCredentialsDialog(this::executeCommit);
            } else {
                Toast.makeText(getContext(), "Action failed: " + output, Toast.LENGTH_LONG).show();
            }
            refreshStatus();
        }));
    }

    private void syncChanges() {
        if (mIsSyncing) return;
        mIsSyncing = true;
        updateButtonStates();
        if (mRepoDir == null || getContext() == null) {
            mIsSyncing = false;
            updateButtonStates();
            return;
        }
        Toast.makeText(getContext(), "Syncing changes...", Toast.LENGTH_SHORT).show();
        String currentBranch = (mLastState != null && mLastState.branchName != null) ? mLastState.branchName : "HEAD";

        GitManager.getInstance().syncRepository(getContext(), mRepoDir, (success, output) -> {
            post(() -> {
                mIsSyncing = false;
                if (success) {
                    Toast.makeText(getContext(), "Sync successful", Toast.LENGTH_SHORT).show();
                    refreshStatus();
                } else if (GitManager.isNoUpstreamError(output)) {
                    showSetUpstreamDialog(currentBranch);
                } else if (GitManager.isAuthorIdentityError(output)) {
                    showGitCredentialsDialog(this::syncChanges);
                } else {
                    Toast.makeText(getContext(), "Sync failed: " + (output != null ? output : "Unknown error"), Toast.LENGTH_LONG).show();
                    refreshStatus();
                }
            });
        });
    }

    private void showSetUpstreamDialog(String branchName) {
        if (getContext() == null) return;
        new AlertDialog.Builder(getContext())
                .setTitle("Branch is Local Only")
                .setMessage("The branch '" + branchName + "' has no remote upstream configured. Do you want to push it to remote ('origin') and set upstream?")
                .setPositiveButton("Push & Set Upstream", (dialog, which) -> {
                    Toast.makeText(getContext(), "Publishing branch to remote...", Toast.LENGTH_SHORT).show();
                    GitManager.getInstance().pushSetUpstream(getContext(), mRepoDir, branchName, (success, output) -> post(() -> {
                        if (success) {
                            Toast.makeText(getContext(), "Branch published successfully!", Toast.LENGTH_SHORT).show();
                        } else if (GitManager.isAuthorIdentityError(output)) {
                            showGitCredentialsDialog(() -> showSetUpstreamDialog(branchName));
                        } else {
                            Toast.makeText(getContext(), "Failed to set upstream: " + (output != null ? output : "Unknown error"), Toast.LENGTH_LONG).show();
                        }
                        refreshStatus();
                    }));
                })
                .setNegativeButton("Cancel", (dialog, which) -> refreshStatus())
                .show();
    }

    private void showGitCredentialsDialog(Runnable onCredentialsConfigured) {
        if (getContext() == null) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
        builder.setTitle("Configure Git Identity");

        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dpToPx(16), dpToPx(12), dpToPx(16), dpToPx(12));

        TextView tvMsg = new TextView(getContext());
        tvMsg.setText("Git author identity is missing. Please enter your name and email:");
        tvMsg.setTextColor(Color.parseColor("#D4D4D4"));
        tvMsg.setTextSize(14);
        tvMsg.setPadding(0, 0, 0, dpToPx(12));
        layout.addView(tvMsg);

        final EditText etName = new EditText(getContext());
        etName.setHint("Name (e.g. Developer)");
        etName.setHintTextColor(Color.parseColor("#777777"));
        etName.setTextColor(Color.parseColor("#FFFFFF"));
        etName.setSingleLine(true);
        layout.addView(etName);

        final EditText etEmail = new EditText(getContext());
        etEmail.setHint("Email (e.g. dev@example.com)");
        etEmail.setHintTextColor(Color.parseColor("#777777"));
        etEmail.setTextColor(Color.parseColor("#FFFFFF"));
        etEmail.setSingleLine(true);
        layout.addView(etEmail);

        builder.setView(layout);

        builder.setPositiveButton("Save & Retry", (dialog, which) -> {
            String name = etName.getText().toString().trim();
            String email = etEmail.getText().toString().trim();
            if (name.isEmpty() || email.isEmpty()) {
                Toast.makeText(getContext(), "Name and email cannot be empty", Toast.LENGTH_SHORT).show();
                return;
            }

            GitManager.getInstance().setGitCredentials(getContext(), name, email, mRepoDir, (success, output) -> {
                post(() -> {
                    if (success) {
                        Toast.makeText(getContext(), "Git identity saved", Toast.LENGTH_SHORT).show();
                        if (onCredentialsConfigured != null) {
                            onCredentialsConfigured.run();
                        }
                    } else {
                        Toast.makeText(getContext(), "Failed to save git identity: " + output, Toast.LENGTH_LONG).show();
                    }
                });
            });
        });

        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    private int dpToPx(int dp) {
        if (getContext() == null) return dp;
        float density = getContext().getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
    }

    private void showRevertFileDialog(GitFileStatus file) {
        if (getContext() == null || file == null || file.filePath == null) return;
        new AlertDialog.Builder(getContext())
                .setTitle("Revert File")
                .setMessage("Are you sure you want to revert changes in " + file.filePath + "?")
                .setPositiveButton("Revert", (dialog, which) -> {
                    GitManager.getInstance().revertFile(getContext(), mRepoDir, file.filePath, file.status, file.isStaged, (success, output) -> refreshStatus());
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showRevertAllDialog() {
        if (getContext() == null) return;
        new AlertDialog.Builder(getContext())
                .setTitle("Revert All Changes")
                .setMessage("Are you sure you want to revert all unstaged changes? This action cannot be undone.")
                .setPositiveButton("Revert All", (dialog, which) -> {
                    GitManager.getInstance().revertAll(getContext(), mRepoDir, (success, output) -> refreshStatus());
                })
                .setNegativeButton("Cancel", null)
                .show();
    }
}
