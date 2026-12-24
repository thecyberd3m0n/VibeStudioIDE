package com.vibestudio.app.db.entities;

import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;
import com.j256.ormlite.field.DatabaseField;
import com.j256.ormlite.table.DatabaseTable;
import com.vibestudio.app.chat.history.ChatSessionRecord;

import java.util.List;

@DatabaseTable(tableName = "chat_sessions")
public class ChatSessionRow {
    @Expose
    @SerializedName("id")
    @DatabaseField(columnName = "id", id = true)
    public String id;

    @Expose
    @SerializedName("title")
    @DatabaseField(columnName = "title")
    public String title;

    @Expose
    @SerializedName("workspace_path")
    @DatabaseField(columnName = "workspace_path")
    public String workspacePath;

    @Expose
    @SerializedName("active_agent_name")
    @DatabaseField(columnName = "active_agent_name")
    public String activeAgentName;

    @Expose
    @SerializedName("loaded_skills_json")
    @DatabaseField(columnName = "loaded_skills_json", canBeNull = false, defaultValue = "[]")
    public String loadedSkillsJson = "[]";

    @Expose
    @SerializedName("last_tool_name")
    @DatabaseField(columnName = "last_tool_name")
    public String lastToolName;

    @Expose
    @SerializedName("last_provider")
    @DatabaseField(columnName = "last_provider")
    public String lastProvider;

    @Expose
    @SerializedName("last_model")
    @DatabaseField(columnName = "last_model")
    public String lastModel;

    @Expose
    @SerializedName("status")
    @DatabaseField(columnName = "status", canBeNull = false, defaultValue = "IDLE", unknownEnumName = "IDLE")
    public ChatSessionRecord.Status status = ChatSessionRecord.Status.IDLE;

    @Expose
    @SerializedName("created_at")
    @DatabaseField(columnName = "created_at", canBeNull = false)
    public long createdAt;

    @Expose
    @SerializedName("updated_at")
    @DatabaseField(columnName = "updated_at", canBeNull = false, index = true)
    public long updatedAt;

    // Non-persisted (no @DatabaseField) nested collections populated only during JSON export/import.
    @Expose
    @SerializedName("messages")
    public List<ChatMessageRow> messages;

    @Expose
    @SerializedName("permissions")
    public List<ChatPermissionRow> permissions;

    public ChatSessionRow() {}
}
