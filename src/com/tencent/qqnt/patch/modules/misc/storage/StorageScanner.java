package com.tencent.qqnt.patch.modules.misc.storage;

import android.content.Context;
import android.os.Build;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.text.TextUtils;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DirNode;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.FileEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.FileStat;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ProgressCallback;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ScanOptions;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ScanResult;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistSnapshot;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

final class StorageScanner {

    private static final int GUARANTEED_TREE_DEPTH = 5;
    private static final int MAX_TREE_DEPTH = 10;
    private static final int MAX_TREE_NODES = 30000;
    private static final int MAX_TOP_FILES = 50;
    private static final int MAX_TOP_DIRS = 60;

    private StorageScanner() {}

    static ScanResult runFullAnalysis(Context rawCtx, ScanOptions options,
                                      AtomicBoolean cancelled, ProgressCallback callback) {
        Context ctx = rawCtx != null ? rawCtx.getApplicationContext() : AppContext.get();
        ScanOptions opts = options != null ? options.copy() : new ScanOptions();
        ScanResult result = new ScanResult();
        result.options = opts;
        result.startedAtMs = System.currentTimeMillis();

        if (ctx == null) {
            result.scanErrors.add("Context 为空，无法开始扫描");
            return result;
        }

        result.pkgName = ctx.getPackageName();
        result.deviceInfo = Build.MANUFACTURER + " " + Build.MODEL
                + " | Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")";
        result.qqVersion = StorageModels.readPackageVersion(ctx, result.pkgName);
        result.currentUin = StorageModels.safeString(AppContext.getCurrentUin());

        emit(callback, "读取空间统计...", 0L, 0L, "");
        StorageOfficialReader.readOsAndDiskStats(ctx, result.official);
        StorageOfficialReader.readOfficialBdIfInitialized(ctx, result.official);
        if (cancelled(cancelled)) return finishCancelled(result);

        result.internalPath = StorageModels.resolveInternalRoot(ctx);
        result.externalPath = StorageModels.resolveExternalRoot(ctx);
        result.publicPath = StorageModels.resolvePublicTencentRoot();

        emit(callback, "读取 QQ 规则...", 0L, 0L, "");
        StorageOfficialReader.readWhitelistSnapshot(ctx, result.internalPath, result.whitelist);
        if (cancelled(cancelled)) return finishCancelled(result);

        TagTrieMatcher matcher = new TagTrieMatcher(
                result.internalPath, result.externalPath, result.publicPath, result.whitelist
        );

        long nowMs = System.currentTimeMillis();
        PriorityQueue<FileEntry> topHeap = new PriorityQueue<>(
                MAX_TOP_FILES + 1, Comparator.comparingLong(e -> e.size)
        );
        Set<String> seenHardlinks = new HashSet<>();
        HashMap<Long, Object> dupSizeMap = opts.detectDuplicates ? new HashMap<>() : null;
        int[] nodeCounter = new int[]{0};

        if (!TextUtils.isEmpty(result.internalPath)) {
            File d = new File(result.internalPath);
            if (d.exists() && d.isDirectory()) {
                result.internalRoot = scanRoot(d, "<INT>", false, matcher, result, nowMs,
                        topHeap, seenHardlinks, dupSizeMap, nodeCounter, opts, cancelled, callback);
            } else {
                result.scanErrors.add("内部目录不可用: " + result.internalPath);
            }
        }

        if (!cancelled(cancelled) && !TextUtils.isEmpty(result.externalPath)) {
            File d = new File(result.externalPath);
            if (d.exists() && d.isDirectory()) {
                result.externalRoot = scanRoot(d, "<EXT>", false, matcher, result, nowMs,
                        topHeap, seenHardlinks, dupSizeMap, nodeCounter, opts, cancelled, callback);
            } else {
                result.scanErrors.add("外部私有目录不可用: " + result.externalPath);
            }
        }

        if (!cancelled(cancelled) && opts.includePublicTencent && !TextUtils.isEmpty(result.publicPath)) {
            File pub = new File(result.publicPath);
            if (!pub.exists() || !pub.isDirectory()) {
                result.publicNote = "目录不存在";
            } else {
                String[] test = safeList(pub);
                if (test == null) {
                    result.publicNote = "无读取权限";
                } else {
                    result.publicReadable = true;
                    result.publicNote = "已扫描 (" + test.length + " 个顶层项)";
                    result.publicRoot = scanRoot(pub, "<PUB>", true, matcher, result, nowMs,
                            topHeap, seenHardlinks, dupSizeMap, nodeCounter, opts, cancelled, callback);
                }
            }
        } else if (!opts.includePublicTencent) {
            result.publicNote = "未勾选";
        }

        result.topFiles.addAll(topHeap);
        result.topFiles.sort((a, b) -> Long.compare(b.size, a.size));
        buildTopDirs(result);
        populateWhitelistSizes(result);

        if (!cancelled(cancelled) && opts.detectDuplicates && dupSizeMap != null) {
            StorageDupFinder.detect(dupSizeMap, result, cancelled, callback);
        }

        result.cancelled = cancelled(cancelled);
        result.durationMs = Math.max(0L, System.currentTimeMillis() - result.startedAtMs);
        emit(callback, result.cancelled ? "已取消" : "分析完成",
                result.totalFiles, result.totalLogicalBytes, "");
        return result;
    }

    private static DirNode scanRoot(
            File rootFile, String rootLabel, boolean isPublicRoot, TagTrieMatcher matcher,
            ScanResult result, long nowMs, PriorityQueue<FileEntry> topHeap,
            Set<String> seenHardlinks, HashMap<Long, Object> dupSizeMap, int[] nodeCounter,
            ScanOptions opts, AtomicBoolean cancelled, ProgressCallback callback
    ) {
        String rootPath = rootFile.getAbsolutePath();
        String rootNorm = StorageModels.normalizePath(rootPath);
        DirNode rootNode = new DirNode(rootLabel, rootPath, rootNorm, rootLabel, 0, null);
        TagHit rootHit = matcher.match(rootNorm, isPublicRoot);
        rootNode.tagType = rootHit.tagType;
        rootNode.tagLabel = rootHit.tagLabel;
        result.nodeByNormPath.put(rootNorm, rootNode);
        nodeCounter[0]++;

        Deque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[]{rootFile, rootNode, Integer.valueOf(0)});
        long lastProgressAt = 0L;

        while (!stack.isEmpty() && !cancelled(cancelled)) {
            Object[] frame = stack.pop();
            File curDir = (File) frame[0];
            DirNode attachNode = (DirNode) frame[1];
            int realDepth = ((Integer) frame[2]).intValue();

            String[] names = safeList(curDir);
            if (names == null) {
                result.unreadableCount++;
                continue;
            }

            long nowTick = System.currentTimeMillis();
            if (nowTick - lastProgressAt >= 180L) {
                lastProgressAt = nowTick;
                emit(callback, "扫描目录 " + rootLabel + "...",
                        result.totalFiles, result.totalLogicalBytes, curDir.getAbsolutePath());
            }

            boolean parentIsFanout = isFanoutDir(attachNode.normPath);

            for (String name : names) {
                if (cancelled(cancelled)) break;
                if (name == null || name.isEmpty()) continue;

                File child = new File(curDir, name);
                String childPath = child.getAbsolutePath();
                FileStat st = lstatSafe(child, childPath);
                if (st == null) {
                    result.unreadableCount++;
                    continue;
                }
                if (st.isSymlink) {
                    result.symlinkSkipped++;
                    continue;
                }

                if (st.isDir) {
                    result.totalDirs++;
                    DirNode nextAttach = attachNode;
                    boolean guaranteed = realDepth < GUARANTEED_TREE_DEPTH;
                    boolean withinBudget = realDepth < MAX_TREE_DEPTH && !parentIsFanout && nodeCounter[0] < MAX_TREE_NODES;
                    if (attachNode.depth == realDepth && (guaranteed || withinBudget)) {
                        String childNorm = attachNode.normPath + "/" + name;
                        DirNode childNode = attachNode.getOrCreateChild(name, childPath, childNorm);
                        TagHit hit = matcher.match(childNorm, isPublicRoot);
                        childNode.tagType = hit.tagType;
                        childNode.tagLabel = hit.tagLabel;
                        result.nodeByNormPath.put(childNorm, childNode);
                        nodeCounter[0]++;
                        nextAttach = childNode;
                    } else {
                        attachNode.foldedChildren = true;
                        if (nodeCounter[0] >= MAX_TREE_NODES) result.nodeCapHitCount++;
                    }
                    for (DirNode up = attachNode; up != null; up = up.parent) {
                        up.dirCount++;
                    }
                    stack.push(new Object[]{child, nextAttach, Integer.valueOf(realDepth + 1)});
                } else if (st.isFile) {
                    if (st.nlink > 1 && st.ino > 0) {
                        if (!seenHardlinks.add(st.dev + ":" + st.ino)) {
                            result.hardlinkDeduped++;
                            continue;
                        }
                    }

                    long fSize = Math.max(0L, st.size);
                    long fAlloc = st.allocBytes >= 0L ? st.allocBytes : fSize;
                    int ageIdx = computeAgeBucket(nowMs, st.mtimeMs);
                    String childNorm = StorageModels.normalizePath(childPath);

                    // 折叠目录或含单文件白名单时，直接按完整真实路径匹配 Trie，避免标签误算
                    TagHit tagHit = (attachNode.foldedChildren || matcher.hasExactFileRuleIn(attachNode.normPath))
                            ? matcher.match(childNorm, isPublicRoot)
                            : new TagHit(attachNode.tagType, attachNode.tagLabel);

                    result.totalFiles++;
                    result.totalLogicalBytes += fSize;
                    result.totalAllocBytes += fAlloc;
                    result.tagBytes[tagHit.tagType] += fSize;
                    result.tagFiles[tagHit.tagType]++;
                    result.ageBytes[ageIdx] += fSize;
                    result.ageFiles[ageIdx]++;

                    String ext = extractExtension(name);
                    long[] ev = result.extStats.get(ext);
                    if (ev == null) {
                        ev = new long[2];
                        result.extStats.put(ext, ev);
                    }
                    ev[0] += fSize;
                    ev[1]++;

                    attachNode.selfBytes += fSize;
                    attachNode.directFileCount++;
                    for (DirNode up = attachNode; up != null; up = up.parent) {
                        up.totalBytes += fSize;
                        up.allocBytes += fAlloc;
                        up.fileCount++;
                        up.ageBytes[ageIdx] += fSize;
                        up.ageFiles[ageIdx]++;
                    }

                    if (fSize > 0L) {
                        if (topHeap.size() < MAX_TOP_FILES) {
                            topHeap.offer(new FileEntry(childPath, childNorm, fSize, fAlloc, st.mtimeMs, rootLabel, tagHit.tagLabel));
                        } else if (fSize > topHeap.peek().size) {
                            topHeap.poll();
                            topHeap.offer(new FileEntry(childPath, childNorm, fSize, fAlloc, st.mtimeMs, rootLabel, tagHit.tagLabel));
                        }
                    }

                    if (dupSizeMap != null && fSize >= opts.minDupBytes) {
                        if (tagHit.tagType == StorageModels.TAG_CORE || tagHit.tagType == StorageModels.TAG_USER_PROTECT) {
                            result.dupSkippedCoreCount++;
                        } else if (result.dupCandidatesCount >= StorageDupFinder.MAX_DUP_CANDIDATES) {
                            result.dupScanTruncated = true;
                        } else {
                            StorageDupFinder.addCandidate(dupSizeMap, fSize,
                                    new FileEntry(childPath, childNorm, fSize, fAlloc, st.mtimeMs, rootLabel, tagHit.tagLabel));
                            result.dupCandidatesCount++;
                        }
                    }
                }
            }
        }
        return rootNode;
    }

    /**
     * 防止高碎文件业务目录抢光 DirNode 节点预算
     */
    private static boolean isFanoutDir(String normPath) {
        return normPath.endsWith("/vas_material_folder/bubble_dir")
                || normPath.endsWith("/vas_material_folder/pendant")
                || normPath.endsWith("/vas_material_folder/namePlate_dir")
                || normPath.endsWith("/chatpic/chatraw")
                || normPath.endsWith("/chatpic/chatimg")
                || normPath.endsWith("/chatpic/chatthumb")
                || normPath.endsWith("/MobileQQ/head/_hd")
                || normPath.endsWith("/.configfs/pb_log/group");
    }

    private static void buildTopDirs(ScanResult result) {
        List<DirNode> bySelf = new ArrayList<>();
        List<DirNode> byTotal = new ArrayList<>();
        for (DirNode n : result.nodeByNormPath.values()) {
            if (n.selfBytes > 0L) bySelf.add(n);
            if (n.depth >= 2 && n.totalBytes > 0L) byTotal.add(n);
        }
        bySelf.sort((a, b) -> Long.compare(b.selfBytes, a.selfBytes));
        byTotal.sort((a, b) -> Long.compare(b.totalBytes, a.totalBytes));
        for (int i = 0; i < Math.min(MAX_TOP_DIRS, bySelf.size()); i++) result.topDirsBySelf.add(bySelf.get(i));
        for (int i = 0; i < Math.min(MAX_TOP_DIRS, byTotal.size()); i++) result.topDirsByTotal.add(byTotal.get(i));
    }

    private static void populateWhitelistSizes(ScanResult result) {
        for (WhitelistEntry entry : result.whitelist.entries) {
            if (entry.isPlaceholder) {
                entry.matchedState = "占位符";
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

    static List<FileEntry> listDirectFiles(DirNode dirNode, int maxCount) {
        List<FileEntry> out = new ArrayList<>();
        if (dirNode == null) return out;
        File dir = new File(dirNode.path);
        String[] names = safeList(dir);
        if (names == null) return out;
        for (String name : names) {
            File f = new File(dir, name);
            FileStat st = lstatSafe(f, f.getAbsolutePath());
            if (st == null || st.isSymlink || !st.isFile) continue;
            out.add(new FileEntry(f.getAbsolutePath(), StorageModels.normalizePath(f.getAbsolutePath()),
                    st.size, st.allocBytes, st.mtimeMs, dirNode.rootLabel, dirNode.tagLabel));
        }
        out.sort((a, b) -> Long.compare(b.size, a.size));
        return out.size() > maxCount ? new ArrayList<>(out.subList(0, maxCount)) : out;
    }

    /**
     * 只读读取文件前 maxBytes 字节的 Hex + ASCII 预览，用于无 Root 环境下核查未知大文件
     */
    static String readFileHeadPreview(String path, String intPath, String extPath, String pubPath, int maxBytes) {
        String norm = StorageModels.normalizePath(path);
        String nInt = StorageModels.normalizePath(intPath);
        String nExt = StorageModels.normalizePath(extPath);
        String nPub = StorageModels.normalizePath(pubPath);
        boolean allowed = StorageModels.isInsidePrivateRoot(norm, nInt, nExt)
                || (!nPub.isEmpty() && StorageModels.isPathMatch(norm, nPub));
        if (!allowed) {
            return "路径不在 QQ 目录范围内，拒绝预览。";
        }
        File f = new File(path);
        FileStat st = lstatSafe(f, path);
        if (st == null || !st.isFile || st.isSymlink) {
            return "文件不存在、不可读或为符号链接。";
        }

        int readCap = Math.max(16, Math.min(512, maxBytes));
        byte[] buf = new byte[readCap];
        int readLen;
        try (FileInputStream fis = new FileInputStream(f)) {
            readLen = fis.read(buf);
        } catch (Throwable t) {
            return "读取失败: " + t.getClass().getSimpleName() + ": " + StorageModels.safeString(t.getMessage());
        }

        StringBuilder sb = new StringBuilder();
        sb.append("大小: ").append(StorageModels.formatBytes(st.size)).append(" (").append(st.size).append(" B)\n");
        sb.append("修改时间: ").append(StorageModels.formatDate(st.mtimeMs)).append('\n');
        sb.append("路径: ").append(path).append("\n\n");
        if (readLen <= 0) {
            sb.append("(空文件)");
            return sb.toString();
        }
        sb.append("前 ").append(readLen).append(" 字节 (Hex | ASCII):\n");
        for (int off = 0; off < readLen; off += 8) {
            sb.append(String.format(Locale.US, "%04X: ", off));
            StringBuilder ascii = new StringBuilder();
            for (int j = 0; j < 8; j++) {
                int idx = off + j;
                if (idx < readLen) {
                    int b = buf[idx] & 0xFF;
                    sb.append(String.format(Locale.US, "%02X ", b));
                    ascii.append(b >= 32 && b < 127 ? (char) b : '.');
                } else {
                    sb.append("   ");
                }
            }
            sb.append("| ").append(ascii).append('\n');
        }
        return sb.toString();
    }

    static FileStat lstatSafe(File file, String path) {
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
            } catch (Throwable ignored) {}
        }
        try {
            if (!file.exists()) return null;
            FileStat out = new FileStat();
            out.isDir = file.isDirectory();
            out.isFile = file.isFile();
            out.size = out.isFile ? file.length() : 0L;
            out.allocBytes = out.size;
            out.mtimeMs = file.lastModified();
            out.nlink = 1L;
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    static String[] safeList(File dir) {
        try {
            return dir.list();
        } catch (Throwable t) {
            return null;
        }
    }

    private static ScanResult finishCancelled(ScanResult r) {
        r.cancelled = true;
        r.durationMs = Math.max(0L, System.currentTimeMillis() - r.startedAtMs);
        return r;
    }

    private static boolean cancelled(AtomicBoolean flag) {
        return flag != null && flag.get();
    }

    private static void emit(ProgressCallback cb, String phase, long files, long bytes, String path) {
        if (cb != null) cb.onProgress(phase, files, bytes, path);
    }

    private static int computeAgeBucket(long nowMs, long mtimeMs) {
        if (mtimeMs <= 0L || mtimeMs >= nowMs) return 0;
        long days = (nowMs - mtimeMs) / StorageModels.DAY_MS;
        if (days <= 7L) return 0;
        if (days <= 30L) return 1;
        if (days <= 90L) return 2;
        if (days <= 180L) return 3;
        return 4;
    }

    private static String extractExtension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot >= name.length() - 1) return "无后缀";
        String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (ext.length() > 10) return "无后缀或哈希";
        for (int i = 0; i < ext.length(); i++) {
            char c = ext.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) return "无后缀或哈希";
        }
        return "." + ext;
    }

    private static final class TagHit {
        final int tagType;
        final String tagLabel;

        TagHit(int tagType, String tagLabel) {
            this.tagType = tagType;
            this.tagLabel = tagLabel;
        }
    }

    private static final class TrieNode {
        Map<String, TrieNode> kids;
        TagHit hit;
    }

    /**
     * 按路径段 Trie 实现 O(depth) 精准标签判定
     */
    private static final class TagTrieMatcher {
        private final TrieNode root = new TrieNode();
        private final Set<String> exactRuleParents = new HashSet<>();
        private final String publicNorm;

        TagTrieMatcher(String intPath, String extPath, String pubPath, WhitelistSnapshot ws) {
            String nInt = StorageModels.normalizePath(intPath);
            String nExt = StorageModels.normalizePath(extPath);
            this.publicNorm = StorageModels.normalizePath(pubPath);

            if (!nInt.isEmpty()) {
                for (String rel : StorageModels.USER_PROTECT_REL_INT) {
                    insert(nInt + rel, StorageModels.TAG_USER_PROTECT, "USER_PROTECT");
                }
                for (String rel : StorageModels.CORE_REL_INT) {
                    insert(nInt + rel, StorageModels.TAG_CORE, "CORE");
                }
                for (String rel : StorageModels.SYS_CACHE_REL_INT) {
                    insert(nInt + rel, StorageModels.TAG_SYS_CACHE, "SYS_CACHE");
                }
            }
            if (!nExt.isEmpty()) {
                for (String rel : StorageModels.SYS_CACHE_REL_EXT) {
                    insert(nExt + rel, StorageModels.TAG_SYS_CACHE, "SYS_CACHE");
                }
            }

            for (WhitelistEntry e : ws.entries) {
                if (e.isPlaceholder || e.isDeleteWhiteList || e.normPath.isEmpty()) continue;
                if (e.tagType == StorageModels.TAG_WL_LOCAL || e.tagType == StorageModels.TAG_WL_CLOUD) {
                    insert(e.normPath, e.tagType, e.source);
                    File probe = new File(e.rawPath);
                    if (probe.exists() && probe.isFile()) {
                        int slash = e.normPath.lastIndexOf('/');
                        if (slash > 0) exactRuleParents.add(e.normPath.substring(0, slash));
                    }
                }
            }
        }

        private void insert(String normPath, int tagType, String label) {
            TrieNode cur = root;
            String[] segs = normPath.split("/");
            for (String s : segs) {
                if (s.isEmpty()) continue;
                if (cur.kids == null) cur.kids = new HashMap<>();
                TrieNode next = cur.kids.get(s);
                if (next == null) {
                    next = new TrieNode();
                    cur.kids.put(s, next);
                }
                cur = next;
            }
            // 高优先级标签 (数值更小: USER_PROTECT < CORE < SYS_CACHE < WL_LOCAL < WL_CLOUD) 不被覆盖
            if (cur.hit == null || tagType < cur.hit.tagType) {
                cur.hit = new TagHit(tagType, label);
            }
        }

        boolean hasExactFileRuleIn(String dirNorm) {
            return exactRuleParents.contains(dirNorm);
        }

        TagHit match(String normPath, boolean isPublicRoot) {
            TrieNode cur = root;
            TagHit bestHard = null;
            TagHit bestWl = null;
            String[] segs = normPath.split("/");
            for (String s : segs) {
                if (s.isEmpty()) continue;
                if (cur.kids == null) break;
                cur = cur.kids.get(s);
                if (cur == null) break;
                if (cur.hit != null) {
                    if (cur.hit.tagType <= StorageModels.TAG_SYS_CACHE) {
                        if (bestHard == null || cur.hit.tagType < bestHard.tagType) {
                            bestHard = cur.hit;
                        }
                    } else {
                        bestWl = cur.hit;
                    }
                }
            }
            if (bestHard != null) return bestHard;
            if (bestWl != null) return bestWl;
            if (isPublicRoot || (!publicNorm.isEmpty() && StorageModels.isPathMatch(normPath, publicNorm))) {
                return new TagHit(StorageModels.TAG_PUBLIC, "PUBLIC");
            }
            return new TagHit(StorageModels.TAG_UNPROTECTED, "UNPROTECTED");
        }
    }
}