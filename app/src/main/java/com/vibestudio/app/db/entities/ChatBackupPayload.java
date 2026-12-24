package com.vibestudio.app.db.entities;

import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;

import java.util.List;

/** Top-level JSON envelope for {@code chats/sessions.json} in user data backups. */
public class ChatBackupPayload {
    @Expose
    @SerializedName("version")
    public int version = 1;

    @Expose
    @SerializedName("sessions")
    public List<ChatSessionRow> sessions;

    public ChatBackupPayload() {}

    public ChatBackupPayload(int version, List<ChatSessionRow> sessions) {
        this.version = version;
        this.sessions = sessions;
    }
}
