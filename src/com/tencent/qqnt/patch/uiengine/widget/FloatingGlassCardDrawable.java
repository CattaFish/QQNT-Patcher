package com.tencent.qqnt.patch.uiengine.widget;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.TypedArray;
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
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.uiengine.theme.ThemeBackdropCache;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 四角圆角浮动液态玻璃卡片 Drawable（面向居中弹窗等独立 Dialog 窗口）：
 * - 登录/注册页：直接对齐采样 ThemeBackdropCache 模糊壁纸并叠加 theme.glassTintColor（1:1 对齐登录卡片透光度）
 * - 非登录页：API 31+ 且系统/窗口满足条件时优先启用实时跨窗口模糊，否则回退为受生命周期托管的动态 PixelCopy 磨砂引擎
 */
public class FloatingGlassCardDrawable extends Drawable {

    private static final String TAG = "FloatingGlass";
    private static final int CAPTURE_MAX_SIDE_READING = 200;
    private static final int CAPTURE_MAX_SIDE_SCENE_FALLBACK = 240;

    private static final long BURST_WINDOW_MS = 3200L;
    private static final long BURST_INTERVAL_MS = 250L;
    private static final long IDLE_INTERVAL_MS = 500L;
    private static final long EVENT_DEBOUNCE_MS = 160L;
    private static final long STALE_FLIGHT_MS = 2500L;

    private static final int[] ATTRS_WIN_FLAGS = new int[]{
            android.R.attr.windowIsFloating,
            android.R.attr.windowIsTranslucent
    };

    private static final ExecutorService sCapturePool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ZzzUi-DlgBlur");
        t.setDaemon(true);
        return t;
    });

    private static volatile boolean sApi31Checked = false;
    private static volatile Method sSetBgBlurRadiusM;
    private static volatile Method sIsCrossBlurEnabledM;
    private static volatile Method sAddCrossBlurListenerM;
    private static volatile Method sRemoveCrossBlurListenerM;

    private final WeakReference<View> mHostRef;
    private WeakReference<Activity> mHostActivityRef;
    private final WeakReference<Dialog> mDialogRef;
    private final String mSceneKey;
    private final boolean mAllowSceneCache;
    private final float mRadiusPx;
    private final float mEdgePx;
    private final int mCaptureMaxSide;
    private final boolean mWindowFloating;
    private final boolean mWindowTranslucent;
    private final int mNativeBlurRadiusPx;
    private final int mPixelBlurRadius;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final Executor mMainExecutor = mMainHandler::post;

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
    private final Rect mTempBounds = new Rect();
    private final int[] mHostLoc = new int[2];
    private final int[] mActLoc = new int[2];
    private final int[] mActSize = new int[2];

    private int mBaseTintColor;
    private int mBaseEdgeColor;
    private int mSpecularColor;
    private int mFallbackBaseColor;
    private int mNativeReadingTintColor;
    private int mDefaultReadingTintColor;
    private int mAdaptedTintColor;
    private boolean mHasAdaptedTint = false;
    private boolean mIsNight = true;
    private int mDrawableAlpha = 255;

    private boolean mLifecycleAttached = false;
    private boolean mActive = false;
    private boolean mReleased = false;
    private int mGeneration = 0;

    // API 31+ 原生跨窗口模糊状态
    private WindowManager mWindowManager;
    private Consumer<Boolean> mCrossBlurListener;
    private boolean mCrossBlurRegistered = false;
    private boolean mCrossBlurEnabled = false;
    private boolean mNativeWindowBlurActive = false;
    private boolean mWindowBgReplaced = false;
    private Drawable mOrigWindowBg;
    private GradientDrawable mWindowBlurMask;
    private int mAppliedNativeBlurPx = 0;

    // 动态 PixelCopy 双缓冲状态（仅 UI 线程读写引用，worker 线程仅处理当次 in-flight 目标图）
    private Bitmap mDisplayBmp;
    private Bitmap mCaptureBmp;
    private int mCapturedStageW;
    private int mCapturedStageH;
    private boolean mCaptureInFlight = false;
    private long mCaptureStartMs = 0L;
    private long mBurstStartMs = 0L;
    private int mConsecutiveFailures = 0;
    private boolean mDecorDrawFallbackTried = false;
    private boolean mTickScheduled = false;

    // 仅在 sCapturePool 单线程内读写的像素变化检测状态
    private int[] mLastSampleSig;
    private int mLastSampleGen = -1;
    private int mLastSampleDx;
    private int mLastSampleDy;
    private int mLastSampleBw;
    private int mLastSampleBh;
    private int mLastSampleRectL;
    private int mLastSampleRectT;
    private int mLastSampleRectR;
    private int mLastSampleRectB;
    private boolean mLastSampleNight;

    // 宿主与弹窗监听
    private WeakReference<View> mObservedDecorRef;
    private ViewTreeObserver mObservedDecorVto;

    private final View.OnAttachStateChangeListener mHostAttachListener = new View.OnAttachStateChangeListener() {
        @Override
        public void onViewAttachedToWindow(View v) {
            onHostAttached();
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            detachRuntimeObservers();
        }
    };

    private final View.OnLayoutChangeListener mHostLayoutListener =
            (v, l, t, r, b, ol, ot, or, ob) -> {
                if (!mActive || mReleased) return;
                if ((r - l) != (or - ol) || (b - t) != (ob - ot) || l != ol || t != ot) {
                    syncBlurEngine(false);
                    if (!mNativeWindowBlurActive) {
                        scheduleCaptureDebounced(EVENT_DEBOUNCE_MS);
                    }
                }
            };

    private final ViewTreeObserver.OnScrollChangedListener mDecorScrollListener = () -> {
        if (mActive && !mReleased && !mNativeWindowBlurActive) {
            scheduleCaptureDebounced(EVENT_DEBOUNCE_MS);
        }
    };

    private final ViewTreeObserver.OnGlobalLayoutListener mDecorGlobalLayoutListener = () -> {
        if (mActive && !mReleased && !mNativeWindowBlurActive) {
            scheduleCaptureDebounced(EVENT_DEBOUNCE_MS);
        }
    };

    private final Runnable mTickTask = () -> {
        mTickScheduled = false;
        if (!mActive || mReleased || mNativeWindowBlurActive) return;
        startCaptureIfEligible();
    };

    public FloatingGlassCardDrawable(
            Context ctx,
            View hostView,
            Activity hostActivity,
            UiTheme theme,
            String sceneKey,
            boolean allowSceneCache,
            float radiusDp
    ) {
        this(ctx, hostView, hostActivity, null, theme, sceneKey, allowSceneCache, radiusDp);
    }

    public FloatingGlassCardDrawable(
            Context ctx,
            View hostView,
            Activity hostActivity,
            Dialog dialog,
            UiTheme theme,
            String sceneKey,
            boolean allowSceneCache,
            float radiusDp
    ) {
        this.mHostRef = new WeakReference<>(hostView);
        this.mHostActivityRef = new WeakReference<>(hostActivity);
        this.mDialogRef = new WeakReference<>(dialog);
        this.mSceneKey = (sceneKey == null || sceneKey.isEmpty()) ? "login" : sceneKey;
        this.mAllowSceneCache = allowSceneCache;
        this.mRadiusPx = UiDsl.dp(ctx, radiusDp);
        this.mEdgePx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);
        this.mCaptureMaxSide = allowSceneCache ? CAPTURE_MAX_SIDE_SCENE_FALLBACK : CAPTURE_MAX_SIDE_READING;

        int rawBlur = (theme != null) ? Math.max(0, theme.glassBlurRadius) : 5;
        this.mPixelBlurRadius = allowSceneCache ? rawBlur : clamp(Math.max(rawBlur, 12), 10, 18);
        this.mNativeBlurRadiusPx = allowSceneCache
                ? 0
                : UiDsl.dp(ctx, clampFloat(rawBlur * 4.5f, 22f, 38f));

        boolean[] winFlags = readWindowThemeFlags(ctx);
        this.mWindowFloating = winFlags[0];
        this.mWindowTranslucent = winFlags[1];

        mTintPaint.setStyle(Paint.Style.FILL);
        mFallbackPaint.setStyle(Paint.Style.FILL);
        mEdgePaint.setStyle(Paint.Style.STROKE);
        mEdgePaint.setStrokeWidth(mEdgePx);
        mSpecularPaint.setStyle(Paint.Style.STROKE);
        mSpecularPaint.setStrokeWidth(Math.max(1.2f, mEdgePx * 1.2f));

        applyTheme(theme);
        if (!allowSceneCache) {
            ensureApi31Methods();
            mWindowManager = resolveWindowManager(ctx, dialog);
            mCrossBlurEnabled = queryCrossWindowBlurEnabled();
        }
    }

    public void attachLifecycle() {
        if (mReleased) return;
        View host = mHostRef.get();
        if (host == null) return;
        if (!mLifecycleAttached) {
            mLifecycleAttached = true;
            host.addOnAttachStateChangeListener(mHostAttachListener);
            host.addOnLayoutChangeListener(mHostLayoutListener);
        }
        if (host.isAttachedToWindow()) {
            onHostAttached();
        } else if (!mAllowSceneCache && !isLikelyNativeBlurEligible()) {
            mBurstStartMs = SystemClock.uptimeMillis();
            startCaptureIfEligible();
        }
    }

    public void syncHostAndWindow() {
        if (mReleased) return;
        attachLifecycle();
        if (mActive) {
            syncBlurEngine(false);
            if (!mNativeWindowBlurActive) {
                scheduleCaptureDebounced(0L);
            }
        }
    }

    public void release() {
        if (mReleased) return;
        mReleased = true;
        detachRuntimeObservers();

        View host = mHostRef.get();
        if (host != null && mLifecycleAttached) {
            host.removeOnAttachStateChangeListener(mHostAttachListener);
            host.removeOnLayoutChangeListener(mHostLayoutListener);
        }
        mLifecycleAttached = false;

        disableNativeWindowBlur(true);
        mDisplayBmp = null;
        mCaptureBmp = null;
        mWindowBlurMask = null;
        mOrigWindowBg = null;
        mWindowManager = null;
        mCrossBlurListener = null;
    }

    public void applyTheme(UiTheme theme) {
        if (theme == null) return;
        mIsNight = theme.isNight;
        mBaseTintColor = theme.glassTintColor;
        mBaseEdgeColor = theme.glassEdgeColor;
        mSpecularColor = theme.glassSpecularColor;
        mHasAdaptedTint = false;

        int themeTintAlpha = Color.alpha(mBaseTintColor);
        if (mAllowSceneCache) {
            int fbAlpha = Math.max(themeTintAlpha, mIsNight ? 234 : 240);
            int fbRgb = mIsNight ? Color.rgb(18, 20, 26) : Color.rgb(246, 249, 255);
            int blended = blendRgb(fbRgb, mBaseTintColor, 0.18f);
            mFallbackBaseColor = Color.argb(fbAlpha, Color.red(blended), Color.green(blended), Color.blue(blended));
            mNativeReadingTintColor = mBaseTintColor;
            mDefaultReadingTintColor = mBaseTintColor;
        } else {
            int fbBaseRgb = mIsNight ? Color.rgb(20, 23, 31) : Color.rgb(244, 247, 252);
            int fbRgb = blendRgb(fbBaseRgb, mBaseTintColor, 0.22f);
            int fbAlpha = Math.max(themeTintAlpha, mIsNight ? 226 : 236);
            mFallbackBaseColor = Color.argb(fbAlpha, Color.red(fbRgb), Color.green(fbRgb), Color.blue(fbRgb));

            int minNativeAlpha = Math.max(themeTintAlpha, mIsNight ? 158 : 184);
            int nativeRgb = blendRgb(mIsNight ? Color.rgb(18, 20, 26) : Color.rgb(245, 248, 253),
                    mBaseTintColor, mIsNight ? 0.35f : 0.30f);
            mNativeReadingTintColor = Color.argb(minNativeAlpha, Color.red(nativeRgb), Color.green(nativeRgb), Color.blue(nativeRgb));

            int minPixelAlpha = Math.max(themeTintAlpha, mIsNight ? 152 : 172);
            mDefaultReadingTintColor = Color.argb(minPixelAlpha, Color.red(nativeRgb), Color.green(nativeRgb), Color.blue(nativeRgb));
        }

        mEdgePaint.setColor(applyDrawableAlpha(mBaseEdgeColor));
        mSpecularPaint.setAlpha(mDrawableAlpha);
        updateSpecularShader(getBounds());
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        rebuildPaths(bounds);
        updateSpecularShader(bounds);
        if (mActive && !mReleased && !mNativeWindowBlurActive) {
            scheduleCaptureDebounced(EVENT_DEBOUNCE_MS);
        }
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

        if (mNativeWindowBlurActive && !mAllowSceneCache) {
            mTintPaint.setColor(applyDrawableAlpha(mNativeReadingTintColor));
            canvas.drawPath(mClipPath, mTintPaint);
            canvas.drawPath(mStrokePath, mEdgePaint);
            canvas.drawPath(mStrokePath, mSpecularPaint);
            return;
        }

        boolean drewBackdrop = false;
        int tintColor = mAllowSceneCache
                ? mBaseTintColor
                : (mHasAdaptedTint ? mAdaptedTintColor : mDefaultReadingTintColor);

        View host = mHostRef.get();
        if (host != null && host.getContext() != null) {
            Activity act = resolveActiveHostActivity();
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
                    Bitmap cap = mDisplayBmp;
                    if (cap != null && !cap.isRecycled()
                            && ((cap.getWidth() > cap.getHeight()) == (stageW > stageH))) {
                        blurBmp = cap;
                        if (mCapturedStageW > 0 && mCapturedStageH > 0) {
                            stageW = mCapturedStageW;
                            stageH = mCapturedStageH;
                        }
                    } else if (mActive && !mReleased) {
                        scheduleCaptureDebounced(0L);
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

        if (drewBackdrop) {
            mTintPaint.setColor(applyDrawableAlpha(tintColor));
            canvas.drawPath(mClipPath, mTintPaint);
        } else {
            mFallbackPaint.setColor(applyDrawableAlpha(mFallbackBaseColor));
            canvas.drawPath(mClipPath, mFallbackPaint);
        }
        canvas.drawPath(mStrokePath, mEdgePaint);
        canvas.drawPath(mStrokePath, mSpecularPaint);
    }

    private void onHostAttached() {
        if (mReleased) return;
        if (mActive) {
            syncBlurEngine(false);
            return;
        }
        mActive = true;
        mBurstStartMs = SystemClock.uptimeMillis();
        mConsecutiveFailures = 0;
        mDecorDrawFallbackTried = false;

        if (!mAllowSceneCache) {
            registerCrossWindowBlurListener();
            mCrossBlurEnabled = queryCrossWindowBlurEnabled();
        }

        final int gen = mGeneration;
        syncBlurEngine(true);

        View host = mHostRef.get();
        if (host != null) {
            host.post(() -> {
                if (!mActive || mReleased || gen != mGeneration) return;
                syncBlurEngine(false);
                if (!mNativeWindowBlurActive) {
                    scheduleCaptureDebounced(0L);
                }
            });
        }
    }

    private void detachRuntimeObservers() {
        mActive = false;
        mGeneration++;
        mCaptureInFlight = false;
        mCaptureBmp = null;
        mTickScheduled = false;
        mMainHandler.removeCallbacks(mTickTask);
        detachDecorObservers();
        unregisterCrossWindowBlurListener();
    }

    private void syncBlurEngine(boolean deferFirstPixelCopy) {
        if (mReleased || !mActive) return;

        if (mAllowSceneCache) {
            // 登录页优先使用 ThemeBackdropCache，仅在缓存缺失时在 draw() 中触发抓屏兜底
            return;
        }

        Dialog dialog = mDialogRef.get();
        View host = mHostRef.get();
        Window window = (dialog != null) ? dialog.getWindow() : null;
        View decor = (window != null) ? window.getDecorView() : null;

        boolean hasLayout = (decor != null && host != null
                && decor.getWidth() > 0 && decor.getHeight() > 0
                && host.getWidth() > 0 && host.getHeight() > 0);

        boolean fillsDecor = false;
        String insetInfo = "unlaid";
        if (hasLayout) {
            host.getLocationInWindow(mHostLoc);
            decor.getLocationInWindow(mActLoc);
            int insL = mHostLoc[0] - mActLoc[0];
            int insT = mHostLoc[1] - mActLoc[1];
            int insR = decor.getWidth() - (insL + host.getWidth());
            int insB = decor.getHeight() - (insT + host.getHeight());
            fillsDecor = (Math.abs(insL) <= 2 && Math.abs(insT) <= 2
                    && Math.abs(insR) <= 2 && Math.abs(insB) <= 2);
            insetInfo = insL + "," + insT + "," + insR + "," + insB;
        }

        boolean canUseNative = (Build.VERSION.SDK_INT >= 31
                && sSetBgBlurRadiusM != null
                && window != null
                && mCrossBlurEnabled
                && mWindowTranslucent
                && mWindowFloating
                && hasLayout
                && fillsDecor);

        if (canUseNative) {
            enableNativeWindowBlur(window, decor);
            logModeOnce(true, fillsDecor, insetInfo);
            return;
        }

        if (mNativeWindowBlurActive || (hasLayout && mWindowBgReplaced)) {
            disableNativeWindowBlur(true);
        }

        if (hasLayout) {
            logModeOnce(false, fillsDecor, insetInfo);
        }

        attachDecorObservers();
        if (!deferFirstPixelCopy || !isLikelyNativeBlurEligible()) {
            scheduleCaptureDebounced(0L);
        }
    }

    private boolean isLikelyNativeBlurEligible() {
        return Build.VERSION.SDK_INT >= 31
                && sSetBgBlurRadiusM != null
                && mCrossBlurEnabled
                && mWindowTranslucent
                && mWindowFloating;
    }

    private void enableNativeWindowBlur(Window window, View decor) {
        try {
            if (!mWindowBgReplaced) {
                mOrigWindowBg = decor.getBackground();
                if (mWindowBlurMask == null) {
                    mWindowBlurMask = new GradientDrawable();
                    mWindowBlurMask.setShape(GradientDrawable.RECTANGLE);
                    mWindowBlurMask.setColor(Color.TRANSPARENT);
                    mWindowBlurMask.setCornerRadius(mRadiusPx);
                }
                window.setBackgroundDrawable(mWindowBlurMask);
                mWindowBgReplaced = true;
            }
            if (!mNativeWindowBlurActive || mAppliedNativeBlurPx != mNativeBlurRadiusPx) {
                sSetBgBlurRadiusM.invoke(window, mNativeBlurRadiusPx);
                mAppliedNativeBlurPx = mNativeBlurRadiusPx;
            }
            mNativeWindowBlurActive = true;
            mTickScheduled = false;
            mMainHandler.removeCallbacks(mTickTask);
            detachDecorObservers();
            mDisplayBmp = null;
            mCaptureBmp = null;
            mGeneration++;
            mCaptureInFlight = false;
            View host = mHostRef.get();
            if (host != null) host.invalidate();
            invalidateSelf();
        } catch (Throwable t) {
            PLog.once(TAG, "native_err", "enable native blur failed: " + t.getMessage());
            mNativeWindowBlurActive = false;
        }
    }

    private void disableNativeWindowBlur(boolean restoreBg) {
        if (!mNativeWindowBlurActive && !mWindowBgReplaced) return;
        mNativeWindowBlurActive = false;
        mAppliedNativeBlurPx = 0;

        Dialog dialog = mDialogRef.get();
        Window window = (dialog != null) ? dialog.getWindow() : null;
        if (window != null) {
            if (sSetBgBlurRadiusM != null) {
                try {
                    sSetBgBlurRadiusM.invoke(window, 0);
                } catch (Throwable ignored) {}
            }
            if (restoreBg && mWindowBgReplaced) {
                try {
                    window.setBackgroundDrawable(mOrigWindowBg);
                } catch (Throwable ignored) {}
                mWindowBgReplaced = false;
            }
        }
    }

    private void registerCrossWindowBlurListener() {
        if (mCrossBlurRegistered || Build.VERSION.SDK_INT < 31
                || mWindowManager == null || sAddCrossBlurListenerM == null) {
            return;
        }
        try {
            if (mCrossBlurListener == null) {
                mCrossBlurListener = enabled -> {
                    mCrossBlurEnabled = Boolean.TRUE.equals(enabled);
                    if (!mActive || mReleased) return;
                    syncBlurEngine(false);
                };
            }
            sAddCrossBlurListenerM.invoke(mWindowManager, mMainExecutor, mCrossBlurListener);
            mCrossBlurRegistered = true;
        } catch (Throwable ignored) {}
    }

    private void unregisterCrossWindowBlurListener() {
        if (!mCrossBlurRegistered || mWindowManager == null
                || sRemoveCrossBlurListenerM == null || mCrossBlurListener == null) {
            return;
        }
        try {
            sRemoveCrossBlurListenerM.invoke(mWindowManager, mCrossBlurListener);
        } catch (Throwable ignored) {}
        mCrossBlurRegistered = false;
    }

    private boolean queryCrossWindowBlurEnabled() {
        if (Build.VERSION.SDK_INT < 31 || mWindowManager == null || sIsCrossBlurEnabledM == null) {
            return false;
        }
        try {
            Object res = sIsCrossBlurEnabledM.invoke(mWindowManager);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void attachDecorObservers() {
        Activity act = resolveActiveHostActivity();
        Window window = (act != null) ? act.getWindow() : null;
        View decor = (window != null) ? window.getDecorView() : null;
        if (decor == null) return;

        View prevDecor = (mObservedDecorRef != null) ? mObservedDecorRef.get() : null;
        if (prevDecor == decor && mObservedDecorVto != null && mObservedDecorVto.isAlive()) {
            return;
        }
        detachDecorObservers();

        try {
            ViewTreeObserver vto = decor.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.addOnScrollChangedListener(mDecorScrollListener);
                vto.addOnGlobalLayoutListener(mDecorGlobalLayoutListener);
                mObservedDecorRef = new WeakReference<>(decor);
                mObservedDecorVto = vto;
            }
        } catch (Throwable ignored) {}
    }

    private void detachDecorObservers() {
        View decor = (mObservedDecorRef != null) ? mObservedDecorRef.get() : null;
        ViewTreeObserver vto = mObservedDecorVto;
        mObservedDecorRef = null;
        mObservedDecorVto = null;
        try {
            if (vto != null && vto.isAlive()) {
                vto.removeOnScrollChangedListener(mDecorScrollListener);
                vto.removeOnGlobalLayoutListener(mDecorGlobalLayoutListener);
            } else if (decor != null) {
                ViewTreeObserver fallbackVto = decor.getViewTreeObserver();
                if (fallbackVto != null && fallbackVto.isAlive()) {
                    fallbackVto.removeOnScrollChangedListener(mDecorScrollListener);
                    fallbackVto.removeOnGlobalLayoutListener(mDecorGlobalLayoutListener);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void scheduleCaptureDebounced(long delayMs) {
        if (!mActive || mReleased || mNativeWindowBlurActive) return;
        if (mTickScheduled && delayMs > 0L) return;
        mMainHandler.removeCallbacks(mTickTask);
        mTickScheduled = true;
        mMainHandler.postDelayed(mTickTask, Math.max(0L, delayMs));
    }

    private void scheduleNextTick() {
        if (!mActive || mReleased || mNativeWindowBlurActive) return;
        long delay;
        if (mConsecutiveFailures > 0) {
            int shift = Math.min(mConsecutiveFailures - 1, 2);
            delay = Math.min(1500L, 300L << shift);
        } else {
            long elapsed = SystemClock.uptimeMillis() - mBurstStartMs;
            delay = (elapsed < BURST_WINDOW_MS) ? BURST_INTERVAL_MS : IDLE_INTERVAL_MS;
        }
        mMainHandler.removeCallbacks(mTickTask);
        mTickScheduled = true;
        mMainHandler.postDelayed(mTickTask, delay);
    }

    private void startCaptureIfEligible() {
        if (!mActive || mReleased || mNativeWindowBlurActive) return;

        long now = SystemClock.uptimeMillis();
        if (mCaptureInFlight) {
            if (now - mCaptureStartMs > STALE_FLIGHT_MS) {
                mGeneration++;
                mCaptureInFlight = false;
                mCaptureBmp = null;
            } else {
                scheduleNextTick();
                return;
            }
        }

        final Activity act = resolveActiveHostActivity();
        if (act == null || act.isFinishing() || act.isDestroyed()) {
            scheduleNextTick();
            return;
        }
        attachDecorObservers();

        final Window window = act.getWindow();
        if (window == null) {
            scheduleNextTick();
            return;
        }
        final View decor = window.getDecorView();
        if (decor == null || decor.getWidth() <= 0 || decor.getHeight() <= 0
                || decor.getWindowToken() == null || !decor.isShown()) {
            scheduleNextTick();
            return;
        }

        final View host = mHostRef.get();
        if (host == null || !host.isAttachedToWindow()) {
            return;
        }

        final int stageW = decor.getWidth();
        final int stageH = decor.getHeight();
        float scale = mCaptureMaxSide / (float) Math.max(stageW, stageH);
        final int bw = Math.max(16, Math.round(stageW * scale));
        final int bh = Math.max(16, Math.round(stageH * scale));

        final Bitmap target = obtainCaptureBuffer(bw, bh);
        if (target == null) {
            scheduleNextTick();
            return;
        }

        host.getLocationOnScreen(mHostLoc);
        decor.getLocationOnScreen(mActLoc);
        final int dx = mHostLoc[0] - mActLoc[0];
        final int dy = mHostLoc[1] - mActLoc[1];
        mTempBounds.set(getBounds());
        final int rectL = mTempBounds.left;
        final int rectT = mTempBounds.top;
        final int rectR = mTempBounds.right;
        final int rectB = mTempBounds.bottom;
        final int gen = mGeneration;

        mCaptureInFlight = true;
        mCaptureStartMs = now;

        if (Build.VERSION.SDK_INT >= 26) {
            try {
                PixelCopy.request(window, target, result -> {
                    if (gen != mGeneration || mReleased || !mActive) {
                        return;
                    }
                    if (result == PixelCopy.SUCCESS) {
                        mConsecutiveFailures = 0;
                        processCapturedBitmapAsync(gen, target, stageW, stageH, dx, dy, rectL, rectT, rectR, rectB);
                    } else {
                        PLog.once(TAG, "pc_fail_" + act.getClass().getSimpleName() + "_" + result,
                                "PixelCopy failed result=" + result + " act=" + act.getClass().getSimpleName());
                        mCaptureBmp = target;
                        mCaptureInFlight = false;
                        mConsecutiveFailures++;
                        if (mDisplayBmp == null && !mDecorDrawFallbackTried && mConsecutiveFailures >= 2) {
                            mDecorDrawFallbackTried = true;
                            tryDecorDrawFallback(gen, decor, stageW, stageH, bw, bh, dx, dy, rectL, rectT, rectR, rectB);
                            return;
                        }
                        scheduleNextTick();
                    }
                }, mMainHandler);
                return;
            } catch (Throwable t) {
                PLog.once(TAG, "pc_throw_" + act.getClass().getSimpleName(),
                        "PixelCopy threw: " + t.getMessage());
                mCaptureBmp = target;
                mCaptureInFlight = false;
                mConsecutiveFailures++;
                if (mDisplayBmp == null && !mDecorDrawFallbackTried) {
                    mDecorDrawFallbackTried = true;
                    tryDecorDrawFallback(gen, decor, stageW, stageH, bw, bh, dx, dy, rectL, rectT, rectR, rectB);
                    return;
                }
                scheduleNextTick();
                return;
            }
        }

        mCaptureBmp = target;
        mCaptureInFlight = false;
        tryDecorDrawFallback(gen, decor, stageW, stageH, bw, bh, dx, dy, rectL, rectT, rectR, rectB);
    }

    private void tryDecorDrawFallback(
            int gen, View decor, int stageW, int stageH, int bw, int bh,
            int dx, int dy, int rectL, int rectT, int rectR, int rectB
    ) {
        if (gen != mGeneration || mReleased || !mActive) return;
        Bitmap target = obtainCaptureBuffer(bw, bh);
        if (target == null) {
            scheduleNextTick();
            return;
        }
        try {
            Canvas c = new Canvas(target);
            c.drawColor(mIsNight ? Color.rgb(18, 20, 26) : Color.rgb(245, 248, 253));
            c.scale(bw / (float) stageW, bh / (float) stageH);
            decor.draw(c);
            mCaptureInFlight = true;
            mCaptureStartMs = SystemClock.uptimeMillis();
            processCapturedBitmapAsync(gen, target, stageW, stageH, dx, dy, rectL, rectT, rectR, rectB);
        } catch (Throwable t) {
            mCaptureBmp = target;
            mCaptureInFlight = false;
            scheduleNextTick();
        }
    }

    private Bitmap obtainCaptureBuffer(int bw, int bh) {
        Bitmap buf = mCaptureBmp;
        mCaptureBmp = null;
        if (buf != null && !buf.isRecycled() && buf.getWidth() == bw && buf.getHeight() == bh) {
            return buf;
        }
        try {
            return Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            return null;
        }
    }

    private void processCapturedBitmapAsync(
            final int gen,
            final Bitmap raw,
            final int stageW,
            final int stageH,
            final int dx,
            final int dy,
            final int rectL,
            final int rectT,
            final int rectR,
            final int rectB
    ) {
        final int radius = mPixelBlurRadius;
        final boolean isNight = mIsNight;
        final boolean allowSceneCache = mAllowSceneCache;
        final int baseTint = mBaseTintColor;

        sCapturePool.execute(() -> {
            try {
                if (raw.isRecycled()) {
                    mMainHandler.post(() -> {
                        if (gen != mGeneration) return;
                        mCaptureInFlight = false;
                        scheduleNextTick();
                    });
                    return;
                }

                int bw = raw.getWidth();
                int bh = raw.getHeight();
                float sx = bw / (float) Math.max(1, stageW);
                float sy = bh / (float) Math.max(1, stageH);

                int[] sig = new int[41];
                float sumLum = 0f;
                float sumLumSq = 0f;
                int dlgCount = 0;

                boolean hasValidRect = (rectR > rectL && rectB > rectT);
                int sampL = hasValidRect ? (dx + rectL) : 0;
                int sampT = hasValidRect ? (dy + rectT) : 0;
                int sampW = hasValidRect ? (rectR - rectL) : stageW;
                int sampH = hasValidRect ? (rectB - rectT) : stageH;

                for (int iy = 0; iy < 5; iy++) {
                    int py = clamp((int) ((sampT + sampH * (iy + 0.5f) / 5f) * sy), 0, bh - 1);
                    for (int ix = 0; ix < 5; ix++) {
                        int px = clamp((int) ((sampL + sampW * (ix + 0.5f) / 5f) * sx), 0, bw - 1);
                        int c = raw.getPixel(px, py);
                        sig[dlgCount] = c;
                        float lum = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c);
                        sumLum += lum;
                        sumLumSq += lum * lum;
                        dlgCount++;
                    }
                }

                int idx = 25;
                for (int iy = 0; iy < 4; iy++) {
                    int py = clamp((int) (bh * (iy + 0.5f) / 4f), 0, bh - 1);
                    for (int ix = 0; ix < 4; ix++) {
                        int px = clamp((int) (bw * (ix + 0.5f) / 4f), 0, bw - 1);
                        sig[idx++] = raw.getPixel(px, py);
                    }
                }

                boolean sameGeom = (mLastSampleGen == gen
                        && mLastSampleNight == isNight
                        && mLastSampleDx == dx
                        && mLastSampleDy == dy
                        && mLastSampleBw == bw
                        && mLastSampleBh == bh
                        && mLastSampleRectL == rectL
                        && mLastSampleRectT == rectT
                        && mLastSampleRectR == rectR
                        && mLastSampleRectB == rectB);

                if (sameGeom && mLastSampleSig != null && isSimilarSignature(mLastSampleSig, sig)) {
                    mMainHandler.post(() -> {
                        if (gen != mGeneration) return;
                        mCaptureBmp = raw;
                        mCaptureInFlight = false;
                        scheduleNextTick();
                    });
                    return;
                }

                mLastSampleSig = sig;
                mLastSampleGen = gen;
                mLastSampleNight = isNight;
                mLastSampleDx = dx;
                mLastSampleDy = dy;
                mLastSampleBw = bw;
                mLastSampleBh = bh;
                mLastSampleRectL = rectL;
                mLastSampleRectT = rectT;
                mLastSampleRectR = rectR;
                mLastSampleRectB = rectB;

                float avgLum = sumLum / Math.max(1, dlgCount);
                float variance = Math.max(0f, (sumLumSq / Math.max(1, dlgCount)) - avgLum * avgLum);
                float stdDev = (float) Math.sqrt(variance);

                final int adaptedTint = allowSceneCache
                        ? baseTint
                        : computeAdaptiveReadingTint(baseTint, isNight, avgLum, stdDev);

                if (radius > 0 && !raw.isRecycled()) {
                    ImageBlurUtil.stackBlurInPlace(raw, radius);
                }

                mMainHandler.post(() -> {
                    if (gen != mGeneration || mReleased || raw.isRecycled()) {
                        return;
                    }
                    Bitmap prev = mDisplayBmp;
                    mDisplayBmp = raw;
                    mCapturedStageW = stageW;
                    mCapturedStageH = stageH;
                    mAdaptedTintColor = adaptedTint;
                    mHasAdaptedTint = true;
                    if (prev != null && !prev.isRecycled()
                            && prev.getWidth() == raw.getWidth()
                            && prev.getHeight() == raw.getHeight()) {
                        mCaptureBmp = prev;
                    } else {
                        mCaptureBmp = null;
                    }
                    mCaptureInFlight = false;
                    View host = mHostRef.get();
                    if (host != null) host.invalidate();
                    invalidateSelf();
                    scheduleNextTick();
                });
            } catch (Throwable t) {
                PLog.once(TAG, "blur_err", "process captured bitmap failed: " + t.getMessage());
                mMainHandler.post(() -> {
                    if (gen != mGeneration) return;
                    mCaptureBmp = raw;
                    mCaptureInFlight = false;
                    scheduleNextTick();
                });
            }
        });
    }

    private static boolean isSimilarSignature(int[] prev, int[] cur) {
        int totalDiff = 0;
        int maxDiff = 0;
        for (int i = 0; i < cur.length; i++) {
            int c1 = prev[i];
            int c2 = cur[i];
            int dr = Math.abs(Color.red(c1) - Color.red(c2));
            int dg = Math.abs(Color.green(c1) - Color.green(c2));
            int db = Math.abs(Color.blue(c1) - Color.blue(c2));
            int d = dr + dg + db;
            totalDiff += d;
            int localMax = Math.max(dr, Math.max(dg, db));
            if (localMax > maxDiff) maxDiff = localMax;
        }
        float meanChannelDiff = totalDiff / (float) (cur.length * 3);
        return meanChannelDiff < 3.5f && maxDiff < 16;
    }

    private static int computeAdaptiveReadingTint(int themeTint, boolean isNight, float avgLum, float stdDev) {
        int themeAlpha = Color.alpha(themeTint);
        float busyFactor = clamp01((stdDev - 18f) / 55f);
        if (isNight) {
            float lumFactor = clamp01((avgLum - 65f) / 145f);
            float strength = Math.max(lumFactor * 0.90f, busyFactor * 0.68f);
            int minAlpha = Math.max(themeAlpha, 148);
            int maxAlpha = Math.max(minAlpha, 208);
            int alpha = Math.round(minAlpha + (maxAlpha - minAlpha) * clamp01(strength));
            int rgb = blendRgb(Color.rgb(18, 20, 26), themeTint, 0.35f);
            return Color.argb(clamp(alpha, 0, 255), Color.red(rgb), Color.green(rgb), Color.blue(rgb));
        } else {
            float darkFactor = clamp01((190f - avgLum) / 145f);
            float strength = Math.max(darkFactor * 0.90f, busyFactor * 0.68f);
            int minAlpha = Math.max(themeAlpha, 168);
            int maxAlpha = Math.max(minAlpha, 218);
            int alpha = Math.round(minAlpha + (maxAlpha - minAlpha) * clamp01(strength));
            int rgb = blendRgb(Color.rgb(245, 248, 253), themeTint, 0.30f);
            return Color.argb(clamp(alpha, 0, 255), Color.red(rgb), Color.green(rgb), Color.blue(rgb));
        }
    }

    private Activity resolveActiveHostActivity() {
        Activity act = mHostActivityRef.get();
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            return act;
        }
        if (!mAllowSceneCache) {
            Activity cur = AppContext.getCurrentActivity();
            if (cur != null && !cur.isFinishing() && !cur.isDestroyed()) {
                mHostActivityRef = new WeakReference<>(cur);
                return cur;
            }
        }
        return act;
    }

    private void logModeOnce(boolean usingNative, boolean fillsDecor, String insetInfo) {
        Activity act = resolveActiveHostActivity();
        String actName = (act != null) ? act.getClass().getSimpleName() : "null";
        PLog.once(TAG, "mode_" + actName + "_" + usingNative,
                "act=" + actName
                        + " api=" + Build.VERSION.SDK_INT
                        + " native=" + usingNative
                        + " crossBlur=" + mCrossBlurEnabled
                        + " isTrans=" + mWindowTranslucent
                        + " isFloat=" + mWindowFloating
                        + " fill=" + fillsDecor
                        + " ins=" + insetInfo
                        + " radPx=" + mNativeBlurRadiusPx
                        + " dAlpha=" + mDrawableAlpha);
    }

    private int applyDrawableAlpha(int color) {
        if (mDrawableAlpha >= 255) return color;
        int a = Math.round(Color.alpha(color) * (mDrawableAlpha / 255f));
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static boolean[] readWindowThemeFlags(Context ctx) {
        boolean[] out = new boolean[]{ false, false };
        if (ctx == null) return out;
        TypedArray ta = null;
        try {
            ta = ctx.obtainStyledAttributes(ATTRS_WIN_FLAGS);
            out[0] = ta.getBoolean(0, false);
            out[1] = ta.getBoolean(1, false);
        } catch (Throwable ignored) {
        } finally {
            if (ta != null) {
                try { ta.recycle(); } catch (Throwable ignored) {}
            }
        }
        return out;
    }

    private static WindowManager resolveWindowManager(Context ctx, Dialog dialog) {
        if (dialog != null && dialog.getWindow() != null) {
            try {
                WindowManager wm = dialog.getWindow().getWindowManager();
                if (wm != null) return wm;
            } catch (Throwable ignored) {}
        }
        if (ctx != null) {
            try {
                Object svc = ctx.getSystemService(Context.WINDOW_SERVICE);
                if (svc instanceof WindowManager) return (WindowManager) svc;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static void ensureApi31Methods() {
        if (sApi31Checked) return;
        synchronized (FloatingGlassCardDrawable.class) {
            if (sApi31Checked) return;
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    sSetBgBlurRadiusM = Window.class.getMethod("setBackgroundBlurRadius", int.class);
                    sIsCrossBlurEnabledM = WindowManager.class.getMethod("isCrossWindowBlurEnabled");
                    sAddCrossBlurListenerM = WindowManager.class.getMethod(
                            "addCrossWindowBlurEnabledListener", Executor.class, Consumer.class);
                    sRemoveCrossBlurListenerM = WindowManager.class.getMethod(
                            "removeCrossWindowBlurEnabledListener", Consumer.class);
                } catch (Throwable ignored) {
                    sSetBgBlurRadiusM = null;
                    sIsCrossBlurEnabledM = null;
                    sAddCrossBlurListenerM = null;
                    sRemoveCrossBlurListenerM = null;
                }
            }
            sApi31Checked = true;
        }
    }

    private static int blendRgb(int base, int overlay, float weight) {
        float w = clamp01(weight);
        float inv = 1f - w;
        return Color.rgb(
                Math.round(Color.red(base) * inv + Color.red(overlay) * w),
                Math.round(Color.green(base) * inv + Color.green(overlay) * w),
                Math.round(Color.blue(base) * inv + Color.blue(overlay) * w));
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clampFloat(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    @Override
    public void setAlpha(int alpha) {
        int clamped = clamp(alpha, 0, 255);
        if (clamped < 255) {
            PLog.once(TAG, "setAlpha_" + clamped,
                    "setAlpha=" + clamped
                            + " native=" + mNativeWindowBlurActive
                            + " hasBmp=" + (mDisplayBmp != null));
        }
        if (mDrawableAlpha != clamped) {
            mDrawableAlpha = clamped;
            mBlurPaint.setAlpha(clamped);
            mEdgePaint.setColor(applyDrawableAlpha(mBaseEdgeColor));
            mSpecularPaint.setAlpha(clamped);
            invalidateSelf();
        }
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        mBlurPaint.setColorFilter(colorFilter);
        mTintPaint.setColorFilter(colorFilter);
        mFallbackPaint.setColorFilter(colorFilter);
        mEdgePaint.setColorFilter(colorFilter);
        mSpecularPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}