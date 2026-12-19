package com.vibestudio.app.ui;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.vibestudio.app.R;

import java.util.Locale;

/**
 * Reusable live Linux PTY terminal log card with timestamped output, active-line highlight,
 * blinking cursor, auto-scroll, and one-tap clipboard copy.
 */
public class VibeTerminalLogView extends LinearLayout {

    private final SpannableStringBuilder mLogBuilder = new SpannableStringBuilder();
    private long mStartMs = 0L;
    private int mLastLineStart = -1;
    private int mLastLineEnd = -1;
    private boolean mLastLineIsError = false;

    private TextView mLogText;
    private ScrollView mLogScroll;
    private View mCursorView;
    private View mFooterDot;
    @Nullable
    private ObjectAnimator mCursorAnimator;

    public VibeTerminalLogView(Context context) {
        super(context);
        init(context, null);
    }

    public VibeTerminalLogView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context, attrs);
    }

    public VibeTerminalLogView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context, attrs);
    }

    private void init(Context context, @Nullable AttributeSet attrs) {
        setOrientation(VERTICAL);
        setBackgroundResource(R.drawable.bg_vibe_terminal_card);

        LayoutInflater.from(context).inflate(R.layout.view_vibe_terminal_log, this, true);
        TextView titleView = findViewById(R.id.vibe_terminal_title);
        mLogText = findViewById(R.id.install_log_text);
        mLogScroll = findViewById(R.id.install_log_scroll);
        mCursorView = findViewById(R.id.step2_cursor);
        mFooterDot = findViewById(R.id.pty_footer_dot);
        TextView footerLeftView = findViewById(R.id.vibe_terminal_footer_left);
        TextView footerRightView = findViewById(R.id.vibe_terminal_footer_right);

        View btnCopyLogs = findViewById(R.id.btn_copy_logs);
        if (btnCopyLogs != null) {
            btnCopyLogs.setOnClickListener(v -> copyLogsToClipboard());
        }

        if (attrs != null) {
            TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.VibeTerminalLogView);
            try {
                CharSequence title = a.getText(R.styleable.VibeTerminalLogView_vibeTerminalTitle);
                if (title != null && titleView != null) {
                    titleView.setText(title);
                }
                CharSequence footerLeft = a.getText(R.styleable.VibeTerminalLogView_vibeFooterLeft);
                if (footerLeft != null && footerLeftView != null) {
                    footerLeftView.setText(footerLeft);
                }
                CharSequence footerRight = a.getText(R.styleable.VibeTerminalLogView_vibeFooterRight);
                if (footerRight != null && footerRightView != null) {
                    footerRightView.setText(footerRight);
                }
            } finally {
                a.recycle();
            }
        }

        startCursorBlink();
    }

    public void reset() {
        runOnUi(() -> {
            mStartMs = SystemClock.elapsedRealtime();
            mLogBuilder.clear();
            mLastLineStart = -1;
            mLastLineEnd = -1;
            mLastLineIsError = false;
            if (mLogText != null) {
                mLogText.setText("");
            }
            if (mFooterDot != null) {
                mFooterDot.setBackgroundResource(R.drawable.dot_teal);
            }
            setRunning(true);
        });
    }

    public void appendLine(@Nullable final String text) {
        runOnUi(() -> {
            if (mLogText == null) return;
            if (mStartMs == 0L) {
                mStartMs = SystemClock.elapsedRealtime();
            }
            long elapsedSec = Math.max(0L, (SystemClock.elapsedRealtime() - mStartMs) / 1000L);
            String timestamp = String.format(Locale.US, "%02d:%02d  ", elapsedSec / 60L, elapsedSec % 60L);

            if (mLastLineStart >= 0 && mLastLineEnd <= mLogBuilder.length() && !mLastLineIsError) {
                mLogBuilder.setSpan(
                        new ForegroundColorSpan(Color.parseColor("#D2D7E2")),
                        mLastLineStart,
                        mLastLineEnd,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }

            if (mLogBuilder.length() > 0) {
                mLogBuilder.append('\n');
            }
            int tsStart = mLogBuilder.length();
            mLogBuilder.append(timestamp);
            mLogBuilder.setSpan(
                    new ForegroundColorSpan(Color.parseColor("#585F70")),
                    tsStart,
                    mLogBuilder.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

            boolean isError = text != null && text.startsWith("[error]");
            int msgStart = mLogBuilder.length();
            mLogBuilder.append(text != null ? text : "");
            int msgEnd = mLogBuilder.length();
            mLogBuilder.setSpan(
                    new ForegroundColorSpan(getContext().getColor(isError ? R.color.vibe_error_red : R.color.vibe_accent_teal)),
                    msgStart,
                    msgEnd,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            int hangIndentPx = Math.round(mLogText.getPaint().measureText(timestamp));
            mLogBuilder.setSpan(
                    new LeadingMarginSpan.Standard(0, hangIndentPx),
                    tsStart,
                    msgEnd,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

            mLastLineStart = msgStart;
            mLastLineEnd = msgEnd;
            mLastLineIsError = isError;

            mLogText.setText(mLogBuilder);
            if (mLogScroll != null) {
                mLogScroll.post(() -> mLogScroll.fullScroll(View.FOCUS_DOWN));
            }
        });
    }

    public void setRunning(boolean running) {
        runOnUi(() -> {
            if (mCursorView != null) {
                mCursorView.setVisibility(running ? View.VISIBLE : View.GONE);
            }
            if (running) {
                startCursorBlink();
            } else if (mCursorAnimator != null) {
                mCursorAnimator.cancel();
                mCursorAnimator = null;
            }
        });
    }

    public void setError(boolean isError) {
        runOnUi(() -> {
            if (mFooterDot != null) {
                mFooterDot.setBackgroundResource(isError ? R.drawable.dot_error : R.drawable.dot_teal);
            }
        });
    }

    public void copyLogsToClipboard() {
        if (mLogText == null) return;
        ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(
                    getContext().getString(R.string.onboarding_logs_clip_label),
                    mLogText.getText()));
            Toast.makeText(getContext(), R.string.onboarding_logs_copied, Toast.LENGTH_SHORT).show();
        }
    }

    private void startCursorBlink() {
        if (mCursorView == null || mCursorAnimator != null) return;
        mCursorAnimator = ObjectAnimator.ofFloat(mCursorView, "alpha", 1f, 0.15f);
        mCursorAnimator.setDuration(650);
        mCursorAnimator.setRepeatMode(ValueAnimator.REVERSE);
        mCursorAnimator.setRepeatCount(ValueAnimator.INFINITE);
        mCursorAnimator.start();
    }

    private void runOnUi(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            post(action);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (mCursorAnimator != null) {
            mCursorAnimator.cancel();
            mCursorAnimator = null;
        }
        super.onDetachedFromWindow();
    }
}
