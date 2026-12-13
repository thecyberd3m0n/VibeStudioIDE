package com.vibestudio.app.ui;

import android.content.Context;
import android.content.res.TypedArray;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.CheckBox;
import android.widget.Checkable;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.vibestudio.app.R;

/**
 * Reusable checkbox component for the VibeStudio UI design system.
 * Currently supports the {@link Size#SMALL} variant.
 */
public class VibeCheckBox extends LinearLayout implements Checkable {

    public enum Size {
        SMALL
    }

    private CheckBox mCheckBox;
    private TextView mLabelView;
    private Size mSize = Size.SMALL;

    public VibeCheckBox(Context context) {
        super(context);
        init(context, null);
    }

    public VibeCheckBox(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context, attrs);
    }

    public VibeCheckBox(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context, attrs);
    }

    private void init(Context context, @Nullable AttributeSet attrs) {
        setOrientation(HORIZONTAL);
        setGravity(Gravity.TOP);

        LayoutInflater.from(context).inflate(R.layout.view_vibe_checkbox, this, true);
        mCheckBox = findViewById(R.id.vibe_checkbox_box);
        mLabelView = findViewById(R.id.vibe_checkbox_label);

        if (attrs != null) {
            TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.VibeCheckBox);
            try {
                int sizeOrdinal = a.getInt(R.styleable.VibeCheckBox_vibeSize, 0);
                Size[] sizes = Size.values();
                mSize = (sizeOrdinal >= 0 && sizeOrdinal < sizes.length) ? sizes[sizeOrdinal] : Size.SMALL;
                setText(a.getText(R.styleable.VibeCheckBox_android_text));
                setChecked(a.getBoolean(R.styleable.VibeCheckBox_android_checked, false));
            } finally {
                a.recycle();
            }
        }

        applySize();
    }

    private void applySize() {
        float density = getResources().getDisplayMetrics().density;
        if (mSize == Size.SMALL) {
            mCheckBox.setButtonDrawable(R.drawable.selector_vibe_checkbox_small);
            mLabelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            boolean hasLabel = mLabelView.getVisibility() == View.VISIBLE;
            int endPad = hasLabel ? (int) (12 * density) : 0;
            mCheckBox.setPaddingRelative(0, (int) (2 * density), endPad, (int) (6 * density));
        }
    }

    public void setSize(Size size) {
        mSize = size != null ? size : Size.SMALL;
        applySize();
    }

    public Size getSize() {
        return mSize;
    }

    public void setText(@Nullable CharSequence text) {
        if (TextUtils.isEmpty(text)) {
            mLabelView.setText("");
            mLabelView.setVisibility(View.GONE);
        } else {
            mLabelView.setText(text);
            mLabelView.setVisibility(View.VISIBLE);
        }
        applySize();
    }

    public void setText(@StringRes int resId) {
        setText(getContext().getText(resId));
    }

    public CharSequence getText() {
        return mLabelView.getText();
    }

    public TextView getLabelView() {
        return mLabelView;
    }

    public void setOnCheckedChangeListener(@Nullable CompoundButton.OnCheckedChangeListener listener) {
        mCheckBox.setOnCheckedChangeListener(listener);
    }

    @Override
    public void setChecked(boolean checked) {
        mCheckBox.setChecked(checked);
    }

    @Override
    public boolean isChecked() {
        return mCheckBox.isChecked();
    }

    @Override
    public void toggle() {
        mCheckBox.toggle();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        mCheckBox.setEnabled(enabled);
        mLabelView.setEnabled(enabled);
        setAlpha(enabled ? 1.0f : 0.45f);
    }
}
