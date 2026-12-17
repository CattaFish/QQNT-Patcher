package com.tencent.qqnt.patch.uiengine.widget;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 3D 触控透视倾斜玻璃卡片容器：
 * - 仅当点击落点在卡片空白处（避开输入框、头像、勾选框、条款文字及功能按钮）时触发倾斜
 * - 支持跨页高度过渡模式 (setAnimatedHeight)：保持内部控件自然尺寸不被挤压，仅改变玻璃容器尺寸并居中裁剪
 */
public class GlassTiltCardLayout extends LinearLayout {

    private static final float MAX_TILT_DEG = 5.8f;
    private static final float PRESSED_SCALE = 0.988f;

    private LiquidGlassDrawable mGlass;
    private Runnable mOnEmptyClick;
    private ValueAnimator mAnim;
    private boolean mIsReleasing = false;
    private boolean mTiltSessionActive = false;

    private float mCurTiltX = 0f;
    private float mCurTiltY = 0f;

    private float mStartRotX, mStartRotY, mStartScale, mStartTiltX, mStartTiltY;
    private float mTargetRotX, mTargetRotY, mTargetScale, mTargetTiltX, mTargetTiltY;

    private int mAnimatedHeight = -1;
    private int mMeasuredContentHeight = 0;

    public GlassTiltCardLayout(Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        setCameraDistance(density * 7200f);
        setClickable(true);
        setOnClickListener(v -> {
            if (mOnEmptyClick != null) mOnEmptyClick.run();
        });
    }

    public void setOnEmptyClickListener(Runnable listener) {
        this.mOnEmptyClick = listener;
    }

    public void bindGlassDrawable(LiquidGlassDrawable glass) {
        this.mGlass = glass;
        if (glass != null) {
            glass.setTilt(mCurTiltX, mCurTiltY);
        }
    }

    public void setAnimatedHeight(int heightPx) {
        if (mAnimatedHeight != heightPx) {
            mAnimatedHeight = heightPx;
            requestLayout();
            invalidate();
        }
    }

    public void cancelTiltAnim() {
        if (mAnim != null) {
            mAnim.cancel();
            mAnim = null;
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (mAnimatedHeight >= 0) {
            int unspecH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            super.onMeasure(widthMeasureSpec, unspecH);
            mMeasuredContentHeight = getMeasuredHeight();
            setMeasuredDimension(getMeasuredWidth(), mAnimatedHeight);
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            mMeasuredContentHeight = getMeasuredHeight();
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (mAnimatedHeight >= 0 && mMeasuredContentHeight > 0) {
            int dy = Math.round((mAnimatedHeight - mMeasuredContentHeight) * 0.5f);
            if (dy != 0) {
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    if (child != null && child.getVisibility() != View.GONE) {
                        child.offsetTopAndBottom(dy);
                    }
                }
            }
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            setPivotX(w * 0.5f);
            setPivotY(h * 0.5f);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus && (Math.abs(getRotationX()) > 0.05f || Math.abs(getRotationY()) > 0.05f)) {
            mTiltSessionActive = false;
            animateBackToFlat();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mTiltSessionActive = false;
        cancelTiltAnim();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                int slopPx = UiDsl.dp(getContext(), 10f);
                mTiltSessionActive = !hitsExcludedTarget(this, ev.getX(), ev.getY(), slopPx);
                if (mTiltSessionActive) {
                    updateTiltFromPointer(ev.getX(), ev.getY(), true);
                }
            } else if (act == MotionEvent.ACTION_MOVE) {
                if (mTiltSessionActive) {
                    updateTiltFromPointer(ev.getX(), ev.getY(), false);
                }
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (mTiltSessionActive) {
                    mTiltSessionActive = false;
                    animateBackToFlat();
                }
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private static boolean hitsExcludedTarget(ViewGroup parent, float localX, float localY, int checkSlopPx) {
        for (int i = parent.getChildCount() - 1; i >= 0; i--) {
            View child = parent.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;

            float cx = localX - child.getLeft() + parent.getScrollX();
            float cy = localY - child.getTop() + parent.getScrollY();

            int pad = (child instanceof CompoundButton) ? checkSlopPx : 0;
            if (cx < -pad || cx > child.getWidth() + pad || cy < -pad || cy > child.getHeight() + pad) {
                continue;
            }

            if (isExcludedInteractiveView(child)) {
                return true;
            }
            if (child instanceof ViewGroup && hitsExcludedTarget((ViewGroup) child, cx, cy, checkSlopPx)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExcludedInteractiveView(View v) {
        if (v instanceof EditText || v instanceof CompoundButton) {
            return true;
        }
        if (v instanceof TextView && ((TextView) v).getMovementMethod() != null) {
            return true;
        }
        if (v.isClickable() || v.isLongClickable()) {
            return true;
        }
        return (v instanceof FrameLayout) && containsEditText((ViewGroup) v);
    }

    private static boolean containsEditText(ViewGroup vg) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof EditText) return true;
            if (c instanceof ViewGroup && containsEditText((ViewGroup) c)) return true;
        }
        return false;
    }

    private void updateTiltFromPointer(float x, float y, boolean isDown) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float nx = Math.max(-1f, Math.min(1f, (x / w - 0.5f) * 2f));
        float ny = Math.max(-1f, Math.min(1f, (y / h - 0.5f) * 2f));
        float curveX = Math.signum(nx) * (float) Math.pow(Math.abs(nx), 1.15);
        float curveY = Math.signum(ny) * (float) Math.pow(Math.abs(ny), 1.15);

        mTargetRotY = curveX * MAX_TILT_DEG;
        mTargetRotX = -curveY * MAX_TILT_DEG;
        mTargetScale = PRESSED_SCALE;
        mTargetTiltX = curveX;
        mTargetTiltY = curveY;

        if (isDown) {
            startDynamicEase(95L, false);
        } else if (mAnim == null || !mAnim.isRunning() || mIsReleasing) {
            cancelTiltAnim();
            applyTransform(mTargetRotX, mTargetRotY, PRESSED_SCALE, curveX, curveY);
        }
    }

    private void animateBackToFlat() {
        mTargetRotX = 0f;
        mTargetRotY = 0f;
        mTargetScale = 1.0f;
        mTargetTiltX = 0f;
        mTargetTiltY = 0f;
        startDynamicEase(280L, true);
    }

    private void startDynamicEase(long durationMs, boolean releasing) {
        cancelTiltAnim();
        mIsReleasing = releasing;
        mStartRotX = getRotationX();
        mStartRotY = getRotationY();
        mStartScale = getScaleX();
        mStartTiltX = mCurTiltX;
        mStartTiltY = mCurTiltY;

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(durationMs);
        anim.setInterpolator(new DecelerateInterpolator(1.7f));
        anim.addUpdateListener(a -> {
            float f = (Float) a.getAnimatedValue();
            applyTransform(
                    mStartRotX + (mTargetRotX - mStartRotX) * f,
                    mStartRotY + (mTargetRotY - mStartRotY) * f,
                    mStartScale + (mTargetScale - mStartScale) * f,
                    mStartTiltX + (mTargetTiltX - mStartTiltX) * f,
                    mStartTiltY + (mTargetTiltY - mStartTiltY) * f
            );
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mAnim == animation) {
                    mAnim = null;
                    mIsReleasing = false;
                }
            }
        });
        mAnim = anim;
        anim.start();
    }

    private void applyTransform(float rotX, float rotY, float scale, float tiltX, float tiltY) {
        setRotationX(rotX);
        setRotationY(rotY);
        setScaleX(scale);
        setScaleY(scale);
        mCurTiltX = tiltX;
        mCurTiltY = tiltY;
        if (mGlass != null) {
            mGlass.setTilt(tiltX, tiltY);
        }
    }
}