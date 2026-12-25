package com.vibestudio.app.fragments;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.R;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.browser.BrowserManager;
import com.vibestudio.app.tab.TabItem;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.tab.TabType;
import com.vibestudio.app.ux.CardListUiState;
import com.vibestudio.app.ux.OmniBarComponent;
import com.vibestudio.app.ux.OmniBarUiState;
import com.vibestudio.app.ux.StatusBadgeView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class BrowserFragment extends Fragment implements BrowserManager.BrowserStateListener {

    private static final String TAG = "BrowserFragment";
    private static final int MAX_HISTORY_ENTRIES = 20;

    private static final class UrlSuggestion {
        final String title;
        final String url;
        final String badge;
        final StatusBadgeView.Tone badgeTone;

        UrlSuggestion(String title, String url, String badge, StatusBadgeView.Tone badgeTone) {
            this.title = title;
            this.url = url;
            this.badge = badge;
            this.badgeTone = badgeTone;
        }
    }

    private static final UrlSuggestion[] QUICK_LINKS = new UrlSuggestion[] {
            new UrlSuggestion("GitHub", "https://github.com", "QUICK", StatusBadgeView.Tone.NEUTRAL),
            new UrlSuggestion("Google", "https://google.com", "QUICK", StatusBadgeView.Tone.NEUTRAL),
            new UrlSuggestion("Android Developers", "https://developer.android.com", "DOCS", StatusBadgeView.Tone.NEUTRAL)
    };

    private OmniBarComponent mOmniBar;
    private FrameLayout mContainerView;
    private WebView mWebView;
    private int mSessionId = -1;
    private String mCurrentUrl = "";
    private final List<UrlSuggestion> mHistory = new ArrayList<>();
    private final Map<String, String> mOmniUrlTargets = new HashMap<>();

    public static BrowserFragment newInstance() {
        return new BrowserFragment();
    }

    public static BrowserFragment newInstance(WebView webView) {
        return newInstance(webView, -1);
    }

    public static BrowserFragment newInstance(WebView webView, int sessionId) {
        BrowserFragment fragment = new BrowserFragment();
        fragment.mWebView = webView;
        fragment.mSessionId = sessionId;
        return fragment;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.fragment_browser, container, false);

        mContainerView = root.findViewById(R.id.web_view_container);
        View omniBarView = root.findViewById(R.id.browser_omni_bar);

        Context context = getContext();
        if (mWebView == null && context != null) {
            mWebView = BrowserManager.getInstance().createWebView(context);
        }

        LogViewerService.getInstance().i("BrowserFragment", "onCreateView: mWebView=" + mWebView);
        if (mWebView != null) {
            if (mWebView.getParent() != null) {
                ((ViewGroup) mWebView.getParent()).removeView(mWebView);
            }
            mContainerView.addView(mWebView, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));

            String currentUrl = mWebView.getUrl();
            if (!TextUtils.isEmpty(currentUrl)) {
                mCurrentUrl = currentUrl;
                recordHistory(currentUrl, mWebView.getTitle());
            }
            BrowserManager.getInstance().setStateListener(mWebView, this);
        }

        if (omniBarView != null && mContainerView != null) {
            mOmniBar = new OmniBarComponent(omniBarView, mContainerView, new OmniBarComponent.Listener() {
                @Override
                public void onQueryChanged(String query) {
                    updateBrowserOmniBar(query);
                }

                @Override
                public void onItemSelected(String itemId) {
                    String targetUrl = mOmniUrlTargets.get(itemId);
                    if (!TextUtils.isEmpty(targetUrl)) {
                        navigateToUrl(targetUrl);
                    }
                }

                @Override
                public void onQuerySubmitted(String query) {
                    navigateToUrl(query);
                }
            });
            updateBrowserOmniBar("");
        }

        return root;
    }

    private void navigateToUrl(String rawInput) {
        String input = rawInput != null ? rawInput.trim() : "";
        if (!TextUtils.isEmpty(input) && mWebView != null) {
            boolean looksLikeUrl = input.contains(".") || input.startsWith("http://")
                    || input.startsWith("https://") || input.startsWith("localhost");
            String target = looksLikeUrl
                    ? input
                    : "https://www.google.com/search?q=" + Uri.encode(input);
            BrowserManager.getInstance().navigate(mWebView, target);
        }
    }

    private void recordHistory(String url, @Nullable String title) {
        if (TextUtils.isEmpty(url) || "about:blank".equals(url)) return;
        String displayTitle = !TextUtils.isEmpty(title) ? title : url;
        for (int i = 0; i < mHistory.size(); i++) {
            if (url.equals(mHistory.get(i).url)) {
                mHistory.remove(i);
                break;
            }
        }
        mHistory.add(0, new UrlSuggestion(displayTitle, url, "RECENT", StatusBadgeView.Tone.ACCENT));
        while (mHistory.size() > MAX_HISTORY_ENTRIES) {
            mHistory.remove(mHistory.size() - 1);
        }
    }

    private void updateBrowserOmniBar(String rawQuery) {
        Context context = getContext();
        if (mOmniBar == null || context == null) return;

        String query = rawQuery != null ? rawQuery.trim() : "";
        boolean isFiltering = !query.isEmpty() && !query.equals(mCurrentUrl);

        mOmniUrlTargets.clear();
        List<CardListUiState.Item> items = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();

        if (isFiltering) {
            boolean looksLikeUrl = query.contains(".") || query.startsWith("http://")
                    || query.startsWith("https://") || query.startsWith("localhost");
            String directTarget = looksLikeUrl
                    ? query
                    : "https://www.google.com/search?q=" + Uri.encode(query);
            String directTitle = looksLikeUrl ? query : "Search web for \"" + query + "\"";
            String directSubtitle = looksLikeUrl ? "Open URL directly" : "Google Search";
            String directBadge = looksLikeUrl ? "OPEN" : "SEARCH";
            mOmniUrlTargets.put("direct", directTarget);
            items.add(new CardListUiState.Item(
                    "direct",
                    directTitle,
                    directSubtitle,
                    false,
                    CardListUiState.IconTone.ACCENT,
                    looksLikeUrl ? R.drawable.ic_launcher_browser : R.drawable.ic_search,
                    null,
                    false,
                    directBadge,
                    StatusBadgeView.Tone.ACCENT));
            seenUrls.add(directTarget);
        }

        String needle = query.toLowerCase(Locale.ROOT);
        for (UrlSuggestion entry : mHistory) {
            if (seenUrls.contains(entry.url)) continue;
            if (!isFiltering || matchesUrlSuggestion(entry, needle)) {
                addUrlItem(items, seenUrls, "hist:" + entry.url, entry);
            }
        }
        for (UrlSuggestion entry : QUICK_LINKS) {
            if (seenUrls.contains(entry.url)) continue;
            if (!isFiltering || matchesUrlSuggestion(entry, needle)) {
                addUrlItem(items, seenUrls, "quick:" + entry.url, entry);
            }
        }

        mOmniBar.render(OmniBarUiState.builder()
                .visible(true)
                .inputMode(OmniBarUiState.InputMode.URL)
                .placeholder(context.getString(R.string.browser_omni_placeholder))
                .displayText(mCurrentUrl)
                .editUsesDisplayText(true)
                .leadingIconResId(R.drawable.ic_launcher_browser)
                .actionLabel(context.getString(R.string.browser_omni_go))
                .sectionTitle(context.getString(isFiltering
                        ? R.string.browser_omni_section_results
                        : R.string.browser_omni_section_proposed))
                .emptyMessage(context.getString(R.string.browser_omni_empty))
                .results(items)
                .build());
    }

    private boolean matchesUrlSuggestion(UrlSuggestion entry, String needle) {
        return entry.title.toLowerCase(Locale.ROOT).contains(needle)
                || entry.url.toLowerCase(Locale.ROOT).contains(needle);
    }

    private void addUrlItem(List<CardListUiState.Item> items,
                            Set<String> seenUrls,
                            String id,
                            UrlSuggestion suggestion) {
        seenUrls.add(suggestion.url);
        mOmniUrlTargets.put(id, suggestion.url);
        items.add(new CardListUiState.Item(
                id,
                suggestion.title,
                suggestion.url,
                false,
                CardListUiState.IconTone.NEUTRAL,
                R.drawable.ic_launcher_browser,
                null,
                false,
                suggestion.badge,
                suggestion.badgeTone));
    }

    @Override
    public void onUrlChanged(WebView view, String newUrl) {
        if (mWebView != null && mWebView == view) {
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    mCurrentUrl = newUrl != null ? newUrl : "";
                    recordHistory(mCurrentUrl, view.getTitle());
                    if (mOmniBar != null) {
                        updateBrowserOmniBar(mOmniBar.isExpanded() ? mOmniBar.getCurrentInputText() : "");
                    }
                });
            }
        }
    }

    @Override
    public void onTitleChanged(WebView view, String title) {
        if (mWebView != null && mWebView == view) {
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    if (!TextUtils.isEmpty(mCurrentUrl)) {
                        recordHistory(mCurrentUrl, title);
                        if (mOmniBar != null && mOmniBar.isExpanded()) {
                            updateBrowserOmniBar(mOmniBar.getCurrentInputText());
                        }
                    }
                    TabItem tab = TabManager.getInstance().findTabByFragment(BrowserFragment.this);
                    if (tab != null) {
                        tab.setTitle(title);
                        TabManager.getInstance().notifyTabUpdated(tab);
                    }
                });
            }
        }
    }

    @Override
    public void onFaviconChanged(WebView view, Bitmap favicon) {
        if (mWebView != null && mWebView == view) {
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    TabItem tab = TabManager.getInstance().findTabByFragment(BrowserFragment.this);
                    if (tab != null) {
                        tab.setFavicon(favicon);
                        TabManager.getInstance().notifyTabUpdated(tab);
                    }
                });
            }
        }
    }

    @Override
    public void onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCallback, WebChromeClient.FileChooserParams fileChooserParams) {
        if (getContext() == null) {
            if (filePathCallback != null) filePathCallback.onReceiveValue(null);
            return;
        }

        TabManager tabManager = TabManager.getInstance();
        TabItem currentBrowserTab = tabManager.getActiveTab();

        FilesFragment filesFragment = null;
        for (TabItem tab : tabManager.getTabs()) {
            if (tab.getType() == TabType.FILES) {
                tabManager.selectTab(tab);
                if (tab.getFragment() instanceof FilesFragment) {
                    filesFragment = (FilesFragment) tab.getFragment();
                }
                break;
            }
        }

        if (filesFragment == null) {
            TabItem newTab = tabManager.openTab(TabType.FILES);
            if (newTab != null && newTab.getFragment() instanceof FilesFragment) {
                filesFragment = (FilesFragment) newTab.getFragment();
            }
        }

        if (getActivity() != null) {
            getActivity().getSupportFragmentManager().executePendingTransactions();
        }

        filesFragment.startFilePickerMode("Select file to upload", file -> {
            if (file != null) {
                Uri uri = Uri.fromFile(file);
                filePathCallback.onReceiveValue(new Uri[]{ uri });
            } else {
                filePathCallback.onReceiveValue(null);
            }

            if (currentBrowserTab != null && tabManager.getTabs().contains(currentBrowserTab)) {
                tabManager.selectTab(currentBrowserTab);
            }
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        LogViewerService.getInstance().i("BrowserFragment", "onStart called for " + this);
    }

    public int getSessionId() {
        return mSessionId;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mSessionId > 0) {
            com.vibestudio.app.mcp.ToolSessionManager.getInstance().setActiveSession(com.vibestudio.app.mcp.ToolType.BROWSER, mSessionId);
        }
        LogViewerService.getInstance().i("BrowserFragment", "onResume called, mWebView=" + (mWebView != null));
        if (mWebView != null) {
            mWebView.post(() -> {
                if (mWebView != null) {
                    boolean attached = mWebView.isAttachedToWindow();
                    int w = mWebView.getWidth();
                    int h = mWebView.getHeight();
                    String url = mWebView.getUrl();
                    LogViewerService.getInstance().i("BrowserFragment", "mWebView.post inside onResume: attached=" + attached + ", size=" + w + "x" + h + ", url=" + url);
                    mWebView.onResume();
                    mWebView.invalidate();
                    mWebView.requestLayout();
                }
            });
        }
    }

    @Override
    public void onPause() {
        LogViewerService.getInstance().i("BrowserFragment", "onPause called");
        super.onPause();
    }

    @Override
    public void onStop() {
        LogViewerService.getInstance().i("BrowserFragment", "onStop called");
        super.onStop();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        LogViewerService.getInstance().i("BrowserFragment", "onHiddenChanged: hidden=" + hidden);
        if (mWebView != null && !hidden) {
            mWebView.post(() -> {
                if (mWebView != null) {
                    mWebView.onResume();
                    mWebView.invalidate();
                    mWebView.requestLayout();
                }
            });
        }
    }

    @Override
    public void onDestroyView() {
        if (mOmniBar != null) {
            mOmniBar.detach();
            mOmniBar = null;
        }
        if (mWebView != null) {
            BrowserManager.getInstance().setStateListener(mWebView, null);
        }
        if (mContainerView != null && mWebView != null) {
            mContainerView.removeView(mWebView);
        }
        super.onDestroyView();
    }

    public WebView getWebView() {
        return mWebView;
    }
}
