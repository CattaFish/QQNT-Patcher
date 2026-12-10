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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 表情文件提取与批量保存：
 * 1. 通用表情 (PicEmoticonInfo / FavoriteEmoticonInfo / MarkFaceMessage) 提取
 * 2. 9.2.x 旧版收藏管理页 (emosm) 批量保存与权限绕过
 * 3. 9.3.95+ 新版收藏管理页 (esemoticonservice) 批量保存、权限绕过与条目解析
 * 4. 聊天记录表情 Tab (ChatHistoryStickerAdapter) 多选批量保存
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

    public static boolean handleFavBatchSave(Object saveManager, List<?> emoticonList) {
        if (!EmotionSaveModule.isModuleActive()) {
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
    // 2. 9.3.95+ 新版收藏管理页 (esemoticonservice/manage)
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
        if (!EmotionSaveModule.isModuleActive()) {
            return false;
        }
        Context appCtx = AppContext.get();
        if (appCtx == null) {
            return false;
        }

        final List<Object> saveTargets = collectEsFavBatchTargets(paths, onUnselected);
        if (saveTargets.isEmpty()) {
            ToastHelper.show(appCtx, "未获取到可保存的表情文件");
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
                ToastHelper.show(workerCtx, "已保存 " + ok + " 个表情到相册");
            } else if (ok > 0) {
                ToastHelper.show(workerCtx, "保存完成：成功 " + ok + " 个，失败 " + fail + " 个");
            } else {
                ToastHelper.show(workerCtx, "保存失败：无法提取选中的表情文件");
            }
        });
        return true;
    }

    public static Object extractEsExtObject(Object item) {
        if (item == null || EmotionReflect.isFrameworkObject(item)) return null;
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
        Object hVal = EmotionReflect.readObjectField(item, "h");
        if (hVal == null || EmotionReflect.isFrameworkObject(hVal)
                || hVal instanceof Number || hVal instanceof Boolean || hVal instanceof CharSequence) {
            return null;
        }
        String hCls = hVal.getClass().getName();
        if (hCls.startsWith("com.tencent.mobileqq.sharepanel.") || hCls.startsWith("kotlin.jvm.")) {
            return null;
        }
        String itemCls = item.getClass().getName();
        if (itemCls.startsWith("com.tencent.mobileqq.esemoticonservice.")
                || hCls.startsWith("com.tencent.mobileqq.esemoticonservice.")) {
            return hVal;
        }
        return null;
    }

    public static File resolveEsFavItemFile(Context context, Object itemOrPath) {
        if (itemOrPath == null) return null;
        if (itemOrPath instanceof String) {
            return resolvePathOrUrlFile(context, (String) itemOrPath);
        }

        Object ext = extractEsExtObject(itemOrPath);
        String gifPath = EmotionReflect.firstNonEmpty(
                EmotionReflect.readStringField(ext, "m"),
                EmotionReflect.invokeNoArgString(ext, "f"));
        String apngPath = EmotionReflect.readStringField(itemOrPath, "e");
        String pngPath = EmotionReflect.readStringField(itemOrPath, "d");
        String resolvedPath = EmotionReflect.invokeNoArgString(itemOrPath, "p");
        String remoteUrl = EmotionReflect.firstNonEmpty(
                EmotionReflect.readStringField(itemOrPath, "j"),
                EmotionReflect.readStringField(itemOrPath, "f"),
                EmotionReflect.extractKvToken(itemOrPath.toString(), "remoteUrl="));
        String thumbPath = EmotionReflect.firstNonEmpty(
                EmotionReflect.readStringField(ext, "n"),
                EmotionReflect.invokeNoArgString(ext, "k"));

        // 1. 优先尝试全尺寸本地文件路径
        for (String p : new String[]{resolvedPath, gifPath, apngPath, pngPath}) {
            if (!TextUtils.isEmpty(p) && !EmotionImageHelper.isHttpUrl(p)) {
                File f = EmotionImageHelper.resolveLocalOrDecryptFile(context, p);
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
            }
        }

        // 2. 商城表情 (isMarkFace=true)
        String extStr = ext != null ? ext.toString() : "";
        boolean isMarkFace = EmotionReflect.readBooleanField(ext, "e")
                || extStr.contains("isMarkFace=true")
                || EmotionReflect.invokeBooleanNoArg(ext, "p");
        if (isMarkFace && ext != null) {
            String eId = EmotionReflect.firstNonEmpty(
                    EmotionReflect.readStringField(ext, "b"),
                    EmotionReflect.invokeNoArgString(ext, "b"),
                    EmotionReflect.extractKvToken(extStr, "eId="));
            String epId = EmotionReflect.firstNonEmpty(
                    EmotionReflect.readStringField(ext, "c"),
                    EmotionReflect.invokeNoArgString(ext, "d"),
                    EmotionReflect.extractKvToken(extStr, "epId="));
            File loaderFile = resolveMarketFaceByEpAndEid(context, epId, eId, apngPath, gifPath, pngPath);
            if (EmotionImageHelper.isNonEmptyFile(loaderFile)) return loaderFile;

            File mfFile = queryEmoticonAndExtractByEpAndEid(
                    context, epId, eId, EmotionReflect.readStringField(ext, "p"));
            if (EmotionImageHelper.isNonEmptyFile(mfFile)) return mfFile;
        }

        // 3. HTTP/HTTPS URL 缓存与下载
        String[] urlCandidates = new String[]{
                gifPath, apngPath, pngPath, resolvedPath, remoteUrl,
                EmotionReflect.readStringField(ext, "k"),
                EmotionReflect.readStringField(ext, "l")
        };
        for (String candidate : urlCandidates) {
            if (EmotionImageHelper.isHttpUrl(candidate)) {
                File f = resolvePathOrUrlFile(context, candidate);
                if (EmotionImageHelper.isNonEmptyFile(f)) return f;
            }
        }

        // 4. 兜底查询 IFavroamingDBManagerService
        File dbFile = lookupFavoriteFileFromRoamingDb(context, itemOrPath, ext, extStr);
        if (EmotionImageHelper.isNonEmptyFile(dbFile)) return dbFile;

        // 5. 缩略图兜底
        File thumbFallback = resolvePathOrUrlFile(context, thumbPath);
        if (EmotionImageHelper.isNonEmptyFile(thumbFallback)) return thumbFallback;

        // 6. 扫描剩余 String 路径/URL 字段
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
                + ", apng=" + apngPath + ", url=" + remoteUrl + ", thumb=" + thumbPath);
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
        Object ext = extractEsExtObject(item);
        String[] tokens = new String[]{
                EmotionReflect.invokeNoArgString(item, "p"),
                EmotionReflect.readStringField(item, "d"),
                EmotionReflect.readStringField(item, "e"),
                EmotionReflect.readStringField(item, "j"),
                EmotionReflect.readStringField(item, "f"),
                EmotionReflect.readStringField(ext, "m"),
                EmotionReflect.invokeNoArgString(ext, "f"),
                EmotionReflect.readStringField(ext, "n"),
                EmotionReflect.invokeNoArgString(ext, "k")
        };
        for (String t : tokens) {
            if (!TextUtils.isEmpty(t)) {
                out.add(t);
            }
        }
    }

    private static Object findEsManageViewModel(Object obj, int depth) {
        if (obj == null || depth < 0) return null;
        if (obj.getClass().getName().contains("ESFavoriteManageViewModel")) {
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
        if (!"STICKER".equalsIgnoreCase(typeName)) {
            return;
        }
        container.post(() -> ensureHistoryStickerDownloadVisible(container));
    }

    private static boolean ensureHistoryStickerDownloadVisible(ViewGroup root) {
        if (root == null) return false;
        int count = root.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = root.getChildAt(i);
            if (child == null) continue;
            if (child instanceof ViewGroup) {
                if (ensureHistoryStickerDownloadVisible((ViewGroup) child)) {
                    return true;
                }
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
        if (!EmotionSaveModule.isModuleActive()) {
            return false;
        }
        final Context ctx = activity != null ? activity : (context != null ? context : AppContext.get());
        if (ctx == null || itemModelList == null || itemModelList.isEmpty()) {
            return false;
        }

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
            final String msg;
            if (ok > 0 && fail == 0) {
                msg = "已保存 " + ok + " 个表情到手机相册";
            } else if (ok > 0) {
                msg = "已保存 " + ok + " 个表情，失败 " + fail + " 个";
            } else {
                msg = "保存失败，请确认表情已加载完成";
            }
            AppContext.runOnUIThread(() -> ToastHelper.show(ctx, msg));
        });

        return true;
    }

    private static boolean saveSingleHistoryStickerItem(Context ctx, Object item) {
        Object msgRecord = resolveModelComponent(item, "com.tencent.qqnt.kernel.nativeinterface.MsgRecord");
        Object msgElement = resolveModelComponent(item, "com.tencent.qqnt.kernel.nativeinterface.MsgElement");
        if (msgElement == null) {
            return false;
        }

        int chatType = msgRecord != null ? EmotionReflect.readIntField(msgRecord, "chatType", 0) : 0;
        String peerUid = msgRecord != null ? EmotionReflect.readStringField(msgRecord, "peerUid") : null;
        long msgId = msgRecord != null ? EmotionReflect.readLongField(msgRecord, "msgId", 0L) : 0L;
        long elementId = EmotionReflect.readLongField(msgElement, "elementId", 0L);

        Object marketFaceElement = EmotionReflect.readObjectField(msgElement, "marketFaceElement");
        if (marketFaceElement != null) {
            File mfFile = resolveMarketFaceElementFile(ctx, marketFaceElement);
            if (EmotionImageHelper.convertAndSaveToGallery(ctx, mfFile)) {
                return true;
            }
        }

        Object picElement = EmotionReflect.readObjectField(msgElement, "picElement");
        if (picElement != null) {
            File picFile = resolvePicElementFile(picElement, msgId, peerUid, chatType, elementId);
            if (EmotionImageHelper.convertAndSaveToGallery(ctx, picFile)) {
                return true;
            }
        }

        Object fileElement = EmotionReflect.readObjectField(msgElement, "fileElement");
        if (fileElement != null) {
            File fileEleFile = resolveFileElementFile(fileElement, msgId, peerUid, chatType, elementId);
            if (EmotionImageHelper.convertAndSaveToGallery(ctx, fileEleFile)) {
                return true;
            }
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
            if (EmotionImageHelper.isNonEmptyFile(f)) {
                return f;
            }
        }

        if (clsName.endsWith("FavoriteLottieEmoticonInfo")) {
            File lottieFile = resolveLottieFavoriteFile(emoInfo);
            if (EmotionImageHelper.isNonEmptyFile(lottieFile)) {
                return lottieFile;
            }
        }

        String url = EmotionReflect.readStringFieldOrGetter(emoInfo, "url", "getUrl");
        String customPathFromDb = null;
        if (TextUtils.isEmpty(path) || TextUtils.isEmpty(url)) {
            String[] dbInfo = lookupCustomEmotionFromDb(emoInfo);
            if (TextUtils.isEmpty(path) && !TextUtils.isEmpty(dbInfo[0])) {
                path = dbInfo[0];
                File f = new File(path);
                if (EmotionImageHelper.isNonEmptyFile(f)) {
                    return f;
                }
            }
            if (TextUtils.isEmpty(url) && !TextUtils.isEmpty(dbInfo[1])) {
                url = dbInfo[1];
            }
            customPathFromDb = dbInfo[0];
        }

        File absCached = findCachedFavoriteUrlFile(url, path);
        if (EmotionImageHelper.isNonEmptyFile(absCached)) {
            return absCached;
        }

        File drawableFile = extractFileFromEmoticonDrawable(context, emoInfo);
        if (EmotionImageHelper.isNonEmptyFile(drawableFile)) {
            return drawableFile;
        }

        if (EmotionImageHelper.isHttpUrl(url)) {
            File downloaded = EmotionImageHelper.downloadUrlToTempFile(context, url);
            if (EmotionImageHelper.isNonEmptyFile(downloaded)) {
                return downloaded;
            }
        }

        if (!TextUtils.isEmpty(customPathFromDb)) {
            File dbFile = new File(customPathFromDb);
            if (EmotionImageHelper.isNonEmptyFile(dbFile)) {
                return dbFile;
            }
        }

        String thumbPath = EmotionReflect.readStringField(emoInfo, "thumbPath");
        if (!TextUtils.isEmpty(thumbPath)) {
            File f = new File(thumbPath);
            if (EmotionImageHelper.isNonEmptyFile(f)) {
                return f;
            }
        }
        return null;
    }

    public static File extractFromPicEmoticonInfoWithDownload(Object picEmoInfo, Context context) {
        File cached = extractFromPicEmoticonInfo(context, picEmoInfo);
        if (EmotionImageHelper.isNonEmptyFile(cached)) {
            return cached;
        }
        Object emoticon = EmotionReflect.readObjectField(picEmoInfo, "emoticon");
        if (emoticon == null) {
            try {
                emoticon = picEmoInfo.getClass().getMethod("getEmoticon").invoke(picEmoInfo);
            } catch (Throwable ignored) {}
        }
        if (emoticon != null) {
            boolean isApng = EmotionReflect.readBooleanField(emoticon, "isAPNG")
                    || EmotionReflect.readBooleanField(picEmoInfo, "isAPNG");
            tryDownloadAioEmoticon(emoticon, isApng ? 32 : 4);
            cached = extractFromPicEmoticonInfo(context, picEmoInfo);
            if (EmotionImageHelper.isNonEmptyFile(cached)) {
                return cached;
            }
            tryDownloadAioEmoticon(emoticon, isApng ? 4 : 32);
            cached = extractFromPicEmoticonInfo(context, picEmoInfo);
            if (EmotionImageHelper.isNonEmptyFile(cached)) {
                return cached;
            }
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
        String[] serviceNames = {
                "com.tencent.qqnt.emotion.api.IEmoticonManagerService",
                "com.tencent.mobileqq.emosm.api.IEmoticonManagerService"
        };
        for (String svcName : serviceNames) {
            try {
                Class<?> svcCls = Class.forName(svcName);
                Object svc = EmotionReflect.invokeGetRuntimeService(runtime, svcCls);
                if (svc == null) continue;
                Method syncMethod = svcCls.getMethod("syncGetEmoticonInfo", markFaceMsg.getClass());
                Object info = syncMethod.invoke(svc, markFaceMsg);
                if (info != null) return info;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public static File resolveMarketFaceByEpAndEid(
            Context context, String epId, String eId, String apngPath, String gifPath, String pngPath) {
        if (TextUtils.isEmpty(epId) || TextUtils.isEmpty(eId)) {
            return null;
        }
        String trimEp = epId.trim();
        String trimEid = eId.trim();

        File loaderFile = resolveEsMarketPreviewLoaderFile(context, trimEp, trimEid, apngPath, gifPath, pngPath);
        if (EmotionImageHelper.isNonEmptyFile(loaderFile)) {
            return loaderFile;
        }

        if (context != null && context.getCacheDir() != null) {
            File previewDir = new File(context.getCacheDir(), "es_market_preview");
            for (String suffix : new String[]{"_apng.png", "_gif.gif"}) {
                File f = new File(previewDir, trimEp + "_" + trimEid + suffix);
                if (EmotionImageHelper.isNonEmptyFile(f) && EmotionImageHelper.hasValidImageMagic(f)) {
                    return f;
                }
            }
        }

        try {
            Class<?> hCls = Class.forName("com.tencent.qqnt.emotion.utils.h");
            Field aField = EmotionReflect.findFieldRecursive(hCls, "a");
            Object hInst = aField != null ? aField.get(null) : null;
            if (hInst != null) {
                for (String mName : new String[]{"a", "b", "d"}) {
                    try {
                        Method m = hInst.getClass().getMethod(mName, String.class, String.class);
                        Object pObj = m.invoke(hInst, trimEp, trimEid);
                        if (pObj instanceof String && !((String) pObj).isEmpty()) {
                            File resolved = EmotionImageHelper.resolveLocalOrDecryptFile(context, (String) pObj);
                            if (EmotionImageHelper.isNonEmptyFile(resolved)) {
                                return resolved;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean tryDownloadAioEmoticon(Object emoticon, int taskType) {
        Object runtime = EmotionReflect.resolveAppRuntime();
        if (runtime == null || emoticon == null) return false;
        String[] serviceNames = {
                "com.tencent.qqnt.emotion.api.IEmojiManagerService",
                "com.tencent.mobileqq.emoticon.api.IEmojiManagerService"
        };
        for (String svcName : serviceNames) {
            try {
                Class<?> svcCls = Class.forName(svcName);
                Object svc = EmotionReflect.invokeGetRuntimeService(runtime, svcCls);
                if (svc == null) continue;
                Method dl = svcCls.getMethod("downloadAIOEmoticon", emoticon.getClass(), int.class);
                Object res = dl.invoke(svc, emoticon, taskType);
                if (res instanceof Boolean && (Boolean) res) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static File resolveEsMarketPreviewLoaderFile(
            Context context, String epId, String eId, String apngPath, String gifPath, String pngPath) {
        if (context == null || context.getCacheDir() == null) {
            return null;
        }
        try {
            Class<?> loaderCls = Class.forName("com.tencent.mobileqq.esemoticonservice.utils.ESMarketPreviewResourceLoader");
            Field instField = EmotionReflect.findFieldRecursive(loaderCls, "a");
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
                if (fileObj instanceof File && EmotionImageHelper.isNonEmptyFile((File) fileObj)) {
                    File f = (File) fileObj;
                    return EmotionImageHelper.hasValidImageMagic(f)
                            ? f : EmotionImageHelper.decryptMarketFaceToTempFile(context, f.getAbsolutePath());
                }
            }
        } catch (Throwable ignored) {}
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
                    Method findById = svcCls.getMethod("syncFindEmoticonById", String.class, String.class);
                    Object emoticon = findById.invoke(svc, trimEp, trimEid);
                    if (emoticon != null) {
                        boolean isApng = EmotionReflect.readBooleanField(emoticon, "isAPNG");
                        File f = resolveMarketFaceByEpAndEid(context, trimEp, trimEid, null, null, null);
                        if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                        tryDownloadAioEmoticon(emoticon, isApng ? 32 : 4);
                        f = resolveMarketFaceByEpAndEid(context, trimEp, trimEid, null, null, null);
                        if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                        tryDownloadAioEmoticon(emoticon, isApng ? 4 : 32);
                        f = resolveMarketFaceByEpAndEid(context, trimEp, trimEid, null, null, null);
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
            Field instField = EmotionReflect.findFieldRecursive(adapterCls, "a");
            Object adapter = instField != null ? instField.get(null) : null;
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
                    if (!TextUtils.isEmpty(guildPath)) {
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
                Method addLong = msgService.getClass().getMethod("addKernelMsgListener", listenerCls);
                Object idObj = addLong.invoke(msgService, listenerProxy);
                if (idObj instanceof Number) {
                    kernelListenerId = ((Number) idObj).longValue();
                }
            } catch (NoSuchMethodException e) {
                Method addVoid = msgService.getClass().getMethod("addMsgListener", listenerCls);
                addVoid.invoke(msgService, listenerProxy);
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
        }
        for (Class<?> cur = model.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Method m : cur.getDeclaredMethods()) {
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
            if (TextUtils.isEmpty(eid)) {
                eid = EmotionReflect.readStringField(emoInfo, "eId");
            }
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
            String[] hosts = {
                    "FAVOROTE_PANEL_DYNAMIC",
                    "FAVORITE_PANEL_THUMB",
                    "BUSINESS_CAMERA_EMO_PANEL_DYNAMIC"
            };
            for (String h : hosts) {
                try {
                    String protoUrl = new URL("protocol_vas_extension_image", h, path).toString();
                    File f = queryAbsDownloaderFile(protoUrl);
                    if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static String[] lookupCustomEmotionFromDb(Object emoInfo) {
        String[] result = new String[]{null, null};
        try {
            Object runtime = EmotionReflect.resolveAppRuntime();
            if (runtime == null) return result;
            int emoId = EmotionReflect.readIntField(emoInfo, "emoId", -1);
            String resId = EmotionReflect.readStringFieldOrGetter(emoInfo, "resID", "getResID");
            boolean isCamera = emoInfo.getClass().getName().endsWith("CameraEmoticonInfo");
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
                boolean match = (emoId >= 0 && dEmoId == emoId)
                        || (!TextUtils.isEmpty(resId) && resId.equals(dResId));
                if (!match) continue;
                String emoPath = EmotionReflect.readStringField(data, "emoPath");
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
                result[1] = EmotionReflect.readStringField(data, "url");
                return result;
            }
        } catch (Throwable ignored) {}
        return result;
    }

    private static File lookupFavoriteFileFromRoamingDb(
            Context context, Object item, Object ext, String extStr) {
        try {
            Object runtime = EmotionReflect.resolveAppRuntime();
            if (runtime == null) return null;
            String favId = EmotionReflect.firstNonEmpty(
                    EmotionReflect.readStringField(item, "b"),
                    EmotionReflect.readStringField(ext, "a"),
                    EmotionReflect.extractKvToken(extStr, "favoriteId="));
            String eId = EmotionReflect.firstNonEmpty(
                    EmotionReflect.readStringField(ext, "b"),
                    EmotionReflect.extractKvToken(extStr, "eId="));
            String md5 = EmotionReflect.firstNonEmpty(
                    EmotionReflect.readStringField(ext, "d"),
                    EmotionReflect.extractKvToken(extStr, "md5="));
            if (TextUtils.isEmpty(favId) && TextUtils.isEmpty(eId) && TextUtils.isEmpty(md5)) {
                return null;
            }
            Class<?> svcCls = Class.forName("com.tencent.mobileqq.emosm.api.IFavroamingDBManagerService");
            Object svc = EmotionReflect.invokeGetRuntimeService(runtime, svcCls);
            if (svc == null) return null;
            Object listObj = svc.getClass().getMethod("getEmoticonDataList").invoke(svc);
            if (!(listObj instanceof List)) return null;
            for (Object data : (List<?>) listObj) {
                if (data == null) continue;
                String dResId = EmotionReflect.readStringField(data, "resid");
                String dMd5 = EmotionReflect.readStringField(data, "md5");
                String dPath = EmotionReflect.readStringField(data, "emoPath");
                String dUrl = EmotionReflect.readStringField(data, "url");
                boolean match = (!TextUtils.isEmpty(favId) && (favId.equals(dResId) || favId.equals(dPath)))
                        || (!TextUtils.isEmpty(eId) && eId.equals(dResId))
                        || (!TextUtils.isEmpty(md5) && md5.equalsIgnoreCase(dMd5));
                if (!match) continue;
                if (!TextUtils.isEmpty(dPath)) {
                    File f = resolvePathOrUrlFile(context, dPath);
                    if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                }
                File cached = findCachedFavoriteUrlFile(dUrl, dPath);
                if (EmotionImageHelper.isNonEmptyFile(cached)) return cached;
                if (!TextUtils.isEmpty(dUrl)) {
                    File f = resolvePathOrUrlFile(context, dUrl);
                    if (EmotionImageHelper.isNonEmptyFile(f)) return f;
                }
            }
        } catch (Throwable ignored) {}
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