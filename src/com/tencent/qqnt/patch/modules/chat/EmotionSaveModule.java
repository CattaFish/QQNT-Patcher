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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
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
        return "表情详情菜单、收藏及聊天记录中显示保存按钮，支持商城表情";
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
            Object modifier = findFieldValueByTypeName(param, "ShareActionDynamicModifier");
            if (modifier == null) {
                return;
            }

            List<Map<Object, Object>> statusMaps = new ArrayList<>();
            Map<Object, Object> matchedActionMap = null;

            for (Field f : modifier.getClass().getDeclaredFields()) {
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
                statusMaps.add(map);
            }

            if (matchedActionMap != null) {
                matchedActionMap.put(ACTION_SAVE_TO_PHONE, 0);
                return;
            }
            for (Map<Object, Object> map : statusMaps) {
                map.put(ACTION_SAVE_TO_PHONE, 0);
            }
        } catch (Throwable t) {
            PLog.w(TAG, "onBeforeShowNewSharePanel 异常: " + t.getMessage());
        }
    }

    private static Object findFieldValueByTypeName(Object obj, String simpleTypeName) {
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType().getSimpleName().equals(simpleTypeName)) {
                    try {
                        f.setAccessible(true);
                        return f.get(obj);
                    } catch (Throwable ignored) {}
                }
            }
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
    // 5. 商城表情等非 MessageForPic 表情的保存接管 (含加密动图解密与单帧 GIF 转 PNG)
    // =========================================================================

    public static boolean handleSpecialEmotionSave(Object host, Object messageRecord) {
        if (!isModuleActive() || messageRecord == null) {
            return false;
        }
        String clsName = messageRecord.getClass().getName();
        if ("com.tencent.mobileqq.data.MessageForPic".equals(clsName)) {
            return false;
        }

        final Activity activity = resolveActivity(host);
        if (activity == null || activity.isFinishing()) {
            PLog.w(TAG, "handleSpecialEmotionSave 未获取到有效 Activity");
            return true;
        }

        sSaveWorker.execute(() -> {
            try {
                cleanupExpiredCache(activity);
                File srcFile = extractSpecialEmotionFile(activity, host, messageRecord);
                if (srcFile == null || !srcFile.exists() || srcFile.length() <= 0) {
                    AppContext.runOnUIThread(() -> ToastHelper.show(activity, "表情文件尚未加载完成，请稍后重试"));
                    return;
                }
                srcFile = maybeConvertSingleFrameGifFile(activity, srcFile);
                byte[] header = readFileHeader(srcFile, 16);
                String ext = detectImageExtension(header);
                PLog.i(TAG, "保存特殊表情: type=" + messageRecord.getClass().getSimpleName()
                        + ", magic=" + toHex(header, 4)
                        + ", ext=" + ext
                        + ", size=" + srcFile.length());
                final File finalFile = srcFile;
                AppContext.runOnUIThread(() -> saveFileToGallery(activity, finalFile, ext));
            } catch (Throwable t) {
                PLog.e(TAG, "保存特殊表情异常", t);
                AppContext.runOnUIThread(() -> ToastHelper.show(activity, "保存表情失败"));
            }
        });
        return true;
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

    private static File extractFavoriteEmotionFile(Context context, Object emoInfo) {
        String clsName = emoInfo.getClass().getName();
        if (clsName.endsWith("PicEmoticonInfo") || isInstanceOfName(emoInfo, "com.tencent.mobileqq.emoticonview.IPicEmoticonInfo")) {
            return extractFromPicEmoticonInfo(context, emoInfo);
        }

        String path = readStringFieldOrGetter(emoInfo, "path", "getPath");
        if (!TextUtils.isEmpty(path)) {
            File f = new File(path);
            if (f.exists() && f.length() > 0) {
                return f;
            }
        }

        String url = readStringFieldOrGetter(emoInfo, "url", "getUrl");
        if (!TextUtils.isEmpty(url)) {
            File cached = queryAbsDownloaderFile(url);
            if (cached != null && cached.exists() && cached.length() > 0) {
                return cached;
            }
        }

        File drawableFile = extractFileFromEmoticonDrawable(context, emoInfo);
        if (drawableFile != null && drawableFile.exists() && drawableFile.length() > 0) {
            return drawableFile;
        }

        if (!TextUtils.isEmpty(url) && (url.startsWith("http://") || url.startsWith("https://"))) {
            File downloaded = downloadUrlToTempFile(context, url);
            if (downloaded != null && downloaded.exists() && downloaded.length() > 0) {
                return downloaded;
            }
        }

        return null;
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

    private static File extractFileFromEmoticonDrawable(Context context, Object emoInfo) {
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
                if (res instanceof File && ((File) res).exists() && ((File) res).length() > 0) {
                    return (File) res;
                }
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

    private static File extractSpecialEmotionFile(Context context, Object host, Object messageRecord) {
        String clsName = messageRecord.getClass().getName();

        if ("com.tencent.mobileqq.data.MessageForMarketFace".equals(clsName)) {
            Object picEmoInfo = resolvePicEmoticonInfo(host, messageRecord);
            if (picEmoInfo != null) {
                return extractFromPicEmoticonInfo(context, picEmoInfo);
            }
        }

        if ("com.tencent.mobileqq.data.MessageForVideoEmoticon".equals(clsName)) {
            try {
                Field thumbMd5Field = findFieldRecursive(messageRecord.getClass(), "thumbMD5");
                if (thumbMd5Field != null) {
                    String md5 = (String) thumbMd5Field.get(messageRecord);
                    if (!TextUtils.isEmpty(md5)) {
                        Class<?> shortVideoUtil = Class.forName("com.tencent.mobileqq.shortvideo.k");
                        for (Method m : shortVideoUtil.getDeclaredMethods()) {
                            if (Modifier.isStatic(m.getModifiers())
                                    && m.getReturnType() == String.class
                                    && m.getParameterTypes().length == 2
                                    && m.getParameterTypes()[0] == String.class
                                    && m.getParameterTypes()[1] == String.class) {
                                for (String ext : new String[]{"gif", "jpg"}) {
                                    Object pathObj = m.invoke(null, md5, ext);
                                    if (pathObj instanceof String && !((String) pathObj).isEmpty()) {
                                        File f = new File((String) pathObj);
                                        if (f.exists() && f.length() > 0) {
                                            return f;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                PLog.w(TAG, "提取视频表情文件失败: " + t.getMessage());
            }
        }

        return null;
    }

    private static File extractFromPicEmoticonInfo(Context context, Object picEmoInfo) {
        String encPath = invokeNoArgString(picEmoInfo, "getBigImagePathIfExists");
        if (!TextUtils.isEmpty(encPath)) {
            File decFile = decryptMarketFaceToTempFile(context, encPath);
            if (decFile != null) {
                return decFile;
            }
        }
        String bigPath = invokeNoArgString(picEmoInfo, "getBigImagePath");
        if (!TextUtils.isEmpty(bigPath)) {
            File f = new File(bigPath);
            if (f.exists() && f.length() > 0) {
                return f;
            }
        }
        for (String mName : new String[]{"getAioPreviewPathIfExists", "getThumbImagePath"}) {
            String path = invokeNoArgString(picEmoInfo, mName);
            if (!TextUtils.isEmpty(path)) {
                File f = new File(path);
                if (f.exists() && f.length() > 0) {
                    return f;
                }
            }
        }
        return null;
    }

    private static Object resolvePicEmoticonInfo(Object host, Object marketFaceMsg) {
        try {
            Field mfField = findFieldRecursive(marketFaceMsg.getClass(), "mMarkFaceMessage");
            Object markFaceMsg = (mfField != null) ? mfField.get(marketFaceMsg) : null;
            Object appRuntime = AppContext.getAppRuntime();
            if (markFaceMsg != null && appRuntime != null) {
                Class<?> svcIface = Class.forName("com.tencent.mobileqq.emosm.api.IEmoticonManagerService");
                Method getSvc = appRuntime.getClass().getMethod("getRuntimeService", Class.class);
                Object svc = getSvc.invoke(appRuntime, svcIface);
                if (svc != null) {
                    Class<?> mfmCls = Class.forName("com.tencent.mobileqq.data.MarkFaceMessage");
                    Method syncGet = svc.getClass().getMethod("syncGetEmoticonInfo", mfmCls);
                    Object info = syncGet.invoke(svc, markFaceMsg);
                    if (info != null) {
                        return info;
                    }
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "通过 IEmoticonManagerService 获取 IPicEmoticonInfo 失败: " + t.getMessage());
        }

        if (host != null) {
            for (Class<?> c = host.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (f.getType().getName().endsWith("IPicEmoticonInfo")) {
                        try {
                            f.setAccessible(true);
                            Object val = f.get(host);
                            if (val != null) {
                                return val;
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
        return null;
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
        if (tryInvokeNativeGallerySave(activity, srcFile, detectedExt)) {
            return;
        }
        sSaveWorker.execute(() -> {
            boolean ok = saveViaMediaStore(activity, srcFile);
            AppContext.runOnUIThread(() ->
                    ToastHelper.show(activity, ok ? "已保存到手机相册" : "保存表情失败")
            );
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