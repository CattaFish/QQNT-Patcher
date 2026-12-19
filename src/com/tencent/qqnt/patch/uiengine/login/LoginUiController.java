package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.view.View;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ThemeHelper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 登录与注册页 UI 生命周期调度器：
 * - 支持免重启热切换（开/关/换主题/日夜切换）
 * - 支持临时切回原版（单页逃生舱）
 * - 自动暂停/恢复 BaseLoginFragment 的 QUIPolarLightView 极光动画
 * - 为未重写 onResume/onDestroy 的子页补充宿主 Activity 生命周期监听，确保退回前页与热切 100% 同步
 */
public final class LoginUiController {

    private static final String TAG = "LoginUiCtrl";
    private static final int MAX_RETRY_FRAMES = 6;

    interface LoginRenderer {
        boolean attach(Object fragment, View rootView, Activity activity, UiTheme theme, Runnable onSwitchOriginal);
        void applyTheme(UiTheme theme);
        void onResume();
        void onPause();
        void detach();
    }

    private static final class PageState {
        WeakReference<View> rootViewRef;
        WeakReference<Activity> activityRef;
        LoginRenderer renderer;
        Application.ActivityLifecycleCallbacks hostLifecycleCb;
        boolean tempOriginalMode = false;
        int appliedThemeVersion = -1;
        boolean appliedNight = false;
        int retryCount = 0;
    }

    private static final Map<Object, PageState> sStates =
            Collections.synchronizedMap(new WeakHashMap<Object, PageState>());

    private LoginUiController() {}

    public static void onViewCreated(Object fragment) {
        if (fragment == null || !isSupportedFragment(fragment)) return;
        View rootView = resolveFragmentView(fragment);
        if (rootView == null) return;

        PageState st = getOrCreateState(fragment);
        detachIfViewRecreated(fragment, st, rootView);
        st.rootViewRef = new WeakReference<>(rootView);
        st.retryCount = 0;
        syncPage(fragment, st, true);
    }

    /**
     * 专供未重写 onViewCreated 的独立 Fragment（如注册与短信流程页）在 onCreateView 返回前直接挂载
     */
    public static void onFragmentCreateView(Object fragment, View rootView) {
        if (fragment == null || rootView == null || !isSupportedFragment(fragment)) return;
        PageState st = getOrCreateState(fragment);
        detachIfViewRecreated(fragment, st, rootView);
        st.rootViewRef = new WeakReference<>(rootView);
        st.retryCount = 0;
        syncPage(fragment, st, true);
    }

    public static void onResume(Object fragment) {
        if (fragment == null || !isSupportedFragment(fragment)) return;
        PageState st = sStates.get(fragment);
        if (st == null) {
            View v = resolveFragmentView(fragment);
            if (v == null) return;
            st = getOrCreateState(fragment);
            st.rootViewRef = new WeakReference<>(v);
        }
        syncPage(fragment, st, false);
    }

    public static void onPause(Object fragment) {
        if (fragment == null) return;
        PageState st = sStates.get(fragment);
        if (st != null && st.renderer != null) {
            try {
                st.renderer.onPause();
            } catch (Throwable ignored) {}
        }
    }

    public static void onThemeChanged(Object fragment) {
        if (fragment == null || !isSupportedFragment(fragment)) return;
        PageState st = sStates.get(fragment);
        if (st != null) {
            syncPage(fragment, st, false);
        }
    }

    public static void onDestroy(Object fragment) {
        if (fragment == null) return;
        Activity act = resolveFragmentActivity(fragment);
        if (act != null && (act.isFinishing() || act.isDestroyed())) {
            LoginInPlaceRouter.clearForActivity(act);
        }
        PageState st = sStates.remove(fragment);
        if (st != null) {
            unregisterHostWatcher(st);
            if (st.renderer != null) {
                LoginShellBase shell = (st.renderer instanceof LoginShellBase) ? (LoginShellBase) st.renderer : null;
                LoginTransitionManager.unregisterActiveShell(fragment, shell);
                try {
                    st.renderer.detach();
                } catch (Throwable ignored) {}
                st.renderer = null;
            }
        }
    }

    private static void detachIfViewRecreated(Object fragment, PageState st, View newRootView) {
        if (st == null || st.renderer == null) return;
        View oldView = (st.rootViewRef != null) ? st.rootViewRef.get() : null;
        if (oldView != newRootView) {
            LoginShellBase shell = (st.renderer instanceof LoginShellBase) ? (LoginShellBase) st.renderer : null;
            LoginTransitionManager.unregisterActiveShell(fragment, shell);
            try {
                st.renderer.detach();
            } catch (Throwable ignored) {}
            st.renderer = null;
        }
    }

    private static void syncPage(Object fragment, PageState st, boolean allowPostRetry) {
        View rootView = (st.rootViewRef != null) ? st.rootViewRef.get() : resolveFragmentView(fragment);
        if (rootView == null) return;

        boolean shouldEnable = CustomUiModule.isLoginUiActive() && !st.tempOriginalMode;

        if (!shouldEnable) {
            LoginTransitionManager.clearAll();
            if (st.renderer != null) {
                LoginShellBase shell = (st.renderer instanceof LoginShellBase) ? (LoginShellBase) st.renderer : null;
                LoginTransitionManager.unregisterActiveShell(fragment, shell);
                try {
                    st.renderer.detach();
                } catch (Throwable t) {
                    PLog.w(TAG, "恢复原版页面异常: " + t.getMessage());
                }
                st.renderer = null;
                setPolarLightPaused(fragment, false);
            }
            return;
        }

        Activity activity = resolveFragmentActivity(fragment);
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        ensureHostWatcher(fragment, st, activity);

        Context ctx = rootView.getContext();
        int curVer = ThemeManager.getVersion();
        boolean curNight = isNightSafe();

        if (st.renderer != null) {
            setPolarLightPaused(fragment, true);
            if (st.renderer instanceof LoginShellBase) {
                LoginTransitionManager.registerActiveShell(activity, fragment, (LoginShellBase) st.renderer);
            }
            if (st.appliedThemeVersion != curVer || st.appliedNight != curNight) {
                UiTheme theme = ThemeManager.loadActiveTheme(ctx);
                st.renderer.applyTheme(theme);
                st.appliedThemeVersion = curVer;
                st.appliedNight = curNight;
            }
            try {
                st.renderer.onResume();
            } catch (Throwable ignored) {}
            return;
        }

        LoginRenderer renderer = createRenderer(fragment);
        if (renderer == null) return;

        UiTheme theme = ThemeManager.loadActiveTheme(ctx);
        Runnable switchOriginal = () -> {
            st.tempOriginalMode = true;
            syncPage(fragment, st, false);
        };

        boolean ok = false;
        try {
            ok = renderer.attach(fragment, rootView, activity, theme, switchOriginal);
        } catch (Throwable t) {
            PLog.e(TAG, "挂载实验性界面异常，自动回退原版", t);
            try { renderer.detach(); } catch (Throwable ignored) {}
            ok = false;
        }

        if (ok) {
            st.renderer = renderer;
            st.appliedThemeVersion = curVer;
            st.appliedNight = curNight;
            if (renderer instanceof LoginShellBase) {
                LoginShellBase shell = (LoginShellBase) renderer;
                shell.setWindowFocusCallback(() -> syncPage(fragment, st, false));
                LoginTransitionManager.registerActiveShell(activity, fragment, shell);
            }
            setPolarLightPaused(fragment, true);
        } else if (allowPostRetry && st.retryCount < MAX_RETRY_FRAMES) {
            st.retryCount++;
            rootView.post(() -> {
                if (sStates.get(fragment) == st && st.renderer == null) {
                    syncPage(fragment, st, true);
                }
            });
        }
    }

    private static void ensureHostWatcher(Object fragment, PageState st, Activity activity) {
        if (st.hostLifecycleCb != null || activity == null) return;
        Application app = activity.getApplication();
        if (app == null) return;

        final WeakReference<Object> fragRef = new WeakReference<>(fragment);
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        st.activityRef = actRef;

        Application.ActivityLifecycleCallbacks cb = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override
            public void onActivityResumed(Activity a) {
                if (a != actRef.get()) return;
                Object frag = fragRef.get();
                if (frag == null) {
                    unregisterHostWatcher(st);
                    return;
                }
                PageState cur = sStates.get(frag);
                if (cur != null) {
                    syncPage(frag, cur, false);
                }
            }

            @Override
            public void onActivityPaused(Activity a) {
                if (a != actRef.get()) return;
                Object frag = fragRef.get();
                if (frag != null) onPause(frag);
            }

            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle outState) {}
            @Override
            public void onActivityDestroyed(Activity a) {
                if (a != actRef.get()) return;
                Object frag = fragRef.get();
                if (frag != null) {
                    onDestroy(frag);
                } else {
                    unregisterHostWatcher(st);
                }
            }
        };
        st.hostLifecycleCb = cb;
        app.registerActivityLifecycleCallbacks(cb);
    }

    private static void unregisterHostWatcher(PageState st) {
        if (st == null || st.hostLifecycleCb == null) return;
        Activity act = (st.activityRef != null) ? st.activityRef.get() : null;
        Application app = (act != null) ? act.getApplication() : null;
        if (app != null) {
            try {
                app.unregisterActivityLifecycleCallbacks(st.hostLifecycleCb);
            } catch (Throwable ignored) {}
        }
        st.hostLifecycleCb = null;
        st.activityRef = null;
    }

    private static PageState getOrCreateState(Object fragment) {
        PageState st = sStates.get(fragment);
        if (st == null) {
            st = new PageState();
            sStates.put(fragment, st);
        }
        return st;
    }

    private static boolean isSupportedFragment(Object fragment) {
        String name = fragment.getClass().getName();
        return name.endsWith(".LoginRegisterGuideFragment")
                || name.endsWith(".AccountLoginFragment")
                || name.endsWith(".ReLoginFragment")
                || name.endsWith(".PhoneNumLoginFragment")
                || name.endsWith(".GatewayLoginFragment")
                || name.endsWith(".RegisterPhoneNumFragment")
                || name.endsWith(".GatewayRegisterFragment")
                || name.endsWith(".RegisterNickAndPwdFragment")
                || name.endsWith(".RegisterFailedFragment")
                || name.endsWith(".SmsVerifyFirstPageFragment")
                || name.endsWith(".SmsVerifySecondPageFragment");
    }

    private static LoginRenderer createRenderer(Object fragment) {
        String name = fragment.getClass().getName();
        if (name.endsWith(".LoginRegisterGuideFragment")) {
            return new LoginRegisterGuideRenderer();
        }
        if (name.endsWith(".AccountLoginFragment")) {
            return new AccountLoginRenderer();
        }
        if (name.endsWith(".ReLoginFragment")) {
            return new ReLoginRenderer();
        }
        if (name.endsWith(".PhoneNumLoginFragment")) {
            return new PhoneNumLoginRenderer();
        }
        if (name.endsWith(".GatewayLoginFragment")) {
            return new GatewayLoginRenderer();
        }
        if (name.endsWith(".RegisterPhoneNumFragment")) {
            return new RegisterPhoneNumRenderer();
        }
        if (name.endsWith(".GatewayRegisterFragment")) {
            return new GatewayRegisterRenderer();
        }
        if (name.endsWith(".RegisterNickAndPwdFragment")) {
            return new RegisterNickAndPwdRenderer();
        }
        if (name.endsWith(".RegisterFailedFragment")) {
            return new RegisterFailedRenderer();
        }
        if (name.endsWith(".SmsVerifyFirstPageFragment")) {
            return new SmsVerifyFirstPageRenderer();
        }
        if (name.endsWith(".SmsVerifySecondPageFragment")) {
            return new SmsVerifySecondPageRenderer();
        }
        return null;
    }

    private static void setPolarLightPaused(Object fragment, boolean pause) {
        try {
            View polarView = null;
            for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (Field f : cur.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (f.getType().getName().endsWith("QUIPolarLightView")) {
                        f.setAccessible(true);
                        Object v = f.get(fragment);
                        if (v instanceof View) {
                            polarView = (View) v;
                            break;
                        }
                    }
                }
                if (polarView != null) break;
            }
            if (polarView == null) return;

            if (pause) {
                polarView.setVisibility(View.GONE);
                try {
                    polarView.getClass().getMethod("stopAnimation").invoke(polarView);
                } catch (Throwable ignored) {}
            } else {
                polarView.setVisibility(View.VISIBLE);
                try {
                    polarView.getClass().getMethod("r").invoke(polarView);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static Activity resolveFragmentActivity(Object fragment) {
        try {
            Method m = fragment.getClass().getMethod("getActivity");
            Object res = m.invoke(fragment);
            return (res instanceof Activity) ? (Activity) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static View resolveFragmentView(Object fragment) {
        try {
            Method m = fragment.getClass().getMethod("getView");
            Object res = m.invoke(fragment);
            return (res instanceof View) ? (View) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isNightSafe() {
        try {
            return ThemeHelper.isNightMode();
        } catch (Throwable ignored) {
            return false;
        }
    }
}