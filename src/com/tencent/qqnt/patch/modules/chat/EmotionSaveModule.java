package com.tencent.qqnt.patch.modules.chat;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.widget.BaseAdapter;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ToastHelper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class EmotionSaveModule implements IPatchModule {

    private static final String TAG = "EmotionSave";
    public static final String FEATURE_ID = "emotion_save";
    private static final String DISABLE_DOWNLOAD_KEY = "emotion_download_disable_8980_887036489";
    private static final String ACTION_SAVE_TO_PHONE = "save_to_phone";
    private static final int LEGACY_ACTION_SAVE_TO_PHONE = 0x27;
    private static final long MAX_SINGLE_FRAME_GIF_BYTES = 4L * 1024L * 1024L;

    private static final Set<String> KNOWN_EMOTE_ACTION_KEYS = new HashSet<>(Arrays.asList(
            "add_emote", "check_emoji", "locate_chat", "report_abuse", "favorite"
    ));

    private static final ExecutorService sSaveWorker = Executors.newSingleThreadExecutor();
    private static final Random sRandom = new Random();
    private static long sLastFileNameTs = 0L;
    private static volatile int sCachedDownloadIconResId = -1;

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "表情允许保存到手机";
    }

    @Override
    public String getSubName() {
        return "所有表情菜单、收藏的表情等显示保存按钮";
    }

    @Override
    public String getCategory() {
        return CATEGORY_CHAT;
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    public static boolean isModuleActive() {
        return ConfigManager.isModuleEnabled(FEATURE_ID, false);
    }

    // =========================================================================
    // 1. 隐藏下载开关放行 (收藏页 / 聊天记录页)
    // =========================================================================

    public static Boolean filterUnitedConfigSwitch(Object unitedConfig, String key, Boolean defVal) {
        if (isModuleActive() && DISABLE_DOWNLOAD_KEY.equals(key)) {
            return Boolean.FALSE;
        }
        if (unitedConfig != null) {
            try {
                Method m = unitedConfig.getClass().getMethod("isSwitchOn", String.class, Boolean.class);
                Object res = m.invoke(unitedConfig, key, defVal);
                if (res instanceof Boolean) {
                    return (Boolean) res;
                }
            } catch (Throwable t) {
                PLog.w(TAG, "filterUnitedConfigSwitch 回退调用异常: " + t.getMessage());
            }
        }
        return defVal != null ? defVal : Boolean.FALSE;
    }

    public static boolean filterFreesiaSwitch(Object freesiaWrapper, String key, boolean defVal) {
        if (isModuleActive() && DISABLE_DOWNLOAD_KEY.equals(key)) {
            return false;
        }
        if (freesiaWrapper != null) {
            try {
                Method m = freesiaWrapper.getClass().getMethod("isSwitchOn", String.class, boolean.class);
                Object res = m.invoke(freesiaWrapper, key, defVal);
                if (res instanceof Boolean) {
                    return (Boolean) res;
                }
            } catch (Throwable t) {
                PLog.w(TAG, "filterFreesiaSwitch 回退调用异常: " + t.getMessage());
            }
        }
        return defVal;
    }

    // =========================================================================
    // 2. 新版分享面板场景配置注入 save_to_phone
    // =========================================================================

    private static boolean isEmotionDetailScene(String sceneId) {
        if (sceneId == null || sceneId.isEmpty()) {
            return false;
        }
        if (sceneId.startsWith("emote_detail")) {
            return true;
        }
        return sceneId.startsWith("pindao_") && sceneId.contains("emoji");
    }

    @SuppressWarnings("unchecked")
    public static List injectSaveActionToScene(String sceneId, List actions) {
        if (!isModuleActive() || !isEmotionDetailScene(sceneId)) {
            return actions;
        }
        try {
            List result = (actions != null) ? new ArrayList(actions) : new ArrayList();
            Object templateItem = null;
            for (Object item : result) {
                if (item == null) continue;
                String id = extractActionId(item);
                if (ACTION_SAVE_TO_PHONE.equals(id)) {
                    return result;
                }
                if (templateItem == null || "add_emote".equals(id)) {
                    templateItem = item;
                }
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

    private static String extractActionId(Object actionItem) {
        try {
            Method m = actionItem.getClass().getMethod("a");
            if (m.getReturnType() == String.class) {
                return (String) m.invoke(actionItem);
            }
        } catch (Throwable ignored) {}

        for (Class<?> c = actionItem.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() == String.class && !Modifier.isStatic(f.getModifiers())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(actionItem);
                        if (v instanceof String) {
                            return (String) v;
                        }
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
        if (sCachedDownloadIconResId > 0) {
            return sCachedDownloadIconResId;
        }
        Context ctx = AppContext.get();
        if (ctx == null) {
            return 0;
        }
        String pkg = ctx.getPackageName();
        String[] candidates = new String[]{
                "qui_download",
                "qui_download_icon_primary",
                "qui_save",
                "qui_download_selector"
        };
        for (String name : candidates) {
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
    // 3. 新版分享面板 show() 前放行 save_to_phone 可见性 (解除 a0(false) 屏蔽)
    // =========================================================================

    @SuppressWarnings("unchecked")
    public static void onBeforeShowNewSharePanel(Object sharePanel) {
        if (!isModuleActive() || sharePanel == null) {
            return;
        }
        try {
            Object param = findFieldValueByTypeName(sharePanel, "SharePanelParam");
            if (param == null) {
                return;
            }
            unhideSaveActionOnParam(param);

            String sceneId = readStringField(param, "d");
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
                            return emoInfo != null ? extractFavoriteEmotionFile(ctx, emoInfo) : null;
                        },
                        "表情文件尚未加载完成，请稍后重试");
            }
        } catch (Throwable t) {
            PLog.w(TAG, "onBeforeShowNewSharePanel 异常: " + t.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static void unhideSaveActionOnParam(Object param) {
        if (param == null) {
            return;
        }
        try {
            Object modifier = findFieldValueByTypeName(param, "ShareActionDynamicModifier");
            if (modifier == null) {
                return;
            }

            List<Map<Object, Object>> statusMaps = new ArrayList<>();
            Map<Object, Object> preferredActionMap = null;
            Map<Object, Object> matchedActionMap = null;

            for (Field f : modifier.getClass().getDeclaredFields()) {
                try {
                    if (Modifier.isStatic(f.getModifiers()) || !Map.class.isAssignableFrom(f.getType())) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object val = f.get(modifier);
                    if (!(val instanceof Map)) {
                        continue;
                    }
                    Map<Object, Object> map = (Map<Object, Object>) val;
                    boolean isActionLabelMap = false;
                    boolean hitKnownAction = false;
                    for (Map.Entry<Object, Object> entry : map.entrySet()) {
                        if (entry.getValue() instanceof CharSequence) {
                            isActionLabelMap = true;
                            break;
                        }
                        if (entry.getKey() instanceof String && KNOWN_EMOTE_ACTION_KEYS.contains(entry.getKey())) {
                            hitKnownAction = true;
                        }
                    }
                    if (isActionLabelMap) {
                        continue;
                    }
                    if (hitKnownAction) {
                        matchedActionMap = map;
                        break;
                    }
                    String fName = f.getName();
                    if (preferredActionMap == null && ("d".equals(fName) || "statusMap".equals(fName))) {
                        preferredActionMap = map;
                    }
                    statusMaps.add(map);
                } catch (Throwable ignored) {}
            }

            if (matchedActionMap != null) {
                matchedActionMap.put(ACTION_SAVE_TO_PHONE, 0);
                return;
            }
            if (preferredActionMap != null) {
                preferredActionMap.put(ACTION_SAVE_TO_PHONE, 0);
                return;
            }
            if (!statusMaps.isEmpty()) {
                statusMaps.get(0).put(ACTION_SAVE_TO_PHONE, 0);
            }
        } catch (Throwable t) {
            PLog.w(TAG, "unhideSaveActionOnParam 异常: " + t.getMessage());
        }
    }

    private static boolean isMarketFaceScene(String sceneId) {
        if (sceneId == null || sceneId.isEmpty()) {
            return false;
        }
        return sceneId.contains("market_face")
                || (sceneId.startsWith("pindao_") && sceneId.contains("market"));
    }

    private static Object findFieldValueByTypeName(Object obj, String simpleTypeName) {
        if (obj == null || simpleTypeName == null) {
            return null;
        }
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

    // =========================================================================
    // 4. 旧版分享面板 (ShareActionSheet) 补齐 0x27 保存到手机
    // =========================================================================

    @SuppressWarnings("unchecked")
    public static void ensureLegacySaveAction(List actionList) {
        if (!isModuleActive() || actionList == null) {
            return;
        }
        try {
            for (Object item : actionList) {
                if (item == null) continue;
                Field f = item.getClass().getField("action");
                if (f.getInt(item) == LEGACY_ACTION_SAVE_TO_PHONE) {
                    return;
                }
            }
            Class<?> itemCls = Class.forName("com.tencent.mobileqq.utils.ShareActionSheetBuilder$ActionSheetItem");
            Method buildMethod = itemCls.getMethod("build", int.class);
            Object saveItem = buildMethod.invoke(null, LEGACY_ACTION_SAVE_TO_PHONE);
            if (saveItem != null) {
                int idx = Math.min(2, actionList.size());
                actionList.add(idx, saveItem);
            }
        } catch (Throwable t) {
            PLog.w(TAG, "ensureLegacySaveAction 异常: " + t.getMessage());
        }
    }

    // =========================================================================
    // 5. 收藏表情保存统一接管 (聊天/频道单图预览走 QQ 原生逻辑；收藏批量、聊天记录多选及收藏独立预览走模块)
    // =========================================================================

    public static boolean shouldShowPreviewMoreBtn(Object part, boolean origShow) {
        if (origShow || !isModuleActive() || part == null) {
            return origShow;
        }
        try {
            if (isKeySourceOne(part) || !isNeedMoreBtnEnabled(part)) {
                return false;
            }
            Object previewData = resolveCurrentPreviewData(part);
            if (previewData != null) {
                return !hasMessageRecordField(previewData);
            }
            return isLegacyFavPreviewStaticState();
        } catch (Throwable t) {
            PLog.w(TAG, "shouldShowPreviewMoreBtn 异常: " + t.getMessage());
            return false;
        }
    }

    public static boolean handlePreviewMenuSave(Object host, int action, Object actionSheetItem) {
        if (!isModuleActive() || host == null) {
            return false;
        }
        int resolvedAction = action;
        if (resolvedAction != LEGACY_ACTION_SAVE_TO_PHONE && actionSheetItem != null) {
            resolvedAction = readIntField(actionSheetItem, "action", resolvedAction);
        }
        if (resolvedAction != LEGACY_ACTION_SAVE_TO_PHONE) {
            return false;
        }

        Object previewData = resolveCurrentPreviewData(host);
        if (previewData == null) {
            return false;
        }
        if (hasMessageRecordField(previewData) && !isMarketFacePreview(host, previewData)) {
            // 普通聊天/频道图片表情 (MessageForPic) 走 QQ 原生保存逻辑
            return false;
        }

        Object emoInfo = extractEmoticonInfoFromPreview(host, previewData);
        if (emoInfo != null) {
            return saveEmoticonInfoAsync(host, emoInfo);
        }

        Activity activity = resolveActivity(host);
        if (activity != null && !activity.isFinishing()) {
            AppContext.runOnUIThread(() -> ToastHelper.show(activity, "表情文件尚未加载完成，请稍后重试"));
        }
        PLog.w(TAG, "handlePreviewMenuSave 未解析到目标表情数据: host=" + host.getClass().getName());
        return true;
    }

    public static boolean tryBypassEsFavWritePermission(Object onGranted) {
        if (!isModuleActive() || android.os.Build.VERSION.SDK_INT < 29 || onGranted == null) {
            return false;
        }
        if (invokeKotlinFunction0(onGranted)) {
            PLog.i(TAG, "Android " + android.os.Build.VERSION.SDK_INT + " 已放行新版收藏表情保存权限检查");
            return true;
        }
        return false;
    }

    public static boolean handleEsFavBatchSave(List<?> paths, Object onUnselected) {
        if (!isModuleActive()) {
            return false;
        }
        Context appCtx = AppContext.get();
        if (appCtx == null) {
            return false;
        }

        final List<Object> saveTargets = collectEsFavBatchTargets(paths, onUnselected);
        if (saveTargets.isEmpty()) {
            ToastHelper.show(appCtx, "未获取到可保存的表情文件");
            invokeKotlinFunction0OnMain(onUnselected);
            return true;
        }

        ToastHelper.show(appCtx, "开始后台保存 " + saveTargets.size() + " 个收藏表情...");
        final Context workerCtx = appCtx.getApplicationContext() != null ? appCtx.getApplicationContext() : appCtx;
        final Object unselectedCb = onUnselected;

        sSaveWorker.execute(() -> {
            int ok = 0;
            int fail = 0;
            for (Object item : saveTargets) {
                try {
                    File srcFile = resolveEsFavItemFile(workerCtx, item);
                    if (srcFile != null && convertAndSaveToGallery(workerCtx, srcFile)) {
                        ok++;
                    } else {
                        fail++;
                    }
                } catch (Throwable t) {
                    fail++;
                    PLog.w(TAG, "新版收藏表情批量保存单项异常: " + t.getMessage());
                }
            }
            cleanupExpiredCache(workerCtx);
            invokeKotlinFunction0OnMain(unselectedCb);

            if (ok > 0 && fail == 0) {
                ToastHelper.show(workerCtx, "已保存 " + ok + " 个表情到相册");
            } else if (ok > 0) {
                ToastHelper.show(workerCtx, "保存完成：成功 " + ok + " 个，失败 " + fail + " 个");
            } else {
                ToastHelper.show(workerCtx, "保存失败：无法提取选中的表情文件");
            }
        });
        return true;
    }

    public static void prepareEsFavPreviewSharePanel(Object sharePanel) {
        if (!isModuleActive() || sharePanel == null) {
            return;
        }
        try {
            Object param = findFieldValueByTypeName(sharePanel, "SharePanelParam");
            unhideSaveActionOnParam(param != null ? param : sharePanel);
            final Object previewItem = resolveEsPreviewItem(sharePanel);
            if (previewItem != null) {
                installNewSharePanelSaveInterceptor(
                        sharePanel,
                        param,
                        "EsFavPreview",
                        ctx -> resolveEsFavItemFile(ctx, previewItem),
                        "保存失败：无法提取表情文件");
            } else {
                PLog.w(TAG, "prepareEsFavPreviewSharePanel 未在 SharePanel 中定位到预览条目");
            }
        } catch (Throwable t) {
            PLog.w(TAG, "prepareEsFavPreviewSharePanel 异常: " + t.getMessage());
        }
    }

    private static boolean saveEmoticonInfoAsync(Object host, Object emoInfo) {
        final Activity activity = resolveActivity(host);
        if (activity == null || activity.isFinishing()) {
            PLog.w(TAG, "saveEmoticonInfoAsync 未获取到有效 Activity");
            return true;
        }
        runAsyncSingleFileSave(
                activity,
                emoInfo.getClass().getSimpleName(),
                () -> extractFavoriteEmotionFile(activity, emoInfo),
                "保存收藏表情异常");
        return true;
    }

    private static void runAsyncSingleFileSave(
            final Activity activity,
            final String typeLabel,
            final java.util.concurrent.Callable<File> fileExtractor,
            final String errLogPrefix) {
        sSaveWorker.execute(() -> {
            try {
                cleanupExpiredCache(activity);
                File srcFile = fileExtractor.call();
                if (!isNonEmptyFile(srcFile)) {
                    AppContext.runOnUIThread(() -> ToastHelper.show(activity, "表情文件尚未加载完成，请稍后重试"));
                    return;
                }
                srcFile = maybeConvertSingleFrameGifFile(activity, srcFile);
                byte[] header = readFileHeader(srcFile, 16);
                String ext = detectImageExtension(header);
                PLog.i(TAG, "保存表情: type=" + typeLabel
                        + ", magic=" + toHex(header, 4)
                        + ", ext=" + ext
                        + ", size=" + srcFile.length());
                final File finalFile = srcFile;
                final String finalExt = ext != null ? ext : "png";
                AppContext.runOnUIThread(() -> saveFileToGallery(activity, finalFile, finalExt));
            } catch (Throwable t) {
                PLog.e(TAG, errLogPrefix, t);
                AppContext.runOnUIThread(() -> ToastHelper.show(activity, "保存表情失败"));
            }
        });
    }

    public static boolean shouldBypassFavWritePermission(Object permHelper) {
        if (!isModuleActive() || permHelper == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return false;
        }
        try {
            for (Field f : permHelper.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != String[].class) {
                    continue;
                }
                f.setAccessible(true);
                String[] perms = (String[]) f.get(permHelper);
                if (perms != null && perms.length == 1
                        && "android.permission.WRITE_EXTERNAL_STORAGE".equals(perms[0])) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // =========================================================================
    // 6. 收藏表情管理页批量保存接管 (适配 Android 10+ 分区存储、漫游收藏与商城表情)
    // =========================================================================

    public static boolean handleFavBatchSave(Object saveManager, List<?> emoticonList) {
        if (!isModuleActive()) {
            return false;
        }
        final Context appCtx = AppContext.get();
        final Activity activity = AppContext.getCurrentActivity();
        final Context ctx = (activity != null) ? activity : appCtx;
        if (ctx == null) {
            return false;
        }
        if (emoticonList == null || emoticonList.isEmpty()) {
            AppContext.runOnUIThread(() -> ToastHelper.show(ctx, "请先选择要保存的表情"));
            return true;
        }

        final List<Object> itemsCopy = new ArrayList<>(emoticonList);
        AppContext.runOnUIThread(() -> ToastHelper.show(ctx, "正在保存 " + itemsCopy.size() + " 个表情..."));

        sSaveWorker.execute(() -> {
            cleanupExpiredCache(ctx);
            int successCount = 0;
            int failCount = 0;
            for (Object emoInfo : itemsCopy) {
                if (emoInfo == null) {
                    failCount++;
                    continue;
                }
                try {
                    File file = extractFavoriteEmotionFile(ctx, emoInfo);
                    if (file != null && file.exists() && file.length() > 0) {
                        file = maybeConvertSingleFrameGifFile(ctx, file);
                        if (saveViaMediaStore(ctx, file)) {
                            successCount++;
                            continue;
                        }
                    }
                    failCount++;
                    PLog.w(TAG, "收藏表情提取或保存失败: " + emoInfo.getClass().getSimpleName());
                } catch (Throwable t) {
                    failCount++;
                    PLog.w(TAG, "收藏表情单项保存异常: " + t.getMessage());
                }
            }

            final int ok = successCount;
            final int fail = failCount;
            PLog.i(TAG, "收藏表情批量保存完成: 成功=" + ok + ", 失败=" + fail);
            AppContext.runOnUIThread(() -> {
                resetFavSelectionUI(saveManager, itemsCopy);
                String msg;
                if (ok > 0 && fail == 0) {
                    msg = "已保存 " + ok + " 个表情到手机相册";
                } else if (ok > 0) {
                    msg = "已保存 " + ok + " 个表情，失败 " + fail + " 个";
                } else {
                    msg = "保存失败，请确认表情已加载完成";
                }
                ToastHelper.show(ctx, msg);
            });
        });
        return true;
    }

    /**
     * 聊天记录表情页底栏初始化回调：在频道 (chatType=4) STICKER 模式下确保下载按钮不被硬编码隐藏。
     */
    public static void onHistoryBottomBarInit(
            android.view.ViewGroup container, int chatType, Object bottomBarType) {
        if (!isModuleActive() || container == null || chatType != 4 || bottomBarType == null) {
            return;
        }
        String typeName = (bottomBarType instanceof Enum)
                ? ((Enum<?>) bottomBarType).name()
                : String.valueOf(bottomBarType);
        if (!"STICKER".equalsIgnoreCase(typeName)) {
            return;
        }
        container.post(() -> ensureHistoryStickerDownloadVisible(container));
    }

    private static boolean ensureHistoryStickerDownloadVisible(android.view.ViewGroup root) {
        if (root == null) return false;
        int count = root.getChildCount();
        for (int i = 0; i < count; i++) {
            android.view.View child = root.getChildAt(i);
            if (child == null) continue;
            if (child instanceof android.view.ViewGroup) {
                if (ensureHistoryStickerDownloadVisible((android.view.ViewGroup) child)) {
                    return true;
                }
                continue;
            }
            CharSequence desc = child.getContentDescription();
            if (desc == null) continue;
            String normalized = desc.toString().trim().toLowerCase(java.util.Locale.ROOT);
            if (normalized.contains("下载") || normalized.contains("下載")
                    || normalized.contains("download")) {
                if (child.getVisibility() != android.view.View.VISIBLE) {
                    child.setVisibility(android.view.View.VISIBLE);
                    PLog.i(TAG, "已恢复频道聊天记录表情底栏下载按钮可见性");
                }
                return true;
            }
        }
        return false;
    }

    /**
     * 接管聊天记录表情多选批量保存 (ChatHistoryStickerAdapter)，支持散图、频道图及商城大表情。
     */
    public static boolean handleHistoryStickerBatchSave(
            android.app.Activity activity, Context context, List<?> itemModelList) {
        if (!isModuleActive()) {
            return false;
        }
        final Context ctx = activity != null ? activity : (context != null ? context : AppContext.get());
        if (ctx == null || itemModelList == null || itemModelList.isEmpty()) {
            return false;
        }

        final List<Object> itemsCopy = new ArrayList<>(itemModelList);
        PLog.i(TAG, "接管聊天记录表情多选批量保存，共 " + itemsCopy.size() + " 项");
        ToastHelper.show(ctx, "正在保存 " + itemsCopy.size() + " 个表情...");

        new Thread(() -> {
            cleanupExpiredCache(ctx);
            int successCount = 0;
            int failCount = 0;

            for (Object item : itemsCopy) {
                if (item == null) {
                    failCount++;
                    continue;
                }
                try {
                    if (saveSingleHistoryStickerItem(ctx, item)) {
                        successCount++;
                    } else {
                        failCount++;
                        PLog.w(TAG, "聊天记录表情提取或保存失败: " + item.getClass().getSimpleName());
                    }
                } catch (Throwable t) {
                    failCount++;
                    PLog.w(TAG, "聊天记录表情单项保存异常: " + t.getMessage());
                }
            }

            final int ok = successCount;
            final int fail = failCount;
            PLog.i(TAG, "聊天记录表情批量保存完成: 成功=" + ok + ", 失败=" + fail);
            final String msg;
            if (ok > 0 && fail == 0) {
                msg = "已保存 " + ok + " 个表情到手机相册";
            } else if (ok > 0) {
                msg = "已保存 " + ok + " 个表情，失败 " + fail + " 个";
            } else {
                msg = "保存失败，请确认表情已加载完成";
            }
            AppContext.runOnUIThread(() -> ToastHelper.show(ctx, msg));
        }, "EmotionSave-HistSticker").start();

        return true;
    }

    private static boolean saveSingleHistoryStickerItem(Context ctx, Object item) {
        Object msgRecord = resolveModelComponent(item, "com.tencent.qqnt.kernel.nativeinterface.MsgRecord");
        Object msgElement = resolveModelComponent(item, "com.tencent.qqnt.kernel.nativeinterface.MsgElement");
        if (msgElement == null) {
            return false;
        }

        int chatType = msgRecord != null ? readIntField(msgRecord, "chatType", 0) : 0;
        String peerUid = msgRecord != null ? readStringField(msgRecord, "peerUid") : null;
        long msgId = msgRecord != null ? readLongField(msgRecord, "msgId", 0L) : 0L;
        long elementId = readLongField(msgElement, "elementId", 0L);

        Object marketFaceElement = readObjectField(msgElement, "marketFaceElement");
        if (marketFaceElement != null) {
            File mfFile = resolveMarketFaceFile(ctx, marketFaceElement);
            if (isNonEmptyFile(mfFile) && convertAndSaveToGallery(ctx, mfFile)) {
                return true;
            }
        }

        Object picElement = readObjectField(msgElement, "picElement");
        if (picElement != null) {
            File picFile = resolvePicElementFile(ctx, picElement, msgId, peerUid, chatType, elementId);
            if (isNonEmptyFile(picFile) && convertAndSaveToGallery(ctx, picFile)) {
                return true;
            }
        }

        Object fileElement = readObjectField(msgElement, "fileElement");
        if (fileElement != null) {
            File fileEleFile = resolveFileElementFile(fileElement, msgId, peerUid, chatType, elementId);
            if (isNonEmptyFile(fileEleFile) && convertAndSaveToGallery(ctx, fileEleFile)) {
                return true;
            }
        }
        return false;
    }

    private static boolean convertAndSaveToGallery(Context ctx, File srcFile) {
        if (!isNonEmptyFile(srcFile)) return false;
        File processed = maybeConvertSingleFrameGifFile(ctx, srcFile);
        File target = isNonEmptyFile(processed) ? processed : srcFile;
        return saveViaMediaStore(ctx, target);
    }

    private static File resolveMarketFaceFile(Context ctx, Object marketFaceElement) {
        try {
            Object markFaceMsg = convertMarketFaceElementToMessage(marketFaceElement);
            if (markFaceMsg != null) {
                Object picEmoInfo = queryEmoticonInfoSync(markFaceMsg);
                if (picEmoInfo != null) {
                    File f = extractFromPicEmoticonInfo(ctx, picEmoInfo);
                    if (isNonEmptyFile(f)) return f;

                    Object emoticon = readObjectField(picEmoInfo, "emoticon");
                    if (emoticon != null) {
                        boolean isApng = readBooleanField(emoticon, "isAPNG")
                                || readBooleanField(picEmoInfo, "isAPNG");
                        tryDownloadAioEmoticon(emoticon, isApng ? 32 : 4);
                        f = extractFromPicEmoticonInfo(ctx, picEmoInfo);
                        if (isNonEmptyFile(f)) return f;

                        tryDownloadAioEmoticon(emoticon, isApng ? 4 : 32);
                        f = extractFromPicEmoticonInfo(ctx, picEmoInfo);
                        if (isNonEmptyFile(f)) return f;
                    }
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "解析商城大表情异常: " + t.getMessage());
        }

        for (String pathField : new String[]{"dynamicFacePath", "staticFacePath"}) {
            String path = readStringField(marketFaceElement, pathField);
            if (path != null && !path.isEmpty()) {
                File f = new File(path);
                if (isNonEmptyFile(f) && hasValidImageMagic(f)) {
                    return f;
                }
            }
        }
        return null;
    }

    private static Object convertMarketFaceElementToMessage(Object mfElement) {
        if (mfElement == null) return null;
        try {
            Class<?> adapterCls = Class.forName("com.tencent.qqnt.emotion.adapter.a");
            Field instField = findFieldRecursive(adapterCls, "a");
            Object adapter = instField != null ? instField.get(null) : null;
            if (adapter != null) {
                for (java.lang.reflect.Method m : adapterCls.getDeclaredMethods()) {
                    Class<?>[] params = m.getParameterTypes();
                    if (params.length == 1 && params[0].isInstance(mfElement)
                            && "com.tencent.mobileqq.data.MarkFaceMessage".equals(m.getReturnType().getName())) {
                        m.setAccessible(true);
                        Object res = m.invoke(adapter, mfElement);
                        if (res != null) return res;
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 兜底：手动构造 MarkFaceMessage
        try {
            Class<?> mfMsgCls = Class.forName("com.tencent.mobileqq.data.MarkFaceMessage");
            Object msg = mfMsgCls.getDeclaredConstructor().newInstance();
            setFieldValue(msg, "dwMSGItemType", readIntField(mfElement, "itemType", 0));
            setFieldValue(msg, "cFaceInfo", readIntField(mfElement, "faceInfo", 0));
            setFieldValue(msg, "dwTabID", readIntField(mfElement, "emojiPackageId", 0));
            setFieldValue(msg, "cSubType", readIntField(mfElement, "subType", 0));
            setFieldValue(msg, "mediaType", readIntField(mfElement, "mediaType", 0));
            setFieldValue(msg, "imageWidth", readIntField(mfElement, "imageWidth", 0));
            setFieldValue(msg, "imageHeight", readIntField(mfElement, "imageHeight", 0));
            setFieldValue(msg, "faceName", readStringField(mfElement, "faceName"));
            String emojiId = readStringField(mfElement, "emojiId");
            if (emojiId != null && !emojiId.isEmpty()) {
                setFieldValue(msg, "sbufID", hexStringToBytes(emojiId));
            }
            String key = readStringField(mfElement, "key");
            if (key != null) {
                setFieldValue(msg, "sbfKey", key.getBytes("UTF-8"));
            }
            setFieldValue(msg, "mobileparam", readObjectField(mfElement, "mobileParam"));
            Object emojiTypeObj = readObjectField(mfElement, "emojiType");
            if (emojiTypeObj instanceof Integer && ((Integer) emojiTypeObj) == 2) {
                setFieldValue(msg, "isAPNG", true);
            }
            return msg;
        } catch (Throwable t) {
            PLog.w(TAG, "构造 MarkFaceMessage 失败: " + t.getMessage());
            return null;
        }
    }

    private static Object queryEmoticonInfoSync(Object markFaceMsg) {
        Object runtime = resolveAppRuntime();
        if (runtime == null || markFaceMsg == null) return null;
        String[] serviceNames = {
                "com.tencent.qqnt.emotion.api.IEmoticonManagerService",
                "com.tencent.mobileqq.emosm.api.IEmoticonManagerService"
        };
        for (String svcName : serviceNames) {
            try {
                Class<?> svcCls = Class.forName(svcName);
                Object svc = invokeGetRuntimeService(runtime, svcCls);
                if (svc == null) continue;
                java.lang.reflect.Method syncMethod = svcCls.getMethod("syncGetEmoticonInfo", markFaceMsg.getClass());
                Object info = syncMethod.invoke(svc, markFaceMsg);
                if (info != null) return info;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static boolean tryDownloadAioEmoticon(Object emoticon, int taskType) {
        Object runtime = resolveAppRuntime();
        if (runtime == null || emoticon == null) return false;
        String[] serviceNames = {
                "com.tencent.qqnt.emotion.api.IEmojiManagerService",
                "com.tencent.mobileqq.emoticon.api.IEmojiManagerService"
        };
        for (String svcName : serviceNames) {
            try {
                Class<?> svcCls = Class.forName(svcName);
                Object svc = invokeGetRuntimeService(runtime, svcCls);
                if (svc == null) continue;
                java.lang.reflect.Method dl = svcCls.getMethod("downloadAIOEmoticon", emoticon.getClass(), int.class);
                Object res = dl.invoke(svc, emoticon, taskType);
                if (res instanceof Boolean && (Boolean) res) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static Object resolveAppRuntime() {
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

    private static Object invokeGetRuntimeService(Object runtime, Class<?> svcCls) {
        try {
            java.lang.reflect.Method m = runtime.getClass().getMethod("getRuntimeService", Class.class, String.class);
            return m.invoke(runtime, svcCls, "");
        } catch (Throwable ignored) {}
        try {
            java.lang.reflect.Method m = runtime.getClass().getMethod("getRuntimeService", Class.class);
            return m.invoke(runtime, svcCls);
        } catch (Throwable ignored) {}
        return null;
    }

    private static File resolvePicElementFile(
            Context ctx, Object picElement, long msgId, String peerUid, int chatType, long elementId) {
        String expectedPath = resolveKernelMediaPath(picElement, chatType);
        if (expectedPath != null && !expectedPath.isEmpty()) {
            File f = new File(expectedPath);
            if (isNonEmptyFile(f)) return f;
        }

        String sourcePath = readStringField(picElement, "sourcePath");
        if (sourcePath != null && !sourcePath.isEmpty()) {
            File f = new File(sourcePath);
            if (isNonEmptyFile(f)) return f;
        }

        if (msgId != 0L && peerUid != null && !peerUid.isEmpty() && elementId != 0L) {
            String downloaded = downloadRichMediaSync(msgId, peerUid, chatType, elementId, 1, 0);
            if (downloaded != null && !downloaded.isEmpty()) {
                File f = new File(downloaded);
                if (isNonEmptyFile(f)) return f;
            }
            String rechecked = resolveKernelMediaPath(picElement, chatType);
            if (rechecked != null && !rechecked.isEmpty()) {
                File f = new File(rechecked);
                if (isNonEmptyFile(f)) return f;
            }
            // 原图过期或频道特殊场景时尝试拉取高分辨率会话图
            String fallbackDl = downloadRichMediaSync(msgId, peerUid, chatType, elementId, 2, 0);
            if (fallbackDl != null && !fallbackDl.isEmpty()) {
                File f = new File(fallbackDl);
                if (isNonEmptyFile(f)) return f;
            }
        }

        Object thumbObj = readObjectField(picElement, "thumbPath");
        if (thumbObj instanceof java.util.Map) {
            File bestThumb = null;
            int bestKey = Integer.MIN_VALUE;
            for (java.util.Map.Entry<?, ?> entry : ((java.util.Map<?, ?>) thumbObj).entrySet()) {
                if (!(entry.getValue() instanceof String)) continue;
                File candidate = new File((String) entry.getValue());
                if (!isNonEmptyFile(candidate)) continue;
                int keyVal = entry.getKey() instanceof Number ? ((Number) entry.getKey()).intValue() : 0;
                if (bestThumb == null || keyVal >= bestKey) {
                    bestKey = keyVal;
                    bestThumb = candidate;
                }
            }
            if (bestThumb != null) return bestThumb;
        }
        return null;
    }

    private static File resolveFileElementFile(
            Object fileElement, long msgId, String peerUid, int chatType, long elementId) {
        String filePath = readStringField(fileElement, "filePath");
        if (filePath != null && !filePath.isEmpty()) {
            File f = new File(filePath);
            if (isNonEmptyFile(f) && hasValidImageMagic(f)) {
                return f;
            }
        }
        if (msgId != 0L && peerUid != null && !peerUid.isEmpty() && elementId != 0L) {
            String downloaded = downloadRichMediaSync(msgId, peerUid, chatType, elementId, 1, 0);
            if (downloaded != null && !downloaded.isEmpty()) {
                File f = new File(downloaded);
                if (isNonEmptyFile(f) && hasValidImageMagic(f)) {
                    return f;
                }
            }
        }
        return null;
    }

    private static String resolveKernelMediaPath(Object picElement, int chatType) {
        Object msgService = getRichMediaMsgService();
        if (msgService == null || picElement == null) return null;
        try {
            Class<?> infoCls = Class.forName("com.tencent.qqnt.kernel.nativeinterface.RichMediaFilePathInfo");
            java.lang.reflect.Constructor<?> ctor = infoCls.getConstructor(
                    int.class, int.class, String.class, String.class,
                    int.class, int.class, byte[].class, String.class, boolean.class);
            int picSubType = readIntField(picElement, "picSubType", 0);
            String md5 = readStringField(picElement, "md5HexStr");
            String fileName = readStringField(picElement, "fileName");
            String fileUuid = readStringField(picElement, "fileUuid");
            Object pathInfo = ctor.newInstance(
                    2, picSubType, md5 != null ? md5 : "", fileName != null ? fileName : "",
                    1, 0, null, fileUuid != null ? fileUuid : "", false);
            Object isAppDataPath = readObjectField(picElement, "isInApplicationDataPath");
            if (isAppDataPath instanceof Boolean) {
                setFieldValue(pathInfo, "isInApplicationDataPath", isAppDataPath);
            }

            if (chatType == 4) {
                try {
                    String guildPath = (String) msgService.getClass()
                            .getMethod("getRichMediaFilePathForGuild", infoCls)
                            .invoke(msgService, pathInfo);
                    if (guildPath != null && !guildPath.isEmpty()) {
                        return guildPath;
                    }
                } catch (Throwable ignored) {}
            }
            Object mobPath = msgService.getClass()
                    .getMethod("assembleMobileQQRichMediaFilePath", infoCls)
                    .invoke(msgService, pathInfo);
            return mobPath instanceof String ? (String) mobPath : null;
        } catch (Throwable t) {
            PLog.w(TAG, "构造媒体本地路径失败: " + t.getMessage());
            return null;
        }
    }

    private static Object getRichMediaMsgService() {
        try {
            Object svc = com.tencent.qqnt.patch.plugin.MsgSender.getMsgService();
            if (svc != null) return svc;
        } catch (Throwable ignored) {}
        try {
            Object runtime = resolveAppRuntime();
            if (runtime != null) {
                Class<?> kernelSvcCls = Class.forName("com.tencent.qqnt.kernel.api.IKernelService");
                Object kernelSvc = invokeGetRuntimeService(runtime, kernelSvcCls);
                if (kernelSvc != null) {
                    return kernelSvc.getClass().getMethod("getMsgService").invoke(kernelSvc);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String downloadRichMediaSync(
            long msgId, String peerUid, int chatType, long elementId, int downloadType, int thumbSize) {
        Object msgService = getRichMediaMsgService();
        if (msgService == null) return null;

        Long kernelListenerId = null;
        Object listenerProxy = null;
        boolean usedVoidListener = false;
        try {
            ClassLoader cl = msgService.getClass().getClassLoader();
            Class<?> listenerCls = Class.forName("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener", false, cl);
            Class<?> reqCls = Class.forName("com.tencent.qqnt.kernel.nativeinterface.RichMediaElementGetReq", false, cl);

            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicReference<String> resultPath =
                    new java.util.concurrent.atomic.AtomicReference<>(null);

            listenerProxy = java.lang.reflect.Proxy.newProxyInstance(
                    cl,
                    new Class<?>[]{listenerCls},
                    (proxy, method, args) -> {
                        String mName = method.getName();
                        if ("onRichMediaDownloadComplete".equals(mName)
                                && args != null && args.length == 1 && args[0] != null) {
                            Object info = args[0];
                            long cbMsgId = readLongField(info, "msgId", 0L);
                            long cbElemId = readLongField(info, "msgElementId", 0L);
                            if (cbMsgId == msgId && (elementId == 0L || cbElemId == elementId)) {
                                long errCode = readLongField(info, "fileErrCode", 0L);
                                String cbPath = readStringField(info, "filePath");
                                if (errCode == 0L && cbPath != null && !cbPath.isEmpty()) {
                                    resultPath.set(cbPath);
                                }
                                latch.countDown();
                            }
                            return null;
                        }
                        if ("hashCode".equals(mName) && (args == null || args.length == 0)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(mName) && args != null && args.length == 1) {
                            return proxy == args[0];
                        }
                        if ("toString".equals(mName) && (args == null || args.length == 0)) {
                            return "EmotionSaveRichMediaListener";
                        }
                        return defaultValueForType(method.getReturnType());
                    });

            try {
                java.lang.reflect.Method addLong = msgService.getClass().getMethod("addKernelMsgListener", listenerCls);
                Object idObj = addLong.invoke(msgService, listenerProxy);
                if (idObj instanceof Number) {
                    kernelListenerId = ((Number) idObj).longValue();
                }
            } catch (NoSuchMethodException e) {
                java.lang.reflect.Method addVoid = msgService.getClass().getMethod("addMsgListener", listenerCls);
                addVoid.invoke(msgService, listenerProxy);
                usedVoidListener = true;
            }

            Object req = reqCls.getDeclaredConstructor().newInstance();
            setFieldValue(req, "msgId", msgId);
            setFieldValue(req, "peerUid", peerUid);
            setFieldValue(req, "chatType", chatType);
            setFieldValue(req, "elementId", elementId);
            setFieldValue(req, "downloadType", downloadType);
            setFieldValue(req, "thumbSize", thumbSize);
            setFieldValue(req, "downSourceType", 1);
            setFieldValue(req, "triggerType", 1);

            msgService.getClass().getMethod("getRichMediaElement", reqCls).invoke(msgService, req);
            latch.await(15, java.util.concurrent.TimeUnit.SECONDS);
            return resultPath.get();
        } catch (Throwable t) {
            PLog.w(TAG, "下载聊天记录表情媒体失败: " + t.getMessage());
            return null;
        } finally {
            try {
                if (kernelListenerId != null) {
                    msgService.getClass().getMethod("removeKernelMsgListener", long.class)
                            .invoke(msgService, kernelListenerId);
                } else if (usedVoidListener && listenerProxy != null) {
                    ClassLoader cl = msgService.getClass().getClassLoader();
                    Class<?> listenerCls = Class.forName("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener", false, cl);
                    msgService.getClass().getMethod("removeMsgListener", listenerCls)
                            .invoke(msgService, listenerProxy);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static Object resolveModelComponent(Object model, String targetClassName) {
        if (model == null || targetClassName == null) return null;
        for (Class<?> cur = model.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (targetClassName.equals(f.getType().getName())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(model);
                        if (v != null) return v;
                    } catch (Throwable ignored) {}
                }
            }
        }
        for (Class<?> cur = model.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (java.lang.reflect.Method m : cur.getDeclaredMethods()) {
                if (m.getParameterTypes().length == 0
                        && targetClassName.equals(m.getReturnType().getName())) {
                    try {
                        m.setAccessible(true);
                        Object v = m.invoke(model);
                        if (v != null) return v;
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static Object readObjectField(Object target, String name) {
        if (target == null) return null;
        try {
            Field f = findFieldRecursive(target.getClass(), name);
            if (f != null) {
                f.setAccessible(true);
                return f.get(target);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String readStringField(Object target, String name) {
        Object v = readObjectField(target, name);
        return v instanceof String ? (String) v : null;
    }

    private static int readIntField(Object target, String name, int defVal) {
        Object v = readObjectField(target, name);
        return v instanceof Number ? ((Number) v).intValue() : defVal;
    }

    private static long readLongField(Object target, String name, long defVal) {
        Object v = readObjectField(target, name);
        return v instanceof Number ? ((Number) v).longValue() : defVal;
    }

    private static boolean readBooleanField(Object target, String name) {
        Object v = readObjectField(target, name);
        return v instanceof Boolean && (Boolean) v;
    }

    private static void setFieldValue(Object target, String name, Object val) {
        if (target == null) return;
        try {
            Field f = findFieldRecursive(target.getClass(), name);
            if (f != null) {
                f.setAccessible(true);
                f.set(target, val);
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isNonEmptyFile(File f) {
        return f != null && f.exists() && f.isFile() && f.length() > 0;
    }

    private static boolean hasValidImageMagic(File f) {
        if (!isNonEmptyFile(f)) return false;
        byte[] head = new byte[12];
        try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
            int n = fis.read(head);
            if (n < 4) return false;
            // PNG: 89 50 4E 47
            if ((head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') return true;
            // GIF: GIF8
            if (head[0] == 'G' && head[1] == 'I' && head[2] == 'F' && head[3] == '8') return true;
            // JPEG: FF D8 FF
            if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF) return true;
            // WEBP: RIFF....WEBP
            if (n >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                    && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') return true;
            // BMP: BM
            if (head[0] == 'B' && head[1] == 'M') return true;
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static byte[] hexStringToBytes(String hex) {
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

    private static Object defaultValueForType(Class<?> type) {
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

    private static void resetFavSelectionUI(Object saveManager, List<Object> selectedItems) {
        try {
            for (Object item : selectedItems) {
                if (item == null) continue;
                Field checkedField = findFieldRecursive(item.getClass(), "isChecked");
                if (checkedField != null && checkedField.getType() == boolean.class) {
                    checkedField.setBoolean(item, false);
                }
            }
            if (saveManager == null) return;
            for (Field f : saveManager.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object callback = f.get(saveManager);
                if (callback == null) continue;
                if (!callback.getClass().getName().contains("emosm.")) continue;
                for (Field cf : callback.getClass().getDeclaredFields()) {
                    if (Modifier.isStatic(cf.getModifiers())) continue;
                    cf.setAccessible(true);
                    Object outer = cf.get(callback);
                    if (outer instanceof BaseAdapter) {
                        ((BaseAdapter) outer).notifyDataSetChanged();
                    }
                }
                if (f.getType().isInterface()) {
                    f.set(saveManager, null);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static Object resolveCurrentPreviewData(Object host) {
        if (host == null) return null;
        // 1. AIOEmotionFMMoreActionPart (bg extends g extends RFWLayerBasePart): 调用返回 EmotionPreviewData 的 0 参方法
        for (Class<?> c = host.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Method m : c.getDeclaredMethods()) {
                    try {
                        if (m.getParameterTypes().length != 0) continue;
                        Class<?> ret = m.getReturnType();
                        if (ret == void.class || ret.isPrimitive()) continue;
                        String retName = ret.getName();
                        if (retName.startsWith("com.tencent.mobileqq.emotionintegrate.")
                                && hasMethodReturningType(ret, "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
                            m.setAccessible(true);
                            Object v = m.invoke(host);
                            if (v != null) return v;
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        // 2. RFWLayerBasePart.mCurrentSelectedItem -> getExtraData()
        try {
            Field curItemField = findFieldRecursive(host.getClass(), "mCurrentSelectedItem");
            if (curItemField != null) {
                Object layerItem = curItemField.get(host);
                if (layerItem != null) {
                    Method getExtra = layerItem.getClass().getMethod("getExtraData");
                    Object extra = getExtra.invoke(layerItem);
                    if (extra != null) return extra;
                }
            }
        } catch (Throwable ignored) {}
        // 3. AIOEmotionFragment: 查找 AdapterView (EmotionGallery) -> getSelectedItem()
        for (Class<?> c = host.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        if (android.widget.AdapterView.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object adapterView = f.get(host);
                            if (adapterView != null) {
                                Method getSel = adapterView.getClass().getMethod("getSelectedItem");
                                Object selected = getSel.invoke(adapterView);
                                if (selected != null) return selected;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static boolean hasMethodReturningType(Class<?> cls, String targetTypeName) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Method m : c.getDeclaredMethods()) {
                    try {
                        if (m.getParameterTypes().length == 0 && targetTypeName.equals(m.getReturnType().getName())) {
                            return true;
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static Object resolveMessageRecordField(Object previewData) {
        if (previewData == null) return null;
        for (Class<?> c = previewData.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        if ("com.tencent.mobileqq.data.MessageRecord".equals(f.getType().getName())
                                || isSubclassOfName(f.getType(), "com.tencent.mobileqq.data.MessageRecord")) {
                            f.setAccessible(true);
                            return f.get(previewData);
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static boolean hasMessageRecordField(Object previewData) {
        if (previewData == null) return false;
        for (Class<?> c = previewData.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        if ("com.tencent.mobileqq.data.MessageRecord".equals(f.getType().getName())
                                || isSubclassOfName(f.getType(), "com.tencent.mobileqq.data.MessageRecord")) {
                            return true;
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static boolean isMarketFacePreview(Object host, Object previewData) {
        Object msgRecord = resolveMessageRecordField(previewData);
        if (msgRecord != null) {
            String clsName = msgRecord.getClass().getName();
            if (clsName.endsWith("MessageForMarketFace")
                    || isSubclassOfName(msgRecord.getClass(), "com.tencent.mobileqq.data.MessageForMarketFace")
                    || readObjectField(msgRecord, "mMarkFaceMessage") != null) {
                return true;
            }
            if (clsName.endsWith("MessageForPic")
                    || isSubclassOfName(msgRecord.getClass(), "com.tencent.mobileqq.data.MessageForPic")) {
                return false;
            }
            return false;
        }
        Object emoInfo = extractEmoticonInfoFromPreview(host, previewData);
        return emoInfo != null && (emoInfo.getClass().getName().endsWith("PicEmoticonInfo")
                || isInstanceOfName(emoInfo, "com.tencent.mobileqq.emoticonview.IPicEmoticonInfo"));
    }

    private static Object extractEmoticonInfoFromPreview(Object host, Object previewData) {
        if (previewData != null) {
            for (Class<?> c = previewData.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (isSubclassOfName(f.getType(), "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
                        try {
                            f.setAccessible(true);
                            Object v = f.get(previewData);
                            if (v != null) return v;
                        } catch (Throwable ignored) {}
                    }
                }
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getParameterTypes().length == 0
                            && isSubclassOfName(m.getReturnType(), "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
                        try {
                            m.setAccessible(true);
                            Object v = m.invoke(previewData);
                            if (v != null) return v;
                        } catch (Throwable ignored) {}
                    }
                }
            }
            Object msgRecord = resolveMessageRecordField(previewData);
            if (msgRecord != null) {
                Object mfMsg = readObjectField(msgRecord, "mMarkFaceMessage");
                if (mfMsg != null) {
                    Object queried = queryEmoticonInfoSync(mfMsg);
                    if (queried != null) return queried;
                }
            }
        }
        if (host != null) {
            for (Class<?> c = host.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (isSubclassOfName(f.getType(), "com.tencent.mobileqq.emoticonview.EmoticonInfo")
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
        if (previewData == null || hasMarketFaceMsgRecord(previewData)) {
            Object staticInfo = readStaticFieldByTypeSuffix(
                    "com.tencent.mobileqq.emotionintegrate.AIOEmotionFragment", "IPicEmoticonInfo");
            if (staticInfo != null) return staticInfo;
            return readStaticFieldByTypeSuffix(
                    "com.tencent.mobileqq.emotionintegrate.aioemotionpart.v", "IPicEmoticonInfo");
        }
        return null;
    }

    private static boolean hasMarketFaceMsgRecord(Object previewData) {
        Object msgRecord = resolveMessageRecordField(previewData);
        if (msgRecord == null) return false;
        String clsName = msgRecord.getClass().getName();
        return clsName.endsWith("MessageForMarketFace")
                || isSubclassOfName(msgRecord.getClass(), "com.tencent.mobileqq.data.MessageForMarketFace")
                || readObjectField(msgRecord, "mMarkFaceMessage") != null;
    }

    private static Object readStaticFieldByTypeSuffix(String className, String typeSuffix) {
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

    private static boolean isSubclassOfName(Class<?> cls, String superName) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            if (superName.equals(c.getName())) return true;
        }
        return false;
    }

    private static File extractFavoriteEmotionFile(Context context, Object emoInfo) {
        String clsName = emoInfo.getClass().getName();
        if (clsName.endsWith("PicEmoticonInfo") || isInstanceOfName(emoInfo, "com.tencent.mobileqq.emoticonview.IPicEmoticonInfo")) {
            return extractFromPicEmoticonInfoWithDownload(emoInfo, context);
        }

        String path = readStringFieldOrGetter(emoInfo, "path", "getPath");
        if (!TextUtils.isEmpty(path)) {
            File f = new File(path);
            if (isNonEmptyFile(f)) {
                return f;
            }
        }

        if (clsName.endsWith("FavoriteLottieEmoticonInfo")) {
            File lottieFile = resolveLottieFavoriteFile(emoInfo);
            if (isNonEmptyFile(lottieFile)) {
                return lottieFile;
            }
        }

        String url = readStringFieldOrGetter(emoInfo, "url", "getUrl");
        String customPathFromDb = null;
        if (TextUtils.isEmpty(path) || TextUtils.isEmpty(url)) {
            String[] dbInfo = lookupCustomEmotionFromDb(emoInfo);
            if (TextUtils.isEmpty(path) && !TextUtils.isEmpty(dbInfo[0])) {
                path = dbInfo[0];
                File f = new File(path);
                if (isNonEmptyFile(f)) {
                    return f;
                }
            }
            if (TextUtils.isEmpty(url) && !TextUtils.isEmpty(dbInfo[1])) {
                url = dbInfo[1];
            }
            customPathFromDb = dbInfo[0];
        }

        File absCached = findCachedFavoriteUrlFile(url, path);
        if (isNonEmptyFile(absCached)) {
            return absCached;
        }

        File drawableFile = extractFileFromEmoticonDrawable(context, emoInfo);
        if (isNonEmptyFile(drawableFile)) {
            return drawableFile;
        }

        if (!TextUtils.isEmpty(url) && (url.startsWith("http://") || url.startsWith("https://"))) {
            File downloaded = downloadUrlToTempFile(context, url);
            if (isNonEmptyFile(downloaded)) {
                return downloaded;
            }
        }

        if (!TextUtils.isEmpty(customPathFromDb)) {
            File dbFile = new File(customPathFromDb);
            if (isNonEmptyFile(dbFile)) {
                return dbFile;
            }
        }

        String thumbPath = readStringField(emoInfo, "thumbPath");
        if (!TextUtils.isEmpty(thumbPath)) {
            File f = new File(thumbPath);
            if (isNonEmptyFile(f)) {
                return f;
            }
        }

        return null;
    }

    private static File extractFromPicEmoticonInfoWithDownload(Object picEmoInfo, Context context) {
        File cached = extractFromPicEmoticonInfo(context, picEmoInfo);
        if (isNonEmptyFile(cached)) {
            return cached;
        }
        Object emoticon = readObjectField(picEmoInfo, "emoticon");
        if (emoticon == null) {
            try {
                emoticon = picEmoInfo.getClass().getMethod("getEmoticon").invoke(picEmoInfo);
            } catch (Throwable ignored) {}
        }
        if (emoticon != null) {
            boolean isApng = readBooleanField(emoticon, "isAPNG") || readBooleanField(picEmoInfo, "isAPNG");
            tryDownloadAioEmoticon(emoticon, isApng ? 32 : 4);
            cached = extractFromPicEmoticonInfo(context, picEmoInfo);
            if (isNonEmptyFile(cached)) {
                return cached;
            }
            tryDownloadAioEmoticon(emoticon, isApng ? 4 : 32);
            cached = extractFromPicEmoticonInfo(context, picEmoInfo);
            if (isNonEmptyFile(cached)) {
                return cached;
            }
        }
        return null;
    }

    private static File resolveLottieFavoriteFile(Object emoInfo) {
        try {
            String eid = invokeNoArgString(emoInfo, "getEid");
            if (TextUtils.isEmpty(eid)) {
                eid = readStringField(emoInfo, "eId");
            }
            if (TextUtils.isEmpty(eid)) return null;
            int idNum = Integer.parseInt(eid.trim());
            Class<?> mgrCls = Class.forName("com.tencent.mobileqq.emoticon.QQSysAndEmojiResMgr");
            Object mgr = mgrCls.getMethod("getInstance").invoke(null);
            if (mgr == null) return null;
            Object resPath = mgrCls.getMethod("getFullResPath", int.class, int.class).invoke(mgr, 4, idNum);
            if (resPath instanceof String && !((String) resPath).isEmpty()) {
                File f = new File((String) resPath);
                if (isNonEmptyFile(f)) return f;
                File cached = findCachedFavoriteUrlFile(null, (String) resPath);
                if (isNonEmptyFile(cached)) return cached;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static File findCachedFavoriteUrlFile(String url, String path) {
        if (!TextUtils.isEmpty(url)) {
            File f = queryAbsDownloaderFile(url);
            if (isNonEmptyFile(f)) return f;
        }
        if (!TextUtils.isEmpty(path)) {
            String[] hosts = {
                    "FAVOROTE_PANEL_DYNAMIC",
                    "FAVORITE_PANEL_THUMB",
                    "BUSINESS_CAMERA_EMO_PANEL_DYNAMIC"
            };
            for (String h : hosts) {
                try {
                    String protoUrl = new URL("protocol_vas_extension_image", h, path).toString();
                    File f = queryAbsDownloaderFile(protoUrl);
                    if (isNonEmptyFile(f)) return f;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static String[] lookupCustomEmotionFromDb(Object emoInfo) {
        String[] result = new String[]{null, null};
        try {
            Object runtime = resolveAppRuntime();
            if (runtime == null) return result;
            int emoId = readIntField(emoInfo, "emoId", -1);
            String resId = readStringFieldOrGetter(emoInfo, "resID", "getResID");
            boolean isCamera = emoInfo.getClass().getName().endsWith("CameraEmoticonInfo");
            String svcName = isCamera
                    ? "com.tencent.mobileqq.emosm.api.ICameraEmotionRoamingDBManagerService"
                    : "com.tencent.mobileqq.emosm.api.IFavroamingDBManagerService";
            Class<?> svcCls = Class.forName(svcName);
            Object svc = invokeGetRuntimeService(runtime, svcCls);
            if (svc == null) return result;
            Object listObj = svc.getClass().getMethod("getEmoticonDataList").invoke(svc);
            if (!(listObj instanceof List)) return result;
            for (Object data : (List<?>) listObj) {
                if (data == null) continue;
                int dEmoId = readIntField(data, "emoId", -1);
                String dResId = readStringField(data, "resid");
                boolean match = (emoId >= 0 && dEmoId == emoId)
                        || (!TextUtils.isEmpty(resId) && resId.equals(dResId));
                if (!match) continue;
                String emoPath = readStringField(data, "emoPath");
                if (TextUtils.isEmpty(emoPath)) {
                    try {
                        for (Method m : svc.getClass().getMethods()) {
                            if ("getCustomEmoticonPath".equals(m.getName())
                                    && m.getParameterTypes().length == 1
                                    && m.getParameterTypes()[0].isInstance(data)) {
                                Object pObj = m.invoke(svc, data);
                                if (pObj instanceof String && !((String) pObj).isEmpty()) {
                                    emoPath = (String) pObj;
                                    break;
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                result[0] = emoPath;
                result[1] = readStringField(data, "url");
                return result;
            }
        } catch (Throwable ignored) {}
        return result;
    }

    private static File queryAbsDownloaderFile(String url) {
        try {
            Class<?> cls = Class.forName("com.tencent.mobileqq.transfile.AbsDownloader");
            Method m = cls.getMethod("getFile", String.class);
            Object res = m.invoke(null, url);
            return (res instanceof File) ? (File) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static File queryUrlDrawableLocalFile(String url) {
        if (TextUtils.isEmpty(url)) return null;
        try {
            Class<?> udCls = Class.forName("com.tencent.image.URLDrawable");
            Object drawable = null;
            try {
                Method m = udCls.getMethod("getDrawable", String.class);
                drawable = m.invoke(null, url);
            } catch (Throwable ignored) {}
            if (drawable == null) {
                try {
                    Class<?> optCls = Class.forName("com.tencent.image.URLDrawable$URLDrawableOptions");
                    Object opts = optCls.getMethod("obtain").invoke(null);
                    Method m = udCls.getMethod("getDrawable", String.class, optCls);
                    drawable = m.invoke(null, url, opts);
                } catch (Throwable ignored) {}
            }
            if (drawable != null) {
                Object local = drawable.getClass().getMethod("getFileInLocal").invoke(drawable);
                if (local instanceof File && isNonEmptyFile((File) local)) {
                    return (File) local;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static File extractFileFromEmoticonDrawable(Context context, Object emoInfo) {
        if (context == null || emoInfo == null) return null;
        float density = context.getResources().getDisplayMetrics().density;
        Object drawable = null;
        try {
            Method m = emoInfo.getClass().getMethod("getBigDrawable", Context.class, float.class);
            drawable = m.invoke(emoInfo, context, density);
        } catch (Throwable ignored) {}
        if (drawable == null) {
            try {
                Method m = emoInfo.getClass().getMethod("getDrawable", Context.class, float.class);
                drawable = m.invoke(emoInfo, context, density);
            } catch (Throwable ignored) {}
        }
        if (drawable != null && drawable.getClass().getName().endsWith("URLDrawable")) {
            try {
                Method getFile = drawable.getClass().getMethod("getFileInLocal");
                Object res = getFile.invoke(drawable);
                if (res instanceof File && isNonEmptyFile((File) res)) {
                    return (File) res;
                }
                try {
                    drawable.getClass().getMethod("downloadImediatly").invoke(drawable);
                    res = getFile.invoke(drawable);
                    if (res instanceof File && isNonEmptyFile((File) res)) {
                        return (File) res;
                    }
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static File downloadUrlToTempFile(Context context, String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
            }
            byte[] data = baos.toByteArray();
            String ext = detectImageExtension(data);
            if (ext == null) {
                return null;
            }
            return writeImageBytesToTempFile(context, data, ext);
        } catch (Throwable t) {
            PLog.w(TAG, "下载收藏表情失败: " + t.getMessage());
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static Activity resolveActivity(Object host) {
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

    private static File extractFromPicEmoticonInfo(Context context, Object picEmoInfo) {
        if (picEmoInfo == null) return null;
        String encPath = invokeNoArgString(picEmoInfo, "getBigImagePathIfExists");
        if (!TextUtils.isEmpty(encPath)) {
            File decFile = resolveLocalOrDecryptFile(context, encPath);
            if (decFile != null) {
                return decFile;
            }
        }
        String bigPath = invokeNoArgString(picEmoInfo, "getBigImagePath");
        if (!TextUtils.isEmpty(bigPath)) {
            File f = resolveLocalOrDecryptFile(context, bigPath);
            if (f != null) {
                return f;
            }
        }
        Object emoticon = readObjectField(picEmoInfo, "emoticon");
        if (emoticon == null) {
            try {
                emoticon = picEmoInfo.getClass().getMethod("getEmoticon").invoke(picEmoInfo);
            } catch (Throwable ignored) {}
        }
        if (emoticon != null) {
            String epId = readStringField(emoticon, "epId");
            String eId = readStringField(emoticon, "eId");
            File epFile = resolveMarketFaceByEpAndEid(context, epId, eId, bigPath, null, null);
            if (isNonEmptyFile(epFile)) {
                return epFile;
            }
        }
        for (String mName : new String[]{"getAioPreviewPathIfExists", "getThumbImagePath"}) {
            String path = invokeNoArgString(picEmoInfo, mName);
            if (!TextUtils.isEmpty(path)) {
                File f = resolveLocalOrDecryptFile(context, path);
                if (f != null) {
                    return f;
                }
            }
        }
        return null;
    }

    private static File resolveMarketFaceByEpAndEid(
            Context context, String epId, String eId, String apngPath, String gifPath, String pngPath) {
        if (TextUtils.isEmpty(epId) || TextUtils.isEmpty(eId)) {
            return null;
        }
        String trimEp = epId.trim();
        String trimEid = eId.trim();

        // 1. 9.3.95 ESMarketPreviewResourceLoader (reads cacheDir/es_market_preview + qqnt/emotion/utils/h paths)
        File loaderFile = resolveEsMarketPreviewLoaderFile(context, trimEp, trimEid, apngPath, gifPath, pngPath);
        if (isNonEmptyFile(loaderFile)) {
            return loaderFile;
        }

        // 2. Direct cacheDir/es_market_preview/<epId>_<eId>_{apng.png,gif.gif} fallback
        if (context != null && context.getCacheDir() != null) {
            File previewDir = new File(context.getCacheDir(), "es_market_preview");
            for (String suffix : new String[]{"_apng.png", "_gif.gif"}) {
                File f = new File(previewDir, trimEp + "_" + trimEid + suffix);
                if (isNonEmptyFile(f) && hasValidImageMagic(f)) {
                    return f;
                }
            }
        }

        // 3. com.tencent.qqnt.emotion.utils.h.a.a(epId,eId) APNG, .b(epId,eId) image, .d(epId,eId) preview
        try {
            Class<?> hCls = Class.forName("com.tencent.qqnt.emotion.utils.h");
            Object hInst = findFieldRecursive(hCls, "a").get(null);
            if (hInst != null) {
                for (String mName : new String[]{"a", "b", "d"}) {
                    try {
                        Method m = hInst.getClass().getMethod(mName, String.class, String.class);
                        Object pObj = m.invoke(hInst, trimEp, trimEid);
                        if (pObj instanceof String && !((String) pObj).isEmpty()) {
                            File resolved = resolveLocalOrDecryptFile(context, (String) pObj);
                            if (isNonEmptyFile(resolved)) {
                                return resolved;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static File resolveEsMarketPreviewLoaderFile(
            Context context, String epId, String eId, String apngPath, String gifPath, String pngPath) {
        if (context == null || context.getCacheDir() == null) {
            return null;
        }
        try {
            Class<?> loaderCls = Class.forName("com.tencent.mobileqq.esemoticonservice.utils.ESMarketPreviewResourceLoader");
            Field instField = findFieldRecursive(loaderCls, "a");
            Object loader = instField != null ? instField.get(null) : null;
            if (loader == null) return null;
            File cacheDir = new File(context.getCacheDir(), "es_market_preview");
            Object res = null;
            try {
                Method jMethod = loaderCls.getMethod("j",
                        File.class, String.class, String.class, String.class, String.class, String.class);
                res = jMethod.invoke(loader, cacheDir, epId, eId, apngPath, gifPath, pngPath);
            } catch (Throwable ignored) {}
            if (res == null) {
                try {
                    Method hMethod = loaderCls.getMethod("h", File.class, String.class, String.class);
                    res = hMethod.invoke(loader, cacheDir, epId, eId);
                } catch (Throwable ignored) {}
            }
            if (res != null) {
                Object fileObj = res.getClass().getMethod("a").invoke(res);
                if (fileObj instanceof File && isNonEmptyFile((File) fileObj)) {
                    File f = (File) fileObj;
                    return hasValidImageMagic(f) ? f : decryptMarketFaceToTempFile(context, f.getAbsolutePath());
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean invokeKotlinFunction0(Object fn) {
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

    private static void invokeKotlinFunction0OnMain(final Object fn) {
        if (fn == null) return;
        AppContext.runOnUIThread(() -> invokeKotlinFunction0(fn));
    }

    private static List<Object> collectEsFavBatchTargets(List<?> paths, Object onUnselected) {
        List<Object> targets = new ArrayList<>();
        Set<String> seenPaths = new HashSet<>();

        // 优先使用 ViewModel.R2() 中的完整 bt$b 条目，避免被裸 paths 字符串覆盖丢失 ext/url/epId 信息
        Object viewModel = findEsManageViewModel(onUnselected, 2);
        List<?> selectedItems = invokeSelectedFavList(viewModel);
        if (selectedItems != null) {
            for (Object item : selectedItems) {
                if (item == null) continue;
                targets.add(item);
                recordEsItemTokens(item, seenPaths);
            }
        }

        if (paths != null) {
            for (Object p : paths) {
                if (p instanceof String && !((String) p).isEmpty()) {
                    String s = (String) p;
                    if (seenPaths.add(s)) {
                        targets.add(s);
                    }
                }
            }
        }
        return targets;
    }

    private static void recordEsItemTokens(Object item, Set<String> out) {
        if (item == null) return;
        Object ext = extractEsExtObject(item);
        String[] tokens = new String[]{
                invokeNoArgString(item, "p"),
                readStringField(item, "d"),
                readStringField(item, "e"),
                readStringField(item, "j"),
                readStringField(item, "f"),
                readStringField(ext, "m"),
                invokeNoArgString(ext, "f"),
                readStringField(ext, "n"),
                invokeNoArgString(ext, "k")
        };
        for (String t : tokens) {
            if (!TextUtils.isEmpty(t)) {
                out.add(t);
            }
        }
    }

    private static Object findEsManageViewModel(Object obj, int depth) {
        if (obj == null || depth < 0) return null;
        String clsName = obj.getClass().getName();
        if (clsName.contains("ESFavoriteManageViewModel")) {
            return obj;
        }
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                String ft = f.getType().getName();
                if (ft.contains("ESFavoriteManageViewModel") || ft.contains("ESFavoriteManagePart")) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(obj);
                        if (v != null) {
                            if (v.getClass().getName().contains("ESFavoriteManageViewModel")) {
                                return v;
                            }
                            Object nested = findEsManageViewModel(v, depth - 1);
                            if (nested != null) return nested;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static List<?> invokeSelectedFavList(Object viewModel) {
        if (viewModel == null) return null;
        try {
            Method r2 = viewModel.getClass().getMethod("R2");
            Object res = r2.invoke(viewModel);
            if (res instanceof List<?>) {
                return (List<?>) res;
            }
        } catch (Throwable ignored) {}
        for (Method m : viewModel.getClass().getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())
                    && Modifier.isPublic(m.getModifiers())
                    && m.getParameterTypes().length == 0
                    && List.class.isAssignableFrom(m.getReturnType())) {
                try {
                    Object res = m.invoke(viewModel);
                    if (res instanceof List<?>) {
                        List<?> list = (List<?>) res;
                        if (list.isEmpty()) return list;
                        Object first = list.get(0);
                        if (first != null && (first.getClass().getName().contains("esemoticonservice.manage")
                                || extractEsExtObject(first) != null)) {
                            return list;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static Object extractEsExtObject(Object item) {
        if (item == null || isFrameworkObject(item)) return null;
        for (Class<?> c = item.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                        if ("com.tencent.mobileqq.esemoticonservice.data.i".equals(f.getType().getName())) {
                            f.setAccessible(true);
                            Object v = f.get(item);
                            if (v != null) return v;
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        Object hVal = readObjectField(item, "h");
        if (hVal == null || isFrameworkObject(hVal)
                || hVal instanceof Number || hVal instanceof Boolean || hVal instanceof CharSequence) {
            return null;
        }
        String hCls = hVal.getClass().getName();
        if (hCls.startsWith("com.tencent.mobileqq.sharepanel.")
                || hCls.startsWith("kotlin.jvm.")) {
            return null;
        }
        String itemCls = item.getClass().getName();
        if (itemCls.startsWith("com.tencent.mobileqq.esemoticonservice.")
                || hCls.startsWith("com.tencent.mobileqq.esemoticonservice.")
                || hCls.contains("MockEs")) {
            return hVal;
        }
        return null;
    }

    private static File resolveLocalOrDecryptFile(Context context, String path) {
        if (TextUtils.isEmpty(path)) return null;
        File f = new File(path);
        if (!isNonEmptyFile(f)) return null;
        if (hasValidImageMagic(f)) {
            return f;
        }
        File dec = decryptMarketFaceToTempFile(context, path);
        return isNonEmptyFile(dec) ? dec : null;
    }

    private static boolean isHttpUrl(String value) {
        return value != null && (value.startsWith("http://") || value.startsWith("https://"));
    }

    private static File resolvePathOrUrlFile(Context context, String pathOrUrl) {
        if (TextUtils.isEmpty(pathOrUrl)) return null;
        if (!isHttpUrl(pathOrUrl)) {
            return resolveLocalOrDecryptFile(context, pathOrUrl);
        }
        File abs = queryAbsDownloaderFile(pathOrUrl);
        if (isNonEmptyFile(abs)) {
            File validAbs = hasValidImageMagic(abs) ? abs : decryptMarketFaceToTempFile(context, abs.getAbsolutePath());
            if (isNonEmptyFile(validAbs)) return validAbs;
        }
        File udFile = queryUrlDrawableLocalFile(pathOrUrl);
        if (isNonEmptyFile(udFile)) {
            File validUd = hasValidImageMagic(udFile) ? udFile : decryptMarketFaceToTempFile(context, udFile.getAbsolutePath());
            if (isNonEmptyFile(validUd)) return validUd;
        }
        File dl = downloadUrlToTempFile(context, pathOrUrl);
        return isNonEmptyFile(dl) ? dl : null;
    }

    private static File resolveEsFavItemFile(Context context, Object itemOrPath) {
        if (itemOrPath == null) return null;
        if (itemOrPath instanceof String) {
            return resolvePathOrUrlFile(context, (String) itemOrPath);
        }

        Object ext = extractEsExtObject(itemOrPath);
        String gifPath = firstNonEmpty(readStringField(ext, "m"), invokeNoArgString(ext, "f"));
        String apngPath = readStringField(itemOrPath, "e");
        String pngPath = readStringField(itemOrPath, "d");
        String resolvedPath = invokeNoArgString(itemOrPath, "p");
        String remoteUrl = firstNonEmpty(
                readStringField(itemOrPath, "j"),
                readStringField(itemOrPath, "f"),
                extractKvToken(itemOrPath.toString(), "remoteUrl="));
        String thumbPath = firstNonEmpty(readStringField(ext, "n"), invokeNoArgString(ext, "k"));

        // 1. 优先尝试全尺寸本地文件路径
        String[] localFirst = new String[]{resolvedPath, gifPath, apngPath, pngPath};
        for (String p : localFirst) {
            if (!TextUtils.isEmpty(p) && !isHttpUrl(p)) {
                File f = resolveLocalOrDecryptFile(context, p);
                if (isNonEmptyFile(f)) return f;
            }
        }

        // 2. 商城表情 (isMarkFace=true)：优先复用 QQ 9.3.95 ESMarketPreviewResourceLoader / h.a / IEmoticonManagerService
        String extStr = ext != null ? ext.toString() : "";
        boolean isMarkFace = readBooleanField(ext, "e")
                || extStr.contains("isMarkFace=true")
                || invokeBooleanNoArg(ext, "p");
        if (isMarkFace && ext != null) {
            String eId = firstNonEmpty(
                    readStringField(ext, "b"),
                    invokeNoArgString(ext, "b"),
                    extractKvToken(extStr, "eId="));
            String epId = firstNonEmpty(
                    readStringField(ext, "c"),
                    invokeNoArgString(ext, "d"),
                    extractKvToken(extStr, "epId="));
            File loaderFile = resolveMarketFaceByEpAndEid(context, epId, eId, apngPath, gifPath, pngPath);
            if (isNonEmptyFile(loaderFile)) return loaderFile;

            File mfFile = queryEmoticonAndExtractByEpAndEid(context, epId, eId, readStringField(ext, "p"));
            if (isNonEmptyFile(mfFile)) return mfFile;
        }

        // 3. 尝试 HTTP/HTTPS URL (涵盖 ESFavoriteDrawableLoader 使用的 gifPath/pngPath/apngPath/remoteUrl)
        String[] urlCandidates = new String[]{
                gifPath, apngPath, pngPath, resolvedPath, remoteUrl,
                readStringField(ext, "k"), readStringField(ext, "l")
        };
        for (String candidate : urlCandidates) {
            if (isHttpUrl(candidate)) {
                File f = resolvePathOrUrlFile(context, candidate);
                if (isNonEmptyFile(f)) return f;
            }
        }

        // 4. 非商城收藏：兜底查询 IFavroamingDBManagerService 本地路径或缓存
        File dbFile = lookupFavoriteFileFromRoamingDb(context, itemOrPath, ext, extStr);
        if (isNonEmptyFile(dbFile)) return dbFile;

        // 5. 缩略图（本地或 URL）兜底
        File thumbFallback = resolvePathOrUrlFile(context, thumbPath);
        if (isNonEmptyFile(thumbFallback)) return thumbFallback;

        // 6. 反射扫描对象及 ext 上剩余 String 路径/URL 字段
        for (Object holder : new Object[]{itemOrPath, ext}) {
            if (holder == null) continue;
            for (Class<?> c = holder.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) continue;
                    try {
                        f.setAccessible(true);
                        Object v = f.get(holder);
                        if (v instanceof String) {
                            String sv = (String) v;
                            if (sv.startsWith("/") || isHttpUrl(sv)) {
                                File resolved = resolvePathOrUrlFile(context, sv);
                                if (isNonEmptyFile(resolved)) return resolved;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        PLog.w(TAG, "resolveEsFavItemFile 失败: cls=" + itemOrPath.getClass().getName()
                + ", isMarkFace=" + isMarkFace + ", gif=" + gifPath + ", png=" + pngPath
                + ", apng=" + apngPath + ", url=" + remoteUrl + ", thumb=" + thumbPath);
        return null;
    }

    private static File queryEmoticonAndExtractByEpAndEid(
            Context context, String epId, String eId, String encryptKey) {
        if (!TextUtils.isEmpty(epId) && !TextUtils.isEmpty(eId)) {
            String trimEp = epId.trim();
            String trimEid = eId.trim();
            Object runtime = resolveAppRuntime();
            if (runtime != null) {
                for (String svcName : new String[]{
                        "com.tencent.mobileqq.emosm.api.IEmoticonManagerService",
                        "com.tencent.qqnt.emotion.api.IEmoticonManagerService"
                }) {
                    try {
                        Class<?> svcCls = Class.forName(svcName);
                        Object svc = invokeGetRuntimeService(runtime, svcCls);
                        if (svc == null) continue;
                        Method findById = svcCls.getMethod("syncFindEmoticonById", String.class, String.class);
                        Object emoticon = findById.invoke(svc, trimEp, trimEid);
                        if (emoticon != null) {
                            boolean isApng = readBooleanField(emoticon, "isAPNG");
                            File f = resolveMarketFaceByEpAndEid(context, trimEp, trimEid, null, null, null);
                            if (isNonEmptyFile(f)) return f;
                            tryDownloadAioEmoticon(emoticon, isApng ? 32 : 4);
                            f = resolveMarketFaceByEpAndEid(context, trimEp, trimEid, null, null, null);
                            if (isNonEmptyFile(f)) return f;
                            tryDownloadAioEmoticon(emoticon, isApng ? 4 : 32);
                            f = resolveMarketFaceByEpAndEid(context, trimEp, trimEid, null, null, null);
                            if (isNonEmptyFile(f)) return f;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            try {
                Class<?> mfmCls = Class.forName("com.tencent.mobileqq.data.MarkFaceMessage");
                Object mfMsg = mfmCls.getDeclaredConstructor().newInstance();
                setFieldValue(mfMsg, "dwTabID", Integer.parseInt(trimEp));
                setFieldValue(mfMsg, "sbufID", hexStringToBytes(trimEid));
                if (!TextUtils.isEmpty(encryptKey)) {
                    setFieldValue(mfMsg, "sbfKey", encryptKey.getBytes("UTF-8"));
                }
                Object emoInfo = queryEmoticonInfoSync(mfMsg);
                if (emoInfo != null) {
                    File mfFile = extractFromPicEmoticonInfoWithDownload(emoInfo, context);
                    if (isNonEmptyFile(mfFile)) return mfFile;
                }
            } catch (Throwable t) {
                PLog.w(TAG, "新版收藏商城表情解析失败: " + t.getMessage());
            }
        }
        return null;
    }

    private static File lookupFavoriteFileFromRoamingDb(
            Context context, Object item, Object ext, String extStr) {
        try {
            Object runtime = resolveAppRuntime();
            if (runtime == null) return null;
            String favId = firstNonEmpty(
                    readStringField(item, "b"),
                    readStringField(ext, "a"),
                    extractKvToken(extStr, "favoriteId="));
            String eId = firstNonEmpty(readStringField(ext, "b"), extractKvToken(extStr, "eId="));
            String md5 = firstNonEmpty(readStringField(ext, "d"), extractKvToken(extStr, "md5="));
            if (TextUtils.isEmpty(favId) && TextUtils.isEmpty(eId) && TextUtils.isEmpty(md5)) {
                return null;
            }
            Class<?> svcCls = Class.forName("com.tencent.mobileqq.emosm.api.IFavroamingDBManagerService");
            Object svc = invokeGetRuntimeService(runtime, svcCls);
            if (svc == null) return null;
            Object listObj = svc.getClass().getMethod("getEmoticonDataList").invoke(svc);
            if (!(listObj instanceof List)) return null;
            for (Object data : (List<?>) listObj) {
                if (data == null) continue;
                String dResId = readStringField(data, "resid");
                String dMd5 = readStringField(data, "md5");
                String dPath = readStringField(data, "emoPath");
                String dUrl = readStringField(data, "url");
                boolean match = (!TextUtils.isEmpty(favId) && (favId.equals(dResId) || favId.equals(dPath)))
                        || (!TextUtils.isEmpty(eId) && eId.equals(dResId))
                        || (!TextUtils.isEmpty(md5) && md5.equalsIgnoreCase(dMd5));
                if (!match) continue;
                if (!TextUtils.isEmpty(dPath)) {
                    File f = resolvePathOrUrlFile(context, dPath);
                    if (isNonEmptyFile(f)) return f;
                }
                File cached = findCachedFavoriteUrlFile(dUrl, dPath);
                if (isNonEmptyFile(cached)) return cached;
                if (!TextUtils.isEmpty(dUrl)) {
                    File f = resolvePathOrUrlFile(context, dUrl);
                    if (isNonEmptyFile(f)) return f;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (!TextUtils.isEmpty(v)) return v;
        }
        return null;
    }

    private static boolean invokeBooleanNoArg(Object target, String methodName) {
        if (target == null) return false;
        try {
            Method m = target.getClass().getMethod(methodName);
            Object res = m.invoke(target);
            return res instanceof Boolean && (Boolean) res;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String extractKvToken(String text, String prefix) {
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

    private static boolean isFrameworkObject(Object obj) {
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

    private static List<Object> collectGraphObjects(Object root, int maxDepth) {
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

    private static Object resolveEsPreviewItem(Object hostOrSharePanel) {
        if (hostOrSharePanel == null) return null;
        try {
            if (extractEsExtObject(hostOrSharePanel) != null) {
                return hostOrSharePanel;
            }
            List<Object> graph = collectGraphObjects(hostOrSharePanel, 6);
            for (Object node : graph) {
                if (extractEsExtObject(node) != null) {
                    return node;
                }
            }
            for (Object node : graph) {
                String nodeCls = node.getClass().getName();
                if (!nodeCls.startsWith("com.tencent.mobileqq.esemoticonservice.")
                        && !nodeCls.contains("MockEs")) {
                    continue;
                }
                for (Class<?> c = node.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        for (Method m : c.getDeclaredMethods()) {
                            try {
                                if (Modifier.isStatic(m.getModifiers()) || m.getParameterTypes().length != 0) continue;
                                Class<?> ret = m.getReturnType();
                                String retName = ret.getName();
                                if (retName.startsWith("com.tencent.mobileqq.esemoticonservice.manage.")
                                        || ret.getSimpleName().contains("PreviewItem")) {
                                    m.setAccessible(true);
                                    Object v = m.invoke(node);
                                    if (v != null && extractEsExtObject(v) != null) {
                                        return v;
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean hasEmoticonInfoFieldOrMethod(Class<?> cls) {
        if (hasMethodReturningType(cls, "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
            return true;
        }
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())
                        && isSubclassOfName(f.getType(), "com.tencent.mobileqq.emoticonview.EmoticonInfo")) {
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
        for (Object node : collectGraphObjects(root, maxDepth)) {
            if (isEmotionPreviewDataObject(node) && !hasMessageRecordField(node)) {
                return node;
            }
        }
        return null;
    }

    private static boolean hasMarketFaceShareProvider(Object param, Object sharePanel) {
        for (Object node : collectGraphObjects(param, 4)) {
            if (isEmotionPreviewDataObject(node) && isMarketFacePreview(sharePanel, node)) {
                return true;
            }
            String clsName = node.getClass().getName();
            if (clsName.endsWith("MarketFaceShareData")
                    || clsName.endsWith("MessageForMarketFace")) {
                return true;
            }
        }
        return false;
    }

    private static File resolveMarketFacePreviewFileFromSharePanel(Context ctx, Object param, Object sharePanel) {
        Object emoInfo = null;
        for (Object node : collectGraphObjects(param, 4)) {
            if (isEmotionPreviewDataObject(node)) {
                emoInfo = extractEmoticonInfoFromPreview(sharePanel, node);
                if (emoInfo != null) {
                    File f = extractFavoriteEmotionFile(ctx, emoInfo);
                    if (isNonEmptyFile(f)) return f;
                }
                Object msgRecord = resolveMessageRecordField(node);
                if (msgRecord != null) {
                    Object mfMsg = readObjectField(msgRecord, "mMarkFaceMessage");
                    if (mfMsg != null) {
                        Object qInfo = queryEmoticonInfoSync(mfMsg);
                        if (qInfo != null) {
                            File f = extractFromPicEmoticonInfoWithDownload(qInfo, ctx);
                            if (isNonEmptyFile(f)) return f;
                        }
                    }
                }
            }
        }
        Object staticEmo = extractEmoticonInfoFromPreview(null, null);
        if (staticEmo != null) {
            File f = extractFavoriteEmotionFile(ctx, staticEmo);
            if (isNonEmptyFile(f)) return f;
        }
        Object shareData = queryShareDataProviderMarketFace(param);
        if (shareData != null) {
            Object emoticon = readObjectField(shareData, "h");
            if (emoticon != null) {
                String epId = readStringField(emoticon, "epId");
                String eId = readStringField(emoticon, "eId");
                File f = resolveMarketFaceByEpAndEid(ctx, epId, eId, null, null, null);
                if (isNonEmptyFile(f)) return f;
                boolean isApng = readBooleanField(emoticon, "isAPNG");
                tryDownloadAioEmoticon(emoticon, isApng ? 32 : 4);
                f = resolveMarketFaceByEpAndEid(ctx, epId, eId, null, null, null);
                if (isNonEmptyFile(f)) return f;
                tryDownloadAioEmoticon(emoticon, isApng ? 4 : 32);
                f = resolveMarketFaceByEpAndEid(ctx, epId, eId, null, null, null);
                if (isNonEmptyFile(f)) return f;
            }
            Object mfMsg = readObjectField(shareData, "d");
            if (mfMsg != null) {
                Object qInfo = queryEmoticonInfoSync(mfMsg);
                if (qInfo != null) {
                    File f = extractFromPicEmoticonInfoWithDownload(qInfo, ctx);
                    if (isNonEmptyFile(f)) return f;
                }
            }
        }
        return null;
    }

    private static Object queryShareDataProviderMarketFace(Object param) {
        try {
            Class<?> cbIface = Class.forName("com.tencent.mobileqq.sharepanel.share.provider.c");
            final Object[] holder = new Object[1];
            Object cbProxy = java.lang.reflect.Proxy.newProxyInstance(
                    cbIface.getClassLoader(),
                    new Class<?>[]{cbIface},
                    (p, m, args) -> {
                        if ("invoke".equals(m.getName()) && args != null && args.length == 1 && args[0] != null) {
                            holder[0] = args[0];
                        }
                        return defaultValueForType(m.getReturnType());
                    });
            Class<?> bundleCls = android.os.Bundle.class;
            Object emptyBundle = new android.os.Bundle();
            for (Object node : collectGraphObjects(param, 3)) {
                if (!isSubclassOfName(node.getClass(), "com.tencent.mobileqq.sharepanel.share.provider.a")) {
                    continue;
                }
                for (Method m : node.getClass().getMethods()) {
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 2 && pts[0] == cbIface && pts[1] == bundleCls && "g".equals(m.getName())) {
                        m.setAccessible(true);
                        m.invoke(node, cbProxy, emptyBundle);
                        if (holder[0] != null) return holder[0];
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean isKeySourceOne(Object part) {
        try {
            Method getHost = part.getClass().getMethod("getHostFragment");
            Object frag = getHost.invoke(part);
            if (frag != null) {
                Object argsObj = frag.getClass().getMethod("getArguments").invoke(frag);
                if (argsObj instanceof android.os.Bundle) {
                    return ((android.os.Bundle) argsObj).getInt("key_source", 0) == 1;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isNeedMoreBtnEnabled(Object part) {
        try {
            Activity act = resolveActivity(part);
            if (act != null && act.getIntent() != null) {
                if (!act.getIntent().getBooleanExtra("need_more_btn", true)) {
                    return false;
                }
            }
        } catch (Throwable ignored) {}
        try {
            for (Field f : part.getClass().getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class) {
                    f.setAccessible(true);
                    return f.getBoolean(part);
                }
            }
        } catch (Throwable ignored) {}
        return true;
    }

    private static boolean isLegacyFavPreviewStaticState() {
        try {
            Class<?> vCls = Class.forName("com.tencent.mobileqq.emotionintegrate.aioemotionpart.v");
            boolean matchedIntOne = false;
            for (Field f : vCls.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                if (f.getType() == int.class && f.getInt(null) == 1) {
                    matchedIntOne = true;
                } else if ("com.tencent.mobileqq.emotionintegrate.ac".equals(f.getType().getName())) {
                    Object curAc = f.get(null);
                    if (curAc != null) {
                        return !hasMessageRecordField(curAc);
                    }
                }
            }
            return matchedIntOne;
        } catch (Throwable ignored) {}
        return false;
    }

    private static Object findExistingInterceptor(Object param, Class<?> interceptorIface) {
        if (param == null || interceptorIface == null) return null;
        for (Class<?> c = param.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(param);
                    if (v != null && interceptorIface.isInstance(v)) {
                        if ("EmotionSavePanelInterceptor".equals(String.valueOf(v))) {
                            return v;
                        }
                        return v;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private interface ContextFileExtractor {
        File extract(Context ctx) throws Exception;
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
            if (setter == null || interceptorIface == null) {
                return;
            }
            Object existingCandidate = findExistingInterceptor(param, interceptorIface);
            if (existingCandidate == null) {
                existingCandidate = findExistingInterceptor(sharePanel, interceptorIface);
            }
            final Object existing = existingCandidate;
            if (existing != null && "EmotionSavePanelInterceptor".equals(existing.toString())) {
                return;
            }
            ClassLoader cl = sharePanel.getClass().getClassLoader();
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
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
                                    sSaveWorker.execute(() -> {
                                        boolean ok = false;
                                        try {
                                            File srcFile = fileExtractor.extract(workerCtx);
                                            ok = isNonEmptyFile(srcFile) && convertAndSaveToGallery(workerCtx, srcFile);
                                        } catch (Throwable t) {
                                            PLog.w(TAG, logLabel + " 保存异常: " + t.getMessage());
                                        } finally {
                                            cleanupExpiredCache(workerCtx);
                                        }
                                        ToastHelper.show(workerCtx, ok ? "已保存到手机相册" : failToast);
                                    });
                                }
                                return true;
                            }
                            if (existing != null) {
                                return method.invoke(existing, args);
                            }
                            return false;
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
                        if (existing != null) {
                            return method.invoke(existing, args);
                        }
                        return defaultValueForType(method.getReturnType());
                    });
            setter.setAccessible(true);
            setter.invoke(sharePanel, proxy);
        } catch (Throwable t) {
            PLog.w(TAG, "installNewSharePanelSaveInterceptor 失败 (" + logLabel + "): " + t.getMessage());
        }
    }

    private static File decryptMarketFaceToTempFile(Context context, String encPath) {
        try {
            File encFile = new File(encPath);
            if (!encFile.exists() || encFile.length() <= 0) {
                return null;
            }
            byte[] rawBytes = invokeDecryptBytes(encPath);
            if (rawBytes == null || rawBytes.length < 12) {
                return null;
            }
            String ext = detectImageExtension(rawBytes);
            if (ext == null) {
                return null;
            }
            return writeImageBytesToTempFile(context, rawBytes, ext);
        } catch (Throwable t) {
            PLog.w(TAG, "解密商城表情原图异常: " + t.getMessage());
            return null;
        }
    }

    /**
     * 写出图片字节到临时缓存；若为单帧静态 GIF 则自动无损转为透明 PNG
     */
    private static File writeImageBytesToTempFile(Context context, byte[] data, String ext) throws Exception {
        if ("gif".equals(ext) && countGifFrames(data) == 1) {
            byte[] pngBytes = convertGifBytesToPng(data);
            if (pngBytes != null && pngBytes.length > 0) {
                PLog.i(TAG, "检测到单帧静态 GIF，已转为 PNG: " + data.length + "B -> " + pngBytes.length + "B");
                return writeTempCacheFile(context, pngBytes, "png");
            }
        }
        return writeTempCacheFile(context, data, ext);
    }

    /**
     * 对已有本地文件检测：若为单帧静态 GIF，则转为临时 PNG 文件返回，否则原样返回
     */
    private static File maybeConvertSingleFrameGifFile(Context context, File srcFile) {
        try {
            if (srcFile == null || !srcFile.exists() || srcFile.length() < 14
                    || srcFile.length() > MAX_SINGLE_FRAME_GIF_BYTES) {
                return srcFile;
            }
            byte[] head = readFileHeader(srcFile, 12);
            if (!"gif".equals(detectImageExtension(head))) {
                return srcFile;
            }
            byte[] allBytes = readAllBytes(srcFile);
            if (allBytes == null || countGifFrames(allBytes) != 1) {
                return srcFile;
            }
            byte[] pngBytes = convertGifBytesToPng(allBytes);
            if (pngBytes != null && pngBytes.length > 0) {
                PLog.i(TAG, "检测到单帧静态 GIF 文件，已转为 PNG: " + allBytes.length + "B -> " + pngBytes.length + "B");
                return writeTempCacheFile(context, pngBytes, "png");
            }
        } catch (Throwable t) {
            PLog.w(TAG, "单帧 GIF 转 PNG 异常，保留原文件: " + t.getMessage());
        }
        return srcFile;
    }

    /**
     * 按 GIF87a/GIF89a 规范统计图像帧数 (最多计数到 2 即提前返回；解析异常返回 -1)
     */
    private static int countGifFrames(byte[] data) {
        if (data == null || data.length < 14) {
            return -1;
        }
        if (data[0] != 'G' || data[1] != 'I' || data[2] != 'F' || data[3] != '8') {
            return -1;
        }
        int len = data.length;
        int packed = data[10] & 0xFF;
        int pos = 13;
        if ((packed & 0x80) != 0) {
            int gctColors = 1 << ((packed & 0x07) + 1);
            pos += 3 * gctColors;
        }

        int frames = 0;
        while (pos < len) {
            int introducer = data[pos++] & 0xFF;
            if (introducer == 0x2C) {
                // Image Descriptor
                frames++;
                if (frames >= 2) {
                    return frames;
                }
                if (pos + 9 > len) {
                    return -1;
                }
                int imgPacked = data[pos + 8] & 0xFF;
                pos += 9;
                if ((imgPacked & 0x80) != 0) {
                    int lctColors = 1 << ((imgPacked & 0x07) + 1);
                    pos += 3 * lctColors;
                }
                // LZW minimum code size
                if (pos >= len) {
                    return -1;
                }
                pos++;
                pos = skipGifSubBlocks(data, pos);
                if (pos < 0) {
                    return -1;
                }
            } else if (introducer == 0x21) {
                // Extension Block (Graphic Control / Comment / Plain Text / Application)
                if (pos >= len) {
                    return -1;
                }
                pos++; // extension label
                pos = skipGifSubBlocks(data, pos);
                if (pos < 0) {
                    return -1;
                }
            } else if (introducer == 0x3B) {
                // Trailer
                break;
            } else if (introducer == 0x00) {
                continue;
            } else {
                return -1;
            }
        }
        return frames;
    }

    private static int skipGifSubBlocks(byte[] data, int pos) {
        int len = data.length;
        while (pos < len) {
            int subLen = data[pos++] & 0xFF;
            if (subLen == 0) {
                return pos;
            }
            if (pos + subLen > len) {
                return -1;
            }
            pos += subLen;
        }
        return -1;
    }

    private static byte[] convertGifBytesToPng(byte[] gifBytes) {
        Bitmap bmp = null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            bmp = BitmapFactory.decodeByteArray(gifBytes, 0, gifBytes.length, opts);
            if (bmp == null) {
                return null;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)) {
                return null;
            }
            return baos.toByteArray();
        } catch (Throwable t) {
            PLog.w(TAG, "Bitmap 转 PNG 失败: " + t.getMessage());
            return null;
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    private static synchronized String buildQqImageFileName(String ext) {
        long now = System.currentTimeMillis();
        if (now <= sLastFileNameTs) {
            now = sLastFileNameTs + 1;
        }
        sLastFileNameTs = now;
        int rand = 100 + sRandom.nextInt(900);
        String safeExt = TextUtils.isEmpty(ext) ? "png" : ext;
        return "Image_" + now + "_" + rand + "." + safeExt;
    }

    private static File writeTempCacheFile(Context context, byte[] data, String ext) throws Exception {
        File cacheDir = new File(context.getCacheDir(), "zzz_emo_save");
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
        File outFile = new File(cacheDir, buildQqImageFileName(ext));
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(data);
        }
        return outFile;
    }

    private static void cleanupExpiredCache(Context context) {
        try {
            File cacheDir = new File(context.getCacheDir(), "zzz_emo_save");
            if (!cacheDir.exists() || !cacheDir.isDirectory()) return;
            File[] files = cacheDir.listFiles();
            if (files == null) return;
            long expireBefore = System.currentTimeMillis() - 10 * 60 * 1000L;
            for (File f : files) {
                if (f.isFile() && f.lastModified() < expireBefore) {
                    f.delete();
                }
            }
        } catch (Throwable ignored) {}
    }

    private static byte[] invokeDecryptBytes(String filePath) {
        String[] helperClasses = new String[]{
                "com.tencent.qqnt.emotion.utils.a",
                "com.tencent.mobileqq.emosm.e"
        };
        for (String clsName : helperClasses) {
            try {
                Class<?> cls = Class.forName(clsName);
                for (Method m : cls.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == byte[].class
                            && m.getParameterTypes().length == 1
                            && m.getParameterTypes()[0] == String.class) {
                        m.setAccessible(true);
                        byte[] data = (byte[]) m.invoke(null, filePath);
                        if (data != null && detectImageExtension(data) != null) {
                            return data;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static byte[] readAllBytes(File file) {
        try (InputStream is = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream((int) file.length());
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readFileHeader(File file, int maxLen) {
        byte[] buf = new byte[maxLen];
        try (InputStream is = new FileInputStream(file)) {
            int n = is.read(buf);
            if (n <= 0) return null;
            if (n < maxLen) {
                return Arrays.copyOf(buf, n);
            }
            return buf;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String toHex(byte[] data, int maxBytes) {
        if (data == null || data.length == 0) return "empty";
        int len = Math.min(data.length, maxBytes);
        StringBuilder sb = new StringBuilder(len * 2);
        for (int i = 0; i < len; i++) {
            int v = data[i] & 0xFF;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v).toUpperCase());
        }
        return sb.toString();
    }

    private static String detectImageExtension(byte[] header) {
        if (header == null || header.length < 12) {
            return null;
        }
        if (header[0] == 'G' && header[1] == 'I' && header[2] == 'F' && header[3] == '8') {
            return "gif";
        }
        if ((header[0] & 0xFF) == 0x89 && header[1] == 'P' && header[2] == 'N' && header[3] == 'G') {
            return "png";
        }
        if ((header[0] & 0xFF) == 0xFF && (header[1] & 0xFF) == 0xD8 && (header[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        if (header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P') {
            return "webp";
        }
        return null;
    }

    private static void saveFileToGallery(Activity activity, File srcFile, String detectedExt) {
        sSaveWorker.execute(() -> {
            boolean ok = saveViaMediaStore(activity, srcFile);
            if (ok) {
                AppContext.runOnUIThread(() -> ToastHelper.show(activity, "已保存到手机相册"));
                return;
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                    && tryInvokeNativeGallerySave(activity, srcFile, detectedExt)) {
                return;
            }
            AppContext.runOnUIThread(() -> ToastHelper.show(activity, "保存表情失败"));
        });
    }

    private static boolean tryInvokeNativeGallerySave(Activity activity, File srcFile, String detectedExt) {
        try {
            Class<?> galleryUtilsCls = Class.forName("com.tencent.mobileqq.richmediabrowser.utils.AIOGalleryUtils");
            for (Method m : galleryUtilsCls.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) {
                    continue;
                }
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 4
                        && pts[0] == Activity.class
                        && pts[1] == File.class
                        && pts[2] == String.class
                        && pts[3].isInterface()) {
                    m.setAccessible(true);
                    String fileName = buildQqImageFileName(detectedExt);
                    m.invoke(null, activity, srcFile, fileName, null);
                    return true;
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "调用原生 AIOGalleryUtils 保存失败，转入 MediaStore 兜底: " + t.getMessage());
        }
        return false;
    }

    private static boolean saveViaMediaStore(Context context, File srcFile) {
        try {
            byte[] head = readFileHeader(srcFile, 16);
            String ext = detectImageExtension(head);
            if (ext == null) ext = "png";
            String mime = "gif".equals(ext) ? "image/gif"
                    : "jpg".equals(ext) ? "image/jpeg"
                    : "webp".equals(ext) ? "image/webp" : "image/png";
            String displayName = buildQqImageFileName(ext);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
                values.put(MediaStore.Images.Media.MIME_TYPE, mime);
                values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/QQ");
                ContentResolver resolver = context.getContentResolver();
                Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return false;
                try (InputStream in = new FileInputStream(srcFile);
                     OutputStream out = resolver.openOutputStream(uri)) {
                    if (out == null) return false;
                    copyStream(in, out);
                }
                return true;
            } else {
                File picDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "QQ");
                if (!picDir.exists()) picDir.mkdirs();
                File dst = new File(picDir, displayName);
                try (InputStream in = new FileInputStream(srcFile);
                     OutputStream out = new FileOutputStream(dst)) {
                    copyStream(in, out);
                }
                MediaScannerConnection.scanFile(context, new String[]{dst.getAbsolutePath()}, new String[]{mime}, null);
                return true;
            }
        } catch (Throwable t) {
            PLog.e(TAG, "MediaStore 写入相册失败", t);
            return false;
        }
    }

    private static void copyStream(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[8192];
        int len;
        while ((len = in.read(buf)) != -1) {
            out.write(buf, 0, len);
        }
        out.flush();
    }

    private static boolean isInstanceOfName(Object obj, String ifaceName) {
        try {
            Class<?> iface = Class.forName(ifaceName);
            return iface.isInstance(obj);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String readStringFieldOrGetter(Object target, String fieldName, String getterName) {
        String val = invokeNoArgString(target, getterName);
        if (!TextUtils.isEmpty(val)) {
            return val;
        }
        try {
            Field f = findFieldRecursive(target.getClass(), fieldName);
            if (f != null) {
                Object v = f.get(target);
                if (v instanceof String && !((String) v).isEmpty()) {
                    return (String) v;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String invokeNoArgString(Object target, String methodName) {
        try {
            Method m = target.getClass().getMethod(methodName);
            Object res = m.invoke(target);
            return (res instanceof String) ? (String) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findFieldRecursive(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }
}