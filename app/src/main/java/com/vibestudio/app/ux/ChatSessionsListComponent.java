package com.vibestudio.app.ux;

import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.vibestudio.app.R;
import com.vibestudio.app.chat.history.ChatSessionRecord;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Presentational chat sessions list: draws a {@link ChatSessionsUiState} and reports user intents
 * via {@link Listener}. Holds no business state and never talks to session or DB managers.
 */
public class ChatSessionsListComponent {

    public interface Listener {
        void onSessionClicked(String sessionId);
        void onSessionResumeClicked(String sessionId);
        void onSessionOpenInNewTabClicked(String sessionId);
        void onSessionDeleteClicked(String sessionId);
        void onNewChatClicked();
    }

    private final Context mContext;
    private final Listener mListener;
    private final TextView mSubtitle;
    private final RecyclerView mRecyclerView;
    private final View mEmptyState;
    private final SessionsAdapter mAdapter;

    public ChatSessionsListComponent(View root, Listener listener) {
        mContext = root.getContext();
        mListener = listener;
        mSubtitle = root.findViewById(R.id.chat_sessions_subtitle);
        mRecyclerView = root.findViewById(R.id.rv_chat_sessions);
        mEmptyState = root.findViewById(R.id.chat_sessions_empty_state);

        mAdapter = new SessionsAdapter();
        if (mRecyclerView != null) {
            mRecyclerView.setLayoutManager(new LinearLayoutManager(mContext));
            mRecyclerView.setAdapter(mAdapter);
        }

        View btnNew = root.findViewById(R.id.btn_new_chat_session);
        if (btnNew != null) {
            btnNew.setOnClickListener(v -> {
                if (mListener != null) mListener.onNewChatClicked();
            });
        }
        View btnEmptyNew = root.findViewById(R.id.btn_empty_new_chat);
        if (btnEmptyNew != null) {
            btnEmptyNew.setOnClickListener(v -> {
                if (mListener != null) mListener.onNewChatClicked();
            });
        }
    }

    public void render(ChatSessionsUiState state) {
        List<ChatSessionsUiState.Item> items = state != null ? state.items : java.util.Collections.<ChatSessionsUiState.Item>emptyList();
        mAdapter.submit(items);

        boolean empty = items.isEmpty();
        if (mRecyclerView != null) {
            mRecyclerView.setVisibility(empty ? View.GONE : View.VISIBLE);
        }
        if (mEmptyState != null) {
            mEmptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        }
        if (mSubtitle != null) {
            if (empty) {
                mSubtitle.setText(R.string.chat_sessions_subtitle_default);
            } else if (items.size() == 1) {
                mSubtitle.setText(R.string.chat_sessions_count_single);
            } else {
                mSubtitle.setText(mContext.getString(R.string.chat_sessions_count_plural, items.size()));
            }
        }
    }

    private void showItemMenu(View anchor, ChatSessionsUiState.Item item) {
        PopupMenu menu = new PopupMenu(
                new ContextThemeWrapper(mContext, android.R.style.Theme_DeviceDefault), anchor);
        if (item.status == ChatSessionRecord.Status.INTERRUPTED) {
            menu.getMenu().add(0, 1, 0, R.string.chat_sessions_menu_resume);
        }
        menu.getMenu().add(0, 2, 1, R.string.chat_sessions_menu_open_new_tab);
        menu.getMenu().add(0, 3, 2, R.string.chat_sessions_menu_delete);
        menu.setOnMenuItemClickListener(menuItem -> {
            if (mListener == null) return false;
            if (menuItem.getItemId() == 1) {
                mListener.onSessionResumeClicked(item.id);
                return true;
            } else if (menuItem.getItemId() == 2) {
                mListener.onSessionOpenInNewTabClicked(item.id);
                return true;
            } else if (menuItem.getItemId() == 3) {
                mListener.onSessionDeleteClicked(item.id);
                return true;
            }
            return false;
        });
        menu.show();
    }

    private static String formatRelativeTime(long timestampMs) {
        if (timestampMs <= 0) return "";
        long diffMs = Math.max(0L, System.currentTimeMillis() - timestampMs);
        long minutes = diffMs / 60_000L;
        if (minutes < 1) return "Just now";
        if (minutes < 60) return minutes + "m ago";
        long hours = minutes / 60L;
        if (hours < 24) return hours + "h ago";
        long days = hours / 24L;
        if (days < 7) return days + "d ago";
        return new SimpleDateFormat("MMM d", Locale.US).format(new Date(timestampMs));
    }

    private final class SessionsAdapter extends RecyclerView.Adapter<SessionViewHolder> {

        private final List<ChatSessionsUiState.Item> mItems = new ArrayList<>();

        void submit(List<ChatSessionsUiState.Item> items) {
            mItems.clear();
            mItems.addAll(items);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public SessionViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View row = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_chat_session, parent, false);
            return new SessionViewHolder(row);
        }

        @Override
        public void onBindViewHolder(@NonNull SessionViewHolder holder, int position) {
            ChatSessionsUiState.Item item = mItems.get(position);
            holder.bind(item);
        }

        @Override
        public int getItemCount() {
            return mItems.size();
        }
    }

    private final class SessionViewHolder extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView time;
        final View moreBtn;
        final ImageView workspaceIcon;
        final TextView workspaceText;
        final StatusBadgeView statusBadge;

        SessionViewHolder(@NonNull View itemView) {
            super(itemView);
            title = itemView.findViewById(R.id.tv_session_title);
            time = itemView.findViewById(R.id.tv_session_time);
            moreBtn = itemView.findViewById(R.id.btn_session_more);
            workspaceIcon = itemView.findViewById(R.id.iv_session_workspace_icon);
            workspaceText = itemView.findViewById(R.id.tv_session_workspace);
            statusBadge = itemView.findViewById(R.id.session_status_badge);
        }

        void bind(ChatSessionsUiState.Item item) {
            String displayTitle = item.title != null && !item.title.trim().isEmpty()
                    ? item.title.trim()
                    : mContext.getString(R.string.chat_sessions_untitled);
            title.setText(displayTitle);
            time.setText(formatRelativeTime(item.updatedAtMs));

            workspaceIcon.setImageResource(item.isGitRepo ? R.drawable.ic_git_repo : R.drawable.ic_folder);
            workspaceText.setText(item.workspaceLabel != null && !item.workspaceLabel.isEmpty()
                    ? item.workspaceLabel
                    : mContext.getString(R.string.chat_sessions_default_workspace));

            bindStatusBadge(item);

            itemView.setOnClickListener(v -> {
                if (mListener != null) mListener.onSessionClicked(item.id);
            });
            moreBtn.setOnClickListener(v -> showItemMenu(v, item));
        }

        private void bindStatusBadge(ChatSessionsUiState.Item item) {
            boolean clickableResume = false;
            switch (item.status) {
                case RUNNING:
                    statusBadge.setStatus(StatusBadgeView.Tone.ACCENT, R.string.chat_status_running);
                    break;
                case INTERRUPTED:
                    statusBadge.setStatus(StatusBadgeView.Tone.WARN, R.string.chat_status_interrupted);
                    clickableResume = true;
                    break;
                case ERROR:
                    statusBadge.setStatus(StatusBadgeView.Tone.ERROR, R.string.chat_status_error);
                    break;
                case STOPPED:
                    statusBadge.setStatus(StatusBadgeView.Tone.MUTED, R.string.chat_status_stopped);
                    break;
                case IDLE:
                default:
                    statusBadge.setStatus(StatusBadgeView.Tone.NEUTRAL, R.string.chat_status_idle);
                    break;
            }
            statusBadge.setOnClickListener(clickableResume
                    ? v -> { if (mListener != null) mListener.onSessionResumeClicked(item.id); }
                    : null);
            statusBadge.setClickable(clickableResume);
            statusBadge.setFocusable(clickableResume);
        }
    }
}
