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

import androidx.annotation.DrawableRes;
import androidx.core.content.res.ResourcesCompat;
import androidx.fragment.app.FragmentActivity;

import com.vibestudio.app.R;
import com.vibestudio.app.activity.MainActivity;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.tab.TabItem;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.tab.TabType;
import com.vibestudio.app.util.FontUtils;

public abstract class BaseToolMessageView extends LinearLayout {

    private final LinearLayout mHeaderLayout;
    private final ImageView mIvIcon;
    private final TextView mTvHeaderTitle;
    private final ImageView mIvExpandArrow;

    private final LinearLayout mBodyLayout;
    protected final TextView mTvBodyContent;

    private boolean mIsExpanded = true;
    private boolean mIsErrorState = false;

    public BaseToolMessageView(Context context) {
        super(context);
        setOrientation(LinearLayout.VERTICAL);

        LinearLayout.LayoutParams containerParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
        );
        setLayoutParams(containerParams);

        Typeface monoTypeface = FontUtils.getMonospaceTypeface(context);
        Typeface poppinsSemiBold = ResourcesCompat.getFont(context, R.font.poppins_semibold);

        // --- HEADER LAYOUT ---
        mHeaderLayout = new LinearLayout(context);
        mHeaderLayout.setOrientation(LinearLayout.HORIZONTAL);
        mHeaderLayout.setGravity(Gravity.CENTER_VERTICAL);
        mHeaderLayout.setPadding(dp(context, 12), dp(context, 9), dp(context, 12), dp(context, 6));
        mHeaderLayout.setBackgroundColor(Color.TRANSPARENT);

        mIvIcon = new ImageView(context);
        mIvIcon.setImageResource(getToolIconRes());
        int iconSize = dp(context, 14);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(iconSize, iconSize);
        iconParams.setMargins(0, 0, dp(context, 8), 0);
        mIvIcon.setLayoutParams(iconParams);

        mTvHeaderTitle = new TextView(context);
        mTvHeaderTitle.setText(getHeaderTitle());
        mTvHeaderTitle.setTextColor(context.getColor(R.color.vibe_text_primary));
        mTvHeaderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        if (poppinsSemiBold != null) {
            mTvHeaderTitle.setTypeface(poppinsSemiBold);
        } else {
            mTvHeaderTitle.setTypeface(null, Typeface.BOLD);
        }
        mTvHeaderTitle.setIncludeFontPadding(false);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f);
        mTvHeaderTitle.setLayoutParams(titleParams);

        mIvExpandArrow = new ImageView(context);
        mIvExpandArrow.setImageResource(R.drawable.ic_chevron_up);
        int arrowSize = dp(context, 13);
        LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(arrowSize, arrowSize);
        arrowParams.setMargins(dp(context, 8), 0, 0, 0);
        mIvExpandArrow.setLayoutParams(arrowParams);

        mHeaderLayout.addView(mIvIcon);
        mHeaderLayout.addView(mTvHeaderTitle);
        mHeaderLayout.addView(mIvExpandArrow);

        // --- BODY LAYOUT ---
        mBodyLayout = new LinearLayout(context);
        mBodyLayout.setOrientation(LinearLayout.VERTICAL);
        mBodyLayout.setPadding(dp(context, 12), dp(context, 2), dp(context, 12), dp(context, 10));
        mBodyLayout.setBackgroundColor(Color.TRANSPARENT);
        mBodyLayout.setVisibility(View.VISIBLE);

        mTvBodyContent = new TextView(context);
        mTvBodyContent.setTextColor(Color.parseColor("#8E95A6"));
        mTvBodyContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mTvBodyContent.setTypeface(monoTypeface);
        mTvBodyContent.setLineSpacing(dp(context, 2), 1.0f);
        mTvBodyContent.setTextIsSelectable(false);

        mBodyLayout.addView(mTvBodyContent);

        addView(mHeaderLayout);
        addView(mBodyLayout);

        // Toggle Expand/Collapse on Header click
        mHeaderLayout.setOnClickListener(v -> toggleExpand());

        // Navigation to target tool view on Body click or Body text click
        View.OnClickListener clickToNavigate = v -> navigateToTool();
        mBodyLayout.setOnClickListener(clickToNavigate);
        mTvBodyContent.setOnClickListener(clickToNavigate);
    }

    protected abstract String getToolIcon();
    protected abstract String getHeaderTitle();
    protected abstract int getTargetNavigationIndex();

    @DrawableRes
    protected int getToolIconRes() {
        return R.drawable.ic_tool_terminal;
    }

    protected TabType getTargetTabType() {
        return null;
    }

    private void toggleExpand() {
        mIsExpanded = !mIsExpanded;
        mBodyLayout.setVisibility(mIsExpanded ? View.VISIBLE : View.GONE);
        mIvExpandArrow.setImageResource(mIsExpanded ? R.drawable.ic_chevron_up : R.drawable.ic_chevron_down);
    }

    private void navigateToTool() {
        TabType tabType = getTargetTabType();
        if (tabType != null) {
            TabManager tabManager = TabManager.getInstance();
            TabItem targetTab = tabManager.findTabByType(tabType);
            if (targetTab != null) {
                tabManager.selectTab(targetTab);
                return;
            }
        }

        int navIndex = getTargetNavigationIndex();
        Context ctx = getContext();
        if (ctx instanceof MainActivity) {
            ((MainActivity) ctx).selectNavigationItem(navIndex);
        } else if (ctx instanceof FragmentActivity) {
            FragmentActivity act = (FragmentActivity) ctx;
            if (act instanceof MainActivity) {
                ((MainActivity) act).selectNavigationItem(navIndex);
            }
        }
    }

    public void setErrorState(boolean isError) {
        mIsErrorState = isError;
        if (isError) {
            int errColor = getContext().getColor(R.color.vibe_error_red);
            setBackgroundColor(Color.parseColor("#241117"));
            mTvHeaderTitle.setTextColor(errColor);
            mIvIcon.setColorFilter(errColor);
            mIvExpandArrow.setColorFilter(errColor);
            mTvBodyContent.setTextColor(Color.parseColor("#FCA5A5"));
        } else {
            setBackgroundColor(Color.TRANSPARENT);
            mTvHeaderTitle.setTextColor(getContext().getColor(R.color.vibe_text_primary));
            mIvIcon.clearColorFilter();
            mIvExpandArrow.clearColorFilter();
            mTvBodyContent.setTextColor(Color.parseColor("#8E95A6"));
        }
    }

    public boolean isErrorState() {
        return mIsErrorState;
    }

    protected boolean isErrorContent(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase();
        if (lower.contains("\"status\":\"error\"") || lower.contains("\"status\": \"error\"")) return true;
        if (lower.contains("tool execution threw exception")) return true;
        if (lower.contains("\"error\":") || lower.contains("\"exception\":")) return true;
        if (lower.startsWith("error:") || lower.startsWith("exception:")) return true;
        return false;
    }

    protected CharSequence formatToolContent(ChatMessage msg) {
        if (msg == null) return "";
        String text = msg.getText();
        if (text != null && text.contains("[MCP Tool Execution Output")) {
            return null;
        }
        return text != null ? text : "";
    }

    public void bind(ChatMessage msg) {
        CharSequence formatted = formatToolContent(msg);
        if (formatted == null) {
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        mTvBodyContent.setText(formatted);
        if (msg != null && (msg.isError() || isErrorContent(msg.getText()))) {
            setErrorState(true);
        }
    }

    public void appendToolMessage(ChatMessage msg) {
        CharSequence newText = formatToolContent(msg);
        if (newText == null) {
            return;
        }
        CharSequence currentText = mTvBodyContent.getText();
        if (currentText == null || currentText.length() == 0) {
            mTvBodyContent.setText(newText);
        } else {
            if (currentText instanceof android.text.SpannableStringBuilder) {
                android.text.SpannableStringBuilder builder = (android.text.SpannableStringBuilder) currentText;
                builder.append("\n\n").append(newText);
                mTvBodyContent.setText(builder);
            } else {
                android.text.SpannableStringBuilder builder = new android.text.SpannableStringBuilder(currentText);
                builder.append("\n\n").append(newText);
                mTvBodyContent.setText(builder);
            }
        }

        if (msg != null && (msg.isError() || isErrorContent(msg.getText()))) {
            setErrorState(true);
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}
