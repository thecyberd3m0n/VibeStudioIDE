package com.vibestudio.app.view;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.res.ResourcesCompat;

import com.vibestudio.app.R;
import com.vibestudio.app.chat.model.ChatMessage;

public class ReasoningToolMessage extends LinearLayout {

    private final LinearLayout mHeaderLayout;
    private final ImageView mIvExpandArrow;
    private final LinearLayout mBodyLayout;
    private final TextView mTvBodyContent;

    private boolean mIsExpanded = true;

    public ReasoningToolMessage(Context context) {
        super(context);
        setOrientation(LinearLayout.VERTICAL);
        setBackgroundResource(R.drawable.bg_chat_reasoning_card);

        LinearLayout.LayoutParams containerParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
        );
        containerParams.setMargins(0, dp(context, 4), 0, dp(context, 12));
        setLayoutParams(containerParams);

        Typeface poppinsSemiBold = ResourcesCompat.getFont(context, R.font.poppins_semibold);

        // --- HEADER LAYOUT ---
        mHeaderLayout = new LinearLayout(context);
        mHeaderLayout.setOrientation(LinearLayout.HORIZONTAL);
        mHeaderLayout.setGravity(Gravity.CENTER_VERTICAL);
        mHeaderLayout.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 8));

        ImageView ivIcon = new ImageView(context);
        ivIcon.setImageResource(R.drawable.ic_reasoning_sparkle);
        int iconSize = dp(context, 15);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(iconSize, iconSize);
        iconParams.setMargins(0, 0, dp(context, 8), 0);
        ivIcon.setLayoutParams(iconParams);

        TextView tvHeaderTitle = new TextView(context);
        tvHeaderTitle.setText(R.string.chat_reasoning_title);
        tvHeaderTitle.setTextColor(Color.parseColor("#C4A7FF"));
        tvHeaderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        if (poppinsSemiBold != null) {
            tvHeaderTitle.setTypeface(poppinsSemiBold);
        } else {
            tvHeaderTitle.setTypeface(null, Typeface.BOLD);
        }
        tvHeaderTitle.setIncludeFontPadding(false);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f);
        tvHeaderTitle.setLayoutParams(titleParams);

        mIvExpandArrow = new ImageView(context);
        mIvExpandArrow.setImageResource(R.drawable.ic_chevron_up);
        mIvExpandArrow.setColorFilter(Color.parseColor("#8E74CC"));
        int arrowSize = dp(context, 14);
        LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(arrowSize, arrowSize);
        arrowParams.setMargins(dp(context, 8), 0, 0, 0);
        mIvExpandArrow.setLayoutParams(arrowParams);

        mHeaderLayout.addView(ivIcon);
        mHeaderLayout.addView(tvHeaderTitle);
        mHeaderLayout.addView(mIvExpandArrow);

        // --- BODY LAYOUT ---
        mBodyLayout = new LinearLayout(context);
        mBodyLayout.setOrientation(LinearLayout.VERTICAL);
        mBodyLayout.setPadding(dp(context, 14), dp(context, 2), dp(context, 14), dp(context, 12));
        mBodyLayout.setVisibility(View.VISIBLE);

        mTvBodyContent = new TextView(context);
        mTvBodyContent.setTextColor(Color.parseColor("#B5AFCE"));
        mTvBodyContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mTvBodyContent.setLineSpacing(dp(context, 3), 1.0f);
        mTvBodyContent.setTextIsSelectable(true);

        mBodyLayout.addView(mTvBodyContent);

        addView(mHeaderLayout);
        addView(mBodyLayout);

        mHeaderLayout.setOnClickListener(v -> toggleExpand());
    }

    private void toggleExpand() {
        mIsExpanded = !mIsExpanded;
        mBodyLayout.setVisibility(mIsExpanded ? View.VISIBLE : View.GONE);
        mIvExpandArrow.setImageResource(mIsExpanded ? R.drawable.ic_chevron_up : R.drawable.ic_chevron_down);
    }

    public void bind(ChatMessage msg) {
        if (msg == null || msg.getText() == null || msg.getText().trim().isEmpty()) {
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        mTvBodyContent.setText(msg.getText().trim());
    }

    public void appendToolMessage(ChatMessage msg) {
        if (msg == null || msg.getText() == null || msg.getText().trim().isEmpty()) {
            return;
        }
        CharSequence currentText = mTvBodyContent.getText();
        if (currentText == null || currentText.length() == 0) {
            mTvBodyContent.setText(msg.getText().trim());
        } else {
            mTvBodyContent.append("\n\n");
            mTvBodyContent.append(msg.getText().trim());
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}
