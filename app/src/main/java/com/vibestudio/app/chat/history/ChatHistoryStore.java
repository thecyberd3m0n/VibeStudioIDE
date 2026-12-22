package com.vibestudio.app.chat.history;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import com.vibestudio.app.chat.model.ChatAttachment;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.service.LogViewerService;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Continuous, crash-safe SQLite persistence store for chat sessions, messages, attachments,
 * permissions, and workspace changesets.
 */
public class ChatHistoryStore {

    private static final String TAG = "ChatHistoryStore";
    public static final int MAX_SESSIONS = 200;

    private static final String ROLE_USER = "USER";
    private static final String ROLE_ASSISTANT = "ASSISTANT";
    private static final String ROLE_SYSTEM_TOOL = "SYSTEM_TOOL";
    private static final String ROLE_ERROR = "ERROR";

    private static final int THUMBNAIL_MAX_DIM = 512;

    private static ChatHistoryStore sInstance;
    private static Context sAppContext;

    private final DatabaseHelper mDbHelper;
    private final File mAttachmentsRoot;
    private final File mBackupsRoot;
    private final int mMaxSessions;
    private final Object mWriteLock = new Object();

    public static synchronized ChatHistoryStore getInstance(Context context) {
        if (context == null) return null;
        Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        if (sInstance == null || sAppContext != appCtx) {
            sInstance = new ChatHistoryStore(appCtx, DatabaseHelper.getInstance(appCtx), MAX_SESSIONS);
            sAppContext = appCtx;
        }
        return sInstance;
    }

    ChatHistoryStore(Context context, DatabaseHelper dbHelper, int maxSessions) {
        this.mDbHelper = dbHelper;
        File filesDir = context != null && context.getFilesDir() != null ? context.getFilesDir() : new File(".");
        this.mAttachmentsRoot = new File(filesDir, "chat_attachments");
        this.mBackupsRoot = new File(filesDir, "chat_backups");
        this.mMaxSessions = Math.max(1, maxSessions);
    }

    /** Dedicated persistent backup directory for a session's WorkspaceChangesetTracker. */
    public File getSessionBackupDir(String sessionId) {
        File dir = new File(mBackupsRoot, sessionId);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /** Atomically creates the session record, initial messages, permissions, and enforces the 200-session cap. */
    public void saveSessionWithInitialState(ChatSessionRecord record,
                                            List<ChatMessage> initialMessages,
                                            List<ChatSessionRecord.Permission> initialPermissions,
                                            List<WorkspaceChangesetTracker.FileChangeRecord> initialChangesets) {
        if (record == null || record.getId() == null) return;
        synchronized (mWriteLock) {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                ContentValues sessionVals = new ContentValues();
                sessionVals.put("id", record.getId());
                sessionVals.put("title", record.getTitle());
                sessionVals.put("workspace_path", record.getWorkspacePath());
                sessionVals.put("active_agent_name", record.getActiveAgentName());
                sessionVals.put("loaded_skills_json", serializeSkills(record.getLoadedSkills()));
                sessionVals.put("last_tool_name", record.getLastToolName());
                sessionVals.put("last_provider", record.getLastProvider());
                sessionVals.put("last_model", record.getLastModel());
                sessionVals.put("status", record.getStatus().name());
                sessionVals.put("created_at", record.getCreatedAt());
                sessionVals.put("updated_at", record.getUpdatedAt());
                db.insertOrThrow(DatabaseHelper.TABLE_CHAT_SESSIONS, null, sessionVals);

                if (initialMessages != null) {
                    int seq = 0;
                    for (ChatMessage msg : initialMessages) {
                        insertMessageLocked(db, record.getId(), seq++, msg, record.getUpdatedAt());
                    }
                }

                if (initialPermissions != null) {
                    for (ChatSessionRecord.Permission perm : initialPermissions) {
                        insertPermissionLocked(db, record.getId(), perm.getType(), perm.getTarget(), perm.isGranted(), perm.getCreatedAt());
                    }
                }

                if (initialChangesets != null) {
                    for (WorkspaceChangesetTracker.FileChangeRecord rec : initialChangesets) {
                        if (rec.getBackupFile() != null) {
                            insertChangesetLocked(db, record.getId(), rec.getFilePath(), rec.getChangeType(),
                                    rec.getBackupFile().getAbsolutePath(), record.getUpdatedAt());
                        }
                    }
                }

                List<String> evictedIds = findEvictedSessionIdsLocked(db, record.getId());
                for (String evictedId : evictedIds) {
                    db.delete(DatabaseHelper.TABLE_CHAT_SESSIONS, "id=?", new String[]{evictedId});
                }

                db.setTransactionSuccessful();
                db.endTransaction();

                for (String evictedId : evictedIds) {
                    deleteSessionFiles(evictedId);
                }
            } catch (Exception e) {
                if (db.inTransaction()) {
                    db.endTransaction();
                }
                LogViewerService.getInstance().e(TAG, "Failed to persist initial session " + record.getId(), e);
            }
        }
    }

    public void appendMessage(String sessionId, ChatMessage message) {
        if (sessionId == null || message == null) return;
        appendMessages(sessionId, Collections.singletonList(message));
    }

    public void appendMessages(String sessionId, List<ChatMessage> messages) {
        if (sessionId == null || messages == null || messages.isEmpty()) return;
        long now = System.currentTimeMillis();
        synchronized (mWriteLock) {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                int nextSeq = queryNextSeqLocked(db, sessionId);
                for (ChatMessage msg : messages) {
                    if (msg != null) {
                        insertMessageLocked(db, sessionId, nextSeq++, msg, now);
                    }
                }
                touchSessionLocked(db, sessionId, now);
                db.setTransactionSuccessful();
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Failed to append messages to session " + sessionId, e);
            } finally {
                db.endTransaction();
            }
        }
    }

    /** Deletes the trailing message in the session if it is an ERROR message (mirrors ChatSession.retry). */
    public void deleteLastErrorMessage(String sessionId) {
        if (sessionId == null) return;
        synchronized (mWriteLock) {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                long lastId = -1;
                String lastType = null;
                try (Cursor c = db.query(DatabaseHelper.TABLE_CHAT_MESSAGES,
                        new String[]{"id", "type"},
                        "session_id=?", new String[]{sessionId},
                        null, null, "seq DESC", "1")) {
                    if (c.moveToFirst()) {
                        lastId = c.getLong(0);
                        lastType = c.getString(1);
                    }
                }
                if (lastId >= 0 && ChatMessage.MessageType.ERROR.name().equals(lastType)) {
                    List<String> relPaths = new ArrayList<>();
                    try (Cursor ac = db.query(DatabaseHelper.TABLE_CHAT_ATTACHMENTS,
                            new String[]{"relative_path"},
                            "message_id=?", new String[]{String.valueOf(lastId)},
                            null, null, null)) {
                        while (ac.moveToNext()) {
                            relPaths.add(ac.getString(0));
                        }
                    }
                    db.delete(DatabaseHelper.TABLE_CHAT_MESSAGES, "id=?", new String[]{String.valueOf(lastId)});
                    touchSessionLocked(db, sessionId, System.currentTimeMillis());
                    db.setTransactionSuccessful();
                    db.endTransaction();
                    for (String relPath : relPaths) {
                        File f = new File(mAttachmentsRoot, relPath);
                        if (f.exists()) f.delete();
                    }
                    return;
                }
                db.setTransactionSuccessful();
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Failed to delete last error message for " + sessionId, e);
            } finally {
                if (db.inTransaction()) db.endTransaction();
            }
        }
    }

    public void updateStatus(String sessionId, ChatSessionRecord.Status status) {
        if (sessionId == null || status == null) return;
        ContentValues vals = new ContentValues();
        vals.put("status", status.name());
        updateSessionFields(sessionId, vals);
    }

    public void updateWorkspacePath(String sessionId, String workspacePath) {
        if (sessionId == null) return;
        ContentValues vals = new ContentValues();
        vals.put("workspace_path", workspacePath);
        updateSessionFields(sessionId, vals);
    }

    public void updateActiveAgent(String sessionId, String activeAgentName) {
        if (sessionId == null) return;
        ContentValues vals = new ContentValues();
        vals.put("active_agent_name", activeAgentName);
        updateSessionFields(sessionId, vals);
    }

    public void updateLoadedSkills(String sessionId, Collection<String> loadedSkills) {
        if (sessionId == null) return;
        ContentValues vals = new ContentValues();
        vals.put("loaded_skills_json", serializeSkills(loadedSkills));
        updateSessionFields(sessionId, vals);
    }

    public void updateLastTool(String sessionId, String lastToolName) {
        if (sessionId == null) return;
        ContentValues vals = new ContentValues();
        vals.put("last_tool_name", lastToolName);
        updateSessionFields(sessionId, vals);
    }

    public void updateLastModel(String sessionId, String providerName, String modelId) {
        if (sessionId == null) return;
        ContentValues vals = new ContentValues();
        vals.put("last_provider", providerName);
        vals.put("last_model", modelId);
        updateSessionFields(sessionId, vals);
    }

    public void upsertPermission(String sessionId, String permissionType, String target, boolean granted) {
        if (sessionId == null || permissionType == null) return;
        long now = System.currentTimeMillis();
        synchronized (mWriteLock) {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                insertPermissionLocked(db, sessionId, permissionType, target, granted, now);
                touchSessionLocked(db, sessionId, now);
                db.setTransactionSuccessful();
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Failed to upsert permission for " + sessionId, e);
            } finally {
                db.endTransaction();
            }
        }
    }

    public void upsertChangesetEntry(String sessionId, String filePath,
                                     WorkspaceChangesetTracker.ChangeType changeType, String backupPath) {
        if (sessionId == null || filePath == null || changeType == null || backupPath == null) return;
        long now = System.currentTimeMillis();
        synchronized (mWriteLock) {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                insertChangesetLocked(db, sessionId, filePath, changeType, backupPath, now);
                touchSessionLocked(db, sessionId, now);
                db.setTransactionSuccessful();
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Failed to upsert changeset for " + sessionId, e);
            } finally {
                db.endTransaction();
            }
        }
    }

    public void deleteChangesetEntry(String sessionId, String filePath) {
        if (sessionId == null || filePath == null) return;
        synchronized (mWriteLock) {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                db.delete(DatabaseHelper.TABLE_CHAT_CHANGESETS,
                        "session_id=? AND file_path=?", new String[]{sessionId, filePath});
                touchSessionLocked(db, sessionId, System.currentTimeMillis());
                db.setTransactionSuccessful();
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Failed to delete changeset entry for " + sessionId, e);
            } finally {
                db.endTransaction();
            }
        }
    }

    public void clearChangesets(String sessionId) {
        if (sessionId == null) return;
        synchronized (mWriteLock) {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                db.delete(DatabaseHelper.TABLE_CHAT_CHANGESETS, "session_id=?", new String[]{sessionId});
                touchSessionLocked(db, sessionId, System.currentTimeMillis());
                db.setTransactionSuccessful();
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Failed to clear changesets for " + sessionId, e);
            } finally {
                db.endTransaction();
            }
        }
    }

    /** Lists all persisted sessions ordered by most recently updated first. */
    public List<ChatSessionRecord> listSessions() {
        List<ChatSessionRecord> results = new ArrayList<>();
        SQLiteDatabase db = mDbHelper.getReadableDatabase();
        try (Cursor c = db.query(DatabaseHelper.TABLE_CHAT_SESSIONS,
                new String[]{"id", "title", "workspace_path", "active_agent_name", "loaded_skills_json",
                        "last_tool_name", "last_provider", "last_model", "status", "created_at", "updated_at"},
                null, null, null, null, "updated_at DESC")) {
            while (c.moveToNext()) {
                results.add(readSessionRecord(c));
            }
        }
        return results;
    }

    /** Loads everything needed to reconstruct a ChatSession and populate all its views purely from DB. */
    public ChatSessionRecord.LoadedSession loadSession(String sessionId) {
        if (sessionId == null) return null;
        SQLiteDatabase db = mDbHelper.getReadableDatabase();

        ChatSessionRecord session = null;
        try (Cursor c = db.query(DatabaseHelper.TABLE_CHAT_SESSIONS,
                new String[]{"id", "title", "workspace_path", "active_agent_name", "loaded_skills_json",
                        "last_tool_name", "last_provider", "last_model", "status", "created_at", "updated_at"},
                "id=?", new String[]{sessionId}, null, null, null)) {
            if (c.moveToFirst()) {
                session = readSessionRecord(c);
            }
        }
        if (session == null) return null;

        // Preload attachments grouped by message_id so messages load in a single pass.
        Map<Long, List<ChatAttachment>> attachmentsByMessage = new LinkedHashMap<>();
        try (Cursor ac = db.query(DatabaseHelper.TABLE_CHAT_ATTACHMENTS,
                new String[]{"message_id", "name", "mime_type", "attachment_type", "relative_path"},
                "session_id=?", new String[]{sessionId}, null, null, "message_id ASC, ordinal ASC")) {
            while (ac.moveToNext()) {
                long msgId = ac.getLong(0);
                ChatAttachment attachment = hydrateAttachment(
                        ac.getString(1), ac.getString(2), ac.getString(3), ac.getString(4));
                if (attachment != null) {
                    List<ChatAttachment> list = attachmentsByMessage.get(msgId);
                    if (list == null) {
                        list = new ArrayList<>();
                        attachmentsByMessage.put(msgId, list);
                    }
                    list.add(attachment);
                }
            }
        }

        List<ChatMessage> messages = new ArrayList<>();
        try (Cursor mc = db.query(DatabaseHelper.TABLE_CHAT_MESSAGES,
                new String[]{"id", "role", "provider_name", "model_id", "text", "is_user", "type",
                        "tool_name", "tool_args_json", "call_id", "turn_id", "call_state", "call_state_kind"},
                "session_id=?", new String[]{sessionId}, null, null, "seq ASC")) {
            while (mc.moveToNext()) {
                long msgId = mc.getLong(0);
                String role = mc.getString(1);
                String providerName = mc.getString(2);
                String modelId = mc.getString(3);
                String text = mc.getString(4);
                boolean isUser = mc.getInt(5) != 0;
                ChatMessage.MessageType type = parseMessageType(mc.getString(6));
                String toolName = mc.getString(7);
                JSONObject toolArgs = parseJsonObject(mc.getString(8));
                String callId = mc.getString(9);
                String turnId = mc.getString(10);
                String callState = mc.getString(11);
                String callStateKind = mc.getString(12);
                String sender = resolveSenderForRole(role, providerName, modelId);
                List<ChatAttachment> atts = attachmentsByMessage.get(msgId);

                messages.add(ChatMessage.fromHistory(sender, providerName, modelId, text, isUser, type,
                        toolName, toolArgs, callId, turnId, callState, callStateKind, atts));
            }
        }

        List<ChatSessionRecord.Permission> permissions = new ArrayList<>();
        try (Cursor pc = db.query(DatabaseHelper.TABLE_CHAT_SESSION_PERMISSIONS,
                new String[]{"permission_type", "target", "granted", "created_at"},
                "session_id=?", new String[]{sessionId}, null, null, "id ASC")) {
            while (pc.moveToNext()) {
                permissions.add(new ChatSessionRecord.Permission(
                        pc.getString(0), pc.getString(1), pc.getInt(2) != 0, pc.getLong(3)));
            }
        }

        List<ChatSessionRecord.ChangesetEntry> changesets = new ArrayList<>();
        try (Cursor cc = db.query(DatabaseHelper.TABLE_CHAT_CHANGESETS,
                new String[]{"file_path", "change_type", "backup_path", "created_at"},
                "session_id=?", new String[]{sessionId}, null, null, "id ASC")) {
            while (cc.moveToNext()) {
                WorkspaceChangesetTracker.ChangeType changeType = parseChangeType(cc.getString(1));
                if (changeType != null) {
                    changesets.add(new ChatSessionRecord.ChangesetEntry(
                            cc.getString(0), changeType, cc.getString(2), cc.getLong(3)));
                }
            }
        }

        return new ChatSessionRecord.LoadedSession(session, messages, permissions, changesets);
    }

    public boolean sessionExists(String sessionId) {
        if (sessionId == null) return false;
        SQLiteDatabase db = mDbHelper.getReadableDatabase();
        try (Cursor c = db.query(DatabaseHelper.TABLE_CHAT_SESSIONS,
                new String[]{"1"}, "id=?", new String[]{sessionId}, null, null, null, "1")) {
            return c.moveToFirst();
        }
    }

    /** Deletes a session from SQLite (cascading all child rows) and removes its on-disk attachments & backups. */
    public void deleteSession(String sessionId) {
        if (sessionId == null) return;
        synchronized (mWriteLock) {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.delete(DatabaseHelper.TABLE_CHAT_SESSIONS, "id=?", new String[]{sessionId});
            deleteSessionFiles(sessionId);
        }
    }

    private void updateSessionFields(String sessionId, ContentValues vals) {
        vals.put("updated_at", System.currentTimeMillis());
        synchronized (mWriteLock) {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.update(DatabaseHelper.TABLE_CHAT_SESSIONS, vals, "id=?", new String[]{sessionId});
        }
    }

    private void touchSessionLocked(SQLiteDatabase db, String sessionId, long now) {
        ContentValues vals = new ContentValues();
        vals.put("updated_at", now);
        db.update(DatabaseHelper.TABLE_CHAT_SESSIONS, vals, "id=?", new String[]{sessionId});
    }

    private int queryNextSeqLocked(SQLiteDatabase db, String sessionId) {
        try (Cursor c = db.rawQuery(
                "SELECT COALESCE(MAX(seq), -1) + 1 FROM " + DatabaseHelper.TABLE_CHAT_MESSAGES + " WHERE session_id=?",
                new String[]{sessionId})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private void insertMessageLocked(SQLiteDatabase db, String sessionId, int seq, ChatMessage msg, long createdAt) {
        String role = deriveRole(msg);
        String providerName = msg.getProviderName();
        String modelId = msg.getModelId();
        if (ROLE_ASSISTANT.equals(role) && providerName == null && modelId == null) {
            String rawSender = msg.getSender();
            if (rawSender != null && !rawSender.trim().isEmpty() && !"Assistant".equals(rawSender.trim())) {
                modelId = rawSender.trim();
            }
        }

        ContentValues vals = new ContentValues();
        vals.put("session_id", sessionId);
        vals.put("seq", seq);
        vals.put("role", role);
        vals.put("provider_name", providerName);
        vals.put("model_id", modelId);
        vals.put("text", msg.getText());
        vals.put("is_user", msg.isUser() ? 1 : 0);
        vals.put("type", msg.getType().name());
        vals.put("tool_name", msg.getToolName());
        vals.put("tool_args_json", msg.getToolArgs() != null ? msg.getToolArgs().toString() : null);
        vals.put("call_id", msg.getCallId());
        vals.put("turn_id", msg.getTurnId());
        vals.put("call_state", msg.getCallState());
        vals.put("call_state_kind", msg.getCallStateKind());
        vals.put("created_at", createdAt);

        long messageId = db.insertOrThrow(DatabaseHelper.TABLE_CHAT_MESSAGES, null, vals);

        List<ChatAttachment> attachments = msg.getAttachments();
        if (!attachments.isEmpty()) {
            File sessionAttDir = new File(mAttachmentsRoot, sessionId);
            if (!sessionAttDir.exists()) {
                sessionAttDir.mkdirs();
            }
            for (int i = 0; i < attachments.size(); i++) {
                ChatAttachment att = attachments.get(i);
                if (att == null) continue;
                String attId = UUID.randomUUID().toString();
                String relativePath = sessionId + "/" + attId + ".bin";
                File outFile = new File(mAttachmentsRoot, relativePath);
                byte[] bytes = decodeBase64Safe(att.getBase64Data());
                writeFileBytes(outFile, bytes);

                ContentValues attVals = new ContentValues();
                attVals.put("id", attId);
                attVals.put("message_id", messageId);
                attVals.put("session_id", sessionId);
                attVals.put("ordinal", i);
                attVals.put("name", att.getName() != null ? att.getName() : "attachment");
                attVals.put("mime_type", att.getMimeType() != null ? att.getMimeType() : "application/octet-stream");
                attVals.put("attachment_type", att.getType() != null ? att.getType().name() : ChatAttachment.AttachmentType.FILE.name());
                attVals.put("relative_path", relativePath);
                attVals.put("byte_size", bytes.length);
                db.insertOrThrow(DatabaseHelper.TABLE_CHAT_ATTACHMENTS, null, attVals);
            }
        }
    }

    private void insertPermissionLocked(SQLiteDatabase db, String sessionId, String type, String target, boolean granted, long createdAt) {
        ContentValues vals = new ContentValues();
        vals.put("session_id", sessionId);
        vals.put("permission_type", type);
        vals.put("target", target != null ? target : "");
        vals.put("granted", granted ? 1 : 0);
        vals.put("created_at", createdAt);
        db.insertWithOnConflict(DatabaseHelper.TABLE_CHAT_SESSION_PERMISSIONS, null, vals, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private void insertChangesetLocked(SQLiteDatabase db, String sessionId, String filePath,
                                       WorkspaceChangesetTracker.ChangeType changeType, String backupPath, long createdAt) {
        ContentValues vals = new ContentValues();
        vals.put("session_id", sessionId);
        vals.put("file_path", filePath);
        vals.put("change_type", changeType.name());
        vals.put("backup_path", backupPath);
        vals.put("created_at", createdAt);
        db.insertWithOnConflict(DatabaseHelper.TABLE_CHAT_CHANGESETS, null, vals, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private List<String> findEvictedSessionIdsLocked(SQLiteDatabase db, String keepSessionId) {
        List<String> evicted = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT id FROM " + DatabaseHelper.TABLE_CHAT_SESSIONS
                        + " ORDER BY updated_at DESC, created_at DESC LIMIT -1 OFFSET ?",
                new String[]{String.valueOf(mMaxSessions)})) {
            while (c.moveToNext()) {
                String id = c.getString(0);
                if (id != null && !id.equals(keepSessionId)) {
                    evicted.add(id);
                }
            }
        }
        return evicted;
    }

    private void deleteSessionFiles(String sessionId) {
        deleteRecursively(new File(mAttachmentsRoot, sessionId));
        deleteRecursively(new File(mBackupsRoot, sessionId));
    }

    private ChatAttachment hydrateAttachment(String name, String mimeType, String typeStr, String relativePath) {
        File file = new File(mAttachmentsRoot, relativePath);
        byte[] bytes = readFileBytes(file);
        if (bytes == null) return null;

        String base64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
        ChatAttachment.AttachmentType attType = parseAttachmentType(typeStr);
        Bitmap thumb = null;
        if (mimeType != null && mimeType.startsWith("image/") && bytes.length > 0) {
            thumb = decodeDownsampledThumbnail(bytes);
        }
        return new ChatAttachment(name, mimeType, base64, attType, thumb);
    }

    private static Bitmap decodeDownsampledThumbnail(byte[] bytes) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            int sampleSize = 1;
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxDim > THUMBNAIL_MAX_DIM && (maxDim / sampleSize) > THUMBNAIL_MAX_DIM) {
                sampleSize *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sampleSize;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        } catch (Throwable t) {
            return null;
        }
    }

    private static ChatSessionRecord readSessionRecord(Cursor c) {
        return new ChatSessionRecord(
                c.getString(0),
                c.getString(1),
                c.getString(2),
                c.getString(3),
                deserializeSkills(c.getString(4)),
                c.getString(5),
                c.getString(6),
                c.getString(7),
                ChatSessionRecord.Status.fromString(c.getString(8)),
                c.getLong(9),
                c.getLong(10)
        );
    }

    private static String deriveRole(ChatMessage msg) {
        String sender = msg.getSender();
        if (msg.isUser()) {
            return "System Tool".equals(sender) ? ROLE_SYSTEM_TOOL : ROLE_USER;
        }
        if ("System Tool".equals(sender)) {
            return ROLE_SYSTEM_TOOL;
        }
        if (msg.getType() == ChatMessage.MessageType.ERROR && "Error".equals(sender)) {
            return ROLE_ERROR;
        }
        return ROLE_ASSISTANT;
    }

    private static String resolveSenderForRole(String role, String providerName, String modelId) {
        if (ROLE_USER.equals(role)) return "User";
        if (ROLE_SYSTEM_TOOL.equals(role)) return "System Tool";
        if (ROLE_ERROR.equals(role)) return "Error";
        return ChatMessage.formatModelSender(providerName, modelId);
    }

    private static String serializeSkills(Collection<String> skills) {
        JSONArray arr = new JSONArray();
        if (skills != null) {
            for (String s : skills) {
                if (s != null && !s.trim().isEmpty()) {
                    arr.put(s.trim());
                }
            }
        }
        return arr.toString();
    }

    private static List<String> deserializeSkills(String json) {
        List<String> list = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return list;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) list.add(s);
            }
        } catch (JSONException ignored) {}
        return list;
    }

    private static ChatMessage.MessageType parseMessageType(String raw) {
        if (raw == null) return ChatMessage.MessageType.NORMAL;
        try {
            return ChatMessage.MessageType.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return ChatMessage.MessageType.NORMAL;
        }
    }

    private static ChatAttachment.AttachmentType parseAttachmentType(String raw) {
        if (raw == null) return ChatAttachment.AttachmentType.FILE;
        try {
            return ChatAttachment.AttachmentType.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return ChatAttachment.AttachmentType.FILE;
        }
    }

    private static WorkspaceChangesetTracker.ChangeType parseChangeType(String raw) {
        if (raw == null) return null;
        try {
            return WorkspaceChangesetTracker.ChangeType.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static JSONObject parseJsonObject(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return new JSONObject(raw);
        } catch (JSONException e) {
            return null;
        }
    }

    private static byte[] decodeBase64Safe(String base64) {
        if (base64 == null || base64.isEmpty()) return new byte[0];
        try {
            return Base64.decode(base64, Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            return new byte[0];
        }
    }

    private static void writeFileBytes(File file, byte[] bytes) {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(bytes);
        } catch (IOException e) {
            LogViewerService.getInstance().e(TAG, "Failed to write attachment file " + file.getAbsolutePath(), e);
        }
    }

    private static byte[] readFileBytes(File file) {
        if (file == null || !file.exists()) return null;
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (IOException e) {
            LogViewerService.getInstance().e(TAG, "Failed to read attachment file " + file.getAbsolutePath(), e);
            return null;
        }
    }

    private static void deleteRecursively(File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        target.delete();
    }
}
