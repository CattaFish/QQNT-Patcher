package com.tencent.qqnt.patch.uiengine.widget;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.Keyframe;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * 居中正圆等比 Q 弹动效：
 * 无论轻点多快，必定先完整压到底，再明显放大过冲回弹（绝不中途截断、不变扁、不偏移）。
 */
public final class PressMotion {

    public static final float SCALE_MAIN_BTN = 0.72f;
    public static final float SCALE_BOTTOM_BTN = 0.76f;
    public static final float SCALE_PILL = 0.84f;

    public static final float OVERSHOOT_SCALE_MAIN = 1.17f;
    public static final float OVERSHOOT_SCALE_OTHER = 1.13f;

    public static final long DOWN_DURATION_MS = 68L;
    public static final long UP_DURATION_MS = 320L;

    private static final int TAG_STATE = 0x5A5A1001;

    private static final class MotionState {
        Animator currentAnim;
        boolean pressing;
        boolean pendingRelease;
        float targetDownScale;
        float overshootScale;
    }

    private PressMotion() {}

    public static void pressDown(View target, float downScale) {
        if (target == null) return;
        MotionState st = getState(target);
        st.pressing = true;
        st.pendingRelease = false;
        st.targetDownScale = downScale;
        st.overshootScale = (downScale <= SCALE_MAIN_BTN + 0.01f)
                ? OVERSHOOT_SCALE_MAIN : OVERSHOOT_SCALE_OTHER;

        cancelAnim(st);

        float cur = target.getScaleX();
        ObjectAnimator anim = ObjectAnimator.ofPropertyValuesHolder(
                target,
                PropertyValuesHolder.ofFloat(View.SCALE_X, cur, downScale),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, cur, downScale)
        );
        anim.setDuration(DOWN_DURATION_MS);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        anim.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled = false;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (st.currentAnim == animation) {
                    st.currentAnim = null;
                }
                // 快速轻点松手后，确保压到底立刻衔接明显放大回弹
                if (!cancelled && st.pendingRelease && !st.pressing) {
                    st.pendingRelease = false;
                    playBounceBack(target, st);
                }
            }
        });
        st.currentAnim = anim;
        anim.start();
    }

    public static void releaseUp(View target) {
        if (target == null) return;
        MotionState st = getState(target);
        st.pressing = false;

        // 如果压到底动画还在跑，不打断，等它落到底部自动衔接回弹
        if (st.currentAnim != null && st.currentAnim.isRunning()
                && Math.abs(target.getScaleX() - st.targetDownScale) > 0.015f) {
            st.pendingRelease = true;
            return;
        }
        st.pendingRelease = false;
        playBounceBack(target, st);
    }

    private static void playBounceBack(View target, MotionState st) {
        cancelAnim(st);
        float start = target.getScaleX();
        float peak = st.overshootScale > 1.0f ? st.overshootScale : OVERSHOOT_SCALE_OTHER;

        Keyframe k0 = Keyframe.ofFloat(0.00f, start);
        Keyframe k1 = Keyframe.ofFloat(0.36f, peak);
        Keyframe k2 = Keyframe.ofFloat(0.66f, 0.95f);
        Keyframe k3 = Keyframe.ofFloat(0.86f, 1.03f);
        Keyframe k4 = Keyframe.ofFloat(1.00f, 1.00f);

        ObjectAnimator anim = ObjectAnimator.ofPropertyValuesHolder(
                target,
                PropertyValuesHolder.ofKeyframe(View.SCALE_X, k0, k1, k2, k3, k4),
                PropertyValuesHolder.ofKeyframe(View.SCALE_Y, k0, k1, k2, k3, k4)
        );
        anim.setDuration(UP_DURATION_MS);
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (st.currentAnim == animation) {
                    st.currentAnim = null;
                }
            }
        });
        st.currentAnim = anim;
        anim.start();
    }

    public static void attach(View view, float downScale) {
        if (view == null) return;
        view.setOnTouchListener((v, ev) -> {
            if (ev != null) {
                int act = ev.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    pressDown(v, downScale);
                } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    releaseUp(v);
                }
            }
            return false;
        });
    }

    private static MotionState getState(View v) {
        Object tag = v.getTag(TAG_STATE);
        if (tag instanceof MotionState) {
            return (MotionState) tag;
        }
        MotionState st = new MotionState();
        v.setTag(TAG_STATE, st);
        return st;
    }

    private static void cancelAnim(MotionState st) {
        if (st.currentAnim != null) {
            st.currentAnim.cancel();
            st.currentAnim = null;
        }
    }
}