package com.tencent.qqnt.patch.uiengine.widget;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.View;
import android.view.Window;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.uiengine.theme.ThemeBackdropCache;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 四角圆角浮动液态玻璃卡片 Drawable（面向居中弹窗等独立 Dialog 窗口）：
 * - 登录/注册页：直接对齐采样 ThemeBackdropCache 模糊壁纸并叠加 theme.glassTintColor（1:1 对齐登录卡片透光度）
 * - 非登录页：抓取宿主 Activity 真实画面做轻量模糊，并按区域亮度与主题明暗极性自动校准对比度，防止文字发灰
 */
public class FloatingGlassCardDrawable extends Drawable {

    private static final int CAPTURE_MAX_SIDE = 240;
    private static final ExecutorService sCapturePool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ZzzUi-DlgBlur");
        t.setDaemon(true);
        return t;
    });

    private final WeakReference<View> mHostRef;
    private final WeakReference<Activity> mHostActivityRef;
    private final String mSceneKey;
    private final boolean mAllowSceneCache;
    private final int mBlurRadius;
    private final float mRadiusPx;
    private final float mEdgePx;

    private final Paint mBlurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mFallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path mClipPath = new Path();
    private final Path mStrokePath = new Path();
    private final Rect mSrcRect = new Rect();
    private final RectF mDstRect = new RectF();
    private final RectF mRectF = new RectF();
    private final int[] mHostLoc = new int[2];
    private final int[] mActLoc = new int[2];
    private final int[] mActSize = new int[2];

    private int mBaseTintColor;
    private int mSpecularColor;
    private boolean mIsNight = true;

    private volatile Bitmap mCapturedBlurBmp;
    private volatile int mCapturedStageW;
    private volatile int mCapturedStageH;
    private Bitmap mAdaptedForBmp;
    private boolean mAdaptedMismatch;
    private boolean mCaptureRequested = false;

    public FloatingGlassCardDrawable(
            Context ctx,
            View hostView,
            Activity hostActivity,
            UiTheme theme,
            String sceneKey,
            boolean allowSceneCache,
            float radiusDp
    ) {
        this.mHostRef = new WeakReference<>(hostView);
        this.mHostActivityRef = new WeakReference<>(hostActivity);
        this.mSceneKey = (sceneKey == null || sceneKey.isEmpty()) ? "login" : sceneKey;
        this.mAllowSceneCache = allowSceneCache;
        this.mBlurRadius = (theme != null) ? Math.max(0, theme.glassBlurRadius) : 5;
        this.mRadiusPx = UiDsl.dp(ctx, radiusDp);
        this.mEdgePx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);

        mTintPaint.setStyle(Paint.Style.FILL);
        mFallbackPaint.setStyle(Paint.Style.FILL);
        mEdgePaint.setStyle(Paint.Style.STROKE);
        mEdgePaint.setStrokeWidth(mEdgePx);
        mSpecularPaint.setStyle(Paint.Style.STROKE);
        mSpecularPaint.setStrokeWidth(Math.max(1.2f, mEdgePx * 1.2f));

        applyTheme(theme);
        if (!allowSceneCache) {
            startActivityCaptureIfNeeded();
        }
    }

    public void applyTheme(UiTheme theme) {
        if (theme == null) return;
        mIsNight = theme.isNight;
        mBaseTintColor = theme.glassTintColor;
        mAdaptedForBmp = null;
        mTintPaint.setColor(mBaseTintColor);

        int fbAlpha = Math.max(Color.alpha(mBaseTintColor), mIsNight ? 234 : 240);
        int fbRgb = mIsNight ? Color.rgb(18, 20, 26) : Color.rgb(246, 249, 255);
        int blended = blendRgb(fbRgb, mBaseTintColor, 0.18f);
        mFallbackPaint.setColor(Color.argb(fbAlpha, Color.red(blended), Color.green(blended), Color.blue(blended)));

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

    @Override
    public void getOutline(Outline outline) {
        Rect b = getBounds();
        if (b.width() > 0 && b.height() > 0) {
            float r = Math.min(mRadiusPx, Math.min(b.width(), b.height()) * 0.5f);
            outline.setRoundRect(b, r);
        }
    }

    private void rebuildPaths(Rect b) {
        mClipPath.reset();
        mStrokePath.reset();
        if (b == null || b.width() <= 0 || b.height() <= 0) return;

        float r = Math.min(mRadiusPx, Math.min(b.width(), b.height()) * 0.5f);
        mRectF.set(b);
        mClipPath.addRoundRect(mRectF, r, r, Path.Direction.CW);

        float half = mEdgePx * 0.5f;
        mRectF.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
        mStrokePath.addRoundRect(mRectF, r, r, Path.Direction.CW);
    }

    private void updateSpecularShader(Rect b) {
        if (b == null || b.height() <= 0) return;
        float topEnd = b.top + Math.max(12f, Math.min(b.height() * 0.28f, mRadiusPx * 1.8f));
        mSpecularPaint.setShader(new LinearGradient(
                0f, b.top, 0f, topEnd,
                mSpecularColor, 0x00FFFFFF, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;

        boolean fromCapture = false;
        boolean drewBackdrop = false;

        View host = mHostRef.get();
        if (host != null && host.getContext() != null) {
            Activity act = mHostActivityRef.get();
            mActSize[0] = 0;
            mActSize[1] = 0;
            mActLoc[0] = 0;
            mActLoc[1] = 0;

            if (act != null && act.getWindow() != null && act.getWindow().getDecorView() != null) {
                View actDecor = act.getWindow().getDecorView();
                if (actDecor.getWidth() > 0 && actDecor.getHeight() > 0) {
                    mActSize[0] = actDecor.getWidth();
                    mActSize[1] = actDecor.getHeight();
                    actDecor.getLocationOnScreen(mActLoc);
                }
            }
            if (mActSize[0] <= 0 || mActSize[1] <= 0) {
                UiDsl.getRealWindowSize(host.getContext(), act, mActSize);
            }
            int stageW = mActSize[0];
            int stageH = mActSize[1];
            if (stageW > 0 && stageH > 0) {
                Bitmap blurBmp = null;
                if (mAllowSceneCache) {
                    ThemeBackdropCache.BackdropPair pair = ThemeBackdropCache.getLatest(mSceneKey, stageW > stageH);
                    if (pair != null && pair.blurredBitmap != null && !pair.blurredBitmap.isRecycled()) {
                        blurBmp = pair.blurredBitmap;
                    }
                }
                if (blurBmp == null) {
                    Bitmap cap = mCapturedBlurBmp;
                    if (cap != null && !cap.isRecycled()
                            && ((cap.getWidth() > cap.getHeight()) == (stageW > stageH))) {
                        blurBmp = cap;
                        fromCapture = true;
                        if (mCapturedStageW > 0 && mCapturedStageH > 0) {
                            stageW = mCapturedStageW;
                            stageH = mCapturedStageH;
                        }
                    } else {
                        startActivityCaptureIfNeeded();
                    }
                }
                if (blurBmp != null) {
                    host.getLocationOnScreen(mHostLoc);
                    float dx = mHostLoc[0] - mActLoc[0];
                    float dy = mHostLoc[1] - mActLoc[1];
                    mSrcRect.set(0, 0, blurBmp.getWidth(), blurBmp.getHeight());
                    mDstRect.set(-dx, -dy, stageW - dx, stageH - dy);
                    mRectF.set(b);
                    if (RectF.intersects(mDstRect, mRectF)) {
                        boolean skipBackdrop = fromCapture && isPolarityMismatch(blurBmp, dx, dy, stageW, stageH, b);
                        if (!skipBackdrop) {
                            mTintPaint.setColor(mBaseTintColor);
                            int save = canvas.save();
                            try {
                                canvas.clipPath(mClipPath);
                                canvas.drawBitmap(blurBmp, mSrcRect, mDstRect, mBlurPaint);
                                drewBackdrop = true;
                            } finally {
                                canvas.restoreToCount(save);
                            }
                        }
                    }
                }
            }
        }

        canvas.drawPath(mClipPath, drewBackdrop ? mTintPaint : mFallbackPaint);
        canvas.drawPath(mStrokePath, mEdgePaint);
        canvas.drawPath(mStrokePath, mSpecularPaint);
    }

    /**
     * 非登录页抓屏时采样弹窗覆盖区域亮度：
     * PixelCopy 无法捕获中间叠加的其他 Dialog 窗口（如暗色 SettingDialogBuilder 下的浅色设置页）；
     * 若明暗极性与当前主题相反，直接跳过失配底图改用高对比玻璃底，避免透出灰扑扑的中间色。
     */
    private boolean isPolarityMismatch(Bitmap bmp, float dx, float dy, int stageW, int stageH, Rect b) {
        if (mAdaptedForBmp == bmp) {
            return mAdaptedMismatch;
        }
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        float sx = bw / (float) Math.max(1, stageW);
        float sy = bh / (float) Math.max(1, stageH);

        float sumLum = 0f;
        int samples = 0;
        for (int iy = 0; iy < 4; iy++) {
            int py = clamp((int) ((dy + b.top + b.height() * (iy + 0.5f) / 4f) * sy), 0, bh - 1);
            for (int ix = 0; ix < 4; ix++) {
                int px = clamp((int) ((dx + b.left + b.width() * (ix + 0.5f) / 4f) * sx), 0, bw - 1);
                int c = bmp.getPixel(px, py);
                sumLum += 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c);
                samples++;
            }
        }
        float avgLum = (samples > 0) ? (sumLum / samples) : (mIsNight ? 40f : 220f);
        boolean mismatch = (mIsNight && avgLum > 135f) || (!mIsNight && avgLum < 120f);

        mAdaptedForBmp = bmp;
        mAdaptedMismatch = mismatch;
        return mismatch;
    }

    private void startActivityCaptureIfNeeded() {
        if (mCaptureRequested) return;
        final Activity act = mHostActivityRef.get();
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        final Window window = act.getWindow();
        if (window == null) return;
        final View decor = window.getDecorView();
        if (decor == null || decor.getWidth() <= 0 || decor.getHeight() <= 0 || decor.getWindowToken() == null) {
            return;
        }

        final int stageW = decor.getWidth();
        final int stageH = decor.getHeight();
        float scale = CAPTURE_MAX_SIDE / (float) Math.max(stageW, stageH);
        final int bw = Math.max(16, Math.round(stageW * scale));
        final int bh = Math.max(16, Math.round(stageH * scale));

        mCaptureRequested = true;

        if (Build.VERSION.SDK_INT >= 26) {
            try {
                final Bitmap raw = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                PixelCopy.request(window, raw, result -> {
                    if (result == PixelCopy.SUCCESS) {
                        blurAndCommit(raw, stageW, stageH);
                    } else {
                        try { raw.recycle(); } catch (Throwable ignored) {}
                    }
                }, new Handler(Looper.getMainLooper()));
                return;
            } catch (Throwable ignored) {}
        }

        try {
            Bitmap raw = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(raw);
            c.scale(bw / (float) stageW, bh / (float) stageH);
            decor.draw(c);
            blurAndCommit(raw, stageW, stageH);
        } catch (Throwable ignored) {}
    }

    private void blurAndCommit(final Bitmap raw, final int stageW, final int stageH) {
        final int radius = mBlurRadius;
        sCapturePool.execute(() -> {
            if (radius > 0 && !raw.isRecycled()) {
                BackdropStageView.stackBlurInPlace(raw, radius);
            }
            AppContext.runOnUIThread(() -> {
                if (raw.isRecycled()) return;
                mCapturedBlurBmp = raw;
                mCapturedStageW = stageW;
                mCapturedStageH = stageH;
                mAdaptedForBmp = null;
                View host = mHostRef.get();
                if (host != null) host.invalidate();
                invalidateSelf();
            });
        });
    }

    private static int blendRgb(int base, int overlay, float weight) {
        float w = Math.max(0f, Math.min(1f, weight));
        float inv = 1f - w;
        return Color.rgb(
                Math.round(Color.red(base) * inv + Color.red(overlay) * w),
                Math.round(Color.green(base) * inv + Color.green(overlay) * w),
                Math.round(Color.blue(base) * inv + Color.blue(overlay) * w));
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    @Override
    public void setAlpha(int alpha) {
        mTintPaint.setAlpha(alpha);
        mFallbackPaint.setAlpha(alpha);
        mEdgePaint.setAlpha(alpha);
        mSpecularPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        mTintPaint.setColorFilter(colorFilter);
        mFallbackPaint.setColorFilter(colorFilter);
        mEdgePaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}