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
import com.tencent.qqnt.patch.uiengine.theme.ThemeAssetResolver;
import com.tencent.qqnt.patch.uiengine.theme.ThemeBackdropCache;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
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
 * 通用场景背景舞台 + 内存/磁盘双层缓存液态玻璃模糊引擎：
 * - 背景原图按目标舞台尺寸覆盖解码（ARGB_8888），杜绝 1920 阈值误降采样与 JPEG 二次压缩发糊
 * - 磁盘仅缓存轻量模糊底图；切主题时立即丢弃旧底图并校验版本号，杜绝跨主题残影与缓存串台
 */
public class BackdropStageView extends FrameLayout {

    private static final String TAG = "BackdropStage";
    private static final int BLUR_BUFFER_MAX_SIDE = 240;
    private static final int HARD_MAX_FULL_DIM = 3200;
    private static final long HARD_MAX_DECODE_PIXELS = 4096L * 3072L;

    private static final ExecutorService sImgPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ZzzUi-Backdrop");
        t.setDaemon(true);
        return t;
    });

    private final String mSceneKey;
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
    private boolean mHasExpectedStageSize = false;

    private volatile String mLoadedKey = "";
    private volatile String mLoadedThemeId = "";
    private volatile int mLoadedThemeVersion = -1;
    private Bitmap mCurrentBitmap = null;
    private volatile Bitmap mBlurredBitmap = null;

    public BackdropStageView(Context context) {
        this(context, "login");
    }

    public BackdropStageView(Context context, String sceneKey) {
        super(context);
        this.mSceneKey = (sceneKey == null || sceneKey.trim().isEmpty()) ? "login" : sceneKey.trim();
        int[] winSize = new int[2];
        UiDsl.getRealWindowSize(context, UiDsl.unwrapActivity(context), winSize);
        mStageW = winSize[0];
        mStageH = winSize[1];
        mIsLandscape = mStageW > mStageH;

        mBgImageView = new ImageView(context);
        mBgImageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mBgImageView.setVisibility(View.VISIBLE);
        addView(mBgImageView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        mScrimView = new View(context);
        mScrimView.setVisibility(View.VISIBLE);
        mScrimView.setAlpha(0f);
        addView(mScrimView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public void setExpectedStageSize(int w, int h) {
        if (w <= 0 || h <= 0) return;
        if ((w > h) == (mStageW > mStageH) || mStageW <= 0 || mStageH <= 0) {
            mStageW = w;
            mStageH = h;
            mIsLandscape = w > h;
            mHasExpectedStageSize = true;
        }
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
        mHasExpectedStageSize = true;
        if (sizeChanged) {
            reloadBackgroundForCurrentOrientation();
        }
    }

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

        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            if (!mHasExpectedStageSize || mStageW <= 0 || mStageH <= 0) {
                int[] winSize = new int[2];
                UiDsl.getRealWindowSize(getContext(), UiDsl.unwrapActivity(getContext()), winSize);
                if (winSize[0] > 0 && winSize[1] > 0) {
                    mStageW = winSize[0];
                    mStageH = winSize[1];
                    mIsLandscape = mStageW > mStageH;
                }
            }
            w = mStageW;
            h = mStageH;
        }

        final int targetStageW = Math.max(1, w);
        final int targetStageH = Math.max(1, h);
        final Context appCtx = getContext().getApplicationContext();

        final String curThemeId = theme.id != null ? theme.id : "";
        final int curVer = ThemeManager.getVersion();
        final boolean themeChanged = !curThemeId.equals(mLoadedThemeId) || curVer != mLoadedThemeVersion;

        final ThemeAssetResolver.BgSource src = theme.resolveBackground(appCtx, mSceneKey, mIsLandscape);
        final String srcKey = (src != null)
                ? src.cacheKey
                : ("grad:" + theme.bgTopColor + ":" + theme.bgMidColor + ":" + theme.bgBottomColor);

        final String cacheKey = "v" + curVer
                + "|q2|" + mSceneKey
                + "|" + srcKey
                + "|r" + theme.glassBlurRadius
                + "|s" + Math.round(theme.glassSaturation * 100f)
                + "|" + targetStageW + "x" + targetStageH;

        final String diskKey = (theme.isExternal ? "ext:" : "builtin:")
                + "q2|" + mSceneKey
                + "|" + srcKey
                + "|r" + theme.glassBlurRadius
                + "|s" + Math.round(theme.glassSaturation * 100f)
                + "|st" + theme.scrimTopColor
                + "|sb" + theme.scrimBottomColor
                + "|bg" + theme.bgTopColor + ":" + theme.bgMidColor + ":" + theme.bgBottomColor
                + "|" + targetStageW + "x" + targetStageH;

        if (!themeChanged && cacheKey.equals(mLoadedKey) && mBlurredBitmap != null && !mBlurredBitmap.isRecycled()) {
            return;
        }
        mLoadedKey = cacheKey;
        mLoadedThemeId = curThemeId;
        mLoadedThemeVersion = curVer;

        if (themeChanged) {
            mCurrentBitmap = null;
            mBlurredBitmap = null;
            mBgImageView.setImageDrawable(null);
            mScrimView.setAlpha(0f);
        }

        ThemeBackdropCache.BackdropPair cached = ThemeBackdropCache.get(cacheKey);
        if (cached != null) {
            applyLoadedPair(cached.fullBitmap, cached.blurredBitmap);
            return;
        }

        boolean hasFallback = (mCurrentBitmap != null && !mCurrentBitmap.isRecycled());
        if (!hasFallback) {
            ThemeBackdropCache.BackdropPair latest = ThemeBackdropCache.getLatest(mSceneKey, mIsLandscape);
            if (latest != null) {
                applyLoadedPair(latest.fullBitmap, latest.blurredBitmap);
                hasFallback = true;
            }
        }

        final UiTheme snapTheme = theme;
        final boolean isLand = targetStageW > targetStageH;

        // 冷启动或切换主题且无兜底图时同步准备首帧，杜绝前几帧旧壁纸残留或空白闪烁
        if (!hasFallback) {
            Bitmap fullBmp = decodeSource(appCtx, src, targetStageW, targetStageH);
            Bitmap blurBmp = (src != null && fullBmp != null)
                    ? BackdropDiskCache.loadBlur(appCtx, diskKey)
                    : null;
            boolean blurFromDisk = (blurBmp != null);
            if (blurBmp == null) {
                blurBmp = buildBlurredBackdrop(fullBmp, snapTheme, targetStageW, targetStageH);
            }
            if (blurBmp != null) {
                ThemeBackdropCache.put(cacheKey, mSceneKey, isLand, fullBmp, blurBmp);
                applyLoadedPair(fullBmp, blurBmp);
                if (!blurFromDisk && src != null && fullBmp != null && !fullBmp.isRecycled()) {
                    final Bitmap saveBlur = blurBmp;
                    sImgPool.execute(() -> {
                        if (curVer != ThemeManager.getVersion()) return;
                        BackdropDiskCache.saveBlur(appCtx, diskKey, saveBlur);
                    });
                }
                return;
            }
            if (themeChanged) {
                for (Runnable r : mBlurListeners) {
                    try { r.run(); } catch (Throwable ignored) {}
                }
            }
        }

        sImgPool.execute(() -> {
            if (curVer != ThemeManager.getVersion()) return;
            Bitmap fullBmp = decodeSource(appCtx, src, targetStageW, targetStageH);
            if (curVer != ThemeManager.getVersion()) return;
            Bitmap blurBmp = (src != null && fullBmp != null)
                    ? BackdropDiskCache.loadBlur(appCtx, diskKey)
                    : null;
            boolean blurFromDisk = (blurBmp != null);
            if (blurBmp == null) {
                blurBmp = buildBlurredBackdrop(fullBmp, snapTheme, targetStageW, targetStageH);
            }
            if (curVer != ThemeManager.getVersion()) return;
            if (blurBmp != null) {
                ThemeBackdropCache.put(cacheKey, mSceneKey, isLand, fullBmp, blurBmp);
                if (!blurFromDisk && src != null && fullBmp != null && !fullBmp.isRecycled()) {
                    BackdropDiskCache.saveBlur(appCtx, diskKey, blurBmp);
                }
            }

            final Bitmap finalFull = fullBmp;
            final Bitmap finalBlur = blurBmp;
            AppContext.runOnUIThread(() -> {
                if (curVer != ThemeManager.getVersion() || !cacheKey.equals(mLoadedKey)) return;
                applyLoadedPair(finalFull, finalBlur);
            });
        });
    }

    private static Bitmap decodeSource(Context appCtx, ThemeAssetResolver.BgSource src, int targetW, int targetH) {
        if (src == null) return null;
        if (src.isFile()) {
            return decodeSampledFile(src.file, targetW, targetH);
        }
        if (src.isAsset()) {
            return decodeSampledAsset(appCtx, src.assetPath, targetW, targetH);
        }
        return null;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mCurrentBitmap != null && !mCurrentBitmap.isRecycled() && mBgImageView.getDrawable() == null) {
            mBgImageView.setImageBitmap(mCurrentBitmap);
            mBgImageView.invalidate();
        }
    }

    private void applyLoadedPair(Bitmap fullBmp, Bitmap blurBmp) {
        mCurrentBitmap = fullBmp;
        if (fullBmp != null && !fullBmp.isRecycled()) {
            mBgImageView.setImageBitmap(fullBmp);
            mBgImageView.setAlpha(1f);
            mScrimView.setAlpha(1f);
            mBgImageView.invalidate();
            if (isInLayout() || mBgImageView.getWidth() <= 0 || mBgImageView.getHeight() <= 0) {
                mBgImageView.post(() -> {
                    if (mCurrentBitmap != null && !mCurrentBitmap.isRecycled()) {
                        mBgImageView.requestLayout();
                        mBgImageView.invalidate();
                    }
                });
            }
        } else {
            mBgImageView.setImageDrawable(null);
            mScrimView.setAlpha(0f);
        }
        mBlurredBitmap = blurBmp;

        for (Runnable r : mBlurListeners) {
            try { r.run(); } catch (Throwable ignored) {}
        }
    }

    public void release() {
        mLoadedKey = "";
        mLoadedThemeId = "";
        mLoadedThemeVersion = -1;
        mBlurListeners.clear();
        mBgImageView.setImageDrawable(null);
        mScrimView.setAlpha(0f);
        mCurrentBitmap = null;
        mBlurredBitmap = null;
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
                float scale = Math.max(bw / (float) srcBmp.getWidth(), bh / (float) srcBmp.getHeight());
                float drawW = srcBmp.getWidth() * scale;
                float drawH = srcBmp.getHeight() * scale;
                float left = (bw - drawW) * 0.5f;
                float top = (bh - drawH) * 0.5f;

                Paint satPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                ColorMatrix cm = new ColorMatrix();
                cm.setSaturation(theme.glassSaturation);
                satPaint.setColorFilter(new ColorMatrixColorFilter(cm));
                c.drawBitmap(srcBmp, null, new RectF(left, top, left + drawW, top + drawH), satPaint);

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

            if (theme.glassBlurRadius > 0) {
                ImageBlurUtil.stackBlurInPlace(out, theme.glassBlurRadius);
            }
            return out;
        } catch (Throwable t) {
            PLog.w(TAG, "生成液态玻璃模糊底图异常: " + t.getMessage());
            return null;
        }
    }

    private static Bitmap decodeSampledFile(File file, int targetW, int targetH) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calcCoverInSampleSize(opts.outWidth, opts.outHeight, targetW, targetH);
            decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            decodeOpts.inScaled = false;
            Bitmap raw = BitmapFactory.decodeFile(file.getAbsolutePath(), decodeOpts);
            return scaleCoverIfNeeded(raw, targetW, targetH);
        } catch (Throwable t) {
            PLog.w(TAG, "解码外部背景图失败: " + t.getMessage());
            return null;
        }
    }

    private static Bitmap decodeSampledAsset(Context ctx, String assetPath, int targetW, int targetH) {
        if (ctx == null || assetPath == null || assetPath.isEmpty()) return null;
        try (InputStream is = PatchAssetHelper.openStream(ctx, assetPath)) {
            if (is == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            byte[] rawBytes = bos.toByteArray();

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calcCoverInSampleSize(opts.outWidth, opts.outHeight, targetW, targetH);
            decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            decodeOpts.inScaled = false;
            Bitmap raw = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, decodeOpts);
            return scaleCoverIfNeeded(raw, targetW, targetH);
        } catch (Throwable t) {
            PLog.w(TAG, "解码内置背景图失败 [" + assetPath + "]: " + t.getMessage());
            return null;
        }
    }

    private static int calcCoverInSampleSize(int srcW, int srcH, int targetW, int targetH) {
        int sample = 1;
        if (targetW > 0 && targetH > 0) {
            while ((srcW / (sample * 2)) >= targetW && (srcH / (sample * 2)) >= targetH) {
                sample *= 2;
            }
        }
        // 安全上限：防止超高像素原图或极端长宽比触发 OOM
        while (((long) (srcW / sample) * (long) (srcH / sample)) > HARD_MAX_DECODE_PIXELS
                || Math.max(srcW / sample, srcH / sample) > HARD_MAX_FULL_DIM * 2) {
            sample *= 2;
        }
        return Math.max(1, sample);
    }

    private static Bitmap scaleCoverIfNeeded(Bitmap raw, int targetW, int targetH) {
        if (raw == null || raw.isRecycled() || targetW <= 0 || targetH <= 0) return raw;
        int rw = raw.getWidth();
        int rh = raw.getHeight();
        float coverScale = Math.max(targetW / (float) rw, targetH / (float) rh);
        if (coverScale >= 0.999f) {
            return raw;
        }
        try {
            int dstW = Math.max(1, Math.round(rw * coverScale));
            int dstH = Math.max(1, Math.round(rh * coverScale));
            int maxAllowedW = Math.round(targetW * 1.35f);
            int maxAllowedH = Math.round(targetH * 1.35f);
            if (dstW <= maxAllowedW && dstH <= maxAllowedH) {
                Bitmap scaled = Bitmap.createScaledBitmap(raw, dstW, dstH, true);
                if (scaled != raw) raw.recycle();
                return scaled;
            }

            // 宽高比差异较大时按居中裁剪保留 15% 边缘冗余，避免宽图在竖屏占用过多内存
            int outW = Math.min(dstW, Math.round(targetW * 1.15f));
            int outH = Math.min(dstH, Math.round(targetH * 1.15f));
            int srcCropW = Math.min(rw, Math.max(1, Math.round(outW / coverScale)));
            int srcCropH = Math.min(rh, Math.max(1, Math.round(outH / coverScale)));
            int srcLeft = Math.max(0, (rw - srcCropW) / 2);
            int srcTop = Math.max(0, (rh - srcCropH) / 2);

            Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(raw,
                    new Rect(srcLeft, srcTop, srcLeft + srcCropW, srcTop + srcCropH),
                    new Rect(0, 0, outW, outH),
                    p);
            raw.recycle();
            return out;
        } catch (Throwable t) {
            PLog.w(TAG, "缩放背景图异常，保留解码原图: " + t.getMessage());
            return raw;
        }
    }
}