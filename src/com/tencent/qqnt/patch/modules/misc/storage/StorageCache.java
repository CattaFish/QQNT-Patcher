package com.tencent.qqnt.patch.modules.misc.storage;

import android.content.Context;

import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DirNode;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DupGroup;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DupPatternStat;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.FileEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.OfficialStats;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ScanOptions;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ScanResult;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistSnapshot;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.StorageHelper;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

final class StorageCache {

    private static final String TAG = StorageModels.TAG;
    private static final String CACHE_FILE_NAME = "last_scan_cache.bin";
    private static final int MAGIC = 0x5A5A5343; // ZZSC
    private static final int VERSION = 1;
    private static final int MAX_STRING_BYTES = 4 * 1024 * 1024;
    private static final int MAX_COLLECTION_SIZE = 500000;

    private StorageCache() {}

    static void saveToDisk(Context ctx, ScanResult res) {
        if (ctx == null || res == null) return;
        File dir = StorageHelper.getZzzSubDir(ctx, "storage_scan");
        if (dir == null || (!dir.exists() && !dir.mkdirs())) {
            PLog.w(TAG, "无法创建存储缓存目录");
            return;
        }
        File target = new File(dir, CACHE_FILE_NAME);
        File tmp = new File(dir, CACHE_FILE_NAME + ".tmp");
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new GZIPOutputStream(new FileOutputStream(tmp, false))))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            writeScanResult(out, res);
            out.flush();
        } catch (Throwable t) {
            PLog.w(TAG, "写入扫描缓存失败: " + t.getMessage());
            try {
                if (tmp.exists()) tmp.delete();
            } catch (Throwable ignored) {}
            return;
        }
        try {
            if (target.exists() && !target.delete()) {
                PLog.w(TAG, "删除旧缓存文件失败");
            }
            if (!tmp.renameTo(target)) {
                PLog.w(TAG, "重命名扫描缓存文件失败");
            }
        } catch (Throwable t) {
            PLog.w(TAG, "替换扫描缓存失败: " + t.getMessage());
        }
    }

    static ScanResult loadFromDisk(Context ctx) {
        if (ctx == null) return null;
        File dir = StorageHelper.getZzzSubDir(ctx, "storage_scan", false);
        if (dir == null) return null;
        File target = new File(dir, CACHE_FILE_NAME);
        if (!target.exists() || !target.isFile() || target.length() <= 8L) return null;

        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new GZIPInputStream(new FileInputStream(target))))) {
            int magic = in.readInt();
            int ver = in.readInt();
            if (magic != MAGIC || ver != VERSION) {
                deleteQuietly(target);
                return null;
            }
            ScanResult res = readScanResult(in);
            if (res.pkgName != null && !res.pkgName.isEmpty()
                    && !res.pkgName.equals(ctx.getPackageName())) {
                return null;
            }
            StorageScanner.buildTopDirs(res);
            return res;
        } catch (Throwable t) {
            PLog.w(TAG, "读取扫描缓存失败，已忽略: " + t.getMessage());
            deleteQuietly(target);
            return null;
        }
    }

    private static void writeScanResult(DataOutputStream out, ScanResult r) throws IOException {
        out.writeLong(r.startedAtMs);
        out.writeLong(r.durationMs);
        out.writeBoolean(r.cancelled);
        writeStr(out, r.pkgName);
        writeStr(out, r.deviceInfo);
        writeStr(out, r.qqVersion);
        writeStr(out, r.currentUin);

        ScanOptions opts = r.options != null ? r.options : new ScanOptions();
        out.writeBoolean(opts.includePublicTencent);
        out.writeBoolean(opts.detectDuplicates);
        out.writeLong(opts.minDupBytes);
        out.writeBoolean(opts.anonymizeExport);

        writeStr(out, r.internalPath);
        writeStr(out, r.externalPath);
        writeStr(out, r.publicPath);

        writeOfficialStats(out, r.official);
        writeWhitelist(out, r.whitelist);

        writeDirTree(out, r.internalRoot);
        writeDirTree(out, r.externalRoot);
        writeDirTree(out, r.publicRoot);
        out.writeBoolean(r.publicReadable);
        writeStr(out, r.publicNote);

        out.writeLong(r.totalFiles);
        out.writeLong(r.totalDirs);
        out.writeLong(r.totalLogicalBytes);
        out.writeLong(r.totalAllocBytes);
        out.writeLong(r.symlinkSkipped);
        out.writeLong(r.hardlinkDeduped);
        out.writeLong(r.unreadableCount);
        out.writeLong(r.nodeCapHitCount);

        writeLongArray(out, r.tagBytes);
        writeLongArray(out, r.tagFiles);
        writeLongArray(out, r.ageBytes);
        writeLongArray(out, r.ageFiles);

        out.writeInt(r.extStats.size());
        for (Map.Entry<String, long[]> e : r.extStats.entrySet()) {
            writeStr(out, e.getKey());
            long[] v = e.getValue();
            out.writeLong(v != null && v.length > 0 ? v[0] : 0L);
            out.writeLong(v != null && v.length > 1 ? v[1] : 0L);
        }

        out.writeInt(r.topFiles.size());
        for (FileEntry fe : r.topFiles) writeFileEntry(out, fe);

        out.writeBoolean(r.dupScanTruncated);
        out.writeLong(r.dupCandidatesCount);
        out.writeLong(r.dupSkippedCoreCount);
        out.writeLong(r.dupHashErrors);
        out.writeLong(r.dupGroupCount);
        out.writeLong(r.dupExtraFiles);
        out.writeLong(r.dupWastedBytes);

        out.writeInt(r.dupGroups.size());
        for (DupGroup g : r.dupGroups) {
            writeStr(out, g.hashHex);
            out.writeLong(g.fileSize);
            writeStr(out, g.dirPattern);
            out.writeInt(g.files.size());
            for (FileEntry fe : g.files) writeFileEntry(out, fe);
        }

        out.writeInt(r.dupPatterns.size());
        for (DupPatternStat ps : r.dupPatterns) {
            writeStr(out, ps.pattern);
            out.writeInt(ps.groupCount);
            out.writeLong(ps.extraFileCount);
            out.writeLong(ps.wastedBytes);
        }

        writeStrList(out, r.scanErrors);
    }

    private static ScanResult readScanResult(DataInputStream in) throws IOException {
        ScanResult r = new ScanResult();
        r.startedAtMs = in.readLong();
        r.durationMs = in.readLong();
        r.cancelled = in.readBoolean();
        r.pkgName = readStrNonNull(in);
        r.deviceInfo = readStrNonNull(in);
        r.qqVersion = readStrNonNull(in);
        r.currentUin = readStrNonNull(in);

        ScanOptions opts = new ScanOptions();
        opts.includePublicTencent = in.readBoolean();
        opts.detectDuplicates = in.readBoolean();
        opts.minDupBytes = in.readLong();
        opts.anonymizeExport = in.readBoolean();
        r.options = opts;

        r.internalPath = readStrNonNull(in);
        r.externalPath = readStrNonNull(in);
        r.publicPath = readStrNonNull(in);

        readOfficialStats(in, r.official);
        readWhitelist(in, r.whitelist);

        r.internalRoot = readDirTree(in, null, r);
        r.externalRoot = readDirTree(in, null, r);
        r.publicRoot = readDirTree(in, null, r);
        r.publicReadable = in.readBoolean();
        r.publicNote = readStrNonNull(in);

        r.totalFiles = in.readLong();
        r.totalDirs = in.readLong();
        r.totalLogicalBytes = in.readLong();
        r.totalAllocBytes = in.readLong();
        r.symlinkSkipped = in.readLong();
        r.hardlinkDeduped = in.readLong();
        r.unreadableCount = in.readLong();
        r.nodeCapHitCount = in.readLong();

        readLongArray(in, r.tagBytes);
        readLongArray(in, r.tagFiles);
        readLongArray(in, r.ageBytes);
        readLongArray(in, r.ageFiles);

        int extSize = readSafeCount(in);
        for (int i = 0; i < extSize; i++) {
            String key = readStrNonNull(in);
            long b = in.readLong();
            long c = in.readLong();
            r.extStats.put(key, new long[]{b, c});
        }

        int topCount = readSafeCount(in);
        for (int i = 0; i < topCount; i++) {
            r.topFiles.add(readFileEntry(in));
        }

        r.dupScanTruncated = in.readBoolean();
        r.dupCandidatesCount = in.readLong();
        r.dupSkippedCoreCount = in.readLong();
        r.dupHashErrors = in.readLong();
        r.dupGroupCount = in.readLong();
        r.dupExtraFiles = in.readLong();
        r.dupWastedBytes = in.readLong();

        int grpCount = readSafeCount(in);
        for (int i = 0; i < grpCount; i++) {
            String hash = readStrNonNull(in);
            long fSize = in.readLong();
            String pattern = readStrNonNull(in);
            int fileCnt = readSafeCount(in);
            List<FileEntry> files = new ArrayList<>(fileCnt);
            for (int j = 0; j < fileCnt; j++) files.add(readFileEntry(in));
            r.dupGroups.add(new DupGroup(hash, fSize, files, pattern));
        }

        int patCount = readSafeCount(in);
        for (int i = 0; i < patCount; i++) {
            DupPatternStat ps = new DupPatternStat(readStrNonNull(in));
            ps.groupCount = in.readInt();
            ps.extraFileCount = in.readLong();
            ps.wastedBytes = in.readLong();
            r.dupPatterns.add(ps);
        }

        readStrList(in, r.scanErrors);
        return r;
    }

    private static void writeOfficialStats(DataOutputStream out, OfficialStats o) throws IOException {
        out.writeBoolean(o.osStatsOk);
        out.writeLong(o.osAppBytes);
        out.writeLong(o.osDataBytes);
        out.writeLong(o.osCacheBytes);
        writeStr(out, o.osError);
        out.writeLong(o.diskTotalBytes);
        out.writeLong(o.diskFreeBytes);
        out.writeBoolean(o.bdInitialized);
        out.writeBoolean(o.bdParsedByToString);
        out.writeLong(o.bdDeviceTotal);
        out.writeLong(o.bdDeviceAvail);
        out.writeLong(o.bdQqTotal);
        out.writeLong(o.bdAppSize);
        out.writeLong(o.bdChatRecord);
        out.writeLong(o.bdChatFile);
        out.writeLong(o.bdChatText);
        out.writeLong(o.bdChatAndFile);
        out.writeLong(o.bdZootopia);
        out.writeLong(o.bdMinigame);
        out.writeLong(o.bdCache);
        out.writeLong(o.bdOtherData);
        writeStr(out, o.bdRaw);
        writeStr(out, o.bdNote);
    }

    private static void readOfficialStats(DataInputStream in, OfficialStats o) throws IOException {
        o.osStatsOk = in.readBoolean();
        o.osAppBytes = in.readLong();
        o.osDataBytes = in.readLong();
        o.osCacheBytes = in.readLong();
        o.osError = readStrNonNull(in);
        o.diskTotalBytes = in.readLong();
        o.diskFreeBytes = in.readLong();
        o.bdInitialized = in.readBoolean();
        o.bdParsedByToString = in.readBoolean();
        o.bdDeviceTotal = in.readLong();
        o.bdDeviceAvail = in.readLong();
        o.bdQqTotal = in.readLong();
        o.bdAppSize = in.readLong();
        o.bdChatRecord = in.readLong();
        o.bdChatFile = in.readLong();
        o.bdChatText = in.readLong();
        o.bdChatAndFile = in.readLong();
        o.bdZootopia = in.readLong();
        o.bdMinigame = in.readLong();
        o.bdCache = in.readLong();
        o.bdOtherData = in.readLong();
        o.bdRaw = readStrNonNull(in);
        o.bdNote = readStrNonNull(in);
    }

    private static void writeWhitelist(DataOutputStream out, WhitelistSnapshot w) throws IOException {
        out.writeBoolean(w.cleanUpThoroughSwitch);
        out.writeBoolean(w.switchReadOk);
        out.writeBoolean(w.cloudConfigReadOk);
        out.writeInt(w.localToolClassCount);
        out.writeInt(w.localToolLoadedCount);
        out.writeInt(w.cloudRestartInterval);
        out.writeInt(w.entries.size());
        for (WhitelistEntry e : w.entries) {
            writeStr(out, e.source);
            writeStr(out, e.rawPath);
            writeStr(out, e.normPath);
            out.writeInt(e.tagType);
            out.writeBoolean(e.isPlaceholder);
            out.writeBoolean(e.isDeleteWhiteList);
            out.writeLong(e.matchedSize);
            writeStr(out, e.matchedState);
        }
        writeStrList(out, w.cloudDeleteList);
        writeStrList(out, w.cloudRecoveryList);
        writeStrList(out, w.cloudReportChildList);
        writeStrList(out, w.cloudReportAllFileList);
        writeStrList(out, w.errors);
    }

    private static void readWhitelist(DataInputStream in, WhitelistSnapshot w) throws IOException {
        w.cleanUpThoroughSwitch = in.readBoolean();
        w.switchReadOk = in.readBoolean();
        w.cloudConfigReadOk = in.readBoolean();
        w.localToolClassCount = in.readInt();
        w.localToolLoadedCount = in.readInt();
        w.cloudRestartInterval = in.readInt();
        int cnt = readSafeCount(in);
        for (int i = 0; i < cnt; i++) {
            WhitelistEntry e = new WhitelistEntry(
                    readStrNonNull(in),
                    readStrNonNull(in),
                    readStrNonNull(in),
                    in.readInt(),
                    in.readBoolean(),
                    in.readBoolean()
            );
            e.matchedSize = in.readLong();
            e.matchedState = readStrNonNull(in);
            w.entries.add(e);
        }
        readStrList(in, w.cloudDeleteList);
        readStrList(in, w.cloudRecoveryList);
        readStrList(in, w.cloudReportChildList);
        readStrList(in, w.cloudReportAllFileList);
        readStrList(in, w.errors);
    }

    private static void writeDirTree(DataOutputStream out, DirNode node) throws IOException {
        if (node == null) {
            out.writeBoolean(false);
            return;
        }
        out.writeBoolean(true);
        writeStr(out, node.name);
        writeStr(out, node.path);
        writeStr(out, node.normPath);
        writeStr(out, node.rootLabel);
        out.writeInt(node.depth);
        out.writeLong(node.totalBytes);
        out.writeLong(node.allocBytes);
        out.writeLong(node.selfBytes);
        out.writeLong(node.fileCount);
        out.writeLong(node.directFileCount);
        out.writeLong(node.dirCount);
        for (int i = 0; i < 5; i++) out.writeLong(node.ageBytes[i]);
        for (int i = 0; i < 5; i++) out.writeLong(node.ageFiles[i]);
        out.writeBoolean(node.foldedChildren);
        out.writeInt(node.tagType);
        writeStr(out, node.tagLabel);

        int childCount = node.children == null ? 0 : node.children.size();
        out.writeInt(childCount);
        if (childCount > 0) {
            for (DirNode child : node.children.values()) {
                writeDirTree(out, child);
            }
        }
    }

    private static DirNode readDirTree(DataInputStream in, DirNode parent, ScanResult res) throws IOException {
        if (!in.readBoolean()) return null;
        String name = readStrNonNull(in);
        String path = readStrNonNull(in);
        String normPath = readStrNonNull(in);
        String rootLabel = readStrNonNull(in);
        int depth = in.readInt();

        DirNode node = new DirNode(name, path, normPath, rootLabel, depth, parent);
        node.totalBytes = in.readLong();
        node.allocBytes = in.readLong();
        node.selfBytes = in.readLong();
        node.fileCount = in.readLong();
        node.directFileCount = in.readLong();
        node.dirCount = in.readLong();
        for (int i = 0; i < 5; i++) node.ageBytes[i] = in.readLong();
        for (int i = 0; i < 5; i++) node.ageFiles[i] = in.readLong();
        node.foldedChildren = in.readBoolean();
        node.tagType = in.readInt();
        node.tagLabel = readStrNonNull(in);

        res.nodeByNormPath.put(node.normPath, node);

        int childCount = readSafeCount(in);
        if (childCount > 0) {
            node.children = new HashMap<>(childCount);
            for (int i = 0; i < childCount; i++) {
                DirNode child = readDirTree(in, node, res);
                if (child != null) node.children.put(child.name, child);
            }
        }
        return node;
    }

    private static void writeFileEntry(DataOutputStream out, FileEntry fe) throws IOException {
        writeStr(out, fe.path);
        writeStr(out, fe.normPath);
        out.writeLong(fe.size);
        out.writeLong(fe.allocBytes);
        out.writeLong(fe.mtimeMs);
        writeStr(out, fe.rootLabel);
        writeStr(out, fe.tagLabel);
    }

    private static FileEntry readFileEntry(DataInputStream in) throws IOException {
        return new FileEntry(
                readStrNonNull(in),
                readStrNonNull(in),
                in.readLong(),
                in.readLong(),
                in.readLong(),
                readStrNonNull(in),
                readStrNonNull(in)
        );
    }

    private static void writeLongArray(DataOutputStream out, long[] arr) throws IOException {
        out.writeInt(arr.length);
        for (long v : arr) out.writeLong(v);
    }

    private static void readLongArray(DataInputStream in, long[] dst) throws IOException {
        int len = readSafeCount(in);
        for (int i = 0; i < len; i++) {
            long v = in.readLong();
            if (i < dst.length) dst[i] = v;
        }
    }

    private static void writeStrList(DataOutputStream out, List<String> list) throws IOException {
        out.writeInt(list.size());
        for (String s : list) writeStr(out, s);
    }

    private static void readStrList(DataInputStream in, List<String> out) throws IOException {
        int cnt = readSafeCount(in);
        for (int i = 0; i < cnt; i++) out.add(readStrNonNull(in));
    }

    private static void writeStr(DataOutputStream out, String s) throws IOException {
        if (s == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        if (bytes.length > 0) out.write(bytes);
    }

    private static String readStrNonNull(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0) return "";
        if (len > MAX_STRING_BYTES) throw new IOException("字符串长度超限: " + len);
        if (len == 0) return "";
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static int readSafeCount(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > MAX_COLLECTION_SIZE) {
            throw new IOException("集合长度非法: " + n);
        }
        return n;
    }

    private static void deleteQuietly(File f) {
        try {
            if (f != null && f.exists()) f.delete();
        } catch (Throwable ignored) {}
    }
}