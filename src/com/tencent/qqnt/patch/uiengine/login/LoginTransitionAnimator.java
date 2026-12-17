package com.tencent.qqnt.patch.uiengine.login;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.widget.GlassTiltCardLayout;
import com.tencent.qqnt.patch.uiengine.widget.LoginBottomBarView;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.util.ArrayList;
import java.util.List;

/**
 * 登录页跨页平滑过渡动画器：
 * - 负责卡片高度插值、内部控件原始透明度保留与淡入、以及顶部/底部变动按钮过渡
 * - 在首帧 PreDraw 前同步完成高度预设且始终返回 true，避免阻塞首次绘制
 */
final class LoginTransitionAnimator {

    private static final long TRANSITION_HEIGHT_DURATION_MS = 260L;
    private static final long TRANSITION_FADE_ONLY_MS = 200L;

    interface HostCallback {
        boolean isHostAttached();
        void onRefreshGlass();
    }

    private boolean mRunning = false;
    private ValueAnimator mAnim;
    private ViewTreeObserver.OnPreDrawListener mPreDrawListener;
    private ViewTreeObserver mPreDrawVto;
    private float[] mCardOrigAlphas;

    private View mShellRoot;
    private GlassTiltCardLayout mCardContainer;
    private View mHeaderView;
    private LoginTopBarBuilder mTopBarBuilder;
    private LoginBottomBarView mBottomBar;
    private View mCustomBottomView;
    private HostCallback mCallback;

    boolean isRunning() {
        return mRunning;
    }

    void play(
            LoginTransitionManager.Snapshot snap,
            int targetCardH,
            View shellRoot,
            GlassTiltCardLayout cardContainer,
            View headerView,
            LoginTopBarBuilder topBarBuilder,
            LoginBottomBarView bottomBar,
            View customBottomView,
            HostCallback callback
    ) {
        if (shellRoot == null || cardContainer == null || snap == null || callback == null) return;
        cancel();

        mShellRoot = shellRoot;
        mCardContainer = cardContainer;
        mHeaderView = headerView;
        mTopBarBuilder = topBarBuilder;
        mBottomBar = bottomBar;
        mCustomBottomView = customBottomView;
        mCallback = callback;

        final boolean animateHeight = (snap.cardHeightPx > 0 && targetCardH > 0
                && Math.abs(snap.cardHeightPx - targetCardH) >= 2);
        final long duration = animateHeight ? TRANSITION_HEIGHT_DURATION_MS : TRANSITION_FADE_ONLY_MS;

        snapshotAndZeroCardChildrenAlpha();
        if (mHeaderView != null) {
            mHeaderView.setAlpha(0f);
        }
        if (animateHeight) {
            mRunning = true;
            mCardContainer.setClipChildren(true);
            mCardContainer.setClipToPadding(true);
            mCardContainer.setAnimatedHeight(snap.cardHeightPx);
        }

        final ViewTreeObserver vto = mShellRoot.getViewTreeObserver();
        mPreDrawVto = vto;
        mPreDrawListener = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                removePreDrawListener();
                if (mCallback == null || !mCallback.isHostAttached() || mCardContainer == null || mShellRoot == null) {
                    return true;
                }

                if (mTopBarBuilder != null) {
                    mTopBarBuilder.applyTransitionFrom(snap.hasBackBtn, snap.topRightLabel, duration);
                }
                if (mBottomBar != null && mBottomBar.getVisibility() == View.VISIBLE) {
                    mBottomBar.animateTransitionFrom(snap.bottomSlots, duration);
                } else if (mCustomBottomView != null && mCustomBottomView.getVisibility() == View.VISIBLE) {
                    animateCustomBottomTransition(mCustomBottomView, snap.customBottomLabels, duration);
                }

                startValueAnimator(
                        animateHeight ? snap.cardHeightPx : targetCardH,
                        targetCardH,
                        animateHeight,
                        duration
                );
                return true;
            }
        };
        vto.addOnPreDrawListener(mPreDrawListener);
    }

    void cancel() {
        removePreDrawListener();
        if (mAnim != null) {
            ValueAnimator a = mAnim;
            mAnim = null;
            a.cancel();
        }
        finishVisualState();
        if (mTopBarBuilder != null) {
            mTopBarBuilder.cancelTransitionAnim();
        }
        if (mBottomBar != null) {
            mBottomBar.cancelTransitionAnim();
        }
        cancelCustomBottomTransition(mCustomBottomView);
        mShellRoot = null;
        mCardContainer = null;
        mHeaderView = null;
        mTopBarBuilder = null;
        mBottomBar = null;
        mCustomBottomView = null;
        mCallback = null;
    }

    private void startValueAnimator(final int startCardH, final int targetCardH, final boolean animateHeight, long durationMs) {
        mRunning = true;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(durationMs);
        anim.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        anim.addUpdateListener(a -> {
            if (mCallback == null || !mCallback.isHostAttached() || mCardContainer == null) return;
            float t = (Float) a.getAnimatedValue();
            if (animateHeight) {
                int curH = Math.round(startCardH + (targetCardH - startCardH) * t);
                mCardContainer.setAnimatedHeight(curH);
            }
            float contentAlpha = animateHeight
                    ? Math.max(0f, Math.min(1f, (t - 0.14f) / 0.78f))
                    : t;
            applyCardChildrenAlpha(contentAlpha);
            if (mHeaderView != null) {
                mHeaderView.setAlpha(contentAlpha);
            }
            mCallback.onRefreshGlass();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mAnim == animation) {
                    mAnim = null;
                    finishVisualState();
                }
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (mAnim == animation) {
                    mAnim = null;
                    finishVisualState();
                }
            }
        });
        mAnim = anim;
        anim.start();
    }

    private void finishVisualState() {
        mRunning = false;
        if (mCardContainer != null) {
            mCardContainer.setAnimatedHeight(-1);
            UiDsl.disableClipping(mCardContainer);
            applyCardChildrenAlpha(1f);
        }
        mCardOrigAlphas = null;
        if (mHeaderView != null) {
            mHeaderView.setAlpha(1f);
        }
        if (mCallback != null) {
            mCallback.onRefreshGlass();
        }
    }

    private void removePreDrawListener() {
        if (mPreDrawListener != null) {
            try {
                if (mPreDrawVto != null && mPreDrawVto.isAlive()) {
                    mPreDrawVto.removeOnPreDrawListener(mPreDrawListener);
                } else if (mShellRoot != null) {
                    mShellRoot.getViewTreeObserver().removeOnPreDrawListener(mPreDrawListener);
                }
            } catch (Throwable ignored) {}
            mPreDrawListener = null;
            mPreDrawVto = null;
        }
    }

    private void snapshotAndZeroCardChildrenAlpha() {
        if (mCardContainer == null) return;
        int count = mCardContainer.getChildCount();
        mCardOrigAlphas = new float[count];
        for (int i = 0; i < count; i++) {
            View c = mCardContainer.getChildAt(i);
            if (c != null) {
                mCardOrigAlphas[i] = c.getAlpha();
                c.setAlpha(0f);
            }
        }
    }

    private void applyCardChildrenAlpha(float factor) {
        if (mCardContainer == null) return;
        int count = mCardContainer.getChildCount();
        for (int i = 0; i < count; i++) {
            View c = mCardContainer.getChildAt(i);
            if (c == null) continue;
            float base = (mCardOrigAlphas != null && i < mCardOrigAlphas.length) ? mCardOrigAlphas[i] : 1f;
            c.setAlpha(base * factor);
        }
    }

    private static void animateCustomBottomTransition(View container, List<String> prevLabels, long durationMs) {
        if (!(container instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) container;
        PathInterpolator interp = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            List<String> curLabels = new ArrayList<>();
            collectVisibleLabels(child, curLabels);
            boolean matched = false;
            if (prevLabels != null && !curLabels.isEmpty()) {
                for (String lbl : curLabels) {
                    if (prevLabels.contains(lbl)) {
                        matched = true;
                        break;
                    }
                }
            }
            if (!matched) {
                child.setAlpha(0f);
                child.animate()
                        .alpha(1f)
                        .setDuration(durationMs)
                        .setInterpolator(interp)
                        .start();
            } else {
                child.setAlpha(1f);
            }
        }
    }

    private static void cancelCustomBottomTransition(View container) {
        if (container instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) container;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View child = vg.getChildAt(i);
                if (child != null) {
                    child.animate().cancel();
                    child.setAlpha(1f);
                }
            }
        }
    }

    static void collectVisibleLabels(View v, List<String> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            String s = cs != null ? cs.toString().trim() : "";
            if (!s.isEmpty() && !out.contains(s)) {
                out.add(s);
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectVisibleLabels(vg.getChildAt(i), out);
            }
        }
    }
}