package com.vibestudio.app.ux;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.vibestudio.app.R;

import java.util.Objects;

/**
 * Contextual navigation & search omnibar hosted inside a fragment's topbar. Clicking or focusing
 * expands an anchored dropdown overlay directly below the topbar over the fragment's full content
 * container (leaving the topbar and app taskbar untouched), with GPU-accelerated framework
 * expand/collapse animations and modern Gaussian blur (API 31+ RenderEffect) over the underlying
 * content. Reuses {@link CardListComponent} and holds no domain logic.
 */
public class OmniBarComponent {

    public interface Listener {
        void onQueryChanged(String query);
        void onItemSelected(String itemId);
        default void onQuerySubmitted(String query) {}
        default boolean onActionClicked() { return false; }
        default void onExpandedChanged(boolean expanded) {}
    }

    private static final int MAX_DROPDOWN_HEIGHT_DP = 360;
    private static final float MAX_BLUR_RADIUS_DP = 14f;
    private static final float SHEET_SLIDE_DP = 14f;
    private static final long EXPAND_DURATION_MS = 240L;
    private static final long COLLAPSE_DURATION_MS = 170L;
    private static final int SCRIM_COLOR_BLURRED = 0x6E06080D;
    private static final int SCRIM_COLOR_FALLBACK = 0xC206080D;

    private static final Interpolator EXPAND_INTERPOLATOR =
            new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    private static final Interpolator COLLAPSE_INTERPOLATOR =
            new PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f);

    private final Context mContext;
    private final View mBarRoot;
    private final View mPillView;
    private final ImageView mIconView;
    private final EditText mInputView;
    private final ImageView mClearBtn;
    private final Button mActionBtn;
    private final ImageView mChevronBtn;

    private final FrameLayout mOverlayHost;
    private final View mDropdownOverlay;
    private final View mDropdownScrim;
    private final View mDropdownSheet;
    private final TextView mSectionView;
    private final TextView mCountView;
    private final View mListWrapper;
    private final TextView mEmptyView;
    private final CardListComponent mResultsList;
    @Nullable private final Listener mListener;

    private OmniBarUiState mState = OmniBarUiState.builder().build();
    private boolean mExpanded = false;
    private boolean mSuppressTextEvents = false;
    @Nullable private ValueAnimator mBlurAnimator;
    private float mCurrentBlurRadiusPx = 0f;

    public OmniBarComponent(@NonNull View barRoot,
                            @NonNull FrameLayout overlayHost,
                            @Nullable Listener listener) {
        mContext = barRoot.getContext();
        mBarRoot = barRoot;
        mOverlayHost = overlayHost;
        mListener = listener;

        mPillView = barRoot.findViewById(R.id.omni_bar_pill);
        mIconView = barRoot.findViewById(R.id.omni_bar_icon);
        mInputView = barRoot.findViewById(R.id.omni_bar_input);
        mClearBtn = barRoot.findViewById(R.id.omni_bar_clear);
        mActionBtn = barRoot.findViewById(R.id.omni_bar_action);
        mChevronBtn = barRoot.findViewById(R.id.omni_bar_chevron);

        LayoutInflater inflater = LayoutInflater.from(mContext);
        mDropdownOverlay = inflater.inflate(R.layout.view_omni_bar_dropdown, overlayHost, false);
        overlayHost.addView(mDropdownOverlay);

        mDropdownScrim = mDropdownOverlay.findViewById(R.id.omni_dropdown_scrim);
        mDropdownSheet = mDropdownOverlay.findViewById(R.id.omni_dropdown_sheet);
        mSectionView = mDropdownOverlay.findViewById(R.id.omni_dropdown_section);
        mCountView = mDropdownOverlay.findViewById(R.id.omni_dropdown_count);
        mListWrapper = mDropdownOverlay.findViewById(R.id.omni_dropdown_list_wrapper);
        FrameLayout listContainer = mDropdownOverlay.findViewById(R.id.omni_dropdown_list_container);
        mEmptyView = mDropdownOverlay.findViewById(R.id.omni_dropdown_empty);

        if (mDropdownScrim != null) {
            mDropdownScrim.setBackgroundColor(supportsGpuBlur()
                    ? SCRIM_COLOR_BLURRED
                    : SCRIM_COLOR_FALLBACK);
            mDropdownScrim.setOnClickListener(v -> collapse());
        }

        mResultsList = new CardListComponent(listContainer, mEmptyView, new CardListComponent.Listener() {
            @Override
            public void onItemClicked(String itemId) {
                collapse();
                if (mListener != null) {
                    mListener.onItemSelected(itemId);
                }
            }

            @Override
            public void onItemOverflowClicked(View anchor, String itemId) {
                collapse();
                if (mListener != null) {
                    mListener.onItemSelected(itemId);
                }
            }
        });

        mOverlayHost.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateDropdownMaxHeight());

        View.OnClickListener barClickListener = v -> {
            if (!mExpanded) {
                expand();
            } else if (getCurrentInputText().isEmpty()) {
                collapse();
            } else if (mInputView != null && !mInputView.hasFocus()) {
                mInputView.requestFocus();
            }
        };

        if (mPillView != null) {
            mPillView.setOnClickListener(barClickListener);
        }

        if (mChevronBtn != null) {
            mChevronBtn.setOnClickListener(v -> {
                if (mExpanded) collapse(); else expand();
            });
        }

        if (mClearBtn != null) {
            mClearBtn.setOnClickListener(v -> {
                if (mInputView != null) {
                    mInputView.setText("");
                    mInputView.requestFocus();
                }
            });
        }

        if (mActionBtn != null) {
            mActionBtn.setOnClickListener(v -> {
                if (mListener != null && mListener.onActionClicked()) {
                    return;
                }
                submitCurrentQuery();
            });
        }

        if (mInputView != null) {
            mInputView.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus && !mExpanded) expand();
            });
            mInputView.setOnClickListener(barClickListener);

            mInputView.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {}

                @Override
                public void afterTextChanged(Editable s) {
                    if (mSuppressTextEvents) return;
                    String text = s != null ? s.toString() : "";
                    updateClearButtonVisibility(text);
                    if (mExpanded && mListener != null) {
                        mListener.onQueryChanged(text);
                    }
                }
            });

            mInputView.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_GO
                        || actionId == EditorInfo.IME_ACTION_SEARCH
                        || actionId == EditorInfo.IME_ACTION_DONE
                        || actionId == EditorInfo.IME_NULL
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    submitCurrentQuery();
                    return true;
                }
                return false;
            });

            mInputView.setOnKeyListener((v, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN) {
                    submitCurrentQuery();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP && mExpanded) {
                    collapse();
                    return true;
                }
                return false;
            });
        }
    }

    public void render(OmniBarUiState state) {
        mState = state != null ? state : OmniBarUiState.builder().build();

        mBarRoot.setVisibility(mState.visible ? View.VISIBLE : View.GONE);
        if (!mState.visible) {
            collapseImmediate();
            return;
        }

        if (mIconView != null && mState.leadingIconResId != 0) {
            mIconView.setImageResource(mState.leadingIconResId);
        }

        if (mInputView != null) {
            mInputView.setHint(mState.placeholder);
            applyInputMode(mState.inputMode);

            if (!mExpanded && !mInputView.hasFocus()) {
                setInputTextSilently(mState.displayText);
                updateClearButtonVisibility("");
            }
        }

        if (mActionBtn != null) {
            if (mState.actionLabel != null && !mState.actionLabel.isEmpty()) {
                mActionBtn.setText(mState.actionLabel);
                mActionBtn.setVisibility(View.VISIBLE);
            } else {
                mActionBtn.setVisibility(View.GONE);
            }
        }

        if (mSectionView != null) {
            mSectionView.setText(mState.sectionTitle);
        }
        if (mCountView != null) {
            int count = mState.results.size();
            mCountView.setText(count > 0 ? String.valueOf(count) : "");
            mCountView.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
        }
        if (mEmptyView != null) {
            mEmptyView.setText(mState.emptyMessage.isEmpty()
                    ? mContext.getString(R.string.ux_omni_empty)
                    : mState.emptyMessage);
        }

        mResultsList.render(new CardListUiState(mState.results));
        updateDropdownMaxHeight();
    }

    public void expand() {
        if (!mState.visible || mExpanded) return;
        mExpanded = true;

        if (mPillView != null) {
            mPillView.setActivated(true);
        }

        String initialQuery;
        if (mState.editUsesDisplayText) {
            initialQuery = getCurrentInputText();
            if (initialQuery.isEmpty() && !mState.displayText.isEmpty()) {
                setInputTextSilently(mState.displayText);
                initialQuery = mState.displayText;
            }
        } else {
            setInputTextSilently("");
            initialQuery = "";
        }
        updateClearButtonVisibility(initialQuery);

        // Ensure dropdown overlay sits above any dynamic views inside the content overlay host
        mDropdownOverlay.bringToFront();
        mDropdownOverlay.setVisibility(View.VISIBLE);
        updateDropdownMaxHeight();
        animateExpand();

        if (mInputView != null) {
            if (!mInputView.hasFocus()) {
                mInputView.requestFocus();
            }
            if (mState.editUsesDisplayText && mInputView.length() > 0) {
                mInputView.post(mInputView::selectAll);
            }
        }

        if (mListener != null) {
            mListener.onExpandedChanged(true);
            mListener.onQueryChanged(initialQuery);
        }
    }

    public void collapse() {
        if (!mExpanded) return;
        mExpanded = false;

        if (mPillView != null) {
            mPillView.setActivated(false);
        }

        animateCollapse();

        if (mInputView != null) {
            if (!mState.editUsesDisplayText) {
                setInputTextSilently(mState.displayText);
            }
            updateClearButtonVisibility("");
            mBarRoot.requestFocus();
            mInputView.clearFocus();
            hideKeyboard();
        }

        if (mListener != null) {
            mListener.onExpandedChanged(false);
        }
    }

    public boolean isExpanded() {
        return mExpanded;
    }

    public String getCurrentInputText() {
        if (mInputView == null || mInputView.getText() == null) return "";
        return mInputView.getText().toString();
    }

    public void detach() {
        cancelRunningAnimations();
        applyContentBlur(0f);
        mExpanded = false;
        if (mDropdownOverlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) mDropdownOverlay.getParent()).removeView(mDropdownOverlay);
        }
    }

    private void collapseImmediate() {
        cancelRunningAnimations();
        applyContentBlur(0f);
        boolean wasExpanded = mExpanded;
        mExpanded = false;
        if (mPillView != null) {
            mPillView.setActivated(false);
        }
        if (mChevronBtn != null) {
            mChevronBtn.setRotation(0f);
        }
        mDropdownOverlay.setVisibility(View.GONE);
        if (wasExpanded && mListener != null) {
            mListener.onExpandedChanged(false);
        }
    }

    private void animateExpand() {
        cancelRunningAnimations();
        float maxBlurPx = dpToPx(MAX_BLUR_RADIUS_DP);

        if (skipAnimation()) {
            if (mDropdownScrim != null) mDropdownScrim.setAlpha(1f);
            if (mDropdownSheet != null) {
                mDropdownSheet.setAlpha(1f);
                mDropdownSheet.setTranslationY(0f);
                mDropdownSheet.setScaleY(1f);
            }
            if (mChevronBtn != null) mChevronBtn.setRotation(180f);
            applyContentBlur(maxBlurPx);
            return;
        }

        if (mDropdownScrim != null) {
            mDropdownScrim.setAlpha(0f);
            mDropdownScrim.animate()
                    .alpha(1f)
                    .setDuration(EXPAND_DURATION_MS)
                    .setInterpolator(EXPAND_INTERPOLATOR)
                    .withLayer()
                    .start();
        }

        if (mDropdownSheet != null) {
            mDropdownSheet.setPivotY(0f);
            mDropdownSheet.setAlpha(0f);
            mDropdownSheet.setTranslationY(-dpToPx(SHEET_SLIDE_DP));
            mDropdownSheet.setScaleY(0.95f);
            mDropdownSheet.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleY(1f)
                    .setDuration(EXPAND_DURATION_MS)
                    .setInterpolator(EXPAND_INTERPOLATOR)
                    .withLayer()
                    .start();
        }

        if (mChevronBtn != null) {
            mChevronBtn.animate()
                    .rotation(180f)
                    .setDuration(EXPAND_DURATION_MS)
                    .setInterpolator(EXPAND_INTERPOLATOR)
                    .start();
        }

        animateContentBlur(maxBlurPx, EXPAND_DURATION_MS, EXPAND_INTERPOLATOR);
    }

    private void animateCollapse() {
        cancelRunningAnimations();

        if (skipAnimation()) {
            if (mChevronBtn != null) mChevronBtn.setRotation(0f);
            applyContentBlur(0f);
            mDropdownOverlay.setVisibility(View.GONE);
            return;
        }

        if (mDropdownScrim != null) {
            mDropdownScrim.animate()
                    .alpha(0f)
                    .setDuration(COLLAPSE_DURATION_MS)
                    .setInterpolator(COLLAPSE_INTERPOLATOR)
                    .withLayer()
                    .start();
        }

        if (mChevronBtn != null) {
            mChevronBtn.animate()
                    .rotation(0f)
                    .setDuration(COLLAPSE_DURATION_MS)
                    .setInterpolator(COLLAPSE_INTERPOLATOR)
                    .start();
        }

        animateContentBlur(0f, COLLAPSE_DURATION_MS, COLLAPSE_INTERPOLATOR);

        if (mDropdownSheet != null) {
            mDropdownSheet.setPivotY(0f);
            mDropdownSheet.animate()
                    .alpha(0f)
                    .translationY(-dpToPx(SHEET_SLIDE_DP * 0.7f))
                    .scaleY(0.96f)
                    .setDuration(COLLAPSE_DURATION_MS)
                    .setInterpolator(COLLAPSE_INTERPOLATOR)
                    .withLayer()
                    .withEndAction(() -> {
                        if (!mExpanded) {
                            mDropdownOverlay.setVisibility(View.GONE);
                        }
                    })
                    .start();
        } else {
            mDropdownOverlay.setVisibility(View.GONE);
        }
    }

    private void animateContentBlur(float targetRadiusPx, long durationMs, Interpolator interpolator) {
        if (!supportsGpuBlur()) return;
        float start = mCurrentBlurRadiusPx;
        if (Math.abs(targetRadiusPx - start) < 0.25f) {
            applyContentBlur(targetRadiusPx);
            return;
        }
        mBlurAnimator = ValueAnimator.ofFloat(start, targetRadiusPx);
        mBlurAnimator.setDuration(durationMs);
        mBlurAnimator.setInterpolator(interpolator);
        mBlurAnimator.addUpdateListener(anim -> applyContentBlur((float) anim.getAnimatedValue()));
        mBlurAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mBlurAnimator == animation) {
                    mBlurAnimator = null;
                }
                if (targetRadiusPx <= 0.1f) {
                    applyContentBlur(0f);
                }
            }
        });
        mBlurAnimator.start();
    }

    private void applyContentBlur(float radiusPx) {
        mCurrentBlurRadiusPx = Math.max(0f, radiusPx);
        if (!supportsGpuBlur()) return;
        RenderEffect effect = mCurrentBlurRadiusPx > 0.5f
                ? RenderEffect.createBlurEffect(mCurrentBlurRadiusPx, mCurrentBlurRadiusPx, Shader.TileMode.CLAMP)
                : null;
        for (int i = 0; i < mOverlayHost.getChildCount(); i++) {
            View child = mOverlayHost.getChildAt(i);
            if (child != mDropdownOverlay) {
                child.setRenderEffect(effect);
            }
        }
    }

    private void cancelRunningAnimations() {
        if (mBlurAnimator != null) {
            mBlurAnimator.cancel();
            mBlurAnimator = null;
        }
        if (mDropdownScrim != null) {
            mDropdownScrim.animate().cancel();
        }
        if (mDropdownSheet != null) {
            mDropdownSheet.animate().cancel();
        }
        if (mChevronBtn != null) {
            mChevronBtn.animate().cancel();
        }
    }

    private boolean skipAnimation() {
        return !ValueAnimator.areAnimatorsEnabled()
                || !mOverlayHost.isAttachedToWindow()
                || !mOverlayHost.isLaidOut();
    }

    private static boolean supportsGpuBlur() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    private float dpToPx(float dp) {
        return dp * mContext.getResources().getDisplayMetrics().density;
    }

    private void submitCurrentQuery() {
        String query = getCurrentInputText().trim();
        collapse();
        if (mListener != null) {
            mListener.onQuerySubmitted(query);
        }
    }

    private void applyInputMode(OmniBarUiState.InputMode mode) {
        if (mInputView == null) return;
        int desiredInputType = mode == OmniBarUiState.InputMode.URL
                ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI)
                : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        int desiredIme = mode == OmniBarUiState.InputMode.URL
                ? EditorInfo.IME_ACTION_GO
                : EditorInfo.IME_ACTION_SEARCH;
        if (mInputView.getInputType() != desiredInputType) {
            mInputView.setInputType(desiredInputType);
        }
        if (mInputView.getImeOptions() != desiredIme) {
            mInputView.setImeOptions(desiredIme);
        }
    }

    private void setInputTextSilently(String text) {
        if (mInputView == null) return;
        String safeText = text != null ? text : "";
        String current = mInputView.getText() != null ? mInputView.getText().toString() : "";
        if (Objects.equals(safeText, current)) return;
        mSuppressTextEvents = true;
        try {
            mInputView.setText(safeText);
            mInputView.setSelection(safeText.length());
        } finally {
            mSuppressTextEvents = false;
        }
    }

    private void updateClearButtonVisibility(String text) {
        if (mClearBtn != null) {
            boolean show = mExpanded && text != null && !text.isEmpty();
            mClearBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private void updateDropdownMaxHeight() {
        if (mListWrapper == null) return;
        int maxPx = Math.round(dpToPx(MAX_DROPDOWN_HEIGHT_DP));
        int hostHeight = mOverlayHost.getHeight();
        if (hostHeight > 0) {
            int available = Math.max(Math.round(dpToPx(120f)), (int) (hostHeight * 0.68f));
            maxPx = Math.min(maxPx, available);
        }

        ViewGroup.LayoutParams lp = mListWrapper.getLayoutParams();
        if (lp == null) return;
        int targetHeight = mState.results.size() > 5 ? maxPx : ViewGroup.LayoutParams.WRAP_CONTENT;
        if (lp.height != targetHeight) {
            lp.height = targetHeight;
            mListWrapper.setLayoutParams(lp);
        }
    }

    private void hideKeyboard() {
        if (mInputView == null) return;
        InputMethodManager imm = (InputMethodManager) mContext.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(mInputView.getWindowToken(), 0);
        }
    }
}
