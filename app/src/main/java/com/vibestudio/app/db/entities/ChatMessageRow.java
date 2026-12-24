package com.vibestudio.app.db.entities;

import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;
import com.j256.ormlite.field.DatabaseField;
import com.j256.ormlite.table.DatabaseTable;
import com.vibestudio.app.chat.model.ChatMessage;

import java.util.List;

@DatabaseTable(tableName = "chat_messages")
public class ChatMessageRow {
    @DatabaseField(columnName = "id", generatedId = true)
    public long id;

    @DatabaseField(columnName = "session_id", canBeNull = false, uniqueCombo = true,
            indexName = "idx_chat_messages_session_seq",
            columnDefinition = "TEXT NOT NULL REFERENCES chat_sessions(id) ON DELETE CASCADE")
    public String sessionId;

    @Expose
    @SerializedName("seq")
    @DatabaseField(columnName = "seq", canBeNull = false, uniqueCombo = true,
            indexName = "idx_chat_messages_session_seq")
    public int seq;

    @Expose
    @SerializedName("role")
    @DatabaseField(columnName = "role", canBeNull = false)
    public String role;

    @Expose
    @SerializedName("provider_name")
    @DatabaseField(columnName = "provider_name")
    public String providerName;

    @Expose
    @SerializedName("model_id")
    @DatabaseField(columnName = "model_id")
    public String modelId;

    @Expose
    @SerializedName("text")
    @DatabaseField(columnName = "text")
    public String text;

    @Expose
    @SerializedName("is_user")
    @DatabaseField(columnName = "is_user", canBeNull = false)
    public boolean isUser;

    @Expose
    @SerializedName("type")
    @DatabaseField(columnName = "type", canBeNull = false, unknownEnumName = "NORMAL")
    public ChatMessage.MessageType type = ChatMessage.MessageType.NORMAL;

    @Expose
    @SerializedName("tool_name")
    @DatabaseField(columnName = "tool_name")
    public String toolName;

    @Expose
    @SerializedName("tool_args_json")
    @DatabaseField(columnName = "tool_args_json")
    public String toolArgsJson;

    @Expose
    @SerializedName("call_id")
    @DatabaseField(columnName = "call_id")
    public String callId;

    @Expose
    @SerializedName("turn_id")
    @DatabaseField(columnName = "turn_id")
    public String turnId;

    @Expose
    @SerializedName("call_state")
    @DatabaseField(columnName = "call_state")
    public String callState;

    @Expose
    @SerializedName("call_state_kind")
    @DatabaseField(columnName = "call_state_kind")
    public String callStateKind;

    @Expose
    @SerializedName("created_at")
    @DatabaseField(columnName = "created_at", canBeNull = false)
    public long createdAt;

    // Non-persisted (no @DatabaseField) nested attachments populated only during JSON export/import.
    @Expose
    @SerializedName("attachments")
    public List<ChatAttachmentRow> attachments;

    public ChatMessageRow() {}
}
