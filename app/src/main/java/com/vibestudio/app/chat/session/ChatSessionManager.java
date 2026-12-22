package com.vibestudio.app.chat.session;

import android.content.Context;

import com.vibestudio.app.VibeApplication;
import com.vibestudio.app.chat.history.ChatHistoryStore;
import com.vibestudio.app.chat.history.ChatSessionRecord;
import com.vibestudio.app.chat.router.AiRouter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ChatSessionManager {

    private static ChatSessionManager sInstance;

    private final ConcurrentHashMap<String, ChatSession> mSessions = new ConcurrentHashMap<>();

    private ChatSessionManager() {}

    public static synchronized ChatSessionManager getInstance() {
        if (sInstance == null) {
            sInstance = new ChatSessionManager();
        }
        return sInstance;
    }

    public ChatSession createSession() {
        return createSession(null);
    }

    public ChatSession createSession(String workspacePath) {
        return createSession(VibeApplication.getInstance(), workspacePath);
    }

    public ChatSession createSession(Context context, String workspacePath) {
        ChatHistoryStore store = context != null ? ChatHistoryStore.getInstance(context) : null;
        ChatSession session = new ChatSession(workspacePath, AiRouter.getInstance(), store);
        mSessions.put(session.getId(), session);
        return session;
    }

    /**
     * Returns an active session if already open, or restores a persisted session from SQLite
     * (including crash recovery for interrupted runs) and registers it as active.
     */
    public synchronized ChatSession restoreSession(Context context, String id) {
        if (id == null) return null;
        ChatSession existing = mSessions.get(id);
        if (existing != null) return existing;

        Context ctx = context != null ? context : VibeApplication.getInstance();
        if (ctx == null) return null;
        ChatHistoryStore store = ChatHistoryStore.getInstance(ctx);
        ChatSessionRecord.LoadedSession loaded = store.loadSession(id);
        if (loaded == null) return null;

        ChatSession restored = ChatSession.restore(ctx, loaded, store, AiRouter.getInstance());
        if (restored != null) {
            mSessions.put(restored.getId(), restored);
        }
        return restored;
    }

    public List<ChatSessionRecord> listSavedSessions(Context context) {
        Context ctx = context != null ? context : VibeApplication.getInstance();
        if (ctx == null) return Collections.emptyList();
        return ChatHistoryStore.getInstance(ctx).listSessions();
    }

    public void deleteSavedSession(Context context, String id) {
        if (id == null) return;
        ChatSession session = mSessions.remove(id);
        if (session != null) {
            session.markDeleted();
        }
        Context ctx = context != null ? context : VibeApplication.getInstance();
        if (ctx != null) {
            ChatHistoryStore.getInstance(ctx).deleteSession(id);
        }
    }

    public ChatSession getSession(String id) {
        return id != null ? mSessions.get(id) : null;
    }

    public List<ChatSession> getSessions() {
        return new ArrayList<>(mSessions.values());
    }

    public Set<String> getActiveSessionIds() {
        return new HashSet<>(mSessions.keySet());
    }

    /** Closes an in-memory active session without deleting its persisted history. */
    public void closeSession(String id) {
        if (id == null) return;
        ChatSession session = mSessions.remove(id);
        if (session != null && session.isLoading()) {
            session.stopAgentExecution();
        }
    }
}
