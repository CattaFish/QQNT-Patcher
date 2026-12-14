package com.tencent.qqnt.patch.uiengine.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.lang.reflect.Method;

/**
 * 真·液态玻璃大圆主按钮：
 * - 实时折射正后方模糊高饱和背景 + 极细亮边 + 顶部镜面高光 + 矢量箭头 / 加载转圈
 * - 按下必压到底 + 强过冲放大回弹 (PressMotion)
 * - 顶层透明真 QUIButton 保留原厂登录点击与风控触摸
 */
public class RoundActionButtonHost extends FrameLayout {

    private final CircleVisualView mVisualView;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private View mNativeBtn;
    private Method mIsLoadingMethod;
    private boolean mPolling = false;
    private int mPollTicks = 0;

    private final Runnable mLoadingPollTask = new Runnable() {
        @Override
        public void run() {
            if (!mPolling || mNativeBtn == null) return;
            boolean loading = queryNativeLoading();
            mVisualView.setLoading(loading);
            mPollTicks++;
            if (loading || mPollTicks < 18) {
                mHandler.postDelayed(this, 140L);
            } else {
                mPolling = false;
            }
        }
    };

    public RoundActionButtonHost(Context context, UiTheme theme) {
        super(context);
        setClipChildren(false);
        setClipToPadding(false);
        mVisualView = new CircleVisualView(context);
        mVisualView.applyTheme(theme);
        addView(mVisualView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public void bindBackdrop(BackdropStageView backdrop) {
        mVisualView.setBackdrop(backdrop);
    }

    public void attachNativeButton(View nativeBtn) {
        this.mNativeBtn = nativeBtn;
        this.mIsLoadingMethod = resolveIsLoadingMethod(nativeBtn);
        if (nativeBtn != null) {
            UiDsl.detachFromParent(nativeBtn);
            nativeBtn.setVisibility(View.VISIBLE);
            nativeBtn.setAlpha(0f);
            addView(nativeBtn, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
    }

    public void applyTheme(UiTheme theme) {
        mVisualView.applyTheme(theme);
    }

    public void setActive(boolean active) {
        mVisualView.setActive(active);
    }

    public void refreshGlass() {
        mVisualView.invalidate();
    }

    public void pauseAnim() {
        mPolling = false;
        mHandler.removeCallbacks(mLoadingPollTask);
        mVisualView.setLoading(false);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                PressMotion.pressDown(this, PressMotion.SCALE_MAIN_BTN);
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                PressMotion.releaseUp(this);
                if (act == MotionEvent.ACTION_UP) {
                    startLoadingPoll();
                }
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void startLoadingPoll() {
        mPolling = true;
        mPollTicks = 0;
        mHandler.removeCallbacks(mLoadingPollTask);
        mHandler.postDelayed(mLoadingPollTask, 80L);
    }

    private boolean queryNativeLoading() {
        if (mNativeBtn == null || mIsLoadingMethod == null) return false;
        try {
            Object res = mIsLoadingMethod.invoke(mNativeBtn);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Method resolveIsLoadingMethod(View btn) {
        if (btn == null) return null;
        try {
            Method m = btn.getClass().getMethod("h");
            if (m.getReturnType() == boolean.class) {
                m.setAccessible(true);
                return m;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static final class CircleVisualView extends View {
        private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mIconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mClipPath = new Path();
        private final Path mArrowPath = new Path();
        private final RectF mArcRect = new RectF();

        private BackdropStageView mBackdrop;
        private boolean mIsNight = false;
        private int mActiveStartColor = Color.argb(92, 90, 168, 255);
        private int mActiveEndColor = Color.argb(92, 136, 130, 255);

        private boolean mActive = true;
        private boolean mLoading = false;
        private float mSpinDeg = 0f;
        private ValueAnimator mSpinAnimator;

        CircleVisualView(Context context) {
            super(context);
            float edgeW = Math.max(1.2f, context.getResources().getDisplayMetrics().density * 1.0f);
            mEdgePaint.setStyle(Paint.Style.STROKE);
            mEdgePaint.setStrokeWidth(edgeW);

            mSpecularPaint.setStyle(Paint.Style.STROKE);
            mSpecularPaint.setStrokeWidth(edgeW * 1.3f);

            mIconPaint.setStyle(Paint.Style.STROKE);
            mIconPaint.setStrokeCap(Paint.Cap.ROUND);
            mIconPaint.setStrokeJoin(Paint.Join.ROUND);
            mIconPaint.setStrokeWidth(UiDsl.dp(context, 2.4f));
            mIconPaint.setColor(Color.WHITE);
        }

        void setBackdrop(BackdropStageView backdrop) {
            this.mBackdrop = backdrop;
            invalidate();
        }

        void applyTheme(UiTheme theme) {
            if (theme == null) return;
            mIsNight = theme.isNight;
            mActiveStartColor = (theme.primaryStartColor & 0x00FFFFFF) | 0x58000000;
            mActiveEndColor = (theme.primaryEndColor & 0x00FFFFFF) | 0x58000000;
            mEdgePaint.setColor(mIsNight ? Color.argb(60, 255, 255, 255) : Color.argb(115, 255, 255, 255));
            mIconPaint.setColor(theme.primaryIconColor);
            updateShaders(getWidth(), getHeight());
            invalidate();
        }

        void setActive(boolean active) {
            if (mActive != active) {
                mActive = active;
                updateShaders(getWidth(), getHeight());
                invalidate();
            }
        }

        void setLoading(boolean loading) {
            if (mLoading == loading) return;
            mLoading = loading;
            if (loading) {
                if (mSpinAnimator == null) {
                    mSpinAnimator = ValueAnimator.ofFloat(0f, 360f);
                    mSpinAnimator.setDuration(880L);
                    mSpinAnimator.setRepeatCount(ValueAnimator.INFINITE);
                    mSpinAnimator.setInterpolator(new LinearInterpolator());
                    mSpinAnimator.addUpdateListener(anim -> {
                        mSpinDeg = (Float) anim.getAnimatedValue();
                        invalidate();
                    });
                }
                if (!mSpinAnimator.isStarted()) {
                    mSpinAnimator.start();
                }
            } else if (mSpinAnimator != null) {
                mSpinAnimator.cancel();
            }
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            mClipPath.reset();
            if (w > 0 && h > 0) {
                float r = Math.min(w, h) * 0.5f;
                mClipPath.addCircle(w * 0.5f, h * 0.5f, r, Path.Direction.CW);
            }
            updateShaders(w, h);
        }

        private void updateShaders(int w, int h) {
            if (w <= 0 || h <= 0) return;
            if (mActive) {
                mTintPaint.setShader(new LinearGradient(0f, 0f, w, h, mActiveStartColor, mActiveEndColor, Shader.TileMode.CLAMP));
                mTintPaint.setColor(mActiveStartColor);
            } else {
                mTintPaint.setShader(null);
                mTintPaint.setColor(mIsNight ? Color.argb(82, 20, 20, 24) : Color.argb(42, 255, 255, 255));
            }
            int spec = mIsNight ? Color.argb(100, 255, 255, 255) : Color.argb(175, 255, 255, 255);
            mSpecularPaint.setShader(new LinearGradient(0f, 0f, 0f, h * 0.38f, spec, 0x00FFFFFF, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            // 1. 真实背景模糊折射
            if (mBackdrop != null) {
                mBackdrop.drawBlurredRegion(canvas, this, mClipPath);
            }

            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float strokeW = mEdgePaint.getStrokeWidth();
            float radius = Math.min(w, h) * 0.5f - strokeW * 0.5f;

            // 2. --glass-tint 与细亮边 + 顶部镜面高光
            canvas.drawCircle(cx, cy, radius, mTintPaint);
            canvas.drawCircle(cx, cy, radius, mEdgePaint);
            canvas.drawCircle(cx, cy, radius, mSpecularPaint);

            mIconPaint.setAlpha(mActive ? 255 : 225);

            if (mLoading) {
                float r = radius * 0.35f;
                mArcRect.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(mArcRect, mSpinDeg, 260f, false, mIconPaint);
            } else {
                float halfLine = radius * 0.28f;
                float head = radius * 0.19f;
                mArrowPath.reset();
                mArrowPath.moveTo(cx - halfLine, cy);
                mArrowPath.lineTo(cx + halfLine, cy);
                mArrowPath.moveTo(cx + halfLine - head, cy - head);
                mArrowPath.lineTo(cx + halfLine, cy);
                mArrowPath.lineTo(cx + halfLine - head, cy + head);
                canvas.drawPath(mArrowPath, mIconPaint);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (mSpinAnimator != null) {
                mSpinAnimator.cancel();
            }
        }
    }
}