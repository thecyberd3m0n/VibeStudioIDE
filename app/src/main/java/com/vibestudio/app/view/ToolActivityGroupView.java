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

import com.vibestudio.app.R;

import java.util.Locale;

/**
 * Groups consecutive tool execution messages inside a single sleek "TOOL ACTIVITY" panel.
 */
public class ToolActivityGroupView extends LinearLayout {

    private final TextView mTvCount;
    private final LinearLayout mItemsContainer;
    private int mToolCount = 0;

    public ToolActivityGroupView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundResource(R.drawable.bg_chat_tool_group);

        LinearLayout.LayoutParams rootParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rootParams.setMargins(0, dp(context, 4), 0, dp(context, 12));
        setLayoutParams(rootParams);

        // Header bar: [>_] TOOL ACTIVITY          04
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(context, 12), dp(context, 9), dp(context, 12), dp(context, 9));

        ImageView headerIcon = new ImageView(context);
        headerIcon.setImageResource(R.drawable.ic_launcher_terminal);
        int iconSize = dp(context, 14);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(iconSize, iconSize);
        iconParams.setMargins(0, 0, dp(context, 8), 0);
        headerIcon.setLayoutParams(iconParams);
        header.addView(headerIcon);

        TextView tvTitle = new TextView(context);
        tvTitle.setText(R.string.chat_tool_activity_title);
        tvTitle.setTextColor(context.getColor(R.color.vibe_accent_teal));
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tvTitle.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvTitle.setLetterSpacing(0.10f);
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        header.addView(tvTitle);

        mTvCount = new TextView(context);
        mTvCount.setText(String.format(Locale.US, "%02d", 0));
        mTvCount.setTextColor(Color.parseColor("#6E7485"));
        mTvCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mTvCount.setTypeface(Typeface.MONOSPACE);
        header.addView(mTvCount);

        addView(header);

        View divider = new View(context);
        divider.setLayoutParams(new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(context, 1)));
        divider.setBackgroundColor(Color.parseColor("#1C202E"));
        addView(divider);

        mItemsContainer = new LinearLayout(context);
        mItemsContainer.setOrientation(VERTICAL);
        addView(mItemsContainer);
    }

    public void addToolView(BaseToolMessageView toolView) {
        if (toolView == null || toolView.getVisibility() == GONE) {
            return;
        }
        Context context = getContext();
        if (mToolCount > 0) {
            View rowDivider = new View(context);
            LinearLayout.LayoutParams divParams = new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, dp(context, 1));
            divParams.setMargins(dp(context, 12), 0, dp(context, 12), 0);
            rowDivider.setLayoutParams(divParams);
            rowDivider.setBackgroundColor(Color.parseColor("#191D28"));
            mItemsContainer.addView(rowDivider);
        }

        // Remove standalone outer margins so rows sit flush inside the group card
        LinearLayout.LayoutParams childParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        toolView.setLayoutParams(childParams);
        mItemsContainer.addView(toolView);

        mToolCount++;
        mTvCount.setText(String.format(Locale.US, "%02d", mToolCount));
    }

    public BaseToolMessageView getLastToolView() {
        for (int i = mItemsContainer.getChildCount() - 1; i >= 0; i--) {
            View child = mItemsContainer.getChildAt(i);
            if (child instanceof BaseToolMessageView) {
                return (BaseToolMessageView) child;
            }
        }
        return null;
    }

    public int getToolCount() {
        return mToolCount;
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}
