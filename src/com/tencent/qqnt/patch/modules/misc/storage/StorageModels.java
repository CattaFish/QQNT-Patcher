package com.tencent.qqnt.patch.modules.misc.storage;

import android.os.Build;
import android.os.Environment;
import android.text.TextUtils;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class StorageModels {

    static final String TAG = "StorageAnalyzer";

    static final int TAG_USER_PROTECT = 0;
    static final int TAG_CORE = 1;
    static final int TAG_SYS_CACHE = 2;
    static final int TAG_WL_LOCAL = 3;
    static final int TAG_WL_CLOUD = 4;
    static final int TAG_UNPROTECTED = 5;
    static final int TAG_PUBLIC = 6;

    static final String[] TAG_NAMES = new String[]{
            "USER_PROTECT", "CORE", "SYS_CACHE", "WL_LOCAL", "WL_CLOUD", "UNPROTECTED", "PUBLIC"
    };
    static final String[] TAG_DISPLAY_NAMES = new String[]{
            "用户保护", "核心禁删", "系统缓存", "工具白名单", "云端白名单", "未保护", "公共目录"
    };
    static final String[] AGE_LABELS = new String[]{
            "<=7天", "7-30天", "30-90天", "90-180天", ">180天"
    };

    static final long DAY_MS = 24L * 60L * 60L * 1000L;

    static final String[] USER_PROTECT_REL_INT = new String[]{
            "/files/zcraft",
            "/files/kme",
            "/files/k"
    };

    static final String[] CORE_REL_INT = new String[]{
            "/databases",
            "/shared_prefs",
            "/files/mmkv",
            "/files/qqso",
            "/app_lib",
            "/app_libs",
            "/.vfs"
    };

    static final String[] SYS_CACHE_REL_INT = new String[]{
            "/cache",
            "/code_cache"
    };

    static final String[] SYS_CACHE_REL_EXT = new String[]{
            "/cache"
    };

    private StorageModels() {}

    interface ProgressCallback {
        void onProgress(String phase, long filesScanned, long bytesScanned, String currentPath);
    }

    static final class ScanOptions {
        boolean includePublicTencent = true;
        boolean detectDuplicates = true;
        long minDupBytes = 4096L;
        boolean anonymizeExport = true;

        ScanOptions copy() {
            ScanOptions c = new ScanOptions();
            c.includePublicTencent = includePublicTencent;
            c.detectDuplicates = detectDuplicates;
            c.minDupBytes = minDupBytes;
            c.anonymizeExport = anonymizeExport;
            return c;
        }
    }

    static final class DirNode {
        final String name;
        final String path;
        final String normPath;
        final String rootLabel;
        final int depth;
        final DirNode parent;
        Map<String, DirNode> children;

        long totalBytes;
        long allocBytes;
        long selfBytes;
        long fileCount;
        long directFileCount;
        long dirCount;
        final long[] ageBytes = new long[5];
        final long[] ageFiles = new long[5];
        boolean foldedChildren;

        int tagType = TAG_UNPROTECTED;
        String tagLabel = "UNPROTECTED";

        DirNode(String name, String path, String normPath, String rootLabel, int depth, DirNode parent) {
            this.name = name;
            this.path = path;
            this.normPath = normPath;
            this.rootLabel = rootLabel;
            this.depth = depth;
            this.parent = parent;
        }

        DirNode getOrCreateChild(String childName, String childPath, String childNorm) {
            if (children == null) children = new HashMap<>();
            DirNode existing = children.get(childName);
            if (existing != null) return existing;
            DirNode node = new DirNode(childName, childPath, childNorm, rootLabel, depth + 1, this);
            children.put(childName, node);
            return node;
        }
    }

    static final class FileEntry {
        final String path;
        final String normPath;
        final long size;
        final long allocBytes;
        final long mtimeMs;
        final String rootLabel;
        final String tagLabel;

        FileEntry(String path, String normPath, long size, long allocBytes,
                  long mtimeMs, String rootLabel, String tagLabel) {
            this.path = path;
            this.normPath = normPath;
            this.size = size;
            this.allocBytes = allocBytes;
            this.mtimeMs = mtimeMs;
            this.rootLabel = rootLabel;
            this.tagLabel = tagLabel;
        }
    }

    static final class DupGroup {
        final String hashHex;
        final long fileSize;
        final List<FileEntry> files;
        final String dirPattern;

        DupGroup(String hashHex, long fileSize, List<FileEntry> files, String dirPattern) {
            this.hashHex = hashHex;
            this.fileSize = fileSize;
            this.files = files;
            this.dirPattern = dirPattern;
        }

        long getWastedBytes() {
            return fileSize * Math.max(0, files.size() - 1);
        }
    }

    static final class DupPatternStat {
        final String pattern;
        int groupCount;
        long extraFileCount;
        long wastedBytes;

        DupPatternStat(String pattern) {
            this.pattern = pattern;
        }
    }

    static final class OfficialStats {
        boolean osStatsOk;
        long osAppBytes;
        long osDataBytes;
        long osCacheBytes;
        String osError = "";

        long diskTotalBytes;
        long diskFreeBytes;

        boolean bdInitialized;
        boolean bdParsedByToString;
        long bdDeviceTotal;
        long bdDeviceAvail;
        long bdQqTotal;
        long bdAppSize;
        long bdChatRecord;
        long bdChatFile;
        long bdChatText;
        long bdChatAndFile;
        long bdZootopia;
        long bdMinigame;
        long bdCache;
        long bdOtherData;
        String bdRaw = "";
        String bdNote = "";
    }

    static final class WhitelistEntry {
        final String source;
        final String rawPath;
        final String normPath;
        final int tagType;
        final boolean isPlaceholder;
        final boolean isDeleteWhiteList;
        long matchedSize = -1L;
        String matchedState = "";

        WhitelistEntry(String source, String rawPath, String normPath,
                       int tagType, boolean isPlaceholder, boolean isDeleteWhiteList) {
            this.source = source;
            this.rawPath = rawPath;
            this.normPath = normPath;
            this.tagType = tagType;
            this.isPlaceholder = isPlaceholder;
            this.isDeleteWhiteList = isDeleteWhiteList;
        }
    }

    static final class WhitelistSnapshot {
        boolean cleanUpThoroughSwitch;
        boolean switchReadOk;
        boolean cloudConfigReadOk;
        int localToolClassCount;
        int localToolLoadedCount;
        int cloudRestartInterval = -1;
        final List<WhitelistEntry> entries = new ArrayList<>();
        final List<String> cloudDeleteList = new ArrayList<>();
        final List<String> cloudRecoveryList = new ArrayList<>();
        final List<String> cloudReportChildList = new ArrayList<>();
        final List<String> cloudReportAllFileList = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
    }

    static final class ScanResult {
        long startedAtMs;
        long durationMs;
        boolean cancelled;
        String pkgName = "";
        String deviceInfo = "";
        String qqVersion = "";
        String currentUin = "";
        ScanOptions options;

        String internalPath = "";
        String externalPath = "";
        String publicPath = "";

        final OfficialStats official = new OfficialStats();
        final WhitelistSnapshot whitelist = new WhitelistSnapshot();

        DirNode internalRoot;
        DirNode externalRoot;
        DirNode publicRoot;
        boolean publicReadable;
        String publicNote = "";

        long totalFiles;
        long totalDirs;
        long totalLogicalBytes;
        long totalAllocBytes;
        long symlinkSkipped;
        long hardlinkDeduped;
        long unreadableCount;
        long nodeCapHitCount;

        final long[] tagBytes = new long[TAG_NAMES.length];
        final long[] tagFiles = new long[TAG_NAMES.length];
        final long[] ageBytes = new long[5];
        final long[] ageFiles = new long[5];

        final Map<String, long[]> extStats = new HashMap<>();
        final List<FileEntry> topFiles = new ArrayList<>();
        final List<DirNode> topDirsBySelf = new ArrayList<>();
        final List<DirNode> topDirsByTotal = new ArrayList<>();
        final Map<String, DirNode> nodeByNormPath = new HashMap<>();

        boolean dupScanTruncated;
        long dupCandidatesCount;
        long dupSkippedCoreCount;
        long dupHashErrors;
        long dupGroupCount;
        long dupExtraFiles;
        long dupWastedBytes;
        final List<DupGroup> dupGroups = new ArrayList<>();
        final List<DupPatternStat> dupPatterns = new ArrayList<>();

        final List<String> scanErrors = new ArrayList<>();
    }

    static final class FileStat {
        boolean isDir;
        boolean isFile;
        boolean isSymlink;
        long size;
        long allocBytes;
        long mtimeMs;
        long nlink;
        long dev;
        long ino;
    }

    static String normalizePath(String raw) {
        if (raw == null) return "";
        String p = raw.trim().replace('\\', '/');
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        if (p.startsWith("/data/user/0/")) {
            p = "/data/data/" + p.substring("/data/user/0/".length());
        } else if (p.startsWith("/sdcard/")) {
            p = "/storage/emulated/0/" + p.substring("/sdcard/".length());
        } else if (p.equals("/sdcard")) {
            p = "/storage/emulated/0";
        } else if (p.startsWith("/storage/self/primary/")) {
            p = "/storage/emulated/0/" + p.substring("/storage/self/primary/".length());
        } else if (p.startsWith("/mnt/sdcard/")) {
            p = "/storage/emulated/0/" + p.substring("/mnt/sdcard/".length());
        }
        return p;
    }

    static boolean isPathMatch(String targetNorm, String prefixNorm) {
        if (TextUtils.isEmpty(targetNorm) || TextUtils.isEmpty(prefixNorm)) return false;
        return targetNorm.equals(prefixNorm) || targetNorm.startsWith(prefixNorm + "/");
    }

    static boolean isInsidePrivateRoot(String normPath, String normInt, String normExt) {
        return (!normInt.isEmpty() && normPath.startsWith(normInt + "/"))
                || (!normExt.isEmpty() && normPath.startsWith(normExt + "/"));
    }

    /**
     * 清理绝对禁删红线判定 (仅 <EXT>/Tencent/QQfile_recv/.thumbnails 允许作为明确例外)
     */
    static boolean isHardProtectedPath(String normPath, String normInt, String normExt) {
        if (!isInsidePrivateRoot(normPath, normInt, normExt)) return true;

        if (!normInt.isEmpty()) {
            for (String rel : USER_PROTECT_REL_INT) {
                if (isPathMatch(normPath, normInt + rel)) return true;
            }
            for (String rel : CORE_REL_INT) {
                if (isPathMatch(normPath, normInt + rel)) return true;
            }
        }

        if (!normExt.isEmpty()) {
            if (isPathMatch(normPath, normExt + "/Tencent/QQfile_recv/.thumbnails")) {
                return false;
            }
            if (isPathMatch(normPath, normExt + "/Tencent/QQfile_recv")) {
                return true;
            }
            if (isPathMatch(normPath, normExt + "/Tencent/MobileQQ/chatpic")) {
                return true;
            }
            if (isPathMatch(normPath, normExt + "/Tencent/MobileQQ/shortvideo")) {
                return true;
            }
            String mobileQqPrefix = normExt + "/Tencent/MobileQQ/";
            if (normPath.startsWith(mobileQqPrefix)) {
                String rest = normPath.substring(mobileQqPrefix.length());
                int slash = rest.indexOf('/');
                if (slash > 0) {
                    String uinSeg = rest.substring(0, slash);
                    String sub = rest.substring(slash + 1);
                    if (isDigitsOnly(uinSeg) && (sub.equals("ptt") || sub.startsWith("ptt/"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static String toShortDisplayPath(String path, String intPath, String extPath, String pubPath) {
        if (path == null) return "";
        String norm = normalizePath(path);
        String nExt = normalizePath(extPath);
        String nInt = normalizePath(intPath);
        String nPub = normalizePath(pubPath);
        if (!nExt.isEmpty() && isPathMatch(norm, nExt)) {
            return "<EXT>" + norm.substring(nExt.length());
        }
        if (!nInt.isEmpty() && isPathMatch(norm, nInt)) {
            return "<INT>" + norm.substring(nInt.length());
        }
        if (!nPub.isEmpty() && isPathMatch(norm, nPub)) {
            return "<PUB>" + norm.substring(nPub.length());
        }
        return path;
    }

    static String resolveInternalRoot(android.content.Context ctx) {
        try {
            if (ctx.getApplicationInfo() != null && !TextUtils.isEmpty(ctx.getApplicationInfo().dataDir)) {
                return ctx.getApplicationInfo().dataDir;
            }
        } catch (Throwable ignored) {}
        if (ctx.getFilesDir() != null && ctx.getFilesDir().getParentFile() != null) {
            return ctx.getFilesDir().getParentFile().getAbsolutePath();
        }
        return "/data/data/" + ctx.getPackageName();
    }

    static String resolveExternalRoot(android.content.Context ctx) {
        try {
            java.io.File extFiles = ctx.getExternalFilesDir(null);
            if (extFiles != null && extFiles.getParentFile() != null) {
                return extFiles.getParentFile().getAbsolutePath();
            }
        } catch (Throwable ignored) {}
        try {
            java.io.File extCache = ctx.getExternalCacheDir();
            if (extCache != null && extCache.getParentFile() != null) {
                return extCache.getParentFile().getAbsolutePath();
            }
        } catch (Throwable ignored) {}
        return Environment.getExternalStorageDirectory().getAbsolutePath()
                + "/Android/data/" + ctx.getPackageName();
    }

    static String resolvePublicTencentRoot() {
        return Environment.getExternalStorageDirectory().getAbsolutePath() + "/Tencent";
    }

    static String formatBytes(long bytes) {
        if (bytes == Long.MIN_VALUE) return "-8.00 EB";
        if (bytes < 0L) return "-" + formatBytes(-bytes);
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb);
        double gb = mb / 1024.0;
        return String.format(Locale.US, "%.2f GB", gb);
    }

    static String formatSignedBytes(long bytes) {
        if (bytes > 0L) return "+" + formatBytes(bytes);
        return formatBytes(bytes);
    }

    static String formatPercent(long part, long total) {
        if (total <= 0L) return "0.0%";
        return String.format(Locale.US, "%.1f%%", part * 100.0 / total);
    }

    static String formatDate(long mtimeMs) {
        if (mtimeMs <= 0L) return "未知";
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(mtimeMs));
        } catch (Throwable t) {
            return "未知";
        }
    }

    static String safeString(String s) {
        return s == null ? "" : s;
    }

    static boolean isDigitsOnly(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    static String readPackageVersion(android.content.Context ctx, String pkgName) {
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkgName, 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return safeString(pi.versionName) + " (" + code + ")";
        } catch (Throwable t) {
            return "未知";
        }
    }
}