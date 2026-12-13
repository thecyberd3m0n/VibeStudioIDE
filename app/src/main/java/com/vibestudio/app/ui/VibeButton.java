package com.vibestudio.app.ui;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.vibestudio.app.R;

/**
 * Reusable primary CTA button for the VibeStudio UI design system.
 */
public class VibeButton extends LinearLayout {

    private ImageView mIconView;
    private TextView mLabelView;

    public VibeButton(Context context) {
        super(context);
        init(context, null);
    }

    public VibeButton(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context, attrs);
    }

    public VibeButton(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context, attrs);
    }

    private void init(Context context, @Nullable AttributeSet attrs) {
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER);
        setClickable(true);
        setFocusable(true);
        setBackgroundResource(R.drawable.bg_vibe_button_primary);

        float density = context.getResources().getDisplayMetrics().density;
        int padH = (int) (20 * density);
        if (getPaddingStart() == 0 && getPaddingEnd() == 0) {
            setPaddingRelative(padH, getPaddingTop(), padH, getPaddingBottom());
        }
        setMinimumHeight((int) (54 * density));

        LayoutInflater.from(context).inflate(R.layout.view_vibe_button, this, true);
        mIconView = findViewById(R.id.vibe_button_icon);
        mLabelView = findViewById(R.id.vibe_button_label);

        if (attrs != null) {
            TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.VibeButton);
            try {
                CharSequence text = a.getText(R.styleable.VibeButton_android_text);
                if (text != null) {
                    setText(text);
                }
                int iconResId = a.getResourceId(R.styleable.VibeButton_vibeIcon, 0);
                if (iconResId != 0) {
                    setIcon(iconResId);
                }
            } finally {
                a.recycle();
            }
        }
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

    public void setIcon(@DrawableRes int resId) {
        if (resId == 0) {
            mIconView.setImageDrawable(null);
            mIconView.setVisibility(View.GONE);
        } else {
            mIconView.setImageResource(resId);
            mIconView.setVisibility(View.VISIBLE);
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1.0f : 0.45f);
    }
}
