package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.Window;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.theme.ThemeBackdropCache;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LoginBottomBarView;
import com.tencent.qqnt.patch.uiengine.widget.SystemBarsHelper;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 登录与注册页转场快照与外部 Activity 过渡协调中心：
 * - 负责活跃页面注册、过渡快照采集/消费与登录成功批量清栈护盾
 * - 对跨 Activity 跳转（如登录页 <-> 注册页 / 帮助页）提前预置壁纸背景并异步预热目标类，消除首帧黑闪
 */
public final class LoginTransitionManager {

    private static final String EXTRA_PUBLIC_FRAGMENT_CLASS = "public_fragment_class";
    private static final String EXTRA_LOGIN_FRAGMENT_TYPE = "loginFragmentType";

    private static final long SNAPSHOT_TTL_MS = 1800L;
    private static final long CLEAR_STACK_GUARD_MS = 1500L;

    static {
        LoginSceneRegistry.ensureBackdropResolverRegistered();
    }

    static final class Snapshot {
        final boolean isBack;
        final long timestampMs;
        final int stageWidth;
        final int stageHeight;
        final int cardHeightPx;
        final boolean hasHeaderAvatar;
        final boolean hasBackBtn;
        final String topRightLabel;
        final List<LoginBottomBarView.SlotLayoutInfo> bottomSlots;
        final List<String> customBottomLabels;
        final WeakReference<Activity> targetActivityRef;

        Snapshot(
                boolean isBack,
                int stageWidth,
                int stageHeight,
                int cardHeightPx,
                boolean hasHeaderAvatar,
                boolean hasBackBtn,
                String topRightLabel,
                List<LoginBottomBarView.SlotLayoutInfo> bottomSlots,
                List<String> customBottomLabels,
                Activity targetActivity
        ) {
            this.isBack = isBack;
            this.timestampMs = SystemClock.uptimeMillis();
            this.stageWidth = stageWidth;
            this.stageHeight = stageHeight;
            this.cardHeightPx = cardHeightPx;
            this.hasHeaderAvatar = hasHeaderAvatar;
            this.hasBackBtn = hasBackBtn;
            this.topRightLabel = topRightLabel != null ? topRightLabel : "";
            this.bottomSlots = bottomSlots != null ? bottomSlots : Collections.emptyList();
            this.customBottomLabels = customBottomLabels != null ? customBottomLabels : Collections.emptyList();
            this.targetActivityRef = (targetActivity != null) ? new WeakReference<>(targetActivity) : null;
        }

        boolean isExpired() {
            return (SystemClock.uptimeMillis() - timestampMs) > SNAPSHOT_TTL_MS;
        }
    }

    static final class ActiveSnapshot {
        final LoginShellBase shell;
        final String fragmentClassName;
        final Snapshot snapshot;

        ActiveSnapshot(LoginShellBase shell, String fragmentClassName, Snapshot snapshot) {
            this.shell = shell;
            this.fragmentClassName = fragmentClassName;
            this.snapshot = snapshot;
        }
    }

    private static final class ActiveEntry {
        final WeakReference<Activity> activityRef;
        final WeakReference<Object> fragmentRef;
        final WeakReference<LoginShellBase> shellRef;
        final String fragmentClassName;

        ActiveEntry(Activity activity, Object fragment, LoginShellBase shell, String fragmentClassName) {
            this.activityRef = new WeakReference<>(activity);
            this.fragmentRef = new WeakReference<>(fragment);
            this.shellRef = new WeakReference<>(shell);
            this.fragmentClassName = fragmentClassName;
        }
    }

    private static final List<ActiveEntry> sActivePages = new ArrayList<>();

    private static Snapshot sPendingForwardSnap;
    private static boolean sSuppressNextOpenAnim = false;
    private static long sPendingForwardOpenTimeMs = 0L;
    private static WeakReference<Activity> sPreconfiguredActRef;

    private static Snapshot sPendingBackSnap;
    private static WeakReference<Activity> sSuppressCloseAnimActivityRef;
    private static long sSuppressCloseAnimTimeMs = 0L;

    private static volatile boolean sClearingLoginStack = false;
    private static volatile long sClearStackStartMs = 0L;

    private static final AtomicBoolean sWarmedUp = new AtomicBoolean(false);
    private static final AtomicBoolean sPreCreateCbRegistered = new AtomicBoolean(false);

    private LoginTransitionManager() {}

    public static synchronized void registerActiveShell(Activity activity, Object fragment, LoginShellBase shell) {
        if (activity == null || fragment == null || shell == null) return;
        LoginSceneRegistry.ensureBackdropResolverRegistered();
        ensurePreCreateCallbackRegistered(activity);
        pruneDeadEntries();
        String clsName = fragment.getClass().getName();
        Iterator<ActiveEntry> it = sActivePages.iterator();
        while (it.hasNext()) {
            ActiveEntry e = it.next();
            Activity a = e.activityRef.get();
            Object f = e.fragmentRef.get();
            if (a == activity || f == fragment) {
                it.remove();
            }
        }
        sActivePages.add(new ActiveEntry(activity, fragment, shell, clsName));
        warmUpTargetsAsync(activity.getClassLoader());
    }

    public static synchronized void unregisterActiveShell(Object fragment, LoginShellBase shell) {
        Iterator<ActiveEntry> it = sActivePages.iterator();
        while (it.hasNext()) {
            ActiveEntry e = it.next();
            Object f = e.fragmentRef.get();
            LoginShellBase s = e.shellRef.get();
            if (f == null || f == fragment || s == shell) {
                it.remove();
            }
        }
        pruneDeadEntries();
    }

    static synchronized ActiveSnapshot captureActiveLoginShell(Activity activity) {
        pruneDeadEntries();
        for (int i = sActivePages.size() - 1; i >= 0; i--) {
            ActiveEntry e = sActivePages.get(i);
            if (e.activityRef.get() == activity) {
                LoginShellBase shell = e.shellRef.get();
                if (shell != null && shell.mAttached) {
                    Snapshot snap = captureFromShell(shell, false, null);
                    if (snap != null) {
                        return new ActiveSnapshot(shell, e.fragmentClassName, snap);
                    }
                }
            }
        }
        return null;
    }

    static synchronized void postForwardSnapshot(Snapshot snap) {
        sPendingForwardSnap = snap;
    }

    static synchronized void clearPendingForwardSnapshot() {
        sPendingForwardSnap = null;
    }

    public static synchronized void onLoginStackClearBegin() {
        sClearingLoginStack = true;
        sClearStackStartMs = SystemClock.uptimeMillis();
        sPendingForwardSnap = null;
        sPendingBackSnap = null;
        sSuppressNextOpenAnim = false;
        sPreconfiguredActRef = null;
        sSuppressCloseAnimActivityRef = null;
        LoginInPlaceRouter.clearAll();
    }

    public static synchronized void onLoginStackClearEnd() {
        sClearingLoginStack = false;
        sClearStackStartMs = 0L;
    }

    static boolean isStackClearingActive() {
        if (!sClearingLoginStack) return false;
        if (SystemClock.uptimeMillis() - sClearStackStartMs > CLEAR_STACK_GUARD_MS) {
            sClearingLoginStack = false;
            return false;
        }
        return true;
    }

    public static synchronized void onBeforeStartActivity(Activity srcActivity, Intent intent) {
        sSuppressNextOpenAnim = false;
        sPreconfiguredActRef = null;
        if (srcActivity == null || intent == null || !CustomUiModule.isLoginUiActive() || isStackClearingActive()) {
            return;
        }
        if (!LoginSceneRegistry.isLoginHostActivity(srcActivity) || !isSupportedTargetIntent(intent)) {
            return;
        }
        ensurePreCreateCallbackRegistered(srcActivity);

        LoginShellBase srcShell = findShellForActivity(srcActivity);
        if (srcShell == null || !srcShell.mAttached) {
            return;
        }

        Snapshot snap = captureFromShell(srcShell, false, null);
        if (snap != null) {
            sPendingForwardSnap = snap;
            sSuppressNextOpenAnim = true;
            sPendingForwardOpenTimeMs = SystemClock.uptimeMillis();
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        }
    }

    @SuppressWarnings("deprecation")
    public static synchronized void onAfterStartActivity(Activity srcActivity, Intent intent) {
        if (srcActivity == null || !sSuppressNextOpenAnim) return;
        if (!CustomUiModule.isLoginUiActive() || isStackClearingActive()) {
            sSuppressNextOpenAnim = false;
            sPreconfiguredActRef = null;
            return;
        }
        if (LoginSceneRegistry.isLoginHostActivity(srcActivity) && isSupportedTargetIntent(intent)) {
            try {
                srcActivity.overridePendingTransition(0, 0);
            } catch (Throwable ignored) {}
        }
    }

    private static synchronized void onTargetActivityPreCreated(Activity targetActivity) {
        if (targetActivity == null || !sSuppressNextOpenAnim) return;
        boolean expired = (SystemClock.uptimeMillis() - sPendingForwardOpenTimeMs) > SNAPSHOT_TTL_MS;
        if (expired || !CustomUiModule.isLoginUiActive() || isStackClearingActive()) {
            return;
        }
        if (sPreconfiguredActRef != null && sPreconfiguredActRef.get() == targetActivity) {
            return;
        }
        if (LoginSceneRegistry.isLoginHostActivity(targetActivity) && isSupportedTargetIntent(targetActivity.getIntent())) {
            // 此阶段仅预置 Window 背景（不调用 getDecorView），避免早于 requestWindowFeature 抛异常
            preconfigureWindowBackground(targetActivity);
            sPreconfiguredActRef = new WeakReference<>(targetActivity);
        }
    }

    @SuppressWarnings("deprecation")
    public static synchronized void onActivityOpenAnimation(Activity targetActivity) {
        if (targetActivity == null || !sSuppressNextOpenAnim) return;
        boolean expired = (SystemClock.uptimeMillis() - sPendingForwardOpenTimeMs) > SNAPSHOT_TTL_MS;
        boolean bgAlreadySet = (sPreconfiguredActRef != null && sPreconfiguredActRef.get() == targetActivity);
        sSuppressNextOpenAnim = false;
        sPreconfiguredActRef = null;
        if (expired || !CustomUiModule.isLoginUiActive() || isStackClearingActive()) {
            return;
        }
        if (LoginSceneRegistry.isLoginHostActivity(targetActivity) && isSupportedTargetIntent(targetActivity.getIntent())) {
            try {
                targetActivity.overridePendingTransition(0, 0);
            } catch (Throwable ignored) {}
            preconfigureWindowVisuals(targetActivity, !bgAlreadySet);
        }
    }

    public static boolean onBeforeFinishActivity(Activity closingActivity) {
        if (closingActivity != null && LoginInPlaceRouter.tryPopBack(closingActivity)) {
            return true;
        }
        prepareCrossActivityFinish(closingActivity);
        return false;
    }

    private static synchronized void prepareCrossActivityFinish(Activity closingActivity) {
        sSuppressCloseAnimActivityRef = null;
        if (closingActivity == null || !CustomUiModule.isLoginUiActive() || isStackClearingActive()) {
            return;
        }
        if (!LoginSceneRegistry.isLoginHostActivity(closingActivity)) {
            return;
        }

        pruneDeadEntries();
        int curIdx = indexOfActivity(closingActivity);
        if (curIdx <= 0) {
            return;
        }

        ActiveEntry curEntry = sActivePages.get(curIdx);
        ActiveEntry prevEntry = sActivePages.get(curIdx - 1);
        Activity prevActivity = prevEntry.activityRef.get();
        LoginShellBase curShell = curEntry.shellRef.get();
        LoginShellBase prevShell = prevEntry.shellRef.get();

        if (prevActivity == null || prevActivity == closingActivity
                || prevActivity.isFinishing() || prevActivity.isDestroyed()
                || prevShell == null || !prevShell.mAttached
                || curShell == null || !curShell.mAttached) {
            return;
        }

        Snapshot backSnap = captureFromShell(curShell, true, prevActivity);
        if (backSnap != null) {
            sPendingBackSnap = backSnap;
            sSuppressCloseAnimActivityRef = new WeakReference<>(closingActivity);
            sSuppressCloseAnimTimeMs = SystemClock.uptimeMillis();
        }
    }

    @SuppressWarnings("deprecation")
    public static synchronized void onActivityCloseAnimation(Activity closingActivity) {
        if (closingActivity == null || sSuppressCloseAnimActivityRef == null) return;
        Activity marked = sSuppressCloseAnimActivityRef.get();
        boolean expired = (SystemClock.uptimeMillis() - sSuppressCloseAnimTimeMs) > SNAPSHOT_TTL_MS;
        sSuppressCloseAnimActivityRef = null;
        if (!expired && marked == closingActivity && CustomUiModule.isLoginUiActive() && !isStackClearingActive()) {
            try {
                closingActivity.overridePendingTransition(0, 0);
            } catch (Throwable ignored) {}
        }
    }

    static synchronized Snapshot consumeForwardSnapshot(Activity activity, Object fragment) {
        Snapshot snap = sPendingForwardSnap;
        if (snap == null) return null;
        sPendingForwardSnap = null;
        if (snap.isExpired() || !LoginSceneRegistry.isLoginHostActivity(activity)) {
            return null;
        }
        if (!CustomUiModule.isLoginUiActive() && !LoginInPlaceRouter.hasInheritedSysBars()) {
            return null;
        }
        if (fragment == null || !LoginSceneRegistry.isSupportedFragment(fragment.getClass().getName())) {
            return null;
        }
        return snap;
    }

    static synchronized Snapshot consumeBackSnapshot(Activity activity) {
        Snapshot snap = sPendingBackSnap;
        if (snap == null) return null;
        if (snap.isExpired()) {
            sPendingBackSnap = null;
            return null;
        }
        Activity target = (snap.targetActivityRef != null) ? snap.targetActivityRef.get() : null;
        if (target == activity) {
            sPendingBackSnap = null;
            return CustomUiModule.isLoginUiActive() ? snap : null;
        }
        return null;
    }

    public static synchronized void clearAll() {
        sPendingForwardSnap = null;
        sPendingBackSnap = null;
        sSuppressNextOpenAnim = false;
        sPreconfiguredActRef = null;
        sSuppressCloseAnimActivityRef = null;
    }

    public static synchronized boolean hasActiveShellForActivity(Activity activity) {
        if (activity == null) return false;
        return findShellForActivity(activity) != null;
    }

    private static void ensurePreCreateCallbackRegistered(Activity activity) {
        if (activity == null || !sPreCreateCbRegistered.compareAndSet(false, true)) return;
        Application app = activity.getApplication();
        if (app == null) {
            sPreCreateCbRegistered.set(false);
            return;
        }
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityPreCreated(Activity a, Bundle savedInstanceState) {
                onTargetActivityPreCreated(a);
            }

            @Override
            public void onActivityCreated(Activity a, Bundle savedInstanceState) {
                onTargetActivityPreCreated(a);
            }

            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityResumed(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle outState) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
    }

    private static void warmUpTargetsAsync(final ClassLoader cl) {
        if (cl == null || !sWarmedUp.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            String[] classes = new String[]{
                    LoginSceneRegistry.ACT_LOGIN_PUBLIC,
                    LoginSceneRegistry.FRAG_REG_PHONE,
                    LoginSceneRegistry.FRAG_LOGIN_HELP,
                    LoginSceneRegistry.FRAG_GATEWAY_REG
            };
            for (String clsName : classes) {
                try {
                    Class.forName(clsName, false, cl);
                } catch (Throwable ignored) {}
            }
        }, "ZzzUi-Warmup");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static void preconfigureWindowBackground(Activity activity) {
        try {
            UiTheme theme = ThemeManager.loadActiveTheme(activity);
            if (theme == null) return;
            Window window = activity.getWindow();
            if (window == null) return;
            int[] size = new int[2];
            UiDsl.getRealWindowSize(activity, null, size);
            boolean landscape = size[0] > size[1];
            ThemeBackdropCache.BackdropPair pair = ThemeBackdropCache.getLatest("login", landscape);
            if (pair != null && pair.fullBitmap != null && !pair.fullBitmap.isRecycled()) {
                window.setBackgroundDrawable(new CenterCropBitmapDrawable(
                        pair.fullBitmap, theme.scrimTopColor, theme.scrimBottomColor));
            } else {
                window.setBackgroundDrawable(UiDsl.verticalGradient(
                        theme.bgTopColor, theme.bgMidColor, theme.bgBottomColor));
            }
        } catch (Throwable ignored) {}
    }

    private static void preconfigureWindowVisuals(Activity activity, boolean applyBg) {
        try {
            UiTheme theme = ThemeManager.loadActiveTheme(activity);
            if (theme == null) return;

            SystemBarsHelper.applyTransparent(activity, !theme.isNight, null);
            if (!applyBg) return;

            Window window = activity.getWindow();
            if (window == null) return;
            int[] size = new int[2];
            UiDsl.getRealWindowSize(activity, activity, size);
            boolean landscape = size[0] > size[1];
            ThemeBackdropCache.BackdropPair pair = ThemeBackdropCache.getLatest("login", landscape);
            if (pair != null && pair.fullBitmap != null && !pair.fullBitmap.isRecycled()) {
                window.setBackgroundDrawable(new CenterCropBitmapDrawable(
                        pair.fullBitmap, theme.scrimTopColor, theme.scrimBottomColor));
            } else {
                window.setBackgroundDrawable(UiDsl.verticalGradient(
                        theme.bgTopColor, theme.bgMidColor, theme.bgBottomColor));
            }
        } catch (Throwable ignored) {}
    }

    private static Snapshot captureFromShell(LoginShellBase shell, boolean isBack, Activity targetActivity) {
        if (shell == null || shell.mCardContainer == null) return null;
        int cardH = shell.mCardContainer.getHeight();
        if (cardH <= 0) cardH = shell.mCardContainer.getMeasuredHeight();
        if (cardH <= 0) return null;

        int stageW = 0;
        int stageH = 0;
        if (shell.mBackdrop != null) {
            stageW = shell.mBackdrop.getWidth();
            stageH = shell.mBackdrop.getHeight();
        }

        boolean hasHeader = (shell.mHeaderView != null && shell.mHeaderView.getVisibility() == View.VISIBLE);
        boolean hasBackBtn = shell.hasTopBackButton();
        String rightLabel = shell.getTopRightLabel();
        List<LoginBottomBarView.SlotLayoutInfo> bottomSlots =
                (shell.mBottomBar != null && shell.mBottomBar.getVisibility() == View.VISIBLE)
                        ? shell.mBottomBar.snapshotSlots()
                        : Collections.emptyList();
        List<String> customBottomLabels = shell.snapshotCustomBottomLabels();

        return new Snapshot(isBack, stageW, stageH, cardH, hasHeader, hasBackBtn, rightLabel, bottomSlots, customBottomLabels, targetActivity);
    }

    private static LoginShellBase findShellForActivity(Activity activity) {
        pruneDeadEntries();
        for (int i = sActivePages.size() - 1; i >= 0; i--) {
            ActiveEntry e = sActivePages.get(i);
            if (e.activityRef.get() == activity) {
                return e.shellRef.get();
            }
        }
        return null;
    }

    private static int indexOfActivity(Activity activity) {
        for (int i = sActivePages.size() - 1; i >= 0; i--) {
            if (sActivePages.get(i).activityRef.get() == activity) {
                return i;
            }
        }
        return -1;
    }

    private static void pruneDeadEntries() {
        Iterator<ActiveEntry> it = sActivePages.iterator();
        while (it.hasNext()) {
            ActiveEntry e = it.next();
            Activity a = e.activityRef.get();
            LoginShellBase s = e.shellRef.get();
            if (a == null || a.isFinishing() || a.isDestroyed() || s == null || !s.mAttached) {
                it.remove();
            }
        }
    }

    private static boolean isSupportedTargetIntent(Intent intent) {
        if (intent == null) return false;
        String pubFrag = intent.getStringExtra(EXTRA_PUBLIC_FRAGMENT_CLASS);
        if (LoginSceneRegistry.isSupportedFragment(pubFrag)) {
            return true;
        }
        ComponentName cn = intent.getComponent();
        if (cn != null) {
            String targetName = cn.getClassName();
            if (LoginSceneRegistry.ACT_REG_UP_SMS.equals(targetName)) {
                return true;
            }
            if (LoginSceneRegistry.ACT_LOGIN.equals(targetName)) {
                return LoginSceneRegistry.isSupportedInPlaceType(intent.getIntExtra(EXTRA_LOGIN_FRAGMENT_TYPE, 0));
            }
        }
        return false;
    }

    private static final class CenterCropBitmapDrawable extends Drawable {
        private final Bitmap mBmp;
        private final int mScrimTop;
        private final int mScrimBottom;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint mScrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mDst = new RectF();
        private int mLastH = -1;

        CenterCropBitmapDrawable(Bitmap bmp, int scrimTop, int scrimBottom) {
            this.mBmp = bmp;
            this.mScrimTop = scrimTop;
            this.mScrimBottom = scrimBottom;
        }

        @Override
        public void draw(Canvas canvas) {
            if (mBmp == null || mBmp.isRecycled()) return;
            Rect b = getBounds();
            int vw = b.width();
            int vh = b.height();
            if (vw <= 0 || vh <= 0) return;
            float bw = mBmp.getWidth();
            float bh = mBmp.getHeight();
            if (bw <= 0 || bh <= 0) return;
            float scale = Math.max(vw / bw, vh / bh);
            float dw = bw * scale;
            float dh = bh * scale;
            float left = b.left + (vw - dw) * 0.5f;
            float top = b.top + (vh - dh) * 0.5f;
            mDst.set(left, top, left + dw, top + dh);
            canvas.drawBitmap(mBmp, null, mDst, mPaint);

            if (mLastH != vh) {
                mLastH = vh;
                mScrimPaint.setShader(new LinearGradient(
                        0f, b.top, 0f, b.bottom,
                        mScrimTop, mScrimBottom, Shader.TileMode.CLAMP));
            }
            canvas.drawRect(b, mScrimPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}