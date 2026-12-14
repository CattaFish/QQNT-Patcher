package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.PatchAssetHelper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 横竖屏自适应背景舞台 + 真液态玻璃模糊底图引擎：
 * 离屏一次性生成 saturate(160%) + StackBlur 背景小图，供所有前景玻璃组件 60fps 零卡顿实时折射。
 */
public class BackdropStageView extends FrameLayout {

    private static final String TAG = "BackdropStage";
    private static final int BLUR_BUFFER_MAX_SIDE = 240;
    private static final int BLUR_RADIUS = 5;          // 缩略图半径 5 ≈ 全屏 CSS blur(14px)
    private static final float BLUR_SATURATION = 1.60f; // 对应 CSS saturate(160%)

    private static final ExecutorService sImgPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ZzzUi-Backdrop");
        t.setDaemon(true);
        return t;
    });

    private final ImageView mBgImageView;
    private final View mScrimView;
    private final Paint mBlurDrawPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect mSrcRect = new Rect();
    private final RectF mDstRect = new RectF();
    private final List<Runnable> mBlurListeners = new CopyOnWriteArrayList<>();

    private UiTheme mTheme;
    private boolean mIsLandscape = false;
    private int mStageW = 0;
    private int mStageH = 0;

    private volatile String mLoadedKey = "";
    private Bitmap mCurrentBitmap = null;
    private volatile Bitmap mBlurredBitmap = null;

    public BackdropStageView(Context context) {
        super(context);
        mStageW = context.getResources().getDisplayMetrics().widthPixels;
        mStageH = context.getResources().getDisplayMetrics().heightPixels;
        mIsLandscape = mStageW > mStageH;

        mBgImageView = new ImageView(context);
        mBgImageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mBgImageView.setVisibility(View.GONE);
        addView(mBgImageView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        mScrimView = new View(context);
        addView(mScrimView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public void addBlurListener(Runnable listener) {
        if (listener != null && !mBlurListeners.contains(listener)) {
            mBlurListeners.add(listener);
        }
    }

    public void removeBlurListener(Runnable listener) {
        if (listener != null) {
            mBlurListeners.remove(listener);
        }
    }

    public void applyTheme(UiTheme theme) {
        if (theme == null) return;
        this.mTheme = theme;
        setBackground(UiDsl.verticalGradient(theme.bgTopColor, theme.bgMidColor, theme.bgBottomColor));

        GradientDrawable scrim = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{theme.scrimTopColor, theme.scrimBottomColor}
        );
        mScrimView.setBackground(scrim);
        reloadBackgroundForCurrentOrientation();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        boolean sizeChanged = (w != mStageW || h != mStageH);
        mStageW = w;
        mStageH = h;
        mIsLandscape = w > h;
        if (sizeChanged) {
            reloadBackgroundForCurrentOrientation();
        }
    }

    /**
     * 将 targetView 正后方对应的模糊高饱和背景绘制到 targetView 的本地 Canvas（已自动对齐 ScrollView 滚动且抗缩放抖动）
     */
    public boolean drawBlurredRegion(Canvas canvas, View targetView, Path clipPath) {
        Bitmap blurBmp = mBlurredBitmap;
        if (blurBmp == null || blurBmp.isRecycled() || targetView == null) return false;

        int stageW = getWidth() > 0 ? getWidth() : mStageW;
        int stageH = getHeight() > 0 ? getHeight() : mStageH;
        int vw = targetView.getWidth();
        int vh = targetView.getHeight();
        if (stageW <= 0 || stageH <= 0 || vw <= 0 || vh <= 0) return false;

        ViewParent shellParent = getParent();
        float offsetX = 0f;
        float offsetY = 0f;
        View cur = targetView;
        boolean reached = false;
        while (cur != null) {
            ViewParent p = cur.getParent();
            offsetX += cur.getLeft();
            offsetY += cur.getTop();
            if (p == shellParent) {
                reached = true;
                break;
            }
            if (p instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) p;
                offsetX -= vg.getScrollX();
                offsetY -= vg.getScrollY();
                cur = vg;
            } else {
                break;
            }
        }
        if (!reached) return false;

        offsetX -= getLeft();
        offsetY -= getTop();

        int save = canvas.save();
        try {
            if (clipPath != null) {
                canvas.clipPath(clipPath);
            }
            mSrcRect.set(0, 0, blurBmp.getWidth(), blurBmp.getHeight());
            mDstRect.set(-offsetX, -offsetY, stageW - offsetX, stageH - offsetY);
            canvas.drawBitmap(blurBmp, mSrcRect, mDstRect, mBlurDrawPaint);
        } finally {
            canvas.restoreToCount(save);
        }
        return true;
    }

    private void reloadBackgroundForCurrentOrientation() {
        UiTheme theme = mTheme;
        if (theme == null) return;

        final int targetStageW = Math.max(1, getWidth() > 0 ? getWidth() : mStageW);
        final int targetStageH = Math.max(1, getHeight() > 0 ? getHeight() : mStageH);

        final File targetFile;
        final String targetAsset;
        if (mIsLandscape) {
            targetFile = (theme.loginLandscapeFile != null && theme.loginLandscapeFile.isFile())
                    ? theme.loginLandscapeFile
                    : theme.loginPortraitFile;
            targetAsset = (theme.loginLandscapeAsset != null && !theme.loginLandscapeAsset.isEmpty())
                    ? theme.loginLandscapeAsset
                    : theme.loginPortraitAsset;
        } else {
            targetFile = (theme.loginPortraitFile != null && theme.loginPortraitFile.isFile())
                    ? theme.loginPortraitFile
                    : theme.loginLandscapeFile;
            targetAsset = (theme.loginPortraitAsset != null && !theme.loginPortraitAsset.isEmpty())
                    ? theme.loginPortraitAsset
                    : theme.loginLandscapeAsset;
        }

        final String key;
        if (targetFile != null && targetFile.isFile()) {
            key = "file:" + targetFile.getAbsolutePath() + "@" + targetFile.lastModified() + "@" + targetStageW + "x" + targetStageH;
        } else if (targetAsset != null && !targetAsset.isEmpty()) {
            key = "asset:" + targetAsset + "@" + targetStageW + "x" + targetStageH;
        } else {
            key = "grad:" + theme.bgTopColor + ":" + theme.bgMidColor + ":" + theme.bgBottomColor + "@" + targetStageW + "x" + targetStageH;
        }

        if (key.equals(mLoadedKey) && mBlurredBitmap != null && !mBlurredBitmap.isRecycled()) {
            return;
        }
        mLoadedKey = key;

        final boolean hasImg = (targetFile != null && targetFile.isFile())
                || (targetAsset != null && !targetAsset.isEmpty());
        mScrimView.setVisibility(hasImg ? View.VISIBLE : View.GONE);

        final Context appCtx = getContext().getApplicationContext();
        final UiTheme snapTheme = theme;
        sImgPool.execute(() -> {
            Bitmap fullBmp = null;
            if (targetFile != null && targetFile.isFile()) {
                fullBmp = decodeSampledFile(targetFile, 1920);
            } else if (targetAsset != null && !targetAsset.isEmpty()) {
                fullBmp = decodeSampledAsset(appCtx, targetAsset, 1920);
            }

            Bitmap blurBmp = buildBlurredBackdrop(fullBmp, snapTheme, targetStageW, targetStageH);

            final Bitmap finalFull = fullBmp;
            final Bitmap finalBlur = blurBmp;
            AppContext.runOnUIThread(() -> {
                if (!key.equals(mLoadedKey)) {
                    if (finalFull != null && !finalFull.isRecycled()) finalFull.recycle();
                    if (finalBlur != null && !finalBlur.isRecycled()) finalBlur.recycle();
                    return;
                }

                Bitmap oldFull = mCurrentBitmap;
                mCurrentBitmap = finalFull;
                if (finalFull != null) {
                    mBgImageView.setImageBitmap(finalFull);
                    mBgImageView.setVisibility(View.VISIBLE);
                    mScrimView.setVisibility(View.VISIBLE);
                } else {
                    mBgImageView.setImageDrawable(null);
                    mBgImageView.setVisibility(View.GONE);
                    mScrimView.setVisibility(View.GONE);
                }
                if (oldFull != null && oldFull != finalFull && !oldFull.isRecycled()) {
                    oldFull.recycle();
                }

                Bitmap oldBlur = mBlurredBitmap;
                mBlurredBitmap = finalBlur;
                if (oldBlur != null && oldBlur != finalBlur && !oldBlur.isRecycled()) {
                    oldBlur.recycle();
                }

                for (Runnable r : mBlurListeners) {
                    try { r.run(); } catch (Throwable ignored) {}
                }
            });
        });
    }

    public void release() {
        mLoadedKey = "";
        mBlurListeners.clear();
        mBgImageView.setImageDrawable(null);
        if (mCurrentBitmap != null && !mCurrentBitmap.isRecycled()) {
            mCurrentBitmap.recycle();
            mCurrentBitmap = null;
        }
        if (mBlurredBitmap != null && !mBlurredBitmap.isRecycled()) {
            mBlurredBitmap.recycle();
            mBlurredBitmap = null;
        }
    }

    private static Bitmap buildBlurredBackdrop(Bitmap srcBmp, UiTheme theme, int stageW, int stageH) {
        try {
            float aspect = stageW / (float) Math.max(1, stageH);
            int bw;
            int bh;
            if (aspect >= 1f) {
                bw = BLUR_BUFFER_MAX_SIDE;
                bh = Math.max(16, Math.round(BLUR_BUFFER_MAX_SIDE / aspect));
            } else {
                bh = BLUR_BUFFER_MAX_SIDE;
                bw = Math.max(16, Math.round(BLUR_BUFFER_MAX_SIDE * aspect));
            }

            Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);

            if (srcBmp != null && !srcBmp.isRecycled()) {
                // 按 CENTER_CROP 裁绘到目标画布，同时应用 saturate(160%)
                float scale = Math.max(bw / (float) srcBmp.getWidth(), bh / (float) srcBmp.getHeight());
                float drawW = srcBmp.getWidth() * scale;
                float drawH = srcBmp.getHeight() * scale;
                float left = (bw - drawW) * 0.5f;
                float top = (bh - drawH) * 0.5f;

                Paint satPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                ColorMatrix cm = new ColorMatrix();
                cm.setSaturation(BLUR_SATURATION);
                satPaint.setColorFilter(new ColorMatrixColorFilter(cm));
                c.drawBitmap(srcBmp, null, new RectF(left, top, left + drawW, top + drawH), satPaint);

                // 同步叠加 scrim 渐变层，让模糊玻璃与背景色调自然衔接
                Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                scrimPaint.setShader(new LinearGradient(0f, 0f, 0f, bh, theme.scrimTopColor, theme.scrimBottomColor, Shader.TileMode.CLAMP));
                c.drawRect(0f, 0f, bw, bh, scrimPaint);
            } else {
                Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
                gp.setShader(new LinearGradient(
                        0f, 0f, 0f, bh,
                        new int[]{theme.bgTopColor, theme.bgMidColor, theme.bgBottomColor},
                        null, Shader.TileMode.CLAMP));
                c.drawRect(0f, 0f, bw, bh, gp);
            }

            stackBlurInPlace(out, BLUR_RADIUS);
            return out;
        } catch (Throwable t) {
            PLog.w(TAG, "生成液态玻璃模糊底图异常: " + t.getMessage());
            return null;
        }
    }

    /**
     * 轻量纯 Java StackBlur（Mario Klingemann 经典算法，小图 240px 耗时 < 4ms）
     */
    private static void stackBlurInPlace(Bitmap bitmap, int radius) {
        if (radius < 1) return;
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        int[] pix = new int[w * h];
        bitmap.getPixels(pix, 0, w, 0, 0, w, h);

        int wm = w - 1;
        int hm = h - 1;
        int wh = w * h;
        int div = radius + radius + 1;

        int[] r = new int[wh];
        int[] g = new int[wh];
        int[] b = new int[wh];
        int[] vmin = new int[Math.max(w, h)];

        int divsum = (div + 1) >> 1;
        divsum *= divsum;
        int[] dv = new int[256 * divsum];
        for (int i = 0; i < dv.length; i++) {
            dv[i] = i / divsum;
        }

        int[][] stack = new int[div][3];
        int r1 = radius + 1;
        int yw = 0, yi = 0;

        for (int y = 0; y < h; y++) {
            int rsum = 0, gsum = 0, bsum = 0;
            int routsum = 0, goutsum = 0, boutsum = 0;
            int rinsum = 0, ginsum = 0, binsum = 0;

            for (int i = -radius; i <= radius; i++) {
                int p = pix[yi + Math.min(wm, Math.max(i, 0))];
                int[] sir = stack[i + radius];
                sir[0] = (p >> 16) & 0xFF;
                sir[1] = (p >> 8) & 0xFF;
                sir[2] = p & 0xFF;
                int rbs = r1 - Math.abs(i);
                rsum += sir[0] * rbs;
                gsum += sir[1] * rbs;
                bsum += sir[2] * rbs;
                if (i > 0) {
                    rinsum += sir[0]; ginsum += sir[1]; binsum += sir[2];
                } else {
                    routsum += sir[0]; goutsum += sir[1]; boutsum += sir[2];
                }
            }

            int stackpointer = radius;
            for (int x = 0; x < w; x++) {
                r[yi] = dv[rsum];
                g[yi] = dv[gsum];
                b[yi] = dv[bsum];

                rsum -= routsum; gsum -= goutsum; bsum -= boutsum;
                int stackstart = stackpointer - radius + div;
                int[] sir = stack[stackstart % div];
                routsum -= sir[0]; goutsum -= sir[1]; boutsum -= sir[2];

                if (y == 0) vmin[x] = Math.min(x + radius + 1, wm);
                int p = pix[yw + vmin[x]];
                sir[0] = (p >> 16) & 0xFF;
                sir[1] = (p >> 8) & 0xFF;
                sir[2] = p & 0xFF;

                rinsum += sir[0]; ginsum += sir[1]; binsum += sir[2];
                rsum += rinsum; gsum += ginsum; bsum += binsum;

                stackpointer = (stackpointer + 1) % div;
                sir = stack[stackpointer % div];
                routsum += sir[0]; goutsum += sir[1]; boutsum += sir[2];
                rinsum -= sir[0]; ginsum -= sir[1]; binsum -= sir[2];
                yi++;
            }
            yw += w;
        }

        for (int x = 0; x < w; x++) {
            int rsum = 0, gsum = 0, bsum = 0;
            int routsum = 0, goutsum = 0, boutsum = 0;
            int rinsum = 0, ginsum = 0, binsum = 0;
            int yp = -radius * w;

            for (int i = -radius; i <= radius; i++) {
                yi = Math.max(0, yp) + x;
                int[] sir = stack[i + radius];
                sir[0] = r[yi]; sir[1] = g[yi]; sir[2] = b[yi];
                int rbs = r1 - Math.abs(i);
                rsum += r[yi] * rbs; gsum += g[yi] * rbs; bsum += b[yi] * rbs;
                if (i > 0) {
                    rinsum += sir[0]; ginsum += sir[1]; binsum += sir[2];
                } else {
                    routsum += sir[0]; goutsum += sir[1]; boutsum += sir[2];
                }
                if (i < hm) yp += w;
            }

            yi = x;
            int stackpointer = radius;
            for (int y = 0; y < h; y++) {
                pix[yi] = (0xFF000000) | (dv[rsum] << 16) | (dv[gsum] << 8) | dv[bsum];
                rsum -= routsum; gsum -= goutsum; bsum -= boutsum;

                int stackstart = stackpointer - radius + div;
                int[] sir = stack[stackstart % div];
                routsum -= sir[0]; goutsum -= sir[1]; boutsum -= sir[2];

                if (x == 0) vmin[y] = Math.min(y + r1, hm) * w;
                int p = x + vmin[y];
                sir[0] = r[p]; sir[1] = g[p]; sir[2] = b[p];

                rinsum += sir[0]; ginsum += sir[1]; binsum += sir[2];
                rsum += rinsum; gsum += ginsum; bsum += binsum;

                stackpointer = (stackpointer + 1) % div;
                sir = stack[stackpointer];
                routsum += sir[0]; goutsum += sir[1]; boutsum += sir[2];
                rinsum -= sir[0]; ginsum -= sir[1]; binsum -= sir[2];
                yi += w;
            }
        }
        bitmap.setPixels(pix, 0, w, 0, 0, w, h);
    }

    private static Bitmap decodeSampledFile(File file, int maxSide) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calcInSampleSize(opts.outWidth, opts.outHeight, maxSide);
            decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), decodeOpts);
        } catch (Throwable t) {
            PLog.w(TAG, "解码外部背景图失败: " + t.getMessage());
            return null;
        }
    }

    private static Bitmap decodeSampledAsset(Context ctx, String assetPath, int maxSide) {
        if (ctx == null || assetPath == null || assetPath.isEmpty()) return null;
        try (InputStream is = PatchAssetHelper.openStream(ctx, assetPath)) {
            if (is == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            byte[] raw = bos.toByteArray();

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calcInSampleSize(opts.outWidth, opts.outHeight, maxSide);
            decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(raw, 0, raw.length, decodeOpts);
        } catch (Throwable t) {
            PLog.w(TAG, "解码内置背景图失败 [" + assetPath + "]: " + t.getMessage());
            return null;
        }
    }

    private static int calcInSampleSize(int w, int h, int maxSide) {
        int inSample = 1;
        while ((w / inSample) > maxSide || (h / inSample) > maxSide) {
            inSample *= 2;
        }
        return inSample;
    }
}