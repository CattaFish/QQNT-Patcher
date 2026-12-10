package com.tencent.qqnt.patch.modules.chat.emotion;

import android.app.Activity;
import android.text.TextUtils;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.modules.chat.EmotionSaveModule;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 表情保存模块公共反射与运行时查询辅助类
 */
public final class EmotionReflect {

    private static final String TAG = EmotionSaveModule.TAG;

    private EmotionReflect() {}

    public static Field findFieldRecursive(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    public static Object readObjectField(Object target, String name) {
        if (target == null) return null;
        try {
            Field f = findFieldRecursive(target.getClass(), name);
            if (f != null) {
                return f.get(target);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static String readStringField(Object target, String name) {
        Object v = readObjectField(target, name);
        return v instanceof String ? (String) v : null;
    }

    public static int readIntField(Object target, String name, int defVal) {
        Object v = readObjectField(target, name);
        return v instanceof Number ? ((Number) v).intValue() : defVal;
    }

    public static long readLongField(Object target, String name, long defVal) {
        Object v = readObjectField(target, name);
        return v instanceof Number ? ((Number) v).longValue() : defVal;
    }

    public static boolean readBooleanField(Object target, String name) {
        Object v = readObjectField(target, name);
        return v instanceof Boolean && (Boolean) v;
    }

    public static void setFieldValue(Object target, String name, Object val) {
        if (target == null) return;
        try {
            Field f = findFieldRecursive(target.getClass(), name);
            if (f != null) {
                f.set(target, val);
            }
        } catch (Throwable ignored) {}
    }

    public static String readStringFieldOrGetter(Object target, String fieldName, String getterName) {
        String val = invokeNoArgString(target, getterName);
        if (!TextUtils.isEmpty(val)) {
            return val;
        }
        String fieldVal = readStringField(target, fieldName);
        return !TextUtils.isEmpty(fieldVal) ? fieldVal : null;
    }

    public static String invokeNoArgString(Object target, String methodName) {
        if (target == null || methodName == null) return null;
        try {
            Method m = target.getClass().getMethod(methodName);
            Object res = m.invoke(target);
            return (res instanceof String) ? (String) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean invokeBooleanNoArg(Object target, String methodName) {
        if (target == null || methodName == null) return false;
        try {
            Method m = target.getClass().getMethod(methodName);
            Object res = m.invoke(target);
            return res instanceof Boolean && (Boolean) res;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Object findFieldValueByTypeName(Object obj, String simpleTypeName) {
        if (obj == null || simpleTypeName == null) return null;
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        if (f.getType().getSimpleName().equals(simpleTypeName)) {
                            f.setAccessible(true);
                            return f.get(obj);
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public static Object readStaticFieldByTypeSuffix(String className, String typeSuffix) {
        try {
            Class<?> cls = Class.forName(className);
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType().getName().endsWith(typeSuffix)) {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v != null) return v;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean isSubclassOfName(Class<?> cls, String superName) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            if (superName.equals(c.getName())) return true;
        }
        return false;
    }

    public static boolean isInstanceOfName(Object obj, String ifaceName) {
        if (obj == null || ifaceName == null) return false;
        try {
            return Class.forName(ifaceName).isInstance(obj);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean hasMethodReturningType(Class<?> cls, String targetTypeName) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Method m : c.getDeclaredMethods()) {
                    try {
                        if (m.getParameterTypes().length == 0
                                && targetTypeName.equals(m.getReturnType().getName())) {
                            return true;
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    public static Activity resolveActivity(Object host) {
        if (host != null) {
            for (String mName : new String[]{"getActivity", "getBaseActivity"}) {
                try {
                    Method m = host.getClass().getMethod(mName);
                    Object res = m.invoke(host);
                    if (res instanceof Activity) {
                        return (Activity) res;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return AppContext.getCurrentActivity();
    }

    public static Object resolveAppRuntime() {
        Object runtime = AppContext.getAppRuntime();
        if (runtime != null) return runtime;
        try {
            Class<?> mobileQQClz = Class.forName("mqq.app.MobileQQ");
            Object mobileQQ = mobileQQClz.getMethod("getMobileQQ").invoke(null);
            if (mobileQQ != null) {
                return mobileQQ.getClass().getMethod("waitAppRuntime").invoke(mobileQQ);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static Object invokeGetRuntimeService(Object runtime, Class<?> svcCls) {
        if (runtime == null || svcCls == null) return null;
        try {
            Method m = runtime.getClass().getMethod("getRuntimeService", Class.class, String.class);
            return m.invoke(runtime, svcCls, "");
        } catch (Throwable ignored) {}
        try {
            Method m = runtime.getClass().getMethod("getRuntimeService", Class.class);
            return m.invoke(runtime, svcCls);
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean invokeKotlinFunction0(Object fn) {
        if (fn == null) return false;
        try {
            Method m = fn.getClass().getMethod("invoke");
            m.setAccessible(true);
            m.invoke(fn);
            return true;
        } catch (Throwable t) {
            PLog.w(TAG, "调用 Kotlin Function0 失败: " + t.getMessage());
            return false;
        }
    }

    public static void invokeKotlinFunction0OnMain(final Object fn) {
        if (fn == null) return;
        AppContext.runOnUIThread(() -> invokeKotlinFunction0(fn));
    }

    public static boolean isFrameworkObject(Object obj) {
        if (obj == null) return true;
        Class<?> cls = obj.getClass();
        if (cls.isPrimitive() || cls.isArray() || cls.isEnum()) return true;
        String name = cls.getName();
        return name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("android.")
                || name.startsWith("androidx.")
                || name.startsWith("kotlin.")
                || name.startsWith("dalvik.")
                || name.startsWith("sun.");
    }

    public static List<Object> collectGraphObjects(Object root, int maxDepth) {
        List<Object> collected = new ArrayList<>();
        if (root == null) return collected;
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Object> frontier = new ArrayList<>();
        visited.add(root);
        frontier.add(root);
        collected.add(root);

        for (int d = 0; d < maxDepth && !frontier.isEmpty(); d++) {
            List<Object> nextFrontier = new ArrayList<>();
            for (Object cur : frontier) {
                for (Class<?> c = cur.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    String cName = c.getName();
                    if (cName.startsWith("java.") || cName.startsWith("android.")
                            || cName.startsWith("androidx.") || cName.startsWith("kotlin.")
                            || cName.startsWith("dalvik.") || cName.startsWith("sun.")
                            || cName.startsWith("com.tencent.mobileqq.qfix.")
                            || cName.startsWith("com.tencent.mobileqq.sharepanel.launcher.ipc.")) {
                        continue;
                    }
                    try {
                        for (Field f : c.getDeclaredFields()) {
                            try {
                                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                                f.setAccessible(true);
                                Object val = f.get(cur);
                                if (val == null || isFrameworkObject(val)) continue;
                                if (visited.add(val)) {
                                    collected.add(val);
                                    nextFrontier.add(val);
                                }
                            } catch (Throwable ignored) {}
                        }
                    } catch (Throwable ignored) {}
                }
            }
            frontier = nextFrontier;
        }
        return collected;
    }

    public static String firstNonEmpty(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (!TextUtils.isEmpty(v)) return v;
        }
        return null;
    }

    public static String extractKvToken(String text, String prefix) {
        if (TextUtils.isEmpty(text)) return null;
        int idx = text.indexOf(prefix);
        if (idx < 0) return null;
        int start = idx + prefix.length();
        int end = text.indexOf(',', start);
        int close = text.indexOf(')', start);
        if (end < 0 || (close >= 0 && close < end)) {
            end = close;
        }
        if (end < 0) end = text.length();
        String val = text.substring(start, end).trim();
        return "null".equals(val) || val.isEmpty() ? null : val;
    }

    public static byte[] hexStringToBytes(String hex) {
        if (hex == null) return new byte[0];
        String s = hex.trim();
        int len = s.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i + 1 < len; i += 2) {
            out[i / 2] = (byte) ((Character.digit(s.charAt(i), 16) << 4)
                    + Character.digit(s.charAt(i + 1), 16));
        }
        return out;
    }

    public static Object defaultValueForType(Class<?> type) {
        if (type == null || !type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == char.class) return (char) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}