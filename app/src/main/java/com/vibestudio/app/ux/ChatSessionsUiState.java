package com.vibestudio.app.ux;

import com.vibestudio.app.chat.history.ChatSessionRecord;

import java.util.Collections;
import java.util.List;

/** Immutable snapshot of everything the chat sessions list needs to draw itself. */
public final class ChatSessionsUiState {

    public static final class Item {
        public final String id;
        public final String title;
        public final String workspaceLabel;
        public final boolean isGitRepo;
        public final ChatSessionRecord.Status status;
        public final long updatedAtMs;

        public Item(String id,
                    String title,
                    String workspaceLabel,
                    boolean isGitRepo,
                    ChatSessionRecord.Status status,
                    long updatedAtMs) {
            this.id = id;
            this.title = title;
            this.workspaceLabel = workspaceLabel;
            this.isGitRepo = isGitRepo;
            this.status = status != null ? status : ChatSessionRecord.Status.IDLE;
            this.updatedAtMs = updatedAtMs;
        }
    }

    public final List<Item> items;

    public ChatSessionsUiState(List<Item> items) {
        this.items = items != null ? items : Collections.<Item>emptyList();
    }
}
