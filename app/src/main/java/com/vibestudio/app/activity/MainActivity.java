package com.vibestudio.app.activity;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import java.util.ArrayList;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.termux.terminal.TerminalSession;
import com.vibestudio.app.R;
import com.vibestudio.app.browser.BrowserManager;
import com.vibestudio.app.chat.router.AiRouter;
import com.vibestudio.app.fragments.BrowserFragment;
import com.vibestudio.app.chat.session.ChatSession;
import com.vibestudio.app.chat.session.ChatSessionManager;
import com.vibestudio.app.fragments.ChatFragment;
import com.vibestudio.app.fragments.ConflictEditorFragment;
import com.vibestudio.app.fragments.DiffEditorFragment;
import com.vibestudio.app.fragments.EditorFragment;
import com.vibestudio.app.fragments.FilesFragment;
import com.vibestudio.app.fragments.ImageViewerFragment;
import com.vibestudio.app.fragments.LauncherFragment;
import com.vibestudio.app.fragments.SettingsFragment;
import com.vibestudio.app.fragments.TerminalFragment;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.service.TerminalService;
import com.vibestudio.app.tab.TabItem;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.tab.TabType;
import com.vibestudio.app.terminal.TerminalSessionManager;
import com.vibestudio.app.git.GitManager;
import com.vibestudio.app.util.IntentUtils;

import com.vibestudio.app.ux.TaskbarComponent;
import com.vibestudio.app.ux.TaskbarUiState;

import java.io.File;
import java.util.List;

public class MainActivity extends FragmentActivity implements TabManager.TabListener, FilesFragment.FileSelectionListener {

    private TaskbarComponent mTaskbar;

    private View mBtnLauncherContainer;
    private TabManager mTabManager;
    private LauncherFragment mLauncherFragment;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        android.view.Window window = getWindow();
        if (window != null) {
            int bgColor = Color.parseColor("#0B0C0F");
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bgColor));
            window.setStatusBarColor(bgColor);
        }

        LogViewerService.getInstance().i("MainActivity", "MainActivity created with Tabbed Layout");

        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }

        TerminalService.start(this);

        mTaskbar = new TaskbarComponent(findViewById(android.R.id.content), new TaskbarComponent.Listener() {
            @Override
            public void onTabSelected(String tabId) {
                mTabManager.selectTabById(tabId);
            }

            @Override
            public void onTabCloseRequested(String tabId) {
                mTabManager.closeTabById(tabId);
            }
        });

        mBtnLauncherContainer = findViewById(R.id.btn_launcher_container);

        mTabManager = TabManager.getInstance();
        mTabManager.addListener(this);

        mLauncherFragment = new LauncherFragment();


        TerminalSessionManager.getInstance().setSessionEventListener(filePath -> {
            runOnUiThread(() -> openFileInEditor(filePath));
        });

        // Initialize dedicated background Git PTY session
        GitManager.getInstance().ensureGitSession(this);

        // Gather models for all configured providers on MainActivity start
        AiRouter.getInstance().gatherModelsForConfiguredProviders(this, null);

        // Big circle launcher button switches view directly to launcher (without creating a tab)
        mBtnLauncherContainer.setOnClickListener(v -> {
            hideSoftKeyboard();
            showLauncherOverlay();
        });

        renderTabs();
        if (mTabManager.getActiveTab() != null) {
            displayTabFragment(mTabManager.getActiveTab());
        } else {
            showLauncherOverlay();
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                TabItem activeTab = mTabManager.getActiveTab();
                if (activeTab != null) {
                    List<TabItem> tabs = mTabManager.getTabs();
                    int index = tabs.indexOf(activeTab);
                    if (index > 0) {
                        mTabManager.selectTab(tabs.get(index - 1));
                    } else {
                        showLauncherOverlay();
                    }
                } else {
                    finish();
                }
            }
        });

        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        TerminalService.start(this);
    }

    @Override
    public void onFileSelected(File file) {
        if (file != null) {
            if (isImageFile(file)) {
                openImageInViewer(file.getAbsolutePath());
            } else {
                openFileInEditor(file.getAbsolutePath());
            }
        }
    }

    public static boolean isImageFile(File file) {
        if (file == null || !file.exists() || file.isDirectory()) return false;
        String name = file.getName().toLowerCase();
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg")
                || name.endsWith(".webp") || name.endsWith(".gif") || name.endsWith(".bmp")
                || name.endsWith(".ico") || name.endsWith(".svg");
    }

    public void openImageInViewer(String filePath) {
        LogViewerService.getInstance().i("MainActivity", "openImageInViewer called for: " + filePath);
        File file = new File(filePath);
        String fileName = file.getName();

        for (TabItem tab : mTabManager.getTabs()) {
            if (tab.getType() == TabType.IMAGE && tab.getFragment() instanceof ImageViewerFragment) {
                ImageViewerFragment ivf = (ImageViewerFragment) tab.getFragment();
                if (filePath.equals(ivf.getFilePath())) {
                    mTabManager.selectTab(tab);
                    return;
                }
            }
        }

        ImageViewerFragment fragment = ImageViewerFragment.newInstance(filePath);
        mTabManager.openTab(TabType.IMAGE, fileName, fragment);
    }

    public void openFileInEditor(String filePath) {
        if (filePath != null && isImageFile(new File(filePath))) {
            openImageInViewer(filePath);
            return;
        }
        LogViewerService.getInstance().i("MainActivity", "openFileInEditor called for: " + filePath);
        File file = new File(filePath);
        String fileName = file.getName();

        // Check if a tab with this file path is already open
        for (TabItem tab : mTabManager.getTabs()) {
            if (tab.getType() == TabType.EDITOR && tab.getFragment() instanceof EditorFragment) {
                EditorFragment ef = (EditorFragment) tab.getFragment();
                if (filePath.equals(ef.getFilePath())) {
                    LogViewerService.getInstance().i("MainActivity", "Found existing Editor tab for: " + filePath + ", selecting tab");
                    mTabManager.selectTab(tab);
                    return;
                }
            }
        }

        // Open a new tab for this file
        LogViewerService.getInstance().i("MainActivity", "Opening new Editor tab for: " + fileName + " (" + filePath + ")");
        EditorFragment fragment = EditorFragment.newInstance(filePath);
        mTabManager.openTab(TabType.EDITOR, fileName, fragment);
    }

    public void openConflictInEditor(File repoDir, String relativePath) {
        File target = new File(repoDir, relativePath);
        for (TabItem tab : mTabManager.getTabs()) {
            if (tab.getFragment() instanceof ConflictEditorFragment
                    && target.equals(((ConflictEditorFragment) tab.getFragment()).getFile())) {
                mTabManager.selectTab(tab);
                return;
            }
        }
        mTabManager.openTab(TabType.EDITOR, "Conflict: " + target.getName(),
                ConflictEditorFragment.newInstance(repoDir, relativePath));
    }

    public void openDiffInEditor(String file1Path, String file2Path) {
        openDiffInEditor(file1Path, file2Path, DiffEditorFragment.Mode.AGENT, null);
    }

    /** @param title tab and header title; null derives it from the file names */
    public void openDiffInEditor(String file1Path, String file2Path, DiffEditorFragment.Mode mode, String title) {
        String f1 = new File(file1Path).getName();
        String f2 = new File(file2Path).getName();
        String tabTitle = title != null ? title : "Diff: " + f1 + " ↔ " + f2;

        for (TabItem tab : mTabManager.getTabs()) {
            if (tab.getType() == TabType.EDITOR && tab.getTitle() != null && tab.getTitle().startsWith("Diff: ")) {
                if (tabTitle.equals(tab.getTitle())) {
                    mTabManager.selectTab(tab);
                    return;
                }
            }
        }

        DiffEditorFragment fragment = DiffEditorFragment.newInstance(file1Path, file2Path, mode, title);
        fragment.setOnDiffRevertListener(new DiffEditorFragment.OnDiffRevertListener() {
            @Override
            public boolean onAcceptHunk(DiffEditorFragment frag, DiffEditorFragment.DiffHunk hunk, String file1, String file2) {
                boolean ok = frag.defaultApplyHunkAccept(hunk);
                notifyGitRefresh(file2);
                refreshActiveChatChangeset();
                return true;
            }

            @Override
            public boolean onRevertHunk(DiffEditorFragment frag, DiffEditorFragment.DiffHunk hunk, String file1, String file2) {
                boolean ok = frag.defaultApplyHunkRevert(hunk);
                notifyGitRefresh(file2);
                refreshActiveChatChangeset();
                return true;
            }

            @Override
            public boolean onRevertAll(DiffEditorFragment frag, String file1, String file2) {
                boolean ok = frag.defaultApplyRevertAll();
                notifyGitRefresh(file2);
                refreshActiveChatChangeset();
                return true;
            }

            private void notifyGitRefresh(String filePath) {
                if (filePath == null) return;
                File target = new File(filePath);
                File repoRoot = GitManager.getInstance().findGitRoot(target);
                if (repoRoot != null) {
                    Context ctx = getApplicationContext();
                    if (ctx != null) {
                        GitManager.getInstance().refreshRepositoryState(ctx, repoRoot, null);
                    }
                }
            }
        });
        mTabManager.openTab(TabType.EDITOR, tabTitle, fragment);
    }

    private void refreshActiveChatChangeset() {
        for (TabItem tab : mTabManager.getTabs()) {
            if (tab.getType() == TabType.CHAT && tab.getFragment() instanceof ChatFragment) {
                ChatFragment cf = (ChatFragment) tab.getFragment();
                cf.refreshChangeset();
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        TerminalSessionManager.getInstance().setSessionEventListener(null);
        mTabManager.removeListener(this);
    }

    public void hideSoftKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            View currentFocus = getCurrentFocus();
            if (currentFocus != null) {
                if (currentFocus.getWindowToken() != null) {
                    imm.hideSoftInputFromWindow(currentFocus.getWindowToken(), 0);
                }
                currentFocus.clearFocus();
            }
            if (getWindow() != null && getWindow().getDecorView() != null) {
                imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
            }
        }
    }

    public void showLauncherOverlay() {
        hideSoftKeyboard();
        mTabManager.clearActiveSelection();

        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction ft = fm.beginTransaction();

        // Re-instantiate launcher overlay if added to another FragmentManager
        if (mLauncherFragment.isAdded() && mLauncherFragment.getFragmentManager() != fm) {
            mLauncherFragment = new LauncherFragment();
        }

        // Hide all tabs
        for (TabItem tab : mTabManager.getTabs()) {
            Fragment f = tab.getFragment();
            if (f != null && f.isAdded() && f.getFragmentManager() == fm) {
                ft.hide(f);
            }
        }

        // Also hide any fragments attached to fm that are not launcher overlay
        for (Fragment f : fm.getFragments()) {
            if (f != null && f.isAdded() && f != mLauncherFragment && f.getFragmentManager() == fm) {
                ft.hide(f);
            }
        }

        if (!mLauncherFragment.isAdded()) {
            ft.add(R.id.content_frame, mLauncherFragment, "launcher_overlay");
        } else if (mLauncherFragment.getFragmentManager() == fm) {
            ft.show(mLauncherFragment);
        }

        ft.commitNowAllowingStateLoss();
        renderTabs();
    }

    public View getLauncherView() {
        FragmentManager fm = getSupportFragmentManager();
        if (mLauncherFragment == null) {
            mLauncherFragment = new LauncherFragment();
        }
        if (!mLauncherFragment.isAdded()) {
            fm.beginTransaction()
                    .add(R.id.content_frame, mLauncherFragment, "launcher_overlay")
                    .hide(mLauncherFragment)
                    .commitAllowingStateLoss();
            fm.executePendingTransactions();
        }
        return mLauncherFragment.getView();
    }

    public void selectNavigationItem(int navIndex) {
        TabType type;

        switch (navIndex) {
            case 2: // Terminal
                type = TabType.TERMINAL;
                break;
            case 3: // Chat
                type = TabType.CHAT;
                break;
            case 4: // Browser
                type = TabType.BROWSER;
                break;
            case 7: // Editor
                type = TabType.EDITOR;
                break;
            case 0: // Models
            case 1: // MCP
            case 6: // Logs
            default:
                type = TabType.SETTINGS;
                break;
        }

        // Search if tab of this type already exists and select it, or open a new one
        if (type != TabType.CHAT && type != TabType.EDITOR && type != TabType.TERMINAL && type != TabType.BROWSER) {
            for (TabItem tab : mTabManager.getTabs()) {
                if (tab.getType() == type) {
                    mTabManager.selectTab(tab);
                    return;
                }
            }
        }

        mTabManager.openTab(type);
    }

    @Override
    public void onTabAdded(TabItem tab) {
        renderTabs();
        if (tab.getFragment() != null) {
            if (mTabManager.getActiveTab() != tab) {
                FragmentManager fm = getSupportFragmentManager();
                Fragment f = tab.getFragment();
                if (!f.isAdded()) {
                    FragmentTransaction ft = fm.beginTransaction();
                    ft.add(R.id.content_frame, f, tab.getId());
                    ft.hide(f);
                    ft.commitAllowingStateLoss();
                } else if (f.getFragmentManager() == fm) {
                    FragmentTransaction ft = fm.beginTransaction();
                    ft.hide(f);
                    ft.commitAllowingStateLoss();
                }
            }
        }
    }

    @Override
    public void onTabRemoved(TabItem tab, int removedIndex) {
        Fragment frag = tab.getFragment();

        if (frag instanceof TerminalFragment) {
            TerminalSessionManager.getInstance().closeSession(((TerminalFragment) frag).getTerminalSession());
        } else if (frag instanceof ChatFragment) {
            ChatFragment cf = (ChatFragment) frag;
            if (cf.getChatSession() != null) {
                ChatSessionManager.getInstance().closeSession(cf.getChatSession().getId());
            }
        } else if (frag instanceof BrowserFragment) {
            BrowserManager.getInstance().closeWebView(((BrowserFragment) frag).getWebView());
        }

        if (frag != null) {
            FragmentManager fm = getSupportFragmentManager();
            if (frag.getFragmentManager() == fm) {
                fm.beginTransaction()
                        .remove(frag)
                        .commitAllowingStateLoss();
            }
        }
        renderTabs();
        if (mTabManager.getTabs().isEmpty()) {
            showLauncherOverlay();
        }
    }

    @Override
    public void onTabSelected(TabItem tab) {
        hideSoftKeyboard();
        renderTabs();
        displayTabFragment(tab);
    }

    @Override
    public void onTabUpdated(TabItem tab) {
        renderTabs();
    }

    private void displayTabFragment(TabItem activeTab) {
        if (activeTab == null || activeTab.getFragment() == null) return;

        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction ft = fm.beginTransaction();

        // Always hide launcher overlay when displaying active tab fragment
        if (mLauncherFragment != null && mLauncherFragment.isAdded() && mLauncherFragment.getFragmentManager() == fm) {
            ft.hide(mLauncherFragment);
        }

        Fragment target = activeTab.getFragment();

        for (TabItem tab : mTabManager.getTabs()) {
            Fragment f = tab.getFragment();
            if (f != null && f.isAdded() && f.getFragmentManager() == fm) {
                if (f == target) {
                    ft.show(f);
                } else {
                    ft.hide(f);
                }
            }
        }

        for (Fragment f : fm.getFragments()) {
            if (f != null && f.isAdded() && f != mLauncherFragment && f.getFragmentManager() == fm) {
                if (f == target) {
                    ft.show(f);
                } else {
                    ft.hide(f);
                }
            }
        }

        if (!target.isAdded()) {
            ft.add(R.id.content_frame, target, activeTab.getId());
        } else if (target.getFragmentManager() == fm) {
            ft.show(target);
        }

        ft.commitNowAllowingStateLoss();
    }

    /** Derives the taskbar uiState from TabManager and pushes it to the (purely visual) component. */
    private void renderTabs() {
        TabItem activeTab = mTabManager.getActiveTab();
        List<TaskbarUiState.Item> items = new ArrayList<>();
        for (TabItem tab : mTabManager.getTabs()) {
            items.add(new TaskbarUiState.Item(tab.getId(), tab.getTitle(), tab.getIcon(), tab.getIconResId(),
                    tab.getFavicon(), tab.isCloseable(), activeTab != null && activeTab.getId().equals(tab.getId())));
        }
        mTaskbar.render(new TaskbarUiState(items));
    }


    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action) || Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            List<Uri> uris = extractStreamUris(intent);
            if (uris != null && !uris.isEmpty()) {
                intent.setAction(null);
                intent.setData(null);
                openFilesTabWithSharedUris(uris);
                return;
            }
        }

        String url = IntentUtils.extractUrlFromIntent(intent);
        if (url != null && !url.isEmpty()) {
            intent.setAction(null);
            intent.setData(null);
            openBrowserTabWithUrl(url);
        }
    }

    private List<Uri> extractStreamUris(Intent intent) {
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri != null) {
                uris.add(uri);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                uris.addAll(list);
            }
        }
        return uris;
    }

    public FilesFragment openFilesTab() {
        FilesFragment fragment = null;
        for (TabItem tab : mTabManager.getTabs()) {
            if (tab.getType() == TabType.FILES) {
                mTabManager.selectTab(tab);
                if (tab.getFragment() instanceof FilesFragment) {
                    fragment = (FilesFragment) tab.getFragment();
                }
                break;
            }
        }
        if (fragment == null) {
            TabItem newTab = mTabManager.openTab(TabType.FILES);
            if (newTab != null && newTab.getFragment() instanceof FilesFragment) {
                fragment = (FilesFragment) newTab.getFragment();
            }
        }
        getSupportFragmentManager().executePendingTransactions();
        return fragment;
    }

    public void openFilesTabWithSharedUris(List<Uri> uris) {
        FilesFragment fragment = openFilesTab();
        if (fragment != null) {
            fragment.startPendingSharedFiles(uris);
        }
    }

    public void openBrowserTabWithUrl(String url) {
        WebView webView = BrowserManager.getInstance().createWebView(this);
        if (webView != null) {
            if (url != null && !url.isEmpty()) {
                BrowserManager.getInstance().navigate(webView, url);
            }
            mTabManager.openTab(TabType.BROWSER, BrowserFragment.newInstance(webView));
        }
    }
}