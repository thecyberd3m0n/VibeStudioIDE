package com.vibestudio.app.view;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.termux.terminal.KeyHandler;
import com.termux.view.TerminalView;
import com.vibestudio.app.R;

public class TerminalExtraKeysView extends LinearLayout {

    public static final int STATE_OFF = 0;
    public static final int STATE_LATCHED = 1;
    public static final int STATE_LOCKED = 2;

    private static class ExtraKey {
        final String display;
        final int keyCode;
        final String text;
        final boolean isCtrl;
        final boolean isAlt;

        ExtraKey(String display, int keyCode) {
            this.display = display;
            this.keyCode = keyCode;
            this.text = null;
            this.isCtrl = false;
            this.isAlt = false;
        }

        ExtraKey(String display, String text) {
            this.display = display;
            this.keyCode = 0;
            this.text = text;
            this.isCtrl = false;
            this.isAlt = false;
        }

        ExtraKey(String display, boolean isCtrl, boolean isAlt) {
            this.display = display;
            this.keyCode = 0;
            this.text = null;
            this.isCtrl = isCtrl;
            this.isAlt = isAlt;
        }
    }

    private static final ExtraKey[] ROW_1 = new ExtraKey[] {
        new ExtraKey("ESC", KeyEvent.KEYCODE_ESCAPE),
        new ExtraKey("/", "/"),
        new ExtraKey("-", "-"),
        new ExtraKey("HOME", KeyEvent.KEYCODE_MOVE_HOME),
        new ExtraKey("↑", KeyEvent.KEYCODE_DPAD_UP),
        new ExtraKey("END", KeyEvent.KEYCODE_MOVE_END),
        new ExtraKey("PGUP", KeyEvent.KEYCODE_PAGE_UP)
    };

    private static final ExtraKey[] ROW_2 = new ExtraKey[] {
        new ExtraKey("TAB", KeyEvent.KEYCODE_TAB),
        new ExtraKey("CTRL", true, false),
        new ExtraKey("ALT", false, true),
        new ExtraKey("←", KeyEvent.KEYCODE_DPAD_LEFT),
        new ExtraKey("↓", KeyEvent.KEYCODE_DPAD_DOWN),
        new ExtraKey("→", KeyEvent.KEYCODE_DPAD_RIGHT),
        new ExtraKey("PGDN", KeyEvent.KEYCODE_PAGE_DOWN)
    };

    private TerminalView mTerminalView;

    private int mControlState = STATE_OFF;
    private int mAltState = STATE_OFF;
    private long mLastControlClickTime = 0;
    private long mLastAltClickTime = 0;

    private boolean mControlUnlatchScheduled = false;
    private boolean mAltUnlatchScheduled = false;

    private TextView mCtrlButton;
    private TextView mAltButton;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private Runnable mRepeatRunnable;

    public TerminalExtraKeysView(Context context) {
        super(context);
        init();
    }

    public TerminalExtraKeysView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public TerminalExtraKeysView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setOrientation(VERTICAL);
        setBackgroundColor(getContext().getColor(R.color.vibe_bg_surface));
        int p = dpToPx(3);
        setPadding(p, p, p, p);

        addView(buildRowLayout(ROW_1));
        addView(buildRowLayout(ROW_2));
    }

    public void setTerminalView(TerminalView terminalView) {
        this.mTerminalView = terminalView;
    }

    public boolean readControlKey() {
        if (mControlState == STATE_LATCHED) {
            if (!mControlUnlatchScheduled) {
                mControlUnlatchScheduled = true;
                post(() -> {
                    if (mControlState == STATE_LATCHED) {
                        mControlState = STATE_OFF;
                        updateButtonStyles();
                    }
                    mControlUnlatchScheduled = false;
                });
            }
            return true;
        }
        return mControlState == STATE_LOCKED;
    }

    public boolean readAltKey() {
        if (mAltState == STATE_LATCHED) {
            if (!mAltUnlatchScheduled) {
                mAltUnlatchScheduled = true;
                post(() -> {
                    if (mAltState == STATE_LATCHED) {
                        mAltState = STATE_OFF;
                        updateButtonStyles();
                    }
                    mAltUnlatchScheduled = false;
                });
            }
            return true;
        }
        return mAltState == STATE_LOCKED;
    }

    private LinearLayout buildRowLayout(ExtraKey[] keys) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setLayoutParams(new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        for (ExtraKey key : keys) {
            TextView btn = createButtonView(key);
            row.addView(btn);
        }
        return row;
    }

    private TextView createButtonView(ExtraKey key) {
        TextView btn = new TextView(getContext());
        LayoutParams lp = new LayoutParams(0, dpToPx(34), 1.0f);
        int margin = dpToPx(1.5f);
        lp.setMargins(margin, margin, margin, margin);
        btn.setLayoutParams(lp);

        btn.setGravity(Gravity.CENTER);
        btn.setText(key.display);
        btn.setTextSize(11.5f);
        btn.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        btn.setFocusable(false);
        btn.setFocusableInTouchMode(false);

        if (key.isCtrl) {
            mCtrlButton = btn;
            btn.setOnClickListener(v -> onModifierClick(true));
        } else if (key.isAlt) {
            mAltButton = btn;
            btn.setOnClickListener(v -> onModifierClick(false));
        } else {
            setupKeyTouchListener(btn, key);
        }

        applyNormalStyle(btn);
        return btn;
    }

    private void setupKeyTouchListener(TextView btn, ExtraKey key) {
        btn.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    sendExtraKey(key);

                    if (isRepeatableKey(key)) {
                        startRepeat(v, key);
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                    v.performClick();
                    stopRepeat();
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    stopRepeat();
                    return true;
            }
            return false;
        });
    }

    private boolean isRepeatableKey(ExtraKey key) {
        if (key.keyCode != 0) {
            switch (key.keyCode) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_MOVE_HOME:
                case KeyEvent.KEYCODE_MOVE_END:
                case KeyEvent.KEYCODE_PAGE_UP:
                case KeyEvent.KEYCODE_PAGE_DOWN:
                    return true;
            }
        }
        return false;
    }

    private void startRepeat(View v, ExtraKey key) {
        stopRepeat();
        mRepeatRunnable = new Runnable() {
            @Override
            public void run() {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                sendExtraKey(key);
                mHandler.postDelayed(this, 80);
            }
        };
        mHandler.postDelayed(mRepeatRunnable, 400);
    }

    private void stopRepeat() {
        if (mRepeatRunnable != null) {
            mHandler.removeCallbacks(mRepeatRunnable);
            mRepeatRunnable = null;
        }
    }

    private void onModifierClick(boolean isCtrl) {
        long now = System.currentTimeMillis();
        if (isCtrl) {
            if (mControlState == STATE_LATCHED && (now - mLastControlClickTime < 400)) {
                mControlState = STATE_LOCKED;
            } else if (mControlState != STATE_OFF) {
                mControlState = STATE_OFF;
            } else {
                mControlState = STATE_LATCHED;
            }
            mLastControlClickTime = now;
        } else {
            if (mAltState == STATE_LATCHED && (now - mLastAltClickTime < 400)) {
                mAltState = STATE_LOCKED;
            } else if (mAltState != STATE_OFF) {
                mAltState = STATE_OFF;
            } else {
                mAltState = STATE_LATCHED;
            }
            mLastAltClickTime = now;
        }
        updateButtonStyles();
    }

    private void sendExtraKey(ExtraKey key) {
        if (mTerminalView == null) return;

        boolean ctrl = readControlKey();
        boolean alt = readAltKey();

        int keyMod = 0;
        if (ctrl) keyMod |= KeyHandler.KEYMOD_CTRL;
        if (alt) keyMod |= KeyHandler.KEYMOD_ALT;

        if (key.keyCode != 0) {
            mTerminalView.handleKeyCode(key.keyCode, keyMod);
        } else if (key.text != null && !key.text.isEmpty()) {
            if (ctrl || alt) {
                int codePoint = key.text.codePointAt(0);
                mTerminalView.inputCodePoint(0, codePoint, ctrl, alt);
            } else {
                if (mTerminalView.getCurrentSession() != null) {
                    mTerminalView.getCurrentSession().write(key.text);
                }
            }
        }
        mTerminalView.requestFocus();
    }

    public void updateButtonStyles() {
        if (mCtrlButton != null) {
            applyModifierStyle(mCtrlButton, mControlState);
        }
        if (mAltButton != null) {
            applyModifierStyle(mAltButton, mAltState);
        }
    }

    private void applyNormalStyle(TextView btn) {
        btn.setBackground(createButtonDrawable(
                getContext().getColor(R.color.vibe_bg_elevated),
                getContext().getColor(R.color.vibe_border_subtle),
                dpToPx(6)));
        btn.setTextColor(getContext().getColor(R.color.vibe_text_primary));
    }

    private void applyModifierStyle(TextView btn, int state) {
        if (state == STATE_LOCKED) {
            btn.setBackground(createButtonDrawable(
                    getContext().getColor(R.color.vibe_accent_teal),
                    0,
                    dpToPx(6)));
            btn.setTextColor(getContext().getColor(R.color.vibe_bg_canvas));
        } else if (state == STATE_LATCHED) {
            btn.setBackground(createButtonDrawable(
                    getContext().getColor(R.color.vibe_accent_teal_surface),
                    getContext().getColor(R.color.vibe_accent_teal),
                    dpToPx(6)));
            btn.setTextColor(getContext().getColor(R.color.vibe_accent_teal));
        } else {
            applyNormalStyle(btn);
        }
    }

    private GradientDrawable createButtonDrawable(int bgColor, int strokeColor, float cornerRadiusPx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(bgColor);
        drawable.setCornerRadius(cornerRadiusPx);
        if (strokeColor != 0) {
            drawable.setStroke(dpToPx(1), strokeColor);
        }
        return drawable;
    }

    private int dpToPx(float dp) {
        return (int) (dp * getResources().getDisplayMetrics().density + 0.5f);
    }
}
