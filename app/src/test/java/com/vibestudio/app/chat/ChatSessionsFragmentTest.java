package com.vibestudio.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.vibestudio.app.R;
import com.vibestudio.app.chat.history.ChatHistoryStore;
import com.vibestudio.app.chat.history.ChatSessionRecord;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.chat.session.ChatSession;
import com.vibestudio.app.chat.session.ChatSessionManager;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.files.action.OpenScopedChatAction;
import com.vibestudio.app.files.model.DirectoryEntry;
import com.vibestudio.app.files.model.FileEntry;
import com.vibestudio.app.fragments.ChatFragment;
import com.vibestudio.app.fragments.ChatSessionsFragment;
import com.vibestudio.app.tab.TabItem;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.tab.TabType;
import com.vibestudio.app.ux.StatusBadgeView;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ChatSessionsFragmentTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Context mContext;
    private ChatHistoryStore mStore;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        TabManager.getInstance().clearAll();
        closeAllActiveSessions();
        mContext.deleteDatabase(DatabaseHelper.DATABASE_NAME);
        mStore = ChatHistoryStore.getInstance(mContext);
    }

    @After
    public void tearDown() {
        closeAllActiveSessions();
        TabManager.getInstance().clearAll();
    }

    private void closeAllActiveSessions() {
        for (ChatSession s : ChatSessionManager.getInstance().getSessions()) {
            ChatSessionManager.getInstance().closeSession(s.getId());
        }
    }

    private FragmentActivity mountFragment(ChatSessionsFragment fragment) {
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "chat_sessions")
                .commitNow();
        return activity;
    }

    private void layoutRecyclerView(RecyclerView rv) {
        rv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 1080, 1920);
    }

    @Test
    public void emptyHistoryAutoOpensFreshChildAndBackRevealsEmptyState() {
        ChatSessionsFragment fragment = new ChatSessionsFragment();
        mountFragment(fragment);

        View root = fragment.getView();
        assertNotNull(root);
        assertTrue("Empty history should auto-open a fresh child chat", fragment.isShowingChild());
        assertEquals(View.GONE, root.findViewById(R.id.chat_sessions_list_pane).getVisibility());
        assertEquals(View.VISIBLE, root.findViewById(R.id.chat_child_container).getVisibility());

        ChatFragment child = fragment.getActiveChatFragment();
        assertNotNull(child);
        View childRoot = child.getView();
        assertNotNull(childRoot);
        View btnBack = childRoot.findViewById(R.id.btn_chat_back);
        assertNotNull(btnBack);
        assertEquals("Child chat should show chevron-left back button", View.VISIBLE, btnBack.getVisibility());

        String autoSessionId = child.getChatSession().getId();
        btnBack.performClick();

        assertFalse("Clicking chevron-left should return to sessions list", fragment.isShowingChild());
        assertEquals(View.VISIBLE, root.findViewById(R.id.chat_sessions_list_pane).getVisibility());
        assertEquals(View.GONE, root.findViewById(R.id.chat_child_container).getVisibility());
        assertEquals(View.VISIBLE, root.findViewById(R.id.chat_sessions_empty_state).getVisibility());
        assertNull(ChatSessionManager.getInstance().getSession(autoSessionId));
    }

    @Test
    public void savedSessionsShowWorkspacePillStatusAndNavigateToChildAndBack() throws Exception {
        File projectDir = tempFolder.newFolder("my-project");
        long now = System.currentTimeMillis();

        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-idle", "Fix login flow", projectDir.getAbsolutePath(),
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.IDLE, now - 5000, now - 1000),
                Arrays.asList(
                        new ChatMessage("User", "Please fix login", true),
                        new ChatMessage("OpenAI (gpt-4o)", "Fixed login.", false).withModel("OpenAI", "gpt-4o")
                ),
                Collections.emptyList(),
                Collections.emptyList());

        // Simulate a session whose process crashed while RUNNING (not active in ChatSessionManager)
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-crashed", "Refactor parser", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.RUNNING, now - 2000, now),
                Collections.singletonList(new ChatMessage("User", "Refactor parser", true)),
                Collections.emptyList(),
                Collections.emptyList());

        ChatSessionsFragment fragment = new ChatSessionsFragment();
        mountFragment(fragment);

        View root = fragment.getView();
        assertNotNull(root);
        assertFalse("Non-empty history should open on sessions list", fragment.isShowingChild());
        assertEquals(View.VISIBLE, root.findViewById(R.id.chat_sessions_list_pane).getVisibility());

        RecyclerView rv = root.findViewById(R.id.rv_chat_sessions);
        layoutRecyclerView(rv);
        assertEquals(2, rv.getAdapter().getItemCount());

        // First row is most recently updated: sess-crashed -> displayed as INTERRUPTED with default Workspace pill
        View firstRow = rv.getLayoutManager().findViewByPosition(0);
        assertNotNull(firstRow);
        assertEquals("Refactor parser", ((TextView) firstRow.findViewById(R.id.tv_session_title)).getText().toString());
        assertEquals("Workspace", ((TextView) firstRow.findViewById(R.id.tv_session_workspace)).getText().toString());
        assertEquals("INTERRUPTED", ((StatusBadgeView) firstRow.findViewById(R.id.session_status_badge)).getText().toString());

        // Second row: sess-idle -> workspace pill "my-project" and status IDLE
        View secondRow = rv.getLayoutManager().findViewByPosition(1);
        assertNotNull(secondRow);
        assertEquals("Fix login flow", ((TextView) secondRow.findViewById(R.id.tv_session_title)).getText().toString());
        assertEquals("my-project", ((TextView) secondRow.findViewById(R.id.tv_session_workspace)).getText().toString());
        assertEquals("IDLE", ((StatusBadgeView) secondRow.findViewById(R.id.session_status_badge)).getText().toString());

        // Click second row to open child ChatFragment populated from SQLite
        secondRow.performClick();
        assertTrue(fragment.isShowingChild());
        ChatFragment child = fragment.getActiveChatFragment();
        assertNotNull(child);
        assertEquals("sess-idle", child.getChatSession().getId());

        LinearLayout chatContainer = child.getView().findViewById(R.id.chat_container);
        assertEquals(2, chatContainer.getChildCount());
        assertEquals("my-project", ((TextView) child.getView().findViewById(R.id.chat_header_subtitle)).getText().toString());
        assertEquals(View.GONE, child.getView().findViewById(R.id.chat_interrupted_bar).getVisibility());

        // Navigate back via chevron-left
        child.getView().findViewById(R.id.btn_chat_back).performClick();
        assertFalse(fragment.isShowingChild());
        assertEquals(View.VISIBLE, root.findViewById(R.id.chat_sessions_list_pane).getVisibility());
    }

    @Test
    public void interruptedSessionDisplaysBadgeAndResumeButtonCallsResumeInterrupted() {
        long now = System.currentTimeMillis();
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-interrupted", "Build APK", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.INTERRUPTED, now - 3000, now),
                Collections.singletonList(new ChatMessage("User", "Build it", true)),
                Collections.emptyList(),
                Collections.emptyList());

        ChatSessionsFragment fragment = new ChatSessionsFragment();
        mountFragment(fragment);

        RecyclerView rv = fragment.getView().findViewById(R.id.rv_chat_sessions);
        layoutRecyclerView(rv);
        View row = rv.getLayoutManager().findViewByPosition(0);
        assertNotNull(row);
        assertEquals("INTERRUPTED", ((StatusBadgeView) row.findViewById(R.id.session_status_badge)).getText().toString());

        // Tap card -> opens child with interrupted bar visible
        row.performClick();
        ChatFragment child = fragment.getActiveChatFragment();
        assertNotNull(child);
        View interruptedBar = child.getView().findViewById(R.id.chat_interrupted_bar);
        assertEquals(View.VISIBLE, interruptedBar.getVisibility());
        assertTrue(child.getChatSession().wasInterrupted());

        // Tap Resume -> invokes resumeInterrupted (transitions status out of INTERRUPTED & hides banner)
        child.getView().findViewById(R.id.btn_chat_resume).performClick();
        assertFalse(child.getChatSession().wasInterrupted());
        assertEquals(View.GONE, interruptedBar.getVisibility());
    }

    @Test
    public void clickingInterruptedBadgeOnCardOpensAndResumesImmediately() {
        long now = System.currentTimeMillis();
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-badge-resume", "Run tests", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.INTERRUPTED, now - 3000, now),
                Collections.singletonList(new ChatMessage("User", "Run tests", true)),
                Collections.emptyList(),
                Collections.emptyList());

        ChatSessionsFragment fragment = new ChatSessionsFragment();
        mountFragment(fragment);

        RecyclerView rv = fragment.getView().findViewById(R.id.rv_chat_sessions);
        layoutRecyclerView(rv);
        View row = rv.getLayoutManager().findViewByPosition(0);
        assertNotNull(row);

        row.findViewById(R.id.session_status_badge).performClick();

        assertTrue(fragment.isShowingChild());
        ChatFragment child = fragment.getActiveChatFragment();
        assertNotNull(child);
        assertEquals("sess-badge-resume", child.getChatSession().getId());
        assertFalse("Clicking INTERRUPTED badge should invoke resumeInterrupted immediately",
                child.getChatSession().wasInterrupted());
    }

    @Test
    public void openScopedChatActionOpensNewScopedSessionInsideChatSessionsFragment() throws Exception {
        File scopedDir = tempFolder.newFolder("scoped-app");
        FileEntry entry = new DirectoryEntry(scopedDir);

        OpenScopedChatAction action = new OpenScopedChatAction();
        action.execute(mContext, entry, null);

        TabItem tab = TabManager.getInstance().getActiveTab();
        assertNotNull(tab);
        assertEquals(TabType.CHAT, tab.getType());
        assertEquals("Chat: scoped-app", tab.getTitle());
        assertTrue(tab.getFragment() instanceof ChatSessionsFragment);

        ChatSessionsFragment host = (ChatSessionsFragment) tab.getFragment();
        mountFragment(host);

        assertTrue("Scoped chat should open directly into child ChatFragment", host.isShowingChild());
        ChatFragment child = host.getActiveChatFragment();
        assertNotNull(child);
        assertEquals(scopedDir.getAbsolutePath(), child.getChatSession().getWorkspacePath());
        assertEquals("scoped-app", ((TextView) child.getView().findViewById(R.id.chat_header_subtitle)).getText().toString());
        assertEquals(View.VISIBLE, child.getView().findViewById(R.id.btn_chat_back).getVisibility());
    }

    @Test
    public void openSavedSessionInNewTabOpensTaskbarTabAndSelectsExistingOnRepeat() throws Exception {
        File projectDir = tempFolder.newFolder("tab-project");
        long now = System.currentTimeMillis();
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-new-tab", "API migration", projectDir.getAbsolutePath(),
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.IDLE, now - 4000, now),
                Arrays.asList(
                        new ChatMessage("User", "Migrate endpoints", true),
                        new ChatMessage("OpenAI (gpt-4o)", "Done.", false).withModel("OpenAI", "gpt-4o")
                ),
                Collections.emptyList(),
                Collections.emptyList());

        ChatSessionsFragment listHost = new ChatSessionsFragment();
        mountFragment(listHost);
        TabManager.getInstance().openTab(TabType.CHAT, "Chat #1", listHost);

        listHost.openSavedSessionInNewTab("sess-new-tab");

        assertEquals(2, TabManager.getInstance().getTabs().size());
        TabItem openedTab = TabManager.getInstance().getActiveTab();
        assertNotNull(openedTab);
        assertEquals(TabType.CHAT, openedTab.getType());
        assertEquals("API migration", openedTab.getTitle());
        assertTrue(openedTab.getFragment() instanceof ChatSessionsFragment);

        ChatSessionsFragment newTabHost = (ChatSessionsFragment) openedTab.getFragment();
        mountFragment(newTabHost);
        assertTrue(newTabHost.isShowingChild());
        assertEquals("sess-new-tab", newTabHost.getActiveChatFragment().getChatSession().getId());

        // Switching back and invoking again should reuse the already-open tab instead of duplicating it
        TabManager.getInstance().selectTab(TabManager.getInstance().getTabs().get(0));
        listHost.openSavedSessionInNewTab("sess-new-tab");
        assertEquals(2, TabManager.getInstance().getTabs().size());
        assertEquals(openedTab, TabManager.getInstance().getActiveTab());
    }

    @Test
    public void deletingSessionClosesOtherOpenTabAndInvalidatesSharedSession() {
        long now = System.currentTimeMillis();
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-del-tab", "To delete", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.IDLE, now - 1000, now),
                Collections.singletonList(new ChatMessage("User", "Delete me", true)),
                Collections.emptyList(),
                Collections.emptyList());

        ChatSessionsFragment listHost = new ChatSessionsFragment();
        mountFragment(listHost);
        TabManager.getInstance().openTab(TabType.CHAT, "Chat #1", listHost);

        listHost.openSavedSessionInNewTab("sess-del-tab");
        assertEquals(2, TabManager.getInstance().getTabs().size());
        ChatSessionsFragment otherTabHost = (ChatSessionsFragment) TabManager.getInstance().getActiveTab().getFragment();
        mountFragment(otherTabHost);
        ChatSession sharedSession = otherTabHost.getActiveChatFragment().getChatSession();

        listHost.deleteSession("sess-del-tab");

        assertEquals("Deleting session must close the other tab hosting it", 1, TabManager.getInstance().getTabs().size());
        assertTrue("Shared ChatSession must be marked deleted", sharedSession.isDeleted());
        assertFalse(mStore.sessionExists("sess-del-tab"));
    }

    @Test
    public void nonInterruptedBadgeIsNotClickableSoRowHandlesClicks() {
        long now = System.currentTimeMillis();
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-error-badge", "Error session", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.ERROR, now - 3000, now - 1000),
                Collections.singletonList(new ChatMessage("User", "Hi", true)),
                Collections.emptyList(),
                Collections.emptyList());
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-idle-badge", "Idle session", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.IDLE, now - 2000, now),
                Collections.singletonList(new ChatMessage("User", "Hi", true)),
                Collections.emptyList(),
                Collections.emptyList());
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-int-badge", "Interrupted session", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.INTERRUPTED, now - 1000, now + 1000),
                Collections.singletonList(new ChatMessage("User", "Hi", true)),
                Collections.emptyList(),
                Collections.emptyList());

        ChatSessionsFragment fragment = new ChatSessionsFragment();
        mountFragment(fragment);

        RecyclerView rv = fragment.getView().findViewById(R.id.rv_chat_sessions);
        layoutRecyclerView(rv);

        View interruptedBadge = rv.getLayoutManager().findViewByPosition(0).findViewById(R.id.session_status_badge);
        View idleBadge = rv.getLayoutManager().findViewByPosition(1).findViewById(R.id.session_status_badge);
        View errorBadge = rv.getLayoutManager().findViewByPosition(2).findViewById(R.id.session_status_badge);

        assertTrue("INTERRUPTED badge should be clickable to resume", interruptedBadge.isClickable());
        assertTrue("INTERRUPTED badge should be focusable", interruptedBadge.isFocusable());
        assertFalse("IDLE badge must not be clickable or swallow row taps", idleBadge.isClickable());
        assertFalse("IDLE badge must not be focusable", idleBadge.isFocusable());
        assertFalse("ERROR badge must not be clickable or swallow row taps", errorBadge.isClickable());
        assertFalse("ERROR badge must not be focusable", errorBadge.isFocusable());
    }

    @Test
    public void recreatingActivityReusesRestoredChildFragmentAndPreservesDraftText() {
        long now = System.currentTimeMillis();
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-recreate", "Draft test", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.IDLE, now - 1000, now),
                Collections.singletonList(new ChatMessage("User", "Hello", true)),
                Collections.emptyList(),
                Collections.emptyList());

        org.robolectric.android.controller.ActivityController<FragmentActivity> controller =
                Robolectric.buildActivity(FragmentActivity.class).setup();
        ChatSessionsFragment host = new ChatSessionsFragment();
        controller.get().getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, host, "chat_sessions")
                .commitNow();

        host.openSavedSession("sess-recreate", false);
        ChatFragment originalChild = host.getActiveChatFragment();
        assertNotNull(originalChild);
        android.widget.EditText input = originalChild.getView().findViewById(R.id.chat_msg_input);
        input.setText("unsent draft message");

        controller.recreate();

        ChatSessionsFragment restoredHost = (ChatSessionsFragment) controller.get()
                .getSupportFragmentManager().findFragmentByTag("chat_sessions");
        assertNotNull(restoredHost);
        assertTrue(restoredHost.isShowingChild());
        ChatFragment restoredChild = restoredHost.getActiveChatFragment();
        assertNotNull(restoredChild);
        assertEquals("sess-recreate", restoredChild.getChatSession().getId());
        android.widget.EditText restoredInput = restoredChild.getView().findViewById(R.id.chat_msg_input);
        assertEquals("Restored child ChatFragment must preserve unsent draft text",
                "unsent draft message", restoredInput.getText().toString());
    }

    @Test
    public void omniBarProposesConversationsAndFiltersByQuery() {
        long now = System.currentTimeMillis();
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-alpha", "Refactor auth flow", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.INTERRUPTED, now - 2000, now - 1000),
                Collections.singletonList(new ChatMessage("User", "Auth", true)),
                Collections.emptyList(),
                Collections.emptyList());
        mStore.saveSessionWithInitialState(
                new ChatSessionRecord("sess-beta", "Fix Gradle build", null,
                        null, Collections.emptyList(), null, "OpenAI", "gpt-4o",
                        ChatSessionRecord.Status.IDLE, now - 5000, now - 3000),
                Collections.singletonList(new ChatMessage("User", "Gradle", true)),
                Collections.emptyList(),
                Collections.emptyList());

        ChatSessionsFragment fragment = new ChatSessionsFragment();
        mountFragment(fragment);

        View root = fragment.getView();
        assertNotNull(root);
        assertFalse(fragment.isShowingChild());

        View pill = root.findViewById(R.id.omni_bar_pill);
        android.widget.EditText input = root.findViewById(R.id.omni_bar_input);
        View overlay = root.findViewById(R.id.omni_dropdown_overlay);
        TextView section = root.findViewById(R.id.omni_dropdown_section);
        android.widget.FrameLayout listContainer = root.findViewById(R.id.omni_dropdown_list_container);

        assertEquals(View.GONE, overlay.getVisibility());

        pill.performClick();
        assertEquals(View.VISIBLE, overlay.getVisibility());
        assertEquals(mContext.getString(R.string.chat_omni_section_proposed), section.getText().toString());
        RecyclerView rv = (RecyclerView) listContainer.getChildAt(0);
        assertNotNull(rv);
        assertNotNull(rv.getAdapter());
        // 2 proposed sessions + 1 "New chat" action
        assertEquals(3, rv.getAdapter().getItemCount());

        input.setText("Gradle");
        assertEquals(mContext.getString(R.string.chat_omni_section_results), section.getText().toString());
        assertEquals(1, rv.getAdapter().getItemCount());

        layoutRecyclerView(rv);
        rv.getChildAt(0).performClick();
        assertEquals(View.GONE, overlay.getVisibility());
        assertTrue("Selecting a chat from OmniBar should open it", fragment.isShowingChild());
        assertEquals("sess-beta", fragment.getActiveChatFragment().getChatSession().getId());
    }
}
