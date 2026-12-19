package com.tencent.qqnt.patch.util;

import com.tencent.qqnt.patch.AppContext;

import java.lang.reflect.Method;

public class ThemeHelper {

    private static volatile Method sVasIsNightMethod;
    private static volatile Method sQqThemeIsNightMethod;
    private static volatile Method sLegacyIsNightMethod;

    public static boolean isNightMode() {
        // 1. QQNT 主路径：vas.theme.api.ThemeUtil.isNowThemeIsNight(runtime, false, null)
        try {
            Method m = sVasIsNightMethod;
            if (m == null) {
                Class<?> clz = Class.forName("com.tencent.mobileqq.vas.theme.api.ThemeUtil");
                Class<?> runtimeClz = Class.forName("mqq.app.AppRuntime");
                m = clz.getMethod("isNowThemeIsNight", runtimeClz, boolean.class, String.class);
                sVasIsNightMethod = m;
            }
            Object result = m.invoke(null, AppContext.getAppRuntime(), false, null);
            if (result instanceof Boolean) {
                return (Boolean) result;
            }
        } catch (Throwable ignored) {}

        // 2. 备用路径：QQTheme.isNowThemeIsNight()
        try {
            Method m = sQqThemeIsNightMethod;
            if (m == null) {
                Class<?> clz = Class.forName("com.tencent.mobileqq.utils.QQTheme");
                m = clz.getMethod("isNowThemeIsNight");
                sQqThemeIsNightMethod = m;
            }
            Object result = m.invoke(null);
            if (result instanceof Boolean) {
                return (Boolean) result;
            }
        } catch (Throwable ignored) {}

        // 3. 老版本兼容路径
        try {
            Method m = sLegacyIsNightMethod;
            if (m == null) {
                Class<?> clz = Class.forName("com.tencent.mobileqq.theme.ThemeUtil");
                Class<?> runtimeClz = Class.forName("mqq.app.AppRuntime");
                m = clz.getMethod("isNowThemeIsNight", runtimeClz, boolean.class, String.class);
                sLegacyIsNightMethod = m;
            }
            Object result = m.invoke(null, AppContext.getAppRuntime(), false, null);
            if (result instanceof Boolean) {
                return (Boolean) result;
            }
        } catch (Throwable ignored) {}

        // 仅依据 QQ 内部主题状态，不回退系统深色模式
        return false;
    }
}