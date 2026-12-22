package com.vibestudio.app.chat.history;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.util.Base64;

import android.graphics.Bitmap;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.fragment.app.FragmentActivity;

import com.vibestudio.app.R;
import com.vibestudio.app.chat.model.AiResponse;
import com.vibestudio.app.chat.model.ChatAttachment;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.chat.provider.AbstractAiProvider;
import com.vibestudio.app.chat.router.AiRouter;
import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;
import com.vibestudio.app.chat.session.ChatSession;
import com.vibestudio.app.chat.session.ChatSessionManager;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.fragments.ChatFragment;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ChatHistoryStoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Context mContext;
    private DatabaseHelper mDbHelper;
    private ChatHistoryStore mStore;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        mContext.deleteDatabase(DatabaseHelper.DATABASE_NAME);
        mDbHelper = DatabaseHelper.getInstance(mContext);
        mStore = new ChatHistoryStore(mContext, mDbHelper, ChatHistoryStore.MAX_SESSIONS);
    }

    @Test
    public void roundTripSessionMessagesModelIdAttachmentsPermissionsAndChangesets() throws Exception {
        long now = System.currentTimeMillis();
        String sessionId = "session-roundtrip-1";
        File workspace = tempFolder.newFolder("ws");
        File trackedFile = new File(workspace, "hello.txt");
        try (FileWriter fw = new FileWriter(trackedFile)) {
            fw.write("original line\n");
        }

        // Create a real persistent backup via WorkspaceChangesetTracker
        File backupDir = mStore.getSessionBackupDir(sessionId);
        WorkspaceChangesetTracker tracker = WorkspaceChangesetTracker.forBackupDir(mContext, backupDir, null);
        assertTrue(tracker.recordPreEditState(trackedFile.getAbsolutePath()));
        try (FileWriter fw = new FileWriter(trackedFile)) {
            fw.write("edited line\nsecond line\n");
        }

        ChatSessionRecord initialRecord = new ChatSessionRecord(
                sessionId,
                "Fix login bug",
                workspace.getAbsolutePath(),
                "reviewer",
                Arrays.asList("file", "terminal"),
                "editor_replace_lines",
                "GitHub Copilot",
                "gpt-4o",
                ChatSessionRecord.Status.IDLE,
                now,
                now
        );

        String fileBytesB64 = Base64.encodeToString("sample attachment payload".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        ChatAttachment fileAttachment = new ChatAttachment("spec.txt", "text/plain", fileBytesB64, ChatAttachment.AttachmentType.FILE);

        ChatMessage welcome = new ChatMessage("Assistant", "Hello!", false);
        ChatMessage userMsg = new ChatMessage("User", "Please inspect spec.txt", true, Collections.singletonList(fileAttachment));
        ChatMessage reasoning = new ChatMessage("Assistant", "Thinking step by step", false, ChatMessage.MessageType.REASONING)
                .withModel("GitHub Copilot", "gpt-4o");
        JSONObject toolArgs = new JSONObject().put("path", trackedFile.getAbsolutePath());
        ChatMessage toolCall = new ChatMessage("Assistant",
                new JSONObject().put("tool", "file_get_info").put("args", toolArgs).toString(),
                false, ChatMessage.MessageType.TOOL_CALL, "file_get_info", toolArgs)
                .withModel("GitHub Copilot", "gpt-4o")
                .withToolLink("call_abc123", "turn_1", "{\"encrypted\":\"blob\"}", "responses");
        ChatMessage toolResult = new ChatMessage("System Tool", "[MCP Tool Execution Output]\n{\"status\":\"ok\"}", true,
                ChatMessage.MessageType.TOOL_RESULT, "file_get_info", null)
                .withToolLink("call_abc123", "turn_1", null, null);
        ChatMessage finalReply = new ChatMessage("Assistant", "All done!", false)
                .withModel("GitHub Copilot", "gpt-4o");

        List<ChatSessionRecord.Permission> perms = Arrays.asList(
                new ChatSessionRecord.Permission(ChatSessionRecord.Permission.TYPE_SUDO, "", true, now),
                new ChatSessionRecord.Permission(ChatSessionRecord.Permission.TYPE_PATH, "/data/extra", true, now)
        );

        mStore.saveSessionWithInitialState(initialRecord, Arrays.asList(welcome, userMsg), perms, tracker.getChanges());
        mStore.appendMessages(sessionId, Arrays.asList(reasoning, toolCall, toolResult, finalReply));

        // Load purely from database
        ChatSessionRecord.LoadedSession loaded = mStore.loadSession(sessionId);
        assertNotNull(loaded);

        ChatSessionRecord s = loaded.getSession();
        assertEquals(sessionId, s.getId());
        assertEquals("Fix login bug", s.getTitle());
        assertEquals(workspace.getAbsolutePath(), s.getWorkspacePath());
        assertEquals("reviewer", s.getActiveAgentName());
        assertEquals(Arrays.asList("file", "terminal"), s.getLoadedSkills());
        assertEquals("editor_replace_lines", s.getLastToolName());
        assertEquals("GitHub Copilot", s.getLastProvider());
        assertEquals("gpt-4o", s.getLastModel());
        assertEquals(ChatSessionRecord.Status.IDLE, s.getStatus());

        // Messages + model_id bindings + replay state + attachments
        assertEquals(6, loaded.getMessages().size());
        assertEquals("Assistant", loaded.getMessages().get(0).getSender());
        assertNull(loaded.getMessages().get(0).getModelId());

        ChatMessage loadedUser = loaded.getMessages().get(1);
        assertEquals("User", loadedUser.getSender());
        assertTrue(loadedUser.hasAttachments());
        assertEquals("spec.txt", loadedUser.getAttachments().get(0).getName());
        assertEquals(fileBytesB64, loadedUser.getAttachments().get(0).getBase64Data());

        ChatMessage loadedReasoning = loaded.getMessages().get(2);
        assertEquals(ChatMessage.MessageType.REASONING, loadedReasoning.getType());
        assertEquals("GitHub Copilot", loadedReasoning.getProviderName());
        assertEquals("gpt-4o", loadedReasoning.getModelId());
        assertEquals("GitHub Copilot gpt-4o", loadedReasoning.getSender());

        ChatMessage loadedCall = loaded.getMessages().get(3);
        assertEquals("call_abc123", loadedCall.getCallId());
        assertEquals("turn_1", loadedCall.getTurnId());
        assertEquals("{\"encrypted\":\"blob\"}", loadedCall.getCallState());
        assertEquals("responses", loadedCall.getCallStateKind());
        assertEquals("file_get_info", loadedCall.getToolName());
        assertEquals(trackedFile.getAbsolutePath(), loadedCall.getToolArgs().getString("path"));
        assertEquals("gpt-4o", loadedCall.getModelId());

        ChatMessage loadedResult = loaded.getMessages().get(4);
        assertEquals("System Tool", loadedResult.getSender());
        assertEquals("call_abc123", loadedResult.getCallId());
        assertEquals("turn_1", loadedResult.getTurnId());

        ChatMessage loadedFinal = loaded.getMessages().get(5);
        assertEquals("GitHub Copilot gpt-4o", loadedFinal.getSender());
        assertEquals("gpt-4o", loadedFinal.getModelId());

        // Permissions helper table
        assertEquals(2, loaded.getPermissions().size());
        assertEquals(ChatSessionRecord.Permission.TYPE_SUDO, loaded.getPermissions().get(0).getType());
        assertTrue(loaded.getPermissions().get(0).isGranted());
        assertEquals(ChatSessionRecord.Permission.TYPE_PATH, loaded.getPermissions().get(1).getType());
        assertEquals("/data/extra", loaded.getPermissions().get(1).getTarget());

        // Changesets persisted and usable for rollback after restart
        assertEquals(1, loaded.getChangesets().size());
        ChatSession restored = ChatSession.restore(mContext, loaded, mStore, AiRouter.getInstance());
        assertNotNull(restored);
        WorkspaceChangesetTracker restoredTracker = restored.getChangesetTracker(mContext);
        assertEquals(1, restoredTracker.getChanges().size());
        assertTrue(restoredTracker.rollbackAll());
        assertTrue(mStore.loadSession(sessionId).getChangesets().isEmpty());
    }

    @Test
    public void upgradeFromVersion2PreservesApiKeysAndSettings() {
        String dbPath = mContext.getDatabasePath(DatabaseHelper.DATABASE_NAME).getAbsolutePath();
        mDbHelper.close();
        mContext.deleteDatabase(DatabaseHelper.DATABASE_NAME);

        // Manually create a v2 database with existing user data
        SQLiteDatabase v2 = SQLiteDatabase.openOrCreateDatabase(dbPath, null);
        v2.execSQL("CREATE TABLE api_keys (_id INTEGER PRIMARY KEY AUTOINCREMENT, provider TEXT UNIQUE NOT NULL, key_value TEXT NOT NULL);");
        v2.execSQL("CREATE TABLE settings (_id INTEGER PRIMARY KEY AUTOINCREMENT, setting_key TEXT UNIQUE NOT NULL, setting_value TEXT NOT NULL);");
        ContentValues kv = new ContentValues();
        kv.put("provider", "OpenAI");
        kv.put("key_value", "sk-secret");
        v2.insert("api_keys", null, kv);
        ContentValues sv = new ContentValues();
        sv.put("setting_key", "env_initialized");
        sv.put("setting_value", "true");
        v2.insert("settings", null, sv);
        v2.setVersion(2);
        v2.close();

        DatabaseHelper upgraded = new DatabaseHelper(mContext);
        assertEquals("sk-secret", upgraded.getApiKey("OpenAI"));
        assertTrue(upgraded.isEnvInitialized());

        ChatHistoryStore store = new ChatHistoryStore(mContext, upgraded, ChatHistoryStore.MAX_SESSIONS);
        assertTrue(store.listSessions().isEmpty());
    }

    @Test
    public void enforcesMaxSessionRetentionLimitAndCleansFiles() {
        ChatHistoryStore cappedStore = new ChatHistoryStore(mContext, mDbHelper, 3);
        long baseTime = 1_000_000L;

        for (int i = 1; i <= 5; i++) {
            String id = "sess-" + i;
            ChatSessionRecord rec = new ChatSessionRecord(
                    id, "Session " + i, null, null, Collections.emptyList(),
                    null, null, null, ChatSessionRecord.Status.IDLE, baseTime + i, baseTime + i);
            String b64 = Base64.encodeToString(("data-" + i).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            ChatMessage msg = new ChatMessage("User", "hi " + i, true,
                    Collections.singletonList(new ChatAttachment("a.txt", "text/plain", b64, ChatAttachment.AttachmentType.FILE)));
            cappedStore.saveSessionWithInitialState(rec, Collections.singletonList(msg), null, null);
        }

        List<ChatSessionRecord> remaining = cappedStore.listSessions();
        assertEquals(3, remaining.size());
        assertEquals("sess-5", remaining.get(0).getId());
        assertEquals("sess-4", remaining.get(1).getId());
        assertEquals("sess-3", remaining.get(2).getId());

        assertFalse(cappedStore.sessionExists("sess-1"));
        assertFalse(cappedStore.sessionExists("sess-2"));
        assertFalse(new File(mContext.getFilesDir(), "chat_attachments/sess-1").exists());
        assertFalse(new File(mContext.getFilesDir(), "chat_attachments/sess-2").exists());
        assertTrue(new File(mContext.getFilesDir(), "chat_attachments/sess-5").exists());
    }

    @Test
    public void restoresInterruptedSessionAndHealsOrphanedToolCall() throws Exception {
        long now = System.currentTimeMillis();
        String sessionId = "crashed-mid-tool";
        ChatSessionRecord crashedRecord = new ChatSessionRecord(
                sessionId, "Run build", null, null, Collections.singletonList("terminal"),
                "execute_command", "Gemini", "gemini-2.5-pro",
                ChatSessionRecord.Status.RUNNING, now, now);

        JSONObject args = new JSONObject().put("command", "./build.sh");
        ChatMessage user = new ChatMessage("User", "Build the app", true);
        ChatMessage orphanedCall = new ChatMessage("Assistant",
                new JSONObject().put("tool", "execute_command").put("args", args).toString(),
                false, ChatMessage.MessageType.TOOL_CALL, "execute_command", args)
                .withModel("Gemini", "gemini-2.5-pro")
                .withToolLink("call_orphan_1", "turn_crash", "sig-xyz", "gemini");

        mStore.saveSessionWithInitialState(crashedRecord, Arrays.asList(user, orphanedCall), null, null);

        // Restore as if app relaunched after a crash
        ChatSessionRecord.LoadedSession loaded = mStore.loadSession(sessionId);
        ChatSession restored = ChatSession.restore(mContext, loaded, mStore, AiRouter.getInstance());

        assertTrue(restored.wasInterrupted());
        assertEquals(ChatSessionRecord.Status.INTERRUPTED, restored.getStatus());
        assertTrue(restored.getMcpClientManager().isSkillLoaded("terminal"));

        List<ChatMessage> msgs = restored.getMessages();
        assertEquals(3, msgs.size());
        ChatMessage syntheticResult = msgs.get(2);
        assertEquals(ChatMessage.MessageType.ERROR, syntheticResult.getType());
        assertEquals("call_orphan_1", syntheticResult.getCallId());
        assertEquals("turn_crash", syntheticResult.getTurnId());
        assertEquals(ChatSession.INTERRUPTED_TOOL_RESULT_TEXT, syntheticResult.getText());

        // Verify the healed state was also persisted in SQLite
        ChatSessionRecord.LoadedSession reloaded = mStore.loadSession(sessionId);
        assertEquals(ChatSessionRecord.Status.INTERRUPTED, reloaded.getSession().getStatus());
        assertEquals(3, reloaded.getMessages().size());
    }

    @Test
    public void continuousPersistenceDuringLiveTurnAndContinuationAfterRestore() throws Exception {
        File workspace = tempFolder.newFolder("live_ws");
        StubProvider provider = new StubProvider();
        provider.enqueue("{\"tool\":\"task_complete\",\"args\":{\"summary\":\"First answer\"}}");
        provider.enqueue("{\"tool\":\"task_complete\",\"args\":{\"summary\":\"Continued answer\"}}");

        AiRouter router = new AiRouter();
        router.registerProvider(provider);
        router.saveActiveSelection(mContext, provider.getName(), "stub-v1");
        mDbHelper.saveApiKey(provider.getName(), "test-key");

        ChatSession session = new ChatSession(workspace.getAbsolutePath(), router, mStore);
        session.sendMessage(mContext, "/file Hello world");
        waitUntilIdle(session);

        // Verify session was continuously persisted to SQLite
        ChatSessionRecord.LoadedSession saved = mStore.loadSession(session.getId());
        assertNotNull(saved);
        assertEquals(ChatSessionRecord.Status.IDLE, saved.getSession().getStatus());
        assertTrue(saved.getSession().getLoadedSkills().contains("file"));
        assertEquals("stub-v1", saved.getSession().getLastModel());
        assertEquals("First answer", saved.getMessages().get(saved.getMessages().size() - 1).getText());

        // Reconstruct a brand-new ChatSession purely from SQLite and continue conversation
        ChatSession restored = ChatSession.restore(mContext, saved, mStore, router);
        restored.sendMessage(mContext, "Follow up question");
        waitUntilIdle(restored);

        // Provider should have received full prior history + new user prompt
        assertEquals(2, provider.capturedHistories.size());
        List<ChatMessage> secondRequestHistory = provider.capturedHistories.get(1);
        assertTrue(secondRequestHistory.size() >= 4);
        assertEquals("First answer", secondRequestHistory.get(secondRequestHistory.size() - 2).getText());
        assertEquals("Follow up question", secondRequestHistory.get(secondRequestHistory.size() - 1).getText());

        ChatSessionRecord.LoadedSession afterContinue = mStore.loadSession(session.getId());
        assertEquals("Continued answer", afterContinue.getMessages().get(afterContinue.getMessages().size() - 1).getText());
        assertEquals(ChatSessionRecord.Status.IDLE, afterContinue.getSession().getStatus());
    }

    @Test
    public void resumeInterruptedAndRetrySyncWithDatabase() throws Exception {
        StubProvider provider = new StubProvider();
        provider.enqueueError("temporary failure");
        provider.enqueue("{\"tool\":\"task_complete\",\"args\":{\"summary\":\"Recovered after retry\"}}");

        AiRouter router = new AiRouter();
        router.registerProvider(provider);
        router.saveActiveSelection(mContext, provider.getName(), "stub-v1");
        mDbHelper.saveApiKey(provider.getName(), "test-key");

        long now = System.currentTimeMillis();
        String sessionId = "resume-retry-session";
        ChatSessionRecord interrupted = new ChatSessionRecord(
                sessionId, "Resume task", null, null, Collections.emptyList(),
                null, provider.getName(), "stub-v1", ChatSessionRecord.Status.RUNNING, now, now);
        mStore.saveSessionWithInitialState(interrupted,
                Arrays.asList(new ChatMessage("Assistant", "Hello!", false), new ChatMessage("User", "Continue work", true)),
                null, null);

        ChatSession restored = ChatSession.restore(mContext, mStore.loadSession(sessionId), mStore, router);
        assertTrue(restored.wasInterrupted());

        // Resume triggers a turn that fails -> status ERROR and error message persisted
        restored.resumeInterrupted(mContext);
        waitUntilIdle(restored);
        ChatSessionRecord.LoadedSession afterErr = mStore.loadSession(sessionId);
        assertEquals(ChatSessionRecord.Status.ERROR, afterErr.getSession().getStatus());
        assertEquals(ChatMessage.MessageType.ERROR, afterErr.getMessages().get(afterErr.getMessages().size() - 1).getType());

        // Retry deletes the persisted ERROR row and completes cleanly
        restored.retry(mContext);
        waitUntilIdle(restored);
        ChatSessionRecord.LoadedSession afterRetry = mStore.loadSession(sessionId);
        assertEquals(ChatSessionRecord.Status.IDLE, afterRetry.getSession().getStatus());
        assertEquals("Recovered after retry", afterRetry.getMessages().get(afterRetry.getMessages().size() - 1).getText());
        for (ChatMessage m : afterRetry.getMessages()) {
            assertFalse("Error row should have been deleted on retry", m.isError());
        }
    }

    @Test
    public void restoredSessionPopulatesChatFragmentViewsPurelyFromDatabase() throws Exception {
        File workspace = tempFolder.newFolder("view_ws");
        File editedFile = new File(workspace, "app.txt");
        try (FileWriter fw = new FileWriter(editedFile)) {
            fw.write("before\n");
        }

        String sessionId = "view-restore-session";
        ChatHistoryStore store = ChatHistoryStore.getInstance(mContext);
        WorkspaceChangesetTracker tracker = WorkspaceChangesetTracker.forBackupDir(
                mContext, store.getSessionBackupDir(sessionId), null);
        assertTrue(tracker.recordPreEditState(editedFile.getAbsolutePath()));
        try (FileWriter fw = new FileWriter(editedFile)) {
            fw.write("after\n");
        }

        // Real 4x4 PNG attachment so BitmapFactory decodes a valid thumbnail purely from disk
        Bitmap bmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 100, pngOut);
        String pngB64 = Base64.encodeToString(pngOut.toByteArray(), Base64.NO_WRAP);
        ChatAttachment photo = new ChatAttachment("screen.png", "image/png", pngB64, ChatAttachment.AttachmentType.PHOTO);

        long now = System.currentTimeMillis();
        ChatSessionRecord rec = new ChatSessionRecord(
                sessionId, "Check screenshot", workspace.getAbsolutePath(), null,
                Collections.singletonList("file"), "file_list_directory",
                "GitHub Copilot", "gpt-4o", ChatSessionRecord.Status.IDLE, now, now);

        JSONObject args = new JSONObject().put("path", workspace.getAbsolutePath());
        List<ChatMessage> msgs = Arrays.asList(
                new ChatMessage("Assistant", "Hello!", false),
                new ChatMessage("User", "Look at this screen", true, Collections.singletonList(photo)),
                new ChatMessage("Assistant", "Analyzing layout", false, ChatMessage.MessageType.REASONING)
                        .withModel("GitHub Copilot", "gpt-4o"),
                new ChatMessage("Assistant",
                        new JSONObject().put("tool", "file_list_directory").put("args", args).toString(),
                        false, ChatMessage.MessageType.TOOL_CALL, "file_list_directory", args)
                        .withModel("GitHub Copilot", "gpt-4o"),
                ChatMessage.toolImage("browser_screenshot", "Image returned by browser_screenshot:", Collections.singletonList(photo)),
                new ChatMessage("Assistant", "Looks great!", false).withModel("GitHub Copilot", "gpt-4o")
        );

        store.saveSessionWithInitialState(rec, msgs, null, tracker.getChanges());

        // Restore through ChatSessionManager with zero prior in-memory session
        ChatSessionManager.getInstance().closeSession(sessionId);
        ChatSession restored = ChatSessionManager.getInstance().restoreSession(mContext, sessionId);
        assertNotNull(restored);

        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        ChatFragment fragment = ChatFragment.newInstance(restored);
        activity.getSupportFragmentManager().beginTransaction().add(android.R.id.content, fragment).commitNow();

        View root = fragment.getView();
        assertNotNull(root);
        TextView subtitle = root.findViewById(R.id.chat_header_subtitle);
        assertEquals(workspace.getName(), subtitle.getText().toString());

        LinearLayout container = root.findViewById(R.id.chat_container);
        assertEquals("All 6 messages (welcome, user, reasoning, tool group, tool image, reply) should render", 6, container.getChildCount());

        LinearLayout changesetBar = root.findViewById(R.id.chat_changeset_bar);
        assertEquals("Persisted changeset bar should be visible", View.VISIBLE, changesetBar.getVisibility());

        // Clean up in-memory session
        ChatSessionManager.getInstance().closeSession(sessionId);
    }

    private static void waitUntilIdle(ChatSession session) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (session.isLoading() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertFalse("Session stayed loading past timeout", session.isLoading());
    }

    private static final class StubProvider extends AbstractAiProvider {
        final Deque<AiResponse> replies = new ArrayDeque<>();
        final List<List<ChatMessage>> capturedHistories = Collections.synchronizedList(new ArrayList<List<ChatMessage>>());

        StubProvider() {
            setAvailableModels(Collections.singletonList("stub-v1"));
        }

        void enqueue(String reply) {
            replies.add(AiResponse.success(reply));
        }

        void enqueueError(String error) {
            replies.add(AiResponse.error(500, error));
        }

        @Override
        public String getName() {
            return AiRouter.DEFAULT_PROVIDER;
        }

        @Override
        public String getDefaultModel() {
            return "stub-v1";
        }

        @Override
        public List<String> fetchAvailableModelsSync(String apiKey) {
            return getAvailableModels();
        }

        @Override
        public synchronized AiResponse generateContent(Context context, String apiKey, String selectedModel,
                                                       String systemInstruction, List<ChatMessage> history) {
            capturedHistories.add(new ArrayList<>(history));
            AiResponse next = replies.poll();
            return next != null ? next : AiResponse.error(500, "No reply");
        }
    }
}
