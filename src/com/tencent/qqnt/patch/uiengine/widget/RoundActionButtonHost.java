package com.tencent.qqnt.patch.uiengine.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 真·液态玻璃大圆主按钮：
 * - 全部光学与渐变参数由 UiTheme 驱动
 * - 自定义图标按 76% 同心内圆居中裁切，四周保留均匀玻璃呼吸环、无方形棱角
 * - 按下必压到底 + 强过冲放大回弹 (PressMotion)
 * - 支持直接同步原生 QUIButton 的激活/禁用态与 Loading 态
 */
public class RoundActionButtonHost extends FrameLayout {

    private static final float ICON_INNER_RATIO = 0.76f;

    private final CircleVisualView mVisualView;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private View mNativeBtn;
    private Method mIsLoadingMethod;
    private Field mBgStateField;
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
        this.mBgStateField = resolveBgStateField(nativeBtn);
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

    /**
     * 读取原生 QUIButton 当前是否处于可用高亮态（0=normal, 1=pressed, 2=disabled），并同步按钮视觉态。
     */
    public void syncActiveFromNativeButton(boolean fallbackActive) {
        setActive(isNativeButtonActive(fallbackActive));
    }

    public boolean isNativeButtonActive(boolean fallbackActive) {
        if (mNativeBtn == null) return fallbackActive;
        if (queryNativeLoading()) return true;

        try {
            Drawable bg = mNativeBtn.getBackground();
            if (bg instanceof StateListDrawable) {
                return true;
            }
        } catch (Throwable ignored) {}

        if (mBgStateField != null) {
            try {
                int state = mBgStateField.getInt(mNativeBtn);
                if (state == 0 || state == 1) return true;
                if (state == 2) return false;
            } catch (Throwable ignored) {}
        }

        if (mNativeBtn instanceof TextView) {
            try {
                ColorStateList csl = ((TextView) mNativeBtn).getTextColors();
                if (csl != null && !csl.isStateful()) {
                    return false;
                }
            } catch (Throwable ignored) {}
        }
        return fallbackActive;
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

    private static Field resolveBgStateField(View btn) {
        if (btn == null || !btn.getClass().getName().endsWith("QUIButton")) return null;
        try {
            Field f = btn.getClass().getDeclaredField("f");
            if (f.getType() == int.class) {
                f.setAccessible(true);
                return f;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static final class CircleVisualView extends View {
        private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mIconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Path mClipPath = new Path();
        private final Path mIconClipPath = new Path();
        private final Path mArrowPath = new Path();
        private final RectF mArcRect = new RectF();
        private final RectF mIconDstRect = new RectF();

        private BackdropStageView mBackdrop;
        private Bitmap mCustomIconBmp;
        private int mGlassTintColor = Color.argb(82, 20, 20, 24);
        private int mSpecularColor = Color.argb(96, 255, 255, 255);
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
            mGlassTintColor = theme.glassTintColor;
            mSpecularColor = theme.glassSpecularColor;
            mActiveStartColor = theme.primaryStartColor;
            mActiveEndColor = theme.primaryEndColor;
            mEdgePaint.setColor(theme.glassEdgeColor);
            mIconPaint.setColor(theme.primaryIconColor);

            int displayPx = UiDsl.dp(getContext(), theme.actionBtnSizeDp);
            mCustomIconBmp = theme.resolveIcon(getContext(), "ic_login_go", displayPx);
            if (theme.tintCustomIcons) {
                mBitmapPaint.setColorFilter(new PorterDuffColorFilter(theme.primaryIconColor, PorterDuff.Mode.SRC_IN));
            } else {
                mBitmapPaint.setColorFilter(null);
            }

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
            mIconClipPath.reset();
            if (w > 0 && h > 0) {
                float cx = w * 0.5f;
                float cy = h * 0.5f;
                float r = Math.min(w, h) * 0.5f;
                float innerR = Math.max(1f, r - mEdgePaint.getStrokeWidth() * 0.5f);
                mClipPath.addCircle(cx, cy, r, Path.Direction.CW);
                mIconClipPath.addCircle(cx, cy, innerR * ICON_INNER_RATIO, Path.Direction.CW);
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
                mTintPaint.setColor(mGlassTintColor);
            }
            mSpecularPaint.setShader(new LinearGradient(0f, 0f, 0f, h * 0.36f, mSpecularColor, 0x00FFFFFF, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            if (mBackdrop != null) {
                mBackdrop.drawBlurredRegion(canvas, this, mClipPath);
            }

            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float strokeW = mEdgePaint.getStrokeWidth();
            float radius = Math.min(w, h) * 0.5f - strokeW * 0.5f;

            canvas.drawCircle(cx, cy, radius, mTintPaint);

            if (mLoading) {
                mIconPaint.setAlpha(255);
                float r = radius * 0.35f;
                mArcRect.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(mArcRect, mSpinDeg, 260f, false, mIconPaint);
            } else if (mCustomIconBmp != null && !mCustomIconBmp.isRecycled()) {
                mBitmapPaint.setAlpha(mActive ? 255 : 220);
                float bw = Math.max(1f, mCustomIconBmp.getWidth());
                float bh = Math.max(1f, mCustomIconBmp.getHeight());
                float box = radius * 2.0f * ICON_INNER_RATIO;
                float scale = Math.min(box / bw, box / bh);
                float dw = bw * scale;
                float dh = bh * scale;
                mIconDstRect.set(cx - dw * 0.5f, cy - dh * 0.5f, cx + dw * 0.5f, cy + dh * 0.5f);

                int save = canvas.save();
                canvas.clipPath(mIconClipPath);
                canvas.drawBitmap(mCustomIconBmp, null, mIconDstRect, mBitmapPaint);
                canvas.restoreToCount(save);
            } else {
                mIconPaint.setAlpha(mActive ? 255 : 225);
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

            canvas.drawCircle(cx, cy, radius, mEdgePaint);
            canvas.drawCircle(cx, cy, radius, mSpecularPaint);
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