package com.vibestudio.app.db.entities;

import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;
import com.j256.ormlite.field.DatabaseField;
import com.j256.ormlite.table.DatabaseTable;

@DatabaseTable(tableName = "chat_session_permissions")
public class ChatPermissionRow {
    @DatabaseField(columnName = "id", generatedId = true)
    public long id;

    @DatabaseField(columnName = "session_id", canBeNull = false, index = true, uniqueCombo = true,
            columnDefinition = "TEXT NOT NULL REFERENCES chat_sessions(id) ON DELETE CASCADE")
    public String sessionId;

    @Expose
    @SerializedName("permission_type")
    @DatabaseField(columnName = "permission_type", canBeNull = false, uniqueCombo = true)
    public String permissionType;

    @Expose
    @SerializedName("target")
    @DatabaseField(columnName = "target", canBeNull = false, defaultValue = "", uniqueCombo = true)
    public String target = "";

    @Expose
    @SerializedName("granted")
    @DatabaseField(columnName = "granted", canBeNull = false)
    public boolean granted;

    @Expose
    @SerializedName("created_at")
    @DatabaseField(columnName = "created_at", canBeNull = false)
    public long createdAt;

    public ChatPermissionRow() {}
}
