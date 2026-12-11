package com.vibestudio.app.view;

import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.FrameLayout;

import com.vibestudio.app.activity.MainActivity;
import com.vibestudio.app.tab.TabItem;
import com.vibestudio.app.tab.TabManager;

import java.util.List;

public class TwoFingerSwipeLayout extends FrameLayout {

    private final int mTouchSlop;
    private boolean mIsTwoFingerSwiping = false;
    private float mInitialX0, mInitialY0, mInitialX1, mInitialY1;
    private float mCurrentX0, mCurrentX1;
    private float mTranslationX = 0f;

    private TabItem mCurrentTab;
    private TabItem mNextTab;
    private View mCurrentView;
    private View mNextView;

    private final Paint mOverlayPaint;

    public TwoFingerSwipeLayout(Context context) {
        this(context, null);
    }

    public TwoFingerSwipeLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public TwoFingerSwipeLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setWillNotDraw(false);

        mOverlayPaint = new Paint();
        mOverlayPaint.setColor(Color.argb(40, 0, 0, 0));
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int pointerCount = ev.getPointerCount();
        int action = ev.getActionMasked();

        switch (action) {
            case MotionEvent.ACTION_POINTER_DOWN:
                if (pointerCount == 2) {
                    cancelPendingAnimations();
                    mInitialX0 = ev.getX(0);
                    mInitialY0 = ev.getY(0);
                    mInitialX1 = ev.getX(1);
                    mInitialY1 = ev.getY(1);
                    mCurrentX0 = mInitialX0;
                    mCurrentX1 = mInitialX1;
                }
                break;

            case MotionEvent.ACTION_MOVE:
                if (pointerCount == 2 && !mIsTwoFingerSwiping) {
                    float dx0 = ev.getX(0) - mInitialX0;
                    float dy0 = ev.getY(0) - mInitialY0;
                    float dx1 = ev.getX(1) - mInitialX1;
                    float dy1 = ev.getY(1) - mInitialY1;

                    boolean sameDirectionX = (dx0 * dx1 > 0);
                    boolean isHorizontal = Math.abs(dx0) > Math.abs(dy0) && Math.abs(dx1) > Math.abs(dy1);
                    float avgDx = (dx0 + dx1) / 2f;

                    if (sameDirectionX && isHorizontal && Math.abs(avgDx) > mTouchSlop * 1.5f) {
                        mIsTwoFingerSwiping = true;
                        prepareSwipePreview(avgDx);
                        ViewParent parent = getParent();
                        if (parent != null) {
                            parent.requestDisallowInterceptTouchEvent(true);
                        }
                        return true;
                    }
                }
                break;

            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (mIsTwoFingerSwiping) {
                    finishSwipe();
                    return true;
                }
                break;
        }

        if (mIsTwoFingerSwiping) {
            return true;
        }

        return super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int pointerCount = ev.getPointerCount();
        int action = ev.getActionMasked();

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                if (pointerCount == 2) {
                    cancelPendingAnimations();
                    mInitialX0 = ev.getX(0);
                    mInitialY0 = ev.getY(0);
                    mInitialX1 = ev.getX(1);
                    mInitialY1 = ev.getY(1);
                    mCurrentX0 = mInitialX0;
                    mCurrentX1 = mInitialX1;
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (!mIsTwoFingerSwiping && pointerCount == 2) {
                    float dx0 = ev.getX(0) - mInitialX0;
                    float dy0 = ev.getY(0) - mInitialY0;
                    float dx1 = ev.getX(1) - mInitialX1;
                    float dy1 = ev.getY(1) - mInitialY1;

                    boolean sameDirectionX = (dx0 * dx1 > 0);
                    boolean isHorizontal = Math.abs(dx0) > Math.abs(dy0) && Math.abs(dx1) > Math.abs(dy1);
                    float avgDx = (dx0 + dx1) / 2f;

                    if (sameDirectionX && isHorizontal && Math.abs(avgDx) > mTouchSlop * 1.5f) {
                        mIsTwoFingerSwiping = true;
                        prepareSwipePreview(avgDx);
                        ViewParent parent = getParent();
                        if (parent != null) {
                            parent.requestDisallowInterceptTouchEvent(true);
                        }
                    }
                }

                if (mIsTwoFingerSwiping) {
                    if (pointerCount >= 2) {
                        mCurrentX0 = ev.getX(0);
                        mCurrentX1 = ev.getX(1);
                    }
                    float avgInitialX = (mInitialX0 + mInitialX1) / 2f;
                    float avgCurrentX = (mCurrentX0 + mCurrentX1) / 2f;
                    float deltaX = avgCurrentX - avgInitialX;

                    updateSwipeTranslation(deltaX);
                    return true;
                }
                break;

            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (mIsTwoFingerSwiping) {
                    finishSwipe();
                    return true;
                }
                break;
        }

        return super.onTouchEvent(ev);
    }

    private MainActivity getMainActivity() {
        Context context = getContext();
        while (context instanceof ContextWrapper) {
            if (context instanceof MainActivity) {
                return (MainActivity) context;
            }
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    private View getCurrentView() {
        if (mCurrentTab != null) {
            return (mCurrentTab.getFragment() != null) ? mCurrentTab.getFragment().getView() : null;
        }
        MainActivity activity = getMainActivity();
        return (activity != null) ? activity.getLauncherView() : null;
    }

    private void cancelPendingAnimations() {
        if (mCurrentView != null) {
            mCurrentView.animate().cancel();
            mCurrentView.setTranslationX(0f);
        }
        if (mNextView != null) {
            mNextView.animate().cancel();
            mNextView.setTranslationX(0f);
            mNextView.setVisibility(View.GONE);
        }
        mCurrentView = null;
        mNextView = null;
    }

    private void prepareSwipePreview(float dx) {
        cancelPendingAnimations();

        MainActivity activity = getMainActivity();
        if (activity != null) {
            activity.hideSoftKeyboard();
        }

        TabManager tm = TabManager.getInstance();
        mCurrentTab = tm.getActiveTab();
        mCurrentView = getCurrentView();

        List<TabItem> tabs = tm.getTabs();
        int currentIndex = (mCurrentTab != null) ? tabs.indexOf(mCurrentTab) : -1;
        int targetIndex = (dx > 0) ? currentIndex - 1 : currentIndex + 1;

        if (targetIndex >= 0 && targetIndex < tabs.size()) {
            mNextTab = tabs.get(targetIndex);
            mNextView = (mNextTab.getFragment() != null) ? mNextTab.getFragment().getView() : null;
        } else {
            mNextTab = null;
            mNextView = (targetIndex == -1 && activity != null) ? activity.getLauncherView() : null;
        }

        if (mNextView != null) {
            mNextView.setVisibility(View.VISIBLE);
            mNextView.bringToFront();
        }
        if (mCurrentView != null) {
            mCurrentView.bringToFront();
        }
    }

    private void updateSwipeTranslation(float deltaX) {
        TabManager tm = TabManager.getInstance();
        List<TabItem> tabs = tm.getTabs();

        int currentIndex = (mCurrentTab != null) ? tabs.indexOf(mCurrentTab) : -1;
        int targetIndex = (deltaX > 0) ? currentIndex - 1 : currentIndex + 1;

        if (targetIndex < -1 || targetIndex >= tabs.size()) {
            deltaX *= 0.3f;
        }

        mTranslationX = deltaX;

        if (mCurrentView != null) {
            mCurrentView.setTranslationX(mTranslationX);
        }

        if (mNextView != null) {
            float width = getWidth() > 0 ? getWidth() : 1000f;
            float startPos = (deltaX > 0) ? -width : width;
            mNextView.setTranslationX(startPos + mTranslationX);
            mNextView.setVisibility(View.VISIBLE);
        }

        invalidate();
    }

    private void finishSwipe() {
        if (!mIsTwoFingerSwiping) {
            return;
        }
        mIsTwoFingerSwiping = false;

        MainActivity activity = getMainActivity();
        if (activity != null) {
            activity.hideSoftKeyboard();
        }

        float width = getWidth() > 0 ? getWidth() : 1000f;

        TabManager tm = TabManager.getInstance();
        List<TabItem> tabs = tm.getTabs();
        int currentIndex = (mCurrentTab != null) ? tabs.indexOf(mCurrentTab) : -1;

        boolean isSwipeThresholdMet = Math.abs(mTranslationX) > width * 0.25f;
        int targetIndex = (mTranslationX > 0) ? currentIndex - 1 : currentIndex + 1;

        View currentView = mCurrentView;
        View nextView = mNextView;

        if (isSwipeThresholdMet && targetIndex >= -1 && targetIndex < tabs.size()) {
            TabItem targetTab = (targetIndex >= 0) ? tabs.get(targetIndex) : null;
            float targetTransX = (mTranslationX > 0) ? width : -width;

            Runnable onAnimationEnd = () -> {
                if (currentView != null) {
                    currentView.setVisibility(View.GONE);
                    currentView.setTranslationX(0f);
                }
                if (targetTab != null) {
                    tm.selectTab(targetTab);
                } else if (activity != null) {
                    activity.showLauncherOverlay();
                } else {
                    tm.clearActiveSelection();
                }
            };

            if (currentView != null) {
                currentView.animate().translationX(targetTransX).setDuration(200).withEndAction(onAnimationEnd).start();
            } else {
                onAnimationEnd.run();
            }

            if (nextView != null) {
                nextView.animate().translationX(0f).setDuration(200).start();
            }
        } else {
            if (currentView != null) {
                currentView.animate().translationX(0f).setDuration(200).start();
            }

            if (nextView != null) {
                float startPos = (mTranslationX > 0) ? -width : width;
                nextView.animate().translationX(startPos).setDuration(200).withEndAction(() -> {
                    nextView.setVisibility(View.GONE);
                    nextView.setTranslationX(0f);
                }).start();
            }
        }

        mTranslationX = 0f;
        mCurrentTab = null;
        mNextTab = null;
        mCurrentView = null;
        mNextView = null;
    }
}
