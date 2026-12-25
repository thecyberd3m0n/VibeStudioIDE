package com.vibestudio.app.fragments;

import com.vibestudio.app.git.models.GitFileStatus;
import com.vibestudio.app.git.models.GitRepositoryState;
import com.vibestudio.app.git.GitStatusView;
import com.vibestudio.app.git.GitManager;

import android.app.AlertDialog;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.R;
import com.vibestudio.app.files.action.FileAction;
import com.vibestudio.app.files.action.FileActionRegistry;
import com.vibestudio.app.files.model.DirectoryEntry;
import com.vibestudio.app.files.model.FileEntry;
import com.vibestudio.app.files.model.RegularFileEntry;
import com.vibestudio.app.files.model.UpDirEntry;
import com.vibestudio.app.tab.TabItem;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.ux.CardListComponent;
import com.vibestudio.app.ux.CardListUiState;
import com.vibestudio.app.ux.OmniBarComponent;
import com.vibestudio.app.ux.OmniBarUiState;
import com.vibestudio.app.ux.StatusBadgeView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

public class FilesFragment extends Fragment implements FileAction.FileActionListener {

    private static final String ARG_CURRENT_PATH = "current_path";
    private static final int OMNI_SEARCH_MAX_DEPTH = 5;
    private static final int OMNI_SEARCH_MAX_VISITED = 400;
    private static final int OMNI_SEARCH_MAX_RESULTS = 30;
    private static final int OMNI_PROPOSED_MAX_ITEMS = 12;

    private File mRootDir;
    private File mHomeDir;
    private File mCurrentDir;
    private File mCurrentGitRoot;
    private GitRepositoryState mCurrentGitState;

    private TextView mTvSubtitle;
    private TextView mTvCurrentPath;
    private HorizontalScrollView mHsvCurrentPath;
    private CardListComponent mCardList;
    private OmniBarComponent mOmniBar;
    private final Map<String, FileEntry> mRenderedEntries = new HashMap<>();
    private final Map<String, File> mOmniTargets = new HashMap<>();
    private String mFirstOmniTargetId;
    private String mLastOmniQuery = "";

    private View mLayoutBottomBar;
    private TextView mTvBottomBarText;
    private Button mBtnBottomBarCancel;
    private Button mBtnBottomBarOk;

    private List<Uri> mPendingSharedUris = new ArrayList<>();

    private View mLayoutGitChangesBar;
    private TextView mTvGitChangesLabel;
    private TextView mTvGitChangesSyncIndicator;
    private ImageView mIvGitChangesChevron;
    private FrameLayout mFlGitViewContainer;
    private GitStatusView mGitStatusView;
    private boolean mIsGitViewOpen = false;
    private boolean mGitDirtyWhileOpen = false;

    public interface FileSelectionListener {
        void onFileSelected(File file);
    }

    private FileSelectionListener mSelectionListener;
    private FileSelectionListener mPickerSelectionListener;

    public static FilesFragment newInstance(String path) {
        FilesFragment fragment = new FilesFragment();
        Bundle args = new Bundle();
        args.putString(ARG_CURRENT_PATH, path);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (context instanceof FileSelectionListener) {
            mSelectionListener = (FileSelectionListener) context;
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!isHidden()) {
            refreshGitStatus(true);
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden) {
            refreshGitStatus(true);
        }
    }

    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        File debianFs = new File(requireContext().getApplicationContext().getFilesDir(), "debian-fs");
        mRootDir = debianFs;
        mHomeDir = new File(debianFs, "home/dev");

        if (!mHomeDir.exists()) {
            mHomeDir.mkdirs();
        }

        String pathArg = null;
        if (getArguments() != null) {
            pathArg = getArguments().getString(ARG_CURRENT_PATH);
        }

        if (pathArg != null) {
            File target = new File(pathArg);
            if (target.exists() && isWithinRootDir(target)) {
                mCurrentDir = target;
            } else {
                mCurrentDir = mHomeDir;
            }
        } else {
            mCurrentDir = mHomeDir;
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_files, container, false);

        mTvSubtitle = view.findViewById(R.id.tv_files_subtitle);
        mTvCurrentPath = view.findViewById(R.id.tv_current_path);
        mHsvCurrentPath = view.findViewById(R.id.hsv_current_path);
        View btnNew = view.findViewById(R.id.btn_new_folder);
        if (btnNew != null) {
            btnNew.setOnClickListener(this::showAddMenu);
        }

        FrameLayout contentContainer = view.findViewById(R.id.fl_content_container);
        View emptyStateView = view.findViewById(R.id.files_empty_state);
        mCardList = new CardListComponent(contentContainer, emptyStateView, new CardListComponent.Listener() {
            @Override
            public void onItemClicked(String itemId) {
                FileEntry entry = mRenderedEntries.get(itemId);
                if (entry == null) return;
                if (entry.isUpDirectory()) {
                    navigateToDirectory(entry.getFile(), false);
                } else if (entry.isDirectory()) {
                    navigateToDirectory(entry.getFile(), true);
                } else {
                    openRegularFile(entry.getFile());
                }
            }

            @Override
            public void onItemOverflowClicked(View anchor, String itemId) {
                FileEntry entry = mRenderedEntries.get(itemId);
                if (entry != null) {
                    showItemContextMenu(anchor, entry);
                }
            }
        });

        View omniBarView = view.findViewById(R.id.files_omni_bar);
        FrameLayout contentHost = view.findViewById(R.id.files_content_host);
        if (omniBarView != null && contentHost != null) {
            mOmniBar = new OmniBarComponent(omniBarView, contentHost, new OmniBarComponent.Listener() {
                @Override
                public void onQueryChanged(String query) {
                    mLastOmniQuery = query != null ? query : "";
                    updateFilesOmniBar(mLastOmniQuery);
                }

                @Override
                public void onItemSelected(String itemId) {
                    handleOmniSelection(itemId);
                }

                @Override
                public void onQuerySubmitted(String query) {
                    if (mFirstOmniTargetId != null) {
                        handleOmniSelection(mFirstOmniTargetId);
                    }
                }
            });
        }

        mLayoutBottomBar = view.findViewById(R.id.layout_bottom_bar);
        mTvBottomBarText = view.findViewById(R.id.tv_bottom_bar_text);
        mBtnBottomBarCancel = view.findViewById(R.id.btn_bottom_bar_cancel);
        mBtnBottomBarOk = view.findViewById(R.id.btn_bottom_bar_ok);

        if (mBtnBottomBarCancel != null) {
            mBtnBottomBarCancel.setOnClickListener(v -> cancelPendingSharedFiles());
        }
        if (mBtnBottomBarOk != null) {
            mBtnBottomBarOk.setOnClickListener(v -> confirmCopyPendingSharedFiles());
        }

        mLayoutGitChangesBar = view.findViewById(R.id.layout_git_changes_bar);
        mTvGitChangesLabel = view.findViewById(R.id.tv_git_changes_label);
        mTvGitChangesSyncIndicator = view.findViewById(R.id.tv_git_changes_indicator);
        mIvGitChangesChevron = view.findViewById(R.id.iv_git_changes_chevron);
        mFlGitViewContainer = view.findViewById(R.id.fl_git_view_container);

        View btnGitToggle = view.findViewById(R.id.btn_git_changes_toggle);
        if (btnGitToggle != null) {
            btnGitToggle.setOnClickListener(v -> toggleGitView());

            final float[] startY = new float[1];
            final float[] initialTranslationY = new float[1];
            final boolean[] isDragging = new boolean[1];

            btnGitToggle.setOnTouchListener((v, event) -> {
                if (mFlGitViewContainer == null) return false;

                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startY[0] = event.getRawY();
                        ensureGitStatusView();
                        int height = getGitContainerHeight();

                        if (!mIsGitViewOpen) {
                            mFlGitViewContainer.setTranslationY(height);
                        }
                        if (mGitStatusView != null) {
                            mGitStatusView.setTranslationY(0);
                        }
                        initialTranslationY[0] = mFlGitViewContainer.getTranslationY();
                        isDragging[0] = false;
                        return true;

                    case MotionEvent.ACTION_MOVE:
                        float dy = event.getRawY() - startY[0];
                        if (Math.abs(dy) > 10) {
                            isDragging[0] = true;
                        }
                        int containerHeight = getGitContainerHeight();
                        float targetTrans = initialTranslationY[0] + dy;
                        if (targetTrans < 0) targetTrans = 0;
                        if (targetTrans > containerHeight) targetTrans = containerHeight;
                        mFlGitViewContainer.setTranslationY(targetTrans);
                        return true;

                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float totalDy = event.getRawY() - startY[0];
                        if (!isDragging[0] && Math.abs(totalDy) < 15) {
                            v.performClick();
                            return true;
                        }
                        int viewHeight = getGitContainerHeight();
                        float threshold = Math.max(30f, viewHeight * 0.15f);
                        if (totalDy < -threshold) {
                            openGitView();
                        } else if (totalDy > threshold) {
                            closeGitView();
                        } else {
                            if (mIsGitViewOpen) openGitView(); else closeGitView();
                        }
                        return true;
                }
                return false;
            });
        }

        loadDirectory(mCurrentDir);

        if (mPickerSelectionListener != null) {
            setBottomBarText("Select file to upload");
            setBottomBarVisible(true);
            setOnBottomBarCancelClickListener(v -> cancelFilePickerMode());
            if (mBtnBottomBarOk != null) {
                mBtnBottomBarOk.setVisibility(View.GONE);
            }
        } else if (!mPendingSharedUris.isEmpty()) {
            setBottomBarText("Select destination");
            setBottomBarVisible(true);
        }

        return view;
    }

    public void setBottomBarVisible(boolean visible) {
        if (mLayoutBottomBar != null) {
            mLayoutBottomBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    public void setBottomBarText(String text) {
        if (mTvBottomBarText != null) {
            mTvBottomBarText.setText(text);
        }
    }

    public void setOnBottomBarCancelClickListener(View.OnClickListener listener) {
        if (mBtnBottomBarCancel != null) {
            mBtnBottomBarCancel.setOnClickListener(listener);
        }
    }

    public void startFilePickerMode(String text, FileSelectionListener listener) {
        if (mPickerSelectionListener != null) {
            FileSelectionListener prevListener = mPickerSelectionListener;
            mPickerSelectionListener = null;
            prevListener.onFileSelected(null);
        }
        mPickerSelectionListener = listener;
        setBottomBarText(text != null ? text : "Select file");
        setBottomBarVisible(true);
        setOnBottomBarCancelClickListener(v -> cancelFilePickerMode());
        if (mBtnBottomBarOk != null) {
            mBtnBottomBarOk.setVisibility(View.GONE);
        }
    }

    public void cancelFilePickerMode() {
        if (mPickerSelectionListener != null) {
            FileSelectionListener listener = mPickerSelectionListener;
            mPickerSelectionListener = null;
            listener.onFileSelected(null);
        }
        setBottomBarVisible(false);
        if (mBtnBottomBarOk != null) {
            mBtnBottomBarOk.setVisibility(View.VISIBLE);
        }
    }

    public void startPendingSharedFiles(List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        mPendingSharedUris = new ArrayList<>(uris);
        setBottomBarText("Select destination");
        setBottomBarVisible(true);
    }

    public void cancelPendingSharedFiles() {
        mPendingSharedUris.clear();
        setBottomBarVisible(false);
    }

    public void confirmCopyPendingSharedFiles() {
        if (mPendingSharedUris.isEmpty()) {
            setBottomBarVisible(false);
            return;
        }

        Context context = getContext();
        if (context == null || mCurrentDir == null) return;

        int successCount = 0;
        int failCount = 0;

        for (Uri uri : mPendingSharedUris) {
            String fileName = getFileNameFromUri(context, uri);
            File destFile = getUniqueDestFile(mCurrentDir, fileName);
            if (copyUriToFile(context, uri, destFile)) {
                successCount++;
            } else {
                failCount++;
            }
        }

        if (successCount > 0) {
            Toast.makeText(context, "Copied " + successCount + " file(s) to " + mCurrentDir.getName(), Toast.LENGTH_SHORT).show();
            loadDirectory(mCurrentDir);
        } else if (failCount > 0) {
            Toast.makeText(context, "Failed to copy file(s)", Toast.LENGTH_SHORT).show();
        }

        mPendingSharedUris.clear();
        setBottomBarVisible(false);
    }

    private File getUniqueDestFile(File dir, String fileName) {
        File file = new File(dir, fileName);
        if (!file.exists()) return file;

        String nameWithoutExt = fileName;
        String ext = "";
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex > 0) {
            nameWithoutExt = fileName.substring(0, dotIndex);
            ext = fileName.substring(dotIndex);
        }

        int count = 1;
        while (file.exists()) {
            file = new File(dir, nameWithoutExt + "_" + count + ext);
            count++;
        }
        return file;
    }

    private String getFileNameFromUri(Context context, Uri uri) {
        String fileName = null;
        if (uri != null && "content".equals(uri.getScheme())) {
            try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (nameIndex != -1) {
                        fileName = cursor.getString(nameIndex);
                    }
                }
            } catch (Exception ignored) {}
        }
        if (fileName == null && uri != null) {
            fileName = uri.getLastPathSegment();
        }
        if (fileName == null || fileName.trim().isEmpty()) {
            fileName = "shared_file_" + System.currentTimeMillis();
        }
        return fileName;
    }

    private boolean copyUriToFile(Context context, Uri uri, File destFile) {
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(destFile)) {
            if (in == null) return false;
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    private boolean isWithinRootDir(File file) {
        try {
            String rootCanonical = mRootDir.getCanonicalPath();
            String fileCanonical = file.getCanonicalPath();
            return fileCanonical.startsWith(rootCanonical);
        } catch (IOException e) {
            return false;
        }
    }

    private boolean isAtRootDir(File file) {
        try {
            return file.getCanonicalPath().equals(mRootDir.getCanonicalPath());
        } catch (IOException e) {
            return false;
        }
    }

    private List<FileEntry> fetchDirectoryItems(File dir) {
        List<FileEntry> items = new ArrayList<>();

        // 1. Add ".." item if NOT at Termux Root
        if (!isAtRootDir(dir)) {
            File parent = dir.getParentFile();
            if (parent != null && isWithinRootDir(parent)) {
                items.add(new UpDirEntry(parent));
            }
        }

        // 2. Fetch children files and dirs
        File[] files = dir.listFiles();
        List<FileEntry> dirsList = new ArrayList<>();
        List<FileEntry> filesList = new ArrayList<>();

        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) {
                    dirsList.add(new DirectoryEntry(f));
                } else {
                    filesList.add(new RegularFileEntry(f));
                }
            }

            Comparator<FileEntry> comp = (a, b) -> a.getName().compareToIgnoreCase(b.getName());
            Collections.sort(dirsList, comp);
            Collections.sort(filesList, comp);

            items.addAll(dirsList);
            items.addAll(filesList);
        }

        return items;
    }

    private void renderCurrentList(CardListComponent.Transition transition) {
        Context context = getContext();
        if (mCurrentDir == null || context == null || mCardList == null) return;

        List<FileEntry> entries = fetchDirectoryItems(mCurrentDir);
        File repoRoot = GitManager.getInstance().findGitRoot(mCurrentDir);
        List<CardListUiState.Item> uiItems = new ArrayList<>(entries.size());
        mRenderedEntries.clear();
        int itemCount = 0;

        for (FileEntry entry : entries) {
            if (!entry.isUpDirectory()) {
                itemCount++;
            }
            String itemId = (entry.isUpDirectory() ? "up:" : "entry:") + entry.getFile().getAbsolutePath();
            mRenderedEntries.put(itemId, entry);

            CardListUiState.IconTone iconTone;
            Integer iconResId;
            String iconText;
            if (entry.isUpDirectory()) {
                iconTone = CardListUiState.IconTone.NEUTRAL;
                iconResId = R.drawable.ic_chevron_left;
                iconText = null;
            } else if (entry.isDirectory()) {
                boolean isGitRepo = GitManager.getInstance().isGitRoot(entry.getFile());
                iconTone = isGitRepo ? CardListUiState.IconTone.SECONDARY : CardListUiState.IconTone.ACCENT;
                iconResId = entry.getIconResId() != null
                        ? entry.getIconResId()
                        : (isGitRepo ? R.drawable.ic_git_repo : R.drawable.ic_launcher_files);
                iconText = null;
            } else {
                iconTone = CardListUiState.IconTone.NEUTRAL;
                iconResId = entry.getIconResId();
                iconText = entry.getIconSymbol();
            }

            String details = entry.getDetailsText(context);
            boolean showOverflow = !FileActionRegistry.getAvailableActionsFor(entry).isEmpty();

            String badgeText = null;
            StatusBadgeView.Tone badgeTone = null;
            if (!entry.isUpDirectory() && repoRoot != null && mCurrentGitState != null) {
                GitBadge badge = resolveGitBadge(repoRoot, entry.getFile(), mCurrentGitState);
                if (badge != null) {
                    badgeText = badge.text;
                    badgeTone = badge.tone;
                }
            }

            uiItems.add(new CardListUiState.Item(
                    itemId,
                    entry.getName(),
                    details,
                    entry.isUpDirectory(),
                    iconTone,
                    iconResId,
                    iconText,
                    showOverflow,
                    badgeText,
                    badgeTone
            ));
        }

        if (mTvSubtitle != null) {
            if (itemCount == 0) {
                mTvSubtitle.setText(R.string.files_count_empty);
            } else if (itemCount == 1) {
                mTvSubtitle.setText(R.string.files_count_single);
            } else {
                mTvSubtitle.setText(context.getString(R.string.files_count_plural, itemCount));
            }
        }

        mCardList.render(new CardListUiState(uiItems, itemCount == 0), transition);
        updateFilesOmniBar(mOmniBar != null && mOmniBar.isExpanded() ? mLastOmniQuery : "");
    }

    private void openRegularFile(File file) {
        if (file == null) return;
        if (mPickerSelectionListener != null) {
            FileSelectionListener pickerListener = mPickerSelectionListener;
            mPickerSelectionListener = null;
            setBottomBarVisible(false);
            if (mBtnBottomBarOk != null) {
                mBtnBottomBarOk.setVisibility(View.VISIBLE);
            }
            pickerListener.onFileSelected(file);
        } else if (mSelectionListener != null) {
            mSelectionListener.onFileSelected(file);
        } else if (getContext() != null) {
            Toast.makeText(getContext(), "Selected: " + file.getName(), Toast.LENGTH_SHORT).show();
        }
    }

    private void handleOmniSelection(String itemId) {
        File target = mOmniTargets.get(itemId);
        if (target == null || !target.exists() || !isWithinRootDir(target)) return;
        if (target.isDirectory()) {
            navigateToDirectory(target, true);
        } else {
            openRegularFile(target);
        }
    }

    private void updateFilesOmniBar(String rawQuery) {
        Context context = getContext();
        if (mOmniBar == null || mCurrentDir == null || context == null) return;

        String query = rawQuery != null ? rawQuery.trim() : "";
        boolean isSearching = !query.isEmpty();

        mOmniTargets.clear();
        mFirstOmniTargetId = null;
        List<CardListUiState.Item> results = new ArrayList<>();
        File repoRoot = GitManager.getInstance().findGitRoot(mCurrentDir);

        if (!isSearching) {
            // Proposed entities: quick-jump landmarks + varied current-directory entries
            if (mHomeDir != null && mHomeDir.exists() && !sameCanonicalFile(mCurrentDir, mHomeDir)) {
                addOmniFileItem(results, "quick:home", mHomeDir, "~", "Home workspace",
                        CardListUiState.IconTone.ACCENT, R.drawable.ic_launcher_files, null,
                        "HOME", StatusBadgeView.Tone.ACCENT);
            }
            if (repoRoot != null && repoRoot.exists() && !sameCanonicalFile(mCurrentDir, repoRoot)) {
                addOmniFileItem(results, "quick:repo", repoRoot, repoRoot.getName(), "Git repository root",
                        CardListUiState.IconTone.SECONDARY, R.drawable.ic_git_repo, null,
                        "REPO", StatusBadgeView.Tone.NEUTRAL_PRIMARY);
            }
            for (FileEntry entry : fetchDirectoryItems(mCurrentDir)) {
                if (entry.isUpDirectory()) continue;
                if (results.size() >= OMNI_PROPOSED_MAX_ITEMS) break;
                addOmniEntryItem(results, entry, repoRoot, entry.getDetailsText(context));
            }
        } else {
            String needle = query.toLowerCase(Locale.ROOT);
            Set<String> skippedDirs = new HashSet<>();
            skippedDirs.add(".git");
            skippedDirs.add("node_modules");
            skippedDirs.add("build");
            skippedDirs.add(".gradle");

            Queue<SearchNode> queue = new ArrayDeque<>();
            queue.add(new SearchNode(mCurrentDir, "", 0));
            int visited = 0;

            while (!queue.isEmpty() && visited < OMNI_SEARCH_MAX_VISITED && results.size() < OMNI_SEARCH_MAX_RESULTS) {
                SearchNode node = queue.poll();
                if (node == null || node.depth >= OMNI_SEARCH_MAX_DEPTH) continue;
                File[] children = node.dir.listFiles();
                if (children == null) continue;

                for (File child : children) {
                    if (visited >= OMNI_SEARCH_MAX_VISITED || results.size() >= OMNI_SEARCH_MAX_RESULTS) break;
                    visited++;
                    try {
                        if (!child.getCanonicalFile().toPath().startsWith(mRootDir.getCanonicalFile().toPath())) {
                            continue;
                        }
                    } catch (IOException e) {
                        continue;
                    }
                    String name = child.getName();
                    String relPath = node.relPrefix.isEmpty() ? name : node.relPrefix + "/" + name;

                    if (child.isDirectory() && skippedDirs.contains(name)) {
                        continue;
                    }
                    if (name.toLowerCase(Locale.ROOT).contains(needle)
                            || relPath.toLowerCase(Locale.ROOT).contains(needle)) {
                        FileEntry entry = child.isDirectory()
                                ? new DirectoryEntry(child)
                                : new RegularFileEntry(child);
                        String subtitle = node.relPrefix.isEmpty()
                                ? entry.getDetailsText(context)
                                : node.relPrefix + " • " + entry.getDetailsText(context);
                        addOmniEntryItem(results, entry, repoRoot, subtitle);
                    }
                    if (child.isDirectory()) {
                        queue.add(new SearchNode(child, relPath, node.depth + 1));
                    }
                }
            }
        }

        mOmniBar.render(OmniBarUiState.builder()
                .visible(true)
                .inputMode(OmniBarUiState.InputMode.SEARCH)
                .placeholder(context.getString(R.string.files_omni_placeholder))
                .leadingIconResId(R.drawable.ic_search)
                .sectionTitle(context.getString(isSearching
                        ? R.string.files_omni_section_results
                        : R.string.files_omni_section_proposed))
                .emptyMessage(context.getString(R.string.files_omni_empty))
                .results(results)
                .build());
    }

    private static final class SearchNode {
        final File dir;
        final String relPrefix;
        final int depth;

        SearchNode(File dir, String relPrefix, int depth) {
            this.dir = dir;
            this.relPrefix = relPrefix;
            this.depth = depth;
        }
    }

    private void addOmniEntryItem(List<CardListUiState.Item> results,
                                  FileEntry entry,
                                  @Nullable File repoRoot,
                                  String subtitle) {
        String id = "omni:" + entry.getFile().getAbsolutePath();
        CardListUiState.IconTone tone;
        Integer iconResId;
        String iconText;
        if (entry.isDirectory()) {
            boolean isGitRepo = GitManager.getInstance().isGitRoot(entry.getFile());
            tone = isGitRepo ? CardListUiState.IconTone.SECONDARY : CardListUiState.IconTone.ACCENT;
            iconResId = entry.getIconResId() != null
                    ? entry.getIconResId()
                    : (isGitRepo ? R.drawable.ic_git_repo : R.drawable.ic_launcher_files);
            iconText = null;
        } else {
            tone = CardListUiState.IconTone.NEUTRAL;
            iconResId = entry.getIconResId();
            iconText = entry.getIconSymbol();
        }

        String badgeText = null;
        StatusBadgeView.Tone badgeTone = null;
        if (repoRoot != null && mCurrentGitState != null) {
            GitBadge badge = resolveGitBadge(repoRoot, entry.getFile(), mCurrentGitState);
            if (badge != null) {
                badgeText = badge.text;
                badgeTone = badge.tone;
            }
        }

        addOmniFileItem(results, id, entry.getFile(), entry.getName(), subtitle,
                tone, iconResId, iconText, badgeText, badgeTone);
    }

    private void addOmniFileItem(List<CardListUiState.Item> results,
                                 String id,
                                 File target,
                                 String title,
                                 String subtitle,
                                 CardListUiState.IconTone tone,
                                 @Nullable Integer iconResId,
                                 @Nullable String iconText,
                                 @Nullable String badgeText,
                                 @Nullable StatusBadgeView.Tone badgeTone) {
        mOmniTargets.put(id, target);
        if (mFirstOmniTargetId == null) {
            mFirstOmniTargetId = id;
        }
        results.add(new CardListUiState.Item(
                id, title, subtitle, false, tone, iconResId, iconText, false, badgeText, badgeTone));
    }

    private boolean sameCanonicalFile(File a, File b) {
        if (a == null || b == null) return false;
        try {
            return a.getCanonicalPath().equals(b.getCanonicalPath());
        } catch (IOException e) {
            return a.getAbsolutePath().equals(b.getAbsolutePath());
        }
    }

    private void navigateToDirectory(File dir, boolean isGoingDeeper) {
        renderDirectory(dir, isGoingDeeper
                ? CardListComponent.Transition.FORWARD
                : CardListComponent.Transition.BACKWARD);
    }

    private void updateGitChangesBar(GitRepositoryState state) {
        mCurrentGitState = state;
        if (getActivity() == null) return;
        getActivity().runOnUiThread(() -> {
            if (state == null) {
                if (mTvGitChangesLabel != null) {
                    mTvGitChangesLabel.setText("Changes | +0, -0");
                }
                if (mTvGitChangesSyncIndicator != null) {
                    mTvGitChangesSyncIndicator.setText("↑0 ↓0");
                }
                return;
            }
            if (mTvGitChangesLabel != null) {
                mTvGitChangesLabel.setText("Changes | +" + state.totalAdditions + ", -" + state.totalDeletions);
            }
            if (mTvGitChangesSyncIndicator != null) {
                mTvGitChangesSyncIndicator.setText("↑" + state.ahead + " ↓" + state.behind);
            }
        });
    }

    private void refreshDirectoryViews() {
        renderCurrentList(CardListComponent.Transition.NONE);
    }

    private static final class GitBadge {
        final String text;
        final StatusBadgeView.Tone tone;

        GitBadge(String text, StatusBadgeView.Tone tone) {
            this.text = text;
            this.tone = tone;
        }
    }

    private GitBadge resolveGitBadge(File repoRoot, File itemFile, GitRepositoryState state) {
        if (repoRoot == null || itemFile == null || state == null) return null;
        try {
            String relPath = repoRoot.toPath().relativize(itemFile.toPath()).toString().replace('\\', '/');
            if (relPath.isEmpty()) return null;

            if (itemFile.isFile()) {
                for (GitFileStatus f : state.stagedFiles) {
                    if (relPath.equals(f.filePath)) {
                        return new GitBadge("STAGED +" + f.additions + " -" + f.deletions, StatusBadgeView.Tone.ACCENT);
                    }
                }
                for (GitFileStatus f : state.unstagedFiles) {
                    if (relPath.equals(f.filePath)) {
                        if ("??".equals(f.status)) {
                            return new GitBadge("UNTRACKED +" + f.additions, StatusBadgeView.Tone.NEUTRAL);
                        }
                        return new GitBadge("MODIFIED +" + f.additions + " -" + f.deletions, StatusBadgeView.Tone.WARN);
                    }
                }
            } else if (itemFile.isDirectory()) {
                String dirPrefix = relPath + "/";
                int totalAdd = 0;
                int totalDel = 0;
                boolean hasChanges = false;

                for (GitFileStatus f : state.stagedFiles) {
                    if (f.filePath != null && f.filePath.startsWith(dirPrefix)) {
                        totalAdd += f.additions;
                        totalDel += f.deletions;
                        hasChanges = true;
                    }
                }
                for (GitFileStatus f : state.unstagedFiles) {
                    if (f.filePath != null && f.filePath.startsWith(dirPrefix)) {
                        totalAdd += f.additions;
                        totalDel += f.deletions;
                        hasChanges = true;
                    }
                }
                if (hasChanges) {
                    return new GitBadge("MODIFIED +" + totalAdd + " -" + totalDel, StatusBadgeView.Tone.WARN);
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    @Override
    public void onDestroyView() {
        cancelFilePickerMode();
        if (mOmniBar != null) {
            mOmniBar.detach();
            mOmniBar = null;
        }
        super.onDestroyView();
        // The git panel and card list live in this view hierarchy; reset for next onCreateView.
        mCardList = null;
        mTvSubtitle = null;
        mTvCurrentPath = null;
        mHsvCurrentPath = null;
        mGitStatusView = null;
        mFlGitViewContainer = null;
        mIvGitChangesChevron = null;
        mIsGitViewOpen = false;
        mGitDirtyWhileOpen = false;
    }

    private void ensureGitStatusView() {
        if (mFlGitViewContainer == null || mCurrentDir == null || getContext() == null) return;
        File repoRoot = GitManager.getInstance().findGitRoot(mCurrentDir);
        if (repoRoot == null) return;

        if (mGitStatusView == null) {
            mGitStatusView = new GitStatusView(requireContext());
            mGitStatusView.setOnCloseListener(this::closeGitView);
            mGitStatusView.setOnStatusUpdatedListener(() -> {
                if (mGitStatusView != null && mGitStatusView.getLastState() != null) {
                    updateGitChangesBar(mGitStatusView.getLastState());
                    mGitDirtyWhileOpen = true;
                }
            });
            mFlGitViewContainer.addView(mGitStatusView);
        }
        mGitStatusView.setRepoDir(repoRoot);
        if (mGitStatusView.getLastState() == null && mCurrentGitState != null) {
            mGitStatusView.renderState(mCurrentGitState);
        }
    }

    private void onDirectoryChanged() {
        if (mCurrentDir == null || getContext() == null) return;
        File repoRoot = GitManager.getInstance().findGitRoot(mCurrentDir);
        boolean repoChanged = (repoRoot == null) != (mCurrentGitRoot == null)
                || (repoRoot != null && !repoRoot.getAbsolutePath().equals(mCurrentGitRoot.getAbsolutePath()));
        if (repoChanged) {
            mCurrentGitRoot = repoRoot;
            mCurrentGitState = null;
        }
        if (repoRoot == null) {
            if (mLayoutGitChangesBar != null) mLayoutGitChangesBar.setVisibility(View.GONE);
            closeGitView();
            return;
        }
        if (mLayoutGitChangesBar != null) {
            mLayoutGitChangesBar.setVisibility(View.VISIBLE);
        }
        if (isResumed() && !isHidden()) {
            refreshGitStatus(repoChanged);
        }
    }

    private boolean isVisibleOnRepo(File repoRoot) {
        if (!isAdded() || isHidden() || getContext() == null || mCurrentDir == null || repoRoot == null) return false;
        File currentRoot = GitManager.getInstance().findGitRoot(mCurrentDir);
        return currentRoot != null && currentRoot.getAbsolutePath().equals(repoRoot.getAbsolutePath());
    }

    private void refreshGitStatus(boolean fetchRemote) {
        if (!isAdded() || isHidden() || mCurrentDir == null || getContext() == null) return;

        File repoRoot = GitManager.getInstance().findGitRoot(mCurrentDir);
        mCurrentGitRoot = repoRoot;
        if (repoRoot == null) {
            if (mLayoutGitChangesBar != null) mLayoutGitChangesBar.setVisibility(View.GONE);
            closeGitView();
            return;
        }

        if (mLayoutGitChangesBar != null) {
            mLayoutGitChangesBar.setVisibility(View.VISIBLE);
        }

        Context ctx = getContext();
        GitManager.getInstance().refreshRepositoryState(ctx, repoRoot, state -> {
            if (!isVisibleOnRepo(repoRoot)) return;
            updateGitChangesBar(state);
            if (mIsGitViewOpen && mGitStatusView != null) {
                mGitStatusView.setRepoDir(repoRoot);
                mGitStatusView.renderState(state);
            } else {
                refreshDirectoryViews();
            }
        });
        if (fetchRemote) {
            GitManager.getInstance().fetchRemote(ctx, repoRoot, (success, output) -> {
                if (success && isVisibleOnRepo(repoRoot)) {
                    refreshGitStatus(false);
                }
            });
        }
    }

    private int getGitContainerHeight() {
        if (mFlGitViewContainer == null) return 1000;
        int h = mFlGitViewContainer.getHeight();
        if (h > 0) return h;
        if (mFlGitViewContainer.getParent() instanceof View) {
            h = ((View) mFlGitViewContainer.getParent()).getHeight();
            if (h > 0) return h;
        }
        h = mFlGitViewContainer.getMeasuredHeight();
        if (h > 0) return h;
        return 1000;
    }

    private void toggleGitView() {
        if (mIsGitViewOpen) {
            closeGitView();
        } else {
            openGitView();
        }
    }

    private void openGitView() {
        if (mFlGitViewContainer == null || mCurrentDir == null) return;
        mIsGitViewOpen = true;
        mGitDirtyWhileOpen = false;
        ensureGitStatusView();
        refreshGitStatus(true);
        mFlGitViewContainer.setVisibility(View.VISIBLE);

        mFlGitViewContainer.animate().cancel();
        if (mGitStatusView != null) {
            mGitStatusView.setTranslationY(0);
        }
        
        int height = getGitContainerHeight();

        if (mFlGitViewContainer.getTranslationY() >= height) {
            mFlGitViewContainer.setTranslationY(height);
        }

        mFlGitViewContainer.animate()
                .translationY(0)
                .setDuration(200)
                .start();

        if (mIvGitChangesChevron != null) {
            mIvGitChangesChevron.setImageResource(R.drawable.ic_chevron_down);
        }
    }

    private void closeGitView() {
        boolean wasOpen = mIsGitViewOpen;
        mIsGitViewOpen = false;
        if (wasOpen && mGitDirtyWhileOpen) {
            mGitDirtyWhileOpen = false;
            refreshDirectoryViews();
        }
        if (mFlGitViewContainer != null) {
            mFlGitViewContainer.animate().cancel();
            if (mGitStatusView != null) {
                mGitStatusView.setTranslationY(0);
            }
            int height = getGitContainerHeight();

            mFlGitViewContainer.animate()
                    .translationY(height)
                    .setDuration(200)
                    .withEndAction(() -> {
                        if (!mIsGitViewOpen && mFlGitViewContainer != null) {
                            mFlGitViewContainer.setVisibility(View.GONE);
                        }
                    })
                    .start();
        }
        if (mIvGitChangesChevron != null) {
            mIvGitChangesChevron.setImageResource(R.drawable.ic_chevron_up);
        }
    }

    public void loadDirectory(File dir) {
        renderDirectory(dir, CardListComponent.Transition.NONE);
    }

    private void renderDirectory(File dir, CardListComponent.Transition transition) {
        if (!dir.exists() || !dir.isDirectory() || !isWithinRootDir(dir)) {
            Toast.makeText(getContext(), "Cannot access directory outside Termux root", Toast.LENGTH_SHORT).show();
            return;
        }

        mCurrentDir = dir;
        String pathTitle = formatPathTitle(mCurrentDir);
        if (mTvCurrentPath != null) {
            mTvCurrentPath.setText(pathTitle);
        }
        if (mHsvCurrentPath != null) {
            HorizontalScrollView pathScrollView = mHsvCurrentPath;
            pathScrollView.post(() -> pathScrollView.fullScroll(View.FOCUS_RIGHT));
        }
        TabItem tab = TabManager.getInstance().findTabByFragment(this);
        if (tab != null) {
            TabManager.getInstance().updateTabTitle(tab, pathTitle);
        }
        onDirectoryChanged();
        renderCurrentList(transition);
    }

    private String formatPathTitle(File dir) {
        try {
            String homePath = mHomeDir.getCanonicalPath();
            String rootPath = mRootDir.getCanonicalPath();
            String currentPath = dir.getCanonicalPath();
            if (currentPath.equals(homePath)) {
                return "~";
            } else if (currentPath.startsWith(homePath + "/")) {
                return "~" + currentPath.substring(homePath.length());
            } else if (currentPath.equals(rootPath)) {
                return "/";
            } else {
                return currentPath;
            }
        } catch (IOException e) {
            return dir.getAbsolutePath();
        }
    }

    private void showAddMenu(View anchor) {
        if (getContext() == null) return;
        Context themedContext = new ContextThemeWrapper(requireContext(), android.R.style.Theme_DeviceDefault);
        PopupMenu popup = new PopupMenu(themedContext, anchor);

        popup.getMenu().add(0, 0, 0, "New File");
        popup.getMenu().add(0, 1, 1, "New Directory");
        popup.getMenu().add(0, 2, 2, "New repository");
        popup.getMenu().add(0, 3, 3, "Clone Git Repo...");

        popup.setOnMenuItemClickListener(menuItem -> {
            if (menuItem.getItemId() == 0) {
                showCreateFileDialog();
                return true;
            } else if (menuItem.getItemId() == 1) {
                showCreateFolderDialog();
                return true;
            } else if (menuItem.getItemId() == 2) {
                showCreateRepositoryDialog();
                return true;
            } else if (menuItem.getItemId() == 3) {
                showCloneRepositoryDialog();
                return true;
            }
            return false;
        });
        popup.show();
    }

    private void showCloneRepositoryDialog() {
        if (getContext() == null) return;
        Context themedContext = new ContextThemeWrapper(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert);
        AlertDialog.Builder builder = new AlertDialog.Builder(themedContext);
        builder.setTitle("Clone Git Repository");

        final EditText input = new EditText(themedContext);
        input.setHint("Repository URL (https://... or git@...)");
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0x88FFFFFF);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        int paddingPx = (int) (16 * requireContext().getResources().getDisplayMetrics().density);
        FrameLayout container = new FrameLayout(themedContext);
        container.setPadding(paddingPx, paddingPx / 2, paddingPx, paddingPx / 2);
        container.addView(input);
        builder.setView(container);

        builder.setPositiveButton("Clone", (dialog, which) -> {
            String repoUrl = input.getText().toString().trim();
            if (repoUrl.isEmpty()) {
                Toast.makeText(getContext(), "Please enter a repository URL", Toast.LENGTH_SHORT).show();
                return;
            }
            performCloneRepository(repoUrl);
        });
        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private void performCloneRepository(String repoUrl) {
        if (getContext() == null) return;
        Toast.makeText(getContext(), "Cloning repository...", Toast.LENGTH_SHORT).show();

        boolean isHttps = repoUrl.toLowerCase().startsWith("http://") || repoUrl.toLowerCase().startsWith("https://");

        GitManager.getInstance().cloneRepository(getContext(), repoUrl, mCurrentDir, (success, output) -> {
            if (getActivity() == null || !isAdded()) return;
            getActivity().runOnUiThread(() -> {
                if (success) {
                    Toast.makeText(getContext(), "Repository cloned successfully", Toast.LENGTH_SHORT).show();
                    loadDirectory(mCurrentDir);
                } else {
                    if (isHttps && GitManager.isGitAuthRequiredError(output)) {
                        showGitAuthDialog(repoUrl);
                    } else {
                        String errorMsg = (output != null && !output.trim().isEmpty()) ? output.trim() : "Unknown error";
                        Toast.makeText(getContext(), "Clone failed: " + errorMsg, Toast.LENGTH_LONG).show();
                    }
                }
            });
        });
    }

    private void showGitAuthDialog(String repoUrl) {
        if (getContext() == null) return;
        Context themedContext = new ContextThemeWrapper(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert);
        AlertDialog.Builder builder = new AlertDialog.Builder(themedContext);
        builder.setTitle("Git Authentication Required");

        String host = extractHostFromUrl(repoUrl);
        builder.setMessage("Authentication required for " + host + ". Please enter your credentials.");

        LinearLayout layout = new LinearLayout(themedContext);
        layout.setOrientation(LinearLayout.VERTICAL);
        int paddingPx = (int) (16 * requireContext().getResources().getDisplayMetrics().density);
        layout.setPadding(paddingPx, paddingPx / 2, paddingPx, paddingPx / 2);

        final EditText inputUsername = new EditText(themedContext);
        inputUsername.setHint("Username");
        inputUsername.setTextColor(0xFFFFFFFF);
        inputUsername.setHintTextColor(0x88FFFFFF);
        inputUsername.setInputType(InputType.TYPE_CLASS_TEXT);

        final EditText inputPassword = new EditText(themedContext);
        inputPassword.setHint("Password or Personal Access Token");
        inputPassword.setTextColor(0xFFFFFFFF);
        inputPassword.setHintTextColor(0x88FFFFFF);
        inputPassword.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        layout.addView(inputUsername);
        layout.addView(inputPassword);
        builder.setView(layout);

        builder.setPositiveButton("Clone", (dialog, which) -> {
            String username = inputUsername.getText().toString().trim();
            String password = inputPassword.getText().toString().trim();
            if (username.isEmpty() || password.isEmpty()) {
                Toast.makeText(getContext(), "Username and Password/Token are required", Toast.LENGTH_SHORT).show();
                return;
            }

            String authUrl = buildAuthenticatedUrl(repoUrl, username, password);
            Toast.makeText(getContext(), "Cloning repository...", Toast.LENGTH_SHORT).show();

            GitManager.getInstance().cloneRepository(getContext(), authUrl, mCurrentDir, (success, output) -> {
                if (getActivity() == null || !isAdded()) return;
                getActivity().runOnUiThread(() -> {
                    if (success) {
                        Toast.makeText(getContext(), "Repository cloned successfully", Toast.LENGTH_SHORT).show();
                        loadDirectory(mCurrentDir);
                    } else {
                        String errorMsg = (output != null && !output.trim().isEmpty()) ? output.trim() : "Authentication failed";
                        Toast.makeText(getContext(), "Clone failed: " + errorMsg, Toast.LENGTH_LONG).show();
                    }
                });
            });
        });
        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private String buildAuthenticatedUrl(String repoUrl, String username, String password) {
        try {
            String encodedUser = Uri.encode(username);
            String encodedPass = Uri.encode(password);

            String lower = repoUrl.toLowerCase();
            if (lower.startsWith("https://")) {
                String rest = repoUrl.substring("https://".length());
                if (rest.contains("@")) {
                    rest = rest.substring(rest.indexOf('@') + 1);
                }
                return "https://" + encodedUser + ":" + encodedPass + "@" + rest;
            } else if (lower.startsWith("http://")) {
                String rest = repoUrl.substring("http://".length());
                if (rest.contains("@")) {
                    rest = rest.substring(rest.indexOf('@') + 1);
                }
                return "http://" + encodedUser + ":" + encodedPass + "@" + rest;
            }
        } catch (Exception ignored) {}
        return repoUrl;
    }

    private String extractHostFromUrl(String repoUrl) {
        if (repoUrl == null) return "repository";
        try {
            Uri uri = Uri.parse(repoUrl);
            if (uri.getHost() != null && !uri.getHost().isEmpty()) {
                return uri.getHost();
            }
        } catch (Exception ignored) {}
        return "repository";
    }

    private void showCreateFileDialog() {
        if (getContext() == null) return;
        Context themedContext = new ContextThemeWrapper(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert);
        AlertDialog.Builder builder = new AlertDialog.Builder(themedContext);
        builder.setTitle("Create New File");

        final EditText input = new EditText(themedContext);
        input.setHint("File name");
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0x88FFFFFF);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        builder.setView(input);

        builder.setPositiveButton("Create", (dialog, which) -> {
            String fileName = input.getText().toString().trim();
            if (!fileName.isEmpty()) {
                File newFile = new File(mCurrentDir, fileName);
                if (newFile.exists()) {
                    Toast.makeText(getContext(), "File already exists", Toast.LENGTH_SHORT).show();
                } else {
                    try {
                        if (newFile.createNewFile()) {
                            Toast.makeText(getContext(), "File created", Toast.LENGTH_SHORT).show();
                            loadDirectory(mCurrentDir);
                            if (mPickerSelectionListener != null) {
                                FileSelectionListener pickerListener = mPickerSelectionListener;
                                mPickerSelectionListener = null;
                                setBottomBarVisible(false);
                                if (mBtnBottomBarOk != null) {
                                    mBtnBottomBarOk.setVisibility(View.VISIBLE);
                                }
                                pickerListener.onFileSelected(newFile);
                            } else if (mSelectionListener != null) {
                                mSelectionListener.onFileSelected(newFile);
                            }
                        } else {
                            Toast.makeText(getContext(), "Failed to create file", Toast.LENGTH_SHORT).show();
                        }
                    } catch (IOException e) {
                        Toast.makeText(getContext(), "Error creating file: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }
            }
        });
        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private void showCreateRepositoryDialog() {
        if (getContext() == null) return;
        Context themedContext = new ContextThemeWrapper(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert);
        AlertDialog.Builder builder = new AlertDialog.Builder(themedContext);
        builder.setTitle("Create New Repository");

        final EditText input = new EditText(themedContext);
        input.setHint("Repository name");
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0x88FFFFFF);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        builder.setView(input);

        builder.setPositiveButton("Create", (dialog, which) -> {
            String repoName = input.getText().toString().trim();
            if (!repoName.isEmpty()) {
                File newDir = new File(mCurrentDir, repoName);
                if (newDir.exists()) {
                    Toast.makeText(getContext(), "Directory already exists", Toast.LENGTH_SHORT).show();
                } else {
                    if (newDir.mkdirs()) {
                        Context ctx = getContext();
                        if (ctx != null) {
                            GitManager.getInstance().initRepository(ctx, newDir, (success, output) -> {
                                if (getActivity() != null) {
                                    getActivity().runOnUiThread(() -> {
                                        if (success) {
                                            Toast.makeText(getContext(), "Repository initialized", Toast.LENGTH_SHORT).show();
                                        } else {
                                            Toast.makeText(getContext(), "Failed to initialize git repository", Toast.LENGTH_SHORT).show();
                                        }
                                        loadDirectory(mCurrentDir);
                                    });
                                }
                            });
                        }
                        Toast.makeText(getContext(), "Creating repository...", Toast.LENGTH_SHORT).show();
                        loadDirectory(mCurrentDir);
                    } else {
                        Toast.makeText(getContext(), "Failed to create repository", Toast.LENGTH_SHORT).show();
                    }
                }
            }
        });
        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private void showCreateFolderDialog() {
        if (getContext() == null) return;
        Context themedContext = new ContextThemeWrapper(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert);
        AlertDialog.Builder builder = new AlertDialog.Builder(themedContext);
        builder.setTitle("Create New Directory");

        final EditText input = new EditText(themedContext);
        input.setHint("Directory name");
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0x88FFFFFF);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        builder.setView(input);

        builder.setPositiveButton("Create", (dialog, which) -> {
            String folderName = input.getText().toString().trim();
            if (!folderName.isEmpty()) {
                File newDir = new File(mCurrentDir, folderName);
                if (newDir.exists()) {
                    Toast.makeText(getContext(), "Directory already exists", Toast.LENGTH_SHORT).show();
                } else {
                    if (newDir.mkdirs()) {
                        Toast.makeText(getContext(), "Directory created", Toast.LENGTH_SHORT).show();
                        navigateToDirectory(newDir, true);
                    } else {
                        Toast.makeText(getContext(), "Failed to create directory", Toast.LENGTH_SHORT).show();
                    }
                }
            }
        });
        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private void showItemContextMenu(View anchor, FileEntry entry) {
        if (getContext() == null) return;
        List<FileAction> actions = FileActionRegistry.getAvailableActionsFor(entry);
        if (actions.isEmpty()) return;

        Context themedContext = new ContextThemeWrapper(requireContext(), android.R.style.Theme_DeviceDefault);
        PopupMenu popup = new PopupMenu(themedContext, anchor);

        for (int i = 0; i < actions.size(); i++) {
            popup.getMenu().add(0, i, i, actions.get(i).getTitle());
        }

        popup.setOnMenuItemClickListener(menuItem -> {
            int index = menuItem.getItemId();
            if (index >= 0 && index < actions.size()) {
                actions.get(index).execute(requireContext(), entry, this);
                return true;
            }
            return false;
        });
        popup.show();
    }

    @Override
    public void onDirectoryChanged(File newDir) {
        loadDirectory(newDir);
    }

    @Override
    public void onReloadRequested() {
        loadDirectory(mCurrentDir);
    }
}
