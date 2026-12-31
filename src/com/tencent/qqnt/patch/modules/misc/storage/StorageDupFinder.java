package com.tencent.qqnt.patch.modules.misc.storage;

import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DupGroup;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DupPatternStat;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.FileEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ProgressCallback;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ScanResult;

import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

final class StorageDupFinder {

    static final int MAX_DUP_CANDIDATES = 250000;
    private static final int MAX_DUP_GROUPS_KEEP = 200;
    private static final int SMALL_FULL_HASH_LIMIT = 16 * 1024;
    private static final int PARTIAL_CHUNK_SIZE = 4 * 1024;
    private static final int HASH_BUF_SIZE = 16 * 1024;

    private static final Pattern PATTERN_PATH_UIN =
            Pattern.compile("(/(?:MobileQQ|databases)/)(\\d{5,12})(?=[/._-]|$)");
    private static final Pattern PATTERN_MONTH_DIR =
            Pattern.compile("/(?:20\\d{2}-(?:0[1-9]|1[0-2])|20\\d{2}(?:0[1-9]|1[0-2]))(?=/|$)");
    private static final Pattern PATTERN_DATE_DIR =
            Pattern.compile("/20\\d{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01])(?=/|$)");

    private StorageDupFinder() {}

    @SuppressWarnings("unchecked")
    static void addCandidate(HashMap<Long, Object> map, long size, FileEntry entry) {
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
    static void detect(HashMap<Long, Object> sizeMap, ScanResult result,
                       AtomicBoolean cancelled, ProgressCallback callback) {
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

        buckets.sort((a, b) -> Long.compare(
                b.get(0).size * (b.size() - 1),
                a.get(0).size * (a.size() - 1)
        ));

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
        PriorityQueue<DupGroup> topHeap = new PriorityQueue<>(
                MAX_DUP_GROUPS_KEEP + 1,
                Comparator.comparingLong(DupGroup::getWastedBytes)
        );

        for (ArrayList<FileEntry> bucket : buckets) {
            if (cancelled != null && cancelled.get()) break;
            long fSize = bucket.get(0).size;

            long now = System.currentTimeMillis();
            if (callback != null && now - lastProgressAt >= 180L) {
                lastProgressAt = now;
                callback.onProgress("检测重复文件 (" + processed + "/" + bucketFiles + ")...",
                        result.totalFiles, result.totalLogicalBytes, bucket.get(0).path);
            }

            if (fSize <= SMALL_FULL_HASH_LIMIT) {
                Map<String, List<FileEntry>> fullMap = new HashMap<>();
                for (FileEntry fe : bucket) {
                    if (cancelled != null && cancelled.get()) break;
                    processed++;
                    String hex = fullSha256(fe.path, fSize, sha256, buf, cancelled);
                    if (hex == null) {
                        result.dupHashErrors++;
                        continue;
                    }
                    putGroup(fullMap, hex, fe);
                }
                collectConfirmed(fullMap, fSize, result, patternMap, topHeap);
            } else {
                Map<String, List<FileEntry>> partialMap = new HashMap<>();
                for (FileEntry fe : bucket) {
                    if (cancelled != null && cancelled.get()) break;
                    String pHex = partialSha256(fe.path, fSize, sha256, buf);
                    if (pHex == null) {
                        processed++;
                        result.dupHashErrors++;
                        continue;
                    }
                    putGroup(partialMap, pHex, fe);
                }
                for (List<FileEntry> sub : partialMap.values()) {
                    if (cancelled != null && cancelled.get()) break;
                    if (sub.size() < 2) {
                        processed += sub.size();
                        continue;
                    }
                    Map<String, List<FileEntry>> fullMap = new HashMap<>();
                    for (FileEntry fe : sub) {
                        if (cancelled != null && cancelled.get()) break;
                        processed++;
                        String hex = fullSha256(fe.path, fSize, sha256, buf, cancelled);
                        if (hex == null) {
                            result.dupHashErrors++;
                            continue;
                        }
                        putGroup(fullMap, hex, fe);
                    }
                    collectConfirmed(fullMap, fSize, result, patternMap, topHeap);
                }
            }
        }

        result.dupGroups.addAll(topHeap);
        result.dupGroups.sort((a, b) -> Long.compare(b.getWastedBytes(), a.getWastedBytes()));
        result.dupPatterns.addAll(patternMap.values());
        result.dupPatterns.sort((a, b) -> Long.compare(b.wastedBytes, a.wastedBytes));
    }

    private static void putGroup(Map<String, List<FileEntry>> map, String key, FileEntry fe) {
        List<FileEntry> list = map.get(key);
        if (list == null) {
            list = new ArrayList<>(3);
            map.put(key, list);
        }
        list.add(fe);
    }

    private static void collectConfirmed(Map<String, List<FileEntry>> fullMap, long fSize,
                                         ScanResult result, Map<String, DupPatternStat> patternMap,
                                         PriorityQueue<DupGroup> topHeap) {
        for (Map.Entry<String, List<FileEntry>> e : fullMap.entrySet()) {
            List<FileEntry> files = e.getValue();
            if (files.size() < 2) continue;

            files.sort(Comparator.comparingLong(fe -> fe.mtimeMs));
            int extra = files.size() - 1;
            long wasted = fSize * extra;
            String pattern = buildDirPattern(files, result);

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

            DupGroup g = new DupGroup(e.getKey(), fSize, files, pattern);
            if (topHeap.size() < MAX_DUP_GROUPS_KEEP) {
                topHeap.offer(g);
            } else {
                DupGroup min = topHeap.peek();
                if (min != null && wasted > min.getWastedBytes()) {
                    topHeap.poll();
                    topHeap.offer(g);
                }
            }
        }
    }

    private static String partialSha256(String path, long expectedSize, MessageDigest md, byte[] buf) {
        File f = new File(path);
        if (!f.exists() || !f.isFile() || f.length() != expectedSize) return null;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            md.reset();
            readChunk(raf, 0L, PARTIAL_CHUNK_SIZE, md, buf);
            readChunk(raf, Math.max(0L, (expectedSize / 2L) - (PARTIAL_CHUNK_SIZE / 2L)), PARTIAL_CHUNK_SIZE, md, buf);
            readChunk(raf, Math.max(0L, expectedSize - PARTIAL_CHUNK_SIZE), PARTIAL_CHUNK_SIZE, md, buf);
            return toHex(md.digest());
        } catch (Throwable t) {
            return null;
        }
    }

    private static void readChunk(RandomAccessFile raf, long offset, int len,
                                  MessageDigest md, byte[] buf) throws Exception {
        raf.seek(offset);
        int rem = len;
        while (rem > 0) {
            int n = raf.read(buf, 0, Math.min(rem, buf.length));
            if (n <= 0) break;
            md.update(buf, 0, n);
            rem -= n;
        }
    }

    private static String fullSha256(String path, long expectedSize, MessageDigest md,
                                     byte[] buf, AtomicBoolean cancelled) {
        File f = new File(path);
        if (!f.exists() || !f.isFile() || f.length() != expectedSize) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            md.reset();
            long total = 0L;
            int n;
            while ((n = fis.read(buf)) > 0) {
                if (cancelled != null && cancelled.get()) return null;
                md.update(buf, 0, n);
                total += n;
            }
            return total == expectedSize ? toHex(md.digest()) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String buildDirPattern(List<FileEntry> files, ScanResult res) {
        String nInt = StorageModels.normalizePath(res.internalPath);
        String nExt = StorageModels.normalizePath(res.externalPath);
        String nPub = StorageModels.normalizePath(res.publicPath);

        TreeSet<String> unique = new TreeSet<>();
        for (FileEntry fe : files) {
            int slash = fe.normPath.lastIndexOf('/');
            String dir = slash > 0 ? fe.normPath.substring(0, slash) : fe.normPath;
            if (!nExt.isEmpty() && StorageModels.isPathMatch(dir, nExt)) {
                dir = "<EXT>" + dir.substring(nExt.length());
            } else if (!nInt.isEmpty() && StorageModels.isPathMatch(dir, nInt)) {
                dir = "<INT>" + dir.substring(nInt.length());
            } else if (!nPub.isEmpty() && StorageModels.isPathMatch(dir, nPub)) {
                dir = "<PUB>" + dir.substring(nPub.length());
            }
            dir = PATTERN_PATH_UIN.matcher(dir).replaceAll("$1<UIN>");
            dir = PATTERN_DATE_DIR.matcher(dir).replaceAll("/<DATE>");
            dir = PATTERN_MONTH_DIR.matcher(dir).replaceAll("/<MONTH>");
            unique.add(dir);
        }

        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (String p : unique) {
            if (i > 0) sb.append(" + ");
            if (i >= 3) {
                sb.append("...(").append(unique.size()).append("类目录)");
                break;
            }
            sb.append(p);
            i++;
        }
        return sb.toString();
    }

    private static String toHex(byte[] bytes) {
        final char[] digits = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = digits[v >>> 4];
            out[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(out);
    }
}