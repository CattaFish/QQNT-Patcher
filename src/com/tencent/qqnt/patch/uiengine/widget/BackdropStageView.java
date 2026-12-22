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
 * - 首帧无任何内存兜底图时，同步秒读预缩放/预模糊磁盘缓存（首次未命中则同步生成并异步落盘），消除冷启动黑/纯色闪烁帧
 * - 已有画面切换方向/参数时维持异步线程刷新，避免阻塞 UI
 */
public class BackdropStageView extends FrameLayout {

    private static final String TAG = "BackdropStage";
    private static final int BLUR_BUFFER_MAX_SIDE = 240;
    private static final int FULL_MAX_SIDE = 1920;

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
                + "|" + mSceneKey
                + "|" + srcKey
                + "|r" + theme.glassBlurRadius
                + "|s" + Math.round(theme.glassSaturation * 100f)
                + "|" + targetStageW + "x" + targetStageH;

        final String diskKey = (theme.isExternal ? "ext:" : "builtin:")
                + mSceneKey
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
            ThemeBackdropCache.BackdropPair diskHit = (src != null)
                    ? BackdropDiskCache.loadPair(appCtx, diskKey)
                    : null;
            if (diskHit != null) {
                ThemeBackdropCache.put(cacheKey, mSceneKey, isLand, diskHit.fullBitmap, diskHit.blurredBitmap);
                applyLoadedPair(diskHit.fullBitmap, diskHit.blurredBitmap);
                return;
            }

            Bitmap fullBmp = decodeSource(appCtx, src);
            Bitmap blurBmp = buildBlurredBackdrop(fullBmp, snapTheme, targetStageW, targetStageH);
            if (blurBmp != null) {
                ThemeBackdropCache.put(cacheKey, mSceneKey, isLand, fullBmp, blurBmp);
                applyLoadedPair(fullBmp, blurBmp);
                if (src != null && fullBmp != null && !fullBmp.isRecycled()) {
                    final Bitmap saveFull = fullBmp;
                    final Bitmap saveBlur = blurBmp;
                    sImgPool.execute(() -> {
                        if (curVer != ThemeManager.getVersion()) return;
                        BackdropDiskCache.savePair(appCtx, diskKey, saveFull, saveBlur);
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
            if (src != null) {
                ThemeBackdropCache.BackdropPair diskHit = BackdropDiskCache.loadPair(appCtx, diskKey);
                if (curVer != ThemeManager.getVersion()) return;
                if (diskHit != null) {
                    ThemeBackdropCache.put(cacheKey, mSceneKey, isLand, diskHit.fullBitmap, diskHit.blurredBitmap);
                    AppContext.runOnUIThread(() -> {
                        if (curVer != ThemeManager.getVersion() || !cacheKey.equals(mLoadedKey)) return;
                        applyLoadedPair(diskHit.fullBitmap, diskHit.blurredBitmap);
                    });
                    return;
                }
            }

            Bitmap fullBmp = decodeSource(appCtx, src);
            Bitmap blurBmp = buildBlurredBackdrop(fullBmp, snapTheme, targetStageW, targetStageH);
            if (curVer != ThemeManager.getVersion()) return;
            if (blurBmp != null) {
                ThemeBackdropCache.put(cacheKey, mSceneKey, isLand, fullBmp, blurBmp);
                if (src != null && fullBmp != null && !fullBmp.isRecycled()) {
                    BackdropDiskCache.savePair(appCtx, diskKey, fullBmp, blurBmp);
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

    private static Bitmap decodeSource(Context appCtx, ThemeAssetResolver.BgSource src) {
        if (src == null) return null;
        if (src.isFile()) {
            return decodeSampledFile(src.file, FULL_MAX_SIDE);
        }
        if (src.isAsset()) {
            return decodeSampledAsset(appCtx, src.assetPath, FULL_MAX_SIDE);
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
        while ((w / inSample) > maxSide || (h / inSample) > maxSide) inSample *= 2;
        return inSample;
    }
}