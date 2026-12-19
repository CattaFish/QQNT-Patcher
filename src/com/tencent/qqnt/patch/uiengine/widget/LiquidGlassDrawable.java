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

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.lang.ref.WeakReference;

/**
 * 真·液态玻璃 Drawable：
 * - 全部光学参数 (tint / edge / specular) 由 UiTheme 动态读取
 * - 支持按页面调节透光度倍率 (tintAlphaScale)
 * - 支持卡片 3D 倾斜时同步偏转边缘高光方向、表面反光及通透度变化
 */
public class LiquidGlassDrawable extends Drawable {

    private final WeakReference<BackdropStageView> mBackdropRef;
    private final WeakReference<View> mHostRef;

    private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mClipPath = new Path();
    private final RectF mRectF = new RectF();
    private final RectF mStrokeRectF = new RectF();

    private final float mRadiusPx;
    private final boolean mOval;
    private final float mEdgePx;

    private int mBaseTintColor;
    private int mSpecularColor;
    private boolean mIsNight = true;
    private float mTintAlphaScale = 1.0f;
    private float mTiltX = 0f;
    private float mTiltY = 0f;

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
        mSheenPaint.setStyle(Paint.Style.FILL);
        mEdgePaint.setStyle(Paint.Style.STROKE);
        mEdgePaint.setStrokeWidth(mEdgePx);
        mSpecularPaint.setStyle(Paint.Style.STROKE);
        mSpecularPaint.setStrokeWidth(Math.max(1.2f, mEdgePx * 1.2f));

        applyTheme(theme);
    }

    public LiquidGlassDrawable applyTheme(UiTheme theme) {
        if (theme == null) return this;
        mIsNight = theme.isNight;
        mBaseTintColor = theme.glassTintColor;
        mEdgePaint.setColor(theme.glassEdgeColor);
        mSpecularColor = theme.glassSpecularColor;
        updateDynamicOpticalState(getBounds());
        invalidateSelf();
        return this;
    }

    public LiquidGlassDrawable setTintAlphaScale(float scale) {
        float clamped = Math.max(0.15f, Math.min(1.5f, scale));
        if (Math.abs(mTintAlphaScale - clamped) > 0.005f) {
            mTintAlphaScale = clamped;
            updateDynamicOpticalState(getBounds());
            invalidateSelf();
        }
        return this;
    }
    
    public void setTilt(float tiltX, float tiltY) {
        float cx = Math.max(-1f, Math.min(1f, tiltX));
        float cy = Math.max(-1f, Math.min(1f, tiltY));
        if (Math.abs(mTiltX - cx) > 0.002f || Math.abs(mTiltY - cy) > 0.002f) {
            mTiltX = cx;
            mTiltY = cy;
            updateDynamicOpticalState(getBounds());
            invalidateSelf();
        }
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        rebuildPath(bounds);
        updateDynamicOpticalState(bounds);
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

    private void updateDynamicOpticalState(Rect b) {
        float mag = (float) Math.min(1.0, Math.hypot(mTiltX, mTiltY) / 1.414f);

        int baseAlpha = Math.round(Color.alpha(mBaseTintColor) * mTintAlphaScale * (1f - 0.18f * mag));
        baseAlpha = Math.max(4, Math.min(255, baseAlpha));
        mTintPaint.setColor(Color.argb(
                baseAlpha,
                Color.red(mBaseTintColor),
                Color.green(mBaseTintColor),
                Color.blue(mBaseTintColor)
        ));

        if (b == null || b.width() <= 0 || b.height() <= 0) return;

        if (mag < 0.01f) {
            mSheenPaint.setShader(null);
            float topEnd = b.top + Math.max(8f, b.height() * 0.24f);
            mSpecularPaint.setShader(new LinearGradient(
                    0f, b.top, 0f, topEnd,
                    mSpecularColor, 0x00FFFFFF, Shader.TileMode.CLAMP
            ));
            return;
        }

        float cx = b.exactCenterX();
        float cy = b.exactCenterY();
        float hx = b.width() * 0.52f;
        float hy = b.height() * 0.52f;

        float norm = (float) Math.max(0.001, Math.hypot(mTiltX, mTiltY));
        float dirX = mTiltX / norm;
        float dirY = mTiltY / norm;

        int sheenAlpha = Math.round((mIsNight ? 38f : 58f) * mag);
        int sheenColor = Color.argb(sheenAlpha, 255, 255, 255);
        int sheenShadow = Color.argb(Math.round(14f * mag), 0, 0, 0);
        mSheenPaint.setShader(new LinearGradient(
                cx + dirX * hx, cy + dirY * hy,
                cx - dirX * hx, cy - dirY * hy,
                new int[]{ sheenColor, 0x00FFFFFF, sheenShadow },
                new float[]{ 0f, 0.52f, 1f },
                Shader.TileMode.CLAMP
        ));

        int specAlpha = Math.min(235, Color.alpha(mSpecularColor) + Math.round(70f * mag));
        int dynamicSpec = Color.argb(
                specAlpha,
                Color.red(mSpecularColor),
                Color.green(mSpecularColor),
                Color.blue(mSpecularColor)
        );
        mSpecularPaint.setShader(new LinearGradient(
                cx + dirX * hx, cy + dirY * hy,
                cx - dirX * hx * 0.45f, cy - dirY * hy * 0.45f,
                dynamicSpec, 0x00FFFFFF, Shader.TileMode.CLAMP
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
        if (mSheenPaint.getShader() != null) {
            canvas.drawPath(mClipPath, mSheenPaint);
        }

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