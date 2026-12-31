package com.tencent.qqnt.patch.modules.misc;

import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.UserHandle;
import android.os.storage.StorageManager;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.text.TextUtils;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.StorageHelper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class StorageAnalyzerHelper {

    public static final String TAG = "StorageAnalyzer";

    public static final int TAG_CORE = 0;
    public static final int TAG_SYS_CACHE = 1;
    public static final int TAG_WL_LOCAL = 2;
    public static final int TAG_WL_CLOUD = 3;
    public static final int TAG_UNPROTECTED = 4;
    public static final int TAG_PUBLIC = 5;

    public static final String[] TAG_NAMES = new String[]{
            "CORE", "SYS_CACHE", "WL_LOCAL", "WL_CLOUD", "UNPROTECTED", "PUBLIC"
    };

    public static final String[] TAG_DISPLAY_NAMES = new String[]{
            "核心禁删", "系统缓存", "工具白名单", "云端白名单", "未保护", "公共目录"
    };

    public static final String[] AGE_LABELS = new String[]{
            "<=7天", "7-30天", "30-90天", "90-180天", ">180天"
    };

    private static final int MAX_TREE_DEPTH = 10;
    private static final int MAX_TREE_NODES = 30000;
    private static final int MAX_DUP_CANDIDATES = 250000;
    private static final int MAX_TOP_FILES = 50;
    private static final int MAX_TOP_DIRS = 60;
    private static final int MAX_DUP_GROUPS_KEEP = 200;
    private static final int MAX_REPORT_DUP_GROUPS = 50;
    private static final int MAX_EXT_REPORT = 20;
    private static final int SMALL_FULL_HASH_LIMIT = 16 * 1024;
    private static final int PARTIAL_CHUNK_SIZE = 4 * 1024;
    private static final int HASH_BUF_SIZE = 16 * 1024;

    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    private static final Pattern PATTERN_PATH_UIN =
            Pattern.compile("(/(?:MobileQQ|databases)/)(\\d{5,12})(?=[/._-]|$)");
    private static final Pattern PATTERN_FILE_UIN =
            Pattern.compile("(slowtable_|nt_qq_|uin_)(\\d{5,12})(?=[/._-]|$)");
    private static final Pattern PATTERN_MONTH_DIR =
            Pattern.compile("/(?:20\\d{2}-(?:0[1-9]|1[0-2])|20\\d{2}(?:0[1-9]|1[0-2]))(?=/|$)");
    private static final Pattern PATTERN_DATE_DIR =
            Pattern.compile("/20\\d{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01])(?=/|$)");

    private StorageAnalyzerHelper() {}

    public interface ProgressCallback {
        void onProgress(String phase, long filesScanned, long bytesScanned, String currentPath);
    }

    public static final class ScanOptions {
        public boolean includePublicTencent = true;
        public boolean detectDuplicates = true;
        public long minDupBytes = 4096L;
        public boolean anonymizeExport = true;

        public ScanOptions copy() {
            ScanOptions c = new ScanOptions();
            c.includePublicTencent = this.includePublicTencent;
            c.detectDuplicates = this.detectDuplicates;
            c.minDupBytes = this.minDupBytes;
            c.anonymizeExport = this.anonymizeExport;
            return c;
        }
    }

    public static final class DirNode {
        public final String name;
        public final String path;
        public final String normPath;
        public final String rootLabel;
        public final int depth;
        public final DirNode parent;
        public Map<String, DirNode> children;

        public long totalBytes;
        public long allocBytes;
        public long selfBytes;
        public long fileCount;
        public long directFileCount;
        public long dirCount;
        public final long[] ageBytes = new long[5];
        public final long[] ageFiles = new long[5];
        public boolean foldedChildren;

        public int tagType = TAG_UNPROTECTED;
        public String tagLabel = "UNPROTECTED";
        public String tagDetail = "";

        public DirNode(String name, String path, String normPath, String rootLabel, int depth, DirNode parent) {
            this.name = name;
            this.path = path;
            this.normPath = normPath;
            this.rootLabel = rootLabel;
            this.depth = depth;
            this.parent = parent;
        }

        public DirNode getOrCreateChild(String childName, String childPath, String childNormPath) {
            if (children == null) {
                children = new HashMap<>();
            }
            DirNode existing = children.get(childName);
            if (existing != null) return existing;
            DirNode node = new DirNode(childName, childPath, childNormPath, rootLabel, depth + 1, this);
            children.put(childName, node);
            return node;
        }
    }

    public static final class FileEntry {
        public final String path;
        public final String normPath;
        public final long size;
        public final long allocBytes;
        public final long mtimeMs;
        public final String rootLabel;
        public final String tagLabel;

        public FileEntry(String path, String normPath, long size, long allocBytes,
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

    public static final class DupGroup {
        public final String hashHex;
        public final long fileSize;
        public final List<FileEntry> files;
        public final String dirPattern;

        public DupGroup(String hashHex, long fileSize, List<FileEntry> files, String dirPattern) {
            this.hashHex = hashHex;
            this.fileSize = fileSize;
            this.files = files;
            this.dirPattern = dirPattern;
        }

        public long getWastedBytes() {
            return fileSize * Math.max(0, files.size() - 1);
        }
    }

    public static final class DupPatternStat {
        public final String pattern;
        public int groupCount;
        public long extraFileCount;
        public long wastedBytes;

        public DupPatternStat(String pattern) {
            this.pattern = pattern;
        }
    }

    public static final class OfficialStats {
        public boolean osStatsOk;
        public long osAppBytes;
        public long osDataBytes;
        public long osCacheBytes;
        public String osError = "";

        public long diskTotalBytes;
        public long diskFreeBytes;

        public boolean bdInitialized;
        public long bdDeviceTotal;
        public long bdDeviceAvail;
        public long bdQqTotal;
        public long bdAppSize;
        public long bdChatRecord;
        public long bdChatFile;
        public long bdChatText;
        public long bdChatAndFile;
        public long bdZootopia;
        public long bdMinigame;
        public long bdCache;
        public long bdOtherData;
        public String bdRaw = "";
        public String bdNote = "";
    }

    public static final class WhitelistEntry {
        public final String source;
        public final String rawPath;
        public final String normPath;
        public final int tagType;
        public final boolean isPlaceholder;
        public final boolean isDeleteWhiteList;
        public long matchedSize = -1L;
        public String matchedState = "";

        public WhitelistEntry(String source, String rawPath, String normPath,
                              int tagType, boolean isPlaceholder, boolean isDeleteWhiteList) {
            this.source = source;
            this.rawPath = rawPath;
            this.normPath = normPath;
            this.tagType = tagType;
            this.isPlaceholder = isPlaceholder;
            this.isDeleteWhiteList = isDeleteWhiteList;
        }
    }

    public static final class WhitelistSnapshot {
        public boolean cleanUpThoroughSwitch;
        public boolean switchReadOk;
        public boolean cloudConfigReadOk;
        public int localToolClassCount;
        public int localToolLoadedCount;
        public int cloudRestartInterval = -1;
        public final List<WhitelistEntry> entries = new ArrayList<>();
        public final List<String> cloudDeleteList = new ArrayList<>();
        public final List<String> cloudRecoveryList = new ArrayList<>();
        public final List<String> cloudReportChildList = new ArrayList<>();
        public final List<String> cloudReportAllFileList = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
    }

    public static final class ScanResult {
        public long startedAtMs;
        public long durationMs;
        public boolean cancelled;
        public String pkgName = "";
        public String deviceInfo = "";
        public String qqVersion = "";
        public String currentUin = "";
        public ScanOptions options;

        public String internalPath = "";
        public String externalPath = "";
        public String publicPath = "";

        public OfficialStats official = new OfficialStats();
        public WhitelistSnapshot whitelist = new WhitelistSnapshot();

        public DirNode internalRoot;
        public DirNode externalRoot;
        public DirNode publicRoot;
        public boolean publicReadable;
        public String publicNote = "";

        public long totalFiles;
        public long totalDirs;
        public long totalLogicalBytes;
        public long totalAllocBytes;
        public long symlinkSkipped;
        public long hardlinkDeduped;
        public long unreadableCount;
        public long nodeCapHitCount;

        public final long[] tagBytes = new long[6];
        public final long[] tagFiles = new long[6];
        public final long[] ageBytes = new long[5];
        public final long[] ageFiles = new long[5];

        public final Map<String, long[]> extStats = new HashMap<>();
        public final List<FileEntry> topFiles = new ArrayList<>();
        public final List<DirNode> topDirsBySelf = new ArrayList<>();
        public final List<DirNode> topDirsByTotal = new ArrayList<>();
        public final Map<String, DirNode> nodeByNormPath = new HashMap<>();

        public boolean dupScanTruncated;
        public long dupCandidatesCount;
        public long dupSkippedCoreCount;
        public long dupHashErrors;
        public long dupGroupCount;
        public long dupExtraFiles;
        public long dupWastedBytes;
        public final List<DupGroup> dupGroups = new ArrayList<>();
        public final List<DupPatternStat> dupPatterns = new ArrayList<>();

        public final List<String> scanErrors = new ArrayList<>();
    }

    private static final class FileStat {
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

    private static final class Anonymizer {
        private final boolean enabled;
        private final Pattern currentUinPattern;
        private final Map<String, String> uinMap = new LinkedHashMap<>();

        Anonymizer(boolean enabled, String currentUin) {
            this.enabled = enabled;
            String trimmed = currentUin == null ? "" : currentUin.trim();
            if (enabled && trimmed.length() >= 5 && isDigitsOnly(trimmed)) {
                String token = getOrCreateToken(trimmed);
                this.currentUinPattern = Pattern.compile("(?<!\\d)" + Pattern.quote(trimmed) + "(?!\\d)");
                PLog.d(TAG, "报告脱敏已映射当前账号为 " + token);
            } else {
                this.currentUinPattern = null;
            }
        }

        private String getOrCreateToken(String uin) {
            String existing = uinMap.get(uin);
            if (existing != null) return existing;
            String token = "<UIN_" + (uinMap.size() + 1) + ">";
            uinMap.put(uin, token);
            return token;
        }

        String mask(String text) {
            if (!enabled || text == null || text.isEmpty()) return text == null ? "" : text;
            String out = text;
            if (currentUinPattern != null) {
                String firstToken = uinMap.values().iterator().next();
                out = currentUinPattern.matcher(out).replaceAll(Matcher.quoteReplacement(firstToken));
            }
            out = replaceGroup2(out, PATTERN_PATH_UIN);
            out = replaceGroup2(out, PATTERN_FILE_UIN);
            return out;
        }

        private String replaceGroup2(String input, Pattern pattern) {
            Matcher m = pattern.matcher(input);
            StringBuffer sb = new StringBuffer();
            boolean changed = false;
            while (m.find()) {
                changed = true;
                String prefix = m.group(1);
                String uin = m.group(2);
                String replacement = prefix + getOrCreateToken(uin);
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            if (!changed) return input;
            m.appendTail(sb);
            return sb.toString();
        }
    }

    public static ScanResult runFullAnalysis(
            Context rawContext,
            ScanOptions options,
            AtomicBoolean cancelled,
            ProgressCallback callback
    ) {
        final Context ctx = rawContext != null ? rawContext.getApplicationContext() : AppContext.get();
        final ScanOptions opts = options != null ? options.copy() : new ScanOptions();
        final ScanResult result = new ScanResult();
        result.options = opts;
        result.startedAtMs = System.currentTimeMillis();

        if (ctx == null) {
            result.scanErrors.add("Context 为空，无法开始扫描");
            result.durationMs = 0L;
            return result;
        }

        final String pkgName = ctx.getPackageName();
        result.pkgName = pkgName;
        result.deviceInfo = Build.MANUFACTURER + " " + Build.MODEL
                + " | Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")";
        result.qqVersion = readPackageVersion(ctx, pkgName);
        result.currentUin = safeString(AppContext.getCurrentUin());

        emitProgress(callback, "读取系统空间与官方统计...", 0L, 0L, "");
        readOsAndDiskStats(ctx, result.official);
        readOfficialBdIfInitialized(ctx, result.official);

        if (isCancelled(cancelled)) {
            result.cancelled = true;
            result.durationMs = System.currentTimeMillis() - result.startedAtMs;
            return result;
        }

        // 解析根目录
        String internalPath = resolveInternalRoot(ctx);
        String externalPath = resolveExternalRoot(ctx);
        String publicPath = resolvePublicTencentRoot();
        result.internalPath = internalPath;
        result.externalPath = externalPath;
        result.publicPath = publicPath;

        emitProgress(callback, "读取 QQ 实时白名单与云端配置...", 0L, 0L, "");
        readWhitelistSnapshot(ctx, internalPath, externalPath, result.whitelist);

        if (isCancelled(cancelled)) {
            result.cancelled = true;
            result.durationMs = System.currentTimeMillis() - result.startedAtMs;
            return result;
        }

        // 构建标签查找表 (核心禁删 / 系统缓存 / 本地白名单 / 云端白名单)
        final TagMatcher matcher = new TagMatcher(internalPath, externalPath, publicPath, result.whitelist);

        // 准备遍历辅助容器
        final long nowMs = System.currentTimeMillis();
        final PriorityQueue<FileEntry> topFilesHeap = new PriorityQueue<>(
                MAX_TOP_FILES + 1,
                Comparator.comparingLong(e -> e.size)
        );
        final Set<String> seenHardlinks = new HashSet<>();
        final HashMap<Long, Object> dupSizeMap = opts.detectDuplicates ? new HashMap<>() : null;
        final int[] nodeCounter = new int[]{0};

        // 扫描内部私有目录
        if (!TextUtils.isEmpty(internalPath)) {
            File internalDir = new File(internalPath);
            if (internalDir.exists() && internalDir.isDirectory()) {
                result.internalRoot = scanRoot(
                        internalDir, "<INT>", false, matcher, result, nowMs,
                        topFilesHeap, seenHardlinks, dupSizeMap, nodeCounter, opts, cancelled, callback
                );
            } else {
                result.scanErrors.add("内部目录不可用: " + internalPath);
            }
        }

        // 扫描外部私有目录
        if (!isCancelled(cancelled) && !TextUtils.isEmpty(externalPath)) {
            File extDir = new File(externalPath);
            if (extDir.exists() && extDir.isDirectory()) {
                result.externalRoot = scanRoot(
                        extDir, "<EXT>", false, matcher, result, nowMs,
                        topFilesHeap, seenHardlinks, dupSizeMap, nodeCounter, opts, cancelled, callback
                );
            } else {
                result.scanErrors.add("外部私有目录不存在或不可读: " + externalPath);
            }
        }

        // 可选扫描 /sdcard/Tencent 公共目录
        if (!isCancelled(cancelled) && opts.includePublicTencent && !TextUtils.isEmpty(publicPath)) {
            File pubDir = new File(publicPath);
            if (!pubDir.exists()) {
                result.publicReadable = false;
                result.publicNote = "目录不存在";
            } else if (!pubDir.isDirectory()) {
                result.publicReadable = false;
                result.publicNote = "不是目录";
            } else {
                String[] testList = null;
                try {
                    testList = pubDir.list();
                } catch (Throwable ignored) {}
                if (testList == null) {
                    result.publicReadable = false;
                    result.publicNote = "无读取权限 (Android 分区存储限制或目录不可读)";
                } else {
                    result.publicReadable = true;
                    result.publicNote = "已扫描 (" + testList.length + " 个顶层项)";
                    result.publicRoot = scanRoot(
                            pubDir, "<PUB>", true, matcher, result, nowMs,
                            topFilesHeap, seenHardlinks, dupSizeMap, nodeCounter, opts, cancelled, callback
                    );
                }
            }
        } else if (!opts.includePublicTencent) {
            result.publicNote = "已跳过 (未勾选)";
        }

        // 整理 Top 文件
        result.topFiles.addAll(topFilesHeap);
        result.topFiles.sort((a, b) -> Long.compare(b.size, a.size));

        // 整理 Top 目录
        buildTopDirLists(result);

        // 填充白名单每个条目的真实占用大小
        populateWhitelistMatchedSizes(result);

        // 执行三级重复文件检测
        if (!isCancelled(cancelled) && opts.detectDuplicates && dupSizeMap != null) {
            detectDuplicates(dupSizeMap, result, opts, cancelled, callback);
        }

        result.cancelled = isCancelled(cancelled);
        result.durationMs = Math.max(0L, System.currentTimeMillis() - result.startedAtMs);
        emitProgress(callback, result.cancelled ? "已取消" : "分析完成",
                result.totalFiles, result.totalLogicalBytes, "");
        return result;
    }

    private static DirNode scanRoot(
            File rootFile,
            String rootLabel,
            boolean isPublicRoot,
            TagMatcher matcher,
            ScanResult result,
            long nowMs,
            PriorityQueue<FileEntry> topFilesHeap,
            Set<String> seenHardlinks,
            HashMap<Long, Object> dupSizeMap,
            int[] nodeCounter,
            ScanOptions opts,
            AtomicBoolean cancelled,
            ProgressCallback callback
    ) {
        String rootPath = rootFile.getAbsolutePath();
        String rootNorm = normalizePath(rootPath);
        DirNode rootNode = new DirNode(rootLabel, rootPath, rootNorm, rootLabel, 0, null);
        applyDirTag(rootNode, matcher, isPublicRoot);
        result.nodeByNormPath.put(rootNorm, rootNode);
        nodeCounter[0]++;

        // 待遍历栈: (真实目录文件, 对应挂载的 DirNode, 真实深度)
        Deque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[]{rootFile, rootNode, Integer.valueOf(0)});

        long lastProgressAt = 0L;
        while (!stack.isEmpty()) {
            if (isCancelled(cancelled)) break;

            Object[] frame = stack.pop();
            File curDir = (File) frame[0];
            DirNode attachNode = (DirNode) frame[1];
            int realDepth = ((Integer) frame[2]).intValue();

            String[] childNames;
            try {
                childNames = curDir.list();
            } catch (Throwable t) {
                result.unreadableCount++;
                continue;
            }
            if (childNames == null) {
                result.unreadableCount++;
                continue;
            }

            long nowTick = System.currentTimeMillis();
            if (nowTick - lastProgressAt >= 180L) {
                lastProgressAt = nowTick;
                emitProgress(callback, "扫描目录 " + rootLabel + "...",
                        result.totalFiles, result.totalLogicalBytes, curDir.getAbsolutePath());
            }

            for (String childName : childNames) {
                if (isCancelled(cancelled)) break;
                if (childName == null || childName.isEmpty()) continue;

                File childFile = new File(curDir, childName);
                String childPath = childFile.getAbsolutePath();
                FileStat st = lstatSafe(childFile, childPath);
                if (st == null) {
                    result.unreadableCount++;
                    continue;
                }
                if (st.isSymlink) {
                    result.symlinkSkipped++;
                    continue;
                }

                String childNorm = attachNode.normPath + "/" + childName;
                if (st.isDir) {
                    result.totalDirs++;
                    DirNode nextAttach = attachNode;
                    boolean createNode = (realDepth < MAX_TREE_DEPTH) && (nodeCounter[0] < MAX_TREE_NODES);
                    if (createNode && attachNode.depth == realDepth) {
                        DirNode childNode = attachNode.getOrCreateChild(childName, childPath,
                                normalizePath(childPath));
                        applyDirTag(childNode, matcher, isPublicRoot);
                        result.nodeByNormPath.put(childNode.normPath, childNode);
                        nodeCounter[0]++;
                        nextAttach = childNode;
                    } else {
                        if (!attachNode.foldedChildren) {
                            attachNode.foldedChildren = true;
                        }
                        if (nodeCounter[0] >= MAX_TREE_NODES) {
                            result.nodeCapHitCount++;
                        }
                    }

                    // 向上累加目录计数
                    DirNode up = attachNode;
                    while (up != null) {
                        up.dirCount++;
                        up = up.parent;
                    }

                    stack.push(new Object[]{childFile, nextAttach, Integer.valueOf(realDepth + 1)});
                } else if (st.isFile) {
                    // 硬链接去重 (仅针对 nlink > 1)
                    if (st.nlink > 1 && st.ino > 0) {
                        String key = st.dev + ":" + st.ino;
                        if (!seenHardlinks.add(key)) {
                            result.hardlinkDeduped++;
                            continue;
                        }
                    }

                    long fSize = Math.max(0L, st.size);
                    long fAlloc = st.allocBytes >= 0L ? st.allocBytes : fSize;
                    int ageIdx = computeAgeBucket(nowMs, st.mtimeMs);

                    String fullChildNorm = normalizePath(childPath);
                    TagResult tagRes = matcher.matchFile(fullChildNorm, attachNode, isPublicRoot);

                    result.totalFiles++;
                    result.totalLogicalBytes += fSize;
                    result.totalAllocBytes += fAlloc;
                    result.tagBytes[tagRes.tagType] += fSize;
                    result.tagFiles[tagRes.tagType]++;
                    result.ageBytes[ageIdx] += fSize;
                    result.ageFiles[ageIdx]++;

                    // 扩展名统计
                    String ext = extractExtension(childName);
                    long[] extVal = result.extStats.get(ext);
                    if (extVal == null) {
                        extVal = new long[2];
                        result.extStats.put(ext, extVal);
                    }
                    extVal[0] += fSize;
                    extVal[1]++;

                    // 目录树统计累加
                    attachNode.selfBytes += fSize;
                    attachNode.directFileCount++;
                    DirNode up = attachNode;
                    while (up != null) {
                        up.totalBytes += fSize;
                        up.allocBytes += fAlloc;
                        up.fileCount++;
                        up.ageBytes[ageIdx] += fSize;
                        up.ageFiles[ageIdx]++;
                        up = up.parent;
                    }

                    // 维护 Top 大文件堆
                    if (fSize > 0L) {
                        if (topFilesHeap.size() < MAX_TOP_FILES) {
                            topFilesHeap.offer(new FileEntry(
                                    childPath, fullChildNorm, fSize, fAlloc,
                                    st.mtimeMs, rootLabel, tagRes.tagLabel
                            ));
                        } else {
                            FileEntry minEntry = topFilesHeap.peek();
                            if (minEntry != null && fSize > minEntry.size) {
                                topFilesHeap.poll();
                                topFilesHeap.offer(new FileEntry(
                                        childPath, fullChildNorm, fSize, fAlloc,
                                        st.mtimeMs, rootLabel, tagRes.tagLabel
                                ));
                            }
                        }
                    }

                    // 收集重复文件候选 (跳过 CORE 目录避免读取活跃数据库)
                    if (dupSizeMap != null && fSize >= opts.minDupBytes) {
                        if (tagRes.tagType == TAG_CORE) {
                            result.dupSkippedCoreCount++;
                        } else if (result.dupCandidatesCount >= MAX_DUP_CANDIDATES) {
                            result.dupScanTruncated = true;
                        } else {
                            FileEntry entry = new FileEntry(
                                    childPath, fullChildNorm, fSize, fAlloc,
                                    st.mtimeMs, rootLabel, tagRes.tagLabel
                            );
                            addDupCandidate(dupSizeMap, fSize, entry);
                            result.dupCandidatesCount++;
                        }
                    }
                }
            }
        }
        return rootNode;
    }

    @SuppressWarnings("unchecked")
    private static void addDupCandidate(HashMap<Long, Object> map, long size, FileEntry entry) {
        Object existing = map.get(size);
        if (existing == null) {
            map.put(size, entry);
        } else if (existing instanceof FileEntry) {
            ArrayList<FileEntry> list = new ArrayList<>(4);
            list.add((FileEntry) existing);
            list.add(entry);
            map.put(size, list);
        } else {
            ((ArrayList<FileEntry>) existing).add(entry);
        }
    }

    @SuppressWarnings("unchecked")
    private static void detectDuplicates(
            HashMap<Long, Object> sizeMap,
            ScanResult result,
            ScanOptions opts,
            AtomicBoolean cancelled,
            ProgressCallback callback
    ) {
        // 筛出同大小 >= 2 的桶
        List<ArrayList<FileEntry>> buckets = new ArrayList<>();
        long bucketFiles = 0L;
        for (Object val : sizeMap.values()) {
            if (val instanceof ArrayList) {
                ArrayList<FileEntry> list = (ArrayList<FileEntry>) val;
                if (list.size() >= 2) {
                    buckets.add(list);
                    bucketFiles += list.size();
                }
            }
        }
        sizeMap.clear();

        if (buckets.isEmpty()) return;

        // 按潜在浪费空间从大到小处理，优先查大文件重复
        buckets.sort((a, b) -> {
            long wa = a.get(0).size * (a.size() - 1);
            long wb = b.get(0).size * (b.size() - 1);
            return Long.compare(wb, wa);
        });

        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (Throwable t) {
            result.scanErrors.add("无法初始化 SHA-256: " + t.getMessage());
            return;
        }

        byte[] buf = new byte[HASH_BUF_SIZE];
        long processed = 0L;
        long lastProgressAt = 0L;

        Map<String, DupPatternStat> patternMap = new HashMap<>();
        PriorityQueue<DupGroup> topGroupsHeap = new PriorityQueue<>(
                MAX_DUP_GROUPS_KEEP + 1,
                Comparator.comparingLong(DupGroup::getWastedBytes)
        );

        for (ArrayList<FileEntry> bucket : buckets) {
            if (isCancelled(cancelled)) break;
            long fSize = bucket.get(0).size;

            long nowTick = System.currentTimeMillis();
            if (nowTick - lastProgressAt >= 180L) {
                lastProgressAt = nowTick;
                emitProgress(callback, "检测重复文件 (" + processed + "/" + bucketFiles + ")...",
                        result.totalFiles, result.totalLogicalBytes, bucket.get(0).path);
            }

            if (fSize <= SMALL_FULL_HASH_LIMIT) {
                // 小文件直接一次读取算完整 SHA-256
                Map<String, List<FileEntry>> fullGroups = new HashMap<>();
                for (FileEntry fe : bucket) {
                    if (isCancelled(cancelled)) break;
                    processed++;
                    String hex = computeFullSha256(fe.path, fSize, sha256, buf, cancelled);
                    if (hex == null) {
                        result.dupHashErrors++;
                        continue;
                    }
                    addToGroupMap(fullGroups, hex, fe);
                }
                collectConfirmedGroups(fullGroups, fSize, result, patternMap, topGroupsHeap);
            } else {
                // 大文件：头 + 中 + 尾指纹预筛
                Map<String, List<FileEntry>> partialGroups = new HashMap<>();
                for (FileEntry fe : bucket) {
                    if (isCancelled(cancelled)) break;
                    String partialHex = computePartialSha256(fe.path, fSize, sha256, buf);
                    if (partialHex == null) {
                        processed++;
                        result.dupHashErrors++;
                        continue;
                    }
                    addToGroupMap(partialGroups, partialHex, fe);
                }

                for (List<FileEntry> sub : partialGroups.values()) {
                    if (isCancelled(cancelled)) break;
                    if (sub.size() < 2) {
                        processed += sub.size();
                        continue;
                    }
                    Map<String, List<FileEntry>> fullGroups = new HashMap<>();
                    for (FileEntry fe : sub) {
                        if (isCancelled(cancelled)) break;
                        processed++;
                        String fullHex = computeFullSha256(fe.path, fSize, sha256, buf, cancelled);
                        if (fullHex == null) {
                            result.dupHashErrors++;
                            continue;
                        }
                        addToGroupMap(fullGroups, fullHex, fe);
                    }
                    collectConfirmedGroups(fullGroups, fSize, result, patternMap, topGroupsHeap);
                }
            }
        }

        result.dupGroups.addAll(topGroupsHeap);
        result.dupGroups.sort((a, b) -> Long.compare(b.getWastedBytes(), a.getWastedBytes()));

        result.dupPatterns.addAll(patternMap.values());
        result.dupPatterns.sort((a, b) -> Long.compare(b.wastedBytes, a.wastedBytes));
    }

    private static void addToGroupMap(Map<String, List<FileEntry>> map, String key, FileEntry fe) {
        List<FileEntry> list = map.get(key);
        if (list == null) {
            list = new ArrayList<>(3);
            map.put(key, list);
        }
        list.add(fe);
    }

    private static void collectConfirmedGroups(
            Map<String, List<FileEntry>> fullGroups,
            long fileSize,
            ScanResult result,
            Map<String, DupPatternStat> patternMap,
            PriorityQueue<DupGroup> topGroupsHeap
    ) {
        for (Map.Entry<String, List<FileEntry>> e : fullGroups.entrySet()) {
            List<FileEntry> files = e.getValue();
            if (files.size() < 2) continue;

            files.sort(Comparator.comparingLong(fe -> fe.mtimeMs));
            int extra = files.size() - 1;
            long wasted = fileSize * extra;

            String pattern = buildGroupDirPattern(files, result.internalPath, result.externalPath, result.publicPath);
            result.dupGroupCount++;
            result.dupExtraFiles += extra;
            result.dupWastedBytes += wasted;

            DupPatternStat ps = patternMap.get(pattern);
            if (ps == null) {
                ps = new DupPatternStat(pattern);
                patternMap.put(pattern, ps);
            }
            ps.groupCount++;
            ps.extraFileCount += extra;
            ps.wastedBytes += wasted;

            DupGroup group = new DupGroup(e.getKey(), fileSize, files, pattern);
            if (topGroupsHeap.size() < MAX_DUP_GROUPS_KEEP) {
                topGroupsHeap.offer(group);
            } else {
                DupGroup min = topGroupsHeap.peek();
                if (min != null && wasted > min.getWastedBytes()) {
                    topGroupsHeap.poll();
                    topGroupsHeap.offer(group);
                }
            }
        }
    }

    private static String computePartialSha256(String path, long expectedSize, MessageDigest md, byte[] buf) {
        File f = new File(path);
        if (!f.exists() || !f.isFile() || f.length() != expectedSize) {
            return null;
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            md.reset();
            // 头部 4KB
            readFullyAt(raf, 0L, PARTIAL_CHUNK_SIZE, md, buf);
            // 中部 4KB
            long mid = Math.max(0L, (expectedSize / 2L) - (PARTIAL_CHUNK_SIZE / 2L));
            readFullyAt(raf, mid, PARTIAL_CHUNK_SIZE, md, buf);
            // 尾部 4KB
            long tail = Math.max(0L, expectedSize - PARTIAL_CHUNK_SIZE);
            readFullyAt(raf, tail, PARTIAL_CHUNK_SIZE, md, buf);
            return bytesToHex(md.digest());
        } catch (Throwable t) {
            return null;
        }
    }

    private static void readFullyAt(RandomAccessFile raf, long offset, int length,
                                    MessageDigest md, byte[] buf) throws Exception {
        raf.seek(offset);
        int remaining = length;
        while (remaining > 0) {
            int toRead = Math.min(remaining, buf.length);
            int n = raf.read(buf, 0, toRead);
            if (n <= 0) break;
            md.update(buf, 0, n);
            remaining -= n;
        }
    }

    private static String computeFullSha256(String path, long expectedSize, MessageDigest md,
                                            byte[] buf, AtomicBoolean cancelled) {
        File f = new File(path);
        if (!f.exists() || !f.isFile() || f.length() != expectedSize) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(f)) {
            md.reset();
            long readTotal = 0L;
            int n;
            while ((n = fis.read(buf)) > 0) {
                if (isCancelled(cancelled)) return null;
                md.update(buf, 0, n);
                readTotal += n;
            }
            if (readTotal != expectedSize) return null;
            return bytesToHex(md.digest());
        } catch (Throwable t) {
            return null;
        }
    }

    private static String buildGroupDirPattern(List<FileEntry> files,
                                                 String internalPath,
                                                 String externalPath,
                                                 String publicPath) {
        String normInt = normalizePath(internalPath);
        String normExt = normalizePath(externalPath);
        String normPub = normalizePath(publicPath);

        TreeSet<String> unique = new TreeSet<>();
        for (FileEntry fe : files) {
            int slash = fe.normPath.lastIndexOf('/');
            String dir = slash > 0 ? fe.normPath.substring(0, slash) : fe.normPath;
            if (!normExt.isEmpty() && (dir.equals(normExt) || dir.startsWith(normExt + "/"))) {
                dir = "<EXT>" + dir.substring(normExt.length());
            } else if (!normInt.isEmpty() && (dir.equals(normInt) || dir.startsWith(normInt + "/"))) {
                dir = "<INT>" + dir.substring(normInt.length());
            } else if (!normPub.isEmpty() && (dir.equals(normPub) || dir.startsWith(normPub + "/"))) {
                dir = "<PUB>" + dir.substring(normPub.length());
            }
            dir = PATTERN_PATH_UIN.matcher(dir).replaceAll("$1<UIN>");
            dir = PATTERN_DATE_DIR.matcher(dir).replaceAll("/<DATE>");
            dir = PATTERN_MONTH_DIR.matcher(dir).replaceAll("/<MONTH>");
            unique.add(dir);
        }

        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String p : unique) {
            if (count > 0) sb.append(" + ");
            if (count >= 3) {
                sb.append("...(").append(unique.size()).append("类目录)");
                break;
            }
            sb.append(p);
            count++;
        }
        return sb.toString();
    }

    private static void buildTopDirLists(ScanResult result) {
        List<DirNode> all = new ArrayList<>(result.nodeByNormPath.values());

        List<DirNode> bySelf = new ArrayList<>();
        List<DirNode> byTotal = new ArrayList<>();
        for (DirNode n : all) {
            if (n.selfBytes > 0L) {
                bySelf.add(n);
            }
            if (n.depth >= 2 && n.totalBytes > 0L) {
                byTotal.add(n);
            }
        }
        bySelf.sort((a, b) -> Long.compare(b.selfBytes, a.selfBytes));
        byTotal.sort((a, b) -> Long.compare(b.totalBytes, a.totalBytes));

        int selfLimit = Math.min(MAX_TOP_DIRS, bySelf.size());
        for (int i = 0; i < selfLimit; i++) {
            result.topDirsBySelf.add(bySelf.get(i));
        }
        int totalLimit = Math.min(MAX_TOP_DIRS, byTotal.size());
        for (int i = 0; i < totalLimit; i++) {
            result.topDirsByTotal.add(byTotal.get(i));
        }
    }

    private static void populateWhitelistMatchedSizes(ScanResult result) {
        for (WhitelistEntry entry : result.whitelist.entries) {
            if (entry.isPlaceholder) {
                entry.matchedState = "占位符(保持父级递归)";
                continue;
            }
            DirNode node = result.nodeByNormPath.get(entry.normPath);
            if (node != null) {
                entry.matchedSize = node.totalBytes;
                entry.matchedState = node.fileCount + " 文件";
                continue;
            }
            File f = new File(entry.rawPath);
            if (!f.exists()) {
                entry.matchedState = "不存在";
            } else if (f.isFile()) {
                entry.matchedSize = f.length();
                entry.matchedState = "单文件";
            } else {
                entry.matchedState = "深层/未展开";
            }
        }
    }

    private static void applyDirTag(DirNode node, TagMatcher matcher, boolean isPublicRoot) {
        TagResult tr = matcher.matchDir(node.normPath, isPublicRoot);
        node.tagType = tr.tagType;
        node.tagLabel = tr.tagLabel;
        node.tagDetail = tr.tagDetail;
    }

    private static final class TagResult {
        final int tagType;
        final String tagLabel;
        final String tagDetail;

        TagResult(int tagType, String tagLabel, String tagDetail) {
            this.tagType = tagType;
            this.tagLabel = tagLabel;
            this.tagDetail = tagDetail;
        }
    }

    private static final class TagMatcher {
        private final List<String> corePrefixes = new ArrayList<>();
        private final List<String> sysCachePrefixes = new ArrayList<>();
        private final List<WhitelistEntry> localRules = new ArrayList<>();
        private final List<WhitelistEntry> cloudRules = new ArrayList<>();
        private final Map<String, WhitelistEntry> exactFileRules = new HashMap<>();
        private final String publicNorm;

        TagMatcher(String internalPath, String externalPath, String publicPath, WhitelistSnapshot ws) {
            String normInt = normalizePath(internalPath);
            String normExt = normalizePath(externalPath);
            this.publicNorm = normalizePath(publicPath);

            if (!normInt.isEmpty()) {
                corePrefixes.add(normInt + "/databases");
                corePrefixes.add(normInt + "/shared_prefs");
                corePrefixes.add(normInt + "/files/mmkv");
                corePrefixes.add(normInt + "/files/qqso");
                corePrefixes.add(normInt + "/app_lib");
                corePrefixes.add(normInt + "/app_libs");
                corePrefixes.add(normInt + "/.vfs");

                sysCachePrefixes.add(normInt + "/cache");
                sysCachePrefixes.add(normInt + "/code_cache");
            }
            if (!normExt.isEmpty()) {
                sysCachePrefixes.add(normExt + "/cache");
            }

            for (WhitelistEntry e : ws.entries) {
                if (e.isPlaceholder || e.isDeleteWhiteList || e.normPath.isEmpty()) continue;
                File probe = new File(e.rawPath);
                if (probe.exists() && probe.isFile()) {
                    exactFileRules.put(e.normPath, e);
                }
                if (e.tagType == TAG_WL_LOCAL) {
                    localRules.add(e);
                } else if (e.tagType == TAG_WL_CLOUD) {
                    cloudRules.add(e);
                }
            }
        }

        TagResult matchDir(String normPath, boolean isPublicRoot) {
            for (String p : corePrefixes) {
                if (isPathMatch(normPath, p)) {
                    return new TagResult(TAG_CORE, "CORE", p);
                }
            }
            for (String p : sysCachePrefixes) {
                if (isPathMatch(normPath, p)) {
                    return new TagResult(TAG_SYS_CACHE, "SYS_CACHE", p);
                }
            }

            WhitelistEntry best = findLongestMatch(normPath, localRules, null);
            best = findLongestMatch(normPath, cloudRules, best);
            if (best != null) {
                return new TagResult(best.tagType, best.source, best.rawPath);
            }

            if (isPublicRoot || (!publicNorm.isEmpty() && isPathMatch(normPath, publicNorm))) {
                return new TagResult(TAG_PUBLIC, "PUBLIC", publicNorm);
            }
            return new TagResult(TAG_UNPROTECTED, "UNPROTECTED", "");
        }

        TagResult matchFile(String fileNormPath, DirNode parentDir, boolean isPublicRoot) {
            if (!exactFileRules.isEmpty()) {
                WhitelistEntry exact = exactFileRules.get(fileNormPath);
                if (exact != null && parentDir.tagType != TAG_CORE && parentDir.tagType != TAG_SYS_CACHE) {
                    return new TagResult(exact.tagType, exact.source, exact.rawPath);
                }
            }
            if (parentDir.tagType != TAG_UNPROTECTED || !isPublicRoot) {
                return new TagResult(parentDir.tagType, parentDir.tagLabel, parentDir.tagDetail);
            }
            return new TagResult(TAG_PUBLIC, "PUBLIC", publicNorm);
        }

        private WhitelistEntry findLongestMatch(String normPath, List<WhitelistEntry> rules, WhitelistEntry curBest) {
            int bestLen = curBest != null ? curBest.normPath.length() : -1;
            for (WhitelistEntry e : rules) {
                if (e.normPath.length() > bestLen && isPathMatch(normPath, e.normPath)) {
                    curBest = e;
                    bestLen = e.normPath.length();
                }
            }
            return curBest;
        }

        private boolean isPathMatch(String target, String prefix) {
            return target.equals(prefix) || target.startsWith(prefix + "/");
        }
    }

    private static void readOsAndDiskStats(Context ctx, OfficialStats out) {
        try {
            File dataDir = Environment.getDataDirectory();
            StatFs statFs = new StatFs(dataDir.getPath());
            out.diskTotalBytes = statFs.getTotalBytes();
            out.diskFreeBytes = statFs.getAvailableBytes();
        } catch (Throwable t) {
            PLog.w(TAG, "读取 StatFs 失败: " + t.getMessage());
        }

        if (Build.VERSION.SDK_INT < 26) {
            out.osStatsOk = false;
            out.osError = "系统版本低于 Android 8.0";
            return;
        }
        try {
            StorageStatsManager ssm = (StorageStatsManager) ctx.getSystemService(Context.STORAGE_STATS_SERVICE);
            if (ssm == null) {
                out.osStatsOk = false;
                out.osError = "StorageStatsManager 为空";
                return;
            }
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(ctx.getPackageName(), 0);
            UserHandle user = UserHandle.getUserHandleForUid(ai.uid);
            StorageStats stats = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, user);
            out.osAppBytes = stats.getAppBytes();
            out.osDataBytes = stats.getDataBytes();
            out.osCacheBytes = stats.getCacheBytes();
            out.osStatsOk = true;
        } catch (Throwable t) {
            out.osStatsOk = false;
            out.osError = t.getClass().getSimpleName() + ": " + safeString(t.getMessage());
            PLog.w(TAG, "读取 StorageStatsManager 失败: " + out.osError);
        }
    }

    /**
     * 只读读取已存在的 NTScanSpaceManager 单例中的 bd，不主动触发构造以防注册监听副作用
     */
    private static void readOfficialBdIfInitialized(Context ctx, OfficialStats out) {
        try {
            ClassLoader cl = resolveHostClassLoader(ctx);
            Class<?> mgrCls = Class.forName("com.tencent.mobileqq.app.message.messageclean.NTScanSpaceManager", false, cl);

            Object instance = null;
            try {
                Field fA = mgrCls.getDeclaredField("A");
                fA.setAccessible(true);
                instance = fA.get(null);
            } catch (Throwable ignored) {}

            if (instance == null) {
                for (Field f : mgrCls.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) && f.getType() == mgrCls) {
                        f.setAccessible(true);
                        instance = f.get(null);
                        if (instance != null) break;
                    }
                }
            }

            if (instance == null) {
                out.bdInitialized = false;
                out.bdNote = "QQ 当前进程尚未打开过存储空间页 (未初始化 NTScanSpaceManager，已跳过创建避免副作用)";
                return;
            }

            Method mGetBd = mgrCls.getDeclaredMethod("N");
            mGetBd.setAccessible(true);
            Object bd = mGetBd.invoke(instance);
            if (bd == null) {
                out.bdInitialized = false;
                out.bdNote = "NTScanSpaceManager.N() 返回为空";
                return;
            }

            Class<?> bdCls = bd.getClass();
            out.bdDeviceTotal = invokeLongNoArg(bdCls, bd, "f");
            out.bdDeviceAvail = invokeLongNoArg(bdCls, bd, "e");
            out.bdQqTotal = invokeLongNoArg(bdCls, bd, "l");
            out.bdAppSize = invokeLongNoArg(bdCls, bd, "k");
            out.bdChatRecord = invokeLongNoArg(bdCls, bd, "d");
            out.bdChatFile = invokeLongNoArg(bdCls, bd, "c");
            out.bdChatAndFile = invokeLongNoArg(bdCls, bd, "b");
            out.bdZootopia = invokeLongNoArg(bdCls, bd, "m");
            out.bdMinigame = invokeLongNoArg(bdCls, bd, "g");
            out.bdCache = invokeLongNoArg(bdCls, bd, "a");
            out.bdOtherData = invokeLongNoArg(bdCls, bd, "j");
            out.bdChatText = out.bdChatAndFile - out.bdChatFile - out.bdZootopia - out.bdMinigame;
            out.bdRaw = String.valueOf(bd);
            out.bdInitialized = (out.bdQqTotal > 0L || out.bdDeviceTotal > 0L);
            if (!out.bdInitialized) {
                out.bdNote = "bd 对象已存在但数值为 0，可先打开 QQ 设置 -> 通用 -> 存储空间等待扫描完成";
            }
        } catch (Throwable t) {
            out.bdInitialized = false;
            out.bdNote = "读取官方统计异常: " + t.getClass().getSimpleName() + ": " + safeString(t.getMessage());
            PLog.w(TAG, out.bdNote);
        }
    }

    private static void readWhitelistSnapshot(Context ctx, String internalPath, String externalPath, WhitelistSnapshot ws) {
        ClassLoader cl = resolveHostClassLoader(ctx);

        // 1. 记录核心禁删路径
        String normInt = normalizePath(internalPath);
        if (!normInt.isEmpty()) {
            String[] cores = new String[]{
                    internalPath + "/databases",
                    internalPath + "/shared_prefs",
                    internalPath + "/files/mmkv",
                    internalPath + "/files/qqso",
                    internalPath + "/app_lib",
                    internalPath + "/app_libs",
                    internalPath + "/.vfs"
            };
            for (String p : cores) {
                ws.entries.add(new WhitelistEntry("CORE", p, normalizePath(p), TAG_CORE, false, false));
            }
        }

        // 2. 读取本地 58 个 *CleanUpThoroughCacheTool 的 getWhiteList()
        // 注意: 绝不调用 getClearSize() / clearCache()，避免 ChatFileCleanUpThoroughCacheTool 死锁或误清理
        readLocalCleanupTools(cl, ws);

        // 3. 读取云端 clean_up_thorough 开关与 CleanUpConfigBean
        readCloudCleanupConfig(cl, ws);
    }

    @SuppressWarnings("unchecked")
    private static void readLocalCleanupTools(ClassLoader cl, WhitelistSnapshot ws) {
        try {
            Class<?> mgrCls = Class.forName("com.tencent.mobileqq.app.message.cleanup.CleanUpThoroughManager", false, cl);

            // 优先检查 Kotlin Lazy `s` 是否已初始化，若已初始化直接复用实例避免重复 new
            Map<?, ?> existingInstances = null;
            try {
                Field fLazy = mgrCls.getDeclaredField("s");
                fLazy.setAccessible(true);
                Object lazyObj = fLazy.get(null);
                if (lazyObj != null) {
                    Method isInit = lazyObj.getClass().getMethod("isInitialized");
                    Object initRes = isInit.invoke(lazyObj);
                    if (Boolean.TRUE.equals(initRes)) {
                        Method getVal = lazyObj.getClass().getMethod("getValue");
                        Object val = getVal.invoke(lazyObj);
                        if (val instanceof Map) {
                            existingInstances = (Map<?, ?>) val;
                        }
                    }
                }
            } catch (Throwable ignored) {}

            Map<?, ?> classMap = null;
            try {
                Field fR = mgrCls.getDeclaredField("r");
                fR.setAccessible(true);
                Object val = fR.get(null);
                if (val instanceof Map) {
                    classMap = (Map<?, ?>) val;
                }
            } catch (Throwable ignored) {}

            if (existingInstances != null && !existingInstances.isEmpty()) {
                ws.localToolClassCount = existingInstances.size();
                for (Map.Entry<?, ?> entry : existingInstances.entrySet()) {
                    String toolName = String.valueOf(entry.getKey());
                    Object toolObj = entry.getValue();
                    invokeToolWhitelist(toolName, toolObj, ws);
                }
                return;
            }

            if (classMap == null || classMap.isEmpty()) {
                ws.errors.add("未找到 CleanUpThoroughManager.r 注册表");
                return;
            }

            ws.localToolClassCount = classMap.size();
            for (Map.Entry<?, ?> entry : classMap.entrySet()) {
                String toolName = String.valueOf(entry.getKey());
                Object clsObj = entry.getValue();
                if (!(clsObj instanceof Class)) continue;
                try {
                    Class<?> toolCls = (Class<?>) clsObj;
                    Constructor<?> ctor = toolCls.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    Object toolObj = ctor.newInstance();
                    invokeToolWhitelist(toolName, toolObj, ws);
                } catch (Throwable t) {
                    ws.errors.add("TOOL:" + toolName + " 实例化失败: " + t.getClass().getSimpleName());
                }
            }
        } catch (Throwable t) {
            ws.errors.add("读取 CleanUpThoroughManager 失败: " + t.getClass().getSimpleName() + ": " + safeString(t.getMessage()));
            PLog.w(TAG, "读取 CleanUpThoroughManager 失败: " + t.getMessage());
        }
    }

    private static void invokeToolWhitelist(String toolName, Object toolObj, WhitelistSnapshot ws) {
        if (toolObj == null) return;
        try {
            Method m = toolObj.getClass().getMethod("getWhiteList");
            Object res = m.invoke(toolObj);
            ws.localToolLoadedCount++;
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (!(item instanceof String)) continue;
                    String raw = ((String) item).trim();
                    if (raw.isEmpty()) continue;
                    String norm = normalizePath(raw);
                    boolean isPlaceholder = norm.endsWith("/xxxxxxxx") || norm.equals("xxxxxxxx");
                    ws.entries.add(new WhitelistEntry(
                            "TOOL:" + toolName, raw, norm, TAG_WL_LOCAL, isPlaceholder, false
                    ));
                }
            }
        } catch (Throwable t) {
            ws.errors.add("TOOL:" + toolName + ".getWhiteList() 失败: " + t.getClass().getSimpleName());
        }
    }

    private static void readCloudCleanupConfig(ClassLoader cl, WhitelistSnapshot ws) {
        try {
            Class<?> qRouteCls = Class.forName("com.tencent.mobileqq.qroute.QRoute", false, cl);
            Class<?> apiCls = Class.forName("com.tencent.mobileqq.unitedconfig_android.api.IUnitedConfigManager", false, cl);
            Method apiMethod = qRouteCls.getMethod("api", Class.class);
            Object mgr = apiMethod.invoke(null, apiCls);
            if (mgr == null) {
                ws.errors.add("IUnitedConfigManager 实例为空");
                return;
            }

            try {
                Method isSwitchOn = apiCls.getMethod("isSwitchOn", String.class, boolean.class);
                Object sw = isSwitchOn.invoke(mgr, "clean_up_thorough", Boolean.FALSE);
                ws.cleanUpThoroughSwitch = Boolean.TRUE.equals(sw);
                ws.switchReadOk = true;
            } catch (Throwable t) {
                ws.errors.add("读取 clean_up_thorough 开关失败: " + t.getClass().getSimpleName());
            }

            Method loadConfig = apiCls.getMethod("loadConfig", String.class);
            Object bean = loadConfig.invoke(mgr, "clean_up_thorough");
            if (bean == null) {
                ws.cloudConfigReadOk = false;
                ws.errors.add("云端 clean_up_thorough 配置对象为空");
                return;
            }

            Class<?> beanCls = bean.getClass();
            ws.cloudConfigReadOk = true;

            readCloudMapIntoEntries(beanCls, bean, "g", "d", "CLOUD:white_list", TAG_WL_CLOUD, false, ws);
            readCloudMapIntoEntries(beanCls, bean, "d", "e", "CLOUD:delete_white_list", TAG_WL_CLOUD, true, ws);
            readCloudMapIntoStrings(beanCls, bean, "c", "f", ws.cloudDeleteList);
            readCloudMapIntoStrings(beanCls, bean, "f", "i", ws.cloudReportChildList);
            readCloudMapIntoStrings(beanCls, bean, "e", "m", ws.cloudReportAllFileList);

            try {
                Field fRec = beanCls.getDeclaredField("h");
                fRec.setAccessible(true);
                Object val = fRec.get(bean);
                flattenMapValues(val, ws.cloudRecoveryList);
            } catch (Throwable ignored) {}

            try {
                Method mb = beanCls.getMethod("b");
                if (mb.getReturnType() == Integer.TYPE) {
                    ws.cloudRestartInterval = ((Integer) mb.invoke(bean)).intValue();
                }
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            ws.errors.add("读取云端 clean_up_thorough 配置失败: " + t.getClass().getSimpleName() + ": " + safeString(t.getMessage()));
            PLog.w(TAG, "读取云端配置失败: " + t.getMessage());
        }
    }

    private static void readCloudMapIntoEntries(Class<?> beanCls, Object bean,
                                                String methodName, String fieldName,
                                                String sourcePrefix, int tagType,
                                                boolean isDeleteWl, WhitelistSnapshot ws) {
        Object mapObj = readMethodOrFieldMap(beanCls, bean, methodName, fieldName);
        if (!(mapObj instanceof Map)) return;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) mapObj).entrySet()) {
            String biz = String.valueOf(entry.getKey());
            Object val = entry.getValue();
            if (!(val instanceof List)) continue;
            for (Object item : (List<?>) val) {
                if (!(item instanceof String)) continue;
                String raw = ((String) item).trim();
                if (raw.isEmpty()) continue;
                String norm = normalizePath(raw);
                boolean isPlaceholder = norm.endsWith("/xxxxxxxx") || norm.equals("xxxxxxxx");
                ws.entries.add(new WhitelistEntry(
                        sourcePrefix + ":" + biz, raw, norm, tagType, isPlaceholder, isDeleteWl
                ));
            }
        }
    }

    private static void readCloudMapIntoStrings(Class<?> beanCls, Object bean,
                                                String methodName, String fieldName,
                                                List<String> out) {
        Object mapObj = readMethodOrFieldMap(beanCls, bean, methodName, fieldName);
        flattenMapValues(mapObj, out);
    }

    private static void flattenMapValues(Object mapObj, List<String> out) {
        if (!(mapObj instanceof Map)) return;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) mapObj).entrySet()) {
            String biz = String.valueOf(entry.getKey());
            Object val = entry.getValue();
            if (!(val instanceof List)) continue;
            for (Object item : (List<?>) val) {
                if (item instanceof String) {
                    String s = ((String) item).trim();
                    if (!s.isEmpty()) {
                        out.add("[" + biz + "] " + s);
                    }
                }
            }
        }
    }

    private static Object readMethodOrFieldMap(Class<?> cls, Object obj, String methodName, String fieldName) {
        try {
            Method m = cls.getMethod(methodName);
            if (Map.class.isAssignableFrom(m.getReturnType())) {
                return m.invoke(obj);
            }
        } catch (Throwable ignored) {}
        try {
            Field f = cls.getDeclaredField(fieldName);
            f.setAccessible(true);
            Object v = f.get(obj);
            if (v instanceof Map) return v;
        } catch (Throwable ignored) {}
        return null;
    }

    private static long invokeLongNoArg(Class<?> cls, Object obj, String name) {
        try {
            Method m = cls.getMethod(name);
            Object v = m.invoke(obj);
            if (v instanceof Number) return ((Number) v).longValue();
        } catch (Throwable ignored) {}
        return 0L;
    }

    private static FileStat lstatSafe(File file, String path) {
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                StructStat st = Os.lstat(path);
                FileStat out = new FileStat();
                out.isSymlink = OsConstants.S_ISLNK(st.st_mode);
                out.isDir = OsConstants.S_ISDIR(st.st_mode);
                out.isFile = OsConstants.S_ISREG(st.st_mode);
                out.size = st.st_size;
                out.allocBytes = st.st_blocks > 0L ? st.st_blocks * 512L : 0L;
                out.mtimeMs = st.st_mtime * 1000L;
                out.nlink = st.st_nlink;
                out.dev = st.st_dev;
                out.ino = st.st_ino;
                return out;
            } catch (Throwable ignored) {
                // 文件可能刚被删除或权限受限，回退 File API 探测一次
            }
        }
        try {
            if (!file.exists()) return null;
            FileStat out = new FileStat();
            out.isDir = file.isDirectory();
            out.isFile = file.isFile();
            out.isSymlink = false;
            out.size = out.isFile ? file.length() : 0L;
            out.allocBytes = out.size;
            out.mtimeMs = file.lastModified();
            out.nlink = 1L;
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static ClassLoader resolveHostClassLoader(Context ctx) {
        ClassLoader cl = ctx != null ? ctx.getClassLoader() : null;
        return cl != null ? cl : StorageAnalyzerHelper.class.getClassLoader();
    }

    private static String resolveInternalRoot(Context ctx) {
        try {
            ApplicationInfo ai = ctx.getApplicationInfo();
            if (ai != null && !TextUtils.isEmpty(ai.dataDir)) {
                return ai.dataDir;
            }
        } catch (Throwable ignored) {}
        File files = ctx.getFilesDir();
        if (files != null && files.getParentFile() != null) {
            return files.getParentFile().getAbsolutePath();
        }
        return "/data/data/" + ctx.getPackageName();
    }

    private static String resolveExternalRoot(Context ctx) {
        try {
            File extFiles = ctx.getExternalFilesDir(null);
            if (extFiles != null && extFiles.getParentFile() != null) {
                return extFiles.getParentFile().getAbsolutePath();
            }
        } catch (Throwable ignored) {}
        try {
            File extCache = ctx.getExternalCacheDir();
            if (extCache != null && extCache.getParentFile() != null) {
                return extCache.getParentFile().getAbsolutePath();
            }
        } catch (Throwable ignored) {}
        return Environment.getExternalStorageDirectory().getAbsolutePath()
                + "/Android/data/" + ctx.getPackageName();
    }

    private static String resolvePublicTencentRoot() {
        return Environment.getExternalStorageDirectory().getAbsolutePath() + "/Tencent";
    }

    private static String readPackageVersion(Context ctx, String pkgName) {
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(pkgName, 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return safeString(pi.versionName) + " (" + code + ")";
        } catch (Throwable t) {
            return "未知";
        }
    }

    public static String normalizePath(String raw) {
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

    public static String toDisplayShortPath(String path, ScanResult res) {
        if (path == null) return "";
        String norm = normalizePath(path);
        String nExt = normalizePath(res.externalPath);
        String nInt = normalizePath(res.internalPath);
        String nPub = normalizePath(res.publicPath);
        if (!nExt.isEmpty() && (norm.equals(nExt) || norm.startsWith(nExt + "/"))) {
            return "<EXT>" + norm.substring(nExt.length());
        }
        if (!nInt.isEmpty() && (norm.equals(nInt) || norm.startsWith(nInt + "/"))) {
            return "<INT>" + norm.substring(nInt.length());
        }
        if (!nPub.isEmpty() && (norm.equals(nPub) || norm.startsWith(nPub + "/"))) {
            return "<PUB>" + norm.substring(nPub.length());
        }
        return path;
    }

    private static int computeAgeBucket(long nowMs, long mtimeMs) {
        if (mtimeMs <= 0L || mtimeMs >= nowMs) return 0;
        long ageDays = (nowMs - mtimeMs) / DAY_MS;
        if (ageDays <= 7L) return 0;
        if (ageDays <= 30L) return 1;
        if (ageDays <= 90L) return 2;
        if (ageDays <= 180L) return 3;
        return 4;
    }

    private static String extractExtension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot >= name.length() - 1) {
            return "(无后缀)";
        }
        String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (ext.length() > 10 || !isSimpleExt(ext)) {
            return "(无后缀/哈希)";
        }
        return "." + ext;
    }

    private static boolean isSimpleExt(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    private static boolean isDigitsOnly(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static String bytesToHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(hex);
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0L) return "未知";
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb);
        double gb = mb / 1024.0;
        return String.format(Locale.US, "%.2f GB", gb);
    }

    public static String formatDate(long mtimeMs) {
        if (mtimeMs <= 0L) return "未知";
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(mtimeMs));
        } catch (Throwable t) {
            return "未知";
        }
    }

    public static String formatPercent(long part, long total) {
        if (total <= 0L) return "0.0%";
        return String.format(Locale.US, "%.1f%%", part * 100.0 / total);
    }

    private static String safeString(String s) {
        return s == null ? "" : s;
    }

    private static boolean isCancelled(AtomicBoolean flag) {
        return flag != null && flag.get();
    }

    private static void emitProgress(ProgressCallback cb, String phase, long files, long bytes, String path) {
        if (cb != null) {
            cb.onProgress(phase, files, bytes, path);
        }
    }

    public static File exportReport(Context ctx, ScanResult res, boolean anonymize) throws Exception {
        File dir = StorageHelper.getZzzSubDir(ctx, "storage_scan");
        if (dir == null) {
            throw new IllegalStateException("无法获取 zzz/storage_scan 导出目录");
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建目录: " + dir.getAbsolutePath());
        }
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File outFile = new File(dir, "qq_storage_report_" + ts + ".txt");
        String content = buildReportText(res, anonymize, false);
        try (FileOutputStream fos = new FileOutputStream(outFile, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
        PLog.i(TAG, "已导出存储分析报告: " + outFile.getAbsolutePath());
        return outFile;
    }

    public static String buildReportText(ScanResult res, boolean anonymize, boolean compact) {
        Anonymizer anon = new Anonymizer(anonymize, res.currentUin);
        StringBuilder sb = new StringBuilder(16384);

        sb.append("=== QQ 存储空间只读分析报告 ===\n");
        sb.append("生成时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("设备信息: ").append(res.deviceInfo).append('\n');
        sb.append("QQ 版本: ").append(res.qqVersion).append(" (").append(res.pkgName).append(")\n");
        sb.append("账号脱敏: ").append(anonymize ? "开启" : "关闭").append('\n');
        if (!TextUtils.isEmpty(res.currentUin)) {
            sb.append("当前账号: ").append(anon.mask(res.currentUin)).append('\n');
        }
        sb.append("扫描耗时: ").append(String.format(Locale.US, "%.2f 秒", res.durationMs / 1000.0))
                .append(res.cancelled ? " (中途取消，数据不完整)" : "").append("\n\n");

        // 1. 系统与官方对照
        sb.append("[1. 系统空间与 QQ 官方统计对照]\n");
        OfficialStats off = res.official;
        if (off.diskTotalBytes > 0L) {
            sb.append("设备存储: 总 ").append(formatBytes(off.diskTotalBytes))
                    .append(" / 可用 ").append(formatBytes(off.diskFreeBytes)).append('\n');
        }
        if (off.osStatsOk) {
            sb.append("系统 StorageStats: app=").append(formatBytes(off.osAppBytes))
                    .append(", data=").append(formatBytes(off.osDataBytes))
                    .append(", cache=").append(formatBytes(off.osCacheBytes))
                    .append(", app+data=").append(formatBytes(off.osAppBytes + off.osDataBytes)).append('\n');
        } else {
            sb.append("系统 StorageStats: 读取失败 (").append(off.osError).append(")\n");
        }
        if (off.bdInitialized) {
            sb.append("QQ 官方 bd: total=").append(formatBytes(off.bdQqTotal))
                    .append(", app=").append(formatBytes(off.bdAppSize))
                    .append(", chatAndFile=").append(formatBytes(off.bdChatAndFile))
                    .append(", cache=").append(formatBytes(off.bdCache))
                    .append(", otherData=").append(formatBytes(off.bdOtherData))
                    .append(", otherExclApp=").append(formatBytes(off.bdOtherData - off.bdAppSize)).append('\n');
            sb.append("  细分: chatRecord=").append(formatBytes(off.bdChatRecord))
                    .append(", chatFile=").append(formatBytes(off.bdChatFile))
                    .append(", chatText=").append(formatBytes(off.bdChatText))
                    .append(", zootopia=").append(formatBytes(off.bdZootopia))
                    .append(", minigame=").append(formatBytes(off.bdMinigame)).append('\n');
        } else {
            sb.append("QQ 官方 bd: ").append(off.bdNote).append('\n');
        }

        // 2. 实际磁盘汇总
        sb.append("\n[2. 真实磁盘扫描汇总]\n");
        sb.append("总文件数: ").append(res.totalFiles)
                .append(" | 总目录数: ").append(res.totalDirs)
                .append(" | 逻辑大小: ").append(formatBytes(res.totalLogicalBytes))
                .append(" | 磁盘分配块: ").append(formatBytes(res.totalAllocBytes)).append('\n');
        sb.append("保护跳过: 符号链接=").append(res.symlinkSkipped)
                .append(", 硬链接去重=").append(res.hardlinkDeduped)
                .append(", 不可读项=").append(res.unreadableCount)
                .append(", 节点上限折叠=").append(res.nodeCapHitCount).append('\n');
        if (res.internalRoot != null) {
            sb.append("  <INT> ").append(res.internalPath).append(": ")
                    .append(formatBytes(res.internalRoot.totalBytes))
                    .append(" (").append(res.internalRoot.fileCount).append(" 文件)\n");
        }
        if (res.externalRoot != null) {
            sb.append("  <EXT> ").append(res.externalPath).append(": ")
                    .append(formatBytes(res.externalRoot.totalBytes))
                    .append(" (").append(res.externalRoot.fileCount).append(" 文件)\n");
        }
        sb.append("  <PUB> ").append(res.publicPath).append(": ");
        if (res.publicRoot != null) {
            sb.append(formatBytes(res.publicRoot.totalBytes))
                    .append(" (").append(res.publicRoot.fileCount).append(" 文件) - ").append(res.publicNote).append('\n');
        } else {
            sb.append(res.publicNote).append('\n');
        }

        // 3. 保护分类分布
        sb.append("\n[3. 按保护标签分布]\n");
        for (int i = 0; i < TAG_DISPLAY_NAMES.length; i++) {
            sb.append("  ").append(TAG_DISPLAY_NAMES[i]).append(" (").append(TAG_NAMES[i]).append("): ")
                    .append(formatBytes(res.tagBytes[i]))
                    .append(" (").append(formatPercent(res.tagBytes[i], res.totalLogicalBytes))
                    .append(", ").append(res.tagFiles[i]).append(" 文件)\n");
        }

        // 4. 修改时间分布
        sb.append("\n[4. 按修改时间分布]\n");
        for (int i = 0; i < AGE_LABELS.length; i++) {
            sb.append("  ").append(AGE_LABELS[i]).append(": ")
                    .append(formatBytes(res.ageBytes[i]))
                    .append(" (").append(formatPercent(res.ageBytes[i], res.totalLogicalBytes))
                    .append(", ").append(res.ageFiles[i]).append(" 文件)\n");
        }

        // 5. 扩展名分布
        sb.append("\n[5. 扩展名占用 Top ").append(compact ? 10 : MAX_EXT_REPORT).append("]\n");
        List<Map.Entry<String, long[]>> exts = new ArrayList<>(res.extStats.entrySet());
        exts.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        int extLimit = Math.min(compact ? 10 : MAX_EXT_REPORT, exts.size());
        for (int i = 0; i < extLimit; i++) {
            Map.Entry<String, long[]> e = exts.get(i);
            sb.append("  ").append(i + 1).append(". ").append(e.getKey())
                    .append(": ").append(formatBytes(e.getValue()[0]))
                    .append(" (").append(e.getValue()[1]).append(" 文件)\n");
        }

        // 6. 热点目录 (按自身直接文件大小)
        int selfLimit = Math.min(compact ? 20 : 40, res.topDirsBySelf.size());
        sb.append("\n[6. 热点目录 Top ").append(selfLimit).append(" (按自身直接文件+折叠子项大小)]\n");
        for (int i = 0; i < selfLimit; i++) {
            DirNode n = res.topDirsBySelf.get(i);
            long old90 = n.ageBytes[3] + n.ageBytes[4];
            sb.append("  ").append(i + 1).append(". ")
                    .append(formatBytes(n.selfBytes))
                    .append(" [").append(n.tagLabel).append("] ")
                    .append(anon.mask(toDisplayShortPath(n.path, res)))
                    .append(" (直接").append(n.directFileCount).append("文件")
                    .append(n.foldedChildren ? ", 含折叠子目录" : "")
                    .append(", >90天 ").append(formatPercent(old90, n.totalBytes)).append(")\n");
        }

        // 7. 热点目录 (按子树总大小)
        int totalDirLimit = Math.min(compact ? 15 : 35, res.topDirsByTotal.size());
        sb.append("\n[7. 大目录 Top ").append(totalDirLimit).append(" (depth>=2, 含子目录)]\n");
        for (int i = 0; i < totalDirLimit; i++) {
            DirNode n = res.topDirsByTotal.get(i);
            sb.append("  ").append(i + 1).append(". ")
                    .append(formatBytes(n.totalBytes))
                    .append(" [").append(n.tagLabel).append("] ")
                    .append(anon.mask(toDisplayShortPath(n.path, res)))
                    .append(" (").append(n.fileCount).append("文件)\n");
        }

        // 8. 重复文件分析
        sb.append("\n[8. 重复文件检测]\n");
        if (!res.options.detectDuplicates) {
            sb.append("  已跳过 (未勾选)\n");
        } else {
            sb.append("  最小阈值: ").append(formatBytes(res.options.minDupBytes))
                    .append(" | 候选文件: ").append(res.dupCandidatesCount)
                    .append(res.dupScanTruncated ? " (已达上限截断)" : "")
                    .append(" | 跳过核心禁删: ").append(res.dupSkippedCoreCount)
                    .append(" | 读取失败: ").append(res.dupHashErrors).append('\n');
            sb.append("  重复组数: ").append(res.dupGroupCount)
                    .append(" | 多余副本数: ").append(res.dupExtraFiles)
                    .append(" | 理论可释放: ").append(formatBytes(res.dupWastedBytes)).append('\n');

            int patLimit = Math.min(compact ? 12 : 30, res.dupPatterns.size());
            if (patLimit > 0) {
                sb.append("  按目录模式聚合 Top ").append(patLimit).append(":\n");
                for (int i = 0; i < patLimit; i++) {
                    DupPatternStat ps = res.dupPatterns.get(i);
                    sb.append("    ").append(i + 1).append(". ")
                            .append(formatBytes(ps.wastedBytes))
                            .append(" | ").append(ps.groupCount).append("组 / 多余").append(ps.extraFileCount).append("份 | ")
                            .append(anon.mask(ps.pattern)).append('\n');
                }
            }

            int grpLimit = Math.min(compact ? 10 : MAX_REPORT_DUP_GROUPS, res.dupGroups.size());
            if (grpLimit > 0) {
                sb.append("  浪费空间最大重复组 Top ").append(grpLimit).append(":\n");
                for (int i = 0; i < grpLimit; i++) {
                    DupGroup g = res.dupGroups.get(i);
                    sb.append("    ").append(i + 1).append(". 单文件 ")
                            .append(formatBytes(g.fileSize)).append(" x ").append(g.files.size())
                            .append(" 份 (浪费 ").append(formatBytes(g.getWastedBytes())).append(") sha256=")
                            .append(g.hashHex.substring(0, Math.min(12, g.hashHex.length()))).append('\n');
                    int showFiles = compact ? Math.min(3, g.files.size()) : Math.min(10, g.files.size());
                    for (int j = 0; j < showFiles; j++) {
                        FileEntry fe = g.files.get(j);
                        sb.append("       - [").append(fe.tagLabel).append("] ")
                                .append(anon.mask(toDisplayShortPath(fe.path, res)))
                                .append(" (").append(formatDate(fe.mtimeMs)).append(")\n");
                    }
                    if (g.files.size() > showFiles) {
                        sb.append("       ... 另有 ").append(g.files.size() - showFiles).append(" 份\n");
                    }
                }
            }
        }

        // 9. 大文件 Top
        int fileLimit = Math.min(compact ? 15 : MAX_TOP_FILES, res.topFiles.size());
        sb.append("\n[9. 单文件占用 Top ").append(fileLimit).append("]\n");
        for (int i = 0; i < fileLimit; i++) {
            FileEntry fe = res.topFiles.get(i);
            sb.append("  ").append(i + 1).append(". ")
                    .append(formatBytes(fe.size))
                    .append(" [").append(fe.tagLabel).append("] ")
                    .append(anon.mask(toDisplayShortPath(fe.path, res)))
                    .append(" (").append(formatDate(fe.mtimeMs)).append(")\n");
        }

        // 10. 实时白名单与云端配置 (仅完整报告输出全文)
        if (!compact) {
            sb.append("\n[10. QQ 实时白名单与云端 clean_up_thorough 配置]\n");
            WhitelistSnapshot ws = res.whitelist;
            sb.append("clean_up_thorough 开关: ")
                    .append(ws.switchReadOk ? String.valueOf(ws.cleanUpThoroughSwitch) : "读取失败")
                    .append(" | 云端配置解析: ").append(ws.cloudConfigReadOk ? "成功" : "失败/为空")
                    .append(" | restartInterval=").append(ws.cloudRestartInterval).append('\n');
            sb.append("本地工具数: ").append(ws.localToolLoadedCount)
                    .append(" / ").append(ws.localToolClassCount).append('\n');

            List<WhitelistEntry> sortedWl = new ArrayList<>(ws.entries);
            sortedWl.sort((a, b) -> Long.compare(b.matchedSize, a.matchedSize));
            for (WhitelistEntry e : sortedWl) {
                sb.append("  [").append(e.source)
                        .append(e.isDeleteWhiteList ? "|DEL_WL" : "")
                        .append("] ");
                if (e.matchedSize >= 0L) {
                    sb.append(formatBytes(e.matchedSize)).append(" | ");
                }
                sb.append(anon.mask(toDisplayShortPath(e.rawPath, res)))
                        .append(" (").append(e.matchedState).append(")\n");
            }

            appendStringSection(sb, anon, "云端 delete_list", ws.cloudDeleteList, res);
            appendStringSection(sb, anon, "云端 recovery_list", ws.cloudRecoveryList, res);
            appendStringSection(sb, anon, "云端 report_child_business_list", ws.cloudReportChildList, res);
            appendStringSection(sb, anon, "云端 report_all_child_file_list", ws.cloudReportAllFileList, res);

            if (!ws.errors.isEmpty()) {
                sb.append("白名单读取告警:\n");
                for (String err : ws.errors) {
                    sb.append("  ! ").append(err).append('\n');
                }
            }
            if (!res.scanErrors.isEmpty()) {
                sb.append("扫描告警:\n");
                for (String err : res.scanErrors) {
                    sb.append("  ! ").append(err).append('\n');
                }
            }
        }

        return sb.toString();
    }

    private static void appendStringSection(StringBuilder sb, Anonymizer anon, String title,
                                            List<String> list, ScanResult res) {
        if (list.isEmpty()) return;
        sb.append(title).append(" (").append(list.size()).append("):\n");
        for (String item : list) {
            sb.append("  - ").append(anon.mask(item)).append('\n');
        }
    }
}