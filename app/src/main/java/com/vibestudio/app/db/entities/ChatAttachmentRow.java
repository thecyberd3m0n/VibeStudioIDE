package com.vibestudio.app.db.entities;

import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;
import com.j256.ormlite.field.DatabaseField;
import com.j256.ormlite.table.DatabaseTable;
import com.vibestudio.app.chat.model.ChatAttachment;

@DatabaseTable(tableName = "chat_attachments")
public class ChatAttachmentRow {
    @Expose
    @SerializedName("id")
    @DatabaseField(columnName = "id", id = true)
    public String id;

    @DatabaseField(columnName = "message_id", canBeNull = false, indexName = "idx_chat_attachments_message",
            columnDefinition = "INTEGER NOT NULL REFERENCES chat_messages(id) ON DELETE CASCADE")
    public long messageId;

    @DatabaseField(columnName = "session_id", canBeNull = false, index = true,
            columnDefinition = "TEXT NOT NULL REFERENCES chat_sessions(id) ON DELETE CASCADE")
    public String sessionId;

    @Expose
    @SerializedName("ordinal")
    @DatabaseField(columnName = "ordinal", canBeNull = false, indexName = "idx_chat_attachments_message")
    public int ordinal;

    @Expose
    @SerializedName("name")
    @DatabaseField(columnName = "name", canBeNull = false)
    public String name;

    @Expose
    @SerializedName("mime_type")
    @DatabaseField(columnName = "mime_type", canBeNull = false)
    public String mimeType;

    @Expose
    @SerializedName("attachment_type")
    @DatabaseField(columnName = "attachment_type", canBeNull = false, unknownEnumName = "FILE")
    public ChatAttachment.AttachmentType attachmentType = ChatAttachment.AttachmentType.FILE;

    @Expose
    @SerializedName("relative_path")
    @DatabaseField(columnName = "relative_path", canBeNull = false)
    public String relativePath;

    @Expose
    @SerializedName("byte_size")
    @DatabaseField(columnName = "byte_size", canBeNull = false)
    public long byteSize;

    public ChatAttachmentRow() {}
}
