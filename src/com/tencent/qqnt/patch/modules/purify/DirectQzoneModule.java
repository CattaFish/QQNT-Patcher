package com.tencent.qqnt.patch.modules.purify;

import android.app.Activity;
import android.content.Context;

import com.tencent.mobileqq.qroute.QRoute;
import com.tencent.mobileqq.qroute.QRouteApi;
import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.PatchBridge;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ToastHelper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

public class DirectQzoneModule implements IPatchModule {

    private static final String TAG = "DirectQzone";
    public static final String FEATURE_ID = "direct_qzone";

    private static final String CLS_SIMPLE_UI_UTIL = "com.tencent.mobileqq.simpleui.SimpleUIUtil";
    private static final String CLS_FRAME_FRAGMENT = "com.tencent.mobileqq.app.FrameFragment";
    private static final String CLS_TAB_FRAME_CONTROLLER = "com.tencent.mobileqq.activity.home.ITabFrameController";
    private static final String CLS_QZONE_PAGE_API = "com.tencent.qzonehub.api.IQZonePageApi";
    private static final String CLS_QZONE_LOGIN_DATA = "com.qzone.common.account.LoginData";

    private static volatile WeakReference<Object> sFrameFragmentRef = null;
    private static volatile boolean sShowingQzoneFrame = false;

    private static volatile boolean sElderModeLookedUp = false;
    private static volatile Method sElderModeMethod = null;

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "动态页直达空间";
    }

    @Override
    public String getSubName() {
        return "点击底部动态直接显示 QQ 空间页";
    }

    @Override
    public String getCategory() {
        return CATEGORY_PURIFY;
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    @Override
    public int getOrder() {
        return 13;
    }

    @Override
    public void setEnabled(boolean enabled) {
        IPatchModule.super.setEnabled(enabled);
        triggerHotRefresh(enabled, true);
    }

    @Override
    public void onConfigReload() {
        triggerHotRefresh(isEnabled(), false);
    }

    public static boolean isModuleActive() {
        return PatchBridge.isEnabled(FEATURE_ID);
    }

    /**
     * 在 QZoneApiProxyImpl->needShowQzoneFrame 入口判定是否直接放行。
     * 开启本模块且上下文与运行时非空时直接返回 true，兼容平板与强制平板模式。
     */
    public static boolean shouldForceShowQzoneFrame(Object context, Object appRuntime) {
        return isModuleActive() && context != null && appRuntime != null;
    }

    /**
     * 过滤底栏 QZONE/LEBA 业务切换中的平板分栏拦截。
     * 开启本模块时返回 false（不拦截），关闭时透传宿主原值。
     */
    public static boolean filterSplitViewBlock(boolean isSplitViewMode) {
        if (isModuleActive()) {
            return false;
        }
        return isSplitViewMode;
    }

    /**
     * 修正底部“动态”Tab 红点聚合模式。
     * 开启直达空间时强制仅聚合 QQ 空间未读红点与数字，避免普通模式下动态天书红点污染。
     */
    public static boolean overrideOnlyShowQzoneRedDot(boolean original) {
        if (original) {
            return true;
        }
        return isModuleActive();
    }

    /**
     * 由 LebaUIStyleSettingApiImpl->setFrameFragment 调用，缓存主界面 FrameFragment 弱引用。
     */
    public static void onFrameFragmentAttached(Object frameFragment) {
        if (frameFragment != null) {
            sFrameFragmentRef = new WeakReference<>(frameFragment);
        }
    }

    /**
     * 由 LebaUIStyleSettingApiImpl->setNeedShowQZoneFrame 调用，同步底栏实际挂载态。
     */
    public static void onQzoneFrameStateChanged(boolean showing) {
        sShowingQzoneFrame = showing;
    }

    /**
     * 拦截 LebaUIStyleSettingApiImpl->openStyleSetting，在开启本模块时直接跳转至 QQ 空间设置页。
     */
    public static boolean handleOpenStyleSetting(Object activityObj, String routeClassName, String routeMethodName) {
        if (!isModuleActive() || !(activityObj instanceof Context)) {
            return false;
        }
        if (routeClassName == null || routeClassName.isEmpty()
                || routeMethodName == null || routeMethodName.isEmpty()) {
            return false;
        }

        Context context = (Context) activityObj;
        ClassLoader cl = context.getClassLoader();
        long uin = resolveCurrentUin(cl);
        if (uin <= 0L) {
            PLog.w(TAG, "未获取到当前账号 UIN，跳过空间设置重定向");
            return false;
        }

        try {
            Class<?> routeCls = loadHostClass(routeClassName, cl);
            if (routeCls == null) {
                PLog.w(TAG, "未找到空间设置路由类: " + routeClassName);
                return false;
            }

            Constructor<?> ctor = routeCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object router = ctor.newInstance();

            Method method = routeCls.getMethod(routeMethodName, Context.class, long.class);
            method.setAccessible(true);
            method.invoke(router, context, Long.valueOf(uin));
            PLog.i(TAG, "已将右上角设置按钮路由至 QQ 空间设置");
            return true;
        } catch (Throwable t) {
            PLog.w(TAG, "跳转 QQ 空间设置失败: " + t.getMessage());
            return false;
        }
    }

    private static long resolveCurrentUin(ClassLoader cl) {
        try {
            String uinStr = AppContext.getCurrentUin();
            if (uinStr != null) {
                String trimmed = uinStr.trim();
                if (!trimmed.isEmpty()) {
                    long parsed = Long.parseLong(trimmed);
                    if (parsed > 0L) {
                        return parsed;
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> loginDataCls = loadHostClass(CLS_QZONE_LOGIN_DATA, cl);
            if (loginDataCls != null) {
                Method getInstance = loginDataCls.getMethod("getInstance");
                Object loginData = getInstance.invoke(null);
                if (loginData != null) {
                    Method getUin = loginDataCls.getMethod("getUin");
                    Object val = getUin.invoke(loginData);
                    if (val instanceof Long) {
                        long parsed = ((Long) val).longValue();
                        if (parsed > 0L) {
                            return parsed;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "通过 LoginData 获取 UIN 失败: " + t.getMessage());
        }
        return 0L;
    }

    private static void triggerHotRefresh(final boolean enabled, final boolean showToast) {
        AppContext.runOnUIThread(new Runnable() {
            @Override
            public void run() {
                Object frameFragment = (sFrameFragmentRef != null) ? sFrameFragmentRef.get() : null;
                if (frameFragment == null) {
                    PLog.i(TAG, "FrameFragment 尚未挂载，等待重启 QQ 后生效");
                    if (showToast) {
                        showHintToast("已保存设置，重启 QQ 后生效");
                    }
                    return;
                }

                try {
                    ClassLoader cl = frameFragment.getClass().getClassLoader();
                    Class<?> tabCtrlCls = loadHostClass(CLS_TAB_FRAME_CONTROLLER, cl);
                    Class<?> frameFragCls = loadHostClass(CLS_FRAME_FRAGMENT, cl);
                    if (tabCtrlCls == null || frameFragCls == null) {
                        if (showToast) {
                            showHintToast("已保存设置，重启 QQ 后生效");
                        }
                        return;
                    }

                    Object tabController = QRoute.api(tabCtrlCls.asSubclass(QRouteApi.class));
                    if (tabController == null) {
                        if (showToast) {
                            showHintToast("已保存设置，重启 QQ 后生效");
                        }
                        return;
                    }

                    Method setFrames = tabCtrlCls.getMethod("setFrames", frameFragCls, boolean.class, int.class);
                    setFrames.invoke(tabController, frameFragment, Boolean.FALSE, Integer.valueOf(3));
                    notifyQzoneLebaStyleChange(cl, enabled ? 2 : 1);

                    PLog.i(TAG, "底栏热切换完成: enabled=" + enabled + ", showingQzoneFrame=" + sShowingQzoneFrame);
                    if (!showToast) {
                        return;
                    }

                    if (enabled) {
                        if (sShowingQzoneFrame) {
                            showHintToast("已切换为动态页直达空间");
                        } else {
                            showHintToast("已保存设置，重启 QQ 后生效");
                        }
                    } else {
                        if (!sShowingQzoneFrame) {
                            showHintToast("已恢复原生动态页");
                        } else if (invokeOriginalIsNowElderMode()) {
                            showHintToast("已关闭模块，当前关怀模式仍保持空间直达");
                        } else {
                            showHintToast("已保存设置，重启 QQ 后生效");
                        }
                    }
                } catch (Throwable t) {
                    PLog.w(TAG, "热切换动态页模式异常，降级为重启生效: " + t.getMessage());
                    if (showToast) {
                        showHintToast("已保存设置，重启 QQ 后生效");
                    }
                }
            }
        });
    }

    private static void notifyQzoneLebaStyleChange(ClassLoader cl, int styleType) {
        try {
            Class<?> pageApiCls = loadHostClass(CLS_QZONE_PAGE_API, cl);
            if (pageApiCls == null) {
                return;
            }
            Object pageApi = QRoute.api(pageApiCls.asSubclass(QRouteApi.class));
            if (pageApi == null) {
                return;
            }
            Method onStyleChange = pageApiCls.getMethod("onLebaStyleChange", int.class);
            onStyleChange.invoke(pageApi, Integer.valueOf(styleType));
        } catch (Throwable t) {
            PLog.d(TAG, "通知空间样式变更跳过: " + t.getMessage());
        }
    }

    private static boolean invokeOriginalIsNowElderMode() {
        if (!sElderModeLookedUp) {
            sElderModeLookedUp = true;
            try {
                Class<?> cls = loadHostClass(CLS_SIMPLE_UI_UTIL, null);
                if (cls != null) {
                    Method m = cls.getMethod("isNowElderMode");
                    m.setAccessible(true);
                    sElderModeMethod = m;
                }
            } catch (Throwable t) {
                PLog.w(TAG, "解析 SimpleUIUtil.isNowElderMode 失败: " + t.getMessage());
            }
        }

        Method m = sElderModeMethod;
        if (m == null) {
            return false;
        }
        try {
            Object res = m.invoke(null);
            return (res instanceof Boolean) && ((Boolean) res).booleanValue();
        } catch (Throwable t) {
            return false;
        }
    }

    private static Class<?> loadHostClass(String className, ClassLoader preferredLoader) {
        if (preferredLoader != null) {
            try {
                return Class.forName(className, false, preferredLoader);
            } catch (Throwable ignored) {}
        }
        try {
            Context ctx = AppContext.get();
            if (ctx != null && ctx.getClassLoader() != null) {
                return Class.forName(className, false, ctx.getClassLoader());
            }
        } catch (Throwable ignored) {}
        try {
            return Class.forName(className);
        } catch (Throwable ignored) {}
        return null;
    }

    private static void showHintToast(String text) {
        Activity act = AppContext.getCurrentActivity();
        Context ctx = (act != null && !act.isFinishing() && !act.isDestroyed()) ? act : AppContext.get();
        if (ctx != null) {
            ToastHelper.show(ctx, text);
        }
    }
}