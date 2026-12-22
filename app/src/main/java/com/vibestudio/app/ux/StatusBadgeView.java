package com.vibestudio.app.ux;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.vibestudio.app.R;

/**
 * Reusable status pill badge (rounded pill + status dot + bold monospace label) shared across
 * chat, sessions list, models, onboarding, and migration screens.
 */
public class StatusBadgeView extends LinearLayout {

    public enum Tone {
        ACCENT(R.drawable.bg_status_pill_progress, R.drawable.dot_teal, R.color.vibe_accent_teal),
        WARN(R.drawable.bg_status_pill_warn, R.drawable.dot_amber, R.color.vibe_warn_amber),
        ERROR(R.drawable.bg_status_pill_error, R.drawable.dot_error, R.color.vibe_error_red),
        NEUTRAL(R.drawable.bg_status_pill_neutral, R.drawable.dot_teal, R.color.vibe_text_muted),
        NEUTRAL_PRIMARY(R.drawable.bg_status_pill_neutral, R.drawable.dot_teal, R.color.vibe_text_primary),
        MUTED(R.drawable.bg_status_pill_neutral, R.drawable.dot_muted, R.color.vibe_text_muted);

        @DrawableRes final int pillRes;
        @DrawableRes final int dotRes;
        @ColorRes final int textColorRes;

        Tone(@DrawableRes int pillRes, @DrawableRes int dotRes, @ColorRes int textColorRes) {
            this.pillRes = pillRes;
            this.dotRes = dotRes;
            this.textColorRes = textColorRes;
        }

        static Tone fromAttr(int value) {
            Tone[] tones = values();
            return value >= 0 && value < tones.length ? tones[value] : NEUTRAL;
        }
    }

    public enum Size {
        COMPACT(8, 3, 5, 5, 9f, 0.06f, 0),
        REGULAR(9, 4, 6, 5, 9.5f, 0.08f, 0),
        LARGE(10, 6, 6, 6, 10.5f, 0.08f, 156);

        final int padHdp;
        final int padVdp;
        final int dotDp;
        final int dotMarginDp;
        final float textSp;
        final float letterSpacing;
        final int maxWidthDp;

        Size(int padHdp, int padVdp, int dotDp, int dotMarginDp, float textSp, float letterSpacing, int maxWidthDp) {
            this.padHdp = padHdp;
            this.padVdp = padVdp;
            this.dotDp = dotDp;
            this.dotMarginDp = dotMarginDp;
            this.textSp = textSp;
            this.letterSpacing = letterSpacing;
            this.maxWidthDp = maxWidthDp;
        }

        static Size fromAttr(int value) {
            Size[] sizes = values();
            return value >= 0 && value < sizes.length ? sizes[value] : REGULAR;
        }
    }

    private View mDotView;
    private TextView mLabelView;
    private Tone mTone = Tone.NEUTRAL;

    public StatusBadgeView(Context context) {
        super(context);
        init(context, null);
    }

    public StatusBadgeView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context, attrs);
    }

    public StatusBadgeView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context, attrs);
    }

    private void init(Context context, @Nullable AttributeSet attrs) {
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        LayoutInflater.from(context).inflate(R.layout.view_status_badge, this, true);
        mDotView = findViewById(R.id.status_badge_dot);
        mLabelView = findViewById(R.id.status_badge_text);

        Tone tone = Tone.NEUTRAL;
        Size size = Size.REGULAR;
        CharSequence text = null;

        if (attrs != null) {
            TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.StatusBadgeView);
            try {
                text = a.getText(R.styleable.StatusBadgeView_android_text);
                tone = Tone.fromAttr(a.getInt(R.styleable.StatusBadgeView_vibeTone, Tone.NEUTRAL.ordinal()));
                size = Size.fromAttr(a.getInt(R.styleable.StatusBadgeView_vibeBadgeSize, Size.REGULAR.ordinal()));
            } finally {
                a.recycle();
            }
        }

        applySize(size);
        setTone(tone);
        if (text != null) {
            setText(text);
        }
    }

    public void setStatus(Tone tone, @StringRes int textResId) {
        setTone(tone);
        setText(textResId);
    }

    public void setStatus(Tone tone, @Nullable CharSequence text) {
        setTone(tone);
        setText(text);
    }

    public void setTone(Tone tone) {
        mTone = tone != null ? tone : Tone.NEUTRAL;
        setBackgroundResource(mTone.pillRes);
        mDotView.setBackgroundResource(mTone.dotRes);
        mLabelView.setTextColor(getContext().getColor(mTone.textColorRes));
    }

    public Tone getTone() {
        return mTone;
    }

    public void setText(@Nullable CharSequence text) {
        mLabelView.setText(text);
    }

    public void setText(@StringRes int resId) {
        mLabelView.setText(resId);
    }

    public CharSequence getText() {
        return mLabelView.getText();
    }

    private void applySize(Size size) {
        float density = getResources().getDisplayMetrics().density;
        int padH = Math.round(size.padHdp * density);
        int padV = Math.round(size.padVdp * density);
        setPaddingRelative(padH, padV, padH, padV);

        int dotPx = Math.round(size.dotDp * density);
        LayoutParams dotParams = (LayoutParams) mDotView.getLayoutParams();
        dotParams.width = dotPx;
        dotParams.height = dotPx;
        dotParams.setMarginEnd(Math.round(size.dotMarginDp * density));
        mDotView.setLayoutParams(dotParams);

        mLabelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, size.textSp);
        mLabelView.setLetterSpacing(size.letterSpacing);
        if (size.maxWidthDp > 0) {
            mLabelView.setMaxWidth(Math.round(size.maxWidthDp * density));
        }
    }
}
