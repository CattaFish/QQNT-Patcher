package com.tencent.qqnt.patch;

import android.view.View;
import com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener;
import com.tencent.qqnt.kernel.nativeinterface.IQQNTWrapperSession;
import com.tencent.qqnt.kernel.nativeinterface.MsgElement;
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.modules.chat.AutoRemarkApkModule;
import com.tencent.qqnt.patch.modules.chat.DoubleTapRepeatModule;
import com.tencent.qqnt.patch.modules.chat.ShowDownloadTimesModule;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

public class PatchBridge {

    private static final String TAG = "PatchBridge";
    private static final ThreadLocal<WeakReference<Object>> sCurrentFileItem = new ThreadLocal<>();

    public static void setCurrentFileItem(Object fileItem) {
        if (fileItem == null) {
            sCurrentFileItem.remove();
        } else {
            sCurrentFileItem.set(new WeakReference<>(fileItem));
        }
    }

    public static boolean isEnabled(String featureId) {
        return ConfigManager.isModuleEnabled(featureId, false);
    }

    public static boolean isSwipeRepeatEnabled() {
        return DoubleTapRepeatModule.isSwipeModeActive();
    }

    public static boolean isPlusOneModeActive() {
        return DoubleTapRepeatModule.isPlusOneModeActive();
    }

    public static boolean onLeftSwipeTrigger(Object componentObj, int scrollX) {
        return DoubleTapRepeatModule.onLeftSwipeTrigger(componentObj, scrollX);
    }

    public static boolean onFollowIconClick(Object listenerObj) {
        return DoubleTapRepeatModule.onFollowIconClick(listenerObj);
    }

    public static boolean shouldDropTroopToDo() {
        return isEnabled("troop_todo");
    }

    public static void handleDispatchRespMsg(Object msfMessagePair) {
        if (msfMessagePair == null) return;
        com.tencent.qqnt.patch.plugin.RKeyManager.onDispatchRespMsg(msfMessagePair);
        AutoRemarkApkModule.onDispatchRespMsg(msfMessagePair);
    }

    public static void handleGroupFileListResponse(Object responseObj) {
        ShowDownloadTimesModule.handleGroupFileListResponse(responseObj);
    }

    public static void handleTroopFileGetView(View view, Object adapter, int position) {
        ShowDownloadTimesModule.handleTroopFileGetView(view, adapter, position);
    }

    public static String appendDownloadCountToStatusText(String originalStatus) {
        WeakReference<Object> ref = sCurrentFileItem.get();
        Object item = (ref != null) ? ref.get() : null;
        return ShowDownloadTimesModule.appendDownloadCountToStatusText(originalStatus, item);
    }

    public static String appendDownloadCountToStatusText(String originalStatus, Object fileItemObj) {
        return ShowDownloadTimesModule.appendDownloadCountToStatusText(originalStatus, fileItemObj);
    }

    public static byte[] handleMsfPush(IQQNTWrapperSession session, String cmd, byte[] buf) {
        PatchBootstrap.ensureStarted();
        if (session != null) {
            com.tencent.qqnt.patch.plugin.MsgSender.setSession(session);
        }
        try {
            com.tencent.qqnt.patch.plugin.MsfPushEventHandler.onMsfPush(cmd, buf);
        } catch (Throwable ignored) {}
        return ModuleManager.dispatchMsfPush(session, cmd, buf);
    }

    private static volatile java.lang.reflect.Field sRspPbBufferField;
    private static volatile boolean sRspPbBufferFieldAttempted;

    public static void handleSendSSOReply(IQQNTWrapperSession session, String cmd, int ssoRetCode, Object rspInfo) {
        PatchBootstrap.ensureStarted();
        if (session != null) {
            com.tencent.qqnt.patch.plugin.MsgSender.setSession(session);
        }
        if (cmd == null || rspInfo == null) return;
        try {
            java.lang.reflect.Field f = sRspPbBufferField;
            if (f == null && !sRspPbBufferFieldAttempted) {
                sRspPbBufferFieldAttempted = true;
                try {
                    f = rspInfo.getClass().getField("pbBuffer");
                    f.setAccessible(true);
                    sRspPbBufferField = f;
                } catch (Throwable t) {
                    PLog.e(TAG, "解析 MsfRspInfo.pbBuffer 失败", t);
                    return;
                }
            }
            if (f == null) return;
            Object raw = f.get(rspInfo);
            if (!(raw instanceof byte[])) return;
            byte[] orig = (byte[]) raw;
            if (orig.length == 0) return;
            byte[] filtered = ModuleManager.dispatchSendSSOReply(session, cmd, ssoRetCode, orig);
            if (filtered != null && filtered != orig) {
                f.set(rspInfo, filtered);
            }
        } catch (Throwable t) {
            PLog.e(TAG, "handleSendSSOReply 异常", t);
        }
    }

    public static void onProfileCardMoreResume(Object activity) {
        com.tencent.qqnt.patch.ui.ProfileSettingInjector.injectProfileCardMore(activity);
    }

    public static void onMemberSettingGroups(Object fragment, Object groupsList) {
        com.tencent.qqnt.patch.ui.ProfileSettingInjector.injectMemberSettingGroups(fragment, groupsList);
    }

    public static List injectPttMenu(List menuList, Object component, String forwardItemClassName) {
        return com.tencent.qqnt.patch.modules.chat.ForwardPttModule.injectPttMenu(menuList, component, forwardItemClassName);
    }

    public static void onStartForwardMsg(Object aioMsgItem) {
        com.tencent.qqnt.patch.modules.chat.ForwardPttModule.onStartForwardMsg(aioMsgItem);
    }

    public static void onEndStartForwardMsg(boolean started) {
        com.tencent.qqnt.patch.modules.chat.ForwardPttModule.onEndStartForwardMsg(started);
    }

    public static Object onHandleAIOForward(Object allDataObj, Object targetContactsObj, String comment) {
        return com.tencent.qqnt.patch.modules.chat.ForwardPttModule.onHandleAIOForward(allDataObj, targetContactsObj, comment);
    }

    @SuppressWarnings("unchecked")
    public static void handleSendMsg(ArrayList elements) {
        if (elements == null || elements.isEmpty()) return;

        // 确保冷启动环境就绪（在未注入 MSF 推送总线时提供兜底初始化）
        PatchBootstrap.ensureStarted();
        ModuleManager.ensureInitialized();

        try {
            me.yxp.qfun.hook.api.OnSendMsg.INSTANCE.dispatch(elements);
        } catch (Throwable ignored) {}

        try {
            com.tencent.qqnt.patch.plugin.PluginManager.dispatchSendMsg(elements);
        } catch (Throwable ignored) {}
        ModuleManager.dispatchSendMsg((ArrayList<MsgElement>) elements);
    }

    public static void handleAIOMsgItem(MsgRecord record) {
        if (record == null) return;
        ModuleManager.dispatchAIOMsgItem(record);
    }

    @SuppressWarnings("unchecked")
    public static void handleRecvMsgList(List list) {
        if (list == null || list.isEmpty()) return;
        ModuleManager.dispatchRecvMsg((List<MsgRecord>) list);
    }

    public static void handleAIOShow(Object delegate) {
        PatchBootstrap.ensureStarted();
        try {
            com.tencent.qqnt.patch.plugin.AioSessionTracker.onAIOShow(delegate);
        } catch (Throwable ignored) {}
        ModuleManager.dispatchAIOShow(delegate);
    }

    public static void handleAIOHide() {
        try {
            com.tencent.qqnt.patch.plugin.AioSessionTracker.onAIOHide();
        } catch (Throwable ignored) {}
        ModuleManager.dispatchAIOHide();
    }

    public static IKernelMsgListener wrapKernelMsgListener(IKernelMsgListener original) {
        if (original == null) return null;
        try {
            ClassLoader cl = original.getClass().getClassLoader();
            if (cl == null) cl = PatchBridge.class.getClassLoader();

            return (IKernelMsgListener) Proxy.newProxyInstance(
                    cl,
                    new Class<?>[]{IKernelMsgListener.class},
                    (proxy, method, args) -> {
                        try {
                            String mName = method.getName();
                            if (("onRecvMsg".equals(mName) || "onMsgInfoListUpdate".equals(mName))
                                    && args != null && args.length > 0 && (args[0] instanceof List)) {
                                List<?> list = (List<?>) args[0];
                                handleRecvMsgList(list);
                                if ("onRecvMsg".equals(mName)) {
                                    com.tencent.qqnt.patch.plugin.PluginManager.dispatchRecvMsg(list);
                                }
                            }
                        } catch (Throwable ignored) {}

                        try {
                            return method.invoke(original, args);
                        } catch (InvocationTargetException ite) {
                            throw ite.getTargetException();
                        }
                    }
            );
        } catch (Throwable t) {
            return original;
        }
    }
}