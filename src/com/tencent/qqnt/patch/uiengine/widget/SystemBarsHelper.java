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
 * 统一管理 Activity 与半屏 Dialog 的状态栏/三大金刚透明化及无损快照还原。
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

            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            window.setNavigationBarColor(Color.TRANSPARENT);
            window.setStatusBarColor(Color.TRANSPARENT);

            if (Build.VERSION.SDK_INT >= 29) {
                window.setNavigationBarContrastEnforced(false);
                window.setStatusBarContrastEnforced(false);
            }

            int flags = decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;

            if (Build.VERSION.SDK_INT >= 23) {
                if (useDarkIcons) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (useDarkIcons) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
            decor.requestApplyInsets();
            return snap;
        } catch (Throwable ignored) {
            return existing;
        }
    }

    @SuppressWarnings("deprecation")
    public static void restore(Activity activity, Snapshot snap) {
        if (snap == null || activity == null || activity.isDestroyed()) return;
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
            window.setDimAmount(isNight ? 0.30f : 0.22f);
            if (Build.VERSION.SDK_INT >= 29) {
                window.setNavigationBarContrastEnforced(false);
                window.setStatusBarContrastEnforced(false);
            }
            View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (!isNight) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        } catch (Throwable ignored) {}
    }
}