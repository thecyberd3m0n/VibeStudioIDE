package com.vibestudio.app.chat.history;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import com.j256.ormlite.dao.Dao;
import com.j256.ormlite.misc.TransactionManager;
import com.j256.ormlite.stmt.DeleteBuilder;
import com.j256.ormlite.stmt.QueryBuilder;
import com.j256.ormlite.stmt.UpdateBuilder;
import com.vibestudio.app.chat.model.ChatAttachment;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.db.entities.ChatAttachmentRow;
import com.vibestudio.app.db.entities.ChatBackupPayload;
import com.vibestudio.app.db.entities.ChatChangesetRow;
import com.vibestudio.app.db.entities.ChatMessageRow;
import com.vibestudio.app.db.entities.ChatPermissionRow;
import com.vibestudio.app.db.entities.ChatSessionRow;
import com.vibestudio.app.service.LogViewerService;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Continuous, crash-safe ORMLite persistence store for chat sessions, messages, attachments,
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
    private final Dao<ChatSessionRow, String> mSessionDao;
    private final Dao<ChatMessageRow, Long> mMessageDao;
    private final Dao<ChatAttachmentRow, String> mAttachmentDao;
    private final Dao<ChatPermissionRow, Long> mPermissionDao;
    private final Dao<ChatChangesetRow, Long> mChangesetDao;
    private final File mAttachmentsRoot;
    private final File mBackupsRoot;
    private final int mMaxSessions;
    private final Object mWriteLock = new Object();

    private interface TxOp {
        void run(long now) throws Exception;
    }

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
        this.mSessionDao = dbHelper.dao(ChatSessionRow.class);
        this.mMessageDao = dbHelper.dao(ChatMessageRow.class);
        this.mAttachmentDao = dbHelper.dao(ChatAttachmentRow.class);
        this.mPermissionDao = dbHelper.dao(ChatPermissionRow.class);
        this.mChangesetDao = dbHelper.dao(ChatChangesetRow.class);
        File filesDir = context != null && context.getFilesDir() != null ? context.getFilesDir() : new File(".");
        this.mAttachmentsRoot = new File(filesDir, "chat_attachments");
        this.mBackupsRoot = new File(filesDir, "chat_backups");
        this.mMaxSessions = Math.max(1, maxSessions);
    }

    /** Dedicated persistent backup directory for a session's WorkspaceChangesetTracker. */
    public File getSessionBackupDir(String sessionId) {
        File dir = new File(mBackupsRoot, sessionId);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** Atomically creates the session record, initial messages, permissions, and enforces the 200-session cap. */
    public boolean saveSessionWithInitialState(ChatSessionRecord record,
                                               List<ChatMessage> initialMessages,
                                               List<ChatSessionRecord.Permission> initialPermissions,
                                               List<WorkspaceChangesetTracker.FileChangeRecord> initialChangesets) {
        return saveSessionWithInitialState(record, initialMessages, initialPermissions, initialChangesets, null);
    }

    /** Atomically creates the session record, initial state, and enforces retention while skipping protected open sessions. */
    public boolean saveSessionWithInitialState(ChatSessionRecord record,
                                               List<ChatMessage> initialMessages,
                                               List<ChatSessionRecord.Permission> initialPermissions,
                                               List<WorkspaceChangesetTracker.FileChangeRecord> initialChangesets,
                                               Collection<String> protectedSessionIds) {
        if (record == null || record.getId() == null) return false;
        synchronized (mWriteLock) {
            List<File> writtenFiles = new ArrayList<>();
            try {
                List<String> evictedIds = TransactionManager.callInTransaction(mDbHelper.getConnectionSource(), () -> {
                    mSessionDao.create(toSessionRow(record));

                    if (initialMessages != null) {
                        int seq = 0;
                        for (ChatMessage msg : initialMessages) {
                            insertMessageLocked(record.getId(), seq++, msg, record.getUpdatedAt(), writtenFiles);
                        }
                    }
                    if (initialPermissions != null) {
                        for (ChatSessionRecord.Permission perm : initialPermissions) {
                            upsertPermissionLocked(record.getId(), perm.getType(), perm.getTarget(), perm.isGranted(), perm.getCreatedAt());
                        }
                    }
                    if (initialChangesets != null) {
                        for (WorkspaceChangesetTracker.FileChangeRecord rec : initialChangesets) {
                            if (rec.getBackupFile() != null) {
                                upsertChangesetLocked(record.getId(), rec.getFilePath(), rec.getChangeType(),
                                        rec.getBackupFile().getAbsolutePath(), record.getUpdatedAt());
                            }
                        }
                    }

                    List<String> evicted = findEvictedSessionIdsLocked(record.getId(), protectedSessionIds);
                    if (!evicted.isEmpty()) {
                        mSessionDao.deleteIds(evicted);
                    }
                    return evicted;
                });

                for (String evictedId : evictedIds) {
                    deleteSessionFiles(evictedId);
                }
                return true;
            } catch (Exception e) {
                deleteFiles(writtenFiles);
                LogViewerService.getInstance().e(TAG, "Failed to persist initial session " + record.getId(), e);
                return false;
            }
        }
    }

    public boolean appendMessages(String sessionId, List<ChatMessage> messages) {
        if (sessionId == null || messages == null || messages.isEmpty()) return false;
        synchronized (mWriteLock) {
            List<File> writtenFiles = new ArrayList<>();
            long now = System.currentTimeMillis();
            try {
                TransactionManager.callInTransaction(mDbHelper.getConnectionSource(), () -> {
                    ChatMessageRow last = queryLastMessageLocked(sessionId);
                    int nextSeq = last != null ? last.seq + 1 : 0;
                    for (ChatMessage msg : messages) {
                        if (msg != null) {
                            insertMessageLocked(sessionId, nextSeq++, msg, now, writtenFiles);
                        }
                    }
                    touchSessionLocked(sessionId, now);
                    return null;
                });
                return true;
            } catch (Exception e) {
                deleteFiles(writtenFiles);
                LogViewerService.getInstance().e(TAG, "Failed to append messages to session " + sessionId, e);
                return false;
            }
        }
    }

    /** Deletes the trailing message in the session if it is an ERROR message (mirrors ChatSession.retry). */
    public void deleteLastErrorMessage(String sessionId) {
        if (sessionId == null) return;
        synchronized (mWriteLock) {
            try {
                List<File> toDelete = TransactionManager.callInTransaction(mDbHelper.getConnectionSource(), () -> {
                    ChatMessageRow last = queryLastMessageLocked(sessionId);
                    if (last == null || last.type != ChatMessage.MessageType.ERROR) return null;

                    List<File> files = new ArrayList<>();
                    for (ChatAttachmentRow att : mAttachmentDao.queryForEq("message_id", last.id)) {
                        files.add(new File(mAttachmentsRoot, att.relativePath));
                    }
                    mMessageDao.deleteById(last.id);
                    touchSessionLocked(sessionId, System.currentTimeMillis());
                    return files;
                });
                if (toDelete != null) deleteFiles(toDelete);
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Failed to delete last error message for " + sessionId, e);
            }
        }
    }

    public void updateStatus(String sessionId, ChatSessionRecord.Status status) {
        if (status != null) updateSessionField(sessionId, "status", status);
    }

    public void updateWorkspacePath(String sessionId, String workspacePath) {
        updateSessionField(sessionId, "workspace_path", workspacePath);
    }

    public void updateActiveAgent(String sessionId, String activeAgentName) {
        updateSessionField(sessionId, "active_agent_name", activeAgentName);
    }

    public void updateLoadedSkills(String sessionId, Collection<String> loadedSkills) {
        updateSessionField(sessionId, "loaded_skills_json", serializeSkills(loadedSkills));
    }

    public void updateLastTool(String sessionId, String lastToolName) {
        updateSessionField(sessionId, "last_tool_name", lastToolName);
    }

    public void updateLastModel(String sessionId, String providerName, String modelId) {
        if (sessionId == null) return;
        synchronized (mWriteLock) {
            try {
                UpdateBuilder<ChatSessionRow, String> ub = mSessionDao.updateBuilder();
                ub.updateColumnValue("last_provider", providerName);
                ub.updateColumnValue("last_model", modelId);
                ub.updateColumnValue("updated_at", System.currentTimeMillis());
                ub.where().eq("id", sessionId);
                ub.update();
            } catch (SQLException e) {
                LogViewerService.getInstance().e(TAG, "Failed to update last model for " + sessionId, e);
            }
        }
    }

    public void upsertPermission(String sessionId, String permissionType, String target, boolean granted) {
        if (permissionType == null) return;
        runWriteTx(sessionId, "upsert permission", now ->
                upsertPermissionLocked(sessionId, permissionType, target, granted, now));
    }

    public void upsertChangesetEntry(String sessionId, String filePath,
                                     WorkspaceChangesetTracker.ChangeType changeType, String backupPath) {
        if (filePath == null || changeType == null || backupPath == null) return;
        runWriteTx(sessionId, "upsert changeset", now ->
                upsertChangesetLocked(sessionId, filePath, changeType, backupPath, now));
    }

    public void deleteChangesetEntry(String sessionId, String filePath) {
        if (filePath == null) return;
        runWriteTx(sessionId, "delete changeset entry", now -> {
            DeleteBuilder<ChatChangesetRow, Long> db = mChangesetDao.deleteBuilder();
            db.where().eq("session_id", sessionId).and().eq("file_path", filePath);
            db.delete();
        });
    }

    public void clearChangesets(String sessionId) {
        runWriteTx(sessionId, "clear changesets", now -> {
            DeleteBuilder<ChatChangesetRow, Long> db = mChangesetDao.deleteBuilder();
            db.where().eq("session_id", sessionId);
            db.delete();
        });
    }

    /** Lists all persisted sessions ordered by most recently updated first. */
    public List<ChatSessionRecord> listSessions() {
        List<ChatSessionRecord> results = new ArrayList<>();
        try {
            for (ChatSessionRow row : mSessionDao.queryBuilder().orderBy("updated_at", false).query()) {
                results.add(toSessionRecord(row));
            }
        } catch (SQLException e) {
            LogViewerService.getInstance().e(TAG, "Failed to list sessions", e);
        }
        return results;
    }

    /** Loads everything needed to reconstruct a ChatSession and populate all its views purely from DB. */
    public ChatSessionRecord.LoadedSession loadSession(String sessionId) {
        if (sessionId == null) return null;
        try {
            ChatSessionRow sessionRow = mSessionDao.queryForId(sessionId);
            if (sessionRow == null) return null;

            Map<Long, List<ChatAttachment>> attachmentsByMessage = new LinkedHashMap<>();
            QueryBuilder<ChatAttachmentRow, String> aqb = mAttachmentDao.queryBuilder();
            aqb.orderBy("message_id", true).orderBy("ordinal", true);
            aqb.where().eq("session_id", sessionId);
            for (ChatAttachmentRow attRow : aqb.query()) {
                ChatAttachment att = hydrateAttachment(attRow);
                if (att != null) {
                    attachmentsByMessage.computeIfAbsent(attRow.messageId, k -> new ArrayList<>()).add(att);
                }
            }

            List<ChatMessage> messages = new ArrayList<>();
            QueryBuilder<ChatMessageRow, Long> mqb = mMessageDao.queryBuilder();
            mqb.orderBy("seq", true);
            mqb.where().eq("session_id", sessionId);
            for (ChatMessageRow m : mqb.query()) {
                messages.add(ChatMessage.fromHistory(
                        resolveSenderForRole(m.role, m.providerName, m.modelId),
                        m.providerName, m.modelId, m.text, m.isUser, m.type,
                        m.toolName, parseJsonObject(m.toolArgsJson),
                        m.callId, m.turnId, m.callState, m.callStateKind,
                        attachmentsByMessage.get(m.id)));
            }

            List<ChatSessionRecord.Permission> permissions = new ArrayList<>();
            QueryBuilder<ChatPermissionRow, Long> pqb = mPermissionDao.queryBuilder();
            pqb.orderBy("id", true);
            pqb.where().eq("session_id", sessionId);
            for (ChatPermissionRow p : pqb.query()) {
                permissions.add(new ChatSessionRecord.Permission(p.permissionType, p.target, p.granted, p.createdAt));
            }

            List<ChatSessionRecord.ChangesetEntry> changesets = new ArrayList<>();
            QueryBuilder<ChatChangesetRow, Long> cqb = mChangesetDao.queryBuilder();
            cqb.orderBy("id", true);
            cqb.where().eq("session_id", sessionId);
            for (ChatChangesetRow c : cqb.query()) {
                if (c.changeType != null) {
                    changesets.add(new ChatSessionRecord.ChangesetEntry(c.filePath, c.changeType, c.backupPath, c.createdAt));
                }
            }

            return new ChatSessionRecord.LoadedSession(toSessionRecord(sessionRow), messages, permissions, changesets);
        } catch (SQLException e) {
            LogViewerService.getInstance().e(TAG, "Failed to load session " + sessionId, e);
            return null;
        }
    }

    public boolean sessionExists(String sessionId) {
        if (sessionId == null) return false;
        try {
            return mSessionDao.idExists(sessionId);
        } catch (SQLException e) {
            return false;
        }
    }

    /** Deletes a session from SQLite (cascading all child rows) and removes its on-disk attachments & backups. */
    public void deleteSession(String sessionId) {
        if (sessionId == null) return;
        synchronized (mWriteLock) {
            try {
                mSessionDao.deleteById(sessionId);
            } catch (SQLException e) {
                LogViewerService.getInstance().e(TAG, "Failed to delete session " + sessionId, e);
            }
            deleteSessionFiles(sessionId);
        }
    }

    /** Resolves an attachment's relative path inside the attachments root, rejecting path traversal. */
    public File resolveAttachmentFile(String relativePath) {
        if (relativePath == null || relativePath.trim().isEmpty()) return null;
        if (relativePath.startsWith("/") || relativePath.contains("..") || relativePath.indexOf('\0') >= 0) {
            return null;
        }
        try {
            String rootCanon = mAttachmentsRoot.getCanonicalPath();
            File candidate = new File(mAttachmentsRoot, relativePath);
            String candCanon = candidate.getCanonicalPath();
            if (!candCanon.startsWith(rootCanon + File.separator)) {
                return null;
            }
            return candidate;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Builds a Gson-serializable {@link ChatBackupPayload} containing all persisted chat
     * sessions, messages, permissions, and attachment descriptors (never touching API keys or app
     * settings). Existing attachment relative paths are appended to {@code outAttachmentRelativePaths}
     * so callers can bundle the corresponding binary files.
     */
    public ChatBackupPayload exportChatsPayload(
            String homeDirPath, List<String> outAttachmentRelativePaths) throws SQLException {
        String normalizedHome = normalizePathPrefix(homeDirPath);
        List<ChatSessionRow> sessionRows = mSessionDao.queryBuilder()
                .orderBy("updated_at", false)
                .query();
        List<ChatSessionRow> exportedSessions = new ArrayList<>();

        for (ChatSessionRow s : sessionRows) {
            if (s.id == null || s.id.trim().isEmpty()) continue;
            s.workspacePath = relativizeWorkspacePath(s.workspacePath, normalizedHome);
            if (s.loadedSkillsJson == null) s.loadedSkillsJson = "[]";
            if (s.status == null) s.status = ChatSessionRecord.Status.IDLE;

            Map<Long, List<ChatAttachmentRow>> attachmentsByMsg = new LinkedHashMap<>();
            QueryBuilder<ChatAttachmentRow, String> aqb = mAttachmentDao.queryBuilder();
            aqb.orderBy("message_id", true).orderBy("ordinal", true);
            aqb.where().eq("session_id", s.id);
            for (ChatAttachmentRow att : aqb.query()) {
                attachmentsByMsg.computeIfAbsent(att.messageId, k -> new ArrayList<>()).add(att);
            }

            QueryBuilder<ChatMessageRow, Long> mqb = mMessageDao.queryBuilder();
            mqb.orderBy("seq", true);
            mqb.where().eq("session_id", s.id);
            List<ChatMessageRow> messages = mqb.query();
            for (ChatMessageRow m : messages) {
                if (m.role == null) m.role = ROLE_ASSISTANT;
                if (m.type == null) m.type = ChatMessage.MessageType.NORMAL;
                List<ChatAttachmentRow> msgAtts = attachmentsByMsg.get(m.id);
                if (msgAtts != null && !msgAtts.isEmpty()) {
                    List<ChatAttachmentRow> existingAtts = new ArrayList<>();
                    for (ChatAttachmentRow att : msgAtts) {
                        File attFile = resolveAttachmentFile(att.relativePath);
                        if (attFile == null || !attFile.isFile()) continue;
                        if (att.attachmentType == null) att.attachmentType = ChatAttachment.AttachmentType.FILE;
                        existingAtts.add(att);
                        if (outAttachmentRelativePaths != null) {
                            outAttachmentRelativePaths.add(att.relativePath);
                        }
                    }
                    if (!existingAtts.isEmpty()) {
                        m.attachments = existingAtts;
                    }
                }
            }
            s.messages = messages;

            QueryBuilder<ChatPermissionRow, Long> pqb = mPermissionDao.queryBuilder();
            pqb.orderBy("id", true);
            pqb.where().eq("session_id", s.id);
            List<ChatPermissionRow> permissions = pqb.query();
            for (ChatPermissionRow p : permissions) {
                if (p.target == null) p.target = "";
            }
            s.permissions = permissions;

            exportedSessions.add(s);
        }

        return new ChatBackupPayload(1, exportedSessions);
    }

    /**
     * Imports chat sessions from a deserialized {@link ChatBackupPayload} using
     * overwrite-all semantics: any existing session with the same ID is replaced, while
     * non-conflicting existing sessions are preserved.
     *
     * @return list of imported session IDs (so callers can close stale in-memory sessions)
     */
    public List<String> importChatsPayload(
            ChatBackupPayload payload, String homeDirPath, File stagedAttachmentsRoot) throws Exception {
        List<String> importedIds = new ArrayList<>();
        if (payload == null || payload.sessions == null || payload.sessions.isEmpty()) {
            return importedIds;
        }

        String normalizedHome = normalizePathPrefix(homeDirPath);
        String stagedCanon = (stagedAttachmentsRoot != null && stagedAttachmentsRoot.exists())
                ? stagedAttachmentsRoot.getCanonicalPath() : null;

        synchronized (mWriteLock) {
            for (ChatSessionRow sRow : payload.sessions) {
                if (sRow == null || sRow.id == null) continue;
                String sessionId = sRow.id.trim();
                if (sessionId.isEmpty() || sessionId.contains("/") || sessionId.contains("\\") || sessionId.contains("..")) {
                    continue;
                }

                List<File> writtenFiles = new ArrayList<>();
                Set<String> keptAttachmentRelPaths = new HashSet<>();
                try {
                    TransactionManager.callInTransaction(mDbHelper.getConnectionSource(), () -> {
                        if (mSessionDao.idExists(sessionId)) {
                            mSessionDao.deleteById(sessionId);
                        }

                        long now = System.currentTimeMillis();
                        sRow.id = sessionId;
                        sRow.workspacePath = resolveImportedWorkspacePath(sRow.workspacePath, normalizedHome);
                        if (sRow.loadedSkillsJson == null) sRow.loadedSkillsJson = "[]";
                        if (sRow.status == null || sRow.status == ChatSessionRecord.Status.RUNNING) {
                            sRow.status = ChatSessionRecord.Status.IDLE;
                        }
                        if (sRow.createdAt <= 0L) sRow.createdAt = now;
                        if (sRow.updatedAt <= 0L) sRow.updatedAt = sRow.createdAt;
                        mSessionDao.create(sRow);

                        if (sRow.messages != null) {
                            Set<Integer> usedSeqs = new HashSet<>();
                            int nextFallbackSeq = 0;
                            for (int mIdx = 0; mIdx < sRow.messages.size(); mIdx++) {
                                ChatMessageRow mRow = sRow.messages.get(mIdx);
                                if (mRow == null) continue;
                                mRow.id = 0L;
                                mRow.sessionId = sessionId;
                                if (mRow.seq < 0 || usedSeqs.contains(mRow.seq)) {
                                    while (usedSeqs.contains(nextFallbackSeq)) nextFallbackSeq++;
                                    mRow.seq = nextFallbackSeq;
                                }
                                usedSeqs.add(mRow.seq);
                                nextFallbackSeq = Math.max(nextFallbackSeq, mRow.seq + 1);
                                if (mRow.role == null || mRow.role.trim().isEmpty()) mRow.role = ROLE_ASSISTANT;
                                if (ROLE_USER.equals(mRow.role)) mRow.isUser = true;
                                if (mRow.type == null) mRow.type = ChatMessage.MessageType.NORMAL;
                                if (mRow.createdAt <= 0L) mRow.createdAt = sRow.createdAt;
                                mMessageDao.create(mRow);

                                if (mRow.attachments != null && stagedCanon != null) {
                                    for (int aIdx = 0; aIdx < mRow.attachments.size(); aIdx++) {
                                        ChatAttachmentRow aRow = mRow.attachments.get(aIdx);
                                        if (aRow == null) continue;
                                        String srcRel = aRow.relativePath != null ? aRow.relativePath.trim() : "";
                                        if (srcRel.isEmpty() || srcRel.startsWith("/") || srcRel.contains("..") || srcRel.indexOf('\0') >= 0) {
                                            continue;
                                        }
                                        File stagedFile = new File(stagedAttachmentsRoot, srcRel);
                                        if (!stagedFile.isFile() || !stagedFile.getCanonicalPath().startsWith(stagedCanon + File.separator)) {
                                            continue;
                                        }
                                        String attId = aRow.id != null ? aRow.id.trim() : "";
                                        if (attId.isEmpty() || attId.contains("/") || attId.contains("\\") || attId.contains("..")
                                                || mAttachmentDao.idExists(attId)) {
                                            attId = UUID.randomUUID().toString();
                                        }
                                        String destRel = sessionId + "/" + attId + ".bin";
                                        File destFile = resolveAttachmentFile(destRel);
                                        if (destFile == null) continue;
                                        byte[] data = readFileBytes(stagedFile);
                                        if (data == null) continue;
                                        writeFileBytes(destFile, data);
                                        writtenFiles.add(destFile);
                                        keptAttachmentRelPaths.add(destRel);

                                        aRow.id = attId;
                                        aRow.messageId = mRow.id;
                                        aRow.sessionId = sessionId;
                                        if (aRow.ordinal < 0) aRow.ordinal = aIdx;
                                        if (aRow.name == null || aRow.name.isEmpty()) aRow.name = "attachment";
                                        if (aRow.mimeType == null || aRow.mimeType.isEmpty()) aRow.mimeType = "application/octet-stream";
                                        if (aRow.attachmentType == null) aRow.attachmentType = ChatAttachment.AttachmentType.FILE;
                                        aRow.relativePath = destRel;
                                        aRow.byteSize = data.length;
                                        mAttachmentDao.create(aRow);
                                    }
                                }
                            }
                        }

                        if (sRow.permissions != null) {
                            for (ChatPermissionRow pRow : sRow.permissions) {
                                if (pRow == null || pRow.permissionType == null) continue;
                                String pType = pRow.permissionType.trim();
                                if (pType.isEmpty()) continue;
                                upsertPermissionLocked(
                                        sessionId,
                                        pType,
                                        pRow.target != null ? pRow.target : "",
                                        pRow.granted,
                                        pRow.createdAt > 0L ? pRow.createdAt : sRow.createdAt);
                            }
                        }
                        return null;
                    });

                    // Clean up stale attachment/backup files from any overwritten session with this ID.
                    cleanupStaleSessionAttachments(sessionId, keptAttachmentRelPaths);
                    deleteRecursively(new File(mBackupsRoot, sessionId));
                    importedIds.add(sessionId);
                } catch (Exception e) {
                    deleteFiles(writtenFiles);
                    throw e;
                }
            }

            List<String> evicted = TransactionManager.callInTransaction(mDbHelper.getConnectionSource(), () -> {
                List<String> ids = findEvictedSessionIdsLocked(null, null);
                if (!ids.isEmpty()) {
                    mSessionDao.deleteIds(ids);
                }
                return ids;
            });
            for (String evictedId : evicted) {
                deleteSessionFiles(evictedId);
            }
        }
        return importedIds;
    }

    private void cleanupStaleSessionAttachments(String sessionId, Set<String> keptRelPaths) {
        File sessionDir = new File(mAttachmentsRoot, sessionId);
        File[] files = sessionDir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String rel = sessionId + "/" + f.getName();
            if (!keptRelPaths.contains(rel)) {
                deleteRecursively(f);
            }
        }
        File[] remaining = sessionDir.listFiles();
        if (remaining != null && remaining.length == 0) {
            sessionDir.delete();
        }
    }

    private static String normalizePathPrefix(String path) {
        if (path == null) return null;
        String p = path.trim();
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.isEmpty() ? null : p;
    }

    private static String relativizeWorkspacePath(String workspacePath, String normalizedHome) {
        if (workspacePath == null || normalizedHome == null) return workspacePath;
        if (workspacePath.equals(normalizedHome)) return "$HOME";
        if (workspacePath.startsWith(normalizedHome + "/")) {
            return "$HOME" + workspacePath.substring(normalizedHome.length());
        }
        return workspacePath;
    }

    private static String resolveImportedWorkspacePath(String workspacePath, String normalizedHome) {
        if (workspacePath == null || normalizedHome == null) return workspacePath;
        if ("$HOME".equals(workspacePath)) return normalizedHome;
        if (workspacePath.startsWith("$HOME/")) {
            return normalizedHome + workspacePath.substring("$HOME".length());
        }
        return workspacePath;
    }

    private void runWriteTx(String sessionId, String opName, TxOp op) {
        if (sessionId == null) return;
        long now = System.currentTimeMillis();
        synchronized (mWriteLock) {
            try {
                TransactionManager.callInTransaction(mDbHelper.getConnectionSource(), () -> {
                    op.run(now);
                    touchSessionLocked(sessionId, now);
                    return null;
                });
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Failed to " + opName + " for " + sessionId, e);
            }
        }
    }

    private void updateSessionField(String sessionId, String column, Object value) {
        if (sessionId == null) return;
        synchronized (mWriteLock) {
            try {
                UpdateBuilder<ChatSessionRow, String> ub = mSessionDao.updateBuilder();
                ub.updateColumnValue(column, value);
                ub.updateColumnValue("updated_at", System.currentTimeMillis());
                ub.where().eq("id", sessionId);
                ub.update();
            } catch (SQLException e) {
                LogViewerService.getInstance().e(TAG, "Failed to update " + column + " for " + sessionId, e);
            }
        }
    }

    private void touchSessionLocked(String sessionId, long now) throws SQLException {
        UpdateBuilder<ChatSessionRow, String> ub = mSessionDao.updateBuilder();
        ub.updateColumnValue("updated_at", now);
        ub.where().eq("id", sessionId);
        ub.update();
    }

    private ChatMessageRow queryLastMessageLocked(String sessionId) throws SQLException {
        QueryBuilder<ChatMessageRow, Long> qb = mMessageDao.queryBuilder();
        qb.orderBy("seq", false);
        qb.where().eq("session_id", sessionId);
        return qb.queryForFirst();
    }

    private void insertMessageLocked(String sessionId, int seq, ChatMessage msg,
                                     long createdAt, List<File> writtenFiles) throws SQLException, IOException {
        String role = deriveRole(msg);
        String providerName = msg.getProviderName();
        String modelId = msg.getModelId();
        if (ROLE_ASSISTANT.equals(role) && providerName == null && modelId == null) {
            String rawSender = msg.getSender();
            if (rawSender != null && !rawSender.trim().isEmpty() && !"Assistant".equals(rawSender.trim())) {
                modelId = rawSender.trim();
            }
        }

        ChatMessageRow row = new ChatMessageRow();
        row.sessionId = sessionId;
        row.seq = seq;
        row.role = role;
        row.providerName = providerName;
        row.modelId = modelId;
        row.text = msg.getText();
        row.isUser = msg.isUser();
        row.type = msg.getType();
        row.toolName = msg.getToolName();
        row.toolArgsJson = msg.getToolArgs() != null ? msg.getToolArgs().toString() : null;
        row.callId = msg.getCallId();
        row.turnId = msg.getTurnId();
        row.callState = msg.getCallState();
        row.callStateKind = msg.getCallStateKind();
        row.createdAt = createdAt;
        mMessageDao.create(row);

        List<ChatAttachment> attachments = msg.getAttachments();
        for (int i = 0; i < attachments.size(); i++) {
            ChatAttachment att = attachments.get(i);
            if (att == null) continue;
            String attId = UUID.randomUUID().toString();
            String relativePath = sessionId + "/" + attId + ".bin";
            File outFile = new File(mAttachmentsRoot, relativePath);
            byte[] bytes = decodeBase64Safe(att.getBase64Data());
            writeFileBytes(outFile, bytes);
            writtenFiles.add(outFile);

            ChatAttachmentRow attRow = new ChatAttachmentRow();
            attRow.id = attId;
            attRow.messageId = row.id;
            attRow.sessionId = sessionId;
            attRow.ordinal = i;
            attRow.name = att.getName() != null ? att.getName() : "attachment";
            attRow.mimeType = att.getMimeType() != null ? att.getMimeType() : "application/octet-stream";
            attRow.attachmentType = att.getType() != null ? att.getType() : ChatAttachment.AttachmentType.FILE;
            attRow.relativePath = relativePath;
            attRow.byteSize = bytes.length;
            mAttachmentDao.create(attRow);
        }
    }

    private void upsertPermissionLocked(String sessionId, String type, String target,
                                        boolean granted, long createdAt) throws SQLException {
        String normalizedTarget = target != null ? target : "";
        ChatPermissionRow existing = mPermissionDao.queryBuilder()
                .where().eq("session_id", sessionId)
                .and().eq("permission_type", type)
                .and().eq("target", normalizedTarget)
                .queryForFirst();
        if (existing != null) {
            existing.granted = granted;
            existing.createdAt = createdAt;
            mPermissionDao.update(existing);
        } else {
            ChatPermissionRow row = new ChatPermissionRow();
            row.sessionId = sessionId;
            row.permissionType = type;
            row.target = normalizedTarget;
            row.granted = granted;
            row.createdAt = createdAt;
            mPermissionDao.create(row);
        }
    }

    private void upsertChangesetLocked(String sessionId, String filePath,
                                       WorkspaceChangesetTracker.ChangeType changeType,
                                       String backupPath, long createdAt) throws SQLException {
        ChatChangesetRow existing = mChangesetDao.queryBuilder()
                .where().eq("session_id", sessionId)
                .and().eq("file_path", filePath)
                .queryForFirst();
        if (existing != null) {
            existing.changeType = changeType;
            existing.backupPath = backupPath;
            existing.createdAt = createdAt;
            mChangesetDao.update(existing);
        } else {
            ChatChangesetRow row = new ChatChangesetRow();
            row.sessionId = sessionId;
            row.filePath = filePath;
            row.changeType = changeType;
            row.backupPath = backupPath;
            row.createdAt = createdAt;
            mChangesetDao.create(row);
        }
    }

    private List<String> findEvictedSessionIdsLocked(String keepSessionId,
                                                     Collection<String> protectedSessionIds) throws SQLException {
        List<ChatSessionRow> ordered = mSessionDao.queryBuilder()
                .selectColumns("id")
                .orderBy("updated_at", false)
                .orderBy("created_at", false)
                .query();
        int protectedCount = 0;
        for (ChatSessionRow row : ordered) {
            if (row.id != null && (row.id.equals(keepSessionId)
                    || (protectedSessionIds != null && protectedSessionIds.contains(row.id)))) {
                protectedCount++;
            }
        }
        int unprotectedBudget = Math.max(0, mMaxSessions - protectedCount);
        int unprotectedKept = 0;
        List<String> evicted = new ArrayList<>();
        for (ChatSessionRow row : ordered) {
            String id = row.id;
            if (id == null || id.equals(keepSessionId)
                    || (protectedSessionIds != null && protectedSessionIds.contains(id))) {
                continue;
            }
            if (unprotectedKept < unprotectedBudget) {
                unprotectedKept++;
            } else {
                evicted.add(id);
            }
        }
        return evicted;
    }

    private static ChatSessionRow toSessionRow(ChatSessionRecord record) {
        ChatSessionRow row = new ChatSessionRow();
        row.id = record.getId();
        row.title = record.getTitle();
        row.workspacePath = record.getWorkspacePath();
        row.activeAgentName = record.getActiveAgentName();
        row.loadedSkillsJson = serializeSkills(record.getLoadedSkills());
        row.lastToolName = record.getLastToolName();
        row.lastProvider = record.getLastProvider();
        row.lastModel = record.getLastModel();
        row.status = record.getStatus();
        row.createdAt = record.getCreatedAt();
        row.updatedAt = record.getUpdatedAt();
        return row;
    }

    private static ChatSessionRecord toSessionRecord(ChatSessionRow row) {
        return new ChatSessionRecord(
                row.id, row.title, row.workspacePath, row.activeAgentName,
                deserializeSkills(row.loadedSkillsJson), row.lastToolName, row.lastProvider, row.lastModel,
                row.status, row.createdAt, row.updatedAt);
    }

    private void deleteSessionFiles(String sessionId) {
        deleteRecursively(new File(mAttachmentsRoot, sessionId));
        deleteRecursively(new File(mBackupsRoot, sessionId));
    }

    private static void deleteFiles(List<File> files) {
        for (File f : files) {
            if (f != null && f.exists()) f.delete();
        }
    }

    private ChatAttachment hydrateAttachment(ChatAttachmentRow row) {
        byte[] bytes = readFileBytes(new File(mAttachmentsRoot, row.relativePath));
        if (bytes == null) return null;
        String base64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
        Bitmap thumb = (row.mimeType != null && row.mimeType.startsWith("image/") && bytes.length > 0)
                ? decodeDownsampledThumbnail(bytes) : null;
        return new ChatAttachment(row.name, row.mimeType, base64, row.attachmentType, thumb);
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

    private static String deriveRole(ChatMessage msg) {
        String sender = msg.getSender();
        if ("System Tool".equals(sender)) return ROLE_SYSTEM_TOOL;
        if (msg.isUser()) return ROLE_USER;
        if (msg.getType() == ChatMessage.MessageType.ERROR && "Error".equals(sender)) return ROLE_ERROR;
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
                if (s != null && !s.trim().isEmpty()) arr.put(s.trim());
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

    private static void writeFileBytes(File file, byte[] bytes) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Failed to create directory " + parent.getAbsolutePath());
        }
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(bytes);
        } catch (IOException e) {
            if (file.exists()) file.delete();
            throw e;
        }
    }

    private static byte[] readFileBytes(File file) {
        if (file == null || !file.exists()) return null;
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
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
                for (File child : children) deleteRecursively(child);
            }
        }
        target.delete();
    }
}
