package com.tencent.qqnt.patch.modules.chat;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.TextView;

import com.tencent.qqnt.kernel.nativeinterface.MsgElement;
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord;
import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.plugin.MsgSender;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ToastHelper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Map;

public class QuickReplyPaiYiPaiModule implements IPatchModule {

    private static final String TAG = "QuickReplyPaiYiPai";
    public static final String FEATURE_ID = "quick_reply_paiyipai";

    private static final String ACTION_LABEL = "回拍ta";
    private static final String CLS_PAIYIPAI_HANDLER = "com.tencent.mobileqq.paiyipai.PaiYiPaiHandler";
    private static final String CLS_MOBILE_QQ = "mqq.app.MobileQQ";
    private static final String CLS_QUI_BLEND = "com.tencent.mobileqq.qui.blend.e";

    private static final int BUSI_TYPE_XML = 12;       // 0x0c
    private static final int BUSI_ID_PAI_XML = 1061;   // 0x425
    private static final int BUSI_TYPE_TPL = 16;       // 0x10
    private static final int BUSI_ID_PAI_TPL = 19439;  // 0x4bef

    private static final long CLICK_DEBOUNCE_MS = 200L;

    private static volatile String sFromUidMethodName = "L2";
    private static volatile String sToUidMethodName = "M2";
    private static volatile String sContentGetterName = "N2";

    private static volatile Method sContentGetterMethod;
    private static volatile Method sGetMsgRecordMethod;
    private static volatile Method sFromUidMethod;
    private static volatile Method sToUidMethod;
    private static volatile Field sGrayTipElemField;
    private static volatile Field sXmlElemField;
    private static volatile Field sBusiIdField;
    private static volatile Field sBusiTypeField;
    private static volatile Field sTemplParamField;
    private static volatile Method sSendPaiMethod;

    private static volatile boolean sBlendReflectReady;
    private static volatile Method sGetBlendModeMethod;
    private static volatile Method sSetBlendModeMethod;
    private static volatile Method sResolveBlendColorMethod;

    private static final ThreadLocal<WeakReference<Object>> sPendingItem = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> sBypassCooldown = new ThreadLocal<>();
    private static long sLastClickElapsedMs;

    private static final class PokeTarget {
        final String toUin;
        final String friendUin;
        final int chatType;

        PokeTarget(String toUin, String friendUin, int chatType) {
            this.toUin = toUin;
            this.friendUin = friendUin;
            this.chatType = chatType;
        }
    }

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "拍一拍快捷回拍";
    }

    @Override
    public String getCategory() {
        return CATEGORY_CHAT;
    }

    @Override
    public String getSubName() {
        return "在对方拍我的灰字末尾追加 “回拍ta”";
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    public static boolean isModuleActive() {
        return ConfigManager.isModuleEnabled(FEATURE_ID, false);
    }

    public static void initHookMeta(String fromUidMethod, String toUidMethod, String contentGetter) {
        if (!TextUtils.isEmpty(fromUidMethod) && !fromUidMethod.equals(sFromUidMethodName)) {
            sFromUidMethodName = fromUidMethod;
            sFromUidMethod = null;
        }
        if (!TextUtils.isEmpty(toUidMethod) && !toUidMethod.equals(sToUidMethodName)) {
            sToUidMethodName = toUidMethod;
            sToUidMethod = null;
        }
        if (!TextUtils.isEmpty(contentGetter) && !contentGetter.equals(sContentGetterName)) {
            sContentGetterName = contentGetter;
            sContentGetterMethod = null;
        }
    }

    public static boolean shouldBypassCooldown() {
        return Boolean.TRUE.equals(sBypassCooldown.get()) && isModuleActive();
    }

    public static SpannableStringBuilder captureGrayTipContent(Object msgItem) {
        if (isModuleActive() && msgItem != null) {
            sPendingItem.set(new WeakReference<>(msgItem));
        } else {
            sPendingItem.remove();
        }
        SpannableStringBuilder content = invokeContentGetter(msgItem);
        return content != null ? content : new SpannableStringBuilder();
    }

    public static void applyGrayTipText(
            TextView tv,
            CharSequence text,
            TextView.BufferType bufferType
    ) {
        WeakReference<Object> ref = sPendingItem.get();
        sPendingItem.remove();
        if (tv == null) return;

        Object msgItem = (ref != null) ? ref.get() : null;
        if (!isModuleActive() || text == null || text.length() == 0 || msgItem == null) {
            tv.setText(text, bufferType);
            return;
        }

        CharSequence out = text;
        try {
            PokeTarget target = extractPokeTarget(msgItem);
            if (target != null && !alreadyAppended(text)) {
                SpannableStringBuilder ssb = new SpannableStringBuilder(text);
                if (!Character.isWhitespace(text.charAt(text.length() - 1))) {
                    ssb.append(' ');
                }
                int start = ssb.length();
                ssb.append(ACTION_LABEL);
                int end = ssb.length();
                ssb.setSpan(new ReplyPokeSpan(target), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out = ssb;
            }
        } catch (Throwable t) {
            PLog.w(TAG, "追加快捷回拍按钮异常: " + t.getMessage());
        }

        tv.setText(out, bufferType);
    }

    private static boolean alreadyAppended(CharSequence text) {
        int len = text.length();
        int labelLen = ACTION_LABEL.length();
        if (len < labelLen) return false;
        return TextUtils.equals(text.subSequence(len - labelLen, len), ACTION_LABEL);
    }

    private static PokeTarget extractPokeTarget(Object msgItem) {
        if (msgItem == null) return null;

        MsgRecord record = getMsgRecord(msgItem);
        if (record == null) return null;

        int chatType = record.chatType;
        if (chatType != 1 && chatType != 2) return null;

        ArrayList<MsgElement> elements = record.elements;
        if (elements == null || elements.isEmpty()) return null;

        MsgElement first = elements.get(0);
        if (first == null) return null;

        Object grayTipElem = readField(first, resolveGrayTipElemField(first.getClass()));
        if (grayTipElem == null) return null;

        Object xmlElem = readField(grayTipElem, resolveXmlElemField(grayTipElem.getClass()));
        if (xmlElem == null) return null;

        long busiId = readLongField(xmlElem, resolveBusiIdField(xmlElem.getClass()));
        long busiType = readLongField(xmlElem, resolveBusiTypeField(xmlElem.getClass()));

        String toUin = null;
        if (busiType == BUSI_TYPE_XML && busiId == BUSI_ID_PAI_XML) {
            toUin = resolveTargetFromXmlItem(msgItem);
        } else if (busiType == BUSI_TYPE_TPL && busiId == BUSI_ID_PAI_TPL) {
            toUin = resolveTargetFromTemplParam(xmlElem);
        } else {
            return null;
        }

        if (parsePositiveLong(toUin) <= 0L) return null;

        String friendUin = resolveFriendUin(record, toUin, chatType);
        if (parsePositiveLong(friendUin) <= 0L) return null;

        return new PokeTarget(toUin, friendUin, chatType);
    }

    private static String resolveTargetFromXmlItem(Object msgItem) {
        String myUid = getCurrentUid();
        if (TextUtils.isEmpty(myUid)) return null;

        String fromUid = invokeNoArgString(msgItem, true);
        String toUid = invokeNoArgString(msgItem, false);
        if (TextUtils.isEmpty(fromUid) || TextUtils.isEmpty(toUid)) return null;

        // 仅在“别人拍我”时显示；排除我拍别人、我拍自己、别人拍别人
        if (!myUid.equals(toUid) || myUid.equals(fromUid)) return null;

        String fromUin = MsgSender.getUinFromUid(fromUid);
        return parsePositiveLong(fromUin) > 0L ? fromUin : null;
    }

    private static String resolveTargetFromTemplParam(Object xmlElem) {
        Object paramObj = readField(xmlElem, resolveTemplParamField(xmlElem.getClass()));
        if (!(paramObj instanceof Map)) return null;

        Map<?, ?> templParam = (Map<?, ?>) paramObj;
        String myUin = getCurrentUin();
        if (TextUtils.isEmpty(myUin)) return null;

        Object fromObj = templParam.get("uin_str1");
        String fromUin = (fromObj != null) ? String.valueOf(fromObj).trim() : "";
        if (parsePositiveLong(fromUin) <= 0L || myUin.equals(fromUin)) return null;

        Object toObj = templParam.get("uin_str2");
        if (toObj == null) {
            PLog.once(TAG, "0x4bef_missing_uin_str2",
                    "0x4bef templParam 缺少 uin_str2，已跳过避免误判，keys=" + templParam.keySet());
            return null;
        }
        String toUin = String.valueOf(toObj).trim();
        if (!myUin.equals(toUin)) return null;

        return fromUin;
    }

    private static String resolveFriendUin(MsgRecord record, String toUin, int chatType) {
        if (record.peerUin > 0L) {
            return String.valueOf(record.peerUin);
        }
        if (chatType == 1) {
            if (!TextUtils.isEmpty(record.peerUid)) {
                String resolved = MsgSender.getUinFromUid(record.peerUid);
                if (parsePositiveLong(resolved) > 0L) {
                    return resolved;
                }
            }
            return toUin;
        }
        if (!TextUtils.isEmpty(record.peerUid) && parsePositiveLong(record.peerUid) > 0L) {
            return record.peerUid;
        }
        return null;
    }

    private static void sendPokeWithoutCooldown(Context context, PokeTarget target) {
        if (target == null || !isModuleActive()) return;

        Object runtime = resolveAppRuntime();
        if (runtime == null) {
            PLog.w(TAG, "AppRuntime 为空，无法发送回拍");
            ToastHelper.showError(safeContext(context), "回拍失败");
            return;
        }

        try {
            Method getHandler = runtime.getClass().getMethod("getBusinessHandler", String.class);
            Object handler = getHandler.invoke(runtime, CLS_PAIYIPAI_HANDLER);
            if (handler == null) {
                PLog.w(TAG, "PaiYiPaiHandler 为空，无法发送回拍");
                ToastHelper.showError(safeContext(context), "回拍失败");
                return;
            }

            Method sendMethod = resolveThreeArgSendMethod(handler.getClass());
            if (sendMethod == null) {
                PLog.e(TAG, "未找到 PaiYiPaiHandler 3参发送方法");
                ToastHelper.showError(safeContext(context), "回拍失败");
                return;
            }

            sBypassCooldown.set(Boolean.TRUE);
            try {
                sendMethod.invoke(handler, target.toUin, target.friendUin, target.chatType);
                PLog.d(TAG, "已发起无冷却回拍: toUin=" + target.toUin
                        + ", friendUin=" + target.friendUin + ", chatType=" + target.chatType);
            } finally {
                sBypassCooldown.remove();
            }
        } catch (Throwable t) {
            PLog.e(TAG, "发起回拍异常", t);
            ToastHelper.showError(safeContext(context), "回拍失败");
        }
    }

    private static Method resolveThreeArgSendMethod(Class<?> handlerCls) {
        Method cached = sSendPaiMethod;
        if (cached != null && cached.getDeclaringClass().isAssignableFrom(handlerCls)) {
            return cached;
        }
        for (Method m : handlerCls.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())) continue;
            if (m.getReturnType() != void.class) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 3 && p[0] == String.class && p[1] == String.class && p[2] == int.class) {
                m.setAccessible(true);
                sSendPaiMethod = m;
                return m;
            }
        }
        return null;
    }

    private static Object resolveAppRuntime() {
        Object runtime = AppContext.getAppRuntime();
        if (runtime != null) return runtime;
        try {
            Class<?> mobileQqCls = Class.forName(CLS_MOBILE_QQ, false, QuickReplyPaiYiPaiModule.class.getClassLoader());
            Field sMobileQq = mobileQqCls.getField("sMobileQQ");
            Object app = sMobileQq.get(null);
            if (app != null) {
                Method peek = app.getClass().getMethod("peekAppRuntime");
                return peek.invoke(app);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String getCurrentUid() {
        try {
            Object runtime = resolveAppRuntime();
            if (runtime != null) {
                Method m = runtime.getClass().getMethod("getCurrentUid");
                Object res = m.invoke(runtime);
                if (res instanceof String) return (String) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String getCurrentUin() {
        String uin = AppContext.getCurrentUin();
        if (!TextUtils.isEmpty(uin)) return uin;
        try {
            Object runtime = resolveAppRuntime();
            if (runtime != null) {
                Method m = runtime.getClass().getMethod("getCurrentUin");
                Object res = m.invoke(runtime);
                if (res instanceof String) return (String) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static SpannableStringBuilder invokeContentGetter(Object msgItem) {
        if (msgItem == null) return null;
        Class<?> cls = msgItem.getClass();
        Method cached = sContentGetterMethod;
        if (cached != null && cached.getDeclaringClass().isAssignableFrom(cls)) {
            Object res = invokeMethodSafe(cached, msgItem);
            return (res instanceof SpannableStringBuilder) ? (SpannableStringBuilder) res : null;
        }
        Method m = findMethodInHierarchy(cls, sContentGetterName);
        if (m != null && SpannableStringBuilder.class.isAssignableFrom(m.getReturnType())) {
            m.setAccessible(true);
            sContentGetterMethod = m;
            Object res = invokeMethodSafe(m, msgItem);
            return (res instanceof SpannableStringBuilder) ? (SpannableStringBuilder) res : null;
        }
        PLog.once(TAG, "content_getter_miss", "未找到 GrayTipsMsgItem 文本 getter: " + sContentGetterName);
        return null;
    }

    private static MsgRecord getMsgRecord(Object msgItem) {
        Class<?> cls = msgItem.getClass();
        Method cached = sGetMsgRecordMethod;
        if (cached != null && cached.getDeclaringClass().isAssignableFrom(cls)) {
            Object res = invokeMethodSafe(cached, msgItem);
            return (res instanceof MsgRecord) ? (MsgRecord) res : null;
        }
        Method m = findMethodInHierarchy(cls, "getMsgRecord");
        if (m != null) {
            m.setAccessible(true);
            sGetMsgRecordMethod = m;
            Object res = invokeMethodSafe(m, msgItem);
            return (res instanceof MsgRecord) ? (MsgRecord) res : null;
        }
        return null;
    }

    private static String invokeNoArgString(Object msgItem, boolean isFrom) {
        Class<?> cls = msgItem.getClass();
        Method cached = isFrom ? sFromUidMethod : sToUidMethod;
        if (cached != null && cached.getDeclaringClass().isAssignableFrom(cls)) {
            Object res = invokeMethodSafe(cached, msgItem);
            return (res instanceof String) ? (String) res : null;
        }
        String name = isFrom ? sFromUidMethodName : sToUidMethodName;
        Method m = findMethodInHierarchy(cls, name);
        if (m != null && m.getReturnType() == String.class) {
            m.setAccessible(true);
            if (isFrom) {
                sFromUidMethod = m;
            } else {
                sToUidMethod = m;
            }
            Object res = invokeMethodSafe(m, msgItem);
            return (res instanceof String) ? (String) res : null;
        }
        PLog.once(TAG, "uid_getter_miss_" + isFrom, "未找到 GrayTipsMsgItem uid getter: " + name);
        return null;
    }

    private static Method findMethodInHierarchy(Class<?> cls, String name) {
        if (cls == null || TextUtils.isEmpty(name)) return null;
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                return cur.getDeclaredMethod(name);
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    private static Field resolveFieldInHierarchy(Class<?> cls, String name) {
        if (cls == null || TextUtils.isEmpty(name)) return null;
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static Field resolveGrayTipElemField(Class<?> cls) {
        if (sGrayTipElemField == null) sGrayTipElemField = resolveFieldInHierarchy(cls, "grayTipElement");
        return sGrayTipElemField;
    }

    private static Field resolveXmlElemField(Class<?> cls) {
        if (sXmlElemField == null) sXmlElemField = resolveFieldInHierarchy(cls, "xmlElement");
        return sXmlElemField;
    }

    private static Field resolveBusiIdField(Class<?> cls) {
        if (sBusiIdField == null) sBusiIdField = resolveFieldInHierarchy(cls, "busiId");
        return sBusiIdField;
    }

    private static Field resolveBusiTypeField(Class<?> cls) {
        if (sBusiTypeField == null) sBusiTypeField = resolveFieldInHierarchy(cls, "busiType");
        return sBusiTypeField;
    }

    private static Field resolveTemplParamField(Class<?> cls) {
        if (sTemplParamField == null) sTemplParamField = resolveFieldInHierarchy(cls, "templParam");
        return sTemplParamField;
    }

    private static Object invokeMethodSafe(Method m, Object target) {
        try {
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readField(Object obj, Field f) {
        if (obj == null || f == null) return null;
        try {
            return f.get(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long readLongField(Object obj, Field f) {
        Object val = readField(obj, f);
        return (val instanceof Number) ? ((Number) val).longValue() : -1L;
    }

    private static long parsePositiveLong(String s) {
        if (TextUtils.isEmpty(s)) return -1L;
        try {
            long v = Long.parseLong(s.trim());
            return v > 0L ? v : -1L;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    private static Context safeContext(Context ctx) {
        return ctx != null ? ctx : AppContext.get();
    }

    private static void ensureBlendReflectInit() {
        if (sBlendReflectReady || Build.VERSION.SDK_INT < 29) return;
        sBlendReflectReady = true;
        try {
            Class<?> blendModeCls = Class.forName("android.graphics.BlendMode");
            sGetBlendModeMethod = TextPaint.class.getMethod("getBlendMode");
            sSetBlendModeMethod = TextPaint.class.getMethod("setBlendMode", blendModeCls);

            Class<?> quiBlendCls = Class.forName(CLS_QUI_BLEND, false, QuickReplyPaiYiPaiModule.class.getClassLoader());
            for (Method m : quiBlendCls.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                if (m.getReturnType() != Integer.class) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 2 && p[0] == String.class && p[1] == blendModeCls) {
                    m.setAccessible(true);
                    sResolveBlendColorMethod = m;
                    break;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static final class ReplyPokeSpan extends ClickableSpan {
        private final PokeTarget target;

        ReplyPokeSpan(PokeTarget target) {
            this.target = target;
        }

        @Override
        public void onClick(View widget) {
            if (!isModuleActive()) return;
            long now = SystemClock.elapsedRealtime();
            if (now - sLastClickElapsedMs < CLICK_DEBOUNCE_MS) return;
            sLastClickElapsedMs = now;
            sendPokeWithoutCooldown(widget != null ? widget.getContext() : null, target);
        }

        @Override
        public void updateDrawState(TextPaint ds) {
            if (ds == null) return;
            int color = ds.linkColor;
            if (Build.VERSION.SDK_INT >= 29) {
                ensureBlendReflectInit();
                try {
                    if (sGetBlendModeMethod != null) {
                        Object blendMode = sGetBlendModeMethod.invoke(ds);
                        if (blendMode != null) {
                            Integer blended = null;
                            if (sResolveBlendColorMethod != null) {
                                Object res = sResolveBlendColorMethod.invoke(null, "text_link", blendMode);
                                if (res instanceof Integer) blended = (Integer) res;
                            }
                            if (blended != null) {
                                color = blended;
                            } else if (sSetBlendModeMethod != null) {
                                sSetBlendModeMethod.invoke(ds, new Object[]{null});
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            ds.setColor(color);
            ds.setUnderlineText(false);
        }
    }
}