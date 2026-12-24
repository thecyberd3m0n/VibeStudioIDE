package com.vibestudio.app.fragments;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import com.vibestudio.app.R;
import com.vibestudio.app.activity.MainActivity;
import com.vibestudio.app.chat.connection.ModelConnectionManager;
import com.vibestudio.app.chat.history.ChatSessionRecord;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.chat.session.ChatSession;
import com.vibestudio.app.chat.session.ChatSessionManager;
import com.vibestudio.app.git.GitManager;
import com.vibestudio.app.tab.TabItem;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.tab.TabType;
import com.vibestudio.app.ux.CardListUiState;
import com.vibestudio.app.ux.ChatSessionsListComponent;
import com.vibestudio.app.ux.ChatSessionsUiState;
import com.vibestudio.app.ux.OmniBarComponent;
import com.vibestudio.app.ux.OmniBarUiState;
import com.vibestudio.app.ux.StatusBadgeView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Initial "Chat tool" view hosting the saved sessions list (parent) and an active {@link ChatFragment}
 * (child), navigating horizontally between them following the {@link com.vibestudio.app.git.GitStatusView}
 * pane-slide model.
 */
public class ChatSessionsFragment extends Fragment implements ChatFragment.NavigationHost {

    private static final String ARG_INITIAL_SESSION_ID = "initial_session_id";
    private static final String STATE_SHOWING_CHILD = "showing_child";
    private static final String STATE_ACTIVE_SESSION_ID = "active_session_id";
    private static final String STATE_DID_INITIAL_AUTO_OPEN = "did_initial_auto_open";
    private static final String TAG_CHILD_CHAT = "child_chat_fragment";
    private static final String OMNI_NEW_CHAT_ID = "action:new_chat";
    private static final int OMNI_MAX_PROPOSED = 8;
    private static final long SLIDE_DURATION_MS = 220L;

    private View mListPane;
    private View mChildContainer;
    private ChatSessionsListComponent mListComponent;
    private OmniBarComponent mOmniBar;
    private List<ChatSessionsUiState.Item> mLastRenderedSessions = Collections.emptyList();
    private String mFirstOmniSessionId;
    private String mLastOmniQuery = "";

    private boolean mShowingChild;
    private String mActiveSessionId;
    private boolean mDidInitialAutoOpen;
    private int mNavGeneration;
    private final Map<ChatSession, ChatSession.OnChatMessageListener> mObservedRunningSessions = new HashMap<>();

    public static ChatSessionsFragment newInstanceWithSession(ChatSession session) {
        ChatSessionsFragment fragment = new ChatSessionsFragment();
        Bundle args = new Bundle();
        if (session != null) {
            args.putString(ARG_INITIAL_SESSION_ID, session.getId());
        }
        fragment.setArguments(args);
        return fragment;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.fragment_chat_sessions, container, false);
        mListPane = root.findViewById(R.id.chat_sessions_list_pane);
        mChildContainer = root.findViewById(R.id.chat_child_container);

        mListComponent = new ChatSessionsListComponent(root, new ChatSessionsListComponent.Listener() {
            @Override
            public void onSessionClicked(String sessionId) {
                openSavedSession(sessionId, false);
            }

            @Override
            public void onSessionResumeClicked(String sessionId) {
                openSavedSession(sessionId, true);
            }

            @Override
            public void onSessionOpenInNewTabClicked(String sessionId) {
                openSavedSessionInNewTab(sessionId);
            }

            @Override
            public void onSessionDeleteClicked(String sessionId) {
                confirmDeleteSession(sessionId);
            }

            @Override
            public void onNewChatClicked() {
                openNewSession(null, true);
            }
        });

        View omniBarView = root.findViewById(R.id.chat_sessions_omni_bar);
        FrameLayout contentHost = root.findViewById(R.id.chat_sessions_content_host);
        if (omniBarView != null && contentHost != null) {
            mOmniBar = new OmniBarComponent(omniBarView, contentHost, new OmniBarComponent.Listener() {
                @Override
                public void onQueryChanged(String query) {
                    mLastOmniQuery = query != null ? query : "";
                    updateChatOmniBar(mLastOmniQuery);
                }

                @Override
                public void onItemSelected(String itemId) {
                    handleChatOmniSelection(itemId);
                }

                @Override
                public void onQuerySubmitted(String query) {
                    if (mFirstOmniSessionId != null) {
                        handleChatOmniSelection(mFirstOmniSessionId);
                    }
                }
            });
            updateChatOmniBar("");
        }

        if (savedInstanceState != null) {
            mShowingChild = savedInstanceState.getBoolean(STATE_SHOWING_CHILD, false);
            mActiveSessionId = savedInstanceState.getString(STATE_ACTIVE_SESSION_ID);
            mDidInitialAutoOpen = savedInstanceState.getBoolean(STATE_DID_INITIAL_AUTO_OPEN, false);
        }

        if (mShowingChild && mActiveSessionId != null) {
            ChatSession session = ChatSessionManager.getInstance().restoreSession(getContext(), mActiveSessionId);
            if (session != null) {
                openSession(session, false);
            } else {
                mShowingChild = false;
                mActiveSessionId = null;
                showListImmediately();
            }
        } else if (!mDidInitialAutoOpen) {
            mDidInitialAutoOpen = true;
            String initialSessionId = getArguments() != null ? getArguments().getString(ARG_INITIAL_SESSION_ID) : null;
            if (initialSessionId != null) {
                ChatSession initial = ChatSessionManager.getInstance().restoreSession(getContext(), initialSessionId);
                if (initial != null) {
                    openSession(initial, false);
                } else {
                    showListImmediately();
                }
            } else {
                List<ChatSessionRecord> saved = loadSavedSessions();
                if (saved.isEmpty()) {
                    openNewSession(null, false);
                } else {
                    mListPane.setVisibility(View.VISIBLE);
                    mChildContainer.setVisibility(View.GONE);
                    renderSessions(saved);
                }
            }
        } else {
            showListImmediately();
        }

        return root;
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_SHOWING_CHILD, mShowingChild);
        outState.putString(STATE_ACTIVE_SESSION_ID, mActiveSessionId);
        outState.putBoolean(STATE_DID_INITIAL_AUTO_OPEN, mDidInitialAutoOpen);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!mShowingChild) {
            refreshSessions();
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden && !mShowingChild) {
            refreshSessions();
        }
    }

    @Override
    public void onDestroyView() {
        if (mOmniBar != null) {
            mOmniBar.detach();
            mOmniBar = null;
        }
        super.onDestroyView();
        clearObservedRunningSessions();
    }

    @Override
    public void onNavigateBackFromChat() {
        navigateBack();
    }

    public boolean isShowingChild() {
        return mShowingChild;
    }

    @Nullable
    public ChatFragment getActiveChatFragment() {
        if (!mShowingChild || !isAdded()) return null;
        Fragment child = getChildFragmentManager().findFragmentByTag(TAG_CHILD_CHAT);
        return child instanceof ChatFragment ? (ChatFragment) child : null;
    }

    public void refreshActiveChangeset() {
        ChatFragment child = getActiveChatFragment();
        if (child != null) {
            child.refreshChangeset();
        }
    }

    public void closeActiveSession() {
        if (mActiveSessionId != null && findOtherTabForSession(mActiveSessionId) == null) {
            ChatSessionManager.getInstance().closeSession(mActiveSessionId);
        }
        mActiveSessionId = null;
        mShowingChild = false;
    }

    public void openNewSession(@Nullable String workspacePath, boolean animate) {
        Context ctx = getContext();
        ChatSession session = ChatSessionManager.getInstance().createSession(ctx, workspacePath);
        if (session != null) {
            openSession(session, animate);
        }
    }

    public void openSavedSession(String sessionId, boolean resumeIfInterrupted) {
        Context ctx = getContext();
        if (ctx == null || sessionId == null) return;
        ChatSession session = ChatSessionManager.getInstance().restoreSession(ctx, sessionId);
        if (session == null) {
            refreshSessions();
            return;
        }
        openSession(session, true);
        if (resumeIfInterrupted && session.wasInterrupted() && !session.isLoading()) {
            if (!ModelConnectionManager.getInstance().isConnectedAndConfigured(ctx)) {
                Toast.makeText(ctx, ModelConnectionManager.getInstance().getConnectionStatusMessage(ctx), Toast.LENGTH_LONG).show();
            }
            session.resumeInterrupted(ctx);
        }
    }

    public void openSavedSessionInNewTab(String sessionId) {
        Context ctx = getContext();
        if (ctx == null || sessionId == null) return;

        TabItem existing = findOtherTabForSession(sessionId);
        if (existing != null) {
            TabManager.getInstance().selectTab(existing);
            return;
        }

        ChatSession session = ChatSessionManager.getInstance().restoreSession(ctx, sessionId);
        if (session == null) {
            refreshSessions();
            return;
        }

        String tabTitle = null;
        if (session.getTitle() != null && !session.getTitle().trim().isEmpty()) {
            tabTitle = session.getTitle().trim();
        } else if (session.getWorkspacePath() != null && !session.getWorkspacePath().trim().isEmpty()) {
            tabTitle = "Chat: " + new File(session.getWorkspacePath()).getName();
        }
        TabManager.getInstance().openTab(TabType.CHAT, tabTitle, ChatSessionsFragment.newInstanceWithSession(session));
    }

    /** Navigates from the active child chat back to the sessions list; returns false if already on the list. */
    public boolean navigateBack() {
        if (!mShowingChild) return false;
        if (getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).hideSoftKeyboard();
        }

        final String leavingSessionId = mActiveSessionId;
        mShowingChild = false;
        mActiveSessionId = null;
        final int navGen = ++mNavGeneration;

        if (leavingSessionId != null && findOtherTabForSession(leavingSessionId) == null) {
            ChatSession leaving = ChatSessionManager.getInstance().getSession(leavingSessionId);
            if (leaving != null && !leaving.isPersisted() && !leaving.isLoading()) {
                ChatSessionManager.getInstance().closeSession(leavingSessionId);
            }
        }

        refreshSessions();

        Runnable finalizeBack = () -> {
            if (navGen != mNavGeneration || !isAdded()) return;
            FragmentManager childFm = getChildFragmentManager();
            Fragment existing = childFm.findFragmentByTag(TAG_CHILD_CHAT);
            if (existing != null) {
                childFm.beginTransaction().remove(existing).commitNowAllowingStateLoss();
            }
            if (leavingSessionId != null && findOtherTabForSession(leavingSessionId) == null) {
                ChatSession leaving = ChatSessionManager.getInstance().getSession(leavingSessionId);
                if (leaving != null && !leaving.isLoading()) {
                    ChatSessionManager.getInstance().closeSession(leavingSessionId);
                }
            }
        };

        slidePanes(mChildContainer, mListPane, false, navGen, finalizeBack);
        return true;
    }

    public void refreshSessions() {
        if (mListComponent == null) return;
        renderSessions(loadSavedSessions());
    }

    private void showListImmediately() {
        if (mListPane != null) mListPane.setVisibility(View.VISIBLE);
        if (mChildContainer != null) mChildContainer.setVisibility(View.GONE);
        refreshSessions();
    }

    private void openSession(ChatSession session, boolean animate) {
        if (!isAdded() || mListPane == null || mChildContainer == null) return;
        clearObservedRunningSessions();
        mActiveSessionId = session.getId();
        mShowingChild = true;
        final int navGen = ++mNavGeneration;

        Fragment existing = getChildFragmentManager().findFragmentByTag(TAG_CHILD_CHAT);
        boolean reuseExisting = existing instanceof ChatFragment
                && session.getId().equals(((ChatFragment) existing).getChatSession().getId());
        if (!reuseExisting) {
            getChildFragmentManager()
                    .beginTransaction()
                    .replace(R.id.chat_child_container, ChatFragment.newInstance(session), TAG_CHILD_CHAT)
                    .commitNowAllowingStateLoss();
        }

        if (animate) {
            slidePanes(mListPane, mChildContainer, true, navGen, null);
        } else {
            mListPane.animate().cancel();
            mChildContainer.animate().cancel();
            mListPane.setTranslationX(0);
            mChildContainer.setTranslationX(0);
            mListPane.setVisibility(View.GONE);
            mChildContainer.setVisibility(View.VISIBLE);
        }
    }

    /** Moves {@code outgoing} off screen and {@code incoming} in; forward navigation pushes from the right. */
    private void slidePanes(View outgoing, View incoming, boolean forward, int navGen, @Nullable Runnable onComplete) {
        if (outgoing == null || incoming == null || outgoing == incoming) {
            if (onComplete != null) onComplete.run();
            return;
        }
        int width = outgoing.getParent() instanceof View ? ((View) outgoing.getParent()).getWidth() : 0;
        if (width == 0) {
            outgoing.setVisibility(View.GONE);
            outgoing.setTranslationX(0);
            incoming.setTranslationX(0);
            incoming.setVisibility(View.VISIBLE);
            if (onComplete != null) onComplete.run();
            return;
        }
        float sign = forward ? 1f : -1f;
        incoming.animate().cancel();
        outgoing.animate().cancel();
        incoming.setTranslationX(sign * width);
        incoming.setVisibility(View.VISIBLE);
        incoming.animate().translationX(0).setDuration(SLIDE_DURATION_MS).start();
        outgoing.animate().translationX(-sign * width).setDuration(SLIDE_DURATION_MS).withEndAction(() -> {
            if (navGen != mNavGeneration) return;
            outgoing.setVisibility(View.GONE);
            outgoing.setTranslationX(0);
            if (onComplete != null) onComplete.run();
        }).start();
    }

    private List<ChatSessionRecord> loadSavedSessions() {
        Context ctx = getContext();
        if (ctx == null) return java.util.Collections.emptyList();
        return ChatSessionManager.getInstance().listSavedSessions(ctx);
    }

    private void renderSessions(List<ChatSessionRecord> records) {
        if (mListComponent == null) return;
        clearObservedRunningSessions();

        Context ctx = getContext();
        String defaultWorkspace = ctx != null ? ctx.getString(R.string.chat_sessions_default_workspace) : "Workspace";
        ChatSessionManager manager = ChatSessionManager.getInstance();
        GitManager gitManager = GitManager.getInstance();
        Map<String, Boolean> gitRepoMemo = new HashMap<>();

        List<ChatSessionsUiState.Item> items = new ArrayList<>(records.size());
        for (ChatSessionRecord rec : records) {
            String wsPath = rec.getWorkspacePath();
            String wsLabel = defaultWorkspace;
            boolean isGitRepo = false;
            if (wsPath != null && !wsPath.trim().isEmpty()) {
                File wsDir = new File(wsPath);
                String name = wsDir.getName();
                wsLabel = !name.isEmpty() ? name : wsPath;
                Boolean cached = gitRepoMemo.get(wsPath);
                if (cached == null) {
                    cached = gitManager.isGitRoot(wsDir) || gitManager.isGitRepository(wsDir);
                    gitRepoMemo.put(wsPath, cached);
                }
                isGitRepo = cached;
            }

            // Reconcile persisted status with live in-memory sessions:
            // a RUNNING DB row with no live active session means the previous process crashed mid-turn.
            ChatSession active = manager.getSession(rec.getId());
            ChatSessionRecord.Status effectiveStatus;
            if (active != null) {
                if (active.isLoading()) {
                    effectiveStatus = ChatSessionRecord.Status.RUNNING;
                    observeRunningSession(active);
                } else {
                    effectiveStatus = active.getStatus();
                }
            } else if (rec.getStatus() == ChatSessionRecord.Status.RUNNING) {
                effectiveStatus = ChatSessionRecord.Status.INTERRUPTED;
            } else {
                effectiveStatus = rec.getStatus();
            }

            items.add(new ChatSessionsUiState.Item(
                    rec.getId(),
                    rec.getTitle(),
                    wsLabel,
                    isGitRepo,
                    effectiveStatus,
                    rec.getUpdatedAt()));
        }

        mLastRenderedSessions = items;
        mListComponent.render(new ChatSessionsUiState(items));
        updateChatOmniBar(mOmniBar != null && mOmniBar.isExpanded() ? mLastOmniQuery : "");
    }

    private void handleChatOmniSelection(String itemId) {
        if (OMNI_NEW_CHAT_ID.equals(itemId)) {
            openNewSession(null, true);
            return;
        }
        for (ChatSessionsUiState.Item item : mLastRenderedSessions) {
            if (itemId.equals(item.id)) {
                openSavedSession(item.id, item.status == ChatSessionRecord.Status.INTERRUPTED);
                return;
            }
        }
    }

    private void updateChatOmniBar(String rawQuery) {
        Context ctx = getContext();
        if (mOmniBar == null || ctx == null) return;

        String query = rawQuery != null ? rawQuery.trim() : "";
        boolean isSearching = !query.isEmpty();
        String needle = query.toLowerCase(Locale.ROOT);

        List<CardListUiState.Item> results = new ArrayList<>();
        mFirstOmniSessionId = null;

        if (!isSearching) {
            // Propose active/interrupted sessions first, then recent conversations, plus New Chat
            List<ChatSessionsUiState.Item> prioritized = new ArrayList<>();
            for (ChatSessionsUiState.Item item : mLastRenderedSessions) {
                if (item.status == ChatSessionRecord.Status.RUNNING
                        || item.status == ChatSessionRecord.Status.INTERRUPTED) {
                    prioritized.add(item);
                }
            }
            for (ChatSessionsUiState.Item item : mLastRenderedSessions) {
                if (!prioritized.contains(item)) {
                    prioritized.add(item);
                }
            }
            for (int i = 0; i < prioritized.size() && results.size() < OMNI_MAX_PROPOSED; i++) {
                addSessionOmniItem(ctx, results, prioritized.get(i));
            }
            results.add(new CardListUiState.Item(
                    OMNI_NEW_CHAT_ID,
                    ctx.getString(R.string.chat_sessions_empty_cta),
                    ctx.getString(R.string.chat_sessions_empty_desc),
                    false,
                    CardListUiState.IconTone.ACCENT,
                    R.drawable.ic_chat_sparkle,
                    null,
                    false,
                    "NEW",
                    StatusBadgeView.Tone.ACCENT));
            if (mFirstOmniSessionId == null) {
                mFirstOmniSessionId = OMNI_NEW_CHAT_ID;
            }
        } else {
            for (ChatSessionsUiState.Item item : mLastRenderedSessions) {
                String title = item.title != null ? item.title : "";
                String ws = item.workspaceLabel != null ? item.workspaceLabel : "";
                String status = item.status.name();
                if (title.toLowerCase(Locale.ROOT).contains(needle)
                        || ws.toLowerCase(Locale.ROOT).contains(needle)
                        || status.toLowerCase(Locale.ROOT).contains(needle)) {
                    addSessionOmniItem(ctx, results, item);
                }
            }
        }

        mOmniBar.render(OmniBarUiState.builder()
                .visible(true)
                .inputMode(OmniBarUiState.InputMode.SEARCH)
                .placeholder(ctx.getString(R.string.chat_omni_placeholder))
                .leadingIconResId(R.drawable.ic_search)
                .sectionTitle(ctx.getString(isSearching
                        ? R.string.chat_omni_section_results
                        : R.string.chat_omni_section_proposed))
                .emptyMessage(ctx.getString(R.string.chat_omni_empty))
                .results(results)
                .build());
    }

    private void addSessionOmniItem(Context ctx,
                                    List<CardListUiState.Item> results,
                                    ChatSessionsUiState.Item session) {
        String title = session.title != null && !session.title.trim().isEmpty()
                ? session.title.trim()
                : ctx.getString(R.string.chat_sessions_untitled);
        String workspace = session.workspaceLabel != null && !session.workspaceLabel.isEmpty()
                ? session.workspaceLabel
                : ctx.getString(R.string.chat_sessions_default_workspace);

        StatusBadgeView.Tone badgeTone;
        String badgeText;
        switch (session.status) {
            case RUNNING:
                badgeTone = StatusBadgeView.Tone.ACCENT;
                badgeText = ctx.getString(R.string.chat_status_running);
                break;
            case INTERRUPTED:
                badgeTone = StatusBadgeView.Tone.WARN;
                badgeText = ctx.getString(R.string.chat_status_interrupted);
                break;
            case ERROR:
                badgeTone = StatusBadgeView.Tone.ERROR;
                badgeText = ctx.getString(R.string.chat_status_error);
                break;
            case STOPPED:
                badgeTone = StatusBadgeView.Tone.MUTED;
                badgeText = ctx.getString(R.string.chat_status_stopped);
                break;
            case IDLE:
            default:
                badgeTone = StatusBadgeView.Tone.NEUTRAL;
                badgeText = ctx.getString(R.string.chat_status_idle);
                break;
        }

        if (mFirstOmniSessionId == null) {
            mFirstOmniSessionId = session.id;
        }
        results.add(new CardListUiState.Item(
                session.id,
                title,
                workspace,
                false,
                session.isGitRepo ? CardListUiState.IconTone.SECONDARY : CardListUiState.IconTone.ACCENT,
                session.isGitRepo ? R.drawable.ic_git_repo : R.drawable.ic_folder,
                null,
                false,
                badgeText,
                badgeTone));
    }

    private void observeRunningSession(ChatSession session) {
        if (mObservedRunningSessions.containsKey(session)) return;
        ChatSession.OnChatMessageListener listener = new ChatSession.OnChatMessageListener() {
            @Override
            public void onMessageAdded(ChatMessage message) {}

            @Override
            public void onResponseLoading(boolean isLoading) {
                if (isLoading) return;
                android.app.Activity activity = getActivity();
                if (activity != null) {
                    activity.runOnUiThread(() -> {
                        if (isAdded() && !mShowingChild) {
                            refreshSessions();
                        }
                    });
                }
            }
        };
        session.addListener(listener);
        mObservedRunningSessions.put(session, listener);
    }

    private void clearObservedRunningSessions() {
        for (Map.Entry<ChatSession, ChatSession.OnChatMessageListener> entry : mObservedRunningSessions.entrySet()) {
            entry.getKey().removeListener(entry.getValue());
        }
        mObservedRunningSessions.clear();
    }

    public void deleteSession(String sessionId) {
        Context ctx = getContext();
        if (ctx == null || sessionId == null) return;
        ChatSessionManager.getInstance().deleteSavedSession(ctx, sessionId);
        TabItem openTab;
        while ((openTab = findOtherTabForSession(sessionId)) != null) {
            if (!TabManager.getInstance().closeTab(openTab)) {
                if (openTab.getFragment() instanceof ChatSessionsFragment) {
                    ((ChatSessionsFragment) openTab.getFragment()).navigateBack();
                }
                break;
            }
        }
        if (mShowingChild && sessionId.equals(mActiveSessionId)) {
            navigateBack();
        } else {
            refreshSessions();
        }
    }

    private void confirmDeleteSession(String sessionId) {
        Context ctx = getContext();
        if (ctx == null || sessionId == null) return;
        new AlertDialog.Builder(new ContextThemeWrapper(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert))
                .setTitle(R.string.chat_sessions_delete_title)
                .setMessage(R.string.chat_sessions_delete_message)
                .setPositiveButton(R.string.chat_sessions_delete_confirm, (dialog, which) -> deleteSession(sessionId))
                .setNegativeButton(R.string.onboarding_btn_cancel, null)
                .show();
    }

    @Nullable
    private TabItem findOtherTabForSession(String sessionId) {
        for (TabItem tab : TabManager.getInstance().getTabs()) {
            if (tab.getType() != TabType.CHAT) continue;
            Fragment f = tab.getFragment();
            if (f == this) continue;
            if (f instanceof ChatSessionsFragment) {
                ChatSessionsFragment other = (ChatSessionsFragment) f;
                String otherId = other.mShowingChild ? other.mActiveSessionId
                        : (!other.mDidInitialAutoOpen && other.getArguments() != null
                                ? other.getArguments().getString(ARG_INITIAL_SESSION_ID) : null);
                if (sessionId.equals(otherId)) return tab;
            } else if (f instanceof ChatFragment) {
                ChatSession s = ((ChatFragment) f).getChatSession();
                if (s != null && sessionId.equals(s.getId())) return tab;
            }
        }
        return null;
    }
}
