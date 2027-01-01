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

public class BlockCustomFontModule implements IPatchModule {

    private static final String TAG = "BlockCustomFont";
    public static final String FEATURE_ID = "block_custom_font";

    private static final ThreadLocal<WeakReference<Object>> sCurrentProcessMsgItem = new ThreadLocal<>();
    private static final ThreadLocal<WeakReference<Object>> sCurrentPreviewMsgItem = new ThreadLocal<>();

    private static final class FontFields {
        final Class<?> ownerClass;
        final Field fontId;
        final Field subFontId;
        final Field diyUpdateTime;
        final Field diyImageId;
        final Field magicFontType;

        FontFields(Class<?> ownerClass) {
            this.ownerClass = ownerClass;
            this.fontId = findField(ownerClass, "fontId");
            this.subFontId = findField(ownerClass, "subFontId");
            this.diyUpdateTime = findField(ownerClass, "diyFontCfgUpdateTime");
            this.diyImageId = findField(ownerClass, "diyFontImageId");
            this.magicFontType = findField(ownerClass, "magicFontType");
        }
    }

    private static volatile FontFields sFontFields;
    private static volatile Method sGetFontMethod;
    private static volatile Method sSetFontMethod;
    private static volatile Constructor<?> sEmptyFontCtor;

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
        return "强制默认字体";
    }

    @Override
    public String getCategory() {
        return CATEGORY_PURIFY;
    }

    @Override
    public String getSubName() {
        return "屏蔽聊天中他人的个性化字体";
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    @Override
    public int getOrder() {
        return 13;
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
     * VasAIODataProcessor 主方法内替换 VasAioPersonalData.getFont()：
     * 开关开启且为他人消息时，将 personalData.font 置为空 VASMsgFont 并返回，
     * 阻止 FontBusiness 缓存检查、i$k 下载及后续个性字体/魔法字体渲染。
     * 不改写 msgAttrs[0]，关闭开关即可即时恢复。
     */
    public static Object filterAndGetFont(Object personalData) {
        if (personalData == null) {
            return null;
        }
        try {
            Object font = getFont(personalData);
            if (font == null || !isModuleActive()) {
                return font;
            }
            Object msgItem = getWeak(sCurrentProcessMsgItem);
            if (msgItem == null || isSelfMsgItem(msgItem)) {
                return font;
            }
            if (isDefaultFont(font)) {
                return font;
            }
            Object emptyFont = newEmptyFont(font.getClass());
            if (emptyFont == null) {
                return font;
            }
            setFont(personalData, font.getClass(), emptyFont);
            PLog.d(TAG, "已屏蔽他人消息个性化字体并跳过下载检查");
            return emptyFont;
        } catch (Throwable t) {
            PLog.once(TAG, "filter_get_font_err", "filterAndGetFont 异常: " + t.getMessage());
            try {
                return getFont(personalData);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    /**
     * TextPreviewApiImpl.openTextPreview 内替换 Intent.putExtra(String, String)
     */
    public static Intent putPreviewStringExtra(Intent intent, String key, String value) {
        if (intent == null) {
            return null;
        }
        try {
            if ("fontId".equals(key) && isPositiveNumericString(value) && shouldBlockPreviewMsg()) {
                value = "0";
            }
        } catch (Throwable t) {
            PLog.once(TAG, "preview_str_err", "putPreviewStringExtra 异常: " + t.getMessage());
        }
        return intent.putExtra(key, value);
    }

    /**
     * TextPreviewApiImpl.openTextPreview 内替换 Intent.putExtra(String, int)
     */
    public static Intent putPreviewIntExtra(Intent intent, String key, int value) {
        if (intent == null) {
            return null;
        }
        try {
            if (("fontEffectId".equals(key) || "fontId".equals(key)) && value > 0 && shouldBlockPreviewMsg()) {
                value = 0;
            }
        } catch (Throwable t) {
            PLog.once(TAG, "preview_int_err", "putPreviewIntExtra 异常: " + t.getMessage());
        }
        return intent.putExtra(key, value);
    }

    /**
     * FontInfoManager 兜底拦截：
     * 仅在开关开启、senderUin 为有效数字 UIN 且不等于当前登录账号时返回 true。
     */
    public static boolean shouldBlockFontForUin(String senderUin) {
        if (!isModuleActive() || senderUin == null || senderUin.isEmpty() || "0".equals(senderUin)) {
            return false;
        }
        try {
            if (!isDigitsOnly(senderUin)) {
                return false;
            }
            String myUin = resolveCurrentUin();
            if (myUin == null || myUin.isEmpty()) {
                return false;
            }
            return !myUin.equals(senderUin);
        } catch (Throwable t) {
            PLog.once(TAG, "fim_err", "shouldBlockFontForUin 异常: " + t.getMessage());
            return false;
        }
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

    private static Object getFont(Object personalData) throws Exception {
        Class<?> cls = personalData.getClass();
        Method m = sGetFontMethod;
        if (m == null || !m.getDeclaringClass().isAssignableFrom(cls)) {
            m = cls.getMethod("getFont");
            sGetFontMethod = m;
        }
        return m.invoke(personalData);
    }

    private static void setFont(Object personalData, Class<?> fontCls, Object emptyFont) throws Exception {
        Class<?> cls = personalData.getClass();
        Method m = sSetFontMethod;
        if (m == null || !m.getDeclaringClass().isAssignableFrom(cls)) {
            m = cls.getMethod("setFont", fontCls);
            sSetFontMethod = m;
        }
        m.invoke(personalData, emptyFont);
    }

    private static Object newEmptyFont(Class<?> fontCls) throws Exception {
        Constructor<?> ctor = sEmptyFontCtor;
        if (ctor == null || ctor.getDeclaringClass() != fontCls) {
            ctor = fontCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            sEmptyFontCtor = ctor;
        }
        return ctor.newInstance();
    }

    private static boolean isDefaultFont(Object font) {
        Class<?> cls = font.getClass();
        try {
            FontFields fields = sFontFields;
            if (fields == null || fields.ownerClass != cls) {
                fields = new FontFields(cls);
                sFontFields = fields;
            }
            return isNonPositiveNumber(fields.fontId, font)
                    && isNonPositiveNumber(fields.subFontId, font)
                    && isNonPositiveNumber(fields.diyUpdateTime, font)
                    && isNonPositiveNumber(fields.diyImageId, font)
                    && isNonPositiveNumber(fields.magicFontType, font);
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

    private static boolean isPositiveNumericString(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        boolean hasNonZero = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
            if (c != '0') {
                hasNonZero = true;
            }
        }
        return hasNonZero;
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