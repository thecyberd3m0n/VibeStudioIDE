package com.vibestudio.app.chat.history;

import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Immutable database entity representing a persisted chat session and its associated records.
 */
public class ChatSessionRecord {

    public enum Status {
        IDLE,
        RUNNING,
        STOPPED,
        ERROR,
        INTERRUPTED;

        public static Status fromString(String raw) {
            if (raw == null) return IDLE;
            try {
                return Status.valueOf(raw.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return IDLE;
            }
        }
    }

    /** A user permission decision granted or denied within a chat session (e.g. sudo, external path access). */
    public static final class Permission {
        public static final String TYPE_SUDO = "sudo";
        public static final String TYPE_PATH = "path";

        private final String type;
        private final String target;
        private final boolean granted;
        private final long createdAt;

        public Permission(String type, String target, boolean granted, long createdAt) {
            this.type = type != null ? type : "";
            this.target = target != null ? target : "";
            this.granted = granted;
            this.createdAt = createdAt;
        }

        public String getType() {
            return type;
        }

        public String getTarget() {
            return target;
        }

        public boolean isGranted() {
            return granted;
        }

        public long getCreatedAt() {
            return createdAt;
        }
    }

    /** A persisted workspace file change backup record for undo/keep across app restarts. */
    public static final class ChangesetEntry {
        private final String filePath;
        private final WorkspaceChangesetTracker.ChangeType changeType;
        private final String backupPath;
        private final long createdAt;

        public ChangesetEntry(String filePath, WorkspaceChangesetTracker.ChangeType changeType, String backupPath, long createdAt) {
            this.filePath = filePath;
            this.changeType = changeType;
            this.backupPath = backupPath;
            this.createdAt = createdAt;
        }

        public String getFilePath() {
            return filePath;
        }

        public WorkspaceChangesetTracker.ChangeType getChangeType() {
            return changeType;
        }

        public String getBackupPath() {
            return backupPath;
        }

        public long getCreatedAt() {
            return createdAt;
        }
    }

    /** Complete snapshot loaded from SQLite to reconstruct and continue a ChatSession. */
    public static final class LoadedSession {
        private final ChatSessionRecord session;
        private final List<ChatMessage> messages;
        private final List<Permission> permissions;
        private final List<ChangesetEntry> changesets;

        public LoadedSession(ChatSessionRecord session,
                             List<ChatMessage> messages,
                             List<Permission> permissions,
                             List<ChangesetEntry> changesets) {
            this.session = session;
            this.messages = messages != null ? Collections.unmodifiableList(new ArrayList<>(messages)) : Collections.<ChatMessage>emptyList();
            this.permissions = permissions != null ? Collections.unmodifiableList(new ArrayList<>(permissions)) : Collections.<Permission>emptyList();
            this.changesets = changesets != null ? Collections.unmodifiableList(new ArrayList<>(changesets)) : Collections.<ChangesetEntry>emptyList();
        }

        public ChatSessionRecord getSession() {
            return session;
        }

        public List<ChatMessage> getMessages() {
            return messages;
        }

        public List<Permission> getPermissions() {
            return permissions;
        }

        public List<ChangesetEntry> getChangesets() {
            return changesets;
        }
    }

    private final String id;
    private final String title;
    private final String workspacePath;
    private final String activeAgentName;
    private final List<String> loadedSkills;
    private final String lastToolName;
    private final String lastProvider;
    private final String lastModel;
    private final Status status;
    private final long createdAt;
    private final long updatedAt;

    public ChatSessionRecord(String id,
                             String title,
                             String workspacePath,
                             String activeAgentName,
                             Collection<String> loadedSkills,
                             String lastToolName,
                             String lastProvider,
                             String lastModel,
                             Status status,
                             long createdAt,
                             long updatedAt) {
        this.id = id;
        this.title = title;
        this.workspacePath = workspacePath;
        this.activeAgentName = activeAgentName;
        this.loadedSkills = loadedSkills != null ? Collections.unmodifiableList(new ArrayList<>(loadedSkills)) : Collections.<String>emptyList();
        this.lastToolName = lastToolName;
        this.lastProvider = lastProvider;
        this.lastModel = lastModel;
        this.status = status != null ? status : Status.IDLE;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public String getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getWorkspacePath() {
        return workspacePath;
    }

    public String getActiveAgentName() {
        return activeAgentName;
    }

    public List<String> getLoadedSkills() {
        return loadedSkills;
    }

    public String getLastToolName() {
        return lastToolName;
    }

    public String getLastProvider() {
        return lastProvider;
    }

    public String getLastModel() {
        return lastModel;
    }

    public Status getStatus() {
        return status;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }
}
