package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.lang.ref.WeakReference;

/**
 * 真·液态玻璃 Drawable：
 * 1. 裁剪圆角/正圆并绘制正后方经过 blur + saturate(160%) 的实时背景；
 * 2. 叠加 --glass-tint (浅色 14% 白 / 深色 32% 深灰)；
 * 3. 绘制 1px 全周 --glass-edge 与顶部弧面 --glass-specular 镜面高光。
 */
public class LiquidGlassDrawable extends Drawable {

    private final WeakReference<BackdropStageView> mBackdropRef;
    private final WeakReference<View> mHostRef;

    private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mClipPath = new Path();
    private final RectF mRectF = new RectF();
    private final RectF mStrokeRectF = new RectF();

    private final float mRadiusPx;
    private final boolean mOval;
    private final float mEdgePx;
    private int mTintColor;
    private int mEdgeColor;
    private int mSpecularColor;

    public LiquidGlassDrawable(
            Context ctx,
            BackdropStageView backdrop,
            View hostView,
            boolean isNight,
            float radiusDp,
            boolean oval
    ) {
        this.mBackdropRef = new WeakReference<>(backdrop);
        this.mHostRef = new WeakReference<>(hostView);
        this.mRadiusPx = UiDsl.dp(ctx, radiusDp);
        this.mOval = oval;
        this.mEdgePx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);

        mTintPaint.setStyle(Paint.Style.FILL);
        mEdgePaint.setStyle(Paint.Style.STROKE);
        mEdgePaint.setStrokeWidth(mEdgePx);
        mSpecularPaint.setStyle(Paint.Style.STROKE);
        mSpecularPaint.setStrokeWidth(Math.max(1.2f, mEdgePx * 1.2f));

        applyCssDefaults(isNight);
    }

    public LiquidGlassDrawable applyCssDefaults(boolean isNight) {
        if (isNight) {
            // rgb(20 20 24 / 0.32), edge 0.18, specular 0.30
            mTintColor = Color.argb(82, 20, 20, 24);
            mEdgeColor = Color.argb(46, 255, 255, 255);
            mSpecularColor = Color.argb(77, 255, 255, 255);
        } else {
            // rgb(255 255 255 / 0.14), edge 0.35, specular 0.55
            mTintColor = Color.argb(36, 255, 255, 255);
            mEdgeColor = Color.argb(90, 255, 255, 255);
            mSpecularColor = Color.argb(140, 255, 255, 255);
        }
        mTintPaint.setColor(mTintColor);
        mEdgePaint.setColor(mEdgeColor);
        updateSpecularShader(getBounds());
        invalidateSelf();
        return this;
    }

    public LiquidGlassDrawable setTintOverride(int tintColor) {
        this.mTintColor = tintColor;
        mTintPaint.setColor(tintColor);
        invalidateSelf();
        return this;
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        rebuildPath(bounds);
        updateSpecularShader(bounds);
    }

    private void rebuildPath(Rect b) {
        mClipPath.reset();
        if (b == null || b.width() <= 0 || b.height() <= 0) return;
        mRectF.set(b);
        if (mOval) {
            float rad = Math.min(mRectF.width(), mRectF.height()) * 0.5f;
            mClipPath.addCircle(mRectF.centerX(), mRectF.centerY(), rad, Path.Direction.CW);
        } else {
            float r = Math.min(mRadiusPx, Math.min(mRectF.width(), mRectF.height()) * 0.5f);
            mClipPath.addRoundRect(mRectF, r, r, Path.Direction.CW);
        }
    }

    private void updateSpecularShader(Rect b) {
        if (b == null || b.height() <= 0) return;
        float topEnd = b.top + Math.max(8f, b.height() * 0.24f);
        mSpecularPaint.setShader(new LinearGradient(
                0f, b.top, 0f, topEnd,
                mSpecularColor, 0x00FFFFFF, Shader.TileMode.CLAMP
        ));
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;

        // 1. 真实背景模糊 + 160% 饱和度折射
        BackdropStageView backdrop = mBackdropRef.get();
        View host = mHostRef.get();
        if (backdrop != null && host != null) {
            backdrop.drawBlurredRegion(canvas, host, mClipPath);
        }

        // 2. --glass-tint 染色层
        canvas.drawPath(mClipPath, mTintPaint);

        // 3. inset 1px 全周 --glass-edge + 顶部 --glass-specular 高光
        float half = mEdgePx * 0.5f;
        mStrokeRectF.set(b.left + half, b.top + half, b.right - half, b.bottom - half);

        if (mOval) {
            float rad = Math.min(mStrokeRectF.width(), mStrokeRectF.height()) * 0.5f;
            float cx = mStrokeRectF.centerX();
            float cy = mStrokeRectF.centerY();
            canvas.drawCircle(cx, cy, rad, mEdgePaint);
            canvas.drawCircle(cx, cy, rad, mSpecularPaint);
        } else {
            float r = Math.min(mRadiusPx, Math.min(mStrokeRectF.width(), mStrokeRectF.height()) * 0.5f);
            canvas.drawRoundRect(mStrokeRectF, r, r, mEdgePaint);
            canvas.drawRoundRect(mStrokeRectF, r, r, mSpecularPaint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        mTintPaint.setAlpha(alpha);
        mEdgePaint.setAlpha(alpha);
        mSpecularPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        mTintPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}