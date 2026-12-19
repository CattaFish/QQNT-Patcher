package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Bitmap;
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
import android.util.DisplayMetrics;
import android.view.View;

import com.tencent.qqnt.patch.uiengine.theme.ThemeBackdropCache;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.lang.ref.WeakReference;

/**
 * 顶部大圆角半屏液态玻璃 Drawable（面向独立 Dialog 窗口）：
 * - 直接复用 ThemeBackdropCache 中对应方向的模糊壁纸
 * - 绘制时按 getLocationOnScreen() 实时对齐坐标，拖动抽屉时背景无缝折射流动
 */
public class ScreenGlassSheetDrawable extends Drawable {

    private final WeakReference<View> mHostRef;
    private final String mSceneKey;
    private final float mTopRadiusPx;
    private final float mEdgePx;

    private final Paint mBlurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mFallbackBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path mClipPath = new Path();
    private final Path mStrokePath = new Path();
    private final Rect mSrcRect = new Rect();
    private final RectF mDstRect = new RectF();
    private final RectF mRectF = new RectF();
    private final float[] mRadii = new float[8];
    private final int[] mScreenLoc = new int[2];

    private int mSpecularColor;

    public ScreenGlassSheetDrawable(Context ctx, View hostView, UiTheme theme, String sceneKey, float topRadiusDp) {
        this.mHostRef = new WeakReference<>(hostView);
        this.mSceneKey = (sceneKey == null || sceneKey.isEmpty()) ? "login" : sceneKey;
        this.mTopRadiusPx = UiDsl.dp(ctx, topRadiusDp);
        this.mEdgePx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);

        mTintPaint.setStyle(Paint.Style.FILL);
        mFallbackBgPaint.setStyle(Paint.Style.FILL);
        mEdgePaint.setStyle(Paint.Style.STROKE);
        mEdgePaint.setStrokeWidth(mEdgePx);
        mSpecularPaint.setStyle(Paint.Style.STROKE);
        mSpecularPaint.setStrokeWidth(Math.max(1.2f, mEdgePx * 1.25f));

        applyTheme(theme);
    }

    public void applyTheme(UiTheme theme) {
        if (theme == null) return;
        // 弹窗内容文字需要稍高对比度，适当强化磨砂着色的最小不透明度
        int tint = theme.glassTintColor;
        int minAlpha = theme.isNight ? 132 : 168;
        int boostedTint = Color.argb(
                Math.max(Color.alpha(tint), minAlpha),
                Color.red(tint), Color.green(tint), Color.blue(tint));
        mTintPaint.setColor(boostedTint);
        mFallbackBgPaint.setColor(theme.isNight ? Color.argb(226, 22, 30, 46) : Color.argb(236, 245, 249, 255));
        mEdgePaint.setColor(theme.glassEdgeColor);
        mSpecularColor = theme.glassSpecularColor;
        updateSpecularShader(getBounds());
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        rebuildPaths(bounds);
        updateSpecularShader(bounds);
    }

    private void rebuildPaths(Rect b) {
        mClipPath.reset();
        mStrokePath.reset();
        if (b == null || b.width() <= 0 || b.height() <= 0) return;

        float r = Math.min(mTopRadiusPx, Math.min(b.width(), b.height()) * 0.5f);
        mRadii[0] = r; mRadii[1] = r;
        mRadii[2] = r; mRadii[3] = r;
        mRadii[4] = 0f; mRadii[5] = 0f;
        mRadii[6] = 0f; mRadii[7] = 0f;

        mRectF.set(b);
        mClipPath.addRoundRect(mRectF, mRadii, Path.Direction.CW);

        float half = mEdgePx * 0.5f;
        mRectF.set(b.left + half, b.top + half, b.right - half, b.bottom + mEdgePx);
        mStrokePath.addRoundRect(mRectF, mRadii, Path.Direction.CW);
    }

    private void updateSpecularShader(Rect b) {
        if (b == null || b.height() <= 0) return;
        float topEnd = b.top + Math.max(12f, Math.min(b.height() * 0.25f, mTopRadiusPx * 1.6f));
        mSpecularPaint.setShader(new LinearGradient(
                0f, b.top, 0f, topEnd,
                mSpecularColor, 0x00FFFFFF, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;

        boolean drewBlur = false;
        View host = mHostRef.get();
        if (host != null && host.getContext() != null) {
            DisplayMetrics dm = host.getResources().getDisplayMetrics();
            int screenW = dm.widthPixels;
            int screenH = dm.heightPixels;
            View root = host.getRootView();
            if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
                screenW = root.getWidth();
                screenH = root.getHeight();
            }

            ThemeBackdropCache.BackdropPair pair = ThemeBackdropCache.getLatest(mSceneKey, screenW > screenH);
            Bitmap blurBmp = (pair != null) ? pair.blurredBitmap : null;
            if (blurBmp != null && !blurBmp.isRecycled() && screenW > 0 && screenH > 0) {
                host.getLocationOnScreen(mScreenLoc);
                mSrcRect.set(0, 0, blurBmp.getWidth(), blurBmp.getHeight());
                mDstRect.set(-mScreenLoc[0], -mScreenLoc[1], screenW - mScreenLoc[0], screenH - mScreenLoc[1]);
                mRectF.set(b);
                if (RectF.intersects(mDstRect, mRectF)) {
                    int save = canvas.save();
                    try {
                        canvas.clipPath(mClipPath);
                        canvas.drawBitmap(blurBmp, mSrcRect, mDstRect, mBlurPaint);
                        drewBlur = true;
                    } finally {
                        canvas.restoreToCount(save);
                    }
                }
            }
        }

        canvas.drawPath(mClipPath, drewBlur ? mTintPaint : mFallbackBgPaint);
        canvas.drawPath(mStrokePath, mEdgePaint);
        canvas.drawPath(mStrokePath, mSpecularPaint);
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