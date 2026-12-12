package com.tencent.qqnt.patch.modules.chat;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;

import com.tencent.mobileqq.data.EmoticonPackage;
import com.tencent.mobileqq.emoticonview.EmotionPanelData;
import com.tencent.mobileqq.emoticonview.EmotionPanelInfo;
import com.tencent.mobileqq.emoticonview.FavoriteEmoticonInfo;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.ui.NativeSettingHelper;
import com.tencent.qqnt.patch.ui.SettingDialogBuilder;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.StorageHelper;
import com.tencent.qqnt.patch.util.ToastHelper;
import com.tencent.qqnt.patch.util.UiUtils;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

public class TgStickerModule implements IPatchModule {

    private static final String TAG = "TgSticker";
    private static final String EPID_PREFIX = "zzz:local:";
    private static final String ACTION_PREFIX = "zzz:";
    private static final String CACHE_DIR_NAME = ".cache";
    private static final int MAX_PENDING_INACTIVE_JOBS = 60;

    public static final String KEY_REMOVE_QQ_EMOTICONS = "zzz_tg_remove_qq_emoticons";
    public static final String KEY_REMOVE_QQ_MISC      = "zzz_tg_remove_qq_misc";
    public static final String KEY_PANEL_COLUMNS       = "zzz_tg_panel_columns";

    private static final Set<String> ALLOWED_EXTS = new HashSet<>(
            Arrays.asList(".png", ".jpg", ".jpeg", ".gif", ".webp", ".webm")
    );

    private static final Map<String, StickerPanel> sPanelMap = new ConcurrentHashMap<>();
    private static volatile List<StickerPanel> sOrderedPanels = Collections.emptyList();
    private static volatile long sLastScanTime = 0L;
    private static final long SCAN_INTERVAL_MS = 10000L;

    private static final Map<String, String> sCacheToWebmMap = new ConcurrentHashMap<>();
    private static final Map<String, String> sCacheToPanelMap = new ConcurrentHashMap<>();
    private static final Map<String, Object> sConvertLocks = new ConcurrentHashMap<>();
    private static final Map<String, List<WeakReference<Drawable>>> sPanelDrawables = new ConcurrentHashMap<>();
    private static final Set<String> sPendingCoverPaths = ConcurrentHashMap.newKeySet();
    private static final Semaphore sCodecSemaphore = new Semaphore(1);
    private static final ExecutorService sCoverPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "TgSticker-Cover");
        t.setPriority(Thread.MIN_PRIORITY);
        t.setDaemon(true);
        return t;
    });
    private static final Handler sUiHandler = new Handler(Looper.getMainLooper());

    private static volatile String sActivePanelId = null;
    private static volatile Object sTgJobQueue = null;
    private static volatile boolean sJobQueueInitTried = false;

    private static volatile Field sDownloadParamsUrlField;
    private static volatile Field sDownloadParamsExtraField;
    private static volatile boolean sReflectInitTried = false;

    private static volatile Field sJobQueueRunningField;
    private static volatile Field sJobQueueMaxRunningField;
    private static volatile Field sJobQueueListField;
    private static volatile Field sDownloadRunnableUrlField;
    private static volatile Field sDownloadRunnableStateField;
    private static volatile Method sDownloadRunnableCancelMethod;
    private static volatile Method sUrlStateOnCancelledMethod;
    private static volatile boolean sQueueReflectTried = false;

    private static volatile Class<?> sUrlDrawableClass;
    private static volatile Method sUrlDrawableSetIgnorePause;
    private static volatile Method sUrlDrawableGetStatus;
    private static volatile Method sUrlDrawableRestartDownload;
    private static volatile boolean sDrawableReflectTried = false;

    @Override public String getId() { return "tg_stickers"; }
    @Override public String getName() { return "Telegram 表情包集"; }

    @Override public String getSubName() {
        if (!isEnabled()) {
            return "加载 /zzz/stickers/ 目录下的外部表情包";
        }
        int orphanCount = getOrphanImages().size();
        if (orphanCount > 0) {
            return "检测到 " + orphanCount + " 张图片未放入子文件夹，无法识别";
        }
        int count = sPanelMap.size();
        String summary = "已加载 " + count + " 个表情包 (" + getPanelColumns() + "列)";
        if (isRemoveQQEmoticons() || isRemoveQQMisc()) {
            summary += "，已开启净化";
        }
        return summary;
    }

    @Override public boolean defaultEnabled() { return false; }
    @Override public boolean hasConfig() { return true; }

    @Override
    public List<Object> getSubSettingItems(ClassLoader cl, Activity activity, Runnable onRefresh) {
        List<Object> items = new ArrayList<>();
        items.add(NativeSettingHelper.createClickable(
                cl, "  ↳ 表情包配置", "配置", true, false,
                v -> onConfigClick(activity, onRefresh)
        ));
        return items;
    }

    public static List<File> getOrphanImages() {
        File baseDir = getStickerBaseDir();
        if (!baseDir.exists() || !baseDir.isDirectory()) return Collections.emptyList();
        File[] files = baseDir.listFiles();
        if (files == null) return Collections.emptyList();

        List<File> orphans = new ArrayList<>();
        for (File f : files) {
            if (f.isFile() && !f.getName().startsWith(".")) {
                String name = f.getName().toLowerCase(Locale.ROOT);
                int dotIdx = name.lastIndexOf(".");
                if (dotIdx != -1 && ALLOWED_EXTS.contains(name.substring(dotIdx))) {
                    orphans.add(f);
                }
            }
        }
        return orphans;
    }

    public static int autoCollectOrphanImages() {
        List<File> orphans = getOrphanImages();
        if (orphans.isEmpty()) return 0;

        File baseDir = getStickerBaseDir();
        File targetDir = new File(baseDir, "默认表情包");
        int suffix = 1;
        while (targetDir.exists() && !targetDir.isDirectory()) {
            targetDir = new File(baseDir, "默认表情包_" + suffix);
            suffix++;
        }
        if (!targetDir.exists()) {
            targetDir.mkdirs();
        }

        int successCount = 0;
        for (File img : orphans) {
            File dest = new File(targetDir, img.getName());
            if (img.renameTo(dest)) {
                successCount++;
            }
        }
        return successCount;
    }

    @Override
    public void onConfigClick(Activity activity, Runnable onSaved) {
        if (activity == null || activity.isFinishing()) return;

        List<StickerPanel> currentPanels = getPanels();
        final String stickerPath = getStickerBaseDir().getAbsolutePath();
        final List<File> orphanImages = getOrphanImages();

        final int[] tempColumns = new int[]{ getPanelColumns() };
        final boolean[] tempRemoveEmoticons = new boolean[]{ isRemoveQQEmoticons() };
        final boolean[] tempRemoveMisc = new boolean[]{ isRemoveQQMisc() };

        SettingDialogBuilder builder = SettingDialogBuilder.build(activity, "Telegram 表情包设置");

        builder.addTip("[存储路径] " + stickerPath + " (点击复制)\n"
                + "[目录规范] stickers/表情包名称/图片文件\n"
                + "[当前状态] 已识别 " + currentPanels.size() + " 个表情包", v -> {
            UiUtils.copyToClipboard(activity, "sticker_path", stickerPath);
            ToastHelper.show(activity, "已复制路径");
        });

        if (!orphanImages.isEmpty()) {
            builder.addNoticeBanner(
                    "发现 " + orphanImages.size() + " 张图片未放入子文件夹",
                    "直接位于 stickers 根目录的图片无法被识别。每个表情包需要作为一个独立的子文件夹存放。",
                    "移动至「默认表情包」文件夹",
                    v -> {
                        int moved = autoCollectOrphanImages();
                        sLastScanTime = 0L;
                        sPanelMap.clear();
                        sOrderedPanels = Collections.emptyList();
                        ToastHelper.show(activity, "已将 " + moved + " 张图片移动至「默认表情包」");
                        if (onSaved != null) onSaved.run();
                    }
            );
        }

        builder.addStepper("表情包显示列数", "每行排列表情数量", 3, 8, tempColumns[0], val -> tempColumns[0] = val)
                .addSwitch("移除商城表情", "隐藏官方商城下载的表情，仅保留外部贴纸", tempRemoveEmoticons[0], checked -> tempRemoveEmoticons[0] = checked)
                .addSwitch("移除杂项入口", "隐藏GIF热图、动效推广等杂项", tempRemoveMisc[0], checked -> tempRemoveMisc[0] = checked)
                .setPositiveButton("保存并更新", dialog -> {
                    setPanelColumns(tempColumns[0]);
                    setRemoveQQEmoticons(tempRemoveEmoticons[0]);
                    setRemoveQQMisc(tempRemoveMisc[0]);
                    sLastScanTime = 0L;
                    sPanelMap.clear();
                    sOrderedPanels = Collections.emptyList();
                    dialog.dismiss();
                    ToastHelper.show(activity, "已保存配置 (" + tempColumns[0] + "列)");
                    if (onSaved != null) onSaved.run();
                })
                .show();
    }

    public static int getPanelColumns() {
        String val = ConfigManager.getString(KEY_PANEL_COLUMNS, "5");
        try {
            int c = Integer.parseInt(val.trim());
            if (c >= 3 && c <= 8) return c;
        } catch (Throwable ignored) {}
        return 5;
    }

    public static void setPanelColumns(int columns) {
        ConfigManager.setString(KEY_PANEL_COLUMNS, String.valueOf(columns));
    }

    public static boolean isRemoveQQEmoticons() { return ConfigManager.hasFlag(KEY_REMOVE_QQ_EMOTICONS); }
    public static void setRemoveQQEmoticons(boolean enable) { ConfigManager.setFlag(KEY_REMOVE_QQ_EMOTICONS, enable); }
    public static boolean isRemoveQQMisc() { return ConfigManager.hasFlag(KEY_REMOVE_QQ_MISC); }
    public static void setRemoveQQMisc(boolean enable) { ConfigManager.setFlag(KEY_REMOVE_QQ_MISC, enable); }

    @Override
    public void onInit(Context context) {
        ensureStickerDir();
        if (ConfigManager.isModuleEnabled("tg_stickers", false)) {
            sCoverPool.execute(() -> {
                try {
                    List<StickerPanel> panels = getPanels();
                    for (StickerPanel p : panels) {
                        if (!ConfigManager.isModuleEnabled("tg_stickers", false)) break;
                        p.prewarmCoverSync();
                    }
                } catch (Throwable ignored) {}
            });
        }
    }

    @Override
    public void onAIOHide() {
        sActivePanelId = null;
        clearPendingJobs(0);
    }

    public static File getStickerBaseDir() {
        return StorageHelper.getZzzSubDir(null, "stickers", false);
    }

    public static File getCacheBaseDir() {
        return new File(getStickerBaseDir(), CACHE_DIR_NAME);
    }

    private static void ensureStickerDir() {
        try {
            File baseDir = getStickerBaseDir();
            if (!baseDir.exists()) baseDir.mkdirs();

            File noMedia = new File(baseDir, ".nomedia");
            if (!noMedia.exists()) noMedia.createNewFile();

            File cacheDir = getCacheBaseDir();
            if (!cacheDir.exists()) cacheDir.mkdirs();

            File sampleDir = new File(baseDir, "示例表情包");
            File[] subs = baseDir.listFiles(f -> f.isDirectory() && !f.getName().startsWith("."));
            if (subs == null || subs.length == 0) {
                sampleDir.mkdirs();
            }
        } catch (Throwable t) {
            PLog.w(TAG, "创建表情包目录异常: " + t.getMessage());
        }
    }

    public static synchronized List<StickerPanel> getPanels() {
        long now = System.currentTimeMillis();
        if (now - sLastScanTime < SCAN_INTERVAL_MS && !sOrderedPanels.isEmpty()) {
            return new ArrayList<>(sOrderedPanels);
        }

        ensureStickerDir();
        File baseDir = getStickerBaseDir();
        File[] subDirs = baseDir.listFiles();

        List<StickerPanel> panels = new ArrayList<>();
        Set<String> currentKeys = new HashSet<>();
        Set<String> activePanelHashes = new HashSet<>();

        if (subDirs != null) {
            Arrays.sort(subDirs, (f1, f2) -> compareNatural(f1.getName(), f2.getName()));
            for (File dir : subDirs) {
                if (dir.isDirectory() && !dir.getName().startsWith(".")) {
                    String panelId = dir.getName();
                    currentKeys.add(panelId);
                    activePanelHashes.add(md5Hex(panelId));

                    StickerPanel panel = sPanelMap.get(panelId);
                    if (panel == null || panel.isExpired()) {
                        panel = new StickerPanel(dir, panelId);
                        sPanelMap.put(panelId, panel);
                    }
                    if (!panel.getEmoticons().isEmpty()) {
                        panels.add(panel);
                    }
                }
            }
        }

        sPanelMap.keySet().retainAll(currentKeys);

        File cacheBase = getCacheBaseDir();
        File[] cacheSubs = cacheBase.listFiles();
        if (cacheSubs != null) {
            for (File cs : cacheSubs) {
                if (cs.isDirectory() && !activePanelHashes.contains(cs.getName())) {
                    deleteRecursive(cs);
                }
            }
        }

        sOrderedPanels = Collections.unmodifiableList(new ArrayList<>(panels));
        sLastScanTime = now;
        return panels;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static List modifyPanelDataList(List originalList) {
        if (!ConfigManager.isModuleEnabled("tg_stickers", false) || originalList == null || originalList.isEmpty()) {
            return originalList;
        }

        if (originalList.size() == 1) {
            Object first = originalList.get(0);
            if (first instanceof EmotionPanelInfo && ((EmotionPanelInfo) first).type == 16) {
                return originalList;
            }
        }

        try {
            boolean removeEmoticons = isRemoveQQEmoticons();
            boolean removeMisc = isRemoveQQMisc();

            Set<Integer> baseWhiteList = new HashSet<>(Arrays.asList(18, 7, 1, 4));
            if (!removeMisc) {
                baseWhiteList.addAll(Arrays.asList(13, 12, 17, 19, 21, 14));
            }

            Iterator iterator = originalList.iterator();
            while (iterator.hasNext()) {
                Object itemObj = iterator.next();
                if (!(itemObj instanceof EmotionPanelInfo)) continue;
                EmotionPanelInfo info = (EmotionPanelInfo) itemObj;

                if (info.emotionPkg != null && info.emotionPkg.epId != null && info.emotionPkg.epId.startsWith(EPID_PREFIX)) {
                    continue;
                }

                if (info.type == 6 || info.type == 10) {
                    if (removeEmoticons) {
                        iterator.remove();
                    }
                    continue;
                }

                if (!baseWhiteList.contains(info.type)) {
                    iterator.remove();
                }
            }

            List<StickerPanel> panels = getPanels();
            if (panels.isEmpty()) return originalList;

            int columnNum = getPanelColumns();

            int targetInsertIndex = -1;
            for (int i = 0; i < originalList.size(); i++) {
                Object itemObj = originalList.get(i);
                if (itemObj instanceof EmotionPanelInfo) {
                    EmotionPanelInfo item = (EmotionPanelInfo) itemObj;
                    if ((item.type == 6 || item.type == 10) && item.emotionPkg != null && item.emotionPkg.epId != null) {
                        if (!item.emotionPkg.epId.startsWith(EPID_PREFIX)) {
                            targetInsertIndex = i;
                            break;
                        }
                    }
                }
            }

            if (targetInsertIndex < 0) {
                for (int i = 0; i < originalList.size(); i++) {
                    Object itemObj = originalList.get(i);
                    if (itemObj instanceof EmotionPanelInfo && ((EmotionPanelInfo) itemObj).type == 4) {
                        targetInsertIndex = i + 1;
                        break;
                    }
                }
            }

            if (targetInsertIndex < 0) {
                targetInsertIndex = originalList.size();
            }

            Set<String> existingEpIds = new HashSet<>();
            for (Object itemObj : originalList) {
                if (itemObj instanceof EmotionPanelInfo) {
                    EmotionPanelInfo item = (EmotionPanelInfo) itemObj;
                    if (item.emotionPkg != null && item.emotionPkg.epId != null) {
                        existingEpIds.add(item.emotionPkg.epId);
                    }
                }
            }

            int offset = 0;
            for (StickerPanel panel : panels) {
                String epId = panel.getEpId();
                if (existingEpIds.contains(epId)) continue;

                EmotionPanelInfo panelInfo = new EmotionPanelInfo(6, columnNum, panel.getEmoticonPackage());
                int insertPos = Math.min(targetInsertIndex + offset, originalList.size());
                originalList.add(insertPos, panelInfo);
                existingEpIds.add(epId);
                offset++;
            }

        } catch (Throwable t) {
            PLog.e(TAG, "modifyPanelDataList 异常", t);
        }

        return originalList;
    }

    public static List<EmotionPanelData> getEmoticonData(Object emotionPanelInfoObj) {
        if (!ConfigManager.isModuleEnabled("tg_stickers", false)) {
            return null;
        }
        if (emotionPanelInfoObj instanceof EmotionPanelInfo) {
            EmotionPanelInfo info = (EmotionPanelInfo) emotionPanelInfoObj;
            if (info.emotionPkg != null && info.emotionPkg.epId != null) {
                String epId = info.emotionPkg.epId;
                if (epId.startsWith(EPID_PREFIX)) {
                    String panelId = epId.substring(EPID_PREFIX.length());
                    StickerPanel panel = sPanelMap.get(panelId);
                    if (panel != null) {
                        panel.refreshIfSignatureChanged();
                        List<FavoriteEmoticonInfo> emos = panel.getEmoticons();
                        return new ArrayList<>(emos);
                    }
                }
            }
        }
        return null;
    }

    public static void onPanelPageSelected(Object emotionPanelInfoObj) {
        if (!ConfigManager.isModuleEnabled("tg_stickers", false)) {
            sActivePanelId = null;
            return;
        }
        String newPanelId = null;
        if (emotionPanelInfoObj instanceof EmotionPanelInfo) {
            EmotionPanelInfo info = (EmotionPanelInfo) emotionPanelInfoObj;
            if (info.emotionPkg != null && info.emotionPkg.epId != null
                    && info.emotionPkg.epId.startsWith(EPID_PREFIX)) {
                newPanelId = info.emotionPkg.epId.substring(EPID_PREFIX.length());
            }
        }
        sActivePanelId = newPanelId;
        if (newPanelId != null) {
            promoteActivePanelInQueue(newPanelId);
            restartPanelFailedDrawables(newPanelId);
        }
    }

    public static Drawable onStickerDrawableCreated(Object favInfoObj, Drawable drawable) {
        if (drawable == null || !ConfigManager.isModuleEnabled("tg_stickers", false)) {
            return drawable;
        }
        try {
            if (!ensureDrawableReflect(drawable)) {
                return drawable;
            }
            if (sUrlDrawableSetIgnorePause != null) {
                sUrlDrawableSetIgnorePause.invoke(drawable, true);
            }
            if (sUrlDrawableGetStatus != null && sUrlDrawableRestartDownload != null) {
                int status = ((Integer) sUrlDrawableGetStatus.invoke(drawable)).intValue();
                if (status == 2 || status == 3) {
                    sUrlDrawableRestartDownload.invoke(drawable);
                }
            }
            if (favInfoObj instanceof FavoriteEmoticonInfo) {
                String panelId = extractPanelIdFromActionData(((FavoriteEmoticonInfo) favInfoObj).actionData);
                if (panelId != null) {
                    trackPanelDrawable(panelId, drawable);
                }
            }
        } catch (Throwable ignored) {}
        return drawable;
    }

    private static void trackPanelDrawable(String panelId, Drawable drawable) {
        List<WeakReference<Drawable>> list = sPanelDrawables.get(panelId);
        if (list == null) {
            List<WeakReference<Drawable>> created = Collections.synchronizedList(new ArrayList<>());
            List<WeakReference<Drawable>> prev = sPanelDrawables.putIfAbsent(panelId, created);
            list = (prev != null) ? prev : created;
        }
        synchronized (list) {
            boolean already = false;
            Iterator<WeakReference<Drawable>> it = list.iterator();
            while (it.hasNext()) {
                Drawable d = it.next().get();
                if (d == null) {
                    it.remove();
                } else if (d == drawable) {
                    already = true;
                }
            }
            if (!already) {
                if (list.size() > 200) {
                    list.subList(0, list.size() - 150).clear();
                }
                list.add(new WeakReference<>(drawable));
            }
        }
    }

    private static void restartPanelFailedDrawables(String panelId) {
        List<WeakReference<Drawable>> list = sPanelDrawables.get(panelId);
        if (list == null || list.isEmpty()) return;
        try {
            synchronized (list) {
                Iterator<WeakReference<Drawable>> it = list.iterator();
                while (it.hasNext()) {
                    Drawable d = it.next().get();
                    if (d == null) {
                        it.remove();
                        continue;
                    }
                    if (!ensureDrawableReflect(d)) continue;
                    if (sUrlDrawableGetStatus != null && sUrlDrawableRestartDownload != null) {
                        int st = ((Integer) sUrlDrawableGetStatus.invoke(d)).intValue();
                        if (st == 2 || st == 3) {
                            sUrlDrawableRestartDownload.invoke(d);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public static Object getStickerJobQueue(URL url) {
        if (url == null || !ConfigManager.isModuleEnabled("tg_stickers", false)) {
            return null;
        }
        String host = url.getHost();
        if (!"FAVORITE_PANEL_THUMB_NEW".equals(host)
                && !"FAVORITE_PANEL_THUMB".equals(host)
                && !"FAVOROTE_PANEL_DYNAMIC".equals(host)) {
            return null;
        }
        String path = url.getFile();
        if (path == null || !sCacheToWebmMap.containsKey(path)) {
            return null;
        }
        return getOrCreateTgJobQueue();
    }

    private static Object getOrCreateTgJobQueue() {
        if (sTgJobQueue != null) return sTgJobQueue;
        if (sJobQueueInitTried) return null;
        synchronized (TgStickerModule.class) {
            if (sTgJobQueue != null) return sTgJobQueue;
            if (sJobQueueInitTried) return null;
            sJobQueueInitTried = true;
            try {
                Class<?> cls = Class.forName("com.tencent.image.JobQueue");
                Constructor<?> ctor = cls.getConstructor(int.class);
                sTgJobQueue = ctor.newInstance(2);
            } catch (Throwable t) {
                PLog.w(TAG, "初始化独立 TG 队列失败: " + t.getMessage());
            }
            return sTgJobQueue;
        }
    }

    @SuppressWarnings("unchecked")
    public static boolean handleJobQueueEnqueue(Object queueObj, Runnable r) {
        if (queueObj == null || queueObj != sTgJobQueue || r == null) {
            return false;
        }
        ensureQueueReflect(queueObj, r);
        if (sJobQueueRunningField == null || sJobQueueMaxRunningField == null || sJobQueueListField == null) {
            return false;
        }
        List<Runnable> dropped = null;
        try {
            synchronized (queueObj) {
                int running = sJobQueueRunningField.getInt(queueObj);
                int maxRunning = sJobQueueMaxRunningField.getInt(queueObj);
                if (running < maxRunning) {
                    return false;
                }

                LinkedList<Runnable> list = (LinkedList<Runnable>) sJobQueueListField.get(queueObj);
                if (list == null) {
                    return false;
                }

                int prio = getJobPriority(r);
                if (prio >= 2) {
                    list.addFirst(r);
                } else if (prio == 1) {
                    int insertIdx = 0;
                    for (Runnable item : list) {
                        if (getJobPriority(item) >= 1) {
                            insertIdx++;
                        } else {
                            break;
                        }
                    }
                    list.add(insertIdx, r);
                } else {
                    list.addLast(r);
                    while (list.size() > MAX_PENDING_INACTIVE_JOBS) {
                        int dropIdx = -1;
                        for (int i = list.size() - 1; i >= 0; i--) {
                            if (getJobPriority(list.get(i)) == 0) {
                                dropIdx = i;
                                break;
                            }
                        }
                        if (dropIdx < 0) break;
                        Runnable removed = list.remove(dropIdx);
                        if (removed != null) {
                            if (dropped == null) dropped = new ArrayList<>();
                            dropped.add(removed);
                        }
                    }
                }
            }
            if (dropped != null) {
                for (Runnable dr : dropped) {
                    cancelRunnableAndState(dr);
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static void promoteActivePanelInQueue(String activePanelId) {
        Object queueObj = sTgJobQueue;
        if (queueObj == null || activePanelId == null) return;
        if (sJobQueueListField == null) return;

        List<Runnable> dropped = null;
        try {
            synchronized (queueObj) {
                LinkedList<Runnable> list = (LinkedList<Runnable>) sJobQueueListField.get(queueObj);
                if (list == null || list.isEmpty()) return;

                List<Runnable> cached = new ArrayList<>();
                List<Runnable> active = new ArrayList<>();
                List<Runnable> others = new ArrayList<>();

                for (Runnable item : list) {
                    int prio = getJobPriorityForPanel(item, activePanelId);
                    if (prio >= 2) {
                        cached.add(item);
                    } else if (prio == 1) {
                        active.add(item);
                    } else {
                        others.add(item);
                    }
                }

                while (cached.size() + active.size() + others.size() > MAX_PENDING_INACTIVE_JOBS
                        && !others.isEmpty()) {
                    Runnable removed = others.remove(others.size() - 1);
                    if (dropped == null) dropped = new ArrayList<>();
                    dropped.add(removed);
                }

                list.clear();
                list.addAll(cached);
                list.addAll(active);
                list.addAll(others);
            }
            if (dropped != null) {
                for (Runnable dr : dropped) {
                    cancelRunnableAndState(dr);
                }
            }
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("unchecked")
    private static void clearPendingJobs(int keepMax) {
        Object queueObj = sTgJobQueue;
        if (queueObj == null || sJobQueueListField == null) return;
        List<Runnable> dropped = null;
        try {
            synchronized (queueObj) {
                LinkedList<Runnable> list = (LinkedList<Runnable>) sJobQueueListField.get(queueObj);
                if (list == null || list.size() <= keepMax) return;
                dropped = new ArrayList<>(list.size() - keepMax);
                while (list.size() > keepMax) {
                    Runnable removed = list.removeLast();
                    if (removed != null) dropped.add(removed);
                }
            }
            if (dropped != null) {
                for (Runnable dr : dropped) {
                    cancelRunnableAndState(dr);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static int getJobPriority(Runnable r) {
        return getJobPriorityForPanel(r, sActivePanelId);
    }

    private static int getJobPriorityForPanel(Runnable r, String activePanelId) {
        if (r == null) return 0;
        ensureQueueReflect(sTgJobQueue, r);
        if (sDownloadRunnableUrlField == null) return 1;
        try {
            Object urlObj = sDownloadRunnableUrlField.get(r);
            if (!(urlObj instanceof URL)) return 0;
            String path = ((URL) urlObj).getFile();
            if (path == null || path.isEmpty()) return 0;
            File f = new File(path);
            if (f.exists() && f.length() > 0) {
                return 2;
            }
            if (activePanelId == null) {
                return 1;
            }
            String panelId = sCacheToPanelMap.get(path);
            return activePanelId.equals(panelId) ? 1 : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void cancelRunnableAndState(Runnable r) {
        if (r == null) return;
        try {
            if (sDownloadRunnableCancelMethod != null) {
                sDownloadRunnableCancelMethod.invoke(r);
            }
            if (sDownloadRunnableStateField != null && sUrlStateOnCancelledMethod != null) {
                final Object state = sDownloadRunnableStateField.get(r);
                if (state != null) {
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        sUrlStateOnCancelledMethod.invoke(state);
                    } else {
                        sUiHandler.post(() -> {
                            try {
                                sUrlStateOnCancelledMethod.invoke(state);
                            } catch (Throwable ignored) {}
                        });
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void ensureQueueReflect(Object queueObj, Runnable runnableObj) {
        if (sQueueReflectTried) return;
        synchronized (TgStickerModule.class) {
            if (sQueueReflectTried) return;
            try {
                if (queueObj != null) {
                    Class<?> qCls = queueObj.getClass();
                    Field fRun = qCls.getDeclaredField("running");
                    fRun.setAccessible(true);
                    sJobQueueRunningField = fRun;

                    Field fMax = qCls.getDeclaredField("maxRunning");
                    fMax.setAccessible(true);
                    sJobQueueMaxRunningField = fMax;

                    Field fList = qCls.getDeclaredField("queue");
                    fList.setAccessible(true);
                    sJobQueueListField = fList;
                }
                if (runnableObj != null) {
                    Class<?> rCls = runnableObj.getClass();
                    Field fUrl = rCls.getDeclaredField("mUrl");
                    fUrl.setAccessible(true);
                    sDownloadRunnableUrlField = fUrl;

                    Method mCancel = rCls.getDeclaredMethod("cancel");
                    mCancel.setAccessible(true);
                    sDownloadRunnableCancelMethod = mCancel;

                    Field fState = rCls.getDeclaredField("this$0");
                    fState.setAccessible(true);
                    sDownloadRunnableStateField = fState;

                    Object stateObj = fState.get(runnableObj);
                    Class<?> sCls = (stateObj != null) ? stateObj.getClass() : Class.forName("com.tencent.image.URLState");
                    Method mCancelled = sCls.getDeclaredMethod("onLoadCancelled");
                    mCancelled.setAccessible(true);
                    sUrlStateOnCancelledMethod = mCancelled;
                }
            } catch (Throwable t) {
                PLog.w(TAG, "初始化队列反射失败: " + t.getMessage());
            }
            if (queueObj != null && runnableObj != null) {
                sQueueReflectTried = true;
            }
        }
    }

    private static boolean ensureDrawableReflect(Drawable drawable) {
        if (drawable == null) return false;
        try {
            if (sUrlDrawableClass == null) {
                sUrlDrawableClass = Class.forName("com.tencent.image.URLDrawable");
            }
            if (!sUrlDrawableClass.isInstance(drawable)) {
                return false;
            }
            if (sDrawableReflectTried) {
                return sUrlDrawableSetIgnorePause != null;
            }
            synchronized (TgStickerModule.class) {
                if (sDrawableReflectTried) {
                    return sUrlDrawableSetIgnorePause != null;
                }
                sUrlDrawableSetIgnorePause = sUrlDrawableClass.getMethod("setIgnorePause", boolean.class);
                sUrlDrawableGetStatus = sUrlDrawableClass.getMethod("getStatus");
                sUrlDrawableRestartDownload = sUrlDrawableClass.getMethod("restartDownload");
                sDrawableReflectTried = true;
                return true;
            }
        } catch (Throwable ignored) {
            sDrawableReflectTried = true;
            return false;
        }
    }

    public static boolean isTgEmoticonPackage(Object pkgObj) {
        if (pkgObj instanceof EmoticonPackage) {
            EmoticonPackage pkg = (EmoticonPackage) pkgObj;
            return pkg.epId != null && pkg.epId.startsWith(EPID_PREFIX);
        }
        return false;
    }

    public static URL getTabUrl(String epId) {
        if (!ConfigManager.isModuleEnabled("tg_stickers", false)) {
            return null;
        }
        if (epId != null && epId.startsWith(EPID_PREFIX)) {
            String panelId = epId.substring(EPID_PREFIX.length());
            StickerPanel panel = sPanelMap.get(panelId);
            if (panel != null) {
                String cover = panel.resolveCoverFilePathNonBlocking();
                if (cover != null && !cover.isEmpty()) {
                    try {
                        if (cover.indexOf('#') >= 0 || cover.indexOf('?') >= 0) {
                            return new File(cover).toURI().toURL();
                        }
                        return new URL("file://" + cover);
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    public static boolean isTgFavoriteEmoticon(Object favInfoObj) {
        if (favInfoObj instanceof FavoriteEmoticonInfo) {
            FavoriteEmoticonInfo fav = (FavoriteEmoticonInfo) favInfoObj;
            return fav.actionData != null && fav.actionData.startsWith(ACTION_PREFIX);
        }
        return false;
    }

    public static boolean shouldSkipLibraOption(Object favInfoObj) {
        if (!ConfigManager.isModuleEnabled("tg_stickers", false)) {
            return false;
        }
        if (!(favInfoObj instanceof FavoriteEmoticonInfo)) {
            return false;
        }
        FavoriteEmoticonInfo fav = (FavoriteEmoticonInfo) favInfoObj;
        if (fav.actionData == null || !fav.actionData.startsWith(ACTION_PREFIX)) {
            return false;
        }
        String origPath = extractOrigPathFromActionData(fav.actionData);
        if (origPath != null && isWebmPath(origPath)) {
            String targetPath = fav.path;
            if (targetPath == null || targetPath.isEmpty()) {
                return true;
            }
            File f = new File(targetPath);
            return !f.exists() || f.length() <= 0;
        }
        return false;
    }

    public static File resolveStickerFile(Object downloadParamsObj) {
        if (downloadParamsObj == null || !ConfigManager.isModuleEnabled("tg_stickers", false)) {
            return null;
        }
        try {
            ensureReflectFields(downloadParamsObj);
            if (sDownloadParamsUrlField == null) return null;

            Object urlObj = sDownloadParamsUrlField.get(downloadParamsObj);
            if (!(urlObj instanceof URL)) return null;

            URL url = (URL) urlObj;
            String host = url.getHost();
            if (!"FAVORITE_PANEL_THUMB_NEW".equals(host)
                    && !"FAVORITE_PANEL_THUMB".equals(host)
                    && !"FAVOROTE_PANEL_DYNAMIC".equals(host)) {
                return null;
            }

            String targetPath = url.getFile();
            if (targetPath == null || targetPath.isEmpty()) return null;

            String webmPath = sCacheToWebmMap.get(targetPath);
            if (webmPath == null && sDownloadParamsExtraField != null) {
                Object extra = sDownloadParamsExtraField.get(downloadParamsObj);
                if (extra instanceof FavoriteEmoticonInfo) {
                    FavoriteEmoticonInfo fav = (FavoriteEmoticonInfo) extra;
                    if (fav.actionData != null && fav.actionData.startsWith(ACTION_PREFIX)) {
                        String orig = extractOrigPathFromActionData(fav.actionData);
                        if (orig != null && isWebmPath(orig)) {
                            webmPath = orig;
                            if (fav.path != null && !fav.path.isEmpty()) {
                                targetPath = fav.path;
                            }
                        }
                    }
                }
            }

            if (webmPath == null) {
                return null;
            }

            File outGif = new File(targetPath);
            if (outGif.exists() && outGif.length() > 0) {
                return outGif;
            }
            File srcWebm = new File(webmPath);
            if (!srcWebm.isFile() || srcWebm.length() <= 0) {
                return null;
            }
            if (ensureWebmConverted(srcWebm, outGif)) {
                return outGif;
            }
        } catch (Throwable t) {
            PLog.w(TAG, "resolveStickerFile 异常: " + t.getMessage());
        }
        return null;
    }

    private static void ensureReflectFields(Object downloadParamsObj) {
        if (sReflectInitTried) return;
        synchronized (TgStickerModule.class) {
            if (sReflectInitTried) return;
            try {
                Class<?> cls = downloadParamsObj.getClass();
                Field fUrl = cls.getField("url");
                fUrl.setAccessible(true);
                sDownloadParamsUrlField = fUrl;
            } catch (Throwable ignored) {}
            try {
                Class<?> cls = downloadParamsObj.getClass();
                Field fExtra = cls.getField("mExtraInfo");
                fExtra.setAccessible(true);
                sDownloadParamsExtraField = fExtra;
            } catch (Throwable ignored) {}
            sReflectInitTried = true;
        }
    }

    private static boolean ensureWebmConverted(File webmFile, File outGifFile) {
        if (outGifFile.exists() && outGifFile.length() > 0) {
            return true;
        }
        String key = outGifFile.getAbsolutePath();
        Object lock = sConvertLocks.get(key);
        if (lock == null) {
            Object newLock = new Object();
            Object prev = sConvertLocks.putIfAbsent(key, newLock);
            lock = (prev != null) ? prev : newLock;
        }
        synchronized (lock) {
            if (outGifFile.exists() && outGifFile.length() > 0) {
                return true;
            }
            try {
                sCodecSemaphore.acquire();
                try {
                    return TgStickerWebmConverter.convertToGif(webmFile, outGifFile);
                } finally {
                    sCodecSemaphore.release();
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private static boolean ensureCoverPngExtracted(File webmFile, File outPngFile) {
        if (outPngFile.exists() && outPngFile.length() > 0) {
            return true;
        }
        String key = outPngFile.getAbsolutePath();
        Object lock = sConvertLocks.get(key);
        if (lock == null) {
            Object newLock = new Object();
            Object prev = sConvertLocks.putIfAbsent(key, newLock);
            lock = (prev != null) ? prev : newLock;
        }
        synchronized (lock) {
            if (outPngFile.exists() && outPngFile.length() > 0) {
                return true;
            }
            try {
                sCodecSemaphore.acquire();
                try {
                    return TgStickerWebmConverter.extractFirstFramePng(webmFile, outPngFile);
                } finally {
                    sCodecSemaphore.release();
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private static String extractPanelIdFromActionData(String actionData) {
        if (actionData == null || !actionData.startsWith(ACTION_PREFIX)) return null;
        int secondColon = actionData.indexOf(':', ACTION_PREFIX.length());
        if (secondColon == -1) return null;
        return actionData.substring(ACTION_PREFIX.length(), secondColon);
    }

    private static String extractOrigPathFromActionData(String actionData) {
        if (actionData == null || !actionData.startsWith(ACTION_PREFIX)) return null;
        int secondColon = actionData.indexOf(':', ACTION_PREFIX.length());
        if (secondColon == -1 || secondColon + 1 >= actionData.length()) return null;
        return actionData.substring(secondColon + 1);
    }

    private static boolean isWebmPath(String path) {
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".webm");
    }

    private static long computeDirSignature(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return 0L;
        File[] files = dir.listFiles();
        if (files == null) return 0L;
        long sum = 0L;
        long xor = 0L;
        int count = 0;
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName();
            if (name.startsWith(".") || name.endsWith(".nomedia") || name.endsWith(".txt.jpg")) continue;
            int dotIdx = name.lastIndexOf('.');
            if (dotIdx == -1) continue;
            String ext = name.substring(dotIdx).toLowerCase(Locale.ROOT);
            if (!ALLOWED_EXTS.contains(ext)) continue;
            long itemSig = (name.hashCode() * 1315423911L)
                    ^ (f.length() * 2654435761L)
                    ^ (f.lastModified() * 97531L);
            sum += itemSig;
            xor ^= itemSig;
            count++;
        }
        return (sum << 32) ^ xor ^ count;
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        file.delete();
    }

    private static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(input.hashCode());
        }
    }

    public static int compareNatural(String s1, String s2) {
        if (s1 == null || s2 == null) return 0;
        int i = 0, j = 0;
        int len1 = s1.length(), len2 = s2.length();
        while (i < len1 && j < len2) {
            char c1 = s1.charAt(i);
            char c2 = s2.charAt(j);
            if (Character.isDigit(c1) && Character.isDigit(c2)) {
                long n1 = 0;
                while (i < len1 && Character.isDigit(s1.charAt(i))) {
                    n1 = n1 * 10 + (s1.charAt(i) - '0');
                    i++;
                }
                long n2 = 0;
                while (j < len2 && Character.isDigit(s2.charAt(j))) {
                    n2 = n2 * 10 + (s2.charAt(j) - '0');
                    j++;
                }
                if (n1 != n2) return Long.compare(n1, n2);
            } else {
                char l1 = Character.toLowerCase(c1);
                char l2 = Character.toLowerCase(c2);
                if (l1 != l2) return l1 - l2;
                i++;
                j++;
            }
        }
        return len1 - len2;
    }

    public static class StickerPanel {
        private final File dir;
        private final String panelId;
        private final String epId;
        private final EmoticonPackage pkg;
        private volatile String coverPath = null;
        private volatile File coverWebmSource = null;
        private volatile File coverWebmGifTarget = null;
        private volatile File coverWebmPngTarget = null;
        private volatile long lastModified = 0L;
        private volatile long dirSignature = 0L;
        private volatile List<FavoriteEmoticonInfo> emoticons = Collections.emptyList();

        public StickerPanel(File dir, String panelId) {
            this.dir = dir;
            this.panelId = panelId;
            this.epId = EPID_PREFIX + panelId;

            this.pkg = new EmoticonPackage();
            this.pkg.epId = this.epId;
            this.pkg.name = panelId;
            this.pkg.type = 3;
            this.pkg.status = 2;
            this.pkg.valid = true;
            this.pkg.aio = true;
            this.pkg.latestVersion = 1488377358;

            refreshFiles();
        }

        public boolean isExpired() {
            return dir.exists() && dir.lastModified() != this.lastModified;
        }

        public synchronized void refreshIfSignatureChanged() {
            if (!dir.exists()) return;
            if (dir.lastModified() != this.lastModified || computeDirSignature(dir) != this.dirSignature) {
                refreshFiles();
            }
        }

        public String getEpId() { return epId; }
        public String getCoverPath() { return resolveCoverFilePathNonBlocking(); }
        public EmoticonPackage getEmoticonPackage() { return pkg; }
        public List<FavoriteEmoticonInfo> getEmoticons() { return emoticons; }

        public void prewarmCoverSync() {
            final File src = coverWebmSource;
            final File png = coverWebmPngTarget;
            if (src == null || png == null) return;
            if (coverWebmGifTarget != null && coverWebmGifTarget.exists() && coverWebmGifTarget.length() > 0) return;
            if (!png.exists() || png.length() <= 0) {
                ensureCoverPngExtracted(src, png);
            }
        }

        public String resolveCoverFilePathNonBlocking() {
            final File gif = coverWebmGifTarget;
            if (gif != null && gif.exists() && gif.length() > 0) {
                return gif.getAbsolutePath();
            }
            final File src = coverWebmSource;
            final File png = coverWebmPngTarget;
            if (src != null && png != null) {
                if (png.exists() && png.length() > 0) {
                    return png.getAbsolutePath();
                }
                final String key = png.getAbsolutePath();
                if (sPendingCoverPaths.add(key)) {
                    sCoverPool.execute(() -> {
                        try {
                            ensureCoverPngExtracted(src, png);
                        } finally {
                            sPendingCoverPaths.remove(key);
                        }
                    });
                }
                return null;
            }
            return coverPath;
        }

        private synchronized void refreshFiles() {
            if (!dir.exists() || !dir.isDirectory()) return;
            this.lastModified = dir.lastModified();
            this.dirSignature = computeDirSignature(dir);

            File[] files = dir.listFiles();
            List<FavoriteEmoticonInfo> list = new ArrayList<>();
            String newCoverPath = null;
            File newCoverWebmSrc = null;
            File newCoverWebmGif = null;
            File newCoverWebmPng = null;

            String panelHash = md5Hex(panelId);
            File panelCacheDir = new File(getCacheBaseDir(), panelHash);
            Set<String> activeCacheFileNames = new HashSet<>();

            if (files != null) {
                Arrays.sort(files, (a, b) -> compareNatural(a.getName(), b.getName()));

                File firstNonCoverWebmSrc = null;
                File firstNonCoverWebmGif = null;

                for (File f : files) {
                    if (!f.isFile()) continue;
                    String name = f.getName();
                    if (name.startsWith(".") || name.endsWith(".nomedia") || name.endsWith(".txt.jpg")) continue;

                    int dotIdx = name.lastIndexOf(".");
                    if (dotIdx == -1) continue;
                    String ext = name.substring(dotIdx).toLowerCase(Locale.ROOT);
                    if (!ALLOWED_EXTS.contains(ext)) continue;

                    boolean isWebm = ".webm".equals(ext);
                    if (name.startsWith("__cover__.")) {
                        if (isWebm) {
                            String covKey = md5Hex("cover|" + name + "|" + f.length() + "|" + f.lastModified());
                            File covPng = new File(panelCacheDir, "cov_" + covKey + ".png");
                            activeCacheFileNames.add(covPng.getName());
                            newCoverWebmSrc = f;
                            newCoverWebmPng = covPng;
                            newCoverWebmGif = null;
                        } else {
                            newCoverPath = f.getAbsolutePath();
                            newCoverWebmSrc = null;
                        }
                        continue;
                    }

                    FavoriteEmoticonInfo emo = new FavoriteEmoticonInfo();
                    emo.actionData = ACTION_PREFIX + panelId + ":" + f.getAbsolutePath();

                    if (isWebm) {
                        String itemKey = md5Hex(name + "|" + f.length() + "|" + f.lastModified());
                        File cacheGif = new File(panelCacheDir, itemKey + ".gif");
                        activeCacheFileNames.add(cacheGif.getName());
                        sCacheToWebmMap.put(cacheGif.getAbsolutePath(), f.getAbsolutePath());
                        sCacheToPanelMap.put(cacheGif.getAbsolutePath(), panelId);

                        emo.path = cacheGif.getAbsolutePath();
                        if (firstNonCoverWebmSrc == null) {
                            firstNonCoverWebmSrc = f;
                            firstNonCoverWebmGif = cacheGif;
                        }
                    } else {
                        emo.path = f.getAbsolutePath();
                    }

                    list.add(emo);
                }

                if (newCoverPath == null && newCoverWebmSrc == null && !list.isEmpty()) {
                    FavoriteEmoticonInfo first = list.get(0);
                    String firstOrig = extractOrigPathFromActionData(first.actionData);
                    if (isWebmPath(firstOrig) && firstNonCoverWebmSrc != null) {
                        String covKey = md5Hex("cov|" + firstNonCoverWebmSrc.getName() + "|"
                                + firstNonCoverWebmSrc.length() + "|" + firstNonCoverWebmSrc.lastModified());
                        File covPng = new File(panelCacheDir, "cov_" + covKey + ".png");
                        activeCacheFileNames.add(covPng.getName());
                        newCoverWebmSrc = firstNonCoverWebmSrc;
                        newCoverWebmGif = firstNonCoverWebmGif;
                        newCoverWebmPng = covPng;
                    } else {
                        newCoverPath = first.path;
                    }
                }
            }

            // 清理已被删除或替换图片的旧缓存文件
            if (panelCacheDir.exists() && panelCacheDir.isDirectory()) {
                File[] cached = panelCacheDir.listFiles();
                if (cached != null) {
                    for (File cf : cached) {
                        if (!activeCacheFileNames.contains(cf.getName())) {
                            sCacheToWebmMap.remove(cf.getAbsolutePath());
                            sCacheToPanelMap.remove(cf.getAbsolutePath());
                            cf.delete();
                        }
                    }
                }
            }

            this.coverPath = newCoverPath;
            this.coverWebmSource = newCoverWebmSrc;
            this.coverWebmGifTarget = newCoverWebmGif;
            this.coverWebmPngTarget = newCoverWebmPng;
            this.emoticons = Collections.unmodifiableList(list);
        }
    }
}