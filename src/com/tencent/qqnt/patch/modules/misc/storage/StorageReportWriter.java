package com.tencent.qqnt.patch.modules.misc.storage;

import android.content.Context;
import android.text.TextUtils;

import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DirNode;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DupGroup;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.DupPatternStat;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.FileEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.OfficialStats;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.ScanResult;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistEntry;
import com.tencent.qqnt.patch.modules.misc.storage.StorageModels.WhitelistSnapshot;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.StorageHelper;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class StorageReportWriter {

    private static final int MAX_EXT_REPORT = 20;
    private static final int MAX_REPORT_DUP_GROUPS = 50;

    private static final Pattern PATTERN_PATH_UIN =
            Pattern.compile("(/(?:MobileQQ|databases|cdn)/)(\\d{5,12})(?=[/._-]|$)");
    private static final Pattern PATTERN_FILE_UIN =
            Pattern.compile("(slowtable_|nt_qq_|uin_)(\\d{5,12})(?=[/._-]|$)");

    private StorageReportWriter() {}

    static File exportReport(Context ctx, ScanResult res, boolean anonymize) throws Exception {
        File dir = StorageHelper.getZzzSubDir(ctx, "storage_scan");
        if (dir == null) {
            throw new IllegalStateException("无法获取 zzz/storage_scan 目录");
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建目录: " + dir.getAbsolutePath());
        }
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File outFile = new File(dir, "qq_storage_report_" + ts + ".txt");
        try (FileOutputStream fos = new FileOutputStream(outFile, false)) {
            fos.write(buildReportText(res, anonymize, false).getBytes(StandardCharsets.UTF_8));
        }
        PLog.i(StorageModels.TAG, "已导出报告: " + outFile.getAbsolutePath());
        return outFile;
    }

    static String buildReportText(ScanResult res, boolean anonymize, boolean compact) {
        Anonymizer anon = new Anonymizer(anonymize, res.currentUin);
        StringBuilder sb = new StringBuilder(16384);

        sb.append("=== QQ 存储空间分析报告 ===\n");
        sb.append("生成时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("设备信息: ").append(res.deviceInfo).append('\n');
        sb.append("QQ 版本: ").append(res.qqVersion).append(" (").append(res.pkgName).append(")\n");
        sb.append("账号脱敏: ").append(anonymize ? "开启" : "关闭").append('\n');
        if (!TextUtils.isEmpty(res.currentUin)) {
            sb.append("当前账号: ").append(anon.mask(res.currentUin)).append('\n');
        }
        sb.append("扫描耗时: ").append(String.format(Locale.US, "%.2f 秒", res.durationMs / 1000.0))
                .append(res.cancelled ? " (中途取消，数据不完整)" : "").append("\n\n");

        sb.append("[1. 系统空间与 QQ 官方统计对照]\n");
        OfficialStats off = res.official;
        if (off.diskTotalBytes > 0L) {
            sb.append("设备存储: 总 ").append(StorageModels.formatBytes(off.diskTotalBytes))
                    .append(" / 可用 ").append(StorageModels.formatBytes(off.diskFreeBytes)).append('\n');
        }
        if (off.osStatsOk) {
            sb.append("系统 StorageStats: app=").append(StorageModels.formatBytes(off.osAppBytes))
                    .append(", data=").append(StorageModels.formatBytes(off.osDataBytes))
                    .append(", cache=").append(StorageModels.formatBytes(off.osCacheBytes))
                    .append(", app+data=").append(StorageModels.formatBytes(off.osAppBytes + off.osDataBytes)).append('\n');
        } else {
            sb.append("系统 StorageStats: 读取失败 (").append(off.osError).append(")\n");
        }
        if (off.bdInitialized) {
            sb.append("QQ 官方 bd (").append(off.bdParsedByToString ? "toString解析" : "方法回退").append("): ")
                    .append("total=").append(StorageModels.formatBytes(off.bdQqTotal))
                    .append(", app=").append(StorageModels.formatBytes(off.bdAppSize))
                    .append(", chatAndFile=").append(StorageModels.formatBytes(off.bdChatAndFile))
                    .append(", cache=").append(StorageModels.formatBytes(off.bdCache))
                    .append(", otherData=").append(StorageModels.formatBytes(off.bdOtherData))
                    .append(", otherExclApp=").append(StorageModels.formatBytes(off.bdOtherData - off.bdAppSize)).append('\n');
            sb.append("  细分: chatRecord=").append(StorageModels.formatBytes(off.bdChatRecord))
                    .append(", chatFile=").append(StorageModels.formatBytes(off.bdChatFile))
                    .append(", chatText=").append(StorageModels.formatBytes(off.bdChatText))
                    .append(", zootopia=").append(StorageModels.formatBytes(off.bdZootopia))
                    .append(", minigame=").append(StorageModels.formatBytes(off.bdMinigame)).append('\n');
            long privateScanned = (res.internalRoot != null ? res.internalRoot.totalBytes : 0L)
                    + (res.externalRoot != null ? res.externalRoot.totalBytes : 0L);
            long diff = privateScanned - (off.bdQqTotal - off.bdAppSize);
            sb.append("  实扫私有 - 官方数据: ").append(StorageModels.formatSignedBytes(diff)).append('\n');
        } else {
            sb.append("QQ 官方 bd: ").append(off.bdNote).append('\n');
        }

        sb.append("\n[2. 真实磁盘扫描汇总]\n");
        sb.append("总文件数: ").append(res.totalFiles)
                .append(" | 总目录数: ").append(res.totalDirs)
                .append(" | 逻辑大小: ").append(StorageModels.formatBytes(res.totalLogicalBytes))
                .append(" | 磁盘分配块: ").append(StorageModels.formatBytes(res.totalAllocBytes)).append('\n');
        sb.append("保护跳过: 符号链接=").append(res.symlinkSkipped)
                .append(", 硬链接去重=").append(res.hardlinkDeduped)
                .append(", 不可读项=").append(res.unreadableCount)
                .append(", 节点上限折叠=").append(res.nodeCapHitCount).append('\n');
        if (res.internalRoot != null) {
            sb.append("  <INT> ").append(res.internalPath).append(": ")
                    .append(StorageModels.formatBytes(res.internalRoot.totalBytes))
                    .append(" (").append(res.internalRoot.fileCount).append(" 文件)\n");
        }
        if (res.externalRoot != null) {
            sb.append("  <EXT> ").append(res.externalPath).append(": ")
                    .append(StorageModels.formatBytes(res.externalRoot.totalBytes))
                    .append(" (").append(res.externalRoot.fileCount).append(" 文件)\n");
        }
        sb.append("  <PUB> ").append(res.publicPath).append(": ");
        if (res.publicRoot != null) {
            sb.append(StorageModels.formatBytes(res.publicRoot.totalBytes))
                    .append(" (").append(res.publicRoot.fileCount).append(" 文件) - ").append(res.publicNote).append('\n');
        } else {
            sb.append(res.publicNote).append('\n');
        }

        sb.append("\n[3. 按保护标签分布]\n");
        for (int i = 0; i < StorageModels.TAG_DISPLAY_NAMES.length; i++) {
            sb.append("  ").append(StorageModels.TAG_DISPLAY_NAMES[i]).append(" (").append(StorageModels.TAG_NAMES[i]).append("): ")
                    .append(StorageModels.formatBytes(res.tagBytes[i]))
                    .append(" (").append(StorageModels.formatPercent(res.tagBytes[i], res.totalLogicalBytes))
                    .append(", ").append(res.tagFiles[i]).append(" 文件)\n");
        }

        sb.append("\n[4. 按修改时间分布]\n");
        for (int i = 0; i < StorageModels.AGE_LABELS.length; i++) {
            sb.append("  ").append(StorageModels.AGE_LABELS[i]).append(": ")
                    .append(StorageModels.formatBytes(res.ageBytes[i]))
                    .append(" (").append(StorageModels.formatPercent(res.ageBytes[i], res.totalLogicalBytes))
                    .append(", ").append(res.ageFiles[i]).append(" 文件)\n");
        }

        int extLimit = compact ? 10 : MAX_EXT_REPORT;
        sb.append("\n[5. 扩展名占用 Top ").append(extLimit).append("]\n");
        List<Map.Entry<String, long[]>> exts = new ArrayList<>(res.extStats.entrySet());
        exts.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        for (int i = 0; i < Math.min(extLimit, exts.size()); i++) {
            Map.Entry<String, long[]> e = exts.get(i);
            sb.append("  ").append(i + 1).append(". ").append(e.getKey())
                    .append(": ").append(StorageModels.formatBytes(e.getValue()[0]))
                    .append(" (").append(e.getValue()[1]).append(" 文件)\n");
        }

        int selfLimit = Math.min(compact ? 20 : 40, res.topDirsBySelf.size());
        sb.append("\n[6. 热点目录 Top ").append(selfLimit).append(" (自身直接文件+折叠子项)]\n");
        for (int i = 0; i < selfLimit; i++) {
            DirNode n = res.topDirsBySelf.get(i);
            long old90 = n.ageBytes[3] + n.ageBytes[4];
            sb.append("  ").append(i + 1).append(". ").append(StorageModels.formatBytes(n.selfBytes))
                    .append(" [").append(n.tagLabel).append("] ")
                    .append(anon.mask(StorageModels.toShortDisplayPath(n.path, res.internalPath, res.externalPath, res.publicPath)))
                    .append(" (直接").append(n.directFileCount).append("文件")
                    .append(n.foldedChildren ? ", 含折叠子目录" : "")
                    .append(", >90天 ").append(StorageModels.formatPercent(old90, n.totalBytes)).append(")\n");
        }

        int totalDirLimit = Math.min(compact ? 15 : 35, res.topDirsByTotal.size());
        sb.append("\n[7. 大目录 Top ").append(totalDirLimit).append(" (depth>=2, 含子目录)]\n");
        for (int i = 0; i < totalDirLimit; i++) {
            DirNode n = res.topDirsByTotal.get(i);
            sb.append("  ").append(i + 1).append(". ").append(StorageModels.formatBytes(n.totalBytes))
                    .append(" [").append(n.tagLabel).append("] ")
                    .append(anon.mask(StorageModels.toShortDisplayPath(n.path, res.internalPath, res.externalPath, res.publicPath)))
                    .append(" (").append(n.fileCount).append("文件)\n");
        }

        sb.append("\n[8. 重复文件检测]\n");
        if (!res.options.detectDuplicates) {
            sb.append("  已跳过 (未勾选)\n");
        } else {
            sb.append("  最小阈值: ").append(StorageModels.formatBytes(res.options.minDupBytes))
                    .append(" | 候选文件: ").append(res.dupCandidatesCount)
                    .append(res.dupScanTruncated ? " (截断)" : "")
                    .append(" | 跳过保护/核心: ").append(res.dupSkippedCoreCount)
                    .append(" | 读取失败: ").append(res.dupHashErrors).append('\n');
            sb.append("  重复组数: ").append(res.dupGroupCount)
                    .append(" | 多余副本: ").append(res.dupExtraFiles)
                    .append(" | 理论可释放: ").append(StorageModels.formatBytes(res.dupWastedBytes)).append('\n');

            int patLimit = Math.min(compact ? 12 : 30, res.dupPatterns.size());
            if (patLimit > 0) {
                sb.append("  按目录模式聚合 Top ").append(patLimit).append(":\n");
                for (int i = 0; i < patLimit; i++) {
                    DupPatternStat ps = res.dupPatterns.get(i);
                    sb.append("    ").append(i + 1).append(". ").append(StorageModels.formatBytes(ps.wastedBytes))
                            .append(" | ").append(ps.groupCount).append("组 / 多余").append(ps.extraFileCount)
                            .append("份 | ").append(anon.mask(ps.pattern)).append('\n');
                }
            }

            int grpLimit = Math.min(compact ? 10 : MAX_REPORT_DUP_GROUPS, res.dupGroups.size());
            if (grpLimit > 0) {
                sb.append("  浪费空间最大重复组 Top ").append(grpLimit).append(":\n");
                for (int i = 0; i < grpLimit; i++) {
                    DupGroup g = res.dupGroups.get(i);
                    sb.append("    ").append(i + 1).append(". 单文件 ").append(StorageModels.formatBytes(g.fileSize))
                            .append(" x ").append(g.files.size()).append(" 份 (浪费 ")
                            .append(StorageModels.formatBytes(g.getWastedBytes())).append(") sha256=")
                            .append(g.hashHex.substring(0, Math.min(12, g.hashHex.length()))).append('\n');
                    int showFiles = compact ? Math.min(3, g.files.size()) : Math.min(10, g.files.size());
                    for (int j = 0; j < showFiles; j++) {
                        FileEntry fe = g.files.get(j);
                        sb.append("       - [").append(fe.tagLabel).append("] ")
                                .append(anon.mask(StorageModels.toShortDisplayPath(fe.path, res.internalPath, res.externalPath, res.publicPath)))
                                .append(" (").append(StorageModels.formatDate(fe.mtimeMs)).append(")\n");
                    }
                    if (g.files.size() > showFiles) {
                        sb.append("       ... 另有 ").append(g.files.size() - showFiles).append(" 份\n");
                    }
                }
            }
        }

        int fileLimit = Math.min(compact ? 15 : res.topFiles.size(), res.topFiles.size());
        sb.append("\n[9. 单文件占用 Top ").append(fileLimit).append("]\n");
        for (int i = 0; i < fileLimit; i++) {
            FileEntry fe = res.topFiles.get(i);
            sb.append("  ").append(i + 1).append(". ").append(StorageModels.formatBytes(fe.size))
                    .append(" [").append(fe.tagLabel).append("] ")
                    .append(anon.mask(StorageModels.toShortDisplayPath(fe.path, res.internalPath, res.externalPath, res.publicPath)))
                    .append(" (").append(StorageModels.formatDate(fe.mtimeMs)).append(")\n");
        }

        if (!compact) {
            sb.append("\n[10. QQ 实时白名单与云端配置]\n");
            WhitelistSnapshot ws = res.whitelist;
            sb.append("clean_up_thorough 开关: ")
                    .append(ws.switchReadOk ? String.valueOf(ws.cleanUpThoroughSwitch) : "读取失败")
                    .append(" | 云端配置解析: ").append(ws.cloudConfigReadOk ? "成功" : "失败/为空")
                    .append(" | restartInterval=").append(ws.cloudRestartInterval).append('\n');
            sb.append("本地工具数: ").append(ws.localToolLoadedCount).append(" / ").append(ws.localToolClassCount).append('\n');

            List<WhitelistEntry> sortedWl = new ArrayList<>(ws.entries);
            sortedWl.sort((a, b) -> Long.compare(b.matchedSize, a.matchedSize));
            for (WhitelistEntry e : sortedWl) {
                sb.append("  [").append(e.source).append(e.isDeleteWhiteList ? "|DEL_WL" : "").append("] ");
                if (e.matchedSize >= 0L) sb.append(StorageModels.formatBytes(e.matchedSize)).append(" | ");
                sb.append(anon.mask(StorageModels.toShortDisplayPath(e.rawPath, res.internalPath, res.externalPath, res.publicPath)))
                        .append(" (").append(e.matchedState).append(")\n");
            }
            appendList(sb, anon, "云端 delete_list", ws.cloudDeleteList);
            appendList(sb, anon, "云端 recovery_list", ws.cloudRecoveryList);
            appendList(sb, anon, "云端 report_child_business_list", ws.cloudReportChildList);
            appendList(sb, anon, "云端 report_all_child_file_list", ws.cloudReportAllFileList);
            if (!off.bdRaw.isEmpty()) {
                sb.append("bd 原始输出: ").append(off.bdRaw).append('\n');
            }
            for (String err : ws.errors) sb.append("  ! ").append(err).append('\n');
            for (String err : res.scanErrors) sb.append("  ! ").append(err).append('\n');
        }
        return sb.toString();
    }

    private static void appendList(StringBuilder sb, Anonymizer anon, String title, List<String> list) {
        if (list.isEmpty()) return;
        sb.append(title).append(" (").append(list.size()).append("):\n");
        for (String item : list) sb.append("  - ").append(anon.mask(item)).append('\n');
    }

    private static final class Anonymizer {
        private final boolean enabled;
        private final Pattern currentUinPattern;
        private final Map<String, String> uinMap = new LinkedHashMap<>();

        Anonymizer(boolean enabled, String currentUin) {
            this.enabled = enabled;
            String trimmed = currentUin == null ? "" : currentUin.trim();
            if (enabled && trimmed.length() >= 5 && StorageModels.isDigitsOnly(trimmed)) {
                tokenFor(trimmed);
                this.currentUinPattern = Pattern.compile("(?<!\\d)" + Pattern.quote(trimmed) + "(?!\\d)");
            } else {
                this.currentUinPattern = null;
            }
        }

        private String tokenFor(String uin) {
            String exist = uinMap.get(uin);
            if (exist != null) return exist;
            String tok = "<UIN_" + (uinMap.size() + 1) + ">";
            uinMap.put(uin, tok);
            return tok;
        }

        String mask(String text) {
            if (!enabled || text == null || text.isEmpty()) return text == null ? "" : text;
            String out = text;
            if (currentUinPattern != null) {
                String first = uinMap.values().iterator().next();
                out = currentUinPattern.matcher(out).replaceAll(Matcher.quoteReplacement(first));
            }
            out = maskGroup2(out, PATTERN_PATH_UIN);
            out = maskGroup2(out, PATTERN_FILE_UIN);
            return out;
        }

        private String maskGroup2(String input, Pattern p) {
            Matcher m = p.matcher(input);
            StringBuffer sb = new StringBuffer();
            boolean changed = false;
            while (m.find()) {
                changed = true;
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + tokenFor(m.group(2))));
            }
            if (!changed) return input;
            m.appendTail(sb);
            return sb.toString();
        }
    }
}