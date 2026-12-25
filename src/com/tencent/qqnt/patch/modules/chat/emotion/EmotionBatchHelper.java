package com.tencent.qqnt.patch.modules.chat.emotion;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.modules.chat.EmotionSaveModule;
import com.tencent.qqnt.patch.plugin.MsgSender;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ToastHelper;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 表情文件提取与批量保存：
 * 1. 9.2.x 旧版收藏管理页 (emosm)
 * 2. 9.3.x 新版收藏管理页 (esemoticonservice，基于 data class 未混淆属性名与签名匹配)
 * 3. 聊天记录表情 Tab (ChatHistoryStickerAdapter)
 * 4. 通用表情提取 (PicEmoticonInfo / FavoriteEmoticonInfo / MarkFaceMessage)
 */
public final class EmotionBatchHelper {

    private static final String TAG = EmotionSaveModule.TAG;

    private EmotionBatchHelper() {}

    // =========================================================================
    // 1. 9.2.x 旧版收藏管理页 (emosm)
    // =========================================================================

    public static boolean shouldBypassFavWritePermission(Object permHelper) {
        if (!EmotionSaveModule.isModuleActive() || permHelper == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return false;
        }
        try {
            for (Field f : permHelper.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != String[].class) continue;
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

    public static boolean handleFavBatchSave(Object saveManager, List<?> emoticonList) {
        if (!EmotionSaveModule.isModuleActive()) return false;
        final Context appCtx = AppContext.get();
        final Activity activity = AppContext.getCurrentActivity();
        final Context ctx = (activity != null) ? activity : appCtx;
        if (ctx == null) return false;
        if (emoticonList == null || emoticonList.isEmpty()) {
            AppContext.runOnUIThread(() -> ToastHelper.show(ctx, "请先选择要保存的表情"));
            return true;
        }

        final List<Object> itemsCopy = new ArrayList<>(emoticonList);
        AppContext.runOnUIThread(() -> ToastHelper.show(ctx, "正在保存 " + itemsCopy.size() + " 个表情..."));

        EmotionImageHelper.runAsync(() -> {
            EmotionImageHelper.cleanupExpiredCache(ctx);
            int successCount = 0;
            int failCount = 0;
            for (Object emoInfo : itemsCopy) {
                if (emoInfo == null) {
                    failCount++;
                    continue;
                }
                try {
                    File file = extractFavoriteEmotionFile(ctx, emoInfo);
                    if (EmotionImageHelper.convertAndSaveToGallery(ctx, file)) {
                        successCount++;
                        continue;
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
                if (ok > 0 && fail == 0) {
                    ToastHelper.showSuccess(ctx, "已保存 " + ok + " 个表情到手机相册");
                } else if (ok > 0) {
                    ToastHelper.show(ctx, "已保存 " + ok + " 个表情，失败 " + fail + " 个");
                } else {
                    ToastHelper.showError(ctx, "保存失败，请确认表情已加载完成");
                }
            });
        });
        return true;
    }

    private static void resetFavSelectionUI(Object saveManager, List<Object> selectedItems) {
        try {
            for (Object item : selectedItems) {
                if (item == null) continue;
                Field checkedField = EmotionReflect.findFieldRecursive(item.getClass(), "isChecked");
                if (checkedField != null && checkedField.getType() == boolean.class) {
                    checkedField.setBoolean(item, false);
                }
            }
            if (saveManager == null) return;
            for (Field f : saveManager.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object callback = f.get(saveManager);
                if (callback == null || !callback.getClass().getName().contains("emosm.")) continue;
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

    // =========================================================================
    // 2. 9.3.x 新版收藏管理页 (esemoticonservice/manage，无单字母硬编码)
    // =========================================================================

    public static boolean tryBypassEsFavWritePermission(Object onGranted) {
        if (!EmotionSaveModule.isModuleActive() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || onGranted == null) {
            return false;
        }
        if (EmotionReflect.invokeKotlinFunction0(onGranted)) {
            PLog.i(TAG, "Android " + Build.VERSION.SDK_INT + " 已放行新版收藏表情保存权限检查");
            return true;
        }
        return false;
    }

    public static boolean handleEsFavBatchSave(List<?> paths, Object onUnselected) {
        if (!EmotionSaveModule.isModuleActive()) return false;
        Context appCtx = AppContext.get();
        if (appCtx == null) return false;

        final List<Object> saveTargets = collectEsFavBatchTargets(paths, onUnselected);
        if (saveTargets.isEmpty()) {
            ToastHelper.showError(appCtx, "未获取到可保存的表情文件");
            EmotionReflect.invokeKotlinFunction0OnMain(onUnselected);
            return true;
        }

        ToastHelper.show(appCtx, "开始后台保存 " + saveTargets.size() + " 个收藏表情...");
        final Context workerCtx = appCtx.getApplicationContext() != null ? appCtx.getApplicationContext() : appCtx;
        final Object unselectedCb = onUnselected;

        EmotionImageHelper.runAsync(() -> {
            int ok = 0;
            int fail = 0;
            for (Object item : saveTargets) {
                try {
                    File srcFile = resolveEsFavItemFile(workerCtx, item);
                    if (EmotionImageHelper.convertAndSaveToGallery(workerCtx, srcFile)) {
                        ok++;
                    } else {
                        fail++;
                    }
                } catch (Throwable t) {
                    fail++;
                    PLog.w(TAG, "新版收藏表情批量保存单项异常: " + t.getMessage());
                }
            }
            EmotionImageHelper.cleanupExpiredCache(workerCtx);
            EmotionReflect.invokeKotlinFunction0OnMain(unselectedCb);

            if (ok > 0 && fail == 0) {
                ToastHelper.showSuccess(workerCtx, "已保存 " + ok + " 个表情到相册");
            } else if (ok > 0) {
                ToastHelper.show(workerCtx, "保存完成：成功 " + ok + " 个，失败 " + fail + " 个");
            } else {
                ToastHelper.showError(workerCtx, "保存失败：无法提取选中的表情文件");
            }
        });
        return true;
    }

    /**
     * 按包名与 data class 特征定位 ESFavoriteEmoticonExt (不写死类名 .data.i 或字段名 h)
     */
    public static Object extractEsExtObject(Object item) {
        if (item == null || EmotionReflect.isFrameworkObject(item)) return null;
        for (Class<?> c = item.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                        String typeName = f.getType().getName();
                        if (!typeName.startsWith("com.tencent.mobileqq.esemoticonservice.data.")) {
                            continue;
                        }
                        f.setAccessible(true);
                        Object v = f.get(item);
                        if (isEsFavExtInstance(v)) return v;
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static boolean isEsFavExtInstance(Object obj) {
        if (obj == null || EmotionReflect.isFrameworkObject(obj)) return false;
        String clsName = obj.getClass().getName();
        if (!clsName.startsWith("com.tencent.mobileqq.esemoticonservice.data.")) return false;
        String str = String.valueOf(obj);
        return str.startsWith("ESFavoriteEmoticonExt(") || str.contains("isMarkFace=");
    }

    /**
     * 通过 Kotlin data class 未混淆 toString() 属性名提取路径与元信息，跨 9.3.90 / 9.3.95 / 未来版本免维护
     */
    public static File resolveEsFavItemFile(Context context, Object itemOrPath) {
        if (itemOrPath == null) return null;
        if (itemOrPath instanceof String) {
            return resolvePathOrUrlFile(context, (String) itemOrPath);
        }

        Object ext = extractEsExtObject(itemOrPath);
        Map<String, String> itemFields = EmotionReflect.parseDataClassFields(String.valueOf(itemOrPath));
        Map<String, String> extFields = (ext != null)
                ? EmotionReflect.parseDataClassFields(String.valueOf(ext))
                : EmotionReflect.parseDataClassFields(itemFields.get("ext"));

        String gifPath = extFields.get("gifPath");
        String apngPath = itemFields.get("apngPath");
        String pngPath = itemFields.get("pngPath");
        String remoteUrl = EmotionReflect.firstNonEmpty(itemFields.get("remoteUrl"), extFields.get("remoteUrl"));
        String thumbPath = EmotionReflect.firstNonEmpty(extFields.get("thumbnailPath"), extFields.get("thumbPath"));

        // 1. 优先尝试全尺寸本地文件路径
        for (String p : new String[]{gifPath, apngPath, pngPath}) {
            if (!TextUtils.isEmpty(p) && !EmotionImageHelper.isHttpUrl(p)) {
                File f = EmotionImageHelper.resolveLocalOrDecryptFile(context, p);
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
            }
        }

        // 2. 商城表情 (isMarkFace=true)
        boolean isMarkFace = "true".equalsIgnoreCase(extFields.get("isMarkFace"));
        if (isMarkFace) {
            String epId = extFields.get("epId");
            String eId = extFields.get("eId");
            File loaderFile = resolveMarketFaceByEpAndEid(context, epId, eId, apngPath, gifPath, pngPath);
            if (EmotionImageHelper.isNonEmptyFile(loaderFile)) return loaderFile;

            File mfFile = queryEmoticonAndExtractByEpAndEid(context, epId, eId, extFields.get("encryptKey"));
            if (EmotionImageHelper.isNonEmptyFile(mfFile)) return mfFile;
        }

        // 3. HTTP/HTTPS URL 缓存与下载
        for (String candidate : new String[]{gifPath, apngPath, pngPath, remoteUrl}) {
            if (EmotionImageHelper.isHttpUrl(candidate)) {
                File f = resolvePathOrUrlFile(context, candidate);
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
            }
        }

        // 4. 兜底查询 IFavroamingDBManagerService
        String favId = EmotionReflect.firstNonEmpty(itemFields.get("favoriteId"), extFields.get("favoriteId"));
        String eId = extFields.get("eId");
        String md5 = extFields.get("md5");
        String[] dbRec = lookupRoamingFavoriteRecord(false, -1, favId, eId, md5);
        File dbFile = resolveFavoriteRecordFile(context, dbRec[0], dbRec[1]);
        if (EmotionImageHelper.isNonEmptyFile(dbFile)) return dbFile;

        // 5. 缩略图兜底
        File thumbFallback = resolvePathOrUrlFile(context, thumbPath);
        if (EmotionImageHelper.isNonEmptyFile(thumbFallback)) return thumbFallback;

        // 6. 扫描对象及 ext 上剩余以 / 或 http 开头的 String 字段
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
                            if (sv.startsWith("/") || EmotionImageHelper.isHttpUrl(sv)) {
                                File resolved = resolvePathOrUrlFile(context, sv);
                                if (EmotionImageHelper.isNonEmptyFile(resolved)) return resolved;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        PLog.w(TAG, "resolveEsFavItemFile 失败: cls=" + itemOrPath.getClass().getName()
                + ", isMarkFace=" + isMarkFace + ", gif=" + gifPath + ", png=" + pngPath
                + ", apng=" + apngPath + ", thumb=" + thumbPath);
        return null;
    }

    private static List<Object> collectEsFavBatchTargets(List<?> paths, Object onUnselected) {
        List<Object> targets = new ArrayList<>();
        Set<String> seenPaths = new HashSet<>();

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
        Map<String, String> itemFields = EmotionReflect.parseDataClassFields(String.valueOf(item));
        Object ext = extractEsExtObject(item);
        Map<String, String> extFields = (ext != null)
                ? EmotionReflect.parseDataClassFields(String.valueOf(ext))
                : EmotionReflect.parseDataClassFields(itemFields.get("ext"));
        for (String key : new String[]{"pngPath", "apngPath", "remoteUrl"}) {
            String val = itemFields.get(key);
            if (!TextUtils.isEmpty(val)) out.add(val);
        }
        for (String key : new String[]{"gifPath", "thumbnailPath", "thumbPath", "remoteUrl"}) {
            String val = extFields.get(key);
            if (!TextUtils.isEmpty(val)) out.add(val);
        }
    }

    private static Object findEsManageViewModel(Object obj, int depth) {
        if (obj == null || depth < 0) return null;
        if (obj.getClass().getName().contains("ESFavoriteManageViewModel")) return obj;
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                String ft = f.getType().getName();
                if (ft.contains("ESFavoriteManageViewModel") || ft.contains("ESFavoriteManagePart")) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(obj);
                        if (v != null) {
                            if (v.getClass().getName().contains("ESFavoriteManageViewModel")) return v;
                            Object nested = findEsManageViewModel(v, depth - 1);
                            if (nested != null) return nested;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    /**
     * 按签名 + selected=true 语义动态定位已选中的收藏列表 (彻底摆脱混淆方法名 R2)
     */
    private static List<?> invokeSelectedFavList(Object viewModel) {
        if (viewModel == null) return null;
        List<Object> filteredFallback = null;
        for (Method m : viewModel.getClass().getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    || !Modifier.isPublic(m.getModifiers())
                    || m.getParameterTypes().length != 0
                    || !List.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            try {
                Object res = m.invoke(viewModel);
                if (!(res instanceof List<?>)) continue;
                List<?> list = (List<?>) res;
                if (list.isEmpty()) continue;

                boolean hasEsFavItem = false;
                boolean allSelected = true;
                List<Object> selectedOnly = new ArrayList<>();
                for (Object elem : list) {
                    if (elem == null || extractEsExtObject(elem) == null) continue;
                    hasEsFavItem = true;
                    String s = String.valueOf(elem);
                    if (s.contains("selected=true")) {
                        selectedOnly.add(elem);
                    } else if (s.contains("selected=false")) {
                        allSelected = false;
                    } else {
                        selectedOnly.add(elem);
                    }
                }
                if (!hasEsFavItem) continue;
                if (allSelected && !selectedOnly.isEmpty()) {
                    return selectedOnly;
                }
                if (!selectedOnly.isEmpty() && filteredFallback == null) {
                    filteredFallback = selectedOnly;
                }
            } catch (Throwable ignored) {}
        }
        return filteredFallback;
    }

    // =========================================================================
    // 3. 聊天记录表情 Tab 多选保存 (ChatHistoryStickerAdapter)
    // =========================================================================

    public static void onHistoryBottomBarInit(ViewGroup container, int chatType, Object bottomBarType) {
        if (!EmotionSaveModule.isModuleActive() || container == null || chatType != 4 || bottomBarType == null) {
            return;
        }
        String typeName = (bottomBarType instanceof Enum)
                ? ((Enum<?>) bottomBarType).name()
                : String.valueOf(bottomBarType);
        if (!"STICKER".equalsIgnoreCase(typeName)) return;
        container.post(() -> ensureHistoryStickerDownloadVisible(container));
    }

    private static boolean ensureHistoryStickerDownloadVisible(ViewGroup root) {
        if (root == null) return false;
        int count = root.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = root.getChildAt(i);
            if (child == null) continue;
            if (child instanceof ViewGroup) {
                if (ensureHistoryStickerDownloadVisible((ViewGroup) child)) return true;
                continue;
            }
            CharSequence desc = child.getContentDescription();
            if (desc == null) continue;
            String normalized = desc.toString().trim().toLowerCase(Locale.ROOT);
            if (normalized.contains("下载") || normalized.contains("下載")
                    || normalized.contains("download")) {
                if (child.getVisibility() != View.VISIBLE) {
                    child.setVisibility(View.VISIBLE);
                    PLog.i(TAG, "已恢复频道聊天记录表情底栏下载按钮可见性");
                }
                return true;
            }
        }
        return false;
    }

    public static boolean handleHistoryStickerBatchSave(
            Activity activity, Context context, List<?> itemModelList) {
        if (!EmotionSaveModule.isModuleActive()) return false;
        final Context ctx = activity != null ? activity : (context != null ? context : AppContext.get());
        if (ctx == null || itemModelList == null || itemModelList.isEmpty()) return false;

        final List<Object> itemsCopy = new ArrayList<>(itemModelList);
        PLog.i(TAG, "接管聊天记录表情多选批量保存，共 " + itemsCopy.size() + " 项");
        ToastHelper.show(ctx, "正在保存 " + itemsCopy.size() + " 个表情...");

        EmotionImageHelper.runAsync(() -> {
            EmotionImageHelper.cleanupExpiredCache(ctx);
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
            AppContext.runOnUIThread(() -> {
                if (ok > 0 && fail == 0) {
                    ToastHelper.showSuccess(ctx, "已保存 " + ok + " 个表情到手机相册");
                } else if (ok > 0) {
                    ToastHelper.show(ctx, "已保存 " + ok + " 个表情，失败 " + fail + " 个");
                } else {
                    ToastHelper.showError(ctx, "保存失败，请确认表情已加载完成");
                }
            });
        });
        return true;
    }

    private static boolean saveSingleHistoryStickerItem(Context ctx, Object item) {
        Object msgRecord = resolveModelComponent(item, "com.tencent.qqnt.kernel.nativeinterface.MsgRecord");
        Object msgElement = resolveModelComponent(item, "com.tencent.qqnt.kernel.nativeinterface.MsgElement");
        if (msgElement == null) return false;

        int chatType = msgRecord != null ? EmotionReflect.readIntField(msgRecord, "chatType", 0) : 0;
        String peerUid = msgRecord != null ? EmotionReflect.readStringField(msgRecord, "peerUid") : null;
        long msgId = msgRecord != null ? EmotionReflect.readLongField(msgRecord, "msgId", 0L) : 0L;
        long elementId = EmotionReflect.readLongField(msgElement, "elementId", 0L);

        Object marketFaceElement = EmotionReflect.readObjectField(msgElement, "marketFaceElement");
        if (marketFaceElement != null) {
            File mfFile = resolveMarketFaceElementFile(ctx, marketFaceElement);
            if (EmotionImageHelper.convertAndSaveToGallery(ctx, mfFile)) return true;
        }

        Object picElement = EmotionReflect.readObjectField(msgElement, "picElement");
        if (picElement != null) {
            File picFile = resolvePicElementFile(picElement, msgId, peerUid, chatType, elementId);
            if (EmotionImageHelper.convertAndSaveToGallery(ctx, picFile)) return true;
        }

        Object fileElement = EmotionReflect.readObjectField(msgElement, "fileElement");
        if (fileElement != null) {
            File fileEleFile = resolveFileElementFile(fileElement, msgId, peerUid, chatType, elementId);
            if (EmotionImageHelper.convertAndSaveToGallery(ctx, fileEleFile)) return true;
        }
        return false;
    }

    // =========================================================================
    // 4. 通用表情文件提取 (供预览页与批量保存共用)
    // =========================================================================

    public static File extractFavoriteEmotionFile(Context context, Object emoInfo) {
        if (emoInfo == null) return null;
        String clsName = emoInfo.getClass().getName();
        if (clsName.endsWith("PicEmoticonInfo")
                || EmotionReflect.isInstanceOfName(emoInfo, "com.tencent.mobileqq.emoticonview.IPicEmoticonInfo")) {
            return extractFromPicEmoticonInfoWithDownload(emoInfo, context);
        }

        String path = EmotionReflect.readStringFieldOrGetter(emoInfo, "path", "getPath");
        if (!TextUtils.isEmpty(path)) {
            File f = new File(path);
            if (EmotionImageHelper.isNonEmptyFile(f)) return f;
        }

        if (clsName.endsWith("FavoriteLottieEmoticonInfo")) {
            File lottieFile = resolveLottieFavoriteFile(emoInfo);
            if (EmotionImageHelper.isNonEmptyFile(lottieFile)) return lottieFile;
        }

        String url = EmotionReflect.readStringFieldOrGetter(emoInfo, "url", "getUrl");
        if (TextUtils.isEmpty(path) || TextUtils.isEmpty(url)) {
            boolean isCamera = clsName.endsWith("CameraEmoticonInfo");
            int emoId = EmotionReflect.readIntField(emoInfo, "emoId", -1);
            String resId = EmotionReflect.readStringFieldOrGetter(emoInfo, "resID", "getResID");
            String[] dbInfo = lookupRoamingFavoriteRecord(isCamera, emoId, resId, null, null);
            if (TextUtils.isEmpty(path)) path = dbInfo[0];
            if (TextUtils.isEmpty(url)) url = dbInfo[1];
        }

        File resolved = resolveFavoriteRecordFile(context, path, url);
        if (EmotionImageHelper.isNonEmptyFile(resolved)) return resolved;

        File drawableFile = extractFileFromEmoticonDrawable(context, emoInfo);
        if (EmotionImageHelper.isNonEmptyFile(drawableFile)) return drawableFile;

        String thumbPath = EmotionReflect.readStringField(emoInfo, "thumbPath");
        if (!TextUtils.isEmpty(thumbPath)) {
            File f = new File(thumbPath);
            if (EmotionImageHelper.isNonEmptyFile(f)) return f;
        }
        return null;
    }

    public static File extractFromPicEmoticonInfoWithDownload(Object picEmoInfo, Context context) {
        File cached = extractFromPicEmoticonInfo(context, picEmoInfo);
        if (EmotionImageHelper.isNonEmptyFile(cached)) return cached;

        Object emoticon = EmotionReflect.readObjectField(picEmoInfo, "emoticon");
        if (emoticon == null) {
            try {
                emoticon = picEmoInfo.getClass().getMethod("getEmoticon").invoke(picEmoInfo);
            } catch (Throwable ignored) {}
        }
        boolean isApng = (emoticon != null && EmotionReflect.readBooleanField(emoticon, "isAPNG"))
                || EmotionReflect.readBooleanField(picEmoInfo, "isAPNG");
        return tryDownloadEmoticonWithRetry(emoticon, isApng, () -> extractFromPicEmoticonInfo(context, picEmoInfo));
    }

    public static File tryDownloadEmoticonWithRetry(Object emoticon, boolean isApng, Callable<File> supplier) {
        if (emoticon == null || supplier == null) return null;
        int[] taskOrder = isApng ? new int[]{32, 4} : new int[]{4, 32};
        for (int taskType : taskOrder) {
            tryDownloadAioEmoticon(emoticon, taskType);
            try {
                File f = supplier.call();
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public static File extractFromPicEmoticonInfo(Context context, Object picEmoInfo) {
        if (picEmoInfo == null) return null;
        String encPath = EmotionReflect.invokeNoArgString(picEmoInfo, "getBigImagePathIfExists");
        if (!TextUtils.isEmpty(encPath)) {
            File decFile = EmotionImageHelper.resolveLocalOrDecryptFile(context, encPath);
            if (decFile != null) return decFile;
        }
        String bigPath = EmotionReflect.invokeNoArgString(picEmoInfo, "getBigImagePath");
        if (!TextUtils.isEmpty(bigPath)) {
            File f = EmotionImageHelper.resolveLocalOrDecryptFile(context, bigPath);
            if (f != null) return f;
        }
        Object emoticon = EmotionReflect.readObjectField(picEmoInfo, "emoticon");
        if (emoticon == null) {
            try {
                emoticon = picEmoInfo.getClass().getMethod("getEmoticon").invoke(picEmoInfo);
            } catch (Throwable ignored) {}
        }
        if (emoticon != null) {
            String epId = EmotionReflect.readStringField(emoticon, "epId");
            String eId = EmotionReflect.readStringField(emoticon, "eId");
            File epFile = resolveMarketFaceByEpAndEid(context, epId, eId, bigPath, null, null);
            if (EmotionImageHelper.isNonEmptyFile(epFile)) return epFile;
        }
        for (String mName : new String[]{"getAioPreviewPathIfExists", "getThumbImagePath"}) {
            String path = EmotionReflect.invokeNoArgString(picEmoInfo, mName);
            if (!TextUtils.isEmpty(path)) {
                File f = EmotionImageHelper.resolveLocalOrDecryptFile(context, path);
                if (f != null) return f;
            }
        }
        return null;
    }

    public static Object queryEmoticonInfoSync(Object markFaceMsg) {
        Object runtime = EmotionReflect.resolveAppRuntime();
        if (runtime == null || markFaceMsg == null) return null;
        for (String svcName : new String[]{
                "com.tencent.qqnt.emotion.api.IEmoticonManagerService",
                "com.tencent.mobileqq.emosm.api.IEmoticonManagerService"
        }) {
            try {
                Class<?> svcCls = Class.forName(svcName);
                Object svc = EmotionReflect.invokeGetRuntimeService(runtime, svcCls);
                if (svc == null) continue;
                Object info = svcCls.getMethod("syncGetEmoticonInfo", markFaceMsg.getClass()).invoke(svc, markFaceMsg);
                if (info != null) return info;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    /**
     * 通过 epId / eId 定位商城表情原图 (全部按参数签名与类型匹配，不硬编码混淆方法名)
     */
    public static File resolveMarketFaceByEpAndEid(
            Context context, String epId, String eId, String apngPath, String gifPath, String pngPath) {
        if (TextUtils.isEmpty(epId) || TextUtils.isEmpty(eId)) return null;
        String trimEp = epId.trim();
        String trimEid = eId.trim();

        // 1. 9.3.x ESMarketPreviewResourceLoader (按参数签名匹配，无硬编码方法名)
        File loaderFile = resolveEsMarketPreviewLoaderFile(context, trimEp, trimEid, apngPath, gifPath, pngPath);
        if (EmotionImageHelper.isNonEmptyFile(loaderFile)) return loaderFile;

        // 2. 直接检查 cacheDir/es_market_preview/<epId>_<eId>_{apng.png,gif.gif}
        if (context != null && context.getCacheDir() != null) {
            File previewDir = new File(context.getCacheDir(), "es_market_preview");
            for (String suffix : new String[]{"_apng.png", "_gif.gif"}) {
                File f = new File(previewDir, trimEp + "_" + trimEid + suffix);
                if (EmotionImageHelper.isNonEmptyFile(f) && EmotionImageHelper.hasValidImageMagic(f)) {
                    return f;
                }
            }
        }

        // 3. 动态扫描 com.tencent.qqnt.emotion.utils.h 及其伴生对象中 (String, String) -> String 的路径方法
        List<String> candidatePaths = collectMarketFacePathsFromUtil(trimEp, trimEid);
        File previewFallback = null;
        for (String p : candidatePaths) {
            File resolved = EmotionImageHelper.resolveLocalOrDecryptFile(context, p);
            if (!EmotionImageHelper.isNonEmptyFile(resolved)) continue;
            String lower = p.toLowerCase(Locale.ROOT);
            if (lower.contains("preview") || lower.contains("thumb") || lower.endsWith("_aio.png")) {
                if (previewFallback == null) previewFallback = resolved;
            } else {
                return resolved;
            }
        }
        return previewFallback;
    }

    private static List<String> collectMarketFacePathsFromUtil(String epId, String eId) {
        List<String> paths = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            Class<?> hCls = Class.forName("com.tencent.qqnt.emotion.utils.h");
            Object companion = null;
            for (Field f : hCls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType().getName().startsWith(hCls.getName() + "$")) {
                    f.setAccessible(true);
                    companion = f.get(null);
                    if (companion != null) break;
                }
            }
            if (companion != null) {
                for (Method m : companion.getClass().getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers())) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 2 && pts[0] == String.class && pts[1] == String.class
                            && m.getReturnType() == String.class) {
                        try {
                            m.setAccessible(true);
                            Object v = m.invoke(companion, epId, eId);
                            if (v instanceof String && !((String) v).isEmpty() && seen.add((String) v)) {
                                paths.add((String) v);
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
            for (Method m : hCls.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 2 && pts[0] == String.class && pts[1] == String.class
                        && m.getReturnType() == String.class) {
                    try {
                        m.setAccessible(true);
                        Object v = m.invoke(null, epId, eId);
                        if (v instanceof String && !((String) v).isEmpty() && seen.add((String) v)) {
                            paths.add((String) v);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        return paths;
    }

    private static File resolveEsMarketPreviewLoaderFile(
            Context context, String epId, String eId, String apngPath, String gifPath, String pngPath) {
        if (context == null || context.getCacheDir() == null) return null;
        try {
            Class<?> loaderCls = Class.forName("com.tencent.mobileqq.esemoticonservice.utils.ESMarketPreviewResourceLoader");
            Object loader = EmotionReflect.findStaticSelfInstance(loaderCls);
            if (loader == null) return null;
            File cacheDir = new File(context.getCacheDir(), "es_market_preview");

            Method sixArgMethod = null;
            Method threeArgMethod = null;
            for (Method m : loaderCls.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() == void.class) continue;
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 6 && pts[0] == File.class
                        && pts[1] == String.class && pts[2] == String.class
                        && pts[3] == String.class && pts[4] == String.class && pts[5] == String.class) {
                    sixArgMethod = m;
                } else if (pts.length == 3 && pts[0] == File.class
                        && pts[1] == String.class && pts[2] == String.class) {
                    threeArgMethod = m;
                }
            }

            Object res = null;
            if (sixArgMethod != null) {
                try {
                    sixArgMethod.setAccessible(true);
                    res = sixArgMethod.invoke(loader, cacheDir, epId, eId, apngPath, gifPath, pngPath);
                } catch (Throwable ignored) {}
            }
            if (res == null && threeArgMethod != null) {
                try {
                    threeArgMethod.setAccessible(true);
                    res = threeArgMethod.invoke(loader, cacheDir, epId, eId);
                } catch (Throwable ignored) {}
            }
            File file = extractFileFromObject(res);
            if (EmotionImageHelper.isNonEmptyFile(file)) {
                return EmotionImageHelper.hasValidImageMagic(file)
                        ? file : EmotionImageHelper.decryptMarketFaceToTempFile(context, file.getAbsolutePath());
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static File extractFileFromObject(Object obj) {
        if (obj == null) return null;
        if (obj instanceof File) return (File) obj;
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && File.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(obj);
                        if (v instanceof File) return (File) v;
                    } catch (Throwable ignored) {}
                }
            }
            for (Method m : c.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())
                        && m.getParameterTypes().length == 0
                        && File.class.isAssignableFrom(m.getReturnType())) {
                    try {
                        m.setAccessible(true);
                        Object v = m.invoke(obj);
                        if (v instanceof File) return (File) v;
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static File queryEmoticonAndExtractByEpAndEid(
            Context context, String epId, String eId, String encryptKey) {
        if (TextUtils.isEmpty(epId) || TextUtils.isEmpty(eId)) return null;
        String trimEp = epId.trim();
        String trimEid = eId.trim();
        Object runtime = EmotionReflect.resolveAppRuntime();
        if (runtime != null) {
            for (String svcName : new String[]{
                    "com.tencent.mobileqq.emosm.api.IEmoticonManagerService",
                    "com.tencent.qqnt.emotion.api.IEmoticonManagerService"
            }) {
                try {
                    Class<?> svcCls = Class.forName(svcName);
                    Object svc = EmotionReflect.invokeGetRuntimeService(runtime, svcCls);
                    if (svc == null) continue;
                    Object emoticon = svcCls.getMethod("syncFindEmoticonById", String.class, String.class)
                            .invoke(svc, trimEp, trimEid);
                    if (emoticon != null) {
                        File f = resolveMarketFaceByEpAndEid(context, trimEp, trimEid, null, null, null);
                        if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                        boolean isApng = EmotionReflect.readBooleanField(emoticon, "isAPNG");
                        f = tryDownloadEmoticonWithRetry(emoticon, isApng,
                                () -> resolveMarketFaceByEpAndEid(context, trimEp, trimEid, null, null, null));
                        if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                    }
                } catch (Throwable ignored) {}
            }
        }
        try {
            Class<?> mfmCls = Class.forName("com.tencent.mobileqq.data.MarkFaceMessage");
            Object mfMsg = mfmCls.getDeclaredConstructor().newInstance();
            EmotionReflect.setFieldValue(mfMsg, "dwTabID", Integer.parseInt(trimEp));
            EmotionReflect.setFieldValue(mfMsg, "sbufID", EmotionReflect.hexStringToBytes(trimEid));
            if (!TextUtils.isEmpty(encryptKey)) {
                EmotionReflect.setFieldValue(mfMsg, "sbfKey", encryptKey.getBytes(StandardCharsets.UTF_8));
            }
            Object emoInfo = queryEmoticonInfoSync(mfMsg);
            if (emoInfo != null) {
                File mfFile = extractFromPicEmoticonInfoWithDownload(emoInfo, context);
                if (EmotionImageHelper.isNonEmptyFile(mfFile)) return mfFile;
            }
        } catch (Throwable t) {
            PLog.w(TAG, "新版收藏商城表情解析失败: " + t.getMessage());
        }
        return null;
    }

    private static boolean tryDownloadAioEmoticon(Object emoticon, int taskType) {
        Object runtime = EmotionReflect.resolveAppRuntime();
        if (runtime == null || emoticon == null) return false;
        for (String svcName : new String[]{
                "com.tencent.qqnt.emotion.api.IEmojiManagerService",
                "com.tencent.mobileqq.emoticon.api.IEmojiManagerService"
        }) {
            try {
                Class<?> svcCls = Class.forName(svcName);
                Object svc = EmotionReflect.invokeGetRuntimeService(runtime, svcCls);
                if (svc == null) continue;
                Object res = svcCls.getMethod("downloadAIOEmoticon", emoticon.getClass(), int.class)
                        .invoke(svc, emoticon, taskType);
                if (res instanceof Boolean && (Boolean) res) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static File resolveMarketFaceElementFile(Context ctx, Object marketFaceElement) {
        try {
            Object markFaceMsg = convertMarketFaceElementToMessage(marketFaceElement);
            if (markFaceMsg != null) {
                Object picEmoInfo = queryEmoticonInfoSync(markFaceMsg);
                if (picEmoInfo != null) {
                    File f = extractFromPicEmoticonInfoWithDownload(picEmoInfo, ctx);
                    if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "解析商城大表情异常: " + t.getMessage());
        }

        for (String pathField : new String[]{"dynamicFacePath", "staticFacePath"}) {
            String path = EmotionReflect.readStringField(marketFaceElement, pathField);
            if (!TextUtils.isEmpty(path)) {
                File f = new File(path);
                if (EmotionImageHelper.isNonEmptyFile(f) && EmotionImageHelper.hasValidImageMagic(f)) {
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
            Object adapter = EmotionReflect.findStaticSelfInstance(adapterCls);
            if (adapter != null) {
                for (Method m : adapterCls.getDeclaredMethods()) {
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

        try {
            Class<?> mfMsgCls = Class.forName("com.tencent.mobileqq.data.MarkFaceMessage");
            Object msg = mfMsgCls.getDeclaredConstructor().newInstance();
            EmotionReflect.setFieldValue(msg, "dwMSGItemType", EmotionReflect.readIntField(mfElement, "itemType", 0));
            EmotionReflect.setFieldValue(msg, "cFaceInfo", EmotionReflect.readIntField(mfElement, "faceInfo", 0));
            EmotionReflect.setFieldValue(msg, "dwTabID", EmotionReflect.readIntField(mfElement, "emojiPackageId", 0));
            EmotionReflect.setFieldValue(msg, "cSubType", EmotionReflect.readIntField(mfElement, "subType", 0));
            EmotionReflect.setFieldValue(msg, "mediaType", EmotionReflect.readIntField(mfElement, "mediaType", 0));
            EmotionReflect.setFieldValue(msg, "imageWidth", EmotionReflect.readIntField(mfElement, "imageWidth", 0));
            EmotionReflect.setFieldValue(msg, "imageHeight", EmotionReflect.readIntField(mfElement, "imageHeight", 0));
            EmotionReflect.setFieldValue(msg, "faceName", EmotionReflect.readStringField(mfElement, "faceName"));
            String emojiId = EmotionReflect.readStringField(mfElement, "emojiId");
            if (!TextUtils.isEmpty(emojiId)) {
                EmotionReflect.setFieldValue(msg, "sbufID", EmotionReflect.hexStringToBytes(emojiId));
            }
            String key = EmotionReflect.readStringField(mfElement, "key");
            if (key != null) {
                EmotionReflect.setFieldValue(msg, "sbfKey", key.getBytes(StandardCharsets.UTF_8));
            }
            EmotionReflect.setFieldValue(msg, "mobileparam", EmotionReflect.readObjectField(mfElement, "mobileParam"));
            Object emojiTypeObj = EmotionReflect.readObjectField(mfElement, "emojiType");
            if (emojiTypeObj instanceof Integer && ((Integer) emojiTypeObj) == 2) {
                EmotionReflect.setFieldValue(msg, "isAPNG", true);
            }
            return msg;
        } catch (Throwable t) {
            PLog.w(TAG, "构造 MarkFaceMessage 失败: " + t.getMessage());
            return null;
        }
    }

    private static File resolvePicElementFile(
            Object picElement, long msgId, String peerUid, int chatType, long elementId) {
        String expectedPath = resolveKernelMediaPath(picElement, chatType);
        if (!TextUtils.isEmpty(expectedPath)) {
            File f = new File(expectedPath);
            if (EmotionImageHelper.isNonEmptyFile(f)) return f;
        }

        String sourcePath = EmotionReflect.readStringField(picElement, "sourcePath");
        if (!TextUtils.isEmpty(sourcePath)) {
            File f = new File(sourcePath);
            if (EmotionImageHelper.isNonEmptyFile(f)) return f;
        }

        if (msgId != 0L && !TextUtils.isEmpty(peerUid) && elementId != 0L) {
            String downloaded = downloadRichMediaSync(msgId, peerUid, chatType, elementId, 1, 0);
            if (!TextUtils.isEmpty(downloaded)) {
                File f = new File(downloaded);
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
            }
            String rechecked = resolveKernelMediaPath(picElement, chatType);
            if (!TextUtils.isEmpty(rechecked)) {
                File f = new File(rechecked);
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
            }
            String fallbackDl = downloadRichMediaSync(msgId, peerUid, chatType, elementId, 2, 0);
            if (!TextUtils.isEmpty(fallbackDl)) {
                File f = new File(fallbackDl);
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
            }
        }

        Object thumbObj = EmotionReflect.readObjectField(picElement, "thumbPath");
        if (thumbObj instanceof Map) {
            File bestThumb = null;
            int bestKey = Integer.MIN_VALUE;
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) thumbObj).entrySet()) {
                if (!(entry.getValue() instanceof String)) continue;
                File candidate = new File((String) entry.getValue());
                if (!EmotionImageHelper.isNonEmptyFile(candidate)) continue;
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
        String filePath = EmotionReflect.readStringField(fileElement, "filePath");
        if (!TextUtils.isEmpty(filePath)) {
            File f = new File(filePath);
            if (EmotionImageHelper.isNonEmptyFile(f) && EmotionImageHelper.hasValidImageMagic(f)) {
                return f;
            }
        }
        if (msgId != 0L && !TextUtils.isEmpty(peerUid) && elementId != 0L) {
            String downloaded = downloadRichMediaSync(msgId, peerUid, chatType, elementId, 1, 0);
            if (!TextUtils.isEmpty(downloaded)) {
                File f = new File(downloaded);
                if (EmotionImageHelper.isNonEmptyFile(f) && EmotionImageHelper.hasValidImageMagic(f)) {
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
            Constructor<?> ctor = infoCls.getConstructor(
                    int.class, int.class, String.class, String.class,
                    int.class, int.class, byte[].class, String.class, boolean.class);
            int picSubType = EmotionReflect.readIntField(picElement, "picSubType", 0);
            String md5 = EmotionReflect.readStringField(picElement, "md5HexStr");
            String fileName = EmotionReflect.readStringField(picElement, "fileName");
            String fileUuid = EmotionReflect.readStringField(picElement, "fileUuid");
            Object pathInfo = ctor.newInstance(
                    2, picSubType, md5 != null ? md5 : "", fileName != null ? fileName : "",
                    1, 0, null, fileUuid != null ? fileUuid : "", false);
            Object isAppDataPath = EmotionReflect.readObjectField(picElement, "isInApplicationDataPath");
            if (isAppDataPath instanceof Boolean) {
                EmotionReflect.setFieldValue(pathInfo, "isInApplicationDataPath", isAppDataPath);
            }

            if (chatType == 4) {
                try {
                    String guildPath = (String) msgService.getClass()
                            .getMethod("getRichMediaFilePathForGuild", infoCls)
                            .invoke(msgService, pathInfo);
                    if (!TextUtils.isEmpty(guildPath)) return guildPath;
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
            Object svc = MsgSender.getMsgService();
            if (svc != null) return svc;
        } catch (Throwable ignored) {}
        try {
            Object runtime = EmotionReflect.resolveAppRuntime();
            if (runtime != null) {
                Class<?> kernelSvcCls = Class.forName("com.tencent.qqnt.kernel.api.IKernelService");
                Object kernelSvc = EmotionReflect.invokeGetRuntimeService(runtime, kernelSvcCls);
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

            final CountDownLatch latch = new CountDownLatch(1);
            final AtomicReference<String> resultPath = new AtomicReference<>(null);

            listenerProxy = Proxy.newProxyInstance(
                    cl,
                    new Class<?>[]{listenerCls},
                    (proxy, method, args) -> {
                        String mName = method.getName();
                        if ("onRichMediaDownloadComplete".equals(mName)
                                && args != null && args.length == 1 && args[0] != null) {
                            Object info = args[0];
                            long cbMsgId = EmotionReflect.readLongField(info, "msgId", 0L);
                            long cbElemId = EmotionReflect.readLongField(info, "msgElementId", 0L);
                            if (cbMsgId == msgId && (elementId == 0L || cbElemId == elementId)) {
                                long errCode = EmotionReflect.readLongField(info, "fileErrCode", 0L);
                                String cbPath = EmotionReflect.readStringField(info, "filePath");
                                if (errCode == 0L && !TextUtils.isEmpty(cbPath)) {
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
                        return EmotionReflect.defaultValueForType(method.getReturnType());
                    });

            try {
                Object idObj = msgService.getClass().getMethod("addKernelMsgListener", listenerCls)
                        .invoke(msgService, listenerProxy);
                if (idObj instanceof Number) {
                    kernelListenerId = ((Number) idObj).longValue();
                }
            } catch (NoSuchMethodException e) {
                msgService.getClass().getMethod("addMsgListener", listenerCls).invoke(msgService, listenerProxy);
                usedVoidListener = true;
            }

            Object req = reqCls.getDeclaredConstructor().newInstance();
            EmotionReflect.setFieldValue(req, "msgId", msgId);
            EmotionReflect.setFieldValue(req, "peerUid", peerUid);
            EmotionReflect.setFieldValue(req, "chatType", chatType);
            EmotionReflect.setFieldValue(req, "elementId", elementId);
            EmotionReflect.setFieldValue(req, "downloadType", downloadType);
            EmotionReflect.setFieldValue(req, "thumbSize", thumbSize);
            EmotionReflect.setFieldValue(req, "downSourceType", 1);
            EmotionReflect.setFieldValue(req, "triggerType", 1);

            msgService.getClass().getMethod("getRichMediaElement", reqCls).invoke(msgService, req);
            latch.await(15, TimeUnit.SECONDS);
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
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getParameterTypes().length == 0 && targetClassName.equals(m.getReturnType().getName())) {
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

    /**
     * 统一收藏漫游数据库查询 (合并旧版 emoId/resId 与新版 favId/eId/md5 查库)
     */
    private static String[] lookupRoamingFavoriteRecord(
            boolean isCamera, int emoId, String resIdOrFavId, String eId, String md5) {
        String[] result = new String[]{null, null};
        if (emoId < 0 && TextUtils.isEmpty(resIdOrFavId) && TextUtils.isEmpty(eId) && TextUtils.isEmpty(md5)) {
            return result;
        }
        try {
            Object runtime = EmotionReflect.resolveAppRuntime();
            if (runtime == null) return result;
            String svcName = isCamera
                    ? "com.tencent.mobileqq.emosm.api.ICameraEmotionRoamingDBManagerService"
                    : "com.tencent.mobileqq.emosm.api.IFavroamingDBManagerService";
            Class<?> svcCls = Class.forName(svcName);
            Object svc = EmotionReflect.invokeGetRuntimeService(runtime, svcCls);
            if (svc == null) return result;
            Object listObj = svc.getClass().getMethod("getEmoticonDataList").invoke(svc);
            if (!(listObj instanceof List)) return result;
            for (Object data : (List<?>) listObj) {
                if (data == null) continue;
                int dEmoId = EmotionReflect.readIntField(data, "emoId", -1);
                String dResId = EmotionReflect.readStringField(data, "resid");
                String dMd5 = EmotionReflect.readStringField(data, "md5");
                String dPath = EmotionReflect.readStringField(data, "emoPath");
                boolean match = (emoId >= 0 && dEmoId == emoId)
                        || (!TextUtils.isEmpty(resIdOrFavId)
                                && (resIdOrFavId.equals(dResId) || resIdOrFavId.equals(dPath)))
                        || (!TextUtils.isEmpty(eId) && eId.equals(dResId))
                        || (!TextUtils.isEmpty(md5) && md5.equalsIgnoreCase(dMd5));
                if (!match) continue;
                if (TextUtils.isEmpty(dPath)) {
                    try {
                        for (Method m : svc.getClass().getMethods()) {
                            if ("getCustomEmoticonPath".equals(m.getName())
                                    && m.getParameterTypes().length == 1
                                    && m.getParameterTypes()[0].isInstance(data)) {
                                Object pObj = m.invoke(svc, data);
                                if (pObj instanceof String && !((String) pObj).isEmpty()) {
                                    dPath = (String) pObj;
                                    break;
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                result[0] = dPath;
                result[1] = EmotionReflect.readStringField(data, "url");
                return result;
            }
        } catch (Throwable ignored) {}
        return result;
    }

    private static File resolveFavoriteRecordFile(Context context, String path, String url) {
        if (!TextUtils.isEmpty(path)) {
            File f = resolvePathOrUrlFile(context, path);
            if (EmotionImageHelper.isNonEmptyFile(f)) return f;
        }
        File cached = findCachedFavoriteUrlFile(url, path);
        if (EmotionImageHelper.isNonEmptyFile(cached)) return cached;
        if (EmotionImageHelper.isHttpUrl(url)) {
            File dl = resolvePathOrUrlFile(context, url);
            if (EmotionImageHelper.isNonEmptyFile(dl)) return dl;
        }
        return null;
    }

    private static File resolvePathOrUrlFile(Context context, String pathOrUrl) {
        if (TextUtils.isEmpty(pathOrUrl)) return null;
        if (!EmotionImageHelper.isHttpUrl(pathOrUrl)) {
            return EmotionImageHelper.resolveLocalOrDecryptFile(context, pathOrUrl);
        }
        File abs = queryAbsDownloaderFile(pathOrUrl);
        if (EmotionImageHelper.isNonEmptyFile(abs)) {
            File validAbs = EmotionImageHelper.hasValidImageMagic(abs)
                    ? abs : EmotionImageHelper.decryptMarketFaceToTempFile(context, abs.getAbsolutePath());
            if (EmotionImageHelper.isNonEmptyFile(validAbs)) return validAbs;
        }
        File udFile = queryUrlDrawableLocalFile(pathOrUrl);
        if (EmotionImageHelper.isNonEmptyFile(udFile)) {
            File validUd = EmotionImageHelper.hasValidImageMagic(udFile)
                    ? udFile : EmotionImageHelper.decryptMarketFaceToTempFile(context, udFile.getAbsolutePath());
            if (EmotionImageHelper.isNonEmptyFile(validUd)) return validUd;
        }
        File dl = EmotionImageHelper.downloadUrlToTempFile(context, pathOrUrl);
        return EmotionImageHelper.isNonEmptyFile(dl) ? dl : null;
    }

    private static File resolveLottieFavoriteFile(Object emoInfo) {
        try {
            String eid = EmotionReflect.invokeNoArgString(emoInfo, "getEid");
            if (TextUtils.isEmpty(eid)) eid = EmotionReflect.readStringField(emoInfo, "eId");
            if (TextUtils.isEmpty(eid)) return null;
            int idNum = Integer.parseInt(eid.trim());
            Class<?> mgrCls = Class.forName("com.tencent.mobileqq.emoticon.QQSysAndEmojiResMgr");
            Object mgr = mgrCls.getMethod("getInstance").invoke(null);
            if (mgr == null) return null;
            Object resPath = mgrCls.getMethod("getFullResPath", int.class, int.class).invoke(mgr, 4, idNum);
            if (resPath instanceof String && !((String) resPath).isEmpty()) {
                File f = new File((String) resPath);
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                File cached = findCachedFavoriteUrlFile(null, (String) resPath);
                if (EmotionImageHelper.isNonEmptyFile(cached)) return cached;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static File findCachedFavoriteUrlFile(String url, String path) {
        if (!TextUtils.isEmpty(url)) {
            File f = queryAbsDownloaderFile(url);
            if (EmotionImageHelper.isNonEmptyFile(f)) return f;
        }
        if (!TextUtils.isEmpty(path)) {
            for (String h : new String[]{
                    "FAVOROTE_PANEL_DYNAMIC",
                    "FAVORITE_PANEL_THUMB",
                    "BUSINESS_CAMERA_EMO_PANEL_DYNAMIC"
            }) {
                try {
                    String protoUrl = new URL("protocol_vas_extension_image", h, path).toString();
                    File f = queryAbsDownloaderFile(protoUrl);
                    if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static File queryAbsDownloaderFile(String url) {
        try {
            Class<?> cls = Class.forName("com.tencent.mobileqq.transfile.AbsDownloader");
            Object res = cls.getMethod("getFile", String.class).invoke(null, url);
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
                drawable = udCls.getMethod("getDrawable", String.class).invoke(null, url);
            } catch (Throwable ignored) {}
            if (drawable == null) {
                try {
                    Class<?> optCls = Class.forName("com.tencent.image.URLDrawable$URLDrawableOptions");
                    Object opts = optCls.getMethod("obtain").invoke(null);
                    drawable = udCls.getMethod("getDrawable", String.class, optCls).invoke(null, url, opts);
                } catch (Throwable ignored) {}
            }
            if (drawable != null) {
                Object local = drawable.getClass().getMethod("getFileInLocal").invoke(drawable);
                if (local instanceof File && EmotionImageHelper.isNonEmptyFile((File) local)) {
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
            drawable = emoInfo.getClass().getMethod("getBigDrawable", Context.class, float.class)
                    .invoke(emoInfo, context, density);
        } catch (Throwable ignored) {}
        if (drawable == null) {
            try {
                drawable = emoInfo.getClass().getMethod("getDrawable", Context.class, float.class)
                        .invoke(emoInfo, context, density);
            } catch (Throwable ignored) {}
        }
        if (drawable != null && drawable.getClass().getName().endsWith("URLDrawable")) {
            try {
                Method getFile = drawable.getClass().getMethod("getFileInLocal");
                Object res = getFile.invoke(drawable);
                if (res instanceof File && EmotionImageHelper.isNonEmptyFile((File) res)) {
                    return (File) res;
                }
                try {
                    drawable.getClass().getMethod("downloadImediatly").invoke(drawable);
                    res = getFile.invoke(drawable);
                    if (res instanceof File && EmotionImageHelper.isNonEmptyFile((File) res)) {
                        return (File) res;
                    }
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
        }
        return null;
    }
}