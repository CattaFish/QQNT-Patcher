package com.tencent.qqnt.patch.modules.misc.storage;

import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.UserHandle;
import android.os.storage.StorageManager;

import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.OfficialStats;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistSnapshot;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class StorageOfficialReader {

    private static final String TAG = StorageModels.TAG;

    private StorageOfficialReader() {}

    static void readOsAndDiskStats(Context ctx, OfficialStats out) {
        try {
            StatFs statFs = new StatFs(Environment.getDataDirectory().getPath());
            out.diskTotalBytes = statFs.getTotalBytes();
            out.diskFreeBytes = statFs.getAvailableBytes();
        } catch (Throwable t) {
            PLog.w(TAG, "读取 StatFs 失败: " + t.getMessage());
        }

        if (Build.VERSION.SDK_INT < 26) {
            out.osStatsOk = false;
            out.osError = "系统版本低于 Android 8.0";
            return;
        }
        try {
            StorageStatsManager ssm = (StorageStatsManager) ctx.getSystemService(Context.STORAGE_STATS_SERVICE);
            if (ssm == null) {
                out.osStatsOk = false;
                out.osError = "StorageStatsManager 为空";
                return;
            }
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(ctx.getPackageName(), 0);
            UserHandle user = UserHandle.getUserHandleForUid(ai.uid);
            StorageStats stats = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, user);
            out.osAppBytes = stats.getAppBytes();
            out.osDataBytes = stats.getDataBytes();
            out.osCacheBytes = stats.getCacheBytes();
            out.osStatsOk = true;
        } catch (Throwable t) {
            out.osStatsOk = false;
            out.osError = t.getClass().getSimpleName() + ": " + StorageModels.safeString(t.getMessage());
            PLog.w(TAG, "读取 StorageStatsManager 失败: " + out.osError);
        }
    }

    /**
     * 只读读取已初始化的 NTScanSpaceManager 单例中的 bd，避免触发构造监听副作用。
     * 优先解析 bd.toString() 明文字段，避免不同 QQ 版本 R8 单字母混淆偏移。
     */
    static void readOfficialBdIfInitialized(Context ctx, OfficialStats out) {
        try {
            ClassLoader cl = resolveHostClassLoader(ctx);
            Class<?> mgrCls = Class.forName("com.tencent.mobileqq.app.message.messageclean.NTScanSpaceManager", false, cl);

            Object instance = findStaticSingleton(mgrCls, "A");
            if (instance == null) {
                out.bdInitialized = false;
                out.bdNote = "未打开 QQ 存储空间页，暂未获取到官方数据";
                return;
            }

            Object bd = findBdObject(mgrCls, instance);
            if (bd == null) {
                out.bdInitialized = false;
                out.bdNote = "未获取到 bd 统计对象";
                return;
            }

            String raw = String.valueOf(bd);
            out.bdRaw = raw;
            if (raw.startsWith("StorageSize(") && raw.contains("qqTotalSize=")) {
                out.bdParsedByToString = true;
                out.bdDeviceTotal = parseLongKey(raw, "deviceTotalSize");
                out.bdDeviceAvail = parseLongKey(raw, "deviceAvailableSize");
                out.bdQqTotal = parseLongKey(raw, "qqTotalSize");
                out.bdChatRecord = parseLongKey(raw, "chatRecordSize");
                out.bdChatText = parseLongKey(raw, "chatRecordTextSize");
                out.bdChatFile = parseLongKey(raw, "chatFileSize");
                out.bdZootopia = parseLongKey(raw, "zootopiaSize");
                out.bdMinigame = parseLongKey(raw, "minigameSize");
                out.bdCache = parseLongKey(raw, "cacheSize");
                out.bdChatAndFile = parseLongKey(raw, "chatAndFileSize");
                out.bdOtherData = parseLongKey(raw, "otherDataSize");
                out.bdAppSize = out.osStatsOk ? out.osAppBytes : invokeLongNoArg(bd.getClass(), bd, "k");
            } else {
                Class<?> bdCls = bd.getClass();
                out.bdDeviceTotal = invokeLongNoArg(bdCls, bd, "f");
                out.bdDeviceAvail = invokeLongNoArg(bdCls, bd, "e");
                out.bdQqTotal = invokeLongNoArg(bdCls, bd, "l");
                out.bdAppSize = out.osStatsOk ? out.osAppBytes : invokeLongNoArg(bdCls, bd, "k");
                out.bdChatRecord = invokeLongNoArg(bdCls, bd, "d");
                out.bdChatFile = invokeLongNoArg(bdCls, bd, "c");
                out.bdChatAndFile = invokeLongNoArg(bdCls, bd, "b");
                out.bdZootopia = invokeLongNoArg(bdCls, bd, "m");
                out.bdMinigame = invokeLongNoArg(bdCls, bd, "g");
                out.bdCache = invokeLongNoArg(bdCls, bd, "a");
                out.bdOtherData = invokeLongNoArg(bdCls, bd, "j");
                out.bdChatText = out.bdChatAndFile - out.bdChatFile - out.bdZootopia - out.bdMinigame;
            }

            out.bdInitialized = (out.bdQqTotal > 0L || out.bdDeviceTotal > 0L);
            if (!out.bdInitialized) {
                out.bdNote = "bd 对象已存在但数值为 0，可先打开 QQ 设置 -> 通用 -> 存储空间等待扫描完成";
            }
        } catch (Throwable t) {
            out.bdInitialized = false;
            out.bdNote = "读取官方统计异常: " + t.getClass().getSimpleName() + ": " + StorageModels.safeString(t.getMessage());
            PLog.w(TAG, out.bdNote);
        }
    }

    static void readWhitelistSnapshot(Context ctx, String internalPath, WhitelistSnapshot ws) {
        ClassLoader cl = resolveHostClassLoader(ctx);

        if (internalPath != null && !internalPath.isEmpty()) {
            for (String rel : StorageModels.USER_PROTECT_REL_INT) {
                String p = internalPath + rel;
                ws.entries.add(new WhitelistEntry(
                        "USER_PROTECT", p, StorageModels.normalizePath(p),
                        StorageModels.TAG_USER_PROTECT, false, false
                ));
            }
            for (String rel : StorageModels.CORE_REL_INT) {
                String p = internalPath + rel;
                ws.entries.add(new WhitelistEntry(
                        "CORE", p, StorageModels.normalizePath(p),
                        StorageModels.TAG_CORE, false, false
                ));
            }
        }

        // 仅调用 getWhiteList()，绝不调用 getClearSize()/clearCache() 防死锁与误删
        readLocalCleanupTools(cl, ws);
        readCloudCleanupConfig(cl, ws);
    }

    private static Object findStaticSingleton(Class<?> cls, String preferredField) {
        try {
            Field f = cls.getDeclaredField(preferredField);
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == cls) {
                f.setAccessible(true);
                Object v = f.get(null);
                if (v != null) return v;
            }
        } catch (Throwable ignored) {}
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == cls) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v != null) return v;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static Object findBdObject(Class<?> mgrCls, Object instance) {
        try {
            Method m = mgrCls.getDeclaredMethod("N");
            m.setAccessible(true);
            Object v = m.invoke(instance);
            if (v != null && String.valueOf(v).startsWith("StorageSize(")) return v;
        } catch (Throwable ignored) {}

        for (Field f : mgrCls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
            if (!f.getType().getName().startsWith("com.tencent.mobileqq.app.message.messageclean.")) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(instance);
                if (v != null && String.valueOf(v).startsWith("StorageSize(")) return v;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static long parseLongKey(String text, String key) {
        try {
            Matcher m = Pattern.compile("\\b" + Pattern.quote(key) + "=(-?\\d+)").matcher(text);
            if (m.find()) return Long.parseLong(m.group(1));
        } catch (Throwable ignored) {}
        return 0L;
    }

    private static void readLocalCleanupTools(ClassLoader cl, WhitelistSnapshot ws) {
        try {
            Class<?> mgrCls = Class.forName("com.tencent.mobileqq.app.message.cleanup.CleanUpThoroughManager", false, cl);

            Map<?, ?> existing = readLazyToolMapIfInitialized(mgrCls);
            if (existing != null && !existing.isEmpty()) {
                ws.localToolClassCount = existing.size();
                for (Map.Entry<?, ?> e : existing.entrySet()) {
                    invokeToolWhitelist(String.valueOf(e.getKey()), e.getValue(), ws);
                }
                return;
            }

            Map<?, ?> classMap = null;
            try {
                Field fR = mgrCls.getDeclaredField("r");
                fR.setAccessible(true);
                Object v = fR.get(null);
                if (v instanceof Map) classMap = (Map<?, ?>) v;
            } catch (Throwable ignored) {}

            if (classMap == null || classMap.isEmpty()) {
                ws.errors.add("未找到 CleanUpThoroughManager.r 注册表");
                return;
            }

            ws.localToolClassCount = classMap.size();
            for (Map.Entry<?, ?> e : classMap.entrySet()) {
                String toolName = String.valueOf(e.getKey());
                if (!(e.getValue() instanceof Class)) continue;
                try {
                    Constructor<?> ctor = ((Class<?>) e.getValue()).getDeclaredConstructor();
                    ctor.setAccessible(true);
                    invokeToolWhitelist(toolName, ctor.newInstance(), ws);
                } catch (Throwable t) {
                    ws.errors.add("TOOL:" + toolName + " 实例化失败: " + t.getClass().getSimpleName());
                }
            }
        } catch (Throwable t) {
            ws.errors.add("读取 CleanUpThoroughManager 失败: " + t.getClass().getSimpleName());
            PLog.w(TAG, "读取 CleanUpThoroughManager 失败: " + t.getMessage());
        }
    }

    private static Map<?, ?> readLazyToolMapIfInitialized(Class<?> mgrCls) {
        try {
            Field fLazy = mgrCls.getDeclaredField("s");
            fLazy.setAccessible(true);
            Object lazyObj = fLazy.get(null);
            if (lazyObj == null) return null;
            Method isInit = lazyObj.getClass().getMethod("isInitialized");
            if (Boolean.TRUE.equals(isInit.invoke(lazyObj))) {
                Object val = lazyObj.getClass().getMethod("getValue").invoke(lazyObj);
                if (val instanceof Map) return (Map<?, ?>) val;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void invokeToolWhitelist(String toolName, Object toolObj, WhitelistSnapshot ws) {
        if (toolObj == null) return;
        try {
            Object res = toolObj.getClass().getMethod("getWhiteList").invoke(toolObj);
            ws.localToolLoadedCount++;
            if (!(res instanceof List)) return;
            for (Object item : (List<?>) res) {
                if (!(item instanceof String)) continue;
                String raw = ((String) item).trim();
                if (raw.isEmpty()) continue;
                String norm = StorageModels.normalizePath(raw);
                boolean placeholder = norm.endsWith("/xxxxxxxx") || norm.equals("xxxxxxxx");
                ws.entries.add(new WhitelistEntry(
                        "TOOL:" + toolName, raw, norm, StorageModels.TAG_WL_LOCAL, placeholder, false
                ));
            }
        } catch (Throwable t) {
            ws.errors.add("TOOL:" + toolName + ".getWhiteList() 失败: " + t.getClass().getSimpleName());
        }
    }

    private static void readCloudCleanupConfig(ClassLoader cl, WhitelistSnapshot ws) {
        try {
            Class<?> qRouteCls = Class.forName("com.tencent.mobileqq.qroute.QRoute", false, cl);
            Class<?> apiCls = Class.forName("com.tencent.mobileqq.unitedconfig_android.api.IUnitedConfigManager", false, cl);
            Object mgr = qRouteCls.getMethod("api", Class.class).invoke(null, apiCls);
            if (mgr == null) {
                ws.errors.add("IUnitedConfigManager 实例为空");
                return;
            }
            try {
                Object sw = apiCls.getMethod("isSwitchOn", String.class, boolean.class)
                        .invoke(mgr, "clean_up_thorough", Boolean.FALSE);
                ws.cleanUpThoroughSwitch = Boolean.TRUE.equals(sw);
                ws.switchReadOk = true;
            } catch (Throwable t) {
                ws.errors.add("读取 clean_up_thorough 开关失败: " + t.getClass().getSimpleName());
            }

            Object bean = apiCls.getMethod("loadConfig", String.class).invoke(mgr, "clean_up_thorough");
            if (bean == null) {
                ws.errors.add("云端 clean_up_thorough 配置为空");
                return;
            }

            Class<?> beanCls = bean.getClass();
            ws.cloudConfigReadOk = true;
            readCloudMap(beanCls, bean, "g", "d", "CLOUD:white_list", false, ws);
            readCloudMap(beanCls, bean, "d", "e", "CLOUD:delete_white_list", true, ws);
            flattenMap(readMethodOrFieldMap(beanCls, bean, "c", "f"), ws.cloudDeleteList);
            flattenMap(readMethodOrFieldMap(beanCls, bean, "f", "i"), ws.cloudReportChildList);
            flattenMap(readMethodOrFieldMap(beanCls, bean, "e", "m"), ws.cloudReportAllFileList);

            try {
                Field fRec = beanCls.getDeclaredField("h");
                fRec.setAccessible(true);
                flattenMap(fRec.get(bean), ws.cloudRecoveryList);
            } catch (Throwable ignored) {}

            try {
                Method mb = beanCls.getMethod("b");
                if (mb.getReturnType() == Integer.TYPE) {
                    ws.cloudRestartInterval = ((Integer) mb.invoke(bean)).intValue();
                }
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            ws.errors.add("读取云端配置失败: " + t.getClass().getSimpleName());
            PLog.w(TAG, "读取云端配置失败: " + t.getMessage());
        }
    }

    private static void readCloudMap(Class<?> cls, Object obj, String method, String field,
                                     String prefix, boolean isDeleteWl, WhitelistSnapshot ws) {
        Object mapObj = readMethodOrFieldMap(cls, obj, method, field);
        if (!(mapObj instanceof Map)) return;
        for (Map.Entry<?, ?> e : ((Map<?, ?>) mapObj).entrySet()) {
            if (!(e.getValue() instanceof List)) continue;
            String biz = String.valueOf(e.getKey());
            for (Object item : (List<?>) e.getValue()) {
                if (!(item instanceof String)) continue;
                String raw = ((String) item).trim();
                if (raw.isEmpty()) continue;
                String norm = StorageModels.normalizePath(raw);
                boolean placeholder = norm.endsWith("/xxxxxxxx") || norm.equals("xxxxxxxx");
                ws.entries.add(new WhitelistEntry(
                        prefix + ":" + biz, raw, norm, StorageModels.TAG_WL_CLOUD, placeholder, isDeleteWl
                ));
            }
        }
    }

    private static void flattenMap(Object mapObj, List<String> out) {
        if (!(mapObj instanceof Map)) return;
        for (Map.Entry<?, ?> e : ((Map<?, ?>) mapObj).entrySet()) {
            if (!(e.getValue() instanceof List)) continue;
            String biz = String.valueOf(e.getKey());
            for (Object item : (List<?>) e.getValue()) {
                if (item instanceof String && !((String) item).trim().isEmpty()) {
                    out.add("[" + biz + "] " + ((String) item).trim());
                }
            }
        }
    }

    private static Object readMethodOrFieldMap(Class<?> cls, Object obj, String methodName, String fieldName) {
        try {
            Method m = cls.getMethod(methodName);
            if (Map.class.isAssignableFrom(m.getReturnType())) return m.invoke(obj);
        } catch (Throwable ignored) {}
        try {
            Field f = cls.getDeclaredField(fieldName);
            f.setAccessible(true);
            Object v = f.get(obj);
            if (v instanceof Map) return v;
        } catch (Throwable ignored) {}
        return null;
    }

    private static long invokeLongNoArg(Class<?> cls, Object obj, String name) {
        try {
            Object v = cls.getMethod(name).invoke(obj);
            if (v instanceof Number) return ((Number) v).longValue();
        } catch (Throwable ignored) {}
        return 0L;
    }

    private static ClassLoader resolveHostClassLoader(Context ctx) {
        ClassLoader cl = ctx != null ? ctx.getClassLoader() : null;
        return cl != null ? cl : StorageOfficialReader.class.getClassLoader();
    }
}