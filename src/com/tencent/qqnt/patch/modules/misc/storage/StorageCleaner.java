package com.tencent.qqnt.patch.modules.misc.storage;

import android.content.Context;

import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.FileStat;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ProgressCallback;
import com.tencent.qqnt.patch.util.PLog;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

final class StorageCleaner {

    private static final String TAG = StorageModels.TAG;
    private static final long TWO_HOURS_MS = 2L * 3600L * 1000L;

    private static final Set<String> VAS_NAMED_SUBDIRS = new HashSet<>(Arrays.asList(
            "font_info", "pendant", "namePlate_dir", "namePlatePendant_dir", "bubble_dir"
    ));

    private StorageCleaner() {}

    static final class CleanTarget {
        final String id;
        final String title;
        final String desc;
        final int tier; // 1 = 低风险垃圾, 2 = 装扮与图片缓存
        final boolean defaultChecked;
        final String displayPath;
        final int kind;

        static final int KIND_DIR = 0;
        static final int KIND_MSFLOGS = 1;
        static final int KIND_WEBVIEW_METRICS = 2;
        static final int KIND_VAS_OTHER = 3;
        static final int KIND_MINI_GAMECACHE = 4;

        final List<String> paths;
        long matchedBytes;
        long matchedFiles;
        boolean selected;

        CleanTarget(String id, String title, String desc, int tier, boolean defaultChecked,
                    int kind, String displayPath, String... paths) {
            this.id = id;
            this.title = title;
            this.desc = desc;
            this.tier = tier;
            this.defaultChecked = defaultChecked;
            this.selected = defaultChecked;
            this.kind = kind;
            this.displayPath = displayPath;
            this.paths = new ArrayList<>(Arrays.asList(paths));
        }
    }

    static final class CleanSummary {
        boolean cancelled;
        long deletedFiles;
        long deletedDirs;
        long freedBytes;
        long failedCount;
        long skippedProtected;
        long skippedSymlinks;
        final List<String> details = new ArrayList<>();
    }

    static List<CleanTarget> buildTargets(Context ctx) {
        String intRoot = StorageModels.resolveInternalRoot(ctx);
        String extRoot = StorageModels.resolveExternalRoot(ctx);
        List<CleanTarget> list = new ArrayList<>();

        // 第一档: 低风险垃圾与日志 (默认勾选)
        list.add(new CleanTarget(
                "msflogs", "QQ 运行日志",
                "跳过近两小时日志和配置标记文件",
                1, true, CleanTarget.KIND_MSFLOGS,
                "<EXT>/files/tencent/msflogs",
                extRoot + "/files/tencent/msflogs"
        ));
        list.add(new CleanTarget(
                "sys_cache", "系统缓存",
                "内部 cache、code_cache 和外部 cache",
                1, true, CleanTarget.KIND_DIR,
                "<INT>/cache + code_cache + <EXT>/cache",
                intRoot + "/cache", intRoot + "/code_cache", extRoot + "/cache"
        ));
        list.add(new CleanTarget(
                "emoji_thumb_temp", "表情包残留压缩包",
                "解压后剩下的 zip，不影响已用表情",
                1, true, CleanTarget.KIND_DIR,
                "<INT>/files/emoji/BaseEmojiSyastems/ThumbTemp",
                intRoot + "/files/emoji/BaseEmojiSyastems/ThumbTemp"
        ));
        list.add(new CleanTarget(
                "recv_thumbnails", "接收文件缩略图",
                "只删 .thumbnails，不动下载的文件",
                1, true, CleanTarget.KIND_DIR,
                "<EXT>/Tencent/QQfile_recv/.thumbnails",
                extRoot + "/Tencent/QQfile_recv/.thumbnails"
        ));
        list.add(new CleanTarget(
                "vas_ad", "广告图片缓存",
                "横幅和弹窗广告图",
                1, true, CleanTarget.KIND_DIR,
                "<EXT>/files/vas_ad",
                extRoot + "/files/vas_ad"
        ));
        list.add(new CleanTarget(
                "tbs_dump", "TBS 崩溃转储",
                "卡顿和崩溃生成的 dump 文件",
                1, true, CleanTarget.KIND_DIR,
                "<EXT>/files/tencent/tbs/com.tencent.mobileqq/.dump|.tempdump",
                extRoot + "/files/tencent/tbs/com.tencent.mobileqq/.dump",
                extRoot + "/files/tencent/tbs/com.tencent.mobileqq/.tempdump"
        ));
        list.add(new CleanTarget(
                "webview_metrics", "WebView 统计冗余",
                "只删 BrowserMetrics-spare.pma",
                1, true, CleanTarget.KIND_WEBVIEW_METRICS,
                "<INT>/app_x5webview* 与 no_backup/.webview_*",
                intRoot
        ));
        list.add(new CleanTarget(
                "ark_cache", "Ark 卡片缓存",
                "卡片图片缓存，用时会自动重拉",
                1, true, CleanTarget.KIND_DIR,
                "<INT>/files/ArkApp/Cache",
                intRoot + "/files/ArkApp/Cache"
        ));
        list.add(new CleanTarget(
                "turbo_display", "TurboDisplay 缓存",
                "页面首屏渲染缓存",
                1, true, CleanTarget.KIND_DIR,
                "<INT>/files/TurboDisplay",
                intRoot + "/files/TurboDisplay"
        ));

        // 第二档: 装扮与非聊天图片缓存 (默认不勾选，删后按需重下)
        String vasBase = intRoot + "/files/files/vas_material_folder";
        list.add(new CleanTarget(
                "vas_font", "聊天字体缓存",
                "装扮字体素材，删后按需重下",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/files/files/vas_material_folder/font_info",
                vasBase + "/font_info"
        ));
        list.add(new CleanTarget(
                "vas_pendant", "头像挂件缓存",
                "挂件动画素材，删后按需重下",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/files/files/vas_material_folder/pendant",
                vasBase + "/pendant"
        ));
        list.add(new CleanTarget(
                "vas_nameplate", "铭牌素材缓存",
                "铭牌与铭牌挂件资源",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/files/files/vas_material_folder/namePlate*_dir",
                vasBase + "/namePlate_dir", vasBase + "/namePlatePendant_dir"
        ));
        list.add(new CleanTarget(
                "vas_bubble", "聊天气泡缓存",
                "碎文件很多的气泡素材",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/files/files/vas_material_folder/bubble_dir",
                vasBase + "/bubble_dir"
        ));
        list.add(new CleanTarget(
                "vas_other", "其他装扮素材",
                "进场特效、名片、图标和表情等",
                2, false, CleanTarget.KIND_VAS_OTHER,
                "<INT>/files/files/vas_material_folder 其他子项",
                vasBase
        ));
        list.add(new CleanTarget(
                "pic_kuikly", "Kuikly 图片缓存",
                "很多重复 .suf 图片",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/files/kuikly/download/pic",
                intRoot + "/files/kuikly/download/pic"
        ));
        list.add(new CleanTarget(
                "pic_tim", "TIM 图片缓存",
                "含缩略图目录",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/files/tim/download/pic",
                intRoot + "/files/tim/download/pic"
        ));
        list.add(new CleanTarget(
                "pic_qqcommon", "QQCommon 图片缓存",
                "通用界面图片缓存",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/files/QQCommon/download/pic",
                intRoot + "/files/QQCommon/download/pic"
        ));
        list.add(new CleanTarget(
                "pic_qzone", "空间图片缓存",
                "qzonepic 下载的图片",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/files/qzonepic 下载的图片",
                intRoot + "/files/qzonepic 下载的图片"
        ));
        list.add(new CleanTarget(
                "pic_album", "相册图片缓存",
                "album 下载的图片",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/files/album 下载的图片",
                intRoot + "/files/album 下载的图片"
        ));
        list.add(new CleanTarget(
                "head_cache", "好友与群头像缓存",
                "删后打开列表会重新拉取",
                2, false, CleanTarget.KIND_DIR,
                "<EXT>/Tencent/MobileQQ/head",
                extRoot + "/Tencent/MobileQQ/head"
        ));
        list.add(new CleanTarget(
                "emotionsm", "小表情缓存",
                "不动个人收藏原图",
                2, false, CleanTarget.KIND_DIR,
                "<EXT>/Tencent/MobileQQ/.emotionsm",
                extRoot + "/Tencent/MobileQQ/.emotionsm"
        ));
        list.add(new CleanTarget(
                "mini_gamecache", "小游戏缓存",
                "只清 gamecaches，不动存档",
                2, false, CleanTarget.KIND_MINI_GAMECACHE,
                "<EXT>/Tencent/mini/**/usr/gamecaches",
                extRoot + "/Tencent/mini"
        ));
        list.add(new CleanTarget(
                "wxmini_df", "小程序运行包",
                "重开小程序可能会重下",
                2, false, CleanTarget.KIND_DIR,
                "<EXT>/Tencent/wxminiapp/df",
                extRoot + "/Tencent/wxminiapp/df"
        ));
        list.add(new CleanTarget(
                "tbs_share", "TBS 内核与办公插件",
                "部分文件时间是 1979，按天数筛也会算进去",
                2, false, CleanTarget.KIND_DIR,
                "<INT>/app_tbs/share + app_tbs_64/core_share",
                intRoot + "/app_tbs/share", intRoot + "/app_tbs_64/core_share"
        ));

        return list;
    }

    static void refreshStats(Context ctx, List<CleanTarget> targets, int minAgeDays,
                             AtomicBoolean cancelled, ProgressCallback callback) {
        String nInt = StorageModels.normalizePath(StorageModels.resolveInternalRoot(ctx));
        String nExt = StorageModels.normalizePath(StorageModels.resolveExternalRoot(ctx));
        long nowMs = System.currentTimeMillis();
        long minAgeMs = minAgeDays > 0 ? minAgeDays * StorageModels.DAY_MS : 0L;

        for (CleanTarget t : targets) {
            if (cancelled != null && cancelled.get()) break;
            if (callback != null) {
                callback.onProgress("统计可清项: " + t.title, 0L, 0L, t.displayPath);
            }
            long[] acc = new long[2]; // [0]=bytes, [1]=files
            List<File> roots = collectTargetRoots(t);
            for (File root : roots) {
                if (cancelled != null && cancelled.get()) break;
                if (root.isFile()) {
                    if (shouldProcessFile(root, t.kind, nInt, nExt, nowMs, minAgeMs)) {
                        FileStat st = StorageScanner.lstatSafe(root, root.getAbsolutePath());
                        if (st != null && st.isFile && !st.isSymlink) {
                            acc[0] += Math.max(0L, st.size);
                            acc[1]++;
                        }
                    }
                } else if (root.isDirectory()) {
                    walkDir(root, t.kind, nInt, nExt, nowMs, minAgeMs, false, acc, null, cancelled);
                }
            }
            t.matchedBytes = acc[0];
            t.matchedFiles = acc[1];
        }
    }

    static CleanSummary executeClean(Context ctx, List<CleanTarget> targets, int minAgeDays,
                                     AtomicBoolean cancelled, ProgressCallback callback) {
        String nInt = StorageModels.normalizePath(StorageModels.resolveInternalRoot(ctx));
        String nExt = StorageModels.normalizePath(StorageModels.resolveExternalRoot(ctx));
        long nowMs = System.currentTimeMillis();
        long minAgeMs = minAgeDays > 0 ? minAgeDays * StorageModels.DAY_MS : 0L;

        CleanSummary sum = new CleanSummary();
        for (CleanTarget t : targets) {
            if (!t.selected) continue;
            if (cancelled != null && cancelled.get()) {
                sum.cancelled = true;
                break;
            }
            if (callback != null) {
                callback.onProgress("正在清理: " + t.title, sum.deletedFiles, sum.freedBytes, t.displayPath);
            }

            long beforeFiles = sum.deletedFiles;
            long beforeBytes = sum.freedBytes;
            List<File> roots = collectTargetRoots(t);
            for (File root : roots) {
                if (cancelled != null && cancelled.get()) {
                    sum.cancelled = true;
                    break;
                }
                if (root.isFile()) {
                    deleteOneFile(root, t.kind, nInt, nExt, nowMs, minAgeMs, sum);
                } else if (root.isDirectory()) {
                    walkDir(root, t.kind, nInt, nExt, nowMs, minAgeMs, true, null, sum, cancelled);
                    if (t.kind != CleanTarget.KIND_MSFLOGS) {
                        pruneEmptySubdirs(root, nInt, nExt, sum, cancelled);
                    }
                }
            }

            long df = sum.deletedFiles - beforeFiles;
            long db = sum.freedBytes - beforeBytes;
            String line = t.title + ": 释放 " + StorageModels.formatBytes(db) + " (" + df + " 文件)";
            sum.details.add(line);
            PLog.i(TAG, line);
        }
        return sum;
    }

    private static List<File> collectTargetRoots(CleanTarget t) {
        List<File> out = new ArrayList<>();
        if (t.kind == CleanTarget.KIND_WEBVIEW_METRICS) {
            File intDir = new File(t.paths.get(0));
            String[] top = StorageScanner.safeList(intDir);
            if (top != null) {
                for (String name : top) {
                    if (name.startsWith("app_x5webview")) {
                        File f = new File(new File(intDir, name), "BrowserMetrics-spare.pma");
                        if (f.exists()) out.add(f);
                    }
                }
            }
            File noBackup = new File(intDir, "no_backup");
            String[] nbList = StorageScanner.safeList(noBackup);
            if (nbList != null) {
                for (String name : nbList) {
                    if (name.startsWith(".webview_")) {
                        File f = new File(new File(noBackup, name), "BrowserMetrics-spare.pma");
                        if (f.exists()) out.add(f);
                    }
                }
            }
            return out;
        }

        if (t.kind == CleanTarget.KIND_VAS_OTHER) {
            File vasDir = new File(t.paths.get(0));
            String[] names = StorageScanner.safeList(vasDir);
            if (names != null) {
                for (String name : names) {
                    if (!VAS_NAMED_SUBDIRS.contains(name)) {
                        out.add(new File(vasDir, name));
                    }
                }
            }
            return out;
        }

        if (t.kind == CleanTarget.KIND_MINI_GAMECACHE) {
            findGameCacheDirs(new File(t.paths.get(0)), out);
            return out;
        }

        for (String p : t.paths) {
            File f = new File(p);
            if (f.exists()) out.add(f);
        }
        return out;
    }

    private static void findGameCacheDirs(File miniRoot, List<File> out) {
        if (!miniRoot.exists() || !miniRoot.isDirectory()) return;
        Deque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[]{miniRoot, Integer.valueOf(0)});
        while (!stack.isEmpty()) {
            Object[] frame = stack.pop();
            File dir = (File) frame[0];
            int depth = ((Integer) frame[1]).intValue();
            if (depth > 6) continue;
            String[] names = StorageScanner.safeList(dir);
            if (names == null) continue;
            for (String n : names) {
                File child = new File(dir, n);
                FileStat st = StorageScanner.lstatSafe(child, child.getAbsolutePath());
                if (st == null || !st.isDir || st.isSymlink) continue;
                String norm = StorageModels.normalizePath(child.getAbsolutePath());
                if (norm.endsWith("/usr/gamecaches")) {
                    out.add(child);
                } else {
                    stack.push(new Object[]{child, Integer.valueOf(depth + 1)});
                }
            }
        }
    }

    private static void walkDir(File rootDir, int kind, String nInt, String nExt,
                                long nowMs, long minAgeMs, boolean doDelete,
                                long[] statsAcc, CleanSummary sum, AtomicBoolean cancelled) {
        Deque<File> stack = new ArrayDeque<>();
        stack.push(rootDir);
        while (!stack.isEmpty()) {
            if (cancelled != null && cancelled.get()) break;
            File cur = stack.pop();
            String[] names = StorageScanner.safeList(cur);
            if (names == null) continue;
            for (String name : names) {
                if (cancelled != null && cancelled.get()) break;
                File child = new File(cur, name);
                String path = child.getAbsolutePath();
                FileStat st = StorageScanner.lstatSafe(child, path);
                if (st == null) continue;
                if (st.isSymlink) {
                    if (sum != null) sum.skippedSymlinks++;
                    continue;
                }
                if (st.isDir) {
                    stack.push(child);
                    continue;
                }
                if (!st.isFile) continue;

                String norm = StorageModels.normalizePath(path);
                if (StorageModels.isHardProtectedPath(norm, nInt, nExt)) {
                    if (sum != null) sum.skippedProtected++;
                    continue;
                }
                if (!passSpecialAndAge(name, kind, st.mtimeMs, nowMs, minAgeMs)) {
                    continue;
                }

                if (doDelete) {
                    deleteOneFile(child, kind, nInt, nExt, nowMs, minAgeMs, sum);
                } else if (statsAcc != null) {
                    statsAcc[0] += Math.max(0L, st.size);
                    statsAcc[1]++;
                }
            }
        }
    }

    private static boolean shouldProcessFile(File f, int kind, String nInt, String nExt,
                                             long nowMs, long minAgeMs) {
        FileStat st = StorageScanner.lstatSafe(f, f.getAbsolutePath());
        if (st == null || !st.isFile || st.isSymlink) return false;
        String norm = StorageModels.normalizePath(f.getAbsolutePath());
        if (StorageModels.isHardProtectedPath(norm, nInt, nExt)) return false;
        return passSpecialAndAge(f.getName(), kind, st.mtimeMs, nowMs, minAgeMs);
    }

    private static boolean passSpecialAndAge(String name, int kind, long mtimeMs,
                                             long nowMs, long minAgeMs) {
        if (kind == CleanTarget.KIND_MSFLOGS) {
            if (name != null && name.contains("android_qlog_use_xlog_enable")) {
                return false;
            }
            if (mtimeMs > 0L && nowMs - mtimeMs < TWO_HOURS_MS) {
                return false;
            }
        }
        if (minAgeMs > 0L) {
            if (mtimeMs <= 0L) return false;
            if (nowMs - mtimeMs < minAgeMs) return false;
        }
        return true;
    }

    private static void deleteOneFile(File f, int kind, String nInt, String nExt,
                                      long nowMs, long minAgeMs, CleanSummary sum) {
        String path = f.getAbsolutePath();
        FileStat st = StorageScanner.lstatSafe(f, path);
        if (st == null) return;
        if (st.isSymlink) {
            sum.skippedSymlinks++;
            return;
        }
        if (!st.isFile) return;

        String norm = StorageModels.normalizePath(path);
        if (StorageModels.isHardProtectedPath(norm, nInt, nExt)) {
            sum.skippedProtected++;
            return;
        }
        if (!passSpecialAndAge(f.getName(), kind, st.mtimeMs, nowMs, minAgeMs)) {
            return;
        }

        try {
            if (f.delete()) {
                sum.deletedFiles++;
                sum.freedBytes += Math.max(0L, st.size);
            } else {
                sum.failedCount++;
            }
        } catch (Throwable t) {
            sum.failedCount++;
        }
    }

    /**
     * 自底向上删除空子目录，但保留 target 根目录本身
     */
    private static void pruneEmptySubdirs(File rootDir, String nInt, String nExt,
                                          CleanSummary sum, AtomicBoolean cancelled) {
        List<File> dirs = new ArrayList<>();
        Deque<File> stack = new ArrayDeque<>();
        stack.push(rootDir);
        while (!stack.isEmpty()) {
            if (cancelled != null && cancelled.get()) return;
            File cur = stack.pop();
            String[] names = StorageScanner.safeList(cur);
            if (names == null) continue;
            for (String name : names) {
                File child = new File(cur, name);
                FileStat st = StorageScanner.lstatSafe(child, child.getAbsolutePath());
                if (st != null && st.isDir && !st.isSymlink) {
                    dirs.add(child);
                    stack.push(child);
                }
            }
        }
        for (int i = dirs.size() - 1; i >= 0; i--) {
            if (cancelled != null && cancelled.get()) return;
            File d = dirs.get(i);
            String norm = StorageModels.normalizePath(d.getAbsolutePath());
            if (StorageModels.isHardProtectedPath(norm, nInt, nExt)) continue;
            String[] left = StorageScanner.safeList(d);
            if (left != null && left.length == 0) {
                try {
                    if (d.delete()) sum.deletedDirs++;
                } catch (Throwable ignored) {}
            }
        }
    }
}