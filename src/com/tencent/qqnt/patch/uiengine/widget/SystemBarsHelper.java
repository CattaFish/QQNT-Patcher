package com.tencent.qqnt.patch.uiengine.widget;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

/**
 * 透明沉浸系统栏助手：
 * - 严格幂等控制：若当前颜色与 flags 已符合目标状态，不再重复调用 setSystemUiVisibility / requestApplyInsets，
 *   避免首帧 performTraversals 期间触发二次 relayoutWindow 导致黑帧闪烁
 */
public final class SystemBarsHelper {

    public static final class Snapshot {
        int navBarColor = Color.BLACK;
        int statusBarColor = Color.TRANSPARENT;
        int sysUiFlags = 0;
        boolean navContrastEnforced = true;
    }

    private SystemBarsHelper() {}

    @SuppressWarnings("deprecation")
    public static Snapshot applyTransparent(Activity activity, boolean useDarkIcons, Snapshot existing) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return existing;
        try {
            Window window = activity.getWindow();
            if (window == null) return existing;
            View decor = window.getDecorView();

            Snapshot snap = existing;
            if (snap == null) {
                snap = new Snapshot();
                snap.navBarColor = window.getNavigationBarColor();
                snap.statusBarColor = window.getStatusBarColor();
                snap.sysUiFlags = decor.getSystemUiVisibility();
                if (Build.VERSION.SDK_INT >= 29) {
                    snap.navContrastEnforced = window.isNavigationBarContrastEnforced();
                }
            }

            int winFlags = window.getAttributes().flags;
            if ((winFlags & WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) == 0
                    || (winFlags & WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION) != 0
                    || (winFlags & WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS) != 0) {
                window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
                window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            }
            if (window.getNavigationBarColor() != Color.TRANSPARENT) {
                window.setNavigationBarColor(Color.TRANSPARENT);
            }
            if (window.getStatusBarColor() != Color.TRANSPARENT) {
                window.setStatusBarColor(Color.TRANSPARENT);
            }

            if (Build.VERSION.SDK_INT >= 29) {
                if (window.isNavigationBarContrastEnforced()) {
                    window.setNavigationBarContrastEnforced(false);
                }
                if (window.isStatusBarContrastEnforced()) {
                    window.setStatusBarContrastEnforced(false);
                }
            }

            int curFlags = decor.getSystemUiVisibility();
            int desiredFlags = curFlags
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;

            if (Build.VERSION.SDK_INT >= 23) {
                if (useDarkIcons) desiredFlags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                else desiredFlags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                if (useDarkIcons) desiredFlags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                else desiredFlags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            if (desiredFlags != curFlags) {
                decor.setSystemUiVisibility(desiredFlags);
                decor.requestApplyInsets();
            }
            return snap;
        } catch (Throwable ignored) {
            return existing;
        }
    }

    @SuppressWarnings("deprecation")
    public static void restore(Activity activity, Snapshot snap) {
        if (snap == null || activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            Window window = activity.getWindow();
            if (window == null) return;
            window.setNavigationBarColor(snap.navBarColor);
            window.setStatusBarColor(snap.statusBarColor);
            if (Build.VERSION.SDK_INT >= 29) {
                window.setNavigationBarContrastEnforced(snap.navContrastEnforced);
            }
            window.getDecorView().setSystemUiVisibility(snap.sysUiFlags);
            window.getDecorView().requestApplyInsets();
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    public static void applyTransparentDialogWindow(Dialog dialog, boolean isNight) {
        if (dialog == null) return;
        Window window = dialog.getWindow();
        if (window == null) return;
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
            window.setNavigationBarColor(Color.TRANSPARENT);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setDimAmount(isNight ? 0.14f : 0.06f);
            if (Build.VERSION.SDK_INT >= 29) {
                window.setNavigationBarContrastEnforced(false);
                window.setStatusBarContrastEnforced(false);
            }
            View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (Build.VERSION.SDK_INT >= 26) {
                if (!isNight) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        } catch (Throwable ignored) {}
    }
}