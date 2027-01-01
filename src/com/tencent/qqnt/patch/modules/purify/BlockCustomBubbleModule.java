package com.tencent.qqnt.patch.modules.purify;

import android.content.Intent;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

public class BlockCustomBubbleModule implements IPatchModule {

    private static final String TAG = "BlockCustomBubble";
    public static final String FEATURE_ID = "block_custom_bubble";

    private static final ThreadLocal<WeakReference<Object>> sCurrentProcessMsgItem = new ThreadLocal<>();
    private static final ThreadLocal<WeakReference<Object>> sCurrentPreviewMsgItem = new ThreadLocal<>();

    private static final class BubbleFields {
        final Class<?> ownerClass;
        final Field bubbleId;
        final Field subBubbleId;
        final Field bubbleDiyTextId;
        final Field canConvertToText;

        BubbleFields(Class<?> ownerClass) {
            this.ownerClass = ownerClass;
            this.bubbleId = findField(ownerClass, "bubbleId");
            this.subBubbleId = findField(ownerClass, "subBubbleId");
            this.bubbleDiyTextId = findField(ownerClass, "bubbleDiyTextId");
            this.canConvertToText = findField(ownerClass, "canConvertToText");
        }
    }

    private static volatile BubbleFields sBubbleFields;
    private static volatile Method sGetBubbleMethod;
    private static volatile Method sSetBubbleMethod;
    private static volatile Constructor<?> sEmptyBubbleCtor;

    private static volatile Method sIsSelfMethod;
    private static volatile Method sGetMsgRecordMethod;
    private static volatile Field sSenderUinField;
    private static volatile Method sGetAccountUinMethod;

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "强制默认气泡";
    }

    @Override
    public String getCategory() {
        return CATEGORY_PURIFY;
    }

    @Override
    public String getSubName() {
        return "屏蔽聊天中他人的个性化气泡，保留自己的气泡";
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    @Override
    public int getOrder() {
        return 14;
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

    public static void enterTextPreview(Object msgItem) {
        if (msgItem == null) {
            sCurrentPreviewMsgItem.remove();
        } else {
            sCurrentPreviewMsgItem.set(new WeakReference<>(msgItem));
        }
    }

    /**
     * BubbleManagerImpl.startDownload 兜底判定
     */
    public static boolean shouldBlockMsgItem(Object msgItem) {
        if (!isModuleActive() || msgItem == null) {
            return false;
        }
        try {
            return !isSelfMsgItem(msgItem);
        } catch (Throwable t) {
            PLog.once(TAG, "block_item_err", "shouldBlockMsgItem 异常: " + t.getMessage());
            return false;
        }
    }

    /**
     * VasAIODataProcessor 主方法内替换 VasAioPersonalData.getBubble()：
     * 开关开启且为他人消息时，仅清空 bubbleId / subBubbleId / bubbleDiyTextId，
     * 保留 canConvertToText 字段，并跳过 BubbleBusiness 缓存检查与 i$h 下载。
     * 不改写 msgAttrs[0]，关闭开关即可即时恢复。
     */
    public static Object filterAndGetBubble(Object personalData) {
        if (personalData == null) {
            return null;
        }
        try {
            Object bubble = getBubble(personalData);
            if (bubble == null || !isModuleActive()) {
                return bubble;
            }
            Object msgItem = getWeak(sCurrentProcessMsgItem);
            if (msgItem == null || isSelfMsgItem(msgItem)) {
                return bubble;
            }
            BubbleFields fields = resolveBubbleFields(bubble.getClass());
            if (isDefaultBubble(fields, bubble)) {
                return bubble;
            }
            Object emptyBubble = newEmptyBubbleKeepingConvertFlag(bubble.getClass(), fields, bubble);
            if (emptyBubble == null) {
                return bubble;
            }
            setBubble(personalData, bubble.getClass(), emptyBubble);
            PLog.d(TAG, "已屏蔽他人消息个性化气泡并跳过下载检查");
            return emptyBubble;
        } catch (Throwable t) {
            PLog.once(TAG, "filter_get_bubble_err", "filterAndGetBubble 异常: " + t.getMessage());
            try {
                return getBubble(personalData);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    /**
     * TextPreviewApiImpl.openTextPreview 内替换 Intent.putExtra(String, long)
     */
    public static Intent putPreviewLongExtra(Intent intent, String key, long value) {
        if (intent == null) {
            return null;
        }
        try {
            if ("bubbleId".equals(key) && value > 0L && shouldBlockPreviewMsg()) {
                value = 0L;
            }
        } catch (Throwable t) {
            PLog.once(TAG, "preview_long_err", "putPreviewLongExtra 异常: " + t.getMessage());
        }
        return intent.putExtra(key, value);
    }

    /**
     * TextPreviewApiImpl.openTextPreview 内紧贴 "bubbleDiyId" 调用前过滤
     */
    public static int filterPreviewBubbleDiyId(int originalValue) {
        if (originalValue <= 0) {
            return originalValue;
        }
        try {
            if (shouldBlockPreviewMsg()) {
                return 0;
            }
        } catch (Throwable t) {
            PLog.once(TAG, "preview_diy_err", "filterPreviewBubbleDiyId 异常: " + t.getMessage());
        }
        return originalValue;
    }

    private static boolean shouldBlockPreviewMsg() {
        if (!isModuleActive()) {
            return false;
        }
        Object msgItem = getWeak(sCurrentPreviewMsgItem);
        return msgItem != null && !isSelfMsgItem(msgItem);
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
            // 无法可靠确认发送者时保守放行，避免误伤自己或未知系统消息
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

    private static Object getBubble(Object personalData) throws Exception {
        Class<?> cls = personalData.getClass();
        Method m = sGetBubbleMethod;
        if (m == null || !m.getDeclaringClass().isAssignableFrom(cls)) {
            m = cls.getMethod("getBubble");
            sGetBubbleMethod = m;
        }
        return m.invoke(personalData);
    }

    private static void setBubble(Object personalData, Class<?> bubbleCls, Object emptyBubble) throws Exception {
        Class<?> cls = personalData.getClass();
        Method m = sSetBubbleMethod;
        if (m == null || !m.getDeclaringClass().isAssignableFrom(cls)) {
            m = cls.getMethod("setBubble", bubbleCls);
            sSetBubbleMethod = m;
        }
        m.invoke(personalData, emptyBubble);
    }

    private static BubbleFields resolveBubbleFields(Class<?> cls) {
        BubbleFields fields = sBubbleFields;
        if (fields == null || fields.ownerClass != cls) {
            fields = new BubbleFields(cls);
            sBubbleFields = fields;
        }
        return fields;
    }

    private static Object newEmptyBubbleKeepingConvertFlag(Class<?> bubbleCls, BubbleFields fields, Object oldBubble)
            throws Exception {
        Constructor<?> ctor = sEmptyBubbleCtor;
        if (ctor == null || ctor.getDeclaringClass() != bubbleCls) {
            ctor = bubbleCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            sEmptyBubbleCtor = ctor;
        }
        Object fresh = ctor.newInstance();
        if (fields.canConvertToText != null) {
            Object convertFlag = fields.canConvertToText.get(oldBubble);
            if (convertFlag != null) {
                fields.canConvertToText.set(fresh, convertFlag);
            }
        }
        return fresh;
    }

    private static boolean isDefaultBubble(BubbleFields fields, Object bubble) {
        try {
            return isNonPositiveNumber(fields.bubbleId, bubble)
                    && isNonPositiveNumber(fields.subBubbleId, bubble)
                    && isNonPositiveNumber(fields.bubbleDiyTextId, bubble);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isNonPositiveNumber(Field f, Object target) throws IllegalAccessException {
        if (f == null) {
            return true;
        }
        Object val = f.get(target);
        if (val == null) {
            return true;
        }
        if (val instanceof Number) {
            return ((Number) val).longValue() <= 0L;
        }
        return false;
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
}