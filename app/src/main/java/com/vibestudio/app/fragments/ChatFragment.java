package com.vibestudio.app.fragments;

import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.tab.TabType;
import com.vibestudio.app.fragments.ImageViewerFragment;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.provider.MediaStore;
import android.widget.PopupMenu;
import android.util.Base64;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import com.vibestudio.app.chat.model.ChatAttachment;


import java.io.File;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.text.TextWatcher;
import android.text.InputFilter;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.HorizontalScrollView;
import android.widget.TextView;
import io.noties.markwon.AbstractMarkwonPlugin;
import io.noties.markwon.Markwon;
import io.noties.markwon.core.MarkwonTheme;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.ext.tables.TablePlugin;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.R;
import com.vibestudio.app.chat.connection.ModelConnectionManager;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.chat.session.ChatSession;
import com.vibestudio.app.chat.skills.Skill;
import java.util.ArrayList;
import java.util.Locale;

import com.vibestudio.app.chat.router.AiRouter;
import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;
import com.vibestudio.app.chat.session.ChatSessionManager;
import com.vibestudio.app.mcp.ToolMessageFactory;
import com.vibestudio.app.view.BaseToolMessageView;
import com.vibestudio.app.view.CustomStatusToolMessage;
import com.vibestudio.app.view.ToolActivityGroupView;

import java.util.List;

public class ChatFragment extends Fragment implements ChatSession.OnChatMessageListener {

    /** Implemented by a parent container (e.g. {@link ChatSessionsFragment}) to handle back navigation. */
    public interface NavigationHost {
        void onNavigateBackFromChat();
    }

    public static class SkillSpan {
        private final String mSkillName;

        public SkillSpan(String skillName) {
            this.mSkillName = skillName;
        }

        public String getSkillName() {
            return mSkillName;
        }
    }


    private static final String ARG_SESSION_ID = "session_id";
    private static final int MATCH_PARENT = -1;
    private static final int WRAP_CONTENT = -2;

    private ChatSession mChatSession;
    private String mSessionId;
    private static final int REQUEST_CODE_PICK_IMAGE = 2001;
    private static final int REQUEST_CODE_TAKE_PHOTO = 2002;
    private static final int REQUEST_CODE_PICK_FILE = 2003;

    private LinearLayout mAttachmentsPreviewContainer;
    private HorizontalScrollView mAttachmentsPreviewScroll;
    private final List<ChatAttachment> mPendingAttachments = new ArrayList<>();

    private ImageView mScopeIcon;
    private TextView mHeaderSubtitle;
    private View mSessionBadgeContainer;
    private View mSessionBadgeDot;
    private TextView mSessionBadge;
    private ScrollView mChatScroll;
    private LinearLayout mChatContainer;
    private EditText mMsgInput;
    private FrameLayout mBtnActionButton;
    private ImageView mIvActionIcon;
    private TextView mTvCharCounter;
    private Markwon mMarkwon;
    private ProgressBar mProgressBar;
    private View mInterruptedBar;
    private View mBtnResume;
    private LinearLayout mChangesetBar;

    private LinearLayout mSkillAutocompleteContainer;
    private LinearLayout mSkillAutocompleteList;

    public static ChatFragment newInstance(ChatSession session) {
        ChatFragment fragment = new ChatFragment();
        Bundle args = new Bundle();
        if (session != null) {
            args.putString(ARG_SESSION_ID, session.getId());
        }
        fragment.setArguments(args);
        return fragment;
    }

    private void ensureSession() {
        if (mSessionId == null && getArguments() != null) {
            mSessionId = getArguments().getString(ARG_SESSION_ID);
        }
        if (mChatSession == null && mSessionId != null) {
            mChatSession = ChatSessionManager.getInstance().getSession(mSessionId);
        }
        if (mChatSession == null) {
            mChatSession = ChatSessionManager.getInstance().createSession();
            mSessionId = mChatSession.getId();
        }
    }

    public ChatSession getChatSession() {
        ensureSession();
        return mChatSession;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ensureSession();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        ensureSession();
        final Context context = getContext();
        if (context == null) return null;

        View root = inflater.inflate(R.layout.fragment_chat, container, false);

        View btnBack = root.findViewById(R.id.btn_chat_back);
        if (btnBack != null) {
            boolean hasBackHost = getParentFragment() instanceof NavigationHost;
            btnBack.setVisibility(hasBackHost ? View.VISIBLE : View.GONE);
            if (hasBackHost) {
                btnBack.setOnClickListener(v -> {
                    if (getParentFragment() instanceof NavigationHost) {
                        ((NavigationHost) getParentFragment()).onNavigateBackFromChat();
                    }
                });
            }
        }

        mScopeIcon = root.findViewById(R.id.chat_scope_icon);
        mHeaderSubtitle = root.findViewById(R.id.chat_header_subtitle);
        mSessionBadgeContainer = root.findViewById(R.id.chat_session_badge_container);
        mSessionBadgeDot = root.findViewById(R.id.chat_session_badge_dot);
        mSessionBadge = root.findViewById(R.id.chat_session_badge);
        if (mSessionBadgeContainer != null) {
            mSessionBadgeContainer.setOnClickListener(v -> {
                for (com.vibestudio.app.tab.TabItem tab : TabManager.getInstance().getTabs()) {
                    if (tab.getType() == TabType.SETTINGS && tab.getFragment() instanceof SettingsFragment) {
                        SettingsFragment sf = (SettingsFragment) tab.getFragment();
                        TabManager.getInstance().selectTab(tab);
                        if (sf.isAdded()) {
                            sf.switchSubTab(0);
                            return;
                        }
                    }
                }
                SettingsFragment.sPendingSubTab = 0;
                TabManager.getInstance().openTab(TabType.SETTINGS);
            });
        }
        mChatScroll = root.findViewById(R.id.chat_scroll);
        mChatContainer = root.findViewById(R.id.chat_container);
        mSkillAutocompleteContainer = root.findViewById(R.id.skill_autocomplete_container);
        mSkillAutocompleteList = root.findViewById(R.id.skill_autocomplete_list);
        mProgressBar = root.findViewById(R.id.chat_progress_bar);
        // Non-Animatable level-driven Drawable so ProgressBar's wall-clock AlphaAnimation animates
        // even when ValueAnimator.areAnimatorsEnabled() is false (sDurationScale == 0).
        final int tealColor = context.getColor(R.color.vibe_accent_teal);
        final int tealTrackColor = (tealColor & 0x00FFFFFF) | 0x33000000;
        mProgressBar.setIndeterminateDrawable(new Drawable() {
            private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override
            public void draw(@NonNull Canvas canvas) {
                Rect b = getBounds();
                float w = b.width();
                if (w <= 0) return;
                float t = (getLevel() % 10000) / 10000f;
                float v = Math.min(1f, t / 0.75f);
                float u = t < 0.3f ? 0f : Math.min(1f, (t - 0.3f) / 0.7f);
                mPaint.setColor(tealTrackColor);
                canvas.drawRect(b, mPaint);
                mPaint.setColor(tealColor);
                canvas.drawRect(b.left + w * u * u, b.top, b.left + w * (1f - (1f - v) * (1f - v)), b.bottom, mPaint);
            }
            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(@Nullable ColorFilter colorFilter) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        });
        mInterruptedBar = root.findViewById(R.id.chat_interrupted_bar);
        mBtnResume = root.findViewById(R.id.btn_chat_resume);
        if (mBtnResume != null) {
            mBtnResume.setOnClickListener(v -> {
                if (mChatSession == null || mChatSession.isLoading()) return;
                if (!ModelConnectionManager.getInstance().isConnectedAndConfigured(context)) {
                    Toast.makeText(context, ModelConnectionManager.getInstance().getConnectionStatusMessage(context), Toast.LENGTH_LONG).show();
                }
                mChatSession.resumeInterrupted(context);
                updateInterruptedBar();
            });
        }
        mChangesetBar = root.findViewById(R.id.chat_changeset_bar);
        mAttachmentsPreviewScroll = root.findViewById(R.id.chat_attachments_scroll);
        mAttachmentsPreviewContainer = root.findViewById(R.id.chat_attachments_container);
        mMsgInput = root.findViewById(R.id.chat_msg_input);
        mBtnActionButton = root.findViewById(R.id.btn_chat_action);
        mIvActionIcon = root.findViewById(R.id.iv_chat_action_icon);
        mTvCharCounter = root.findViewById(R.id.tv_char_counter);

        View btnAdd = root.findViewById(R.id.btn_chat_add);
        btnAdd.setOnClickListener(v -> showAttachmentDropdown(v, context));

        updateHeaderScope();
        updateSessionBadge();

        mMsgInput.setFilters(new InputFilter[] {
            new InputFilter() {
                @Override
                public CharSequence filter(CharSequence source, int start, int end, Spanned dest, int dstart, int dend) {
                    if (source != null && source.length() == 0 && dend - dstart == 1) {
                        SkillSpan[] spans = dest.getSpans(0, dest.length(), SkillSpan.class);
                        for (SkillSpan span : spans) {
                            int spanStart = dest.getSpanStart(span);
                            int spanEnd = dest.getSpanEnd(span);
                            if (spanStart < 0 || spanEnd < 0) continue;

                            boolean touchesSpan = (dstart >= spanStart && dstart <= spanEnd) ||
                                                  (dstart == spanEnd && dend == spanEnd + 1) ||
                                                  (dstart == spanEnd && spanEnd < dest.length() && dest.charAt(spanEnd) == ' ');

                            if (touchesSpan) {
                                final int deleteStart = spanStart;
                                final int deleteEnd = (spanEnd < dest.length() && dest.charAt(spanEnd) == ' ') ? spanEnd + 1 : spanEnd;
                                mMsgInput.post(() -> {
                                    Editable editable = mMsgInput.getText();
                                    if (editable != null) {
                                        int st = Math.min(deleteStart, editable.length());
                                        int en = Math.min(deleteEnd, editable.length());
                                        if (st >= 0 && en > st) {
                                            editable.removeSpan(span);
                                            editable.delete(st, en);
                                        }
                                    }
                                });
                                return "";
                            }
                        }
                    }
                    return null;
                }
            },
            new InputFilter.LengthFilter(ChatSession.MAX_INPUT_CHARS)
        });

        updateCharCounter();

        mBtnActionButton.setOnClickListener(v -> onActionButtonClicked(context));

        mMsgInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateCharCounter();
                updateActionButtonState();
                checkAndShowSkillAutocomplete(context, s != null ? s.toString() : "");
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (s == null || mChatSession == null) return;
                String text = s.toString();
                List<Skill> skills = mChatSession.getAvailableSkills();
                if (skills == null) return;
                for (Skill skill : skills) {
                    String cmd = skill.getSlashCommand();
                    int index = 0;
                    while ((index = text.indexOf(cmd, index)) != -1) {
                        int spanStart = index;
                        int spanEnd = index + cmd.length();

                        boolean validPre = (spanStart == 0 || Character.isWhitespace(text.charAt(spanStart - 1)));
                        boolean validPost = (spanEnd == text.length() || Character.isWhitespace(text.charAt(spanEnd)));

                        if (validPre && validPost) {
                            SkillSpan[] existingSpans = s.getSpans(spanStart, spanEnd, SkillSpan.class);
                            if (existingSpans.length == 0) {
                                SkillSpan skillSpan = new SkillSpan(skill.getName());
                                ForegroundColorSpan colorSpan = new ForegroundColorSpan(context.getColor(R.color.vibe_accent_teal));
                                StyleSpan boldSpan = new StyleSpan(Typeface.BOLD);
                                UnderlineSpan underlineSpan = new UnderlineSpan();

                                s.setSpan(skillSpan, spanStart, spanEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                                s.setSpan(colorSpan, spanStart, spanEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                                s.setSpan(boldSpan, spanStart, spanEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                                s.setSpan(underlineSpan, spanStart, spanEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                            }
                        }
                        index = spanEnd;
                    }
                }
            }
        });

        if (mChatSession != null) {
            mChatSession.addListener(this);
            renderChatHistory(context);
            updateChangesetBar(context);
            updateInterruptedBar();
        }

        return root;
    }

    private void updateHeaderScope() {
        if (mHeaderSubtitle == null || mScopeIcon == null) return;
        if (mChatSession != null && mChatSession.getWorkspacePath() != null && !mChatSession.getWorkspacePath().isEmpty()) {
            File wsDir = new File(mChatSession.getWorkspacePath());
            boolean isRepo = com.vibestudio.app.git.GitManager.getInstance().isGitRoot(wsDir)
                    || com.vibestudio.app.git.GitManager.getInstance().isGitRepository(wsDir);
            mScopeIcon.setImageResource(isRepo ? R.drawable.ic_git_repo : R.drawable.ic_folder);
            mScopeIcon.setVisibility(View.VISIBLE);
            mHeaderSubtitle.setText(wsDir.getName());
        } else {
            mScopeIcon.setVisibility(View.GONE);
            mHeaderSubtitle.setText(R.string.app_name);
        }
    }

    private void updateSessionBadge() {
        if (mSessionBadge == null) return;
        AiRouter router = AiRouter.getInstance();
        Context context = getContext();
        String activeKey = null;
        if (context != null) {
            router.loadActiveProvider(context);
            activeKey = router.getActiveApiKey(context);
        }
        boolean connected = activeKey != null && !activeKey.trim().isEmpty();
        if (!connected) {
            if (mSessionBadgeContainer != null) {
                mSessionBadgeContainer.setBackgroundResource(R.drawable.bg_status_pill_error);
            }
            if (mSessionBadgeDot != null) {
                mSessionBadgeDot.setBackgroundResource(R.drawable.dot_error);
            }
            mSessionBadge.setText(R.string.chat_disconnected_badge);
            mSessionBadge.setTextColor(mSessionBadge.getContext().getColor(R.color.vibe_error_red));
            return;
        }
        if (mSessionBadgeContainer != null) {
            mSessionBadgeContainer.setBackgroundResource(R.drawable.bg_status_pill_neutral);
        }
        if (mSessionBadgeDot != null) {
            mSessionBadgeDot.setBackgroundResource(R.drawable.dot_teal);
        }
        mSessionBadge.setTextColor(mSessionBadge.getContext().getColor(R.color.vibe_text_primary));
        String modelName = router.getActiveModelName(router.getActiveProviderName());
        if (modelName == null || modelName.trim().isEmpty()) {
            mSessionBadge.setText(R.string.chat_default_badge);
            return;
        }
        String shortName = modelName.trim();
        int slash = shortName.lastIndexOf('/');
        if (slash >= 0 && slash < shortName.length() - 1) {
            shortName = shortName.substring(slash + 1);
        }
        String[] spaceParts = shortName.split("\\s+");
        shortName = spaceParts[spaceParts.length - 1];
        String stripped = shortName.replaceAll(
                "(?i)(-(?:\\d{4}-\\d{2}-\\d{2}|\\d{8}|\\d{2}-\\d{2}|\\d{3}|latest|preview|exp))+$",
                ""
        );
        if (!stripped.isEmpty()) {
            shortName = stripped;
        }
        while (shortName.length() > 14) {
            int dash = shortName.indexOf('-');
            if (dash < 0 || dash == shortName.length() - 1) break;
            shortName = shortName.substring(dash + 1);
        }
        mSessionBadge.setText(shortName.toUpperCase(Locale.US));
    }

    
    
    private void checkAndShowSkillAutocomplete(Context context, String input) {
        if (mSkillAutocompleteContainer == null || mSkillAutocompleteList == null) return;
        if (input == null || input.isEmpty()) {
            mSkillAutocompleteContainer.setVisibility(View.GONE);
            return;
        }

        int selectionEnd = mMsgInput.getSelectionEnd();
        if (selectionEnd <= 0) selectionEnd = input.length();
        String sub = input.substring(0, selectionEnd);

        int lastSlash = sub.lastIndexOf("/");
        if (lastSlash < 0) {
            mSkillAutocompleteContainer.setVisibility(View.GONE);
            return;
        }

        if (lastSlash > 0 && !Character.isWhitespace(sub.charAt(lastSlash - 1))) {
            mSkillAutocompleteContainer.setVisibility(View.GONE);
            return;
        }

        String query = sub.substring(lastSlash + 1);
        if (query.contains(" ")) {
            mSkillAutocompleteContainer.setVisibility(View.GONE);
            return;
        }

        List<Skill> allSkills = getChatSession().getAvailableSkills();
        List<Skill> matchedSkills = new ArrayList<>();
        for (Skill s : allSkills) {
            if (s.getName().toLowerCase().startsWith(query.toLowerCase())
                    || s.getName().toLowerCase().contains(query.toLowerCase())) {
                matchedSkills.add(s);
            }
        }

        if (matchedSkills.isEmpty()) {
            mSkillAutocompleteContainer.setVisibility(View.GONE);
            return;
        }

        renderSkillAutocompleteList(context, matchedSkills, lastSlash, selectionEnd);
        mSkillAutocompleteContainer.setVisibility(View.VISIBLE);
    }

    private void renderSkillAutocompleteList(Context context, List<Skill> skills, int lastSlashIdx, int selectionEnd) {
        mSkillAutocompleteList.removeAllViews();

        for (Skill skill : skills) {
            LinearLayout itemRow = new LinearLayout(context);
            itemRow.setOrientation(LinearLayout.HORIZONTAL);
            itemRow.setGravity(Gravity.CENTER_VERTICAL);
            itemRow.setPadding(dpToPx(context, 16), dpToPx(context, 10), dpToPx(context, 16), dpToPx(context, 10));
            itemRow.setClickable(true);
            itemRow.setFocusable(true);

            TypedValue outValue = new TypedValue();
            context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, outValue, true);
            itemRow.setBackgroundResource(outValue.resourceId);

            TextView tvCmd = new TextView(context);
            tvCmd.setText(skill.getSlashCommand());
            tvCmd.setTextColor(context.getColor(R.color.vibe_accent_teal));
            tvCmd.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tvCmd.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            tvCmd.setPadding(0, 0, dpToPx(context, 12), 0);
            itemRow.addView(tvCmd);

            TextView tvDesc = new TextView(context);
            tvDesc.setText(skill.getDescription());
            tvDesc.setTextColor(Color.parseColor("#8E95A6"));
            tvDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tvDesc.setSingleLine(true);
            tvDesc.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams descParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.0f);
            tvDesc.setLayoutParams(descParams);
            itemRow.addView(tvDesc);

            itemRow.setOnClickListener(v -> {
                Editable text = mMsgInput.getText();
                if (text != null) {
                    String cmd = skill.getSlashCommand();
                    String replacement = cmd + " ";
                    int spanStart = lastSlashIdx;
                    int spanEnd = lastSlashIdx + cmd.length();

                    text.replace(lastSlashIdx, selectionEnd, replacement);

                    SkillSpan skillSpan = new SkillSpan(skill.getName());
                    ForegroundColorSpan colorSpan = new ForegroundColorSpan(context.getColor(R.color.vibe_accent_teal));
                    StyleSpan boldSpan = new StyleSpan(Typeface.BOLD);
                    UnderlineSpan underlineSpan = new UnderlineSpan();

                    text.setSpan(skillSpan, spanStart, spanEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    text.setSpan(colorSpan, spanStart, spanEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    text.setSpan(boldSpan, spanStart, spanEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    text.setSpan(underlineSpan, spanStart, spanEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);

                    mMsgInput.setSelection(spanStart + replacement.length());
                }
                mSkillAutocompleteContainer.setVisibility(View.GONE);
            });

            mSkillAutocompleteList.addView(itemRow);
        }
    }

    private boolean mIsChangesetExpanded = true;

    public void refreshChangeset() {
        Context context = getContext();
        if (context != null) {
            updateChangesetBar(context);
        }
    }

    private void updateChangesetBar(Context context) {
        if (mChangesetBar == null || mChatSession == null) return;
        WorkspaceChangesetTracker tracker = mChatSession.getChangesetTracker(context);
        if (tracker == null) return;

        List<WorkspaceChangesetTracker.FileChangeRecord> changes = tracker.getChanges();
        if (changes.isEmpty()) {
            mChangesetBar.setVisibility(View.GONE);
            return;
        }

        mChangesetBar.removeAllViews();
        mChangesetBar.setOrientation(LinearLayout.VERTICAL);
        mChangesetBar.setVisibility(View.VISIBLE);

        Typeface poppinsSemiBold = ResourcesCompat.getFont(context, R.font.poppins_semibold);

        // Header Row (Chevron + Bolt + Agent Changes (N) + Keep + Undo)
        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(0, 0, 0, mIsChangesetExpanded ? dpToPx(context, 8) : 0);

        ImageView ivToggle = new ImageView(context);
        ivToggle.setImageResource(mIsChangesetExpanded ? R.drawable.ic_chevron_up : R.drawable.ic_chevron_down);
        int chevronSize = dpToPx(context, 14);
        LinearLayout.LayoutParams chevronParams = new LinearLayout.LayoutParams(chevronSize, chevronSize);
        chevronParams.setMargins(0, 0, dpToPx(context, 6), 0);
        ivToggle.setLayoutParams(chevronParams);
        headerRow.addView(ivToggle);

        ImageView ivBolt = new ImageView(context);
        ivBolt.setImageResource(R.drawable.ic_bolt);
        int boltSize = dpToPx(context, 15);
        LinearLayout.LayoutParams boltParams = new LinearLayout.LayoutParams(boltSize, boltSize);
        boltParams.setMargins(0, 0, dpToPx(context, 6), 0);
        ivBolt.setLayoutParams(boltParams);
        headerRow.addView(ivBolt);

        TextView infoText = new TextView(context);
        infoText.setText(getString(R.string.chat_agent_changes_title, changes.size()));
        infoText.setTextColor(Color.parseColor("#F2F4F8"));
        infoText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        if (poppinsSemiBold != null) {
            infoText.setTypeface(poppinsSemiBold);
        } else {
            infoText.setTypeface(null, Typeface.BOLD);
        }
        infoText.setIncludeFontPadding(false);
        LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.0f);
        infoText.setLayoutParams(infoParams);
        headerRow.addView(infoText);

        headerRow.setOnClickListener(v -> {
            mIsChangesetExpanded = !mIsChangesetExpanded;
            updateChangesetBar(context);
        });

        TextView btnKeepAll = new TextView(context);
        btnKeepAll.setText(R.string.chat_btn_keep);
        btnKeepAll.setTextColor(context.getColor(R.color.vibe_bg_canvas));
        btnKeepAll.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        if (poppinsSemiBold != null) {
            btnKeepAll.setTypeface(poppinsSemiBold);
        } else {
            btnKeepAll.setTypeface(null, Typeface.BOLD);
        }
        btnKeepAll.setIncludeFontPadding(false);
        btnKeepAll.setGravity(Gravity.CENTER);
        btnKeepAll.setPadding(dpToPx(context, 12), 0, dpToPx(context, 12), 0);
        btnKeepAll.setClickable(true);
        btnKeepAll.setFocusable(true);
        btnKeepAll.setBackgroundResource(R.drawable.bg_chat_keep_btn);

        LinearLayout.LayoutParams keepParams = new LinearLayout.LayoutParams(WRAP_CONTENT, dpToPx(context, 28));
        keepParams.setMargins(dpToPx(context, 6), 0, dpToPx(context, 6), 0);
        btnKeepAll.setLayoutParams(keepParams);
        btnKeepAll.setOnClickListener(v -> {
            tracker.clear();
            updateChangesetBar(context);
            Toast.makeText(context, "All agent changes kept.", Toast.LENGTH_SHORT).show();
        });
        headerRow.addView(btnKeepAll);

        TextView btnUndoAll = new TextView(context);
        btnUndoAll.setText(R.string.chat_btn_undo);
        btnUndoAll.setTextColor(Color.parseColor("#D8DCE6"));
        btnUndoAll.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        if (poppinsSemiBold != null) {
            btnUndoAll.setTypeface(poppinsSemiBold);
        } else {
            btnUndoAll.setTypeface(null, Typeface.BOLD);
        }
        btnUndoAll.setIncludeFontPadding(false);
        btnUndoAll.setGravity(Gravity.CENTER);
        btnUndoAll.setPadding(dpToPx(context, 12), 0, dpToPx(context, 12), 0);
        btnUndoAll.setClickable(true);
        btnUndoAll.setFocusable(true);
        btnUndoAll.setBackgroundResource(R.drawable.bg_chat_undo_btn);

        LinearLayout.LayoutParams undoParams = new LinearLayout.LayoutParams(WRAP_CONTENT, dpToPx(context, 28));
        btnUndoAll.setLayoutParams(undoParams);
        btnUndoAll.setOnClickListener(v -> {
            boolean ok = tracker.rollbackAll();
            updateChangesetBar(context);
            Toast.makeText(context, ok ? "All agent changes reverted!" : "Failed to revert some changes.", Toast.LENGTH_SHORT).show();
        });
        headerRow.addView(btnUndoAll);

        mChangesetBar.addView(headerRow);

        // Expandable List of Edited Files
        if (mIsChangesetExpanded) {
            ScrollView fileListScroll = new ScrollView(context);
            int maxListHeight = dpToPx(context, 140);
            LinearLayout.LayoutParams listScrollParams = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
            if (changes.size() > 3) listScrollParams.height = maxListHeight;
            fileListScroll.setLayoutParams(listScrollParams);

            LinearLayout fileContainer = new LinearLayout(context);
            fileContainer.setOrientation(LinearLayout.VERTICAL);

            for (WorkspaceChangesetTracker.FileChangeRecord record : changes) {
                File file = new File(record.getFilePath());
                String relativeName = mChatSession.getWorkspacePath() != null
                        ? file.getAbsolutePath().replace(mChatSession.getWorkspacePath() + "/", "")
                        : file.getName();

                LinearLayout fileRow = new LinearLayout(context);
                fileRow.setOrientation(LinearLayout.HORIZONTAL);
                fileRow.setGravity(Gravity.CENTER_VERTICAL);
                fileRow.setPadding(dpToPx(context, 10), dpToPx(context, 8), dpToPx(context, 6), dpToPx(context, 8));
                fileRow.setBackgroundResource(R.drawable.bg_vibe_code_strip);
                LinearLayout.LayoutParams fileRowParams = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
                fileRowParams.setMargins(0, dpToPx(context, 3), 0, dpToPx(context, 3));
                fileRow.setLayoutParams(fileRowParams);

                TextView tvBadge = new TextView(context);
                String badgeText = "[M]";
                int badgeColor = Color.parseColor("#F5C451");
                if (record.getChangeType() == WorkspaceChangesetTracker.ChangeType.CREATED) {
                    badgeText = "[A]";
                    badgeColor = context.getColor(R.color.vibe_accent_teal);
                } else if (record.getChangeType() == WorkspaceChangesetTracker.ChangeType.DELETED) {
                    badgeText = "[D]";
                    badgeColor = context.getColor(R.color.vibe_error_red);
                }
                tvBadge.setText(badgeText + " ");
                tvBadge.setTextColor(badgeColor);
                tvBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                tvBadge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                fileRow.addView(tvBadge);

                TextView tvFileName = new TextView(context);
                tvFileName.setText(relativeName);
                tvFileName.setTextColor(Color.parseColor("#7DA8FF"));
                tvFileName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                tvFileName.setTypeface(Typeface.MONOSPACE);
                tvFileName.setSingleLine(true);
                tvFileName.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.0f);
                tvFileName.setLayoutParams(nameParams);
                fileRow.addView(tvFileName);

                int[] stats = WorkspaceChangesetTracker.getLineStats(record);
                int additions = stats[0];
                int deletions = stats[1];

                TextView tvStats = new TextView(context);
                tvStats.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                tvStats.setTypeface(Typeface.MONOSPACE);
                tvStats.setPadding(dpToPx(context, 8), 0, dpToPx(context, 6), 0);

                SpannableStringBuilder statsBuilder = new SpannableStringBuilder();
                int addStart = statsBuilder.length();
                statsBuilder.append("+").append(String.valueOf(additions));
                statsBuilder.setSpan(new ForegroundColorSpan(context.getColor(R.color.vibe_accent_teal)), addStart, statsBuilder.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);

                statsBuilder.append(" ");

                int delStart = statsBuilder.length();
                statsBuilder.append("-").append(String.valueOf(deletions));
                statsBuilder.setSpan(new ForegroundColorSpan(context.getColor(R.color.vibe_error_red)), delStart, statsBuilder.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);

                tvStats.setText(statsBuilder);
                fileRow.addView(tvStats);

                // Clicking row opens diff view in MainActivity
                fileRow.setOnClickListener(v -> {
                    if (getActivity() instanceof com.vibestudio.app.activity.MainActivity) {
                        File f1 = record.getBackupFile();
                        File f2 = new File(record.getFilePath());
                        if (f1 != null && f2 != null) {
                            ((com.vibestudio.app.activity.MainActivity) getActivity()).openDiffInEditor(f1.getAbsolutePath(), f2.getAbsolutePath());
                        }
                    }
                });

                TextView btnSingleUndo = new TextView(context);
                btnSingleUndo.setText("↩");
                btnSingleUndo.setTextColor(Color.parseColor("#8E95A6"));
                btnSingleUndo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                btnSingleUndo.setGravity(Gravity.CENTER);
                btnSingleUndo.setClickable(true);
                btnSingleUndo.setFocusable(true);
                LinearLayout.LayoutParams singleUndoParams = new LinearLayout.LayoutParams(dpToPx(context, 28), dpToPx(context, 24));
                btnSingleUndo.setLayoutParams(singleUndoParams);
                btnSingleUndo.setOnClickListener(v -> {
                    boolean ok = tracker.rollbackSingle(record);
                    updateChangesetBar(context);
                    Toast.makeText(context, ok ? "Reverted " + relativeName : "Failed to revert " + relativeName, Toast.LENGTH_SHORT).show();
                });
                fileRow.addView(btnSingleUndo);

                fileContainer.addView(fileRow);
            }

            fileListScroll.addView(fileContainer);
            mChangesetBar.addView(fileListScroll);
        }
    }

    private int dpToPx(Context context, int dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, context.getResources().getDisplayMetrics());
    }

    
    
    private void openAttachmentInImageViewer(ChatAttachment attachment) {
        if (attachment == null || attachment.getBase64Data() == null) return;
        if (attachment.getMimeType() != null && attachment.getMimeType().startsWith("image/")) {
            ImageViewerFragment fragment = ImageViewerFragment.newInstanceWithBase64(attachment.getName(), attachment.getBase64Data());
            TabManager.getInstance().openTab(TabType.IMAGE, attachment.getName(), fragment, true);
        }
    }

    private void showAttachmentDropdown(View anchor, Context context) {
        PopupMenu popup = new PopupMenu(context, anchor);
        popup.getMenu().add(0, 1, 0, "Photo");
        popup.getMenu().add(0, 2, 1, "Camera");
        popup.getMenu().add(0, 3, 2, "File");

        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    openGalleryPicker();
                    return true;
                case 2:
                    openCameraPicker();
                    return true;
                case 3:
                    openFilePicker();
                    return true;
            }
            return false;
        });
        popup.show();
    }

    private void openGalleryPicker() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        startActivityForResult(Intent.createChooser(intent, "Select Photo"), REQUEST_CODE_PICK_IMAGE);
    }

    private void openCameraPicker() {
        Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        if (getActivity() != null && intent.resolveActivity(getActivity().getPackageManager()) != null) {
            startActivityForResult(intent, REQUEST_CODE_TAKE_PHOTO);
        } else {
            Toast.makeText(getContext(), "Camera unavailable", Toast.LENGTH_SHORT).show();
        }
    }

    private void openFilePicker() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(Intent.createChooser(intent, "Select File"), REQUEST_CODE_PICK_FILE);
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK) return;

        Context context = getContext();
        if (context == null) return;

        if (requestCode == REQUEST_CODE_PICK_IMAGE && data != null && data.getData() != null) {
            handleSelectedUri(context, data.getData(), ChatAttachment.AttachmentType.PHOTO);
        } else if (requestCode == REQUEST_CODE_TAKE_PHOTO && data != null && data.getExtras() != null) {
            final Bitmap photo = (Bitmap) data.getExtras().get("data");
            if (photo != null) {
                new Thread(() -> {
                    try {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        photo.compress(Bitmap.CompressFormat.JPEG, 90, baos);
                        byte[] bytes = resizeImageIfNeeded(baos.toByteArray(), "image/jpeg");
                        String base64Data = Base64.encodeToString(bytes, Base64.NO_WRAP);
                        ChatAttachment attachment = new ChatAttachment("camera_photo.jpg", "image/jpeg", base64Data, ChatAttachment.AttachmentType.CAMERA, photo);
                        Activity activity = getActivity();
                        if (activity != null) {
                            activity.runOnUiThread(() -> {
                                Context ctx = getContext();
                                if (ctx != null) addPendingAttachment(ctx, attachment);
                            });
                        }
                    } catch (Exception e) {
                        Activity activity = getActivity();
                        if (activity != null) {
                            activity.runOnUiThread(() -> {
                                Context ctx = getContext();
                                if (ctx != null) Toast.makeText(ctx, "Failed to process image: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                            });
                        }
                    }
                }).start();
            }
        } else if (requestCode == REQUEST_CODE_PICK_FILE && data != null && data.getData() != null) {
            handleSelectedUri(context, data.getData(), ChatAttachment.AttachmentType.FILE);
        }
    }

    private byte[] resizeImageIfNeeded(byte[] bytes, String mimeType) {
        if (mimeType == null || !mimeType.startsWith("image/") || "image/gif".equals(mimeType)) {
            return bytes;
        }
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);

            int width = options.outWidth;
            int height = options.outHeight;
            if (width <= 0 || height <= 0 || (width <= 768 && height <= 768)) return bytes;

            if (width > 2048 || height > 2048) {
                float scaleFactor = 2048.0f / Math.max(width, height);
                width = Math.round(width * scaleFactor);
                height = Math.round(height * scaleFactor);
            }

            float scaleFactor = 768.0f / Math.min(width, height);
            width = Math.round(width * scaleFactor);
            height = Math.round(height * scaleFactor);

            Bitmap original = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (original == null) return bytes;

            Bitmap scaled = Bitmap.createScaledBitmap(original, width, height, true);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            Bitmap.CompressFormat format = ("image/png".equalsIgnoreCase(mimeType)) ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG;
            scaled.compress(format, 85, baos);
            if (original != scaled) original.recycle();
            scaled.recycle();
            return baos.toByteArray();
        } catch (Exception e) {
            return bytes;
        }
    }

    private void handleSelectedUri(Context context, Uri uri, ChatAttachment.AttachmentType type) {
        final Context appCtx = context.getApplicationContext();
        new Thread(() -> {
            try {
                String mimeType = appCtx.getContentResolver().getType(uri);
                if (mimeType == null) mimeType = "application/octet-stream";

                String fileName = uri.getLastPathSegment();
                if (fileName == null) fileName = "file";
                int cut = fileName.lastIndexOf('/');
                if (cut != -1) fileName = fileName.substring(cut + 1);

                byte[] bytes;
                try (InputStream is = appCtx.getContentResolver().openInputStream(uri)) {
                    if (is == null) return;
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int bytesRead;
                    while ((bytesRead = is.read(buffer)) != -1) {
                        baos.write(buffer, 0, bytesRead);
                    }
                    bytes = baos.toByteArray();
                }

                Bitmap thumbnail = null;
                if (mimeType.startsWith("image/")) {
                    bytes = resizeImageIfNeeded(bytes, mimeType);
                    if ("image/jpg".equalsIgnoreCase(mimeType)) mimeType = "image/jpeg";
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                    int inSampleSize = 1;
                    while ((opts.outHeight / 2) / inSampleSize >= 120 && (opts.outWidth / 2) / inSampleSize >= 120) {
                        inSampleSize *= 2;
                    }
                    opts.inSampleSize = inSampleSize;
                    opts.inJustDecodeBounds = false;
                    thumbnail = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                }

                String base64Data = Base64.encodeToString(bytes, Base64.NO_WRAP);
                ChatAttachment attachment = new ChatAttachment(fileName, mimeType, base64Data, type, thumbnail);
                Activity activity = getActivity();
                if (activity != null) {
                    activity.runOnUiThread(() -> {
                        Context ctx = getContext();
                        if (ctx != null) addPendingAttachment(ctx, attachment);
                    });
                }
            } catch (Exception e) {
                Activity activity = getActivity();
                if (activity != null) {
                    activity.runOnUiThread(() -> {
                        Context ctx = getContext();
                        if (ctx != null) Toast.makeText(ctx, "Failed to load file: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    });
                }
            }
        }).start();
    }

    private void addPendingAttachment(Context context, ChatAttachment attachment) {
        mPendingAttachments.add(attachment);
        updatePendingAttachmentsUI(context);
        updateActionButtonState();
    }

    private void removePendingAttachment(Context context, ChatAttachment attachment) {
        mPendingAttachments.remove(attachment);
        updatePendingAttachmentsUI(context);
        updateActionButtonState();
    }

    private void updatePendingAttachmentsUI(Context context) {
        if (mAttachmentsPreviewContainer == null || mAttachmentsPreviewScroll == null) return;
        mAttachmentsPreviewContainer.removeAllViews();

        if (mPendingAttachments.isEmpty()) {
            mAttachmentsPreviewScroll.setVisibility(View.GONE);
            return;
        }

        mAttachmentsPreviewScroll.setVisibility(View.VISIBLE);

        for (final ChatAttachment attachment : mPendingAttachments) {
            LinearLayout chip = new LinearLayout(context);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setBackgroundResource(R.drawable.bg_chat_chip);
            chip.setPadding(dpToPx(context, 10), dpToPx(context, 6), dpToPx(context, 10), dpToPx(context, 6));
            LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
            chipParams.setMargins(0, 0, dpToPx(context, 8), 0);
            chip.setLayoutParams(chipParams);

            if (attachment.getThumbnail() != null) {
                ImageView thumbView = new ImageView(context);
                thumbView.setImageBitmap(attachment.getThumbnail());
                thumbView.setScaleType(ImageView.ScaleType.CENTER_CROP);
                int thumbSize = dpToPx(context, 22);
                LinearLayout.LayoutParams thumbParams = new LinearLayout.LayoutParams(thumbSize, thumbSize);
                thumbParams.setMargins(0, 0, dpToPx(context, 8), 0);
                thumbView.setLayoutParams(thumbParams);
                chip.addView(thumbView);
            } else {
                ImageView iconView = new ImageView(context);
                iconView.setImageResource(R.drawable.ic_tool_file);
                int iconSize = dpToPx(context, 14);
                LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(iconSize, iconSize);
                iconParams.setMargins(0, 0, dpToPx(context, 6), 0);
                iconView.setLayoutParams(iconParams);
                chip.addView(iconView);
            }

            TextView tvName = new TextView(context);
            String name = attachment.getName();
            if (name.length() > 18) {
                name = name.substring(0, 15) + "...";
            }
            tvName.setText(name);
            tvName.setTextColor(context.getColor(R.color.vibe_text_primary));
            tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            chip.addView(tvName);

            TextView btnRemove = new TextView(context);
            btnRemove.setText(" ✕");
            btnRemove.setTextColor(context.getColor(R.color.vibe_error_red));
            btnRemove.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            btnRemove.setTypeface(null, Typeface.BOLD);
            btnRemove.setPadding(dpToPx(context, 6), 0, 0, 0);
            btnRemove.setOnClickListener(v -> removePendingAttachment(context, attachment));
            chip.addView(btnRemove);

            chip.setOnClickListener(v -> openAttachmentInImageViewer(attachment));
            mAttachmentsPreviewContainer.addView(chip);
        }
    }

    private void onActionButtonClicked(Context context) {
        if (mChatSession == null) return;
        if (mSkillAutocompleteContainer != null) {
            mSkillAutocompleteContainer.setVisibility(View.GONE);
        }

        boolean isLoading = mChatSession.isLoading();
        String text = mMsgInput.getText() != null ? mMsgInput.getText().toString() : "";

        if (isLoading && text.trim().isEmpty() && mPendingAttachments.isEmpty()) {
            // User pressed STOP while prompt is empty and agent is operating
            mChatSession.stopAgentExecution();
            Toast.makeText(context, "Stopping Agent execution...", Toast.LENGTH_SHORT).show();
            updateActionButtonState();
            return;
        }

        boolean hasText = text.trim().length() > 0;
        boolean hasAttachments = !mPendingAttachments.isEmpty();

        if (hasText || hasAttachments) {
            if (!ModelConnectionManager.getInstance().isConnectedAndConfigured(context)) {
                Toast.makeText(context, ModelConnectionManager.getInstance().getConnectionStatusMessage(context), Toast.LENGTH_LONG).show();
            }
            mMsgInput.setText("");
            List<ChatAttachment> attachmentsToSend = new ArrayList<>(mPendingAttachments);
            mPendingAttachments.clear();
            updatePendingAttachmentsUI(context);
            mChatSession.sendMessage(context, text, attachmentsToSend);
            updateActionButtonState();
        }
    }

    private void updateCharCounter() {
        if (mTvCharCounter == null || mMsgInput == null) return;
        int currentLength = mMsgInput.getText() != null ? mMsgInput.getText().length() : 0;
        mTvCharCounter.setText(getString(R.string.chat_char_counter, currentLength, ChatSession.MAX_INPUT_CHARS));
        if (currentLength >= ChatSession.MAX_INPUT_CHARS) {
            mTvCharCounter.setTextColor(mTvCharCounter.getContext().getColor(R.color.vibe_error_red));
        } else if (currentLength >= (int)(ChatSession.MAX_INPUT_CHARS * 0.9)) {
            mTvCharCounter.setTextColor(Color.parseColor("#F5C451"));
        } else {
            mTvCharCounter.setTextColor(Color.parseColor("#585F70"));
        }
    }

    private void updateActionButtonState() {
        if (mBtnActionButton == null || mIvActionIcon == null) return;

        boolean isLoading = mChatSession != null && mChatSession.isLoading();
        String text = mMsgInput.getText() != null ? mMsgInput.getText().toString() : "";

        if (isLoading && text.trim().isEmpty() && mPendingAttachments.isEmpty()) {
            mBtnActionButton.setBackgroundResource(R.drawable.bg_chat_stop_btn);
            mIvActionIcon.setImageResource(R.drawable.ic_stop_square);
        } else {
            mBtnActionButton.setBackgroundResource(R.drawable.bg_chat_send_btn);
            mIvActionIcon.setImageResource(R.drawable.ic_send_up);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        updateSessionBadge();
        updateInterruptedBar();
        Context context = getContext();
        if (context != null) {
            updateChangesetBar(context);
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden) {
            updateSessionBadge();
            updateInterruptedBar();
            Context context = getContext();
            if (context != null) {
                updateChangesetBar(context);
            }
        }
    }

    @Override
    public void setUserVisibleHint(boolean isVisibleToUser) {
        super.setUserVisibleHint(isVisibleToUser);
        if (isVisibleToUser) {
            updateSessionBadge();
            updateInterruptedBar();
            Context context = getContext();
            if (context != null) {
                updateChangesetBar(context);
            }
        }
    }

    private void updateInterruptedBar() {
        if (mInterruptedBar == null) return;
        boolean show = mChatSession != null && mChatSession.wasInterrupted() && !mChatSession.isLoading();
        mInterruptedBar.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (mChatSession != null) {
            mChatSession.removeListener(this);
        }
    }

    private void renderChatHistory(Context context) {
        if (mChatContainer == null || mChatSession == null) return;
        mChatContainer.removeAllViews();

        List<ChatMessage> history = mChatSession.getMessages();
        for (ChatMessage msg : history) {
            addChatMessageUI(context, msg);
        }

        updateLoadingUI(mChatSession.isLoading());
        scrollToBottom();
    }

    private void addChatMessageUI(Context context, ChatMessage msg) {
        if (context == null || mChatContainer == null) return;

        if (ToolMessageFactory.isReasoningMessage(msg)) {
            int childCount = mChatContainer.getChildCount();
            if (childCount > 0) {
                View lastChild = mChatContainer.getChildAt(childCount - 1);
                if (lastChild instanceof com.vibestudio.app.view.ReasoningToolMessage) {
                    ((com.vibestudio.app.view.ReasoningToolMessage) lastChild).appendToolMessage(msg);
                    return;
                }
            }
            com.vibestudio.app.view.ReasoningToolMessage reasoningView = ToolMessageFactory.createReasoningMessageView(context, msg);
            mChatContainer.addView(reasoningView);
            return;
        }

        if (msg.getType() == ChatMessage.MessageType.TOOL_IMAGE) {
            mChatContainer.addView(new com.vibestudio.app.view.ToolImageMessage(context, msg, this::openAttachmentInImageViewer));
            return;
        }


        // Centralized SOLID check and view creation via ToolMessageFactory
        if (ToolMessageFactory.isToolMessage(msg)) {
            BaseToolMessageView newToolView = ToolMessageFactory.createToolMessageView(context, msg);
            if (newToolView instanceof CustomStatusToolMessage) {
                int childCount = mChatContainer.getChildCount();
                if (childCount > 0 && mChatContainer.getChildAt(childCount - 1) instanceof CustomStatusToolMessage) {
                    ((CustomStatusToolMessage) mChatContainer.getChildAt(childCount - 1)).appendToolMessage(msg);
                    return;
                }
                if (newToolView.getVisibility() != View.GONE) {
                    mChatContainer.addView(newToolView);
                }
                return;
            }

            if (msg.getType() == ChatMessage.MessageType.TOOL_RESULT) {
                int childCount = mChatContainer.getChildCount();
                if (childCount > 0 && mChatContainer.getChildAt(childCount - 1) instanceof ToolActivityGroupView) {
                    ToolActivityGroupView group = (ToolActivityGroupView) mChatContainer.getChildAt(childCount - 1);
                    BaseToolMessageView lastToolView = group.getLastToolView();
                    if (lastToolView != null && newToolView.getClass().isInstance(lastToolView)) {
                        lastToolView.appendToolMessage(msg);
                        return;
                    }
                }
                if (newToolView.getVisibility() == View.GONE) {
                    return;
                }
            }

            if (newToolView.getVisibility() == View.GONE) {
                return;
            }

            ToolActivityGroupView group;
            int childCount = mChatContainer.getChildCount();
            if (childCount > 0 && mChatContainer.getChildAt(childCount - 1) instanceof ToolActivityGroupView) {
                group = (ToolActivityGroupView) mChatContainer.getChildAt(childCount - 1);
            } else {
                group = new ToolActivityGroupView(context);
                mChatContainer.addView(group);
            }
            group.addToolView(newToolView);
            return;
        }

        boolean isErrorMsg = msg.isError() || msg.getType() == ChatMessage.MessageType.ERROR;

        if (isErrorMsg) {
            LinearLayout card = new LinearLayout(context);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setBackgroundResource(R.drawable.bg_error_card);

            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
            params.setMargins(0, dpToPx(context, 4), 0, dpToPx(context, 12));
            card.setLayoutParams(params);

            LinearLayout textContainer = new LinearLayout(context);
            textContainer.setOrientation(LinearLayout.VERTICAL);
            textContainer.setPadding(dpToPx(context, 14), dpToPx(context, 12), dpToPx(context, 10), dpToPx(context, 12));
            LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.0f);
            textContainer.setLayoutParams(textParams);

            TextView tvSender = new TextView(context);
            tvSender.setText(msg.getSender());
            tvSender.setTextColor(Color.parseColor("#CF6679"));
            tvSender.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tvSender.setTypeface(null, Typeface.BOLD);
            tvSender.setTextIsSelectable(true);

            TextView tvText = new TextView(context);
            tvText.setText(msg.getText());
            tvText.setTextColor(Color.parseColor("#FFB4AB"));
            tvText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tvText.setPadding(0, dpToPx(context, 4), 0, 0);
            tvText.setLineSpacing(dpToPx(context, 2), 1.0f);
            tvText.setTextIsSelectable(true);

            textContainer.addView(tvSender);
            textContainer.addView(tvText);
            card.addView(textContainer);

            FrameLayout refreshContainer = new FrameLayout(context);
            LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT);
            refreshContainer.setLayoutParams(refreshParams);
            refreshContainer.setPadding(dpToPx(context, 14), 0, dpToPx(context, 14), 0);
            refreshContainer.setFocusable(true);
            refreshContainer.setClickable(true);

            ImageView iconRefresh = new ImageView(context);
            iconRefresh.setImageResource(R.drawable.ic_refresh);
            iconRefresh.setAlpha(0.6f);
            int iconSizePx = dpToPx(context, 20);
            FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(iconSizePx, iconSizePx);
            iconParams.gravity = Gravity.CENTER;
            iconRefresh.setLayoutParams(iconParams);

            refreshContainer.addView(iconRefresh);

            refreshContainer.setOnClickListener(v -> {
                if (mChatSession != null && !mChatSession.isLoading()) {
                    mChatSession.retry(context);
                    renderChatHistory(context);
                }
            });

            card.addView(refreshContainer);
            mChatContainer.addView(card);
            return;
        }

        // Standard User / Assistant Message
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        Typeface poppinsSemiBold = ResourcesCompat.getFont(context, R.font.poppins_semibold);

        TextView tvSender = new TextView(context);
        TextView tvText = new TextView(context);

        if (msg.isUser()) {
            params.setMargins(0, dpToPx(context, 4), 0, dpToPx(context, 12));
            card.setBackgroundResource(R.drawable.bg_chat_user_card);
            card.setPadding(dpToPx(context, 14), dpToPx(context, 11), dpToPx(context, 14), dpToPx(context, 12));

            String sender = msg.getSender();
            tvSender.setText(sender == null || sender.isEmpty() || "user".equalsIgnoreCase(sender)
                    ? getString(R.string.chat_user_eyebrow)
                    : sender.toUpperCase(Locale.US));
            tvSender.setTextColor(Color.parseColor("#9B85E8"));
            tvSender.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            tvSender.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            tvSender.setLetterSpacing(0.10f);

            tvText.setTextColor(Color.parseColor("#ECEFF5"));
            tvText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            tvText.setPadding(0, dpToPx(context, 5), 0, 0);
            tvText.setLineSpacing(dpToPx(context, 3), 1.0f);
            tvText.setText(msg.getText());
        } else {
            params.setMargins(0, dpToPx(context, 4), 0, dpToPx(context, 14));
            card.setBackgroundColor(Color.TRANSPARENT);
            card.setPadding(dpToPx(context, 2), dpToPx(context, 2), dpToPx(context, 2), dpToPx(context, 2));

            tvSender.setText(msg.getSender());
            tvSender.setTextColor(Color.parseColor("#A88CFF"));
            tvSender.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            if (poppinsSemiBold != null) {
                tvSender.setTypeface(poppinsSemiBold);
            } else {
                tvSender.setTypeface(null, Typeface.BOLD);
            }

            tvText.setTextColor(context.getColor(R.color.vibe_text_primary));
            tvText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            tvText.setPadding(0, dpToPx(context, 4), 0, 0);
            tvText.setLineSpacing(dpToPx(context, 3), 1.0f);
            tvText.setLinkTextColor(context.getColor(R.color.vibe_accent_teal));
            getMarkwon(context).setMarkdown(tvText, msg.getText());
        }

        card.setLayoutParams(params);
        tvSender.setTextIsSelectable(true);
        tvText.setTextIsSelectable(true);

        card.addView(tvSender);
        card.addView(tvText);

        if (msg.hasAttachments()) {
            HorizontalScrollView attachmentsScroll = new HorizontalScrollView(context);
            attachmentsScroll.setPadding(0, dpToPx(context, 8), 0, 0);
            LinearLayout attachmentsLayout = new LinearLayout(context);
            attachmentsLayout.setOrientation(LinearLayout.HORIZONTAL);
            attachmentsScroll.addView(attachmentsLayout);

            for (ChatAttachment att : msg.getAttachments()) {
                LinearLayout attChip = new LinearLayout(context);
                attChip.setOrientation(LinearLayout.HORIZONTAL);
                attChip.setGravity(Gravity.CENTER_VERTICAL);
                attChip.setBackgroundResource(R.drawable.bg_chat_chip);
                attChip.setPadding(dpToPx(context, 10), dpToPx(context, 6), dpToPx(context, 10), dpToPx(context, 6));
                LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
                chipParams.setMargins(0, 0, dpToPx(context, 8), 0);
                attChip.setLayoutParams(chipParams);

                if (att.getThumbnail() != null) {
                    ImageView thumbView = new ImageView(context);
                    thumbView.setImageBitmap(att.getThumbnail());
                    thumbView.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    int thumbSize = dpToPx(context, 20);
                    LinearLayout.LayoutParams thumbParams = new LinearLayout.LayoutParams(thumbSize, thumbSize);
                    thumbParams.setMargins(0, 0, dpToPx(context, 8), 0);
                    thumbView.setLayoutParams(thumbParams);
                    attChip.addView(thumbView);
                } else {
                    ImageView iconView = new ImageView(context);
                    iconView.setImageResource(R.drawable.ic_tool_file);
                    int iconSize = dpToPx(context, 14);
                    LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(iconSize, iconSize);
                    iconParams.setMargins(0, 0, dpToPx(context, 6), 0);
                    iconView.setLayoutParams(iconParams);
                    attChip.addView(iconView);
                }

                TextView tvAttName = new TextView(context);
                String name = att.getName();
                if (name.length() > 16) {
                    name = name.substring(0, 13) + "...";
                }
                tvAttName.setText(name);
                tvAttName.setTextColor(Color.parseColor("#D8DCE6"));
                tvAttName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                attChip.addView(tvAttName);

                final ChatAttachment clickAtt = att;
                attChip.setOnClickListener(v -> openAttachmentInImageViewer(clickAtt));
                attachmentsLayout.addView(attChip);
            }
            card.addView(attachmentsScroll);
        }

        mChatContainer.addView(card);
    }

    private Markwon getMarkwon(Context context) {
        if (mMarkwon == null) {
            final Context appCtx = context.getApplicationContext();
            mMarkwon = Markwon.builder(appCtx)
                    .usePlugin(new AbstractMarkwonPlugin() {
                        @Override
                        public void configureTheme(@NonNull MarkwonTheme.Builder builder) {
                            builder.codeTextColor(appCtx.getColor(R.color.vibe_accent_teal))
                                    .codeBackgroundColor(Color.parseColor("#161925"))
                                    .codeBlockTextColor(appCtx.getColor(R.color.vibe_text_primary))
                                    .codeBlockBackgroundColor(Color.parseColor("#12141E"))
                                    .codeTypeface(Typeface.MONOSPACE)
                                    .blockQuoteColor(Color.parseColor("#8B5CF6"))
                                    .thematicBreakColor(Color.parseColor("#222735"))
                                    .linkColor(appCtx.getColor(R.color.vibe_accent_teal));
                        }
                    })
                    .usePlugin(StrikethroughPlugin.create())
                    .usePlugin(TablePlugin.create(appCtx))
                    .build();
        }
        return mMarkwon;
    }

    private void updateLoadingUI(boolean isLoading) {
        if (mProgressBar != null) {
            mProgressBar.setVisibility(isLoading ? View.VISIBLE : View.GONE);
        }
        updateInterruptedBar();
        updateActionButtonState();
    }

    private void scrollToBottom() {
        if (mChatScroll != null && mChatContainer != null) {
            mChatScroll.post(new Runnable() {
                @Override
                public void run() {
                    mChatScroll.scrollTo(0, mChatContainer.getBottom());
                }
            });
        }
    }

    @Override
    public void onMessageAdded(final ChatMessage message) {
        android.app.Activity activity = getActivity();
        if (activity != null) {
            activity.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Context context = getContext();
                    if (context != null) {
                        addChatMessageUI(context, message);
                        updateChangesetBar(context);
                        scrollToBottom();
                    }
                }
            });
        }
    }

    @Override
    public void onResponseLoading(final boolean isLoading) {
        android.app.Activity activity = getActivity();
        if (activity != null) {
            activity.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    updateLoadingUI(isLoading);
                    Context context = getContext();
                    if (context != null) updateChangesetBar(context);
                }
            });
        }
    }
}