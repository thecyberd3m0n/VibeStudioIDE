package com.vibestudio.app.db.entities;

import com.j256.ormlite.field.DatabaseField;
import com.j256.ormlite.table.DatabaseTable;
import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;

@DatabaseTable(tableName = "chat_changesets")
public class ChatChangesetRow {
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
