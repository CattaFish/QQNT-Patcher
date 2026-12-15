package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Canvas;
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

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.lang.ref.WeakReference;

/**
 * 真·液态玻璃 Drawable：
 * 全部光学参数 (tint / edge / specular) 均从 UiTheme 动态读取，支持主题热换色。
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
    private int mSpecularColor;

    public LiquidGlassDrawable(
            Context ctx,
            BackdropStageView backdrop,
            View hostView,
            UiTheme theme,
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

        applyTheme(theme);
    }

    public LiquidGlassDrawable applyTheme(UiTheme theme) {
        if (theme == null) return this;
        mTintPaint.setColor(theme.glassTintColor);
        mEdgePaint.setColor(theme.glassEdgeColor);
        mSpecularColor = theme.glassSpecularColor;
        updateSpecularShader(getBounds());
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

        BackdropStageView backdrop = mBackdropRef.get();
        View host = mHostRef.get();
        if (backdrop != null && host != null) {
            backdrop.drawBlurredRegion(canvas, host, mClipPath);
        }

        canvas.drawPath(mClipPath, mTintPaint);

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
        mEdgePaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}