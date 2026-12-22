package com.vibestudio.app.db;

import com.j256.ormlite.field.DatabaseField;
import com.j256.ormlite.table.DatabaseTable;
import com.vibestudio.app.chat.history.ChatSessionRecord;
import com.vibestudio.app.chat.model.ChatAttachment;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;

/**
 * ORMLite table schemas for {@code vibestudio.db}.
 * Column names and foreign-key cascades match the existing v2/v3 SQLite schema.
 */
public final class DbEntities {

    static final Class<?>[] ALL = {
            ApiKey.class,
            Setting.class,
            ChatSessionRow.class,
            ChatPermissionRow.class,
            ChatMessageRow.class,
            ChatAttachmentRow.class,
            ChatChangesetRow.class
    };

    private DbEntities() {}

    @DatabaseTable(tableName = "api_keys")
    public static class ApiKey {
        @DatabaseField(columnName = "_id", generatedId = true)
        public long id;
        @DatabaseField(columnName = "provider", unique = true, canBeNull = false)
        public String provider;
        @DatabaseField(columnName = "key_value", canBeNull = false)
        public String keyValue;

        public ApiKey() {}

        public ApiKey(String provider, String keyValue) {
            this.provider = provider;
            this.keyValue = keyValue;
        }
    }

    @DatabaseTable(tableName = "settings")
    public static class Setting {
        @DatabaseField(columnName = "_id", generatedId = true)
        public long id;
        @DatabaseField(columnName = "setting_key", unique = true, canBeNull = false)
        public String key;
        @DatabaseField(columnName = "setting_value", canBeNull = false)
        public String value;

        public Setting() {}

        public Setting(String key, String value) {
            this.key = key;
            this.value = value;
        }
    }

    @DatabaseTable(tableName = "chat_sessions")
    public static class ChatSessionRow {
        @DatabaseField(columnName = "id", id = true)
        public String id;
        @DatabaseField(columnName = "title")
        public String title;
        @DatabaseField(columnName = "workspace_path")
        public String workspacePath;
        @DatabaseField(columnName = "active_agent_name")
        public String activeAgentName;
        @DatabaseField(columnName = "loaded_skills_json", canBeNull = false, defaultValue = "[]")
        public String loadedSkillsJson = "[]";
        @DatabaseField(columnName = "last_tool_name")
        public String lastToolName;
        @DatabaseField(columnName = "last_provider")
        public String lastProvider;
        @DatabaseField(columnName = "last_model")
        public String lastModel;
        @DatabaseField(columnName = "status", canBeNull = false, defaultValue = "IDLE", unknownEnumName = "IDLE")
        public ChatSessionRecord.Status status = ChatSessionRecord.Status.IDLE;
        @DatabaseField(columnName = "created_at", canBeNull = false)
        public long createdAt;
        @DatabaseField(columnName = "updated_at", canBeNull = false, index = true)
        public long updatedAt;

        public ChatSessionRow() {}
    }

    @DatabaseTable(tableName = "chat_session_permissions")
    public static class ChatPermissionRow {
        @DatabaseField(columnName = "id", generatedId = true)
        public long id;
        @DatabaseField(columnName = "session_id", canBeNull = false, index = true, uniqueCombo = true,
                columnDefinition = "TEXT NOT NULL REFERENCES chat_sessions(id) ON DELETE CASCADE")
        public String sessionId;
        @DatabaseField(columnName = "permission_type", canBeNull = false, uniqueCombo = true)
        public String permissionType;
        @DatabaseField(columnName = "target", canBeNull = false, defaultValue = "", uniqueCombo = true)
        public String target = "";
        @DatabaseField(columnName = "granted", canBeNull = false)
        public boolean granted;
        @DatabaseField(columnName = "created_at", canBeNull = false)
        public long createdAt;

        public ChatPermissionRow() {}
    }

    @DatabaseTable(tableName = "chat_messages")
    public static class ChatMessageRow {
        @DatabaseField(columnName = "id", generatedId = true)
        public long id;
        @DatabaseField(columnName = "session_id", canBeNull = false, uniqueCombo = true,
                indexName = "idx_chat_messages_session_seq",
                columnDefinition = "TEXT NOT NULL REFERENCES chat_sessions(id) ON DELETE CASCADE")
        public String sessionId;
        @DatabaseField(columnName = "seq", canBeNull = false, uniqueCombo = true,
                indexName = "idx_chat_messages_session_seq")
        public int seq;
        @DatabaseField(columnName = "role", canBeNull = false)
        public String role;
        @DatabaseField(columnName = "provider_name")
        public String providerName;
        @DatabaseField(columnName = "model_id")
        public String modelId;
        @DatabaseField(columnName = "text")
        public String text;
        @DatabaseField(columnName = "is_user", canBeNull = false)
        public boolean isUser;
        @DatabaseField(columnName = "type", canBeNull = false, unknownEnumName = "NORMAL")
        public ChatMessage.MessageType type = ChatMessage.MessageType.NORMAL;
        @DatabaseField(columnName = "tool_name")
        public String toolName;
        @DatabaseField(columnName = "tool_args_json")
        public String toolArgsJson;
        @DatabaseField(columnName = "call_id")
        public String callId;
        @DatabaseField(columnName = "turn_id")
        public String turnId;
        @DatabaseField(columnName = "call_state")
        public String callState;
        @DatabaseField(columnName = "call_state_kind")
        public String callStateKind;
        @DatabaseField(columnName = "created_at", canBeNull = false)
        public long createdAt;

        public ChatMessageRow() {}
    }

    @DatabaseTable(tableName = "chat_attachments")
    public static class ChatAttachmentRow {
        @DatabaseField(columnName = "id", id = true)
        public String id;
        @DatabaseField(columnName = "message_id", canBeNull = false, indexName = "idx_chat_attachments_message",
                columnDefinition = "INTEGER NOT NULL REFERENCES chat_messages(id) ON DELETE CASCADE")
        public long messageId;
        @DatabaseField(columnName = "session_id", canBeNull = false, index = true,
                columnDefinition = "TEXT NOT NULL REFERENCES chat_sessions(id) ON DELETE CASCADE")
        public String sessionId;
        @DatabaseField(columnName = "ordinal", canBeNull = false, indexName = "idx_chat_attachments_message")
        public int ordinal;
        @DatabaseField(columnName = "name", canBeNull = false)
        public String name;
        @DatabaseField(columnName = "mime_type", canBeNull = false)
        public String mimeType;
        @DatabaseField(columnName = "attachment_type", canBeNull = false, unknownEnumName = "FILE")
        public ChatAttachment.AttachmentType attachmentType = ChatAttachment.AttachmentType.FILE;
        @DatabaseField(columnName = "relative_path", canBeNull = false)
        public String relativePath;
        @DatabaseField(columnName = "byte_size", canBeNull = false)
        public long byteSize;

        public ChatAttachmentRow() {}
    }

    @DatabaseTable(tableName = "chat_changesets")
    public static class ChatChangesetRow {
        @DatabaseField(columnName = "id", generatedId = true)
        public long id;
        @DatabaseField(columnName = "session_id", canBeNull = false, index = true, uniqueCombo = true,
                columnDefinition = "TEXT NOT NULL REFERENCES chat_sessions(id) ON DELETE CASCADE")
        public String sessionId;
        @DatabaseField(columnName = "file_path", canBeNull = false, uniqueCombo = true)
        public String filePath;
        @DatabaseField(columnName = "change_type", canBeNull = false)
        public WorkspaceChangesetTracker.ChangeType changeType;
        @DatabaseField(columnName = "backup_path", canBeNull = false)
        public String backupPath;
        @DatabaseField(columnName = "created_at", canBeNull = false)
        public long createdAt;

        public ChatChangesetRow() {}
    }
}
