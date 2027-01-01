package com.tencent.qqnt.patch.modules.purify;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

public class BlockAvatarPendantModule implements IPatchModule {

    private static final String TAG = "BlockAvatarPendant";
    public static final String FEATURE_ID = "block_avatar_pendant";

    private static final String RECENT_CONTACT_INFO_CLASS =
            "com.tencent.qqnt.kernel.nativeinterface.RecentContactInfo";
    private static final String PENDANT_CONSTANT_CLASS =
            "com.tencent.mobileqq.vas.pendant.drawable.PendantConstant";

    private static final ThreadLocal<WeakReference<Object>> sCurrentProcessMsgItem = new ThreadLocal<>();
    private static final ThreadLocal<WeakReference<Object>> sCurrentRecentItem = new ThreadLocal<>();
    private static final ThreadLocal<Long> sPendingTargetId = new ThreadLocal<>();

    private static final Map<Object, PendantMeta> sPendantMetaMap =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final class PendantMeta {
        final String uin;
        final long targetId;

        PendantMeta(String uin, long targetId) {
            this.uin = uin;
            this.targetId = targetId;
        }
    }

    private static final class PendantFields {
        final Class<?> ownerClass;
        final Field pendantId;
        final Field pendantDiyInfoId;

        PendantFields(Class<?> ownerClass) {
            this.ownerClass = ownerClass;
            this.pendantId = findField(ownerClass, "pendantId");
            this.pendantDiyInfoId = findField(ownerClass, "pendantDiyInfoId");
        }
    }

    private static volatile PendantFields sPendantFields;
    private static volatile Method sGetPendantItemIdMethod;
    private static volatile Method sGetRecentContactInfoMethod;
    private static volatile Field sRecentPeerUinField;

    private static volatile Method sIsSelfMethod;
    private static volatile Method sGetMsgRecordMethod;
    private static volatile Field sSenderUinField;
    private static volatile Method sGetAccountUinMethod;

    private static volatile Class<?> sMarketConstLoadedFor;
    private static volatile int sMarketTargetId = Integer.MIN_VALUE;

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "屏蔽头像挂件";
    }

    @Override
    public String getCategory() {
        return CATEGORY_PURIFY;
    }

    @Override
    public String getSubName() {
        return "隐藏他人的头像挂件";
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    @Override
    public int getOrder() {
        return 15;
    }

    public static boolean isModuleActive() {
        return ConfigManager.isModuleEnabled(FEATURE_ID, false);
    }

    public static void enterProcessMsg(Object msgItem) {
        if (msgItem == null) {
            sCurrentProcessMsgItem.remove();
        } else {
            sCurrentProcessMsgItem.set(new WeakReference<>(msgItem));
        }
    }

    public static void enterRecentItem(Object recentItem) {
        if (recentItem == null) {
            sCurrentRecentItem.remove();
        } else {
            sCurrentRecentItem.set(new WeakReference<>(recentItem));
        }
    }

    public static void stashTargetId(long targetId) {
        sPendingTargetId.set(targetId);
    }

    public static void registerPendantDrawable(Object drawable, String uin) {
        Long targetId = sPendingTargetId.get();
        sPendingTargetId.remove();
        if (drawable == null) {
            return;
        }
        long tid = targetId != null ? targetId : Long.MIN_VALUE;
        sPendantMetaMap.put(drawable, new PendantMeta(uin, tid));
    }

    /**
     * VasAIODataProcessor 主方法内 VASMsgAvatarPendant 构造后调用：
     * 仅归零他人消息的 pendantId / pendantDiyInfoId，不动 avatarId 与 msgAttrs[0]
     */
    public static void sanitizePendant(Object pendantObj) {
        if (pendantObj == null || !isModuleActive()) {
            return;
        }
        try {
            Object msgItem = getWeak(sCurrentProcessMsgItem);
            if (msgItem == null || isSelfMsgItem(msgItem)) {
                return;
            }
            PendantFields fields = resolvePendantFields(pendantObj.getClass());
            if (fields.pendantId != null) {
                Object val = fields.pendantId.get(pendantObj);
                if (val instanceof Number && ((Number) val).longValue() > 0L) {
                    fields.pendantId.set(pendantObj, 0L);
                }
            }
            if (fields.pendantDiyInfoId != null) {
                Object val = fields.pendantDiyInfoId.get(pendantObj);
                if (val instanceof Number && ((Number) val).intValue() > 0) {
                    fields.pendantDiyInfoId.set(pendantObj, 0);
                }
            }
        } catch (Throwable t) {
            PLog.once(TAG, "sanitize_err", "sanitizePendant 异常: " + t.getMessage());
        }
    }

    /**
     * VasRecentInfoProcess.update 内替换 FriendsVipData.getPendantItemId()：
     * 不动 themePendantId 与 FriendsVipData 本身，仅在返回阶段归零他人挂件 ID
     */
    public static int filterRecentPendantItemId(Object friendsVipData) {
        if (friendsVipData == null) {
            return 0;
        }
        try {
            int originalId = invokeGetPendantItemId(friendsVipData);
            if (originalId <= 0 || !isModuleActive()) {
                return originalId;
            }
            Object recentItem = getWeak(sCurrentRecentItem);
            if (recentItem == null) {
                return originalId;
            }
            long peerUin = extractRecentPeerUin(recentItem);
            if (shouldBlockUin(peerUin)) {
                return 0;
            }
            return originalId;
        } catch (Throwable t) {
            PLog.once(TAG, "recent_err", "filterRecentPendantItemId 异常: " + t.getMessage());
            try {
                return invokeGetPendantItemId(friendsVipData);
            } catch (Throwable ignored) {
                return 0;
            }
        }
    }

    public static boolean shouldBlockPendantDrawable(Object drawable) {
        if (drawable == null || !isModuleActive()) {
            return false;
        }
        try {
            PendantMeta meta = sPendantMetaMap.get(drawable);
            if (meta == null) {
                return false;
            }
            if (isMarketTarget(drawable.getClass(), meta.targetId)) {
                return false;
            }
            return shouldBlockPendantUin(meta.uin);
        } catch (Throwable t) {
            PLog.once(TAG, "pd_err", "shouldBlockPendantDrawable 异常: " + t.getMessage());
            return false;
        }
    }

    public static boolean shouldBlockMsgItem(Object msgItem) {
        if (!isModuleActive() || msgItem == null) {
            return false;
        }
        try {
            return !isSelfMsgItem(msgItem);
        } catch (Throwable t) {
            PLog.once(TAG, "msg_err", "shouldBlockMsgItem 异常: " + t.getMessage());
            return false;
        }
    }

    public static boolean shouldBlockUin(long uin) {
        if (!isModuleActive() || uin <= 0L) {
            return false;
        }
        try {
            String myUin = resolveCurrentUin();
            if (myUin == null || myUin.isEmpty()) {
                return false;
            }
            return !myUin.equals(String.valueOf(uin));
        } catch (Throwable t) {
            PLog.once(TAG, "uin_long_err", "shouldBlockUin 异常: " + t.getMessage());
            return false;
        }
    }

    public static boolean shouldBlockUinAndDiyId(String uinAndDiyId) {
        if (!isModuleActive() || uinAndDiyId == null || uinAndDiyId.isEmpty()) {
            return false;
        }
        int sep = uinAndDiyId.indexOf('_');
        String uin = sep > 0 ? uinAndDiyId.substring(0, sep) : uinAndDiyId;
        return shouldBlockPendantUin(uin);
    }

    private static boolean shouldBlockPendantUin(String uin) {
        if (!isModuleActive() || uin == null || uin.isEmpty() || "0".equals(uin)) {
            return false;
        }
        if (!isDigitsOnly(uin)) {
            return false;
        }
        String myUin = resolveCurrentUin();
        if (myUin == null || myUin.isEmpty()) {
            return false;
        }
        return !myUin.equals(uin);
    }

    private static boolean isMarketTarget(Class<?> drawableCls, long targetId) {
        if (targetId == Long.MIN_VALUE) {
            return false;
        }
        int marketId = resolveMarketTargetId(drawableCls);
        return marketId != Integer.MIN_VALUE && targetId == (long) marketId;
    }

    private static int resolveMarketTargetId(Class<?> drawableCls) {
        if (sMarketConstLoadedFor == drawableCls) {
            return sMarketTargetId;
        }
        int resolved = Integer.MIN_VALUE;
        try {
            ClassLoader cl = drawableCls.getClassLoader();
            Class<?> constCls = Class.forName(PENDANT_CONSTANT_CLASS, false, cl);
            Field f = constCls.getField("PENDANT_TARGET_ID_MARKET");
            resolved = f.getInt(null);
        } catch (Throwable ignored) {}
        sMarketTargetId = resolved;
        sMarketConstLoadedFor = drawableCls;
        return resolved;
    }

    private static int invokeGetPendantItemId(Object friendsVipData) throws Exception {
        Class<?> cls = friendsVipData.getClass();
        Method m = sGetPendantItemIdMethod;
        if (m == null || !m.getDeclaringClass().isAssignableFrom(cls)) {
            m = cls.getMethod("getPendantItemId");
            sGetPendantItemIdMethod = m;
        }
        Object res = m.invoke(friendsVipData);
        return res instanceof Number ? ((Number) res).intValue() : 0;
    }

    private static long extractRecentPeerUin(Object recentItem) {
        try {
            Class<?> cls = recentItem.getClass();
            Method getInfo = sGetRecentContactInfoMethod;
            if (getInfo == null || !getInfo.getDeclaringClass().isAssignableFrom(cls)) {
                getInfo = findNoArgMethodByReturnTypeName(cls, RECENT_CONTACT_INFO_CLASS);
                if (getInfo != null) {
                    sGetRecentContactInfoMethod = getInfo;
                }
            }
            if (getInfo == null) {
                return 0L;
            }
            Object info = getInfo.invoke(recentItem);
            if (info == null) {
                return 0L;
            }
            Class<?> infoCls = info.getClass();
            Field peerField = sRecentPeerUinField;
            if (peerField == null || !peerField.getDeclaringClass().isAssignableFrom(infoCls)) {
                peerField = findField(infoCls, "peerUin");
                if (peerField != null) {
                    sRecentPeerUinField = peerField;
                }
            }
            if (peerField == null) {
                return 0L;
            }
            Object val = peerField.get(info);
            if (val instanceof Number) {
                return ((Number) val).longValue();
            }
        } catch (Throwable ignored) {}
        return 0L;
    }

    private static Object getWeak(ThreadLocal<WeakReference<Object>> tl) {
        WeakReference<Object> ref = tl.get();
        return ref != null ? ref.get() : null;
    }

    private static boolean isSelfMsgItem(Object msgItem) {
        try {
            Method isSelf = resolveIsSelfMethod(msgItem.getClass());
            if (isSelf != null) {
                Object res = isSelf.invoke(msgItem);
                if (res instanceof Boolean && (Boolean) res) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}

        long senderUin = extractSenderUin(msgItem);
        String myUin = resolveCurrentUin();
        if (senderUin <= 0L || myUin == null || myUin.isEmpty()) {
            return true;
        }
        return myUin.equals(String.valueOf(senderUin));
    }

    private static Method resolveIsSelfMethod(Class<?> cls) {
        Method cached = sIsSelfMethod;
        if (cached != null && cached.getDeclaringClass().isAssignableFrom(cls)) {
            return cached;
        }
        Method m = findNoArgMethod(cls, "isSelf");
        if (m != null) {
            sIsSelfMethod = m;
        }
        return m;
    }

    private static long extractSenderUin(Object msgItem) {
        try {
            Class<?> cls = msgItem.getClass();
            Method getRecord = sGetMsgRecordMethod;
            if (getRecord == null || !getRecord.getDeclaringClass().isAssignableFrom(cls)) {
                getRecord = findNoArgMethod(cls, "getMsgRecord");
                if (getRecord != null) {
                    sGetMsgRecordMethod = getRecord;
                }
            }
            if (getRecord == null) {
                return 0L;
            }
            Object record = getRecord.invoke(msgItem);
            if (record == null) {
                return 0L;
            }
            Class<?> recordCls = record.getClass();
            Field senderField = sSenderUinField;
            if (senderField == null || !senderField.getDeclaringClass().isAssignableFrom(recordCls)) {
                senderField = findField(recordCls, "senderUin");
                if (senderField != null) {
                    sSenderUinField = senderField;
                }
            }
            if (senderField == null) {
                return 0L;
            }
            Object val = senderField.get(record);
            if (val instanceof Number) {
                return ((Number) val).longValue();
            }
        } catch (Throwable ignored) {}
        return 0L;
    }

    private static String resolveCurrentUin() {
        String uin = AppContext.getCurrentUin();
        if (uin != null && !uin.isEmpty() && !"0".equals(uin)) {
            return uin;
        }
        try {
            Object runtime = AppContext.getAppRuntime();
            if (runtime == null) {
                return "";
            }
            Class<?> rtCls = runtime.getClass();
            Method m = sGetAccountUinMethod;
            if (m == null || !m.getDeclaringClass().isAssignableFrom(rtCls)) {
                m = findNoArgMethod(rtCls, "getCurrentAccountUin");
                if (m == null) {
                    m = findNoArgMethod(rtCls, "getAccount");
                }
                if (m != null) {
                    sGetAccountUinMethod = m;
                }
            }
            if (m != null) {
                Object res = m.invoke(runtime);
                if (res instanceof String) {
                    String s = (String) res;
                    if (!s.isEmpty() && !"0".equals(s)) {
                        return s;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static PendantFields resolvePendantFields(Class<?> cls) {
        PendantFields fields = sPendantFields;
        if (fields == null || fields.ownerClass != cls) {
            fields = new PendantFields(cls);
            sPendantFields = fields;
        }
        return fields;
    }

    private static Method findNoArgMethod(Class<?> cls, String name) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Method m = cur.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    private static Method findNoArgMethodByReturnTypeName(Class<?> cls, String returnTypeName) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getParameterTypes().length == 0
                        && returnTypeName.equals(m.getReturnType().getName())) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static boolean isDigitsOnly(String s) {
        int len = s.length();
        if (len == 0) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}