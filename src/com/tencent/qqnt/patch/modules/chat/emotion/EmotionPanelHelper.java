package com.tencent.qqnt.patch.modules.chat.emotion;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.AdapterView;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.modules.chat.EmotionSaveModule;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ToastHelper;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 新旧分享面板按钮注入、可见性放行、预览页点击分流与隐藏开关过滤
 */
public final class EmotionPanelHelper {

    private static final String TAG = EmotionSaveModule.TAG;
    private static final String DISABLE_DOWNLOAD_KEY = "emotion_download_disable_8980_887036489";
    private static final String ACTION_SAVE_TO_PHONE = "save_to_phone";
    private static final int LEGACY_ACTION_SAVE_TO_PHONE = 0x27;

    private static final Set<String> KNOWN_EMOTE_ACTION_KEYS = new HashSet<>(Arrays.asList(
            "add_emote", "check_emoji", "locate_chat", "report_abuse", "favorite"
    ));
    private static final Set<String> KNOWN_CHANNEL_KEYS = new HashSet<>(Arrays.asList(
            "qqfriend", "qqchannel", "weixin", "weixincircle",
            "qzoneshuoshuo", "qzonealbum", "mypc", "weiyun",
            "otherapp", "redbook", "browser"
    ));

    private static volatile int sCachedDownloadIconResId = -1;

    private interface ContextFileExtractor {
        File extract(Context ctx) throws Exception;
    }

    private EmotionPanelHelper() {}

    // =========================================================================
    // 1. 隐藏下载开关放行
    // =========================================================================

    public static Boolean filterUnitedConfigSwitch(Object unitedConfig, String key, Boolean defVal) {
        if (EmotionSaveModule.isModuleActive() && DISABLE_DOWNLOAD_KEY.equals(key)) {
            return Boolean.FALSE;
        }
        if (unitedConfig != null) {
            try {
                Method m = unitedConfig.getClass().getMethod("isSwitchOn", String.class, Boolean.class);
                Object res = m.invoke(unitedConfig, key, defVal);
                if (res instanceof Boolean) return (Boolean) res;
            } catch (Throwable t) {
                PLog.w(TAG, "filterUnitedConfigSwitch 回退调用异常: " + t.getMessage());
            }
        }
        return defVal != null ? defVal : Boolean.FALSE;
    }

    public static boolean filterFreesiaSwitch(Object freesiaWrapper, String key, boolean defVal) {
        if (EmotionSaveModule.isModuleActive() && DISABLE_DOWNLOAD_KEY.equals(key)) {
            return false;
        }
        if (freesiaWrapper != null) {
            try {
                Method m = freesiaWrapper.getClass().getMethod("isSwitchOn", String.class, boolean.class);
                Object res = m.invoke(freesiaWrapper, key, defVal);
                if (res instanceof Boolean) return (Boolean) res;
            } catch (Throwable t) {
                PLog.w(TAG, "filterFreesiaSwitch 回退调用异常: " + t.getMessage());
            }
        }
        return defVal;
    }

    // =========================================================================
    // 2. 新版分享面板场景配置注入 save_to_phone
    // =========================================================================

    @SuppressWarnings("unchecked")
    public static List injectSaveActionToScene(String sceneId, List actions) {
        if (!EmotionSaveModule.isModuleActive() || !isEmotionDetailScene(sceneId)) {
            return actions;
        }
        try {
            List result = (actions != null) ? new ArrayList(actions) : new ArrayList();
            Object templateItem = null;
            for (Object item : result) {
                if (item == null) continue;
                String id = extractActionId(item);
                if (ACTION_SAVE_TO_PHONE.equals(id)) return result;
                if (templateItem == null || "add_emote".equals(id)) templateItem = item;
            }

            Object saveItem = buildSaveActionItem(templateItem);
            if (saveItem != null) {
                int insertIdx = result.isEmpty() ? 0 : 1;
                result.add(insertIdx, saveItem);
                PLog.d(TAG, "已向分享面板场景注入 save_to_phone: " + sceneId);
            }
            return result;
        } catch (Throwable t) {
            PLog.w(TAG, "injectSaveActionToScene 异常: " + t.getMessage());
            return actions;
        }
    }

    private static boolean isEmotionDetailScene(String sceneId) {
        if (sceneId == null || sceneId.isEmpty()) return false;
        if (sceneId.startsWith("emote_detail")) return true;
        return sceneId.startsWith("pindao_") && sceneId.contains("emoji");
    }

    private static String extractActionId(Object actionItem) {
        for (String getter : new String[]{"getActionId", "a"}) {
            String val = EmotionReflect.invokeNoArgString(actionItem, getter);
            if (val != null && !val.isEmpty()) return val;
        }
        for (Class<?> c = actionItem.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() == String.class && !Modifier.isStatic(f.getModifiers())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(actionItem);
                        if (v instanceof String) return (String) v;
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static Object buildSaveActionItem(Object templateItem) {
        try {
            Class<?> itemClass = (templateItem != null)
                    ? templateItem.getClass()
                    : Class.forName("com.tencent.mobileqq.sharepanel.action.a");
            Constructor<?> ctor = itemClass.getConstructor(String.class, int.class, CharSequence.class);
            int iconResId = resolveDownloadIconResId();
            Object saveItem = ctor.newInstance(ACTION_SAVE_TO_PHONE, iconResId, "保存到手机");

            if (templateItem != null) {
                Class<?> superCls = itemClass.getSuperclass();
                if (superCls != null && superCls != Object.class) {
                    for (Field f : superCls.getDeclaredFields()) {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        Class<?> ft = f.getType();
                        if (ft == boolean.class || ft.getName().endsWith("ShareDataType")) {
                            try {
                                f.setAccessible(true);
                                f.set(saveItem, f.get(templateItem));
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            }
            return saveItem;
        } catch (Throwable t) {
            PLog.w(TAG, "buildSaveActionItem 失败: " + t.getMessage());
            return null;
        }
    }

    private static int resolveDownloadIconResId() {
        if (sCachedDownloadIconResId > 0) return sCachedDownloadIconResId;
        Context ctx = AppContext.get();
        if (ctx == null) return 0;
        String pkg = ctx.getPackageName();
        for (String name : new String[]{
                "qui_download",
                "qui_download_icon_primary",
                "qui_save",
                "qui_download_selector"
        }) {
            try {
                int id = ctx.getResources().getIdentifier(name, "drawable", pkg);
                if (id != 0) {
                    sCachedDownloadIconResId = id;
                    return id;
                }
            } catch (Throwable ignored) {}
        }
        return android.R.drawable.stat_sys_download;
    }

    // =========================================================================
    // 3. 新版分享面板 show() 前放行可见性与拦截器挂载
    // =========================================================================

    public static void onBeforeShowNewSharePanel(Object sharePanel) {
        if (!EmotionSaveModule.isModuleActive() || sharePanel == null) return;
        try {
            Object param = EmotionReflect.findFieldValueByTypeName(sharePanel, "SharePanelParam");
            if (param == null) return;
            unhideSaveActionOnParam(param);

            String sceneId = resolveEmotionSceneIdFromParam(param);
            if (isMarketFaceScene(sceneId) || hasMarketFaceShareProvider(param, sharePanel)) {
                installNewSharePanelSaveInterceptor(
                        sharePanel,
                        param,
                        "ChatMarketFace",
                        ctx -> resolveMarketFacePreviewFileFromSharePanel(ctx, param, sharePanel),
                        "表情文件尚未加载完成，请稍后重试");
                return;
            }

            Object favPreview = findNonMsgEmotionPreviewInGraph(param, 4);
            if (favPreview != null) {
                installNewSharePanelSaveInterceptor(
                        sharePanel,
                        param,
                        "FavPreview",
                        ctx -> {
                            Object emoInfo = extractEmoticonInfoFromPreview(null, favPreview);
                            return emoInfo != null ? EmotionBatchHelper.extractFavoriteEmotionFile(ctx, emoInfo) : null;
                        },
                        "表情文件尚未加载完成，请稍后重试");
            }
        } catch (Throwable t) {
            PLog.w(TAG, "onBeforeShowNewSharePanel 异常: " + t.getMessage());
        }
    }

    private static String resolveEmotionSceneIdFromParam(Object param) {
        if (param == null) return null;
        for (Class<?> c = param.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(param);
                    if (v instanceof String && isEmotionDetailScene((String) v)) {
                        return (String) v;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    public static void prepareEsFavPreviewSharePanel(Object sharePanel) {
        if (!EmotionSaveModule.isModuleActive() || sharePanel == null) return;
        try {
            Object param = EmotionReflect.findFieldValueByTypeName(sharePanel, "SharePanelParam");
            unhideSaveActionOnParam(param != null ? param : sharePanel);
            final Object previewItem = resolveEsPreviewItem(sharePanel);
            if (previewItem != null) {
                installNewSharePanelSaveInterceptor(
                        sharePanel,
                        param,
                        "EsFavPreview",
                        ctx -> EmotionBatchHelper.resolveEsFavItemFile(ctx, previewItem),
                        "保存失败：无法提取表情文件");
            } else {
                PLog.w(TAG, "prepareEsFavPreviewSharePanel 未在 SharePanel 中定位到预览条目");
            }
        } catch (Throwable t) {
            PLog.w(TAG, "prepareEsFavPreviewSharePanel 异常: " + t.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static void unhideSaveActionOnParam(Object param) {
        if (param == null) return;
        try {
            Object modifier = EmotionReflect.findFieldValueByTypeName(param, "ShareActionDynamicModifier");
            if (modifier == null) return;

            List<Map<Object, Object>> statusMaps = new ArrayList<>();
            Map<Object, Object> matchedActionMap = null;
            Map<Object, Object> preferredActionMap = null;

            for (Field f : modifier.getClass().getDeclaredFields()) {
                try {
                    if (Modifier.isStatic(f.getModifiers()) || !Map.class.isAssignableFrom(f.getType())) continue;
                    // 优先按泛型签名剔除 Map<String, CharSequence> 等非 Integer 状态表（即使当前为空）
                    if (!isEligibleIntStatusMapField(f)) continue;
                    f.setAccessible(true);
                    Object val = f.get(modifier);
                    if (!(val instanceof Map)) continue;
                    Map<Object, Object> map = (Map<Object, Object>) val;

                    boolean invalidValue = false;
                    boolean hitKnownAction = false;
                    boolean hitKnownChannel = false;
                    for (Map.Entry<Object, Object> entry : map.entrySet()) {
                        Object ev = entry.getValue();
                        if (ev != null && !(ev instanceof Integer)) {
                            invalidValue = true;
                            break;
                        }
                        if (entry.getKey() instanceof String) {
                            String key = (String) entry.getKey();
                            if (KNOWN_EMOTE_ACTION_KEYS.contains(key)) {
                                hitKnownAction = true;
                            } else if (KNOWN_CHANNEL_KEYS.contains(key)) {
                                hitKnownChannel = true;
                            }
                        }
                    }
                    if (invalidValue || hitKnownChannel) continue;
                    if (hitKnownAction) {
                        matchedActionMap = map;
                        break;
                    }
                    String fName = f.getName();
                    if (preferredActionMap == null
                            && ("actionStatusMap".equals(fName) || "statusMap".equals(fName) || "d".equals(fName))) {
                        preferredActionMap = map;
                    }
                    statusMaps.add(map);
                } catch (Throwable ignored) {}
            }

            if (matchedActionMap != null) {
                matchedActionMap.put(ACTION_SAVE_TO_PHONE, 0);
            } else if (preferredActionMap != null) {
                preferredActionMap.put(ACTION_SAVE_TO_PHONE, 0);
            } else if (!statusMaps.isEmpty()) {
                // 仅写入第一个候选 action 状态表，绝不污染 channel 状态表与 label 表
                statusMaps.get(0).put(ACTION_SAVE_TO_PHONE, 0);
            }
        } catch (Throwable t) {
            PLog.w(TAG, "unhideSaveActionOnParam 异常: " + t.getMessage());
        }
    }

    private static boolean isEligibleIntStatusMapField(Field f) {
        try {
            Type gType = f.getGenericType();
            if (!(gType instanceof ParameterizedType)) {
                return true;
            }
            Type[] args = ((ParameterizedType) gType).getActualTypeArguments();
            if (args.length != 2) return true;
            Type valType = args[1];
            if (valType instanceof WildcardType) {
                Type[] upper = ((WildcardType) valType).getUpperBounds();
                valType = (upper.length > 0) ? upper[0] : Object.class;
            }
            if (valType instanceof Class<?>) {
                Class<?> vc = (Class<?>) valType;
                return vc == Integer.class || vc == int.class || vc == Object.class;
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isMarketFaceScene(String sceneId) {
        if (sceneId == null || sceneId.isEmpty()) return false;
        return sceneId.contains("market_face")
                || (sceneId.startsWith("pindao_") && sceneId.contains("market"));
    }

    // =========================================================================
    // 4. 旧版分享面板 (ShareActionSheet) 与预览菜单点击分流
    // =========================================================================

    @SuppressWarnings("unchecked")
    public static void ensureLegacySaveAction(List actionList) {
        if (!EmotionSaveModule.isModuleActive() || actionList == null) return;
        try {
            for (Object item : actionList) {
                if (item == null) continue;
                if (item.getClass().getField("action").getInt(item) == LEGACY_ACTION_SAVE_TO_PHONE) return;
            }
            Class<?> itemCls = Class.forName("com.tencent.mobileqq.utils.ShareActionSheetBuilder$ActionSheetItem");
            Object saveItem = itemCls.getMethod("build", int.class).invoke(null, LEGACY_ACTION_SAVE_TO_PHONE);
            if (saveItem != null) {
                actionList.add(Math.min(2, actionList.size()), saveItem);
            }
        } catch (Throwable t) {
            PLog.w(TAG, "ensureLegacySaveAction 异常: " + t.getMessage());
        }
    }

    public static boolean shouldShowPreviewMoreBtn(Object host, boolean origShow) {
        if (origShow || !EmotionSaveModule.isModuleActive() || host == null) return origShow;
        try {
            if (isKeySourceOne(host) || !isNeedMoreBtnEnabled(host)) return false;
            Object previewData = resolveCurrentPreviewData(host);
            boolean allow = (previewData != null)
                    ? !hasMessageRecordField(previewData)
                    : isLegacyFavPreviewStaticState(host);
            if (allow) {
                PLog.d(TAG, "恢复收藏预览右上角菜单按钮: " + host.getClass().getSimpleName());
            }
            return allow;
        } catch (Throwable t) {
            PLog.w(TAG, "shouldShowPreviewMoreBtn 异常: " + t.getMessage());
            return false;
        }
    }

    public static boolean handlePreviewMenuSave(Object host, int action, Object actionSheetItem) {
        if (!EmotionSaveModule.isModuleActive() || host == null) return false;
        int resolvedAction = action;
        if (resolvedAction != LEGACY_ACTION_SAVE_TO_PHONE && actionSheetItem != null) {
            resolvedAction = EmotionReflect.readIntField(actionSheetItem, "action", resolvedAction);
        }
        if (resolvedAction != LEGACY_ACTION_SAVE_TO_PHONE) return false;

        Object previewData = resolveCurrentPreviewData(host);
        if (previewData == null) return false;
        if (hasMessageRecordField(previewData) && !isMarketFacePreview(host, previewData)) {
            return false;
        }

        Object emoInfo = extractEmoticonInfoFromPreview(host, previewData);
        if (emoInfo != null) {
            final Activity activity = EmotionReflect.resolveActivity(host);
            if (activity == null || activity.isFinishing()) {
                PLog.w(TAG, "handlePreviewMenuSave 未获取到有效 Activity");
                return true;
            }
            EmotionImageHelper.runAsyncSingleFileSave(
                    activity,
                    emoInfo.getClass().getSimpleName(),
                    () -> EmotionBatchHelper.extractFavoriteEmotionFile(activity, emoInfo),
                    "保存收藏表情异常");
            return true;
        }

        Activity activity = EmotionReflect.resolveActivity(host);
        if (activity != null && !activity.isFinishing()) {
            AppContext.runOnUIThread(() ->
                    ToastHelper.showError(activity, "表情文件尚未加载完成，请稍后重试"));
        }
        PLog.w(TAG, "handlePreviewMenuSave 未解析到目标表情数据: host=" + host.getClass().getName());
        return true;
    }

    // =========================================================================
    // 5. 内部辅助：预览数据与分享面板拦截器
    // =========================================================================

    private static Object resolveCurrentPreviewData(Object host) {
        if (host == null) return null;
        for (Class<?> c = host.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Method m : c.getDeclaredMethods()) {
                    try {
                        if (m.getParameterTypes().length != 0) continue;
                        Class<?> ret = m.getReturnType();
                        if (ret == void.class || ret.isPrimitive()) continue;
                        if (ret.getName().startsWith("com.tencent.mobileqq.emotionintegrate.")
                                && EmotionReflect.hasMethodReturningType(ret, "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
                            m.setAccessible(true);
                            Object v = m.invoke(host);
                            if (v != null) return v;
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        try {
            Object layerItem = EmotionReflect.readObjectField(host, "mCurrentSelectedItem");
            if (layerItem != null) {
                Object extra = layerItem.getClass().getMethod("getExtraData").invoke(layerItem);
                if (extra != null) return extra;
            }
        } catch (Throwable ignored) {}
        for (Class<?> c = host.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        if (AdapterView.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object adapterView = f.get(host);
                            if (adapterView != null) {
                                Object selected = adapterView.getClass().getMethod("getSelectedItem").invoke(adapterView);
                                if (selected != null) return selected;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static Field findMessageRecordField(Class<?> cls) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (EmotionReflect.isSubclassOfName(f.getType(), "com.tencent.mobileqq.data.MessageRecord")) {
                        f.setAccessible(true);
                        return f;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static boolean hasMessageRecordField(Object previewData) {
        return previewData != null && findMessageRecordField(previewData.getClass()) != null;
    }

    private static Object resolveMessageRecordField(Object previewData) {
        if (previewData == null) return null;
        try {
            Field f = findMessageRecordField(previewData.getClass());
            return f != null ? f.get(previewData) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isMarketFaceMsgRecord(Object msgRecord) {
        if (msgRecord == null) return false;
        return EmotionReflect.isSubclassOfName(msgRecord.getClass(), "com.tencent.mobileqq.data.MessageForMarketFace")
                || EmotionReflect.readObjectField(msgRecord, "mMarkFaceMessage") != null;
    }

    private static boolean isMarketFacePreview(Object host, Object previewData) {
        Object msgRecord = resolveMessageRecordField(previewData);
        if (msgRecord != null) {
            return isMarketFaceMsgRecord(msgRecord);
        }
        Object emoInfo = extractEmoticonInfoFromPreview(host, previewData);
        return emoInfo != null && (emoInfo.getClass().getName().endsWith("PicEmoticonInfo")
                || EmotionReflect.isInstanceOfName(emoInfo, "com.tencent.mobileqq.emoticonview.IPicEmoticonInfo"));
    }

    private static Object extractEmoticonInfoFromPreview(Object host, Object previewData) {
        if (previewData != null) {
            for (Class<?> c = previewData.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (EmotionReflect.isSubclassOfName(f.getType(), "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
                        try {
                            f.setAccessible(true);
                            Object v = f.get(previewData);
                            if (v != null) return v;
                        } catch (Throwable ignored) {}
                    }
                }
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getParameterTypes().length == 0
                            && EmotionReflect.isSubclassOfName(m.getReturnType(), "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
                        try {
                            m.setAccessible(true);
                            Object v = m.invoke(previewData);
                            if (v != null) return v;
                        } catch (Throwable ignored) {}
                    }
                }
            }
            Object msgRecord = resolveMessageRecordField(previewData);
            Object mfMsg = EmotionReflect.readObjectField(msgRecord, "mMarkFaceMessage");
            if (mfMsg != null) {
                Object queried = EmotionBatchHelper.queryEmoticonInfoSync(mfMsg);
                if (queried != null) return queried;
            }
        }
        if (host != null) {
            for (Class<?> c = host.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (EmotionReflect.isSubclassOfName(f.getType(), "com.tencent.mobileqq.emoticonview.EmoticonInfo")
                            || f.getType().getName().endsWith("IPicEmoticonInfo")) {
                        try {
                            f.setAccessible(true);
                            Object v = f.get(host);
                            if (v != null) return v;
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
        if (previewData == null || isMarketFaceMsgRecord(resolveMessageRecordField(previewData))) {
            Object staticInfo = EmotionReflect.readStaticFieldByTypeSuffix(
                    "com.tencent.mobileqq.emotionintegrate.AIOEmotionFragment", "IPicEmoticonInfo");
            if (staticInfo != null) return staticInfo;
            return EmotionReflect.readStaticFieldByTypeSuffix(
                    "com.tencent.mobileqq.emotionintegrate.aioemotionpart.v", "IPicEmoticonInfo");
        }
        return null;
    }

    private static boolean hasEmoticonInfoFieldOrMethod(Class<?> cls) {
        if (EmotionReflect.hasMethodReturningType(cls, "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
            return true;
        }
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())
                        && EmotionReflect.isSubclassOfName(f.getType(), "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isEmotionPreviewDataObject(Object obj) {
        if (obj == null) return false;
        String clsName = obj.getClass().getName();
        return (clsName.startsWith("com.tencent.mobileqq.emotionintegrate.") || clsName.contains("PreviewData"))
                && hasEmoticonInfoFieldOrMethod(obj.getClass());
    }

    private static Object findNonMsgEmotionPreviewInGraph(Object root, int maxDepth) {
        for (Object node : EmotionReflect.collectGraphObjects(root, maxDepth)) {
            if (isEmotionPreviewDataObject(node) && !hasMessageRecordField(node)) {
                return node;
            }
        }
        return null;
    }

    private static boolean hasMarketFaceShareProvider(Object param, Object sharePanel) {
        for (Object node : EmotionReflect.collectGraphObjects(param, 4)) {
            if (isEmotionPreviewDataObject(node) && isMarketFacePreview(sharePanel, node)) return true;
            String clsName = node.getClass().getName();
            if (clsName.endsWith("MarketFaceShareData") || clsName.endsWith("MessageForMarketFace")) return true;
        }
        return false;
    }

    private static File resolveMarketFacePreviewFileFromSharePanel(Context ctx, Object param, Object sharePanel) {
        for (Object node : EmotionReflect.collectGraphObjects(param, 4)) {
            if (isEmotionPreviewDataObject(node)) {
                Object emoInfo = extractEmoticonInfoFromPreview(sharePanel, node);
                if (emoInfo != null) {
                    File f = EmotionBatchHelper.extractFavoriteEmotionFile(ctx, emoInfo);
                    if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                }
                Object msgRecord = resolveMessageRecordField(node);
                Object mfMsg = EmotionReflect.readObjectField(msgRecord, "mMarkFaceMessage");
                if (mfMsg != null) {
                    Object qInfo = EmotionBatchHelper.queryEmoticonInfoSync(mfMsg);
                    if (qInfo != null) {
                        File f = EmotionBatchHelper.extractFromPicEmoticonInfoWithDownload(qInfo, ctx);
                        if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                    }
                }
            }
        }
        Object staticEmo = extractEmoticonInfoFromPreview(null, null);
        if (staticEmo != null) {
            File f = EmotionBatchHelper.extractFavoriteEmotionFile(ctx, staticEmo);
            if (EmotionImageHelper.isNonEmptyFile(f)) return f;
        }
        Object shareData = queryShareDataProviderMarketFace(param);
        if (shareData != null) {
            Object emoticon = EmotionReflect.findFieldValueByTypeName(shareData, "Emoticon");
            if (emoticon != null) {
                String epId = EmotionReflect.readStringField(emoticon, "epId");
                String eId = EmotionReflect.readStringField(emoticon, "eId");
                File f = EmotionBatchHelper.resolveMarketFaceByEpAndEid(ctx, epId, eId, null, null, null);
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                boolean isApng = EmotionReflect.readBooleanField(emoticon, "isAPNG");
                f = EmotionBatchHelper.tryDownloadEmoticonWithRetry(emoticon, isApng,
                        () -> EmotionBatchHelper.resolveMarketFaceByEpAndEid(ctx, epId, eId, null, null, null));
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
            }
            Object mfMsg = EmotionReflect.findFieldValueByTypeName(shareData, "MarkFaceMessage");
            if (mfMsg != null) {
                Object qInfo = EmotionBatchHelper.queryEmoticonInfoSync(mfMsg);
                if (qInfo != null) {
                    File f = EmotionBatchHelper.extractFromPicEmoticonInfoWithDownload(qInfo, ctx);
                    if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                }
            }
        }
        return null;
    }

    private static Object queryShareDataProviderMarketFace(Object param) {
        try {
            Class<?> cbIface = Class.forName("com.tencent.mobileqq.sharepanel.share.provider.c");
            final Object[] holder = new Object[1];
            Object cbProxy = Proxy.newProxyInstance(
                    cbIface.getClassLoader(),
                    new Class<?>[]{cbIface},
                    (p, m, args) -> {
                        if ("invoke".equals(m.getName()) && args != null && args.length == 1 && args[0] != null) {
                            holder[0] = args[0];
                        }
                        return EmotionReflect.defaultValueForType(m.getReturnType());
                    });
            Bundle emptyBundle = new Bundle();
            for (Object node : EmotionReflect.collectGraphObjects(param, 3)) {
                if (!EmotionReflect.isSubclassOfName(node.getClass(), "com.tencent.mobileqq.sharepanel.share.provider.a")) {
                    continue;
                }
                for (Method m : node.getClass().getMethods()) {
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length != 2 || pts[0] != cbIface || pts[1] != Bundle.class) continue;
                    if (!isMarketFaceProviderMethod(m)) continue;
                    m.setAccessible(true);
                    m.invoke(node, cbProxy, emptyBundle);
                    if (holder[0] != null) return holder[0];
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean isMarketFaceProviderMethod(Method m) {
        try {
            Type[] gTypes = m.getGenericParameterTypes();
            if (gTypes.length > 0 && gTypes[0] instanceof ParameterizedType) {
                for (Type arg : ((ParameterizedType) gTypes[0]).getActualTypeArguments()) {
                    if (arg != null && arg.toString().contains("MarketFaceShareData")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static Object resolveEsPreviewItem(Object hostOrSharePanel) {
        if (hostOrSharePanel == null) return null;
        try {
            if (EmotionBatchHelper.extractEsExtObject(hostOrSharePanel) != null) {
                return hostOrSharePanel;
            }
            List<Object> graph = EmotionReflect.collectGraphObjects(hostOrSharePanel, 6);
            for (Object node : graph) {
                if (EmotionBatchHelper.extractEsExtObject(node) != null) return node;
            }
            for (Object node : graph) {
                if (!node.getClass().getName().startsWith("com.tencent.mobileqq.esemoticonservice.")) {
                    continue;
                }
                for (Class<?> c = node.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        for (Method m : c.getDeclaredMethods()) {
                            try {
                                if (Modifier.isStatic(m.getModifiers()) || m.getParameterTypes().length != 0) continue;
                                Class<?> ret = m.getReturnType();
                                if (ret.getName().startsWith("com.tencent.mobileqq.esemoticonservice.manage.")
                                        || ret.getSimpleName().contains("PreviewItem")) {
                                    m.setAccessible(true);
                                    Object v = m.invoke(node);
                                    if (v != null && EmotionBatchHelper.extractEsExtObject(v) != null) return v;
                                }
                            } catch (Throwable ignored) {}
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean isKeySourceOne(Object host) {
        if (host == null) return false;
        Object frag = null;
        try {
            frag = host.getClass().getMethod("getHostFragment").invoke(host);
        } catch (Throwable ignored) {}
        Object target = (frag != null) ? frag : host;
        try {
            Object argsObj = target.getClass().getMethod("getArguments").invoke(target);
            if (argsObj instanceof Bundle) {
                return ((Bundle) argsObj).getInt("key_source", 0) == 1;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isNeedMoreBtnEnabled(Object host) {
        try {
            Activity act = EmotionReflect.resolveActivity(host);
            if (act != null && act.getIntent() != null) {
                Intent intent = act.getIntent();
                if (!intent.getBooleanExtra("need_more_btn", true)) return false;
                if (intent.getBooleanExtra("key_atom_msg", false)) return false;
            }
        } catch (Throwable ignored) {}
        return true;
    }

    private static boolean isLegacyFavPreviewStaticState(Object host) {
        boolean isOldFragment = host != null && host.getClass().getName().endsWith("AIOEmotionFragment");
        String[] candidates = isOldFragment
                ? new String[]{
                        "com.tencent.mobileqq.emotionintegrate.AIOEmotionFragment",
                        "com.tencent.mobileqq.emotionintegrate.aioemotionpart.v"
                }
                : new String[]{
                        "com.tencent.mobileqq.emotionintegrate.aioemotionpart.v",
                        "com.tencent.mobileqq.emotionintegrate.AIOEmotionFragment"
                };

        for (String clsName : candidates) {
            Boolean res = checkStaticFavState(clsName);
            if (res != null) return res;
        }
        return false;
    }

    private static Boolean checkStaticFavState(String clsName) {
        try {
            Class<?> cls = Class.forName(clsName);
            boolean matchedNonFinalIntOne = false;
            for (Field f : cls.getDeclaredFields()) {
                int mods = f.getModifiers();
                if (!Modifier.isStatic(mods)) continue;
                f.setAccessible(true);
                if ("com.tencent.mobileqq.emotionintegrate.ac".equals(f.getType().getName())) {
                    Object curAc = f.get(null);
                    if (curAc != null) return !hasMessageRecordField(curAc);
                } else if (f.getType() == int.class && !Modifier.isFinal(mods)) {
                    if (f.getInt(null) == 1) matchedNonFinalIntOne = true;
                }
            }
            if (matchedNonFinalIntOne) return Boolean.TRUE;
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object findExistingInterceptor(Object param, Class<?> interceptorIface) {
        if (param == null || interceptorIface == null) return null;
        for (Class<?> c = param.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(param);
                    if (v != null && interceptorIface.isInstance(v)) return v;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static void installNewSharePanelSaveInterceptor(
            final Object sharePanel,
            final Object param,
            final String logLabel,
            final ContextFileExtractor fileExtractor,
            final String failToast) {
        try {
            Method setter = null;
            Class<?> interceptorIface = null;
            for (Method m : sharePanel.getClass().getMethods()) {
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length != 1 || !pts[0].isInterface()) continue;
                try {
                    pts[0].getMethod("interceptActionClick", String.class);
                    setter = m;
                    interceptorIface = pts[0];
                    break;
                } catch (NoSuchMethodException ignored) {}
            }
            if (setter == null || interceptorIface == null) return;

            Object existingCandidate = findExistingInterceptor(param, interceptorIface);
            if (existingCandidate == null) {
                existingCandidate = findExistingInterceptor(sharePanel, interceptorIface);
            }
            final Object existing = existingCandidate;
            if (existing != null && "EmotionSavePanelInterceptor".equals(existing.toString())) return;

            ClassLoader cl = sharePanel.getClass().getClassLoader();
            Object proxy = Proxy.newProxyInstance(
                    cl,
                    new Class<?>[]{interceptorIface},
                    (p, method, args) -> {
                        String mName = method.getName();
                        if ("interceptActionClick".equals(mName) && args != null && args.length == 1) {
                            if (ACTION_SAVE_TO_PHONE.equals(String.valueOf(args[0]))) {
                                try {
                                    sharePanel.getClass().getMethod("dismiss").invoke(sharePanel);
                                } catch (Throwable ignored) {}
                                final Context appCtx = AppContext.get();
                                if (appCtx != null) {
                                    final Context workerCtx = appCtx.getApplicationContext() != null
                                            ? appCtx.getApplicationContext() : appCtx;
                                    EmotionImageHelper.runAsync(() -> {
                                        boolean ok = false;
                                        try {
                                            File srcFile = fileExtractor.extract(workerCtx);
                                            ok = EmotionImageHelper.convertAndSaveToGallery(workerCtx, srcFile);
                                        } catch (Throwable t) {
                                            PLog.w(TAG, logLabel + " 保存异常: " + t.getMessage());
                                        } finally {
                                            EmotionImageHelper.cleanupExpiredCache(workerCtx);
                                        }
                                        if (ok) {
                                            ToastHelper.showSuccess(workerCtx, "已保存到手机相册");
                                        } else {
                                            ToastHelper.showError(workerCtx, failToast);
                                        }
                                    });
                                }
                                return true;
                            }
                            return existing != null ? method.invoke(existing, args) : false;
                        }
                        if ("hashCode".equals(mName) && (args == null || args.length == 0)) {
                            return System.identityHashCode(p);
                        }
                        if ("equals".equals(mName) && args != null && args.length == 1) {
                            return p == args[0];
                        }
                        if ("toString".equals(mName) && (args == null || args.length == 0)) {
                            return "EmotionSavePanelInterceptor";
                        }
                        return existing != null
                                ? method.invoke(existing, args)
                                : EmotionReflect.defaultValueForType(method.getReturnType());
                    });
            setter.setAccessible(true);
            setter.invoke(sharePanel, proxy);
        } catch (Throwable t) {
            PLog.w(TAG, "installNewSharePanelSaveInterceptor 失败 (" + logLabel + "): " + t.getMessage());
        }
    }
}