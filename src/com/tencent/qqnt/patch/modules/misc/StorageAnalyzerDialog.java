package com.tencent.qqnt.patch.modules.misc;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.StorageAnalyzerHelper.DirNode;
import com.tencent.qqnt.patch.modules.misc.StorageAnalyzerHelper.DupGroup;
import com.tencent.qqnt.patch.modules.misc.StorageAnalyzerHelper.DupPatternStat;
import com.tencent.qqnt.patch.modules.misc.StorageAnalyzerHelper.FileEntry;
import com.tencent.qqnt.patch.modules.misc.StorageAnalyzerHelper.OfficialStats;
import com.tencent.qqnt.patch.modules.misc.StorageAnalyzerHelper.ScanOptions;
import com.tencent.qqnt.patch.modules.misc.StorageAnalyzerHelper.ScanResult;
import com.tencent.qqnt.patch.modules.misc.StorageAnalyzerHelper.WhitelistEntry;
import com.tencent.qqnt.patch.modules.misc.StorageAnalyzerHelper.WhitelistSnapshot;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ThemeHelper;
import com.tencent.qqnt.patch.util.ToastHelper;
import com.tencent.qqnt.patch.util.UiUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class StorageAnalyzerDialog {

    private static final String TAG = "StorageAnalyzerUI";

    private static final int TAB_OVERVIEW = 0;
    private static final int TAB_DIRS = 1;
    private static final int TAB_DUP = 2;
    private static final int TAB_LARGE = 3;
    private static final int TAB_WL = 4;

    private static final int DIR_MODE_BROWSE = 0;
    private static final int DIR_MODE_HOT_SELF = 1;
    private static final int DIR_MODE_HOT_TOTAL = 2;

    private static final long[] DUP_THRESHOLDS = new long[]{
            4L * 1024L, 16L * 1024L, 64L * 1024L, 1024L * 1024L
    };
    private static final String[] DUP_THRESHOLD_LABELS = new String[]{
            "4KB", "16KB", "64KB", "1MB"
    };

    private static final int MAX_UI_DIR_CHILDREN = 100;
    private static final int MAX_UI_DUP_GROUPS = 60;
    private static final int MAX_UI_WL_ENTRIES = 120;

    private final Activity activity;
    private final boolean isNight;
    private final int bgColor;
    private final int cardBgColor;
    private final int subCardBgColor;
    private final int textColor;
    private final int subTextColor;
    private final int strokeColor;
    private final int accentColor = Color.parseColor("#007AFF");
    private final int greenColor = Color.parseColor("#34C759");
    private final int orangeColor;
    private final int dangerColor;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger scanGeneration = new AtomicInteger(0);
    private AtomicBoolean activeCancelFlag = null;

    private final ScanOptions options = new ScanOptions();
    private int thresholdIndex = 0;
    private int currentTab = TAB_OVERVIEW;
    private int dirMode = DIR_MODE_BROWSE;
    private DirNode browsingNode = null;
    private final Set<String> expandedDupHashes = new HashSet<>();
    private ScanResult lastResult = null;
    private boolean isScanning = false;

    private Dialog dialog;
    private TextView tvStatus;
    private TextView btnScan;
    private TextView btnExport;
    private TextView btnCopy;
    private LinearLayout progressPanel;
    private TextView tvProgressPhase;
    private TextView tvProgressStats;
    private TextView tvProgressPath;
    private TextView[] tabViews;
    private LinearLayout contentContainer;
    private ScrollView contentScroll;

    private StorageAnalyzerDialog(Activity activity) {
        this.activity = activity;
        this.isNight = ThemeHelper.isNightMode();
        this.bgColor = isNight ? Color.parseColor("#111214") : Color.parseColor("#F5F6F8");
        this.cardBgColor = isNight ? Color.parseColor("#1C1E22") : Color.WHITE;
        this.subCardBgColor = isNight ? Color.parseColor("#262930") : Color.parseColor("#F0F2F5");
        this.textColor = isNight ? Color.parseColor("#F2F3F5") : Color.parseColor("#1A1C1E");
        this.subTextColor = isNight ? Color.parseColor("#9DA3AE") : Color.parseColor("#666D77");
        this.strokeColor = isNight ? Color.parseColor("#2F333B") : Color.parseColor("#E3E6EC");
        this.orangeColor = isNight ? Color.parseColor("#E6A23C") : Color.parseColor("#D46B08");
        this.dangerColor = isNight ? Color.parseColor("#FF5C5C") : Color.parseColor("#D93025");
    }

    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            new StorageAnalyzerDialog(activity).open();
        } catch (Throwable t) {
            PLog.e(TAG, "打开存储分析器失败", t);
            ToastHelper.showError(activity, "打开分析器失败: " + t.getMessage());
        }
    }

    private void open() {
        int theme = isNight ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar;
        dialog = new Dialog(activity, theme);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bgColor);
        root.setFitsSystemWindows(true);

        root.addView(buildHeader());
        root.addView(buildControls());
        root.addView(buildProgressPanel());
        root.addView(buildTabBar());

        contentScroll = new ScrollView(activity);
        contentScroll.setFillViewport(true);
        contentContainer = new LinearLayout(activity);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12f);
        contentContainer.setPadding(pad, dp(8f), pad, dp(24f));
        contentScroll.addView(contentContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(contentScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dialog.setOnDismissListener(d -> {
            scanGeneration.incrementAndGet();
            if (activeCancelFlag != null) {
                activeCancelFlag.set(true);
            }
        });

        Window w = dialog.getWindow();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            if (Build.VERSION.SDK_INT >= 21) {
                w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                w.setStatusBarColor(cardBgColor);
                w.setNavigationBarColor(bgColor);
            }
        }

        refreshTabStyle();
        renderEmptyState();
        dialog.show();
    }

    private View buildHeader() {
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(cardBgColor);
        bar.setPadding(dp(14f), dp(12f), dp(12f), dp(12f));

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView tvTitle = new TextView(activity);
        tvTitle.setText("存储空间分析 (只读)");
        tvTitle.setTextSize(17f);
        tvTitle.getPaint().setFakeBoldText(true);
        tvTitle.setTextColor(textColor);
        titleCol.addView(tvTitle);

        tvStatus = new TextView(activity);
        tvStatus.setText("仅读取目录与统计信息，不修改或删除任何 QQ 文件");
        tvStatus.setTextSize(11.5f);
        tvStatus.setTextColor(subTextColor);
        titleCol.addView(tvStatus);

        bar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClose = makeButton("关闭", subTextColor, subCardBgColor, strokeColor, v -> {
            if (dialog != null && dialog.isShowing()) {
                dialog.dismiss();
            }
        });
        btnClose.setPadding(dp(12f), dp(6f), dp(12f), dp(6f));
        bar.addView(btnClose);
        return bar;
    }

    private View buildControls() {
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(cardBgColor);
        panel.setPadding(dp(12f), dp(6f), dp(12f), dp(10f));

        // 选项行 1
        LinearLayout optRow1 = new LinearLayout(activity);
        optRow1.setOrientation(LinearLayout.HORIZONTAL);
        optRow1.setGravity(Gravity.CENTER_VERTICAL);

        CheckBox cbPub = new CheckBox(activity);
        cbPub.setText("包含 /sdcard/Tencent");
        cbPub.setTextSize(12f);
        cbPub.setTextColor(textColor);
        cbPub.setChecked(options.includePublicTencent);
        cbPub.setOnCheckedChangeListener((b, checked) -> options.includePublicTencent = checked);
        optRow1.addView(cbPub, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        CheckBox cbAnon = new CheckBox(activity);
        cbAnon.setText("报告脱敏账号");
        cbAnon.setTextSize(12f);
        cbAnon.setTextColor(textColor);
        cbAnon.setChecked(options.anonymizeExport);
        cbAnon.setOnCheckedChangeListener((b, checked) -> options.anonymizeExport = checked);
        optRow1.addView(cbAnon, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        panel.addView(optRow1);

        // 选项行 2
        LinearLayout optRow2 = new LinearLayout(activity);
        optRow2.setOrientation(LinearLayout.HORIZONTAL);
        optRow2.setGravity(Gravity.CENTER_VERTICAL);

        CheckBox cbDup = new CheckBox(activity);
        cbDup.setText("检测重复文件");
        cbDup.setTextSize(12f);
        cbDup.setTextColor(textColor);
        cbDup.setChecked(options.detectDuplicates);
        cbDup.setOnCheckedChangeListener((b, checked) -> options.detectDuplicates = checked);
        optRow2.addView(cbDup, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnThreshold = new TextView(activity);
        btnThreshold.setText("阈值: >=" + DUP_THRESHOLD_LABELS[thresholdIndex]);
        btnThreshold.setTextSize(12f);
        btnThreshold.setTextColor(accentColor);
        btnThreshold.setPadding(dp(10f), dp(4f), dp(10f), dp(4f));
        applyBox(btnThreshold, subCardBgColor, strokeColor, 8f);
        btnThreshold.setOnClickListener(v -> {
            thresholdIndex = (thresholdIndex + 1) % DUP_THRESHOLDS.length;
            options.minDupBytes = DUP_THRESHOLDS[thresholdIndex];
            btnThreshold.setText("阈值: >=" + DUP_THRESHOLD_LABELS[thresholdIndex]);
        });
        optRow2.addView(btnThreshold);
        panel.addView(optRow2);

        // 操作按钮行
        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(8f);
        btnRow.setLayoutParams(rowLp);

        btnScan = makeButton("开始扫描", Color.WHITE, accentColor, accentColor, v -> onScanOrCancelClick());
        btnScan.setPadding(0, dp(9f), 0, dp(9f));
        LinearLayout.LayoutParams lpScan = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
        btnRow.addView(btnScan, lpScan);

        btnExport = makeButton("导出报告", subTextColor, subCardBgColor, strokeColor, v -> onExportClick());
        btnExport.setPadding(0, dp(9f), 0, dp(9f));
        btnExport.setEnabled(false);
        LinearLayout.LayoutParams lpExp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpExp.leftMargin = dp(8f);
        btnRow.addView(btnExport, lpExp);

        btnCopy = makeButton("复制摘要", subTextColor, subCardBgColor, strokeColor, v -> onCopySummaryClick());
        btnCopy.setPadding(0, dp(9f), 0, dp(9f));
        btnCopy.setEnabled(false);
        LinearLayout.LayoutParams lpCopy = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpCopy.leftMargin = dp(8f);
        btnRow.addView(btnCopy, lpCopy);

        panel.addView(btnRow);

        View divider = new View(activity);
        divider.setBackgroundColor(strokeColor);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        divLp.topMargin = dp(10f);
        panel.addView(divider, divLp);
        return panel;
    }

    private View buildProgressPanel() {
        progressPanel = new LinearLayout(activity);
        progressPanel.setOrientation(LinearLayout.VERTICAL);
        progressPanel.setBackgroundColor(cardBgColor);
        progressPanel.setPadding(dp(12f), dp(8f), dp(12f), dp(10f));
        progressPanel.setVisibility(View.GONE);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        ProgressBar pb = new ProgressBar(activity, null, android.R.attr.progressBarStyleSmall);
        top.addView(pb);

        tvProgressPhase = new TextView(activity);
        tvProgressPhase.setTextSize(12.5f);
        tvProgressPhase.getPaint().setFakeBoldText(true);
        tvProgressPhase.setTextColor(textColor);
        tvProgressPhase.setPadding(dp(8f), 0, 0, 0);
        top.addView(tvProgressPhase, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvProgressStats = new TextView(activity);
        tvProgressStats.setTextSize(11.5f);
        tvProgressStats.setTextColor(accentColor);
        top.addView(tvProgressStats);
        progressPanel.addView(top);

        tvProgressPath = new TextView(activity);
        tvProgressPath.setTextSize(10.5f);
        tvProgressPath.setTextColor(subTextColor);
        tvProgressPath.setSingleLine(true);
        tvProgressPath.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        tvProgressPath.setPadding(0, dp(4f), 0, 0);
        progressPanel.addView(tvProgressPath);

        return progressPanel;
    }

    private View buildTabBar() {
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(cardBgColor);
        bar.setPadding(dp(8f), dp(4f), dp(8f), dp(8f));

        String[] titles = new String[]{"概览", "目录", "重复", "大文件", "白名单"};
        tabViews = new TextView[titles.length];

        for (int i = 0; i < titles.length; i++) {
            final int idx = i;
            TextView tv = new TextView(activity);
            tv.setText(titles[i]);
            tv.setTextSize(12.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setPadding(0, dp(7f), 0, dp(7f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(4f);
            tv.setOnClickListener(v -> {
                if (currentTab == idx) return;
                currentTab = idx;
                refreshTabStyle();
                renderCurrentTab();
                scrollTop();
            });
            tabViews[i] = tv;
            bar.addView(tv, lp);
        }
        return bar;
    }

    private void refreshTabStyle() {
        if (tabViews == null) return;
        for (int i = 0; i < tabViews.length; i++) {
            boolean active = (i == currentTab);
            TextView tv = tabViews[i];
            applyBox(tv, active ? accentColor : subCardBgColor, active ? accentColor : strokeColor, 8f);
            tv.setTextColor(active ? Color.WHITE : subTextColor);
            tv.getPaint().setFakeBoldText(active);
        }
    }

    private void onScanOrCancelClick() {
        if (isScanning) {
            if (activeCancelFlag != null) {
                activeCancelFlag.set(true);
            }
            tvProgressPhase.setText("正在取消...");
            btnScan.setEnabled(false);
            return;
        }
        startScan();
    }

    private void startScan() {
        final int gen = scanGeneration.incrementAndGet();
        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activeCancelFlag = cancelFlag;
        final ScanOptions snapOpts = options.copy();

        isScanning = true;
        btnScan.setText("取消扫描");
        btnScan.setEnabled(true);
        applyBox(btnScan, dangerColor, dangerColor, 9f);
        setSecondaryButtonsEnabled(false);
        progressPanel.setVisibility(View.VISIBLE);
        tvProgressPhase.setText("准备扫描...");
        tvProgressStats.setText("");
        tvProgressPath.setText("");
        tvStatus.setText("正在执行只读扫描，可随时取消");

        Thread worker = new Thread(() -> {
            ScanResult res;
            try {
                res = StorageAnalyzerHelper.runFullAnalysis(
                        activity.getApplicationContext(),
                        snapOpts,
                        cancelFlag,
                        (phase, files, bytes, path) -> mainHandler.post(() -> {
                            if (!isUiAlive() || gen != scanGeneration.get()) return;
                            tvProgressPhase.setText(phase);
                            if (files > 0L) {
                                tvProgressStats.setText(files + " 文件 / " + StorageAnalyzerHelper.formatBytes(bytes));
                            }
                            if (path != null && !path.isEmpty()) {
                                tvProgressPath.setText(path);
                            }
                        })
                );
            } catch (Throwable t) {
                PLog.e(TAG, "扫描异常", t);
                mainHandler.post(() -> {
                    if (!isUiAlive() || gen != scanGeneration.get()) return;
                    isScanning = false;
                    progressPanel.setVisibility(View.GONE);
                    resetScanButton();
                    ToastHelper.showError(activity, "扫描异常: " + t.getMessage());
                });
                return;
            }

            final ScanResult finalRes = res;
            mainHandler.post(() -> {
                if (!isUiAlive() || gen != scanGeneration.get()) return;
                isScanning = false;
                progressPanel.setVisibility(View.GONE);
                resetScanButton();
                lastResult = finalRes;
                expandedDupHashes.clear();
                browsingNode = finalRes.externalRoot != null ? finalRes.externalRoot : finalRes.internalRoot;
                setSecondaryButtonsEnabled(true);

                String dur = String.format("%.2fs", finalRes.durationMs / 1000.0);
                if (finalRes.cancelled) {
                    tvStatus.setText("已取消 (" + dur + ")，已显示部分结果");
                } else {
                    tvStatus.setText("完成: " + StorageAnalyzerHelper.formatBytes(finalRes.totalLogicalBytes)
                            + " | " + finalRes.totalFiles + " 文件 | " + dur);
                }
                renderCurrentTab();
                scrollTop();
            });
        }, "zzz-storage-analyzer");
        worker.setDaemon(true);
        worker.start();
    }

    private void resetScanButton() {
        btnScan.setEnabled(true);
        btnScan.setText(lastResult != null ? "重新扫描" : "开始扫描");
        applyBox(btnScan, accentColor, accentColor, 9f);
    }

    private void setSecondaryButtonsEnabled(boolean enabled) {
        btnExport.setEnabled(enabled);
        btnCopy.setEnabled(enabled);
        btnExport.setTextColor(enabled ? accentColor : subTextColor);
        btnCopy.setTextColor(enabled ? accentColor : subTextColor);
    }

    private void onExportClick() {
        if (lastResult == null) return;
        final ScanResult snap = lastResult;
        final boolean anon = options.anonymizeExport;
        btnExport.setEnabled(false);
        btnExport.setText("导出中...");
        new Thread(() -> {
            try {
                File out = StorageAnalyzerHelper.exportReport(activity.getApplicationContext(), snap, anon);
                mainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    btnExport.setEnabled(true);
                    btnExport.setText("导出报告");
                    UiUtils.copyToClipboard(activity, "qq_storage_report_path", out.getAbsolutePath());
                    ToastHelper.showSuccess(activity, "已导出并复制路径: " + out.getName());
                    tvStatus.setText("报告已保存: " + out.getAbsolutePath());
                });
            } catch (Throwable t) {
                PLog.e(TAG, "导出报告失败", t);
                mainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    btnExport.setEnabled(true);
                    btnExport.setText("导出报告");
                    ToastHelper.showError(activity, "导出失败: " + t.getMessage());
                });
            }
        }, "zzz-storage-export").start();
    }

    private void onCopySummaryClick() {
        if (lastResult == null) return;
        try {
            String summary = StorageAnalyzerHelper.buildReportText(lastResult, options.anonymizeExport, true);
            UiUtils.copyToClipboard(activity, "qq_storage_summary", summary);
            ToastHelper.showSuccess(activity, "已复制分析摘要到剪贴板");
        } catch (Throwable t) {
            ToastHelper.showError(activity, "复制失败: " + t.getMessage());
        }
    }

    private void renderEmptyState() {
        contentContainer.removeAllViews();
        LinearLayout card = makeCard();
        card.addView(makeTitle("使用说明"));
        card.addView(makeBody(
                "1. 本工具为纯只读分析器，不会修改或删除任何 QQ 数据。\n"
                        + "2. 如需对照 QQ 官方“其他数据”数值，请先打开一次 QQ 设置 -> 通用 -> 存储空间，等扫描结束后再回到此处扫描。\n"
                        + "3. 扫描完成后可点“导出报告”保存完整文本至 zzz/storage_scan/，或点“复制摘要”粘贴分析。"
        ));
        contentContainer.addView(card);
    }

    private void renderCurrentTab() {
        contentContainer.removeAllViews();
        if (lastResult == null) {
            renderEmptyState();
            return;
        }
        switch (currentTab) {
            case TAB_OVERVIEW:
                renderOverview(lastResult);
                break;
            case TAB_DIRS:
                renderDirs(lastResult);
                break;
            case TAB_DUP:
                renderDuplicates(lastResult);
                break;
            case TAB_LARGE:
                renderLargeFiles(lastResult);
                break;
            case TAB_WL:
                renderWhitelist(lastResult);
                break;
            default:
                renderOverview(lastResult);
                break;
        }
    }

    private void renderOverview(ScanResult res) {
        // 卡片 1: 基础与系统空间
        LinearLayout cSys = makeCard();
        cSys.addView(makeTitle("设备与系统空间基准"));
        OfficialStats off = res.official;
        cSys.addView(makeKv("设备 / 系统", res.deviceInfo));
        cSys.addView(makeKv("QQ 版本", res.qqVersion));
        if (off.diskTotalBytes > 0L) {
            cSys.addView(makeKv("手机存储", "总 " + StorageAnalyzerHelper.formatBytes(off.diskTotalBytes)
                    + " / 可用 " + StorageAnalyzerHelper.formatBytes(off.diskFreeBytes)));
        }
        if (off.osStatsOk) {
            cSys.addView(makeKv("OS 应用本体 (app)", StorageAnalyzerHelper.formatBytes(off.osAppBytes)));
            cSys.addView(makeKv("OS 数据目录 (data)", StorageAnalyzerHelper.formatBytes(off.osDataBytes)));
            cSys.addView(makeKv("OS 缓存 (cache)", StorageAnalyzerHelper.formatBytes(off.osCacheBytes)));
            cSys.addView(makeKv("OS 合计 (app+data)", StorageAnalyzerHelper.formatBytes(off.osAppBytes + off.osDataBytes)));
        } else {
            cSys.addView(makeBody("StorageStats 读取失败: " + off.osError));
        }
        contentContainer.addView(cSys);

        // 卡片 2: QQ 官方 bd 对照
        LinearLayout cBd = makeCard();
        cBd.addView(makeTitle("QQ 官方统计对照 (NTScanSpaceManager)"));
        if (off.bdInitialized) {
            cBd.addView(makeKv("官方总计 (qqTotal)", StorageAnalyzerHelper.formatBytes(off.bdQqTotal)));
            cBd.addView(makeKv("应用程序 (appSize)", StorageAnalyzerHelper.formatBytes(off.bdAppSize)));
            cBd.addView(makeKv("聊天与文件 (chatAndFile)", StorageAnalyzerHelper.formatBytes(off.bdChatAndFile)));
            cBd.addView(makeKv("  chatFile / chatText",
                    StorageAnalyzerHelper.formatBytes(off.bdChatFile) + " / " + StorageAnalyzerHelper.formatBytes(off.bdChatText)));
            cBd.addView(makeKv("  zootopia / minigame",
                    StorageAnalyzerHelper.formatBytes(off.bdZootopia) + " / " + StorageAnalyzerHelper.formatBytes(off.bdMinigame)));
            cBd.addView(makeKv("  chatRecord (未入总和)", StorageAnalyzerHelper.formatBytes(off.bdChatRecord)));
            cBd.addView(makeKv("可清缓存 (cacheSize)", StorageAnalyzerHelper.formatBytes(off.bdCache)));
            cBd.addView(makeKv("其他数据 (含应用)", StorageAnalyzerHelper.formatBytes(off.bdOtherData)));
            cBd.addView(makeKv("其他数据 (不含应用)", StorageAnalyzerHelper.formatBytes(off.bdOtherData - off.bdAppSize)));
            long privateScanned = (res.internalRoot != null ? res.internalRoot.totalBytes : 0L)
                    + (res.externalRoot != null ? res.externalRoot.totalBytes : 0L);
            long diff = privateScanned - (off.bdQqTotal - off.bdAppSize);
            cBd.addView(makeKv("实扫私有 - 官方数据",
                    (diff >= 0 ? "+" : "") + StorageAnalyzerHelper.formatBytes(diff)));
        } else {
            cBd.addView(makeBody(off.bdNote));
        }
        contentContainer.addView(cBd);

        // 卡片 3: 实际磁盘汇总
        LinearLayout cScan = makeCard();
        cScan.addView(makeTitle("真实磁盘扫描汇总"));
        cScan.addView(makeKv("逻辑总大小", StorageAnalyzerHelper.formatBytes(res.totalLogicalBytes)));
        cScan.addView(makeKv("磁盘块占用", StorageAnalyzerHelper.formatBytes(res.totalAllocBytes)));
        cScan.addView(makeKv("文件 / 目录数", res.totalFiles + " / " + res.totalDirs));
        if (res.internalRoot != null) {
            cScan.addView(makeKv("<INT> 内部私有",
                    StorageAnalyzerHelper.formatBytes(res.internalRoot.totalBytes) + " (" + res.internalRoot.fileCount + "文件)"));
        }
        if (res.externalRoot != null) {
            cScan.addView(makeKv("<EXT> 外部私有",
                    StorageAnalyzerHelper.formatBytes(res.externalRoot.totalBytes) + " (" + res.externalRoot.fileCount + "文件)"));
        }
        cScan.addView(makeKv("<PUB> 公共 Tencent",
                res.publicRoot != null
                        ? StorageAnalyzerHelper.formatBytes(res.publicRoot.totalBytes) + " (" + res.publicRoot.fileCount + "文件)"
                        : res.publicNote));
        cScan.addView(makeBody("跳过符号链接: " + res.symlinkSkipped
                + " | 硬链接去重: " + res.hardlinkDeduped
                + " | 不可读: " + res.unreadableCount
                + " | 折叠上限命中: " + res.nodeCapHitCount));
        contentContainer.addView(cScan);

        // 卡片 4: 保护标签分布
        LinearLayout cTag = makeCard();
        cTag.addView(makeTitle("按保护标签分布 (文件级不重不漏)"));
        for (int i = 0; i < StorageAnalyzerHelper.TAG_DISPLAY_NAMES.length; i++) {
            cTag.addView(makeBarRow(
                    StorageAnalyzerHelper.TAG_DISPLAY_NAMES[i],
                    StorageAnalyzerHelper.formatBytes(res.tagBytes[i]) + " (" + res.tagFiles[i] + ")",
                    res.tagBytes[i],
                    res.totalLogicalBytes,
                    colorForTag(i)
            ));
        }
        contentContainer.addView(cTag);

        // 卡片 5: 修改时间分布
        LinearLayout cAge = makeCard();
        cAge.addView(makeTitle("按最后修改时间分布"));
        for (int i = 0; i < StorageAnalyzerHelper.AGE_LABELS.length; i++) {
            int col = i >= 3 ? orangeColor : (i == 2 ? accentColor : greenColor);
            cAge.addView(makeBarRow(
                    StorageAnalyzerHelper.AGE_LABELS[i],
                    StorageAnalyzerHelper.formatBytes(res.ageBytes[i]) + " (" + res.ageFiles[i] + ")",
                    res.ageBytes[i],
                    res.totalLogicalBytes,
                    col
            ));
        }
        contentContainer.addView(cAge);

        // 卡片 6: 扩展名 Top 15
        LinearLayout cExt = makeCard();
        cExt.addView(makeTitle("扩展名占用 Top 15"));
        List<Map.Entry<String, long[]>> exts = new ArrayList<>(res.extStats.entrySet());
        exts.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        int limit = Math.min(15, exts.size());
        for (int i = 0; i < limit; i++) {
            Map.Entry<String, long[]> e = exts.get(i);
            cExt.addView(makeBarRow(
                    e.getKey(),
                    StorageAnalyzerHelper.formatBytes(e.getValue()[0]) + " (" + e.getValue()[1] + ")",
                    e.getValue()[0],
                    res.totalLogicalBytes,
                    accentColor
            ));
        }
        contentContainer.addView(cExt);
    }

    private void renderDirs(ScanResult res) {
        // 模式切换
        LinearLayout modeRow = new LinearLayout(activity);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modeLp.bottomMargin = dp(8f);
        modeRow.setLayoutParams(modeLp);

        String[] modes = new String[]{"目录浏览", "热点(自身)", "大目录(总计)"};
        for (int i = 0; i < modes.length; i++) {
            final int m = i;
            boolean active = (dirMode == m);
            TextView tv = makeButton(modes[i], active ? Color.WHITE : subTextColor,
                    active ? accentColor : cardBgColor, active ? accentColor : strokeColor, v -> {
                        dirMode = m;
                        renderCurrentTab();
                        scrollTop();
                    });
            tv.setPadding(0, dp(7f), 0, dp(7f));
            tv.setTextSize(12f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(6f);
            modeRow.addView(tv, lp);
        }
        contentContainer.addView(modeRow);

        if (dirMode == DIR_MODE_HOT_SELF) {
            LinearLayout card = makeCard();
            card.addView(makeTitle("热点目录 (按直接文件+折叠子项大小)"));
            long base = Math.max(1L, res.totalLogicalBytes);
            for (int i = 0; i < res.topDirsBySelf.size(); i++) {
                DirNode n = res.topDirsBySelf.get(i);
                long old90 = n.ageBytes[3] + n.ageBytes[4];
                String sub = StorageAnalyzerHelper.formatBytes(n.selfBytes)
                        + " | 直接" + n.directFileCount + "文件"
                        + (n.foldedChildren ? "(含折叠子项)" : "")
                        + " | >90天 " + StorageAnalyzerHelper.formatPercent(old90, n.totalBytes);
                card.addView(makeDirRow(n, StorageAnalyzerHelper.toDisplayShortPath(n.path, res),
                        sub, n.selfBytes, base, () -> {
                            browsingNode = n;
                            dirMode = DIR_MODE_BROWSE;
                            renderCurrentTab();
                            scrollTop();
                        }));
            }
            contentContainer.addView(card);
            return;
        }

        if (dirMode == DIR_MODE_HOT_TOTAL) {
            LinearLayout card = makeCard();
            card.addView(makeTitle("大目录 (depth>=2, 按子树总大小)"));
            long base = Math.max(1L, res.totalLogicalBytes);
            for (int i = 0; i < res.topDirsByTotal.size(); i++) {
                DirNode n = res.topDirsByTotal.get(i);
                String sub = StorageAnalyzerHelper.formatBytes(n.totalBytes)
                        + " | " + n.fileCount + " 文件 | " + n.dirCount + " 子目录";
                card.addView(makeDirRow(n, StorageAnalyzerHelper.toDisplayShortPath(n.path, res),
                        sub, n.totalBytes, base, () -> {
                            browsingNode = n;
                            dirMode = DIR_MODE_BROWSE;
                            renderCurrentTab();
                            scrollTop();
                        }));
            }
            contentContainer.addView(card);
            return;
        }

        // 根目录快速切换
        HorizontalScrollView rootScroll = new HorizontalScrollView(activity);
        rootScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout rootRow = new LinearLayout(activity);
        rootRow.setOrientation(LinearLayout.HORIZONTAL);
        addRootChip(rootRow, "<INT> 内部私有", res.internalRoot);
        addRootChip(rootRow, "<EXT> 外部私有", res.externalRoot);
        addRootChip(rootRow, "<PUB> 公共Tencent", res.publicRoot);
        rootScroll.addView(rootRow);
        LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rsLp.bottomMargin = dp(8f);
        contentContainer.addView(rootScroll, rsLp);

        if (browsingNode == null) {
            browsingNode = res.externalRoot != null ? res.externalRoot : res.internalRoot;
        }
        if (browsingNode == null) {
            LinearLayout empty = makeCard();
            empty.addView(makeBody("没有可浏览的目录。"));
            contentContainer.addView(empty);
            return;
        }

        // 当前目录信息卡
        LinearLayout curCard = makeCard();
        LinearLayout navRow = new LinearLayout(activity);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        navRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvCurTitle = makeTitle(StorageAnalyzerHelper.toDisplayShortPath(browsingNode.path, res));
        tvCurTitle.setTextSize(13f);
        navRow.addView(tvCurTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (browsingNode.parent != null) {
            TextView btnUp = makeButton("返回上级", accentColor, subCardBgColor, strokeColor, v -> {
                browsingNode = browsingNode.parent;
                renderCurrentTab();
                scrollTop();
            });
            btnUp.setPadding(dp(10f), dp(5f), dp(10f), dp(5f));
            btnUp.setTextSize(11.5f);
            navRow.addView(btnUp);
        }
        curCard.addView(navRow);

        long old90 = browsingNode.ageBytes[3] + browsingNode.ageBytes[4];
        curCard.addView(makeBody(
                "[" + browsingNode.tagLabel + "] 总计 " + StorageAnalyzerHelper.formatBytes(browsingNode.totalBytes)
                        + " | 自身直接文件 " + StorageAnalyzerHelper.formatBytes(browsingNode.selfBytes)
                        + " (" + browsingNode.directFileCount + ")\n"
                        + "总文件 " + browsingNode.fileCount + " | 子目录 " + browsingNode.dirCount
                        + " | >90天 " + StorageAnalyzerHelper.formatPercent(old90, browsingNode.totalBytes)
                        + (browsingNode.foldedChildren ? " | 已达深度/节点上限，更深层已汇总到此处" : "")
        ));
        curCard.setOnLongClickListener(v -> {
            UiUtils.copyToClipboard(activity, "qq_dir_path", browsingNode.path);
            ToastHelper.show(activity, "已复制目录路径");
            return true;
        });
        contentContainer.addView(curCard);

        // 子目录列表
        LinearLayout listCard = makeCard();
        listCard.addView(makeTitle("子目录 (长按任意行复制完整路径)"));
        if (browsingNode.children == null || browsingNode.children.isEmpty()) {
            listCard.addView(makeBody("无展开的子目录。"));
        } else {
            List<DirNode> kids = new ArrayList<>(browsingNode.children.values());
            kids.sort((a, b) -> Long.compare(b.totalBytes, a.totalBytes));
            int limit = Math.min(MAX_UI_DIR_CHILDREN, kids.size());
            long base = Math.max(1L, browsingNode.totalBytes);
            for (int i = 0; i < limit; i++) {
                DirNode child = kids.get(i);
                long cOld90 = child.ageBytes[3] + child.ageBytes[4];
                String sub = StorageAnalyzerHelper.formatBytes(child.totalBytes)
                        + " (" + StorageAnalyzerHelper.formatPercent(child.totalBytes, browsingNode.totalBytes) + ")"
                        + " | " + child.fileCount + "文件 | >90天 "
                        + StorageAnalyzerHelper.formatPercent(cOld90, child.totalBytes);
                listCard.addView(makeDirRow(child, child.name, sub, child.totalBytes, base, () -> {
                    browsingNode = child;
                    renderCurrentTab();
                    scrollTop();
                }));
            }
            if (kids.size() > limit) {
                listCard.addView(makeBody("已按大小显示前 " + limit + " / 共 " + kids.size() + " 项。"));
            }
        }
        contentContainer.addView(listCard);
    }

    private void addRootChip(LinearLayout parent, String label, DirNode target) {
        if (target == null) return;
        boolean active = (browsingNode != null && browsingNode.rootLabel.equals(target.rootLabel));
        TextView chip = makeButton(label, active ? Color.WHITE : textColor,
                active ? accentColor : cardBgColor, active ? accentColor : strokeColor, v -> {
                    browsingNode = target;
                    renderCurrentTab();
                    scrollTop();
                });
        chip.setTextSize(11.5f);
        chip.setPadding(dp(10f), dp(6f), dp(10f), dp(6f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6f);
        parent.addView(chip, lp);
    }

    private void renderDuplicates(ScanResult res) {
        LinearLayout summary = makeCard();
        summary.addView(makeTitle("重复文件检测汇总 (三级 SHA-256 校验)"));
        if (!res.options.detectDuplicates) {
            summary.addView(makeBody("本次扫描未勾选“检测重复文件”。"));
            contentContainer.addView(summary);
            return;
        }
        summary.addView(makeKv("最小阈值", StorageAnalyzerHelper.formatBytes(res.options.minDupBytes)));
        summary.addView(makeKv("候选文件 / 跳过核心",
                res.dupCandidatesCount + (res.dupScanTruncated ? " (截断)" : "") + " / " + res.dupSkippedCoreCount));
        summary.addView(makeKv("重复组数 / 多余副本", res.dupGroupCount + " 组 / " + res.dupExtraFiles + " 份"));
        summary.addView(makeKv("理论可释放空间", StorageAnalyzerHelper.formatBytes(res.dupWastedBytes)));
        if (res.dupHashErrors > 0L) {
            summary.addView(makeBody("读取校验失败文件数: " + res.dupHashErrors));
        }
        contentContainer.addView(summary);

        if (!res.dupPatterns.isEmpty()) {
            LinearLayout patCard = makeCard();
            patCard.addView(makeTitle("按目录模式聚合 (定位重复源头)"));
            long base = Math.max(1L, res.dupWastedBytes);
            int limit = Math.min(25, res.dupPatterns.size());
            for (int i = 0; i < limit; i++) {
                DupPatternStat ps = res.dupPatterns.get(i);
                patCard.addView(makeBarRow(
                        (i + 1) + ". " + ps.pattern,
                        StorageAnalyzerHelper.formatBytes(ps.wastedBytes) + " | " + ps.groupCount + "组/" + ps.extraFileCount + "份",
                        ps.wastedBytes,
                        base,
                        orangeColor
                ));
            }
            contentContainer.addView(patCard);
        }

        LinearLayout grpCard = makeCard();
        grpCard.addView(makeTitle("浪费空间最大重复组 (点击展开，长按路径复制)"));
        if (res.dupGroups.isEmpty()) {
            grpCard.addView(makeBody("当前阈值下未发现完全相同的重复文件。"));
        } else {
            int limit = Math.min(MAX_UI_DUP_GROUPS, res.dupGroups.size());
            for (int i = 0; i < limit; i++) {
                DupGroup g = res.dupGroups.get(i);
                grpCard.addView(makeDupGroupView(i + 1, g, res));
            }
            if (res.dupGroups.size() > limit) {
                grpCard.addView(makeBody("已显示前 " + limit + " / 保留共 " + res.dupGroups.size() + " 组。"));
            }
        }
        contentContainer.addView(grpCard);
    }

    private View makeDupGroupView(int rank, DupGroup g, ScanResult res) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10f), dp(8f), dp(10f), dp(8f));
        applyBox(box, subCardBgColor, strokeColor, 8f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6f);
        box.setLayoutParams(lp);

        boolean expanded = expandedDupHashes.contains(g.hashHex);
        TextView tvHead = new TextView(activity);
        tvHead.setText(rank + ". 单文件 " + StorageAnalyzerHelper.formatBytes(g.fileSize)
                + " x " + g.files.size() + " 份 | 浪费 "
                + StorageAnalyzerHelper.formatBytes(g.getWastedBytes())
                + (expanded ? " [-]" : " [+]"));
        tvHead.setTextSize(12.5f);
        tvHead.getPaint().setFakeBoldText(true);
        tvHead.setTextColor(textColor);
        box.addView(tvHead);

        TextView tvPat = new TextView(activity);
        tvPat.setText(g.dirPattern);
        tvPat.setTextSize(11f);
        tvPat.setTextColor(subTextColor);
        tvPat.setPadding(0, dp(2f), 0, 0);
        box.addView(tvPat);

        box.setOnClickListener(v -> {
            if (expandedDupHashes.contains(g.hashHex)) {
                expandedDupHashes.remove(g.hashHex);
            } else {
                expandedDupHashes.add(g.hashHex);
            }
            renderCurrentTab();
        });

        if (expanded) {
            TextView tvHash = new TextView(activity);
            tvHash.setText("SHA-256: " + g.hashHex.substring(0, Math.min(24, g.hashHex.length())) + "...");
            tvHash.setTextSize(10.5f);
            tvHash.setTextColor(accentColor);
            tvHash.setPadding(0, dp(4f), 0, dp(2f));
            box.addView(tvHash);

            int show = Math.min(20, g.files.size());
            for (int i = 0; i < show; i++) {
                FileEntry fe = g.files.get(i);
                TextView tvF = new TextView(activity);
                tvF.setText("- [" + fe.tagLabel + "] "
                        + StorageAnalyzerHelper.toDisplayShortPath(fe.path, res)
                        + " (" + StorageAnalyzerHelper.formatDate(fe.mtimeMs) + ")");
                tvF.setTextSize(10.5f);
                tvF.setTextColor(textColor);
                tvF.setPadding(0, dp(2f), 0, dp(2f));
                tvF.setOnLongClickListener(v -> {
                    UiUtils.copyToClipboard(activity, "qq_dup_path", fe.path);
                    ToastHelper.show(activity, "已复制文件路径");
                    return true;
                });
                box.addView(tvF);
            }
            if (g.files.size() > show) {
                TextView more = new TextView(activity);
                more.setText("... 另有 " + (g.files.size() - show) + " 份");
                more.setTextSize(10.5f);
                more.setTextColor(subTextColor);
                box.addView(more);
            }
        }
        return box;
    }

    private void renderLargeFiles(ScanResult res) {
        LinearLayout card = makeCard();
        card.addView(makeTitle("单文件占用 Top " + res.topFiles.size() + " (长按复制路径)"));
        if (res.topFiles.isEmpty()) {
            card.addView(makeBody("无文件。"));
        } else {
            long base = Math.max(1L, res.topFiles.get(0).size);
            for (int i = 0; i < res.topFiles.size(); i++) {
                FileEntry fe = res.topFiles.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(0, dp(6f), 0, dp(6f));

                TextView tvName = new TextView(activity);
                tvName.setText((i + 1) + ". " + StorageAnalyzerHelper.toDisplayShortPath(fe.path, res));
                tvName.setTextSize(12f);
                tvName.setTextColor(textColor);
                row.addView(tvName);

                TextView tvMeta = new TextView(activity);
                tvMeta.setText(StorageAnalyzerHelper.formatBytes(fe.size)
                        + " | [" + fe.tagLabel + "] | " + StorageAnalyzerHelper.formatDate(fe.mtimeMs));
                tvMeta.setTextSize(11f);
                tvMeta.setTextColor(subTextColor);
                row.addView(tvMeta);

                row.addView(makeMiniBar(fe.size, base, accentColor));
                row.setOnLongClickListener(v -> {
                    UiUtils.copyToClipboard(activity, "qq_file_path", fe.path);
                    ToastHelper.show(activity, "已复制文件路径");
                    return true;
                });
                card.addView(row);
            }
        }
        contentContainer.addView(card);
    }

    private void renderWhitelist(ScanResult res) {
        WhitelistSnapshot ws = res.whitelist;
        LinearLayout cMeta = makeCard();
        cMeta.addView(makeTitle("QQ 实时清理规则状态"));
        cMeta.addView(makeKv("clean_up_thorough 开关",
                ws.switchReadOk ? (ws.cleanUpThoroughSwitch ? "开启" : "关闭") : "读取失败"));
        cMeta.addView(makeKv("云端配置解析", ws.cloudConfigReadOk ? "成功" : "失败/为空"));
        cMeta.addView(makeKv("本地业务工具数", ws.localToolLoadedCount + " / " + ws.localToolClassCount));
        cMeta.addView(makeKv("白名单规则总数", String.valueOf(ws.entries.size())));
        if (!ws.cloudDeleteList.isEmpty()) {
            cMeta.addView(makeKv("云端 delete_list", ws.cloudDeleteList.size() + " 条"));
        }
        if (!ws.errors.isEmpty()) {
            StringBuilder eb = new StringBuilder();
            int n = Math.min(8, ws.errors.size());
            for (int i = 0; i < n; i++) {
                if (i > 0) eb.append('\n');
                eb.append("! ").append(ws.errors.get(i));
            }
            if (ws.errors.size() > n) {
                eb.append("\n... 共 ").append(ws.errors.size()).append(" 条告警 (见导出报告)");
            }
            cMeta.addView(makeBody(eb.toString()));
        }
        contentContainer.addView(cMeta);

        LinearLayout cList = makeCard();
        cList.addView(makeTitle("白名单路径占用排行 (长按复制路径)"));
        List<WhitelistEntry> sorted = new ArrayList<>(ws.entries);
        sorted.sort((a, b) -> Long.compare(b.matchedSize, a.matchedSize));
        int limit = Math.min(MAX_UI_WL_ENTRIES, sorted.size());
        for (int i = 0; i < limit; i++) {
            WhitelistEntry e = sorted.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(5f), 0, dp(5f));

            String sizeTxt = e.matchedSize >= 0L ? StorageAnalyzerHelper.formatBytes(e.matchedSize) : e.matchedState;
            TextView tvTop = new TextView(activity);
            tvTop.setText("[" + e.source + (e.isDeleteWhiteList ? "|DEL_WL" : "") + "]  " + sizeTxt);
            tvTop.setTextSize(11.5f);
            tvTop.getPaint().setFakeBoldText(true);
            tvTop.setTextColor(colorForTag(e.tagType));
            row.addView(tvTop);

            TextView tvPath = new TextView(activity);
            tvPath.setText(StorageAnalyzerHelper.toDisplayShortPath(e.rawPath, res)
                    + (e.matchedSize >= 0L ? " (" + e.matchedState + ")" : ""));
            tvPath.setTextSize(11f);
            tvPath.setTextColor(textColor);
            row.addView(tvPath);

            row.setOnLongClickListener(v -> {
                UiUtils.copyToClipboard(activity, "qq_wl_path", e.rawPath);
                ToastHelper.show(activity, "已复制白名单路径");
                return true;
            });
            cList.addView(row);
        }
        if (sorted.size() > limit) {
            cList.addView(makeBody("已显示前 " + limit + " / 共 " + sorted.size() + " 条，完整清单见导出报告。"));
        }
        contentContainer.addView(cList);
    }

    private View makeDirRow(DirNode node, String title, String subText, long val, long base, Runnable onClick) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(7f), 0, dp(7f));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvName = new TextView(activity);
        tvName.setText(title);
        tvName.setTextSize(12.5f);
        tvName.getPaint().setFakeBoldText(true);
        tvName.setTextColor(textColor);
        top.addView(tvName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvBadge = new TextView(activity);
        tvBadge.setText(shortBadgeText(node));
        tvBadge.setTextSize(10f);
        int badgeColor = colorForTag(node.tagType);
        tvBadge.setTextColor(badgeColor);
        tvBadge.setPadding(dp(6f), dp(2f), dp(6f), dp(2f));
        applyBox(tvBadge, Color.TRANSPARENT, badgeColor, 6f);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = dp(6f);
        top.addView(tvBadge, bLp);

        row.addView(top);

        TextView tvSub = new TextView(activity);
        tvSub.setText(subText);
        tvSub.setTextSize(11f);
        tvSub.setTextColor(subTextColor);
        tvSub.setPadding(0, dp(2f), 0, dp(3f));
        row.addView(tvSub);

        row.addView(makeMiniBar(val, base, badgeColor));

        row.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        row.setOnLongClickListener(v -> {
            UiUtils.copyToClipboard(activity, "qq_dir_path", node.path);
            ToastHelper.show(activity, "已复制: " + node.name);
            return true;
        });
        return row;
    }

    private String shortBadgeText(DirNode node) {
        if (node.tagType == StorageAnalyzerHelper.TAG_CORE) return "禁删";
        if (node.tagType == StorageAnalyzerHelper.TAG_SYS_CACHE) return "缓存";
        if (node.tagType == StorageAnalyzerHelper.TAG_PUBLIC) return "公共";
        if (node.tagType == StorageAnalyzerHelper.TAG_UNPROTECTED) return "未保护";
        if (node.tagLabel != null && node.tagLabel.startsWith("TOOL:")) {
            return node.tagLabel.substring(5);
        }
        return "云端";
    }

    private int colorForTag(int tagType) {
        switch (tagType) {
            case StorageAnalyzerHelper.TAG_CORE:
                return dangerColor;
            case StorageAnalyzerHelper.TAG_SYS_CACHE:
                return greenColor;
            case StorageAnalyzerHelper.TAG_WL_LOCAL:
            case StorageAnalyzerHelper.TAG_WL_CLOUD:
                return orangeColor;
            case StorageAnalyzerHelper.TAG_PUBLIC:
                return accentColor;
            default:
                return subTextColor;
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int padH = dp(12f);
        int padV = dp(10f);
        card.setPadding(padH, padV, padH, padV);
        applyBox(card, cardBgColor, strokeColor, 12f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10f);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makeTitle(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(13.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setTextColor(textColor);
        tv.setPadding(0, 0, 0, dp(6f));
        return tv;
    }

    private TextView makeBody(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(11.5f);
        tv.setTextColor(subTextColor);
        tv.setLineSpacing(dp(2f), 1f);
        tv.setPadding(0, dp(2f), 0, dp(2f));
        return tv;
    }

    private View makeKv(String key, String value) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(2.5f), 0, dp(2.5f));

        TextView tvK = new TextView(activity);
        tvK.setText(key);
        tvK.setTextSize(12f);
        tvK.setTextColor(subTextColor);
        row.addView(tvK, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvV = new TextView(activity);
        tvV.setText(value);
        tvV.setTextSize(12f);
        tvV.setTextColor(textColor);
        tvV.setGravity(Gravity.END);
        row.addView(tvV, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private View makeBarRow(String label, String rightText, long val, long total, int color) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(4f), 0, dp(4f));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);

        TextView tvL = new TextView(activity);
        tvL.setText(label);
        tvL.setTextSize(11.5f);
        tvL.setTextColor(textColor);
        tvL.setSingleLine(true);
        tvL.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        top.addView(tvL, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvR = new TextView(activity);
        tvR.setText(rightText);
        tvR.setTextSize(11f);
        tvR.setTextColor(subTextColor);
        tvR.setPadding(dp(8f), 0, 0, 0);
        top.addView(tvR);

        box.addView(top);
        box.addView(makeMiniBar(val, total, color));
        return box;
    }

    private View makeMiniBar(long val, long total, int fillColor) {
        LinearLayout track = new LinearLayout(activity);
        track.setOrientation(LinearLayout.HORIZONTAL);
        applyBox(track, subCardBgColor, Color.TRANSPARENT, 3f);
        LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4.5f));
        trackLp.topMargin = dp(2.5f);
        track.setLayoutParams(trackLp);

        float ratio = total > 0L ? Math.max(0f, Math.min(1f, (float) val / (float) total)) : 0f;
        if (ratio > 0f && ratio < 0.01f) ratio = 0.01f;

        View fill = new View(activity);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(3f));
        fill.setBackground(gd);
        track.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, ratio));

        View rest = new View(activity);
        track.addView(rest, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0f, 1f - ratio)));
        return track;
    }

    private TextView makeButton(String text, int txtColor, int fillColor, int borderColor, View.OnClickListener click) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(13f);
        tv.getPaint().setFakeBoldText(true);
        tv.setTextColor(txtColor);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        applyBox(tv, fillColor, borderColor, 9f);
        tv.setOnClickListener(click);
        return tv;
    }

    private void applyBox(View v, int fillColor, int borderColor, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        if (borderColor != Color.TRANSPARENT) {
            gd.setStroke(dp(1f), borderColor);
        }
        v.setBackground(gd);
    }

    private boolean isUiAlive() {
        return dialog != null && dialog.isShowing()
                && activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void scrollTop() {
        if (contentScroll != null) {
            contentScroll.post(() -> contentScroll.scrollTo(0, 0));
        }
    }

    private int dp(float v) {
        return UiUtils.dp2px(activity, v);
    }
}